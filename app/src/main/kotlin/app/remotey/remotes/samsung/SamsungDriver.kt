package app.remotey.remotes.samsung

import app.remotey.core.Capabilities
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteDriver
import app.remotey.core.RemoteKey
import app.remotey.core.TextBox
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.net.LanHttp
import app.remotey.net.NoDelaySocketFactory
import app.remotey.net.PinningTrustManager
import app.remotey.net.WakeOnLan
import app.remotey.net.trusting
import app.remotey.remotes.samsung.SamsungProtocol.asText
import app.remotey.remotes.samsung.SamsungProtocol.event
import app.remotey.remotes.samsung.SamsungProtocol.isOk
import app.remotey.remotes.samsung.SamsungProtocol.obj
import app.remotey.remotes.samsung.SamsungProtocol.string
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Drives a 2016-or-later Samsung TV over its `samsung.remote.control` WebSocket.
 *
 * Pairing is the TV's own "Allow?" prompt. TVs with token support answer an allowed connection
 * with a token that skips the prompt next time; some hand out a new one on every connection, so
 * the latest is always kept.
 *
 * Power sends a short press of `KEY_POWER`, exactly like the TV's own remote: it turns most TVs off,
 * and puts a Frame TV into Art Mode rather than switching it off completely (that takes holding the
 * button on the real remote). A TV in standby still answers on the network; it is only woken, with
 * Wake-on-LAN, when the user asked to turn it on.
 */
