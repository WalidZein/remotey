package app.remotey.core

import kotlinx.coroutines.flow.Flow

/** Finds TVs of one brand on the local network. Must not throw; no network means no results. */
interface DeviceDiscovery {

    /**
     * Emits TVs as they answer and keeps listening until the collector cancels. Emitting the same
     * [DiscoveredTv.id] again updates it, so emit early and refine the name later.
     */
    fun discover(): Flow<DiscoveredTv>

    /** Checks whether the device at [host] is a TV of this brand. Returns within a few seconds. */
    suspend fun identify(host: String): DiscoveredTv?
}

/**
 * @param id stays the same when the TV gets a new IP address: a serial number, UUID or MAC,
 *   never the host. Must be identical from [DeviceDiscovery.discover] and
 *   [DeviceDiscovery.identify]. No brand prefix is needed.
 * @param name the name the owner gave the TV when there is one, e.g. "Living Room TV".
 * @param mac used to wake the TV over the network, as `aa:bb:cc:dd:ee:ff`.
 */
data class DiscoveredTv(
    val id: String,
    val brandId: String,
    val name: String,
    val host: String,
    val model: String? = null,
    val mac: String? = null,
)

/** Network tools handed to discoveries, so brands never touch Android APIs directly. */
interface DiscoveryTools {
    val ssdp: SsdpClient
    val mdns: MdnsClient
}

interface SsdpClient {
    /** Sends M-SEARCH for [searchTarget] repeatedly and emits each reply until cancelled. */
    fun search(searchTarget: String): Flow<SsdpReply>
}

/** @param headers names are lowercase. */
data class SsdpReply(val host: String, val headers: Map<String, String>) {
    val location: String? get() = headers["location"]
    val usn: String? get() = headers["usn"]
}

interface MdnsClient {
    /** Browses and resolves [serviceType], e.g. `_androidtvremote2._tcp`, until cancelled. */
    fun browse(serviceType: String): Flow<MdnsService>
}

data class MdnsService(val name: String, val host: String, val port: Int, val txt: Map<String, String>)
