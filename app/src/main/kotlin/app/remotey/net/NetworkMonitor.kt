package app.remotey.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Knows whether the phone is on a local network that could have a TV on it, and sends everything
 * the app does there. Without that, Android would send it over mobile data whenever the Wi-Fi has
 * no internet, or into a VPN, and neither reaches the TV.
 */
class NetworkMonitor(context: Context) {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private val _onLocalNetwork = MutableStateFlow(hasLocalNetworkNow())
    val onLocalNetwork: StateFlow<Boolean> = _onLocalNetwork.asStateFlow()

    init {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private val local = linkedSetOf<Network>()

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.isLocal) local += network else local -= network
                update()
            }

            override fun onLost(network: Network) {
                local -= network
                update()
            }

            private fun update() {
                connectivity.bindProcessToNetwork(local.firstOrNull())
                _onLocalNetwork.value = local.isNotEmpty()
            }
        }
        // Home Wi-Fi without internet access still reaches the TV, so don't require INTERNET.
        val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        connectivity.registerNetworkCallback(request, callback) // For as long as the app runs.
    }

    private fun hasLocalNetworkNow(): Boolean =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.isLocal == true

    private val NetworkCapabilities.isLocal: Boolean
        get() = !hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
}
