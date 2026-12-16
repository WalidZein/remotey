package app.remotey.remotes.googletv

import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsService
import app.remotey.net.PinningTrustManager
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds TVs running the Android TV Remote Service, which advertises `_androidtvremote2._tcp`.
 *
 * The id is the MAC address the TV itself publishes, which is the same from both directions:
 * - mDNS carries it as the `bt` TXT record;
 * - the certificate on the pairing port carries it as the last part of the subject's common
 *   name, e.g. `CN=atvremote/darcy/darcy/SHIELD Android TV/XX:XX:XX:XX:XX:XX`.
 *
 * Home Assistant relies on exactly this: its zeroconf and manual setups both use that MAC as the
 * device's unique id. Reading the certificate needs no pairing and shows nothing on the TV.
 */
class GoogleTvDiscovery internal constructor(
    private val tools: DiscoveryTools,
    private val pairingPort: Int,
    private val timeoutMs: Int,
) : DeviceDiscovery {

    constructor(tools: DiscoveryTools) : this(tools, pairingPort = 6467, timeoutMs = 3_000)

    override fun discover(): Flow<DiscoveredTv> = tools.mdns.browse(SERVICE_TYPE).mapNotNull(::fromService)

    override suspend fun identify(host: String): DiscoveredTv? {
        val identity = readIdentity(host) ?: return null
        return DiscoveredTv(identity.id, BRAND_ID, identity.model ?: FALLBACK_NAME, host, model = identity.model)
    }

    private suspend fun fromService(service: MdnsService): DiscoveredTv? {
        val mac = normalizeMac(service.txt["bt"])
        // Without the TXT record, the certificate has the same address.
        val identity = if (mac == null) readIdentity(service.host) else null
        val id = mac ?: identity?.id ?: return null
        // The service name is the device name the owner chose, e.g. "Living Room TV".
        val name = service.name.trim().takeUnless { it.isEmpty() || IP_ADDRESS.matches(it) }
        return DiscoveredTv(id, BRAND_ID, name ?: identity?.model ?: FALLBACK_NAME, service.host, model = identity?.model)
    }

    private suspend fun readIdentity(host: String): TvIdentity? =
        withTimeoutOrNull(timeoutMs.toLong()) { readCertificate(host) }?.let(::tvIdentity)

    /** The TV sends its certificate before asking for ours, so no client certificate is needed. */
    private suspend fun readCertificate(host: String): X509Certificate? {
        val opened = mutableListOf<Socket>()
        return try {
            val trust = PinningTrustManager(null)
            val tcp = connectTcp(host, pairingPort, timeoutMs, opened::add)
            try {
                tcp.startTls(trust, client = null).closeQuietly()
            } catch (_: IOException) {
                // Expected: the TV ends the handshake when we have no certificate to show.
            }
            trust.seenCertificate
        } catch (_: IOException) {
            null
        } finally {
            opened.forEach { it.closeQuietly() }
        }
    }

    private companion object {
        const val SERVICE_TYPE = "_androidtvremote2._tcp"
        const val BRAND_ID = "googletv"
        const val FALLBACK_NAME = "Google TV"
        val IP_ADDRESS = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    }
}

/**
 * @param id the MAC address from the certificate; when a TV has none there, a hash of its public
 *   key, which lasts until the TV's remote service is reset.
 * @param model the product name from the certificate, e.g. "SHIELD Android TV".
 */
internal data class TvIdentity(val id: String, val model: String?)

/**
 * Reads the subject the Android TV Remote Service puts in its certificate. Two layouts are known
 * (from androidtvremote2):
 * - `CN=atvremote/<product>/<device>/<model>/<MAC>`
 * - `DNQ=<product>/<device>/<model>, CN=atvremote/<MAC>`
 */
internal fun tvIdentity(certificate: X509Certificate): TvIdentity {
    val subject = certificate.subjectX500Principal.getName(X500Principal.RFC2253, mapOf(DN_QUALIFIER_OID to "DNQ"))
    val attributes = rfc2253Attributes(subject)
    val commonName = attributes["CN"].orEmpty().split('/')
    val model = attributes["DNQ"]?.substringAfterLast('/')
        ?: commonName.takeIf { it.size > 2 }?.let { it[it.size - 2] }
    val id = normalizeMac(commonName.last()) ?: keyHash(certificate)
    return TvIdentity(id, model?.trim()?.takeIf { it.isNotEmpty() })
}

/** `aa:bb:cc:dd:ee:ff`, or null for anything that is not a real, unique MAC address. */
internal fun normalizeMac(text: String?): String? {
    val digits = text?.filter { it !in ":-. " }?.lowercase() ?: return null
    if (digits.length != 12 || !digits.all { it in '0'..'9' || it in 'a'..'f' }) return null
    // Android reports 02:00:00:00:00:00 to apps that may not see the real address.
    if (digits == "000000000000" || digits == "020000000000") return null
    return digits.chunked(2).joinToString(":")
}

private const val DN_QUALIFIER_OID = "2.5.4.46"

private fun keyHash(certificate: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
        .take(8).joinToString("", prefix = "key-") { "%02x".format(it) }

/**
 * Splits an RFC 2253 name, as Java prints it, into its attributes. Java escapes special characters
 * with a backslash; values it could only print as hex (`#...`) are skipped.
 */
private fun rfc2253Attributes(name: String): Map<String, String> {
    val attributes = mutableMapOf<String, String>()
    var i = 0
    while (i < name.length) {
        val equals = name.indexOf('=', i).takeIf { it >= 0 } ?: break
        val type = name.substring(i, equals).trim().uppercase()
        val value = StringBuilder()
        i = equals + 1
        while (i < name.length && name[i] != ',' && name[i] != '+') {
            if (name[i] == '\\' && i + 1 < name.length) i++
            value.append(name[i])
            i++
        }
        i++
        if (!value.startsWith("#")) attributes.putIfAbsent(type, value.toString())
    }
    return attributes
}
