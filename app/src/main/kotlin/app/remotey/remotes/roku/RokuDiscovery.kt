package app.remotey.remotes.roku

import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.net.LanHttp
import app.remotey.net.getOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Finds Rokus by their SSDP service. The reply carries no name, so each one is asked for its
 * details before it is shown.
 */
class RokuDiscovery(
    private val tools: DiscoveryTools,
    private val port: Int = ECP_PORT,
    client: OkHttpClient = LanHttp.client,
) : DeviceDiscovery {

    private val http = client.newBuilder()
        .callTimeout(IDENTIFY_SECONDS, TimeUnit.SECONDS)
        .build()

    override fun discover(): Flow<DiscoveredTv> = channelFlow {
        val asked = ConcurrentHashMap.newKeySet<String>()
        tools.ssdp.search(SEARCH_TARGET).collect { reply ->
            // The sender's address, not LOCATION, which anything on the network could forge.
            if (asked.add(reply.host)) {
                launch {
                    // A Roku that could not answer is asked again when it next replies.
                    val tv = identify(reply.host)
                    if (tv != null) send(tv) else asked.remove(reply.host)
                }
            }
        }
    }

    override suspend fun identify(host: String): DiscoveredTv? {
        val xml = http.getOrNull("http://$host:$port/query/device-info") ?: return null
        val info = RokuDeviceInfo.parse(xml) ?: return null
        return DiscoveredTv(
            id = info.id,
            brandId = RokuTv.id,
            name = info.name,
            host = host,
            model = info.model,
            mac = info.mac,
        )
    }

    private companion object {
        const val SEARCH_TARGET = "roku:ecp"
        const val IDENTIFY_SECONDS = 3L
    }
}
