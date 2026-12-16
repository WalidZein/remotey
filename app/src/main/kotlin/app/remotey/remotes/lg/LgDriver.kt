package app.remotey.remotes.lg

import app.remotey.core.Capabilities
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
import app.remotey.net.PinningTrustManager
import app.remotey.net.WakeOnLan
import app.remotey.net.await
import app.remotey.net.cappedBytes
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Timeouts, injectable so tests stay fast. The defaults follow aiowebostv, tuned on real TVs.
 *
 * @param promptMs how long the user has to answer the TV's "Allow?" prompt. webOS takes the prompt
 *   down by itself after about two minutes.
 * @param promptExpiresMs webOS answers a prompt that expired with an error no client tells apart
 *   from "Deny", so an error this long after the prompt appeared counts as a timeout.
 * @param wakeWindowMs how long to keep trying after sending Wake-on-LAN to a TV that did not answer.
 */
internal data class LgTiming(
    val connectMs: Long = 3_000,
    val replyMs: Long = 10_000,
    val powerMs: Long = 2_000,
    val promptMs: Long = 130_000,
    val promptExpiresMs: Long = 110_000,
    val pingMs: Long = 5_000,
    val wakeWindowMs: Long = 12_000,
    val wakeRetryMs: Long = 1_000,
)

/** webOS listens for SSAP on 3001 (TLS, required by recent firmware) and 3000 (plain, older TVs). */
internal data class LgPorts(val secure: Int = 3001, val plain: Int = 3000)

/**
 * Controls an LG webOS TV over SSAP: JSON requests on one WebSocket, and remote buttons on a
 * second "pointer" WebSocket the TV hands out after pairing. Both stay open while connected.
 *
 * Waking: the TV only reveals its MAC address after pairing, so discovery cannot report it.
 * The driver learns it then and keeps it in [Credentials]. When the user asks to turn the TV on
 * and it does not answer, the driver sends Wake-on-LAN and keeps trying for
 * [LgTiming.wakeWindowMs].
 */
