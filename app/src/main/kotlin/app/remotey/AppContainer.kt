package app.remotey

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import app.remotey.core.DiscoveryTools
import app.remotey.data.SettingsRepository
import app.remotey.data.TvFinder
import app.remotey.data.TvRepository
import app.remotey.net.NetworkMonitor
import app.remotey.net.NsdMdnsClient
import app.remotey.net.UdpSsdpClient
import app.remotey.remotes.TvBrands

private val Context.dataStore by preferencesDataStore(
    name = "remotey",
    // A file damaged by a crash or full disk should cost a re-pair, not every future launch.
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** The app's long-lived objects, created once and passed to whoever needs them. */
class AppContainer(context: Context) {
    private val store = context.applicationContext.dataStore

    val brands = TvBrands
    val tvs = TvRepository(store)
    val settings = SettingsRepository(store)
    val network = NetworkMonitor(context)
    val finder = TvFinder(
        brands = TvBrands.all,
        tools = object : DiscoveryTools {
            override val ssdp = UdpSsdpClient(context)
            override val mdns = NsdMdnsClient(context)
        },
        repository = tvs,
    )
}
