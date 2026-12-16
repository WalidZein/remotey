package app.remotey.core

import androidx.annotation.StringRes

/**
 * Everything the app needs to know about one kind of TV. Adding a brand means writing one of
 * these and listing it in [app.remotey.remotes.TvBrands]; see docs/ADDING_A_TV_BRAND.md.
 *
 * @param id lowercase and saved on users' phones. Never change it.
 * @param displayName what people call it, e.g. "Google TV".
 * @param accent ARGB colour that tints this brand's remote.
 * @param beta true until someone has confirmed it works on a real TV.
 * @param canWake true when the TV can be switched on over the network with its MAC address.
 * @param popularApps shown when the TV cannot list its own apps, most popular first.
 * @param troubleshooting short steps shown when this TV cannot be reached.
 * @param deniedHelp steps to undo a "Deny", for TVs that remember it and never ask again.
 */
class TvBrand(
    val id: String,
    val displayName: String,
    val accent: Long,
    val layout: RemoteLayout,
    val popularApps: List<TvApp>,
    @param:StringRes val troubleshooting: List<Int>,
    val deniedHelp: List<Int> = emptyList(),
    val beta: Boolean = true,
    val canWake: Boolean = false,
    val discovery: (DiscoveryTools) -> DeviceDiscovery,
    val driver: (TvAddress, Credentials) -> RemoteDriver,
)

data class TvAddress(val host: String, val mac: String? = null)

/** Pairing tokens and certificates for one TV. Values survive app restarts and are never backed up. */
interface Credentials {
    suspend fun get(name: String): String?

    /** Stores [value], or removes it when null. */
    suspend fun set(name: String, value: String?)
}