class LgDriver internal constructor(
    private val address: TvAddress,
    private val credentials: Credentials,
    private val timing: LgTiming,
    private val ports: LgPorts,
    private val http: OkHttpClient,
    private val wake: suspend (mac: String, host: String) -> Unit,
) : RemoteDriver {

    constructor(address: TvAddress, credentials: Credentials) :
        this(address, credentials, LgTiming(), LgPorts(), LanHttp.client, { mac, host -> WakeOnLan.wake(mac, host) })

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Serialises connect, disconnect and noticing a lost connection. */
    private val lifecycle = Mutex()

    /** Keeps commands in the order they were sent. */
    private val sending = Mutex()

    private var attempt: Job? = null

    @Volatile
    private var session: Session? = null

    override suspend fun connect(intent: ConnectIntent) {
        val job = lifecycle.withLock {
            if (session != null && state.value is ConnectionState.Connected) return
            stop()
            mutableState.value = ConnectionState.Connecting
            scope.launch { establish(intent) }.also { attempt = it }
        }
        try {
            job.join()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                lifecycle.withLock {
                    if (attempt === job) {
                        stop()
                        mutableState.value = ConnectionState.Idle
                    }
                }
            }
            throw e
        }
    }

    override suspend fun disconnect() = withContext(NonCancellable) {
        lifecycle.withLock {
            stop()
            mutableState.value = ConnectionState.Idle
        }
    }

    override suspend fun send(command: RemoteCommand): Result<Unit> = sending.withLock {
        val current = session
        if (current == null || state.value !is ConnectionState.Connected) {
            return Result.failure(IOException("Not connected to the TV"))
        }
        try {
            current.perform(command)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun installedApps(): Result<List<TvApp>> {
        val current = session ?: return Result.failure(IOException("Not connected to the TV"))
        return try {
            val reply = current.main.request(LIST_LAUNCH_POINTS, timeoutMs = timing.replyMs)
            Result.success(launchPoints(reply))
        } catch (e: IOException) {
            Result.failure(e)
        }
    }

    /** Icons are served by the TV itself; any other host in the URL is refused. */
    override suspend fun appIcon(app: TvApp): ByteArray? {
        val client = session?.client ?: return null
        val url = app.iconRef?.toHttpUrlOrNull() ?: return null
        if (url.host != tvUrl("http", 80).host) return null
        return try {
            client.newCall(Request.Builder().url(url).build()).await().use { response ->
                if (!response.isSuccessful) null else runInterruptible(Dispatchers.IO) { response.cappedBytes() }
            }
        } catch (_: IOException) {
            null
        }
    }

    /** Call with [lifecycle] held. */
    private suspend fun stop() {
        attempt?.cancelAndJoin()
        attempt = null
        session?.close()
        session = null
    }

    private suspend fun establish(intent: ConnectIntent) {
        val opened = mutableListOf<WsLink>()
        var ready: Session? = null
        try {
            ready = handshake(opened, intent)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The last line of "never throw", e.g. for storage failing while saving the key.
            fail(FailureReason.Unreachable)
        } finally {
            if (ready == null) opened.forEach { it.close() }
        }
        if (ready != null) {
            session = ready
            ready.start()
            mutableState.value = ConnectionState.Connected(Capabilities(textInput = true, installedApps = true))
        }
    }

    /** Opens both sockets and pairs if needed. Returns null after moving [state] to Failed. */
    private suspend fun handshake(opened: MutableList<WsLink>, intent: ConnectIntent): Session? {
        val key = credentials.get(CLIENT_KEY)
        val fingerprint = credentials.get(CERTIFICATE)
        var main = openMain(fingerprint, opened)

        val macs = if (intent == ConnectIntent.TurnOn) knownMacs() else emptyList()
        if (main.unreachable && macs.isNotEmpty()) {
            macs.forEach { wake(it, address.host) }
            val deadline = System.nanoTime() + timing.wakeWindowMs * 1_000_000
            while (main.unreachable && System.nanoTime() < deadline) {
                delay(timing.wakeRetryMs)
                main = openMain(fingerprint, opened)
            }
        }
        val ready = when (main) {
            is Opened.Ready -> main
            is Opened.Failed -> return fail(main.reason)
            Opened.PinChanged -> return fail(FailureReason.IdentityChanged)
        }

        val registration = register(ready.socket, key, signed = credentials.get(MANIFEST) != UNSIGNED)
        if (registration !is Registration.Registered) {
            return fail((registration as Registration.Failed).reason)
        }
        save(CLIENT_KEY, registration.key)
        save(CERTIFICATE, if (ready.secure) ready.trust.seenFingerprint else null)
        save(MANIFEST, if (registration.signed) null else UNSIGNED)

        if (!isOn(ready.socket, intent)) return fail(FailureReason.TurnedOff)

        val pointer = PointerSocket().also { opened += it }
        try {
            val path = ready.socket.request(POINTER_SOCKET, timeoutMs = timing.replyMs).string("socketPath")
                ?: return fail(FailureReason.Unsupported)
            pointer.open(ready.client, onTvHost(path) ?: return fail(FailureReason.Unsupported))
        } catch (_: SsapError) {
            return fail(FailureReason.Unsupported)
        } catch (_: IOException) {
            return fail(FailureReason.Unreachable)
        }
        return Session(ready.socket, pointer, ready.client)
    }

    /** With Quick Start+ a TV that is off still answers. Wakes it first if that is what the user wants. */
    private suspend fun isOn(main: SsapSocket, intent: ConnectIntent): Boolean {
        suspend fun off() = try {
            isOn(main.request(POWER_STATE, timeoutMs = timing.powerMs)) == false
        } catch (_: IOException) {
            false // Older TVs refuse or ignore the question, and drop off the network when switched off.
        }
        if (!off()) return true
        if (intent != ConnectIntent.TurnOn) return false
        knownMacs().forEach { wake(it, address.host) }
        return withTimeoutOrNull(timing.wakeWindowMs) {
            while (off()) delay(timing.wakeRetryMs)
            true
        } ?: false
    }

    private fun fail(reason: FailureReason): Session? {
        mutableState.value = ConnectionState.Failed(reason)
        return null
    }

    /**
     * Tries TLS first. A TV paired over TLS is never retried without it, so nobody on the network
     * can push the phone onto the plain port to read its client key.
     */
    private suspend fun openMain(fingerprint: String?, opened: MutableList<WsLink>): Opened {
        val trust = PinningTrustManager(fingerprint)
        val client = http.forTv(trust, timing)
        val secure = open(client, trust, secure = true, opened)
        if (secure is Opened.Ready) return secure
        if (trust.certificateChanged) return Opened.PinChanged
        if (fingerprint != null) return secure
        val plain = open(client, trust, secure = false, opened)
        if (plain is Opened.Ready) return plain
        val answered = secure == Opened.Failed(FailureReason.Unsupported) || plain == Opened.Failed(FailureReason.Unsupported)
        return Opened.Failed(if (answered) FailureReason.Unsupported else FailureReason.Unreachable)
    }

    private suspend fun open(client: OkHttpClient, trust: PinningTrustManager, secure: Boolean, opened: MutableList<WsLink>): Opened {
        val socket = SsapSocket().also { opened += it }
        val url = if (secure) tvUrl("https", ports.secure) else tvUrl("http", ports.plain)
        return try {
            socket.open(client, url.toString())
            Opened.Ready(socket, client, trust, secure)
        } catch (e: OpenFailure) {
            // A TLS failure means something answered, unless it was the certificate pin.
            val answered = e.answered || (e.cause is SSLException && !trust.certificateChanged)
            Opened.Failed(if (answered) FailureReason.Unsupported else FailureReason.Unreachable)
        }
    }

    /**
     * Sends `register` and follows the TV's answers. A stored key is accepted silently; an unknown
     * or revoked one makes the TV show its prompt, which is the only time the user sees
     * [PairingChallenge.ApproveOnTv].
     */
    private suspend fun register(socket: SsapSocket, storedKey: String?, signed: Boolean): Registration {
        val replies = socket.exchange("register", null, LgManifest.register(storedKey, signed))
        try {
            var promptShownAt: Long? = null
            while (true) {
                val waitMs = if (promptShownAt == null) timing.replyMs else timing.promptMs
                val received = withTimeoutOrNull(waitMs) { replies.receiveCatching() }
                    ?: return Registration.Failed(
                        if (promptShownAt == null) FailureReason.Unreachable else FailureReason.PairingTimedOut,
                    )
                val reply = received.getOrNull() ?: return Registration.Failed(FailureReason.Unreachable)
                when (reply.type) {
                    "registered" -> {
                        val key = reply.payload.string("client-key")?.takeIf { it.isNotEmpty() } ?: storedKey
                        return if (key == null) Registration.Failed(FailureReason.Unsupported) else Registration.Registered(key, signed)
                    }
                    "error" -> return when {
                        promptShownAt != null -> {
                            val waitedMs = (System.nanoTime() - promptShownAt) / 1_000_000
                            Registration.Failed(
                                if (waitedMs >= timing.promptExpiresMs) FailureReason.PairingTimedOut else FailureReason.PairingRejected,
                            )
                        }
                        // A paired TV refuses registration with a 400 for a moment while it starts up.
                        // Retrying unsigned then could register with fewer permissions for good.
                        reply.string("error").orEmpty().startsWith("400") ->
                            Registration.Failed(if (storedKey != null) FailureReason.Unreachable else FailureReason.Unsupported)
                        // webOS 26 refuses LG's test signature (403); it accepts the unsigned manifest.
                        signed -> register(socket, storedKey, signed = false)
                        storedKey != null -> Registration.Failed(FailureReason.Unreachable)
                        else -> Registration.Failed(FailureReason.Unsupported)
                    }
                    "response" -> if (reply.payload.string("pairingType") == "PROMPT" && promptShownAt == null) {
                        promptShownAt = System.nanoTime()
                        if (storedKey != null) credentials.set(CLIENT_KEY, null)
                        mutableState.value = ConnectionState.Pairing(PairingChallenge.ApproveOnTv)
                    }
                }
            }
        } finally {
            replies.cancel()
        }
    }

    private suspend fun save(name: String, value: String?) {
        if (credentials.get(name) != value) credentials.set(name, value)
    }

    private suspend fun knownMacs(): List<String> =
        (listOfNotNull(address.mac) + credentials.get(MACS).orEmpty().split(','))
            .mapNotNull(::normalizeMac)
            .distinct()

    private fun tvUrl(scheme: String, port: Int): HttpUrl =
        HttpUrl.Builder().scheme(scheme).host(address.host).port(port).build()

    /**
     * The TV names its pointer socket by its own IP address, which may belong to an interface the
     * phone cannot reach. Only the scheme, port and path are taken from it.
     */
    private fun onTvHost(socketPath: String): String? {
        val asHttp = socketPath.replaceFirst(Regex("^ws(s?)://", RegexOption.IGNORE_CASE), "http$1://")
        val url = asHttp.toHttpUrlOrNull() ?: return null
        return url.newBuilder().host(address.host).build().toString()
    }

    private fun launchPoints(reply: JsonObject): List<TvApp> {
        val points = reply["launchPoints"] as? JsonArray ?: throw SsapError("No launchPoints in the reply")
        return points.mapNotNull { point ->
            val item = point as? JsonObject ?: return@mapNotNull null
            val id = item.string("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = item.string("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            TvApp(id, title, iconRef = item.string("largeIcon") ?: item.string("icon"))
        }.distinctBy { it.id }
    }

    private suspend fun lost(lostSession: Session) = lifecycle.withLock {
        if (session !== lostSession) return@withLock
        lostSession.close()
        session = null
        val reason = if (lostSession.poweredOn == false) FailureReason.TurnedOff else FailureReason.ConnectionLost
        mutableState.value = ConnectionState.Failed(reason)
    }

    private sealed interface Opened {
        class Ready(val socket: SsapSocket, val client: OkHttpClient, val trust: PinningTrustManager, val secure: Boolean) : Opened
        data class Failed(val reason: FailureReason) : Opened
        data object PinChanged : Opened
    }

    private val Opened.unreachable: Boolean get() = this == Opened.Failed(FailureReason.Unreachable)

    private sealed interface Registration {
        class Registered(val key: String, val signed: Boolean) : Registration
        class Failed(val reason: FailureReason) : Registration
    }

    /** One live connection. Everything it started ends with [close]. */
    private inner class Session(val main: SsapSocket, pointer: PointerSocket, val client: OkHttpClient) {

        @Volatile
        private var pointer: PointerSocket = pointer

        private val job = SupervisorJob(scope.coroutineContext.job)
        private val tasks = CoroutineScope(Dispatchers.IO + job)

        @Volatile
        private var closing = false

        /** From the TV's power-state subscription; null until it reports, or on TVs without one. */
        @Volatile
        var poweredOn: Boolean? = null
            private set

        /** webOS has separate Play and Pause buttons and does not say which applies, so they alternate. */
        private var playing = true

        fun start() {
            tasks.launch {
                main.closed.await()
                if (!closing) lost(this@Session)
            }
            tasks.launch { learnMacs() }
            tasks.launch { followPower() }
        }

        fun close() {
            closing = true
            job.cancel()
            main.close()
            pointer.close()
        }

        suspend fun perform(command: RemoteCommand) {
            when (command) {
                is RemoteCommand.Press -> press(command.key)
                is RemoteCommand.LaunchApp -> launch(command.appId)
                is RemoteCommand.EditText -> edit(command)
            }
        }

        private suspend fun press(key: RemoteKey) {
            when (key) {
                RemoteKey.Power -> turnOff()
                RemoteKey.Input -> showInputs()
                RemoteKey.PlayPause -> button(if (playing) "PAUSE" else "PLAY").also { playing = !playing }
                RemoteKey.Backspace -> deleteCharacters(1)
                RemoteKey.Enter -> main.request(IME_ENTER, timeoutMs = timing.replyMs)
                else -> button(LgKeys.BUTTONS[key] ?: throw IOException("$key is not on LG remotes"))
            }
        }

        /** Reopens the pointer socket when only it dropped; the main connection is still fine. */
        private suspend fun button(name: String) {
            if (pointer.closed.isCompleted) {
                val path = main.request(POINTER_SOCKET, timeoutMs = timing.replyMs).string("socketPath")
                val url = path?.let(::onTvHost) ?: throw SsapError("No pointer socket")
                pointer = PointerSocket().also { it.open(client, url) }
                if (closing) pointer.close()
            }
            if (!pointer.button(name)) throw IOException("The TV closed the button connection")
        }

        /** The TV may switch off before it answers, so nothing waits for the reply. */
        private fun turnOff() {
            if (!main.fire(TURN_OFF)) throw IOException("Not connected to the TV")
        }

        private suspend fun showInputs() {
            for ((index, app) in LgKeys.INPUT_PICKERS.withIndex()) {
                try {
                    launch(app)
                    return
                } catch (e: SsapError) {
                    if (index == LgKeys.INPUT_PICKERS.lastIndex) throw e
                }
            }
        }

        private suspend fun launch(appId: String) {
            main.request(LAUNCH, buildJsonObject { put("id", JsonPrimitive(appId)) }, timing.replyMs)
        }

        /**
         * Typing appends only the new letters. Anything else (backspace, autocorrect) sends the
         * whole text with `replace`, which sets the TV's field in one step without a flicker. The
         * first letter also replaces, so text left in the TV's field does not get mixed in.
         * Each request waits for its reply, as LG's own SDK does, so letters cannot overtake.
         */
        private suspend fun edit(edit: RemoteCommand.EditText) {
            when {
                edit.deletions == 0 && edit.additions.isEmpty() -> Unit
                edit.deletions == 0 -> insert(edit.additions, replace = edit.previous.isEmpty())
                edit.current.isEmpty() -> deleteCharacters(edit.deletions)
                else -> insert(edit.current, replace = true)
            }
        }

        private suspend fun insert(text: String, replace: Boolean) {
            val payload = buildJsonObject {
                put("text", JsonPrimitive(text))
                put("replace", JsonPrimitive(replace))
            }
            main.request(IME_INSERT, payload, timing.replyMs)
        }

        private suspend fun deleteCharacters(count: Int) {
            main.request(IME_DELETE, buildJsonObject { put("count", JsonPrimitive(count)) }, timing.replyMs)
        }

        private suspend fun learnMacs() {
            val info = try {
                main.request(CONNECTION_INFO, timeoutMs = timing.replyMs)
            } catch (_: IOException) {
                return // webOS 2 and older do not report it; such TVs cannot be woken anyway.
            }
            // Both, because the TV wakes on whichever interface it was last connected with.
            val macs = listOf("wiredInfo", "wifiInfo")
                .mapNotNull { (info[it] as? JsonObject)?.string("macAddress")?.let(::normalizeMac) }
                .distinct()
            if (macs.isNotEmpty()) save(MACS, macs.joinToString(","))
        }

        private suspend fun followPower() {
            val updates = main.exchange("subscribe", POWER_STATE, SsapSocket.EMPTY)
            try {
                for (update in updates) {
                    if (update.type == "error") return
                    val on = isOn(update.payload)
                    val switchedOff = on == false && poweredOn != false
                    poweredOn = on
                    if (switchedOff) {
                        tasks.launch { lost(this@Session) }
                        return
                    }
                }
            } catch (_: IOException) {
                // The connection closed; the watcher in start() reports it.
            } finally {
                updates.cancel()
            }
        }
    }

    internal companion object {
        const val CLIENT_KEY = "client-key"
        const val CERTIFICATE = "certificate"
        const val MANIFEST = "manifest"
        const val MACS = "macs"
        private const val UNSIGNED = "unsigned"

        const val POINTER_SOCKET = "ssap://com.webos.service.networkinput/getPointerInputSocket"
        const val LIST_LAUNCH_POINTS = "ssap://com.webos.applicationManager/listLaunchPoints"
        const val LAUNCH = "ssap://system.launcher/launch"
        const val TURN_OFF = "ssap://system/turnOff"
        const val IME_INSERT = "ssap://com.webos.service.ime/insertText"
        const val IME_DELETE = "ssap://com.webos.service.ime/deleteCharacters"
        const val IME_ENTER = "ssap://com.webos.service.ime/sendEnterKey"
        const val CONNECTION_INFO = "ssap://com.webos.service.connectionmanager/getinfo"
        const val POWER_STATE = "ssap://com.webos.service.tvpower/power/getPowerState"

        private val OFF_STATES = setOf("Power Off", "Suspend", "Active Standby")
        private val SHUTTING_DOWN = listOf("power off", "active standby", "suspend")

        /** webOS reports "Active" while it is already shutting down, so `processing` is checked too. */
        fun isOn(power: JsonObject): Boolean? {
            val state = power.string("state") ?: return null
            if (state in OFF_STATES) return false
            val processing = power.string("processing").orEmpty().lowercase()
            return SHUTTING_DOWN.none { it in processing }
        }

        fun normalizeMac(mac: String): String? {
            val hex = mac.filter { it.isLetterOrDigit() }.lowercase()
            if (hex.length != 12 || hex.any { it !in "0123456789abcdef" } || hex == "000000000000") return null
            return hex.chunked(2).joinToString(":")
        }
    }
}
