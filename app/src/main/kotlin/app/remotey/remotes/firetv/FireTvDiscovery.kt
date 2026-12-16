package app.remotey.remotes.firetv

import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.SsdpReply
import app.remotey.net.LanHttp
import app.remotey.net.Xml
import app.remotey.net.await
import app.remotey.net.cappedText
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Finds Fire TVs the way Amazon's own app does: a DIAL search over SSDP, then the UPnP description
 * each answer points to. Many TVs and speakers answer DIAL, so the description decides.
 *
 * Fire TVs also announce `_amzn-wplay._tcp` over mDNS. Its TXT record carries an id that nobody
 * has shown to match the description's, so an mDNS answer only says where to look.
 */
class FireTvDiscovery internal constructor(
    private val tools: DiscoveryTools,
    private val http: OkHttpClient,
    private val descriptionPort: Int,
    private val identifyTimeoutMs: Long,
) : DeviceDiscovery {

    constructor(tools: DiscoveryTools) : this(tools, LanHttp.client, FireTvApi.DESCRIPTION_PORT, IDENTIFY_TIMEOUT_MS)

    private sealed interface Outcome {
        data class Found(val tv: DiscoveredTv) : Outcome

        /** Something else, e.g. another brand's TV. */
        data object Other : Outcome

        /** No answer this time; a later search reply may do better. */
        data object NoAnswer : Outcome
    }

    override fun discover(): Flow<DiscoveredTv> = channelFlow {
        val handled = ConcurrentHashMap.newKeySet<String>()
        launch {
            tools.ssdp.search(FireTvApi.DIAL_SEARCH_TARGET).collect { reply ->
                val location = reply.location ?: return@collect
                if (handled.add(location)) launch { if (report(describe(reply))) handled.remove(location) }
            }
        }
        launch {
            tools.mdns.browse(FireTvApi.MDNS_SERVICE).collect { service ->
                if (handled.add(service.host)) {
                    launch { identify(service.host, service.txt["n"])?.let { send(it) } ?: handled.remove(service.host) }
                }
            }
        }
    }

    /** Sends a find and returns true when the device should be asked again later. */
    private suspend fun ProducerScope<DiscoveredTv>.report(outcome: Outcome): Boolean {
        if (outcome is Outcome.Found) send(outcome.tv)
        return outcome == Outcome.NoAnswer
    }

    override suspend fun identify(host: String): DiscoveredTv? = identify(host, ownerName = null)

    /** Asks by SSDP, which every Fire TV answers, and directly at the address older ones use. */
    private suspend fun identify(host: String, ownerName: String?): DiscoveredTv? = withTimeoutOrNull(identifyTimeoutMs) {
        channelFlow {
            launch {
                tools.ssdp.search(FireTvApi.DIAL_SEARCH_TARGET).collect { reply ->
                    if (reply.host == host) (describe(reply, ownerName) as? Outcome.Found)?.let { send(it.tv) }
                }
            }
            launch {
                val outcome = describe(host, "http://$host:$descriptionPort/dd.xml", usn = null, mac = null, ownerName)
                (outcome as? Outcome.Found)?.let { send(it.tv) }
            }
        }.firstOrNull()
    }

    private suspend fun describe(reply: SsdpReply, ownerName: String? = null): Outcome {
        val location = reply.location ?: return Outcome.Other
        return describe(reply.host, location, reply.usn, mac(reply.headers["wakeup"]), ownerName)
    }

    private suspend fun describe(host: String, location: String, usn: String?, mac: String?, ownerName: String?): Outcome {
        // A reply could point anywhere; only the device itself is asked about itself.
        if (location.toHttpUrlOrNull()?.host != host) return Outcome.Other
        val (xml, applicationUrl) = fetch(location) ?: return Outcome.NoAnswer
        val manufacturer = Xml.text(xml, "manufacturer")
        val model = Xml.text(xml, "modelName")
        val id = Xml.text(xml, "UDN") ?: usn?.substringBefore("::")
        if (id == null || !isFireTv(host, manufacturer, model, applicationUrl)) return Outcome.Other
        return Outcome.Found(
            DiscoveredTv(
                id = id.removePrefix("uuid:").lowercase(),
                brandId = FireTv.id,
                name = Xml.text(xml, "friendlyName") ?: ownerName ?: FALLBACK_NAME,
                host = host,
                model = model,
                mac = mac,
            ),
        )
    }

    /**
     * Every Fire TV model code starts with AFT, including Fire TV Edition TVs sold under other
     * makers' names. Other Amazon devices such as Echo Shows also answer DIAL, so an Amazon device
     * without that code counts only when it has the remote app Amazon's own app looks for.
     */
    private suspend fun isFireTv(host: String, manufacturer: String?, model: String?, applicationUrl: String?): Boolean {
        if (model?.startsWith(FIRE_TV_MODEL_PREFIX) == true) return true
        if (manufacturer?.contains(AMAZON, ignoreCase = true) != true) return false
        val apps = applicationUrl?.takeIf { it.toHttpUrlOrNull()?.host == host } ?: "http://$host:${FireTvApi.DIAL_PORT}/apps/"
        return fetch(apps.removeSuffix("/") + "/" + FireTvApi.DIAL_APP) != null
    }

    /** The body and DIAL `Application-URL` header of a successful GET, or null. */
    private suspend fun fetch(url: String): Pair<String, String?>? = try {
        http.newCall(Request.Builder().url(url).build()).await().use { response ->
            if (!response.isSuccessful) {
                null
            } else {
                val body = runInterruptible(Dispatchers.IO) { response.cappedText() }
                body?.let { it to response.header("Application-URL") }
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    internal companion object {
        private const val FALLBACK_NAME = "Fire TV"
        private const val FIRE_TV_MODEL_PREFIX = "AFT"
        private const val AMAZON = "Amazon"
        private const val IDENTIFY_TIMEOUT_MS = 3_000L

        private val MAC = Regex("MAC=([0-9a-f]{2}(?::[0-9a-f]{2}){5})", RegexOption.IGNORE_CASE)

        /** From the `WAKEUP: MAC=…;Timeout=…` header some Fire TVs add to their reply. */
        fun mac(wakeup: String?): String? = wakeup?.let { MAC.find(it)?.groupValues?.get(1)?.lowercase() }
    }
}
