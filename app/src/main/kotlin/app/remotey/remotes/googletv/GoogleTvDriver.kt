package app.remotey.remotes.googletv

import app.remotey.core.Capabilities
import app.remotey.core.CodeAlphabet
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteDriver
import app.remotey.core.TextBox
import app.remotey.core.TvAddress
import app.remotey.net.PinningTrustManager
import java.io.IOException
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.PublicKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.tls.HeldCertificate

/** Ports and waits. Tests shrink them so a simulated TV answers in milliseconds. */
internal data class GoogleTvSettings(
    val remotePort: Int = 6466,
    val pairingPort: Int = 6467,
    val connectTimeoutMs: Int = 3_000,
    /** How long the TV may take to answer one step of a handshake. */
    val replyTimeoutMs: Int = 10_000,
    val refusalRetryMs: Long = 1_000,
    /** The TV pings every 5 seconds, so this much silence means it is gone. androidtvremote2 uses 16 s too. */
    val idleTimeoutMs: Int = 16_000,
    /** How long a pairing code may wait for the user before we stop listening. */
    val codeTimeoutMs: Int = 10 * 60_000,
    /** The client name in the pairing request; the references send any name they like. */
    val clientName: String = "Remotey",
)

/**
 * Google TV and Android TV through the Android TV Remote v2 protocol, the one Google's own phone
 * remote uses.
 *
 * Pairing (port 6467) teaches the TV this phone's client certificate after the user types the
 * code it shows. From then on the remote port (6466) admits that certificate directly, so a
 * connection needs no prompt. If the TV forgets us (reset, "clear storage") it refuses the
 * certificate during the TLS handshake, and we pair again with a fresh one.
 */
