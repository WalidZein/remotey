package app.remotey.remotes.samsung

import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.net.LanHttp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

/**
 * Finds Samsung TVs through SSDP and mDNS, but trusts neither: every host that answers is asked
 * for `/api/v2/`, so the id and name always come from the same place as in [identify], and
 * pre-2016 sets, which answer SSDP but have no such API, are left out.
 */
class SamsungDiscovery internal constructor(
    private val tools: DiscoveryTools,
    private val http: OkHttpClient,
    private val port: Int,
    private val identifyTimeoutMs: Long,
) : DeviceDiscovery {

    constructor(tools: DiscoveryTools) : this(tools, LanHttp.client, SamsungProtocol.HTTP_PORT, IDENTIFY_TIMEOUT_MS)

    override fun discover(): Flow<DiscoveredTv> = channelFlow {
        // Hosts that answered as something else are not asked again; silent ones may be busy.
        val settled = ConcurrentHashMap.newKeySet<String>()
        val asking = ConcurrentHashMap.newKeySet<String>()

        fun check(host: String) {
            if (host in settled || !asking.add(host)) return
            launch {
                when (val reply = ask(host)) {
                    is InfoReply.Tv -> {
                        settled += host
                        send(reply.info.toDiscovered(host))
                    }
                    InfoReply.NotSupported -> settled += host
                    InfoReply.NoAnswer -> Unit
                }
                asking -= host
            }
        }

        val hosts = listOf(
            tools.ssdp.search(REMOTE_CONTROL_RECEIVER).map { it.host },
            tools.ssdp.search(DIAL).map { it.host },
            tools.mdns.browse(MULTISCREEN).map { it.host },
        )
        hosts.forEach { source ->
            // A broken source must not stop the others.
            launch { source.catch { }.collect { check(it) } }
        }
    }

    override suspend fun identify(host: String): DiscoveredTv? =
        (ask(host) as? InfoReply.Tv)?.info?.toDiscovered(host)

    private suspend fun ask(host: String): InfoReply =
        withTimeoutOrNull(identifyTimeoutMs) { http.fetchInfo(host, port) } ?: InfoReply.NoAnswer

    private fun SamsungInfo.toDiscovered(host: String) =
        DiscoveredTv(id = id, brandId = BRAND_ID, name = name, host = host, model = model, mac = mac)

    internal companion object {
        const val BRAND_ID = "samsung"
        const val REMOTE_CONTROL_RECEIVER = "urn:samsung.com:device:RemoteControlReceiver:1"
        const val DIAL = "urn:dial-multiscreen-org:service:dial:1"
        const val MULTISCREEN = "_samsungmsf._tcp"
        private const val IDENTIFY_TIMEOUT_MS = 3_000L
    }
}
