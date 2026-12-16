package app.remotey.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import app.remotey.core.MdnsClient
import app.remotey.core.MdnsService
import java.net.Inet4Address
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** mDNS through Android's own [NsdManager]. */
class NsdMdnsClient(context: Context) : MdnsClient {

    private val nsd: NsdManager? = context.applicationContext.getSystemService(NsdManager::class.java)

    /** Before Android 14 the system resolves one service at a time and rejects the rest. */
    private val resolving = Mutex()

    override fun browse(serviceType: String): Flow<MdnsService> = callbackFlow {
        val manager = nsd ?: run { close(); return@callbackFlow }
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)

        launch {
            for (service in found) {
                for (attempt in 1..RESOLVE_ATTEMPTS) {
                    val resolved = resolving.withLock { manager.resolve(service) }
                    if (resolved != null) {
                        trySend(resolved)
                        break
                    }
                    delay(RESOLVE_PAUSE_MS)
                }
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) { found.trySend(service) }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        runCatching { manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { close() }

        awaitClose {
            found.close()
            runCatching { manager.stopServiceDiscovery(listener) }
        }
    }

    /**
     * Returns null when the service did not answer. Before Android 14 a resolve cannot be stopped
     * and makes every later one fail while it runs, so there this waits longer for it to finish.
     */
    @Suppress("DEPRECATION") // The replacement needs Android 14; this still works everywhere.
    private suspend fun NsdManager.resolve(service: NsdServiceInfo): MdnsService? {
        val answer = CompletableDeferred<MdnsService?>()
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                answer.complete(null)
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = (info.host as? Inet4Address)?.hostAddress
                val txt = info.attributes.orEmpty()
                    .mapValues { (_, value) -> value?.toString(Charsets.UTF_8).orEmpty() }
                answer.complete(host?.let { MdnsService(info.serviceName, it, info.port, txt) })
            }
        }
        resolveService(service, listener)
        val canStop = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        return withTimeoutOrNull(if (canStop) RESOLVE_TIMEOUT_MS else UNSTOPPABLE_TIMEOUT_MS) { answer.await() }.also {
            if (canStop && !answer.isCompleted) runCatching { stopServiceResolution(listener) }
        }
    }

    private companion object {
        const val RESOLVE_ATTEMPTS = 3
        const val RESOLVE_PAUSE_MS = 250L
        const val RESOLVE_TIMEOUT_MS = 3_000L
        const val UNSTOPPABLE_TIMEOUT_MS = 12_000L
    }
}
