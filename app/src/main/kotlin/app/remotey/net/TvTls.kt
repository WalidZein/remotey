package app.remotey.net

import android.annotation.SuppressLint
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * TLS for TVs, which all use self-signed certificates that no authority vouches for.
 *
 * Instead of trusting everything forever, the certificate seen while pairing is remembered and
 * any other certificate is refused afterwards, so another device cannot pose as a paired TV.
 *
 * @param expectedFingerprint from an earlier pairing, or null to accept and record whatever the
 *   TV presents.
 */
@SuppressLint("CustomX509TrustManager") // See above: pinning is stricter than the system check here.
class PinningTrustManager(private val expectedFingerprint: String?) : X509TrustManager {

    @Volatile
    var seenCertificate: X509Certificate? = null
        private set

    val seenFingerprint: String? get() = seenCertificate?.let(::fingerprint)

    /** Whether a connection was refused for this, which means "pair again" and not "unreachable". */
    @Volatile
    var certificateChanged = false
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        val certificate = chain.firstOrNull() ?: throw CertificateException("The TV sent no certificate")
        if (expectedFingerprint != null && fingerprint(certificate) != expectedFingerprint) {
            certificateChanged = true
            throw CertificateException("The TV's certificate changed since it was paired")
        }
        seenCertificate = certificate
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
        throw CertificateException("Not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun sslContext(vararg keyManagers: KeyManager): SSLContext =
        SSLContext.getInstance("TLS").apply { init(keyManagers, arrayOf(this@PinningTrustManager), null) }

    private companion object {
        fun fingerprint(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
    }
}

/** A client for one TV's self-signed HTTPS or WSS endpoint. */
fun OkHttpClient.trusting(trust: PinningTrustManager): OkHttpClient = newBuilder()
    .sslSocketFactory(trust.sslContext().socketFactory, trust)
    // TV certificates are never issued for an IP address; the pinned fingerprint identifies the TV.
    .hostnameVerifier(HostnameVerifier { _, _ -> true })
    .build()