class GoogleTvDriver internal constructor(
    private val address: TvAddress,
    private val credentials: Credentials,
    private val settings: GoogleTvSettings,
) : RemoteDriver {

    constructor(address: TvAddress, credentials: Credentials) : this(address, credentials, GoogleTvSettings())

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val mutableTextBox = MutableStateFlow<TextBox?>(null)
    override val textBox: StateFlow<TextBox?> = mutableTextBox.asStateFlow()

    /** Runs connection attempts and the readers that outlive them. Readers end with their sockets. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Serialises connect and pairing; [disconnect] interrupts whichever is running. */
    private val operations = Mutex()

    /** Keeps concurrent [send] calls in call order. */
    private val writes = Mutex()

    /**
     * Guards [mutableState], [operation], [remote] and [pairing] together, so a reader noticing a
     * dead socket can never overwrite what [disconnect] just decided.
     */
    private val lock = Any()
    private var operation: Job? = null
    private var remote: RemoteLink? = null
    private var pairing: PairingLink? = null

    /** Every socket opened, so tearing down also frees ones still mid-handshake. */
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    override suspend fun connect(intent: ConnectIntent) = exclusive {
        if (state.value !is ConnectionState.Connected) establish()
    }

    override suspend fun submitPairingCode(code: String) = exclusive { confirm(code) }

    override suspend fun disconnect() {
        synchronized(lock) {
            operation?.cancel()
            tearDown()
            mutableState.value = ConnectionState.Idle
        }
        operations.withLock { } // Returns once the interrupted operation has let go.
    }

    override suspend fun send(command: RemoteCommand): Result<Unit> {
        val link = synchronized(lock) { remote } ?: return Result.failure(IllegalStateException("Not connected"))
        val frames = when (command) {
            is RemoteCommand.Press -> {
                val code = AndroidKeys.code(command.key)
                    ?: return Result.failure(UnsupportedOperationException("No Android key for ${command.key}"))
                listOf(Remote.key(code))
            }
            is RemoteCommand.LaunchApp -> listOf(Remote.appLink(appLink(command.appId)))
            is RemoteCommand.EditText -> link.ime.frames(command)
        }
        if (frames.isEmpty()) return Result.success(Unit)
        return try {
            writes.withLock { withContext(Dispatchers.IO) { link.write(frames) } }
            Result.success(Unit)
        } catch (e: IOException) {
            link.close() // Its reader notices and reports the lost connection.
            Result.failure(e)
        }
    }

    /**
     * Runs [block] as the only operation, in [scope] so that [disconnect] can stop it. If the
     * caller is cancelled instead, everything it opened is closed too.
     */
    private suspend fun exclusive(block: suspend () -> Unit) = operations.withLock {
        val job = synchronized(lock) {
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The last line of "never throw", e.g. for storage failing while saving.
                    publish(ConnectionState.Failed(FailureReason.Unreachable))
                }
            }.also { operation = it }
        }
        try {
            job.start()
            job.join()
        } catch (e: CancellationException) {
            synchronized(lock) {
                job.cancel()
                tearDown()
                mutableState.value = ConnectionState.Idle
            }
            throw e
        } finally {
            synchronized(lock) { if (operation === job) operation = null }
        }
    }

    /** Publishes [next] unless the operation running this was cancelled in the meantime. */
    private suspend fun publish(next: ConnectionState) {
        val job = currentCoroutineContext().job
        synchronized(lock) { if (job.isActive) mutableState.value = next }
    }

    private fun tearDown() {
        remote?.close()
        pairing?.close()
        remote = null
        pairing = null
        sockets.forEach { it.closeQuietly() }
        sockets.clear()
    }

    private suspend fun establish() {
        synchronized(lock) { tearDown() }
        publish(ConnectionState.Connecting)
        val certificate = ClientCertificate.load(credentials)
        if (certificate != null && credentials.get(KEY_PAIRED) != null) {
            var result = openRemote(certificate)
            if (result == RemoteResult.Refused) {
                // Bad Wi-Fi and a TV that is just waking break connections the same way, so ask twice.
                delay(settings.refusalRetryMs)
                result = openRemote(certificate)
            }
            when (result) {
                is RemoteResult.Opened -> return start(result.link)
                is RemoteResult.Failed -> return publish(ConnectionState.Failed(result.reason))
                // Pair again with the same certificate, which keeps working if this was a mistake.
                RemoteResult.Refused -> Unit
            }
        }
        pair(wrongCode = false)
    }

    private suspend fun openRemote(certificate: HeldCertificate): RemoteResult {
        val pinned = credentials.get(KEY_TV_CERTIFICATE)
        val trust = PinningTrustManager(pinned)
        val tcp = try {
            connectTcp(address.host, settings.remotePort, settings.connectTimeoutMs, sockets::add)
        } catch (_: IOException) {
            return RemoteResult.Failed(FailureReason.Unreachable)
        }
        val socket = try {
            tcp.startTls(trust, certificate)
        } catch (_: SocketTimeoutException) {
            return RemoteResult.Failed(FailureReason.Unreachable)
        } catch (_: IOException) {
            return if (trust.certificateChanged) RemoteResult.Failed(FailureReason.IdentityChanged) else RemoteResult.Refused
        }
        val link = RemoteLink(socket, mutableTextBox)
        try {
            blockingIo(socket) { link.handshake(settings.replyTimeoutMs) }
        } catch (_: ProtocolException) {
            link.close()
            return RemoteResult.Failed(FailureReason.Unsupported)
        } catch (_: SocketTimeoutException) {
            link.close()
            return RemoteResult.Failed(FailureReason.Unreachable)
        } catch (_: IOException) {
            link.close()
            // With TLS 1.3 a refused certificate only shows on the first read, before the TV
            // has said anything.
            return if (link.configured) RemoteResult.Failed(FailureReason.Unreachable) else RemoteResult.Refused
        }
        if (pinned == null) credentials.set(KEY_TV_CERTIFICATE, trust.seenFingerprint)
        return RemoteResult.Opened(link)
    }

    private suspend fun start(link: RemoteLink) {
        val job = currentCoroutineContext().job
        synchronized(lock) {
            if (!job.isActive) return link.close()
            remote = link
            mutableState.value = ConnectionState.Connected(
                Capabilities(textInput = link.features and Remote.FEATURE_IME != 0),
            )
        }
        scope.launch { listen(link) }
    }

    private fun listen(link: RemoteLink) {
        try {
            link.listen(settings.idleTimeoutMs)
        } catch (_: IOException) {
            // Closed, reset or silent for too long: all mean the TV is gone.
        }
        synchronized(lock) {
            if (remote === link) {
                remote = null
                mutableState.value = ConnectionState.Failed(FailureReason.ConnectionLost)
            }
        }
        link.close()
    }

    private suspend fun pair(wrongCode: Boolean) {
        val certificate = ClientCertificate.load(credentials) ?: ClientCertificate.create(credentials)
        val trust = PinningTrustManager(null)
        val tcp = try {
            connectTcp(address.host, settings.pairingPort, settings.connectTimeoutMs, sockets::add)
        } catch (_: IOException) {
            return publish(ConnectionState.Failed(FailureReason.Unreachable))
        }
        val socket = try {
            tcp.startTls(trust, certificate)
        } catch (_: SocketTimeoutException) {
            return publish(ConnectionState.Failed(FailureReason.Unreachable))
        } catch (_: IOException) {
            // Busy or restarting: worth another try. A TV that speaks something else says so below.
            return publish(ConnectionState.Failed(FailureReason.Unreachable))
        }
        val serverKey = trust.seenCertificate?.publicKey
            ?: return publish(ConnectionState.Failed(FailureReason.Unsupported))
        val link = PairingLink(socket, certificate, serverKey)
        val accepted = try {
            blockingIo(socket) { link.begin(settings.clientName, settings.replyTimeoutMs) }
        } catch (_: ProtocolException) {
            link.close()
            return publish(ConnectionState.Failed(FailureReason.Unsupported))
        } catch (_: IOException) {
            link.close()
            return publish(ConnectionState.Failed(FailureReason.Unreachable))
        }
        if (!accepted) {
            link.close()
            return publish(ConnectionState.Failed(FailureReason.PairingRejected))
        }
        val job = currentCoroutineContext().job
        synchronized(lock) {
            if (!job.isActive) return link.close()
            pairing = link
            mutableState.value = ConnectionState.Pairing(codeChallenge(wrongCode))
        }
        scope.launch { watch(link) }
    }

    /**
     * Waits for whatever the TV says next while its code is on screen. An answer to our secret
     * goes to [confirm]; anything else means the code is gone: the user dismissed it on the TV,
     * the TV gave up, or nobody typed it for [GoogleTvSettings.codeTimeoutMs].
     */
    private fun watch(link: PairingLink) {
        val event = link.next(settings.codeTimeoutMs)
        if (link.deliver(event)) return
        synchronized(lock) {
            if (pairing === link) {
                pairing = null
                val reason = if (event == PairingEvent.TimedOut) FailureReason.PairingTimedOut else FailureReason.PairingRejected
                mutableState.value = ConnectionState.Failed(reason)
            }
        }
        link.close()
    }

    private suspend fun confirm(code: String) {
        val link = synchronized(lock) { pairing } ?: return
        val secret = PairingSecret.compute(link.certificate.keyPair.public, link.serverKey, code)
            // The first two digits did not match: the TV still shows the same code.
            ?: return publish(ConnectionState.Pairing(codeChallenge(wrongCode = true)))
        val reply = CompletableDeferred<PairingEvent>()
        link.expect(reply)
        val event = try {
            blockingIo(link.socket) { link.write(Polo.secret(secret)) }
            withTimeoutOrNull(settings.replyTimeoutMs.toLong()) { reply.await() } ?: PairingEvent.TimedOut
        } catch (_: IOException) {
            PairingEvent.Closed
        }
        synchronized(lock) { if (pairing === link) pairing = null }
        link.close()
        when {
            event is PairingEvent.Reply && event.status == Polo.STATUS_OK && event.acknowledged -> {
                credentials.set(KEY_PAIRED, "true")
                credentials.set(KEY_TV_CERTIFICATE, null)
                when (val result = openRemote(link.certificate)) {
                    is RemoteResult.Opened -> start(result.link)
                    is RemoteResult.Failed -> publish(ConnectionState.Failed(result.reason))
                    // Refusing a certificate it has just accepted is nothing pairing again can fix.
                    RemoteResult.Refused -> publish(ConnectionState.Failed(FailureReason.Unsupported))
                }
            }
            // The TV dropped that code; asking again shows a new one.
            event is PairingEvent.Reply && event.status == Polo.STATUS_BAD_SECRET -> pair(wrongCode = true)
            event == PairingEvent.TimedOut -> publish(ConnectionState.Failed(FailureReason.PairingTimedOut))
            else -> publish(ConnectionState.Failed(FailureReason.PairingRejected))
        }
    }

    private fun codeChallenge(wrongCode: Boolean) =
        PairingChallenge.EnterCode(PairingSecret.CODE_LENGTH, CodeAlphabet.Hexadecimal, wrongCode)

    private sealed interface RemoteResult {
        class Opened(val link: RemoteLink) : RemoteResult

        class Failed(val reason: FailureReason) : RemoteResult

        /** The TV hung up before saying anything, which is how it turns down a certificate. */
        data object Refused : RemoteResult
    }

    private companion object {
        const val KEY_PAIRED = "paired"

        /** Fingerprint of the remote port's certificate, pinned on first use after pairing. */
        const val KEY_TV_CERTIFICATE = "tv_certificate"
    }
}

