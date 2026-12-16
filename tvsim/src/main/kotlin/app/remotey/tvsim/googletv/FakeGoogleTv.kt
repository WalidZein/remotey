package app.remotey.tvsim.googletv

import app.remotey.tvsim.FakeTv
import java.io.Closeable
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * A Chromecast with Google TV running the Android TV Remote Service.
 *
 * Built from the protocol as documented by the Aymkdn wiki ("Google TV (aka Android TV) Remote
 * Control (v2)"), Google's polo.proto and the remotemessage.proto shared by androidtv-remote and
 * androidtvremote2, plus behaviour reported against real TVs in androidtvremote2's issues:
 * - Pairing port: TLS with a client certificate of any RSA key, then request → options →
 *   configuration → secret. The six hex digits shown are the secret hash's first byte plus a
 *   random two-byte nonce. A wrong secret is answered with status 402 and the session ends.
 * - Remote port: only certificates that completed pairing get through the TLS handshake. The TV
 *   speaks first (configure), pings every few seconds and hangs up after three missed pongs.
 * - Text edits only land with the keyboard and field counters the TV last announced, and are
 *   committed at the cursor; the TV then echoes the field with a new field counter.
 */
class FakeGoogleTv(
    private val host: String,
    private val requestedPairingPort: Int,
    private val requestedRemotePort: Int,
    private val pingIntervalMs: Long,
) : FakeTv {

    /** On the real ports, pinging every 5 seconds like a real TV. */
    constructor() : this("0.0.0.0", 6467, 6466, 5_000)

    override val name = "Google TV"
    val model = "Chromecast"
    val mac = "3C:5A:B4:12:34:56"

    private val lock = Any()
    private val random = SecureRandom()
    private val threads: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "fake-googletv-ping").apply { isDaemon = true }
    }
    private val servers = CopyOnWriteArrayList<SSLServerSocket>()
    private val remotes = CopyOnWriteArrayList<RemoteConnection>()

    @Volatile
    private var identity = newIdentity()
    private val pairedClients = mutableSetOf<String>()
    private var pairingSocket: Socket? = null

    @Volatile
    var pairingCode: String? = null
        private set

    /** While true the TV neither pings nor answers, like one that froze without closing sockets. */
    @Volatile
    var silent = false

    /** How many of the next connections to drop during the handshake, as bad Wi-Fi does. */
    @Volatile
    var handshakesToBreak = 0

    @Volatile
    var isOn = true
        private set

    private val keys = mutableListOf<Int>()
    private val links = mutableListOf<String>()
    private val submissions = mutableListOf<String>()
    private var focused: TextField? = null
    private var keyboardCounter = 2
    private var fieldCounter = 60

    val pairingPort: Int get() = servers[0].localPort
    val remotePort: Int get() = servers[1].localPort

    /** Key codes pressed, in order. */
    val pressedKeys: List<Int> get() = synchronized(lock) { keys.toList() }

    val launchedLinks: List<String> get() = synchronized(lock) { links.toList() }

    /** The focused field's text, or null when no field is focused. */
    val text: String? get() = synchronized(lock) { focused?.value }

    /** Texts submitted with Enter. */
    val submittedTexts: List<String> get() = synchronized(lock) { submissions.toList() }

    val connectedRemotes: Int get() = remotes.count { !it.socket.isClosed && it.active }

    val pairedDevices: Int get() = synchronized(lock) { pairedClients.size }

    /** What the TV presents on both ports. */
    val certificate: X509Certificate get() = identity.held.certificate

    override val activity
        get() = mapOf("code on screen" to pairingCode, "key" to pressedKeys, "link" to launchedLinks, "text" to text)

    override val actions: Map<String, () -> Unit>
        get() = mapOf(
            "keyboard" to { focusTextField() },
            "dismiss" to { dismissPairing() },
            "drop" to ::dropConnections,
            "forget" to ::forgetPairedDevices,
            "reset" to ::reset,
        )

    override fun start() {
        val address = InetAddress.getByName(host)
        val ports = listOf(
            Triple(requestedPairingPort, AnyRsaClient, ::pairingSession),
            Triple(requestedRemotePort, PairedClients(), ::remoteSession),
        )
        ports.forEach { (port, trust, session) ->
            val context = SSLContext.getInstance("TLS").apply { init(arrayOf(CurrentIdentity()), arrayOf(trust), null) }
            val server = context.serverSocketFactory.createServerSocket(port, 16, address) as SSLServerSocket
            server.needClientAuth = true
            servers += server
            thread(name = "fake-googletv-accept-${server.localPort}", isDaemon = true) {
                while (!server.isClosed) {
                    val socket = try {
                        server.accept() as SSLSocket
                    } catch (_: IOException) {
                        break
                    }
                    thread(name = "fake-googletv-session", isDaemon = true) { session(socket) }
                }
            }
        }
        threads.scheduleWithFixedDelay(::pingAll, pingIntervalMs, pingIntervalMs, TimeUnit.MILLISECONDS)
    }

    override fun close() {
        threads.shutdownNow()
        servers.forEach { it.closeQuietly() }
        dropConnections()
        synchronized(lock) { pairingSocket?.closeQuietly() }
    }

    /** The user pressed Back on the pairing screen. */
    fun dismissPairing() = synchronized(lock) {
        pairingCode = null
        pairingSocket?.closeQuietly()
    }

    /** Wi-Fi dropped or the TV rebooted. */
    fun dropConnections() = remotes.forEach { it.socket.closeQuietly() }

    /** "Clear storage" on the remote service: every phone has to pair again. */
    fun forgetPairedDevices() {
        synchronized(lock) { pairedClients.clear() }
        dropConnections()
    }

    /** A factory reset: a new certificate, and nobody is paired. */
    fun reset() {
        identity = newIdentity()
        forgetPairedDevices()
    }

    /** Opens a keyboard on the TV, as a search box does when selected. */
    fun focusTextField(value: String = "", label: String = "Search movies, shows, apps and more") {
        val update = synchronized(lock) {
            keyboardCounter++
            fieldCounter += 7
            focused = TextField(value, value.length, label, fieldCounter)
            imeKeyInject()
        }
        remotes.forEach { it.send(update) }
    }

    // ---- Pairing port ------------------------------------------------------------------------

    private fun pairingSession(socket: SSLSocket) = socket.use {
        val client = try {
            socket.startHandshake()
            socket.session.peerCertificates.first() as X509Certificate
        } catch (_: IOException) {
            return
        }
        synchronized(lock) {
            pairingSocket?.closeQuietly() // A new pairing replaces the one on screen.
            pairingSocket = socket
            pairingCode = null
        }
        var expected = PAIRING_REQUEST
        var secret: ByteArray? = null
        try {
            while (true) {
                val message = Decoded.decode(socket.inputStream.readMessage() ?: return)
                // proto2 required fields of OuterMessage.
                if (message.int(1) == null || message.int(2) == null) return reply(socket, STATUS_ERROR)
                if (message.int(2) != STATUS_OK.toLong()) return
                when {
                    expected == PAIRING_REQUEST && message.nested(PAIRING_REQUEST)?.text(1) != null -> {
                        reply(socket, STATUS_OK) { nested(PAIRING_REQUEST_ACK) { text(1, model) } }
                        expected = OPTIONS
                    }
                    expected == OPTIONS && message.has(OPTIONS) -> {
                        val options = message.nested(OPTIONS)!!
                        val encodings = options.allNested(1) + options.allNested(2)
                        if (encodings.any { it.int(1) == null || it.int(2) == null }) return reply(socket, STATUS_ERROR)
                        reply(socket, STATUS_OK) {
                            nested(OPTIONS) { nested(2) { int(1, HEXADECIMAL); int(2, CODE_LENGTH) }; int(3, ROLE_INPUT) }
                        }
                        expected = CONFIGURATION
                    }
                    expected == CONFIGURATION && message.has(CONFIGURATION) -> {
                        val configuration = message.nested(CONFIGURATION)!!
                        val encoding = configuration.nested(1)
                        if (encoding?.int(1) != HEXADECIMAL || encoding.int(2) != CODE_LENGTH || configuration.int(2) == null) {
                            return reply(socket, STATUS_BAD_CONFIGURATION)
                        }
                        val nonce = ByteArray(2).also(random::nextBytes)
                        secret = secretFor(client, nonce)
                        reply(socket, STATUS_OK) { nested(CONFIGURATION_ACK) { } }
                        pairingCode = (byteArrayOf(secret[0]) + nonce).joinToString("") { "%02X".format(it) }
                        expected = SECRET
                    }
                    expected == SECRET && message.nested(SECRET)?.bytes(1) != null -> {
                        pairingCode = null
                        if (!message.nested(SECRET)!!.bytes(1)!!.contentEquals(secret)) return reply(socket, STATUS_BAD_SECRET)
                        synchronized(lock) { pairedClients += fingerprint(client) }
                        reply(socket, STATUS_OK) { nested(SECRET_ACK) { bytes(1, secret!!) } }
                        expected = DONE
                    }
                    else -> return reply(socket, STATUS_ERROR)
                }
            }
        } catch (_: MalformedException) {
            reply(socket, STATUS_ERROR)
        } catch (_: IOException) {
            // The phone went away.
        } finally {
            synchronized(lock) {
                if (pairingSocket === socket) {
                    pairingSocket = null
                    pairingCode = null
                }
            }
        }
    }

    private fun secretFor(client: X509Certificate, nonce: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (key in listOf(client.publicKey, identity.held.certificate.publicKey)) {
            key as RSAPublicKey
            digest.update(key.modulus.magnitude())
            digest.update(key.publicExponent.magnitude())
        }
        digest.update(nonce)
        return digest.digest()
    }

    private fun reply(socket: Socket, status: Int, body: Fields.() -> Unit = {}) {
        try {
            socket.outputStream.writeMessage(Fields.encode { int(1, 2); int(2, status.toLong()); body() })
        } catch (_: IOException) {
            // Closing anyway.
        }
    }

    // ---- Remote port -------------------------------------------------------------------------

    private fun remoteSession(socket: SSLSocket) {
        if (handshakesToBreak > 0) {
            handshakesToBreak--
            return socket.closeQuietly()
        }
        val connection = RemoteConnection(socket)
        try {
            socket.startHandshake()
            remotes += connection
            connection.send(Fields.encode {
                nested(CONFIGURE) {
                    int(1, TV_FEATURES)
                    nested(2) {
                        text(1, model); text(2, "Google"); int(3, 1); text(4, "1")
                        text(5, "com.google.android.tv.remote.service"); text(6, "5.2.473254133")
                    }
                }
            })
            while (true) {
                val bytes = socket.inputStream.readMessage() ?: break
                if (!silent) connection.handle(Decoded.decode(bytes))
            }
        } catch (_: MalformedException) {
            // A real TV drops a connection that sends garbage.
        } catch (_: IOException) {
            // Refused certificate, or the phone went away.
        } finally {
            remotes -= connection
            socket.closeQuietly()
        }
    }

    private fun pingAll() {
        if (silent) return
        remotes.filter { it.active }.forEach { it.ping() }
    }

    private inner class RemoteConnection(val socket: SSLSocket) {
        @Volatile
        var active = false
        private var configured = false
        private var unanswered = 0
        private var pings = 0L

        fun send(message: ByteArray) {
            try {
                synchronized(this) { socket.outputStream.writeMessage(message) }
            } catch (_: IOException) {
                socket.closeQuietly()
            }
        }

        fun ping() {
            val count = synchronized(this) {
                if (unanswered >= 3) return socket.closeQuietly()
                unanswered++
                ++pings
            }
            send(Fields.encode { nested(PING_REQUEST) { int(1, count); int(2, count) } })
        }

        fun handle(message: Decoded) {
            when {
                !configured -> {
                    if (message.nested(CONFIGURE)?.int(1) == null) throw MalformedException("Expected remote_configure first")
                    configured = true
                    send(Fields.encode { nested(SET_ACTIVE) { } })
                }
                !active -> {
                    if (!message.has(SET_ACTIVE)) throw MalformedException("Expected remote_set_active")
                    active = true
                    val greeting = synchronized(lock) {
                        // The wiki notes these arrive in no fixed order.
                        listOf(
                            imeKeyInject(),
                            // Sony and Chromecast send these too; edits that use them are ignored.
                            Fields.encode { nested(IME_BATCH_EDIT) { int(1, 1); int(2, 3) } },
                            Fields.encode { nested(START) { int(1, if (isOn) 1 else 0) } },
                            Fields.encode { nested(VOLUME) { text(3, model); int(6, 100); int(7, 25) } },
                        )
                    }
                    greeting.forEach(::send)
                }
                message.has(PING_RESPONSE) -> synchronized(this) { unanswered = 0 }
                message.has(KEY_INJECT) -> key(message.nested(KEY_INJECT)!!)
                message.has(IME_BATCH_EDIT) -> edit(message.nested(IME_BATCH_EDIT)!!)
                message.has(APP_LINK) -> message.nested(APP_LINK)!!.text(1)?.let { link -> synchronized(lock) { links += link } }
            }
        }

        private fun key(inject: Decoded) {
            val code = inject.int(1)?.toInt() ?: return
            val direction = inject.int(2) ?: return
            // proto3 enums: unknown values are dropped, and END_LONG only finishes a press.
            if (code !in 1..MAX_KEY_CODE || direction !in listOf(START_LONG, SHORT)) return
            val updates = synchronized(lock) {
                keys += code
                when (code) {
                    KEYCODE_POWER -> {
                        isOn = !isOn
                        listOf(Fields.encode { nested(START) { int(1, if (isOn) 1 else 0) } })
                    }
                    KEYCODE_DEL -> focused?.let { it.deleteBeforeCursor(); listOf(echo()) }.orEmpty()
                    KEYCODE_ENTER -> {
                        focused?.let { submissions += it.value }
                        emptyList()
                    }
                    else -> emptyList()
                }
            }
            updates.forEach(::send)
        }

        private fun edit(batch: Decoded) {
            val echo = synchronized(lock) {
                val field = focused ?: return
                // Counters from another field, or the batch-edit ones, are ignored (androidtvremote2 #51).
                if ((batch.int(1) ?: 0L) != keyboardCounter.toLong()) return
                if ((batch.int(2) ?: 0L) !in field.firstCounter.toLong()..fieldCounter.toLong()) return
                batch.allNested(3).forEach { edit ->
                    val text = edit.nested(2)?.text(3)
                    if (edit.int(1) == 1L && text != null) field.insertAtCursor(text)
                }
                echo()
            }
            send(echo)
        }
    }

    /** Must hold [lock]. */
    private fun imeKeyInject(): ByteArray {
        val field = focused
        return Fields.encode {
            nested(IME_KEY_INJECT) {
                nested(1) {
                    if (field != null) int(1, keyboardCounter.toLong())
                    text(12, if (field != null) LAUNCHER else "com.google.android.youtube.tv")
                }
                if (field != null) {
                    nested(2) {
                        int(1, fieldCounter.toLong())
                        if (field.value.isNotEmpty()) text(2, field.value)
                        int(5, 1)
                        text(6, field.label)
                    }
                }
            }
        }
    }

    /** Must hold [lock]. Every echo carries a new field counter. */
    private fun echo(): ByteArray {
        val field = focused!!
        fieldCounter += 3
        return Fields.encode {
            nested(IME_SHOW_REQUEST) {
                nested(2) {
                    int(1, fieldCounter.toLong())
                    text(2, field.value)
                    int(3, field.cursor.toLong())
                    int(4, field.cursor.toLong())
                    int(5, 1)
                    text(6, field.label)
                }
            }
        }
    }

    /** [firstCounter] is the field counter announced when it got focus; echoes count up from it. */
    private class TextField(var value: String, var cursor: Int, val label: String, val firstCounter: Int) {
        fun insertAtCursor(text: String) {
            value = value.substring(0, cursor) + text + value.substring(cursor)
            cursor += text.length
        }

        fun deleteBeforeCursor() {
            if (cursor == 0) return
            val start = value.offsetByCodePoints(cursor, -1)
            value = value.removeRange(start, cursor)
            cursor = start
        }
    }

    private class Identity(val held: HeldCertificate) {
        val keyManager: X509KeyManager = HandshakeCertificates.Builder().heldCertificate(held).build().keyManager
    }

    /** The TV's certificate, as the remote service builds its subject: product, device, model and MAC. */
    private fun newIdentity() = Identity(
        HeldCertificate.Builder()
            .commonName("atvremote/sabrina/sabrina/$model/$mac")
            .rsa2048()
            .build(),
    )

    /** Follows [identity], so [reset] takes effect without reopening the ports. */
    private inner class CurrentIdentity : X509KeyManager {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            identity.keyManager.getServerAliases(keyType, issuers)
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
            identity.keyManager.chooseServerAlias(keyType, issuers, socket)
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = identity.keyManager.getCertificateChain(alias)
        override fun getPrivateKey(alias: String?): PrivateKey? = identity.keyManager.getPrivateKey(alias)
    }

    private object AnyRsaClient : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            if (chain.firstOrNull()?.publicKey !is RSAPublicKey) throw CertificateException("Pairing needs an RSA key")
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = throw CertificateException()
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private inner class PairedClients : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            val client = chain.firstOrNull() ?: throw CertificateException("No certificate")
            if (synchronized(lock) { fingerprint(client) !in pairedClients }) throw CertificateException("Not paired")
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = throw CertificateException()
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        // OuterMessage (polo.proto)
        const val PAIRING_REQUEST = 10
        const val PAIRING_REQUEST_ACK = 11
        const val OPTIONS = 20
        const val CONFIGURATION = 30
        const val CONFIGURATION_ACK = 31
        const val SECRET = 40
        const val SECRET_ACK = 41
        const val DONE = -1
        const val STATUS_OK = 200
        const val STATUS_ERROR = 400
        const val STATUS_BAD_CONFIGURATION = 401
        const val STATUS_BAD_SECRET = 402
        const val HEXADECIMAL = 3L
        const val CODE_LENGTH = 6L
        const val ROLE_INPUT = 1L

        // RemoteMessage (remotemessage.proto)
        const val CONFIGURE = 1
        const val SET_ACTIVE = 2
        const val PING_REQUEST = 8
        const val PING_RESPONSE = 9
        const val KEY_INJECT = 10
        const val IME_KEY_INJECT = 20
        const val IME_BATCH_EDIT = 21
        const val IME_SHOW_REQUEST = 22
        const val START = 40
        const val VOLUME = 50
        const val APP_LINK = 90

        /** PING, KEY, IME, VOICE, 16, POWER, VOLUME, APP_LINK. */
        const val TV_FEATURES = 1L or 2L or 4L or 8L or 16L or 32L or 64L or 512L
        const val START_LONG = 1L
        const val SHORT = 3L
        const val MAX_KEY_CODE = 304
        const val KEYCODE_POWER = 26
        const val KEYCODE_ENTER = 66
        const val KEYCODE_DEL = 67
        const val LAUNCHER = "com.google.android.apps.tv.launcherx"

        fun fingerprint(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

        /** Big-endian bytes without Java's sign byte, as the pairing hash wants them. */
        fun BigInteger.magnitude(): ByteArray = toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }

        fun Closeable.closeQuietly() = try {
            close()
        } catch (_: IOException) {
            // Already closed.
        }
    }
}
