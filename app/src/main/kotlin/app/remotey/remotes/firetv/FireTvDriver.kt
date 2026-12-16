package app.remotey.remotes.firetv

import app.remotey.core.Capabilities
import app.remotey.core.CodeAlphabet
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteDriver
import app.remotey.core.RemoteKey
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.net.LanHttp
import app.remotey.net.NoDelaySocketFactory
import app.remotey.net.PinningTrustManager
import app.remotey.net.WakeOnLan
import app.remotey.net.await
import app.remotey.net.cappedText
import app.remotey.net.trusting
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Talks to one Fire TV through [FireTvApi].
 *
 * Each key is one small HTTPS request on a connection that connecting opens and a heartbeat keeps
 * warm, so a press costs one Wi-Fi round trip and no handshakes.
 */
class FireTvDriver internal constructor(
    private val address: TvAddress,
    private val credentials: Credentials,
    private val apiPort: Int,
    private val dialPort: Int,
    private val timing: Timing,
) : RemoteDriver {

    constructor(address: TvAddress, credentials: Credentials) :
        this(address, credentials, FireTvApi.API_PORT, FireTvApi.DIAL_PORT, Timing())

    internal data class Timing(
        /** A dozing Fire TV can accept a connection and never answer, so probes give up quickly. */
        val probeMs: Long = 1_000,
        val requestMs: Long = 3_000,
        /** Waking from deep sleep took about seven seconds in captures of Amazon's app. */
        val wakeBudgetMs: Long = 10_000,
        /** Amazon's app repeats its wake-up every 2.5 seconds. */
        val wakeIntervalMs: Long = 2_500,
        val pollMs: Long = 250,
        /**
         * The longest the connection sits idle. Checks that the TV is still there, and keeps the
         * connection open on servers that close idle ones after a few seconds.
         */
        val heartbeatMs: Long = 3_000,
        /** The TV forgets its PIN after five minutes. */
        val pinLifetimeMs: Long = 300_000,
        /** How often to ask again when the TV accepted the PIN but has no token ready yet. */
        val tokenRetries: Int = 3,
        val tokenRetryMs: Long = 1_000,
    )

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val lock = Any()

    /** The connection attempt that owns [state]; guarded by [lock]. */
    private var current: Session? = null

    override suspend fun connect(intent: ConnectIntent) {
        val session = Session()
        val previous = synchronized(lock) {
            current.also {
                current = session
                _state.value = ConnectionState.Connecting
            }
        }
        previous?.close()
        try {
            session.run(FailureReason.Unreachable) { establish(intent) }
        } catch (e: CancellationException) {
            if (retire(session, ConnectionState.Idle)) session.close()
            throw e
        }
    }

    override suspend fun submitPairingCode(code: String) {
        val session = synchronized(lock) { current.takeIf { _state.value is ConnectionState.Pairing } } ?: return
        session.run(FailureReason.ConnectionLost) { submit(code.trim()) }
    }

    override suspend fun disconnect() {
        val session = synchronized(lock) {
            current.also {
                current = null
                _state.value = ConnectionState.Idle
            }
        }
        session?.close()
    }

    override suspend fun send(command: RemoteCommand): Result<Unit> {
        val session = connected() ?: return Result.failure(IllegalStateException("Not connected"))
        return attempt { session.keys.withLock { session.call { perform(command) } } }
    }

    override suspend fun installedApps(): Result<List<TvApp>> {
        val session = connected() ?: return Result.failure(IllegalStateException("Not connected"))
        return attempt { session.call { listApps() } }
    }

    private fun connected(): Session? = synchronized(lock) { current.takeIf { _state.value is ConnectionState.Connected } }

    private fun publish(session: Session, state: ConnectionState) = synchronized(lock) {
        if (current === session) _state.value = state
    }

    /** Hands [state] over from [session] for good. False when something else already took it. */
    private fun retire(session: Session, state: ConnectionState): Boolean = synchronized(lock) {
        (current === session).also { owned ->
            if (owned) {
                current = null
                _state.value = state
            }
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun stored(name: String): String? = attempt { credentials.get(name) }.getOrNull()

    private suspend fun store(name: String, value: String?) {
        attempt { credentials.set(name, value) }
    }

    /** The TV answered, but not with success. */
    private class TvRefused(code: Int) : IOException("The Fire TV answered HTTP $code")

    private class Reply(val code: Int, val body: String) {
        val ok: Boolean get() = code in 200..299

        val json: JsonElement?
            get() = try {
                Json.parseToJsonElement(body)
            } catch (_: IllegalArgumentException) {
                null
            }

        val description: String? get() = (json as? JsonObject)?.text("description")
    }

    private enum class Probe { Answered, Silent, CertificateChanged }

    /**
     * One connection attempt: its HTTP connections, its coroutines and what it learned. Ending it
     * cancels and closes all of them, so nothing outlives a disconnect.
     */
    private inner class Session {
        private val job = SupervisorJob()
        private val scope = CoroutineScope(job + Dispatchers.IO)
        private val pool = ConnectionPool(2, 5, TimeUnit.MINUTES)

        /** Keys go out one at a time, in the order they were sent. */
        val keys = Mutex()

        @Volatile private var trust = PinningTrustManager(null)

        @Volatile private var http = client()

        @Volatile private var token: String? = null

        @Volatile private var lastStatus: Reply? = null

        @Volatile private var modernApi = false

        /** Whether the focused field takes its whole text at once; null until asked. */
        @Volatile private var wholeFieldText: Boolean? = null

        @Volatile private var pinOnScreen = false

        @Volatile private var lastAnswerAt = 0L

        @Volatile private var pinExpiry: Job? = null

        /** Runs [block] inside this session so that ending the session also stops it. */
        suspend fun <T> call(block: suspend Session.() -> T): T {
            val work = scope.async { guarded(FailureReason.ConnectionLost) { block() } }
            try {
                return work.await()
            } catch (e: CancellationException) {
                work.cancel()
                currentCoroutineContext().ensureActive()
                throw IOException("Disconnected", e)
            }
        }

        /** Like [call] for the connection steps, which report problems only through [state]. */
        suspend fun run(lostReason: FailureReason, block: suspend Session.() -> Unit) {
            val work = scope.async { guarded(lostReason) { block() } }
            try {
                work.await()
            } catch (e: CancellationException) {
                work.cancel()
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                // An IOException was already reported by guarded(); anything else, such as a host
                // name OkHttp rejects, still has to settle the state.
                if (e !is IOException) fail(lostReason)
            }
        }

        private suspend fun <T> guarded(lostReason: FailureReason, block: suspend () -> T): T = try {
            block()
        } catch (e: IOException) {
            if (e !is TvRefused) fail(lostReason)
            throw e
        }

        suspend fun establish(intent: ConnectIntent) {
            token = stored(TOKEN)
            trust = PinningTrustManager(stored(CERTIFICATE))
            http = client()
            val status = reachApi(intent) ?: return
            if (token != null && status.code == HTTP_FORBIDDEN) forget(TOKEN)
            if (token == null) pair(wrongCode = false) else resume(status)
        }

        /** Rouses the TV until its API answers; publishes why not and returns null if it never does. */
        private suspend fun reachApi(intent: ConnectIntent): Reply? {
            val started = now()
            var nextWake = started
            var dialAnswered = false
            while (true) {
                when (probe()) {
                    Probe.Answered -> return lastStatus
                    Probe.CertificateChanged -> {
                        fail(FailureReason.IdentityChanged)
                        return null
                    }
                    Probe.Silent -> Unit
                }
                // A TV that was just switched off must not be brought back by its own remote.
                if (intent == ConnectIntent.Reconnect || now() - started >= timing.wakeBudgetMs) break
                if (now() >= nextWake) {
                    dialAnswered = rouse(intent) || dialAnswered
                    nextWake = now() + timing.wakeIntervalMs
                } else {
                    delay(timing.pollMs)
                }
            }
            fail(if (dialAnswered) FailureReason.Unsupported else FailureReason.Unreachable)
            return null
        }

        /** Any answer at all, even a refusal, means the API is up. */
        private suspend fun probe(): Probe = try {
            lastStatus = exchange(FireTvApi.status, timing.probeMs)
            Probe.Answered
        } catch (e: IOException) {
            if (trust.certificateChanged) Probe.CertificateChanged else Probe.Silent
        }

        /**
         * Launching the remote's DIAL app is what opens the API port on an idle Fire TV; the
         * Wake-on-LAN packet brings back one in deep sleep, which ignores DIAL.
         */
        private suspend fun rouse(intent: ConnectIntent): Boolean {
            if (intent == ConnectIntent.TurnOn) address.mac?.let { WakeOnLan.wake(it, address.host) }
            val url = HttpUrl.Builder().scheme("http").host(address.host).port(dialPort)
                .addPathSegments("apps/${FireTvApi.DIAL_APP}").build()
            val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody(TEXT)).build()
            return try {
                LanHttp.client.newCall(request).apply { timeout().timeout(timing.requestMs, TimeUnit.MILLISECONDS) }
                    .await().use { true }
            } catch (_: IOException) {
                false
            }
        }

        private suspend fun resume(status: Reply) {
            val version = (status.json as? JsonObject)?.text("turnstileVersion")
            modernApi = status.ok && !version.isNullOrEmpty()
            val info = exchange(FireTvApi.deviceInfo)
            if (info.code == HTTP_FORBIDDEN) {
                forget(TOKEN)
                return pair(wrongCode = false)
            }
            // A failed read is not the TV saying no, so it hides nothing.
            val missing = (info.json as? JsonObject)?.takeIf { info.ok }?.let(::missingKeys) ?: setOf(RemoteKey.Enter)
            publish(this, ConnectionState.Connected(Capabilities(textInput = true, installedApps = true, missingKeys = missing)))
            scope.launch { heartbeat() }
        }

        /** Sticks without HDMI-CEC control of the TV say so, and Amazon's app hides these keys then. */
        private fun missingKeys(info: JsonObject): Set<RemoteKey> = buildSet {
            add(RemoteKey.Enter) // The API has no such key.
            val noVolume = info.flag("isVolumeControlsSupported") == false ||
                info.text("volumeCapabilityLevelOfSupport") == NOT_SUPPORTED
            if (noVolume) addAll(listOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute))
            if (info.text("powerCapabilityLevelOfSupport") == NOT_SUPPORTED) add(RemoteKey.Power)
        }

        private suspend fun pair(wrongCode: Boolean) {
            val reply = exchange(FireTvApi.showPin())
            when {
                reply.ok -> {
                    pinOnScreen = true
                    publish(this, ConnectionState.Pairing(PairingChallenge.EnterCode(FireTvApi.PIN_LENGTH, CodeAlphabet.Digits, wrongCode)))
                    pinExpiry?.cancel()
                    pinExpiry = scope.launch {
                        delay(timing.pinLifetimeMs)
                        withdrawPin()
                        fail(FailureReason.PairingTimedOut)
                    }
                }
                reply.code == HTTP_TOO_MANY_REQUESTS -> fail(FailureReason.PairingRejected)
                else -> fail(FailureReason.Unsupported)
            }
        }

        suspend fun submit(code: String) {
            repeat(timing.tokenRetries + 1) { attempt ->
                val reply = exchange(FireTvApi.verifyPin(code))
                val description = reply.description
                when {
                    reply.code == HTTP_TOO_MANY_REQUESTS -> {
                        withdrawPin()
                        return fail(FailureReason.PairingRejected)
                    }
                    reply.ok && description == FireTvApi.TOKEN_PENDING -> if (attempt < timing.tokenRetries) delay(timing.tokenRetryMs)
                    reply.ok && !description.isNullOrEmpty() -> return paired(description)
                    // The TV throws a wrong PIN away, so show a fresh one.
                    else -> return pair(wrongCode = true)
                }
            }
            pair(wrongCode = true)
        }

        private suspend fun paired(newToken: String) {
            pinExpiry?.cancel()
            pinOnScreen = false
            token = newToken
            store(TOKEN, newToken)
            store(CERTIFICATE, trust.seenFingerprint)
            resume(exchange(FireTvApi.status))
        }

        private suspend fun heartbeat() {
            while (true) {
                delay((lastAnswerAt + timing.heartbeatMs - now()).coerceAtLeast(timing.heartbeatMs / 4))
                if (now() - lastAnswerAt < timing.heartbeatMs || !keys.tryLock()) continue
                try {
                    val reply = try {
                        exchange(FireTvApi.status)
                    } catch (_: IOException) {
                        return fail(FailureReason.ConnectionLost)
                    }
                    if (reply.code == HTTP_FORBIDDEN) return revoked()
                } finally {
                    keys.unlock()
                }
            }
        }

        suspend fun perform(command: RemoteCommand) = when (command) {
            is RemoteCommand.Press ->
                expectOk(FireTvApi.keyCall(command.key) ?: throw UnsupportedOperationException("No ${command.key} on a Fire TV"))
            is RemoteCommand.LaunchApp -> expectOk(FireTvApi.launch(command.appId))
            is RemoteCommand.EditText -> edit(command)
        }

        private suspend fun edit(edit: RemoteCommand.EditText) {
            val whole = wholeFieldText.takeUnless { edit.previous.isEmpty() } ?: keyboardTakesWholeText()
            wholeFieldText = whole
            if (whole) return expectOk(FireTvApi.replaceText(edit.current))
            repeat(edit.deletions) { expectOk(FireTvApi.backspace) }
            for (codePoint in edit.additions.codePoints().toArray()) {
                expectOk(FireTvApi.typeCharacter(String(Character.toChars(codePoint))))
            }
        }

        /** Newer Fire TVs mirror the whole field; older ones only take one character at a time. */
        private suspend fun keyboardTakesWholeText(): Boolean {
            val reply = exchange(FireTvApi.keyboardState)
            return reply.ok && (reply.json as? JsonObject)?.text("state") in WHOLE_TEXT_STATES
        }

        suspend fun listApps(): List<TvApp> {
            val reply = exchange(FireTvApi.apps(modernApi))
            if (!reply.ok) throw TvRefused(reply.code)
            return (reply.json as? JsonArray).orEmpty().mapNotNull { element ->
                val app = element as? JsonObject ?: return@mapNotNull null
                val id = app.text("appId")
                val name = app.text("name")
                // Shortcuts launch through a different route, and their art is on Amazon's servers.
                val launchable = app.flag("isShortcutApp") != true && app.flag("isInstalled") != false
                if (id == null || name == null || !launchable) null else TvApp(id, name)
            }
        }

        private suspend fun expectOk(call: FireTvApi.Call) {
            val reply = exchange(call)
            if (reply.code == HTTP_FORBIDDEN) revoked()
            if (!reply.ok) throw TvRefused(reply.code)
        }

        /** The TV no longer accepts our token: someone removed this phone, or the TV was reset. */
        private suspend fun revoked() {
            forget(TOKEN)
            fail(FailureReason.ConnectionLost)
        }

        private suspend fun withdrawPin() {
            if (!pinOnScreen) return
            pinOnScreen = false
            try {
                withTimeoutOrNull(timing.probeMs) { exchange(FireTvApi.verifyPin(CANCEL_PIN), timing.probeMs) }
            } catch (_: IOException) {
                // The PIN disappears on its own after five minutes.
            }
        }

        private suspend fun exchange(call: FireTvApi.Call, timeoutMs: Long = timing.requestMs): Reply {
            val url = HttpUrl.Builder().scheme("https").host(address.host).port(apiPort).addPathSegment("v1")
                .apply { call.path.forEach(::addPathSegment) }
                .apply { call.action?.let { addQueryParameter("action", it) } }
                .build()
            val request = Request.Builder().url(url)
                .header("x-api-key", FireTvApi.API_KEY)
                .apply { token?.let { header("x-client-token", it) } }
                .apply { if (call.get) get() else post((call.body?.toString() ?: "").toRequestBody(JSON)) }
                .build()
            val pending = http.newCall(request).apply { timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS) }
            return pending.await().use { response ->
                Reply(response.code, runInterruptible(Dispatchers.IO) { response.cappedText() })
            }.also { lastAnswerAt = now() }
        }

        private suspend fun forget(vararg names: String) {
            if (TOKEN in names) token = null
            names.forEach { store(it, null) }
        }

        private fun client(): OkHttpClient = LanHttp.client.newBuilder()
            .connectionPool(pool)
            // Sending a key again after a broken reply could press it twice.
            .retryOnConnectionFailure(false)
            .socketFactory(NoDelaySocketFactory)
            .connectTimeout(timing.requestMs, TimeUnit.MILLISECONDS)
            .readTimeout(timing.requestMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timing.requestMs, TimeUnit.MILLISECONDS)
            .build()
            .trusting(trust)

        /** Ends the session from inside one of its own coroutines, which therefore cannot be joined. */
        private suspend fun fail(reason: FailureReason) {
            if (!retire(this, ConnectionState.Failed(reason))) return
            job.cancel()
            withContext(NonCancellable + Dispatchers.IO) { pool.evictAll() }
        }

        /** Ends the session from outside: stops its work, clears a PIN from the TV, closes sockets. */
        suspend fun close() = withContext(NonCancellable) {
            job.cancelAndJoin()
            withdrawPin()
            withContext(Dispatchers.IO) { pool.evictAll() }
        }
    }

    private companion object {
        const val TOKEN = "token"
        const val CERTIFICATE = "certificate"
        const val CANCEL_PIN = "-1"
        const val NOT_SUPPORTED = "NotSupported"
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_MANY_REQUESTS = 429
        val WHOLE_TEXT_STATES = setOf("visible", "text")
        val JSON = "application/json; charset=utf-8".toMediaType()
        val TEXT = "text/plain; charset=utf-8".toMediaType()

        fun now(): Long = System.nanoTime() / 1_000_000

        fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}