/** A connection to the remote port. */
private class RemoteLink(private val socket: SSLSocket, private val textBox: MutableStateFlow<TextBox?>) {
    private val input = socket.inputStream.buffered()
    private val output = socket.outputStream.buffered()

    val ime = ImeCounters()

    @Volatile
    var features = 0
        private set

    /** True once the TV has spoken, so a refused certificate is no longer the explanation. */
    @Volatile
    var configured = false
        private set

    /** Answers the TV's opening messages until it says the remote is ready. */
    fun handshake(timeoutMs: Int) {
        socket.soTimeout = timeoutMs
        while (!handle(ProtoMessage.parse(input.readFrame()))) continue
    }

    /** Answers pings and tracks text fields until the connection fails. */
    fun listen(idleTimeoutMs: Int): Nothing {
        socket.soTimeout = idleTimeoutMs
        while (true) handle(ProtoMessage.parse(input.readFrame()))
    }

    fun write(frames: List<ByteArray>) = synchronized(output) {
        frames.forEach(output::writeFrame)
        output.flush()
    }

    fun close() = socket.closeQuietly()

    /** @return true when the TV says the remote is ready for keys. */
    private fun handle(message: ProtoMessage): Boolean {
        message.message(Remote.CONFIGURE)?.let { configure ->
            features = (configure.int(1) ?: 0) and Remote.WANTED_FEATURES
            configured = true
            write(listOf(Remote.configure(features)))
        }
        if (message.has(Remote.SET_ACTIVE)) write(listOf(Remote.setActive(features)))
        // Three unanswered pings and the TV hangs up.
        message.message(Remote.PING_REQUEST)?.let { write(listOf(Remote.pingResponse(it.long(1) ?: 0))) }
        message.message(Remote.IME_KEY_INJECT)?.let { inject ->
            val field = inject.message(2)
            ime.onKeyInject(inject.message(1)?.int(1) ?: 0, field?.int(1) ?: 0)
            textBox.value = field?.let { TextBox(it.string(FIELD_VALUE).orEmpty()) }
        }
        message.message(Remote.IME_SHOW_REQUEST)?.message(2)?.let { field ->
            ime.onShowRequest(field.int(1) ?: 0)
            val text = field.string(FIELD_VALUE).orEmpty()
            textBox.value?.let { it.text = text } ?: run { textBox.value = TextBox(text) }
        }
        message.message(Remote.IME_BATCH_EDIT)?.let { ime.onBatchEdit(it.int(1) ?: 0, it.int(2) ?: 0) }
        return message.has(Remote.START)
    }

