package app.remotey.remotes.lg

import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import app.remotey.net.LanHttp
import app.remotey.net.UdpSsdpClient
import app.remotey.net.fetchDeviceDescription
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * Finds webOS TVs by the SSDP service they announce for phone apps. Only LG TVs offer it, so other
 * brands never answer. The id is the UUID in the reply's USN, the same UUID as the UDN in the
 * TV's UPnP description, and it does not change with the TV's address.
 *
 * @param unicast an SSDP client that asks one address directly, for networks that drop multicast,
 *   which is exactly when people type an address by hand.
 */
class LgDiscovery internal constructor(
    private val tools: DiscoveryTools,
    private val http: OkHttpClient,
    private val unicast: (host: String) -> SsdpClient,
    private val replyMs: Long = 2_000,
    private val describeMs: Long = 1_000,
) : DeviceDiscovery {

    constructor(tools: DiscoveryTools) :
        this(tools, LanHttp.client, { host -> UdpSsdpClient(InetSocketAddress(host, SSDP_PORT)) })

    override fun discover(): Flow<DiscoveredTv> = channelFlow {
        val described = mutableMapOf<String, String>()
        tools.ssdp.search(SEARCH_TARGET).collect { reply ->
            val id = reply.uuid ?: return@collect
            // Every search round brings the same replies again; describe a TV once per address.
            if (described.put(id, reply.host) == reply.host) return@collect
            launch { describe(id, reply)?.let { send(it) } }
        }
    }

    override suspend fun identify(host: String): DiscoveredTv? = withContext(Dispatchers.IO) {
        val address = try {
            withTimeoutOrNull(replyMs) { runInterruptible { InetAddress.getByName(host).hostAddress } }
        } catch (_: UnknownHostException) {
            null
        } ?: return@withContext null
        val reply = withTimeoutOrNull(replyMs) {
            merge(unicast(address).search(SEARCH_TARGET), tools.ssdp.search(SEARCH_TARGET))
                .first { it.host == address && it.uuid != null }
        } ?: return@withContext null
        describe(checkNotNull(reply.uuid), reply, describeMs)?.copy(host = host)
    }

    /** Returns null for a device whose description says it is not an LG. */
    private suspend fun describe(id: String, reply: SsdpReply, timeoutMs: Long? = null): DiscoveredTv? {
        // Only ever ask the device that replied, whatever host its LOCATION names.
        val location = reply.location?.toHttpUrlOrNull()?.newBuilder()?.host(reply.host)?.build()?.toString()
        val description = location?.let {
            if (timeoutMs == null) http.fetchDeviceDescription(it) else withTimeoutOrNull(timeoutMs) { http.fetchDeviceDescription(it) }
        }
        if (description?.manufacturer?.contains("LG", ignoreCase = true) == false) return null
        return DiscoveredTv(
            id = id,
            brandId = LgTv.id,
            name = description?.friendlyName ?: FALLBACK_NAME,
            host = reply.host,
            model = description?.modelName,
        )
    }

    internal companion object {
        const val SEARCH_TARGET = "urn:lge-com:service:webos-second-screen:1"
        private const val SSDP_PORT = 1900
        private const val FALLBACK_NAME = "LG TV"

        /** `uuid:<id>::urn:...` → `<id>`, lowercase so both paths agree on it. */
        val SsdpReply.uuid: String?
            get() = usn?.substringBefore("::")?.trim()
                ?.takeIf { it.startsWith("uuid:", ignoreCase = true) }
                ?.drop(5)?.trim()?.lowercase()
                ?.takeIf { it.isNotEmpty() }
    }
}
