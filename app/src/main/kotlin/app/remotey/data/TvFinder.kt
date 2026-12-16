package app.remotey.data

import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.TvBrand
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Looks for TVs of every brand at once and keeps saved TVs' addresses up to date. */
class TvFinder(
    private val brands: List<TvBrand>,
    private val tools: DiscoveryTools,
    private val repository: TvRepository,
    /** Discovery closes sockets too, which Android forbids on the main thread. */
    private val background: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Emits TVs as they answer, until cancelled. */
    fun search(): Flow<DiscoveredTv> = channelFlow {
        brands.forEach { brand -> launch { discoveryFor(brand).discover().collect(::send) } }
        // Some routers drop multicast, so saved TVs are also asked directly.
        launch {
            while (true) {
                repository.tvs.first().forEach { saved ->
                    launch { identify(saved)?.let { send(it) } }
                }
                delay(RECHECK_SAVED_MS)
            }
        }
    }.onEach(repository::refresh).flowOn(background.limitedParallelism(1))

    /** Asks whatever is at [host] what it is, trying every brand at once. */
    suspend fun findAt(host: String): DiscoveredTv? = withContext(background.limitedParallelism(1)) {
        val answers = brands.map { brand -> async { discoveryFor(brand).identify(host) } }.toMutableList()
        while (answers.isNotEmpty()) {
            val (finished, tv) = select { answers.forEach { job -> job.onAwait { job to it } } }
            if (tv != null) {
                answers.forEach { it.cancel() }
                return@withContext tv
            }
            answers -= finished
        }
        null
    }

    /** Finds a saved TV again after its address changed. */
    suspend fun locate(tv: SavedTv): DiscoveredTv? = withContext(background.limitedParallelism(1)) {
        val brand = brands.find { it.id == tv.brandId } ?: return@withContext null
        withTimeoutOrNull(LOCATE_TIMEOUT_MS) {
            discoveryFor(brand).discover().firstOrNull { it.savedId == tv.id }
        }?.also { repository.refresh(it) }
    }

    private suspend fun identify(saved: SavedTv): DiscoveredTv? {
        val brand = brands.find { it.id == saved.brandId } ?: return null
        // Another TV may have been given this one's old address.
        return discoveryFor(brand).identify(saved.host)?.takeIf { it.savedId == saved.id }
    }

    private fun discoveryFor(brand: TvBrand): DeviceDiscovery = brand.discovery(tools)

    private companion object {
        const val RECHECK_SAVED_MS = 10_000L
        const val LOCATE_TIMEOUT_MS = 6_000L
    }
}