class SamsungDriver internal constructor(
    private val address: TvAddress,
    private val credentials: Credentials,
    private val config: Config,
    private val wake: suspend (mac: String, host: String) -> Unit,
) : RemoteDriver {

    constructor(address: TvAddress, credentials: Credentials) :
        this(address, credentials, Config(), { mac, host -> WakeOnLan.wake(mac, host) })

    /** Ports and timings, replaceable so tests run against a simulated TV quickly. */
    internal data class Config(
        val http: OkHttpClient = LanHttp.client,
        val httpPort: Int = SamsungProtocol.HTTP_PORT,
        val tlsPort: Int = SamsungProtocol.TLS_PORT,
        /** A saved token connects within about a second; after this the TV must be asking again. */
        val promptGraceMs: Long = 1_500,
        /** The TV gives up on its own prompt after about 30 seconds; this only covers a silent TV. */
        val pairingTimeoutMs: Long = 40_000,
        val wakeTimeoutMs: Long = 12_000,
        val wakePollMs: Long = 1_000,
        /** How often a connected TV is checked, since a TV that loses power never closes the socket. */
        val healthIntervalMs: Long = 5_000,
        val replyTimeoutMs: Long = 3_000,
    )

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val mutableTextBox = MutableStateFlow<TextBox?>(null)
    override val textBox: StateFlow<TextBox?> = mutableTextBox.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()
    private val sending = Mutex()
    private val current = AtomicReference<Session?>(null)
    private var connecting: Job? = null

    override suspend fun connect(intent: ConnectIntent) {
        val job = lifecycle.withLock {
            connecting?.cancelAndJoin()
            endSession()
            scope.launch { establish(intent) }.also { connecting = it }
        }
        try {
            job.join()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                lifecycle.withLock {
                    job.cancelAndJoin()
                    if (connecting === job) {
                        endSession()
                        mutableState.value = ConnectionState.Idle
                    }
                }
            }
            throw e
        }
    }

    override suspend fun disconnect() = withContext(NonCancellable) {
        lifecycle.withLock {
            connecting?.cancelAndJoin()
            connecting = null
            endSession()
            mutableState.value = ConnectionState.Idle
        }
    }

    override suspend fun send(command: RemoteCommand): Result<Unit> {
        val session = current.get() ?: return notConnected()
        return sending.withLock {
            when (command) {
                is RemoteCommand.Press -> session.press(command.key)
                is RemoteCommand.EditText -> session.type(command.current)
                is RemoteCommand.LaunchApp -> launch(session, command.appId)
            }
        }
    }

    override suspend fun installedApps(): Result<List<TvApp>> {
        val session = current.get() ?: return notConnected()
        val apps = session.apps ?: session.fetchApps()
        return apps?.let { Result.success(it) } ?: Result.failure(IOException("The TV did not list its apps"))
    }

    override suspend fun appIcon(app: TvApp): ByteArray? {
        val path = app.iconRef ?: return null
        val session = current.get() ?: return null
        val reply = session.request(SamsungProtocol.appIcon(path), "ed.apps.icon") {
            it.obj("data")?.string("iconPath") == path
        }
        val image = reply?.obj("data")?.string("imageBase64") ?: return null
        return try {
            Base64.getMimeDecoder().decode(image).takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private suspend fun establish(intent: ConnectIntent) {
        mutableState.value = ConnectionState.Connecting
        val result = try {
            open(intent)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The last line of "never throw", e.g. for storage failing while saving a token.
            ConnectionState.Failed(FailureReason.Unreachable)
        }
        mutableState.value = result
        // Started only now, so a connection that drops at once cannot be overwritten by Connected.
        if (result is ConnectionState.Connected) current.get()?.start()
    }

    private suspend fun open(intent: ConnectIntent): ConnectionState {
        var info = when (val reply = config.http.fetchInfo(address.host, config.httpPort)) {
            is InfoReply.Tv -> reply.info
            InfoReply.NotSupported -> return ConnectionState.Failed(FailureReason.Unsupported)
            InfoReply.NoAnswer -> return ConnectionState.Failed(FailureReason.Unreachable)
        }
        // Another Samsung TV has this address now. Its owner should not be asked to allow us.
        if (address.mac != null && info.mac != null && !address.mac.equals(info.mac, ignoreCase = true)) {
            return ConnectionState.Failed(FailureReason.Unreachable)
        }
        if (info.standby) {
            if (intent != ConnectIntent.TurnOn) return ConnectionState.Failed(FailureReason.TurnedOff)
            info = wakeUp(info)
        }
        return attempt(info)
    }

    /** Wakes a TV in standby and waits for it to come on; if it does not, connecting is still tried. */
    private suspend fun wakeUp(info: SamsungInfo): SamsungInfo {
        val mac = address.mac ?: info.mac ?: return info
        wake(mac, address.host)
        return withTimeoutOrNull(config.wakeTimeoutMs) {
            var awake: SamsungInfo? = null
            while (awake == null) {
                delay(config.wakePollMs)
                awake = (config.http.fetchInfo(address.host, config.httpPort) as? InfoReply.Tv)?.info
                    ?.takeUnless { it.standby }
            }
            awake
        } ?: info
    }

    private suspend fun attempt(info: SamsungInfo): ConnectionState {
        val tls = info.tokenAuth
        val token = if (tls) credentials.get(TOKEN) else null
        val pinned = if (tls) credentials.get(FINGERPRINT) else null
        val trust = PinningTrustManager(pinned)
        val client = config.http.newBuilder().socketFactory(NoDelaySocketFactory).build()
            .let { if (tls) it.trusting(trust) else it }
        val url = SamsungProtocol.remoteUrl(address.host, if (tls) config.tlsPort else config.httpPort, tls, token)

        val events = Channel<SocketEvent>(Channel.UNLIMITED)
        val socket = client.newWebSocket(Request.Builder().url(url).build(), Listener(events))
        var handedOver = false
        try {
            when (val opened = events.receive()) {
                SocketEvent.Opened -> Unit
                is SocketEvent.Failed -> return when {
                    trust.certificateChanged -> failed(FailureReason.IdentityChanged)
                    opened.httpCode != null -> failed(FailureReason.Unsupported)
                    else -> failed(FailureReason.Unreachable)
                }
                else -> return failed(FailureReason.Unreachable)
            }

            // Without a token the TV shows its prompt right away. With one it normally connects at
            // once, so the prompt is only shown if it has not after a moment (the token was revoked).
            // A TV still asleep shows nothing at all and answers with a time-out.
            val expectPrompt = !info.standby && if (tls) token == null else credentials.get(PAIRED) == null
            var prompting = false
            fun prompt() {
                prompting = true
                mutableState.value = ConnectionState.Pairing(PairingChallenge.ApproveOnTv)
            }
            if (expectPrompt) prompt()
            val decision = withTimeoutOrNull(if (prompting) config.pairingTimeoutMs else config.promptGraceMs) {
                handshake(events)
            } ?: if (prompting) {
                null
            } else {
                prompt()
                withTimeoutOrNull(config.pairingTimeoutMs) { handshake(events) }
            }

            return when ((decision as? SocketEvent.Message)?.json?.event) {
                null -> when (decision) {
                    null -> failed(FailureReason.PairingTimedOut)
                    // Closing without a word is how some TVs refuse a device that was denied before.
                    SocketEvent.Closed -> failed(FailureReason.PairingRejected)
                    else -> failed(FailureReason.Unreachable)
                }
                CONNECT -> {
                    remember((decision as SocketEvent.Message).json, trust)
                    val session = Session(socket, events, info)
                    handedOver = true
                    current.set(session)
                    ConnectionState.Connected(session.capabilities())
                }
                UNAUTHORIZED -> {
                    forget()
                    failed(FailureReason.PairingRejected)
                }
                // A TV that times out without having been asked is asleep.
                else -> failed(if (prompting) FailureReason.PairingTimedOut else FailureReason.Unreachable)
            }
        } finally {
            if (!handedOver) socket.cancel()
        }
    }

    /** Waits for the TV's answer to a new connection, skipping status chatter sent meanwhile. */
    private suspend fun handshake(events: ReceiveChannel<SocketEvent>): SocketEvent {
        while (true) {
            val event = events.receive()
            if (event !is SocketEvent.Message || event.json.event in HANDSHAKE_EVENTS) return event
        }
    }

    private fun failed(reason: FailureReason) = ConnectionState.Failed(reason)

    private suspend fun remember(connect: JsonObject, trust: PinningTrustManager) {
        val token = connect.obj("data")?.get("token").asText()
        if (token != null && token != credentials.get(TOKEN)) credentials.set(TOKEN, token)
        val fingerprint = trust.seenFingerprint
        if (fingerprint != null && fingerprint != credentials.get(FINGERPRINT)) credentials.set(FINGERPRINT, fingerprint)
        if (credentials.get(PAIRED) == null) credentials.set(PAIRED, "true")
    }

    private suspend fun forget() {
        listOf(TOKEN, FINGERPRINT, PAIRED).forEach { credentials.set(it, null) }
    }

    private fun endSession() {
        current.getAndSet(null)?.close()
    }

    private fun lost(session: Session, reason: FailureReason = FailureReason.ConnectionLost) {
        if (current.compareAndSet(session, null)) {
            session.close()
            mutableState.value = ConnectionState.Failed(reason)
        }
    }

    /**
     * Opens an app through the REST API, which newer TVs prefer, trying the app's id from other
     * model years when the TV says it is not installed. TVs that refuse REST launches get the
     * WebSocket's `ed.apps.launch`, which some newer TVs accept without ever answering.
     */
    private suspend fun launch(session: Session, appId: String): Result<Unit> {
        var refused = false
        for (id in listOfNotNull(appId, SamsungProtocol.APP_ALIASES[appId])) {
            val code = config.http.request(SamsungProtocol.appUrl(address.host, config.httpPort, id), post = true)?.first
            when {
                code in 200..299 -> return Result.success(Unit)
                code == 404 -> continue
                else -> {
                    refused = true
                    break
                }
            }
        }
        val nativeLaunch = session.appTypes[appId]?.let { it != DEEP_LINK_APP_TYPE } ?: false
        val reply = session.request(SamsungProtocol.launchApp(appId, nativeLaunch), "ed.apps.launch")
        return when {
            reply?.isOk() == true -> Result.success(Unit)
            reply == null && refused -> Result.success(Unit)
            else -> Result.failure(IOException("The TV could not open the app"))
        }
    }

    private inner class Session(
        private val socket: WebSocket,
        private val events: ReceiveChannel<SocketEvent>,
        connectedInfo: SamsungInfo,
    ) {
        private val job = SupervisorJob(scope.coroutineContext[Job])
        private val replies = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)

        /** A TV connected while in standby may accept Power to wake; only a later standby means it went off. */
        @Volatile private var wasOn = !connectedInfo.standby

        @Volatile var apps: List<TvApp>? = null
            private set
        val appTypes = ConcurrentHashMap<String, Int>()

        // Text state of the TV's on-screen keyboard; only touched under [sending] or by [read].
        @Volatile private var keyboardOpen = false
        @Volatile private var typed = ""
        @Volatile private var announced = false

        /** Samsung has no play/pause toggle; assume the user is watching something when they first press it. */
        private var playing = true

        fun capabilities() = Capabilities(textInput = true, installedApps = apps != null)

        fun start() {
            val sessionScope = CoroutineScope(scope.coroutineContext + job)
            sessionScope.launch { read() }
            sessionScope.launch { watch() }
            sessionScope.launch { listApps() }
        }

        fun close() {
            job.cancel()
            socket.cancel()
        }

        fun press(key: RemoteKey): Result<Unit> = when (key) {
            RemoteKey.PlayPause -> transmit(SamsungProtocol.key(if (playing) "KEY_PAUSE" else "KEY_PLAY"))
                .onSuccess { playing = !playing }
            RemoteKey.Backspace -> type(typed.dropLastCodePoint())
            RemoteKey.Enter ->
                transmit(if (keyboardOpen) SamsungProtocol.inputEnd() else SamsungProtocol.key("KEY_ENTER"))
            else -> SamsungProtocol.KEYS[key]?.let { transmit(SamsungProtocol.key(it)) }
                ?: Result.failure(UnsupportedOperationException("Samsung TVs have no $key key"))
        }

        /** The TV replaces the whole field with what it is sent, so the full text goes every time. */
        fun type(text: String): Result<Unit> {
            if (!announced) {
                transmit(SamsungProtocol.textReceived())
                announced = true
            }
            typed = text
            mutableTextBox.value?.text = text
            return transmit(SamsungProtocol.inputString(text))
        }

        suspend fun fetchApps(): List<TvApp>? {
            val reply = request(SamsungProtocol.installedApps(), INSTALLED_APPS) ?: return null
            val entries = reply.obj("data")?.get("data") as? JsonArray ?: return null
            val list = entries.mapNotNull { entry ->
                val app = entry as? JsonObject ?: return@mapNotNull null
                val id = app.string("appId") ?: return@mapNotNull null
                app.string("app_type")?.toIntOrNull()?.let { appTypes[id] = it }
                TvApp(id = id, name = app.string("name") ?: id, iconRef = app.string("icon"))
            }
            apps = list
            return list
        }

        /** Sends [message] and waits for the first reply named [event] that [matches]. */
        suspend fun request(
            message: String,
            event: String,
            matches: (JsonObject) -> Boolean = { true },
        ): JsonObject? = withTimeoutOrNull(config.replyTimeoutMs) {
            replies.onSubscription { socket.send(message) }.first { it.event == event && matches(it) }
        }

        private fun transmit(message: String): Result<Unit> =
            if (socket.send(message)) Result.success(Unit) else Result.failure(IOException("The TV went away"))

        private suspend fun read() {
            for (event in events) {
                when (event) {
                    is SocketEvent.Message -> handle(event.json)
                    SocketEvent.Opened -> Unit
                    SocketEvent.Closed, is SocketEvent.Failed -> return lost(this)
                }
            }
        }

        private fun handle(message: JsonObject) {
            when (message.event) {
                "ms.remote.imeStart" -> keyboard(open = true)
                "ms.remote.imeEnd" -> keyboard(open = false)
            }
            replies.tryEmit(message)
        }

        private fun keyboard(open: Boolean) {
            keyboardOpen = open
            typed = ""
            announced = false
            // The TV does not say what is in the box; whatever it is, typing replaces it.
            mutableTextBox.value = if (open) TextBox("") else null
        }

        private suspend fun watch() {
            var misses = 0
            while (true) {
                delay(config.healthIntervalMs)
                val reply = config.http.fetchInfo(address.host, config.httpPort)
                if (reply is InfoReply.Tv) {
                    misses = 0
                    if (!reply.info.standby) wasOn = true else if (wasOn) return lost(this, FailureReason.TurnedOff)
                } else if (++misses >= MISSES_BEFORE_LOST) {
                    return lost(this)
                }
            }
        }

        /**
         * Many newer TVs never answer the app list request, so the remote starts with the popular
         * apps and switches to the TV's own list only if it arrives.
         */
        private suspend fun listApps() {
            fetchApps() ?: return
            if (current.get() !== this) return
            mutableState.update { state ->
                if (state is ConnectionState.Connected) state.copy(capabilities = capabilities()) else state
            }
        }
    }

    private sealed interface SocketEvent {
        data object Opened : SocketEvent
        data class Message(val json: JsonObject) : SocketEvent
        data object Closed : SocketEvent
        data class Failed(val error: Throwable, val httpCode: Int?) : SocketEvent
    }

    /** Turns OkHttp's callbacks into events, read in order by one coroutine. */
    private class Listener(private val events: SendChannel<SocketEvent>) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            events.trySend(SocketEvent.Opened)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            SamsungProtocol.parse(text)?.let { events.trySend(SocketEvent.Message(it)) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE, null)
            events.trySend(SocketEvent.Closed)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            events.trySend(SocketEvent.Failed(t, response?.code))
        }
    }

    private companion object {
        const val TOKEN = "token"
        const val FINGERPRINT = "certificate"
        const val PAIRED = "paired"

        const val CONNECT = "ms.channel.connect"
        const val UNAUTHORIZED = "ms.channel.unauthorized"
        /** Most firmware spells it `timeOut`; some write it in lowercase. */
        val HANDSHAKE_EVENTS = setOf(CONNECT, UNAUTHORIZED, "ms.channel.timeOut", "ms.channel.timeout")
        const val INSTALLED_APPS = "ed.installedApp.get"

        /** `app_type` 2 is a store app opened by deep link; the others are native Tizen packages. */
        const val DEEP_LINK_APP_TYPE = 2
        const val MISSES_BEFORE_LOST = 2
        const val NORMAL_CLOSURE = 1000

        fun <T> notConnected(): Result<T> = Result.failure(IllegalStateException("Not connected to the TV"))

        fun String.dropLastCodePoint(): String =
            if (isEmpty()) this else substring(0, offsetByCodePoints(length, -1))
    }
}
