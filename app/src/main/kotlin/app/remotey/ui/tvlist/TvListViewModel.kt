package app.remotey.ui.tvlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.remotey.core.DiscoveredTv
import app.remotey.core.TvBrand
import app.remotey.data.SavedTv
import app.remotey.data.TvFinder
import app.remotey.data.TvRepository
import app.remotey.data.savedId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TvListState(
    val loading: Boolean = true,
    val onLocalNetwork: Boolean = true,
    /** True for the first few seconds, before we are ready to say that nothing was found. */
    val searching: Boolean = true,
    val tvs: List<TvListItem> = emptyList(),
)

data class TvListItem(
    val id: String,
    val name: String,
    val brand: TvBrand,
    val model: String?,
    val status: TvStatus,
)

enum class TvStatus { New, Ready, Checking, NotFound }

/** Progress of "enter the TV's address". */
enum class AddressLookup { Idle, Looking, NothingThere, NotAnAddress }

@OptIn(ExperimentalCoroutinesApi::class)
class TvListViewModel(
    private val repository: TvRepository,
    private val finder: TvFinder,
    private val brandById: (String) -> TvBrand?,
    onLocalNetwork: Flow<Boolean>,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private data class Search(
        val onLocalNetwork: Boolean,
        val settled: Boolean = false,
        val found: Map<String, DiscoveredTv> = emptyMap(),
    )

    private val restarts = MutableStateFlow(0)

    /** Searches for as long as the list is on screen, and starts over when the network changes. */
    private val search: Flow<Search> = combine(onLocalNetwork.distinctUntilChanged(), restarts, ::Pair)
        .flatMapLatest { (online, _) -> if (online) searching() else flowOf(Search(onLocalNetwork = false, settled = true)) }

    private var latestFound: Map<String, DiscoveredTv> = emptyMap()

    val state: StateFlow<TvListState> = combine(repository.tvs, search) { saved, search ->
        latestFound = search.found
        TvListState(
            loading = false,
            onLocalNetwork = search.onLocalNetwork,
            searching = !search.settled,
            tvs = listItems(saved, search),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_SEARCH_AFTER_MS), TvListState())

    private val _addressLookup = MutableStateFlow(AddressLookup.Idle)
    val addressLookup: StateFlow<AddressLookup> = _addressLookup
    private var lookup: Job? = null

    fun searchAgain() = restarts.update { it + 1 }

    private val _opened = Channel<String>(Channel.CONFLATED)

    /** Ids of TVs whose remote should open. Survives a rotation between choosing and opening. */
    val opened: Flow<String> = _opened.receiveAsFlow()

    /** Remembers the chosen TV as the one in use and opens its remote. */
    fun choose(id: String) {
        viewModelScope.launch {
            val found = latestFound[id]
            if (found != null) repository.markUsed(found, now()) else repository.markUsed(id, now())
            _opened.send(id)
        }
    }

    fun connectToAddress(input: String) {
        resetAddressLookup()
        val host = input.trim()
        if (!isHomeAddress(host)) {
            _addressLookup.value = AddressLookup.NotAnAddress
            return
        }
        _addressLookup.value = AddressLookup.Looking
        lookup = viewModelScope.launch {
            val tv = finder.findAt(host)
            _addressLookup.value = if (tv == null) AddressLookup.NothingThere else AddressLookup.Idle
            if (tv != null) _opened.send(repository.markUsed(tv, now()).id)
        }
    }

    /** Also ends a lookup that is still going, so that it cannot open a remote nobody is waiting for. */
    fun resetAddressLookup() {
        lookup?.cancel()
        _addressLookup.value = AddressLookup.Idle
    }

    fun rename(id: String, name: String) { viewModelScope.launch { repository.rename(id, name) } }

    fun forget(id: String) { viewModelScope.launch { repository.forget(id) } }

    private fun searching(): Flow<Search> = channelFlow {
        val progress = MutableStateFlow(Search(onLocalNetwork = true))
        launch { progress.collect(::send) }
        launch {
            delay(SETTLE_MS)
            progress.update { it.copy(settled = true) }
        }
        finder.search().collect { tv -> progress.update { it.copy(found = it.found + (tv.savedId to tv)) } }
    }

    /** TVs in use first, then new ones, then saved TVs that are not answering. */
    private fun listItems(saved: List<SavedTv>, search: Search): List<TvListItem> {
        val known = saved.mapNotNull { tv ->
            val brand = brandById(tv.brandId) ?: return@mapNotNull null
            val status = when {
                tv.id in search.found -> TvStatus.Ready
                search.settled -> TvStatus.NotFound
                else -> TvStatus.Checking
            }
            TvListItem(tv.id, tv.name, brand, tv.model, status)
        }
        val savedIds = saved.mapTo(mutableSetOf()) { it.id }
        val new = search.found.filterKeys { it !in savedIds }.mapNotNull { (id, tv) ->
            brandById(tv.brandId)?.let { TvListItem(id, tv.name, it, tv.model, TvStatus.New) }
        }
        val (missing, present) = known.partition { it.status == TvStatus.NotFound }
        return present + new.sortedBy { it.name.lowercase() } + missing
    }

    internal companion object {
        const val SETTLE_MS = 7_000L
        private const val STOP_SEARCH_AFTER_MS = 2_000L

        /** Only the address ranges home networks use, so nothing is ever sent to the internet. */
        fun isHomeAddress(text: String): Boolean {
            val parts = text.split('.')
            val valid = parts.size == 4 && parts.all { it.length in 1..3 && it.all { char -> char in '0'..'9' } && it.toInt() <= 255 }
            if (!valid) return false
            val (first, second) = parts.map(String::toInt)
            return first == 10 || first == 172 && second in 16..31 || first == 192 && second == 168 || first == 169 && second == 254
        }
    }
}
