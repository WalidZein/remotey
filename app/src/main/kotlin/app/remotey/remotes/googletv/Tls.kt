package app.remotey.remotes.googletv

import app.remotey.core.Credentials
import app.remotey.net.PinningTrustManager
import java.io.Closeable
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * The phone's identity towards one TV. The TV remembers the certificate when pairing and lets
 * only that certificate in afterwards.
 *
 * Real TVs accept any self-signed RSA certificate: Home Assistant uses its own name as the only
 * subject field, androidtv-remote fills in placeholder fields, and neither adds anything else.
 * RSA is required because the pairing secret hashes the key's modulus and exponent.
 */
internal object ClientCertificate {
    private const val KEY = "client_certificate"

    suspend fun load(credentials: Credentials): HeldCertificate? = credentials.get(KEY)?.let { pem ->
        try {
            HeldCertificate.decode(pem)
        } catch (_: IllegalArgumentException) {
            null // Damaged: pairing again replaces it.
        }
    }

    suspend fun create(credentials: Credentials): HeldCertificate {
        val now = System.currentTimeMillis()
        val certificate = HeldCertificate.Builder()
            .commonName("Remotey")
            .organizationalUnit("Remotey")
            .rsa2048()
            // A day early, because the TV's clock may be behind the phone's.
            .validityInterval(now - TimeUnit.DAYS.toMillis(1), now + TimeUnit.DAYS.toMillis(VALID_DAYS))
            .serialNumber(BigInteger(63, SecureRandom()))
            .build()
        credentials.set(KEY, certificate.certificatePem() + certificate.privateKeyPkcs8Pem())
        return certificate
    }

    private const val VALID_DAYS = 20L * 365
}

/**
 * Runs blocking socket work on an I/O thread. Socket calls ignore coroutine cancellation, so
 * cancelling closes [resource], which makes the call fail and frees the thread at once.
 */
internal suspend fun <T> blockingIo(resource: Closeable, block: () -> T): T = coroutineScope {
    val work = async(Dispatchers.IO) { block() }
    try {
        work.await()
    } catch (e: CancellationException) {
        resource.closeQuietly()
        throw e
    }
}

/**
 * @param timeoutMs also bounds every read until the caller sets its own, so a device that accepts
 *   connections but never answers cannot stall a TLS handshake.
 * @throws IOException when nothing answers on [port].
 */
internal suspend fun connectTcp(host: String, port: Int, timeoutMs: Int, track: (Socket) -> Unit): Socket {
    val socket = Socket()
    track(socket)
    blockingIo(socket) {
        socket.tcpNoDelay = true
        socket.soTimeout = timeoutMs
        socket.connect(InetSocketAddress(host, port), timeoutMs)
    }
    return socket
}

/** @throws IOException when the TLS handshake fails, for example because the TV refused [client]. */
internal suspend fun Socket.startTls(trust: PinningTrustManager, client: HeldCertificate?): SSLSocket {
    val keyManagers = listOfNotNull(client?.let { HandshakeCertificates.Builder().heldCertificate(it).build().keyManager })
    val host = inetAddress.hostAddress
    val tls = trust.sslContext(*keyManagers.toTypedArray()).socketFactory.createSocket(this, host, port, true) as SSLSocket
    blockingIo(tls) { tls.startHandshake() }
    return tls
}

internal fun Closeable.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
        // Already closed or broken; either way it is gone.
    }
}