    private companion object {
        /** `RemoteTextFieldStatus.value`. */
        const val FIELD_VALUE = 2
    }
}

/** What the TV said while its pairing code was on screen. */
private sealed interface PairingEvent {
    class Reply(val status: Int, val acknowledged: Boolean) : PairingEvent

    data object Closed : PairingEvent

    data object TimedOut : PairingEvent
}

/** A connection to the pairing port. */
private class PairingLink(val socket: SSLSocket, val certificate: HeldCertificate, val serverKey: PublicKey) {
    private val input = socket.inputStream.buffered()
    private val output = socket.outputStream.buffered()
    private val waiter = AtomicReference<CompletableDeferred<PairingEvent>?>()

    /**
     * Request, options, configuration: after the third answer the TV shows its code.
     *
     * @return false when the TV turned us down.
     * @throws ProtocolException when the TV answers out of turn.
     */
    fun begin(clientName: String, timeoutMs: Int): Boolean {
        socket.soTimeout = timeoutMs
        val steps = listOf(
            Polo.pairingRequest(clientName) to Polo.PAIRING_REQUEST_ACK,
            Polo.options() to Polo.OPTIONS,
            Polo.configuration() to Polo.CONFIGURATION_ACK,
        )
        for ((request, expected) in steps) {
            write(request)
            val reply = ProtoMessage.parse(input.readFrame())
            if (reply.int(Polo.STATUS) != Polo.STATUS_OK) return false
            if (!reply.has(expected)) throw ProtocolException("Unexpected pairing step")
        }
        return true
    }

    /** Blocks until the TV says something, closes the connection or stays silent too long. */
    fun next(timeoutMs: Int): PairingEvent = try {
        socket.soTimeout = timeoutMs
        val reply = ProtoMessage.parse(input.readFrame())
        PairingEvent.Reply(reply.int(Polo.STATUS) ?: 0, reply.has(Polo.SECRET_ACK))
    } catch (_: SocketTimeoutException) {
        PairingEvent.TimedOut
    } catch (_: IOException) {
        PairingEvent.Closed
    }

    /** Routes the next event to [reply] instead of treating it as the end of pairing. */
    fun expect(reply: CompletableDeferred<PairingEvent>) = waiter.set(reply)

    fun deliver(event: PairingEvent): Boolean = waiter.getAndSet(null)?.complete(event) != null

    fun write(message: ByteArray) = synchronized(output) {
        output.writeFrame(message)
        output.flush()
    }

    fun close() = socket.closeQuietly()
}
