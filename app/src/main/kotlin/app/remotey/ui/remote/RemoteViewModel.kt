package app.remotey.ui.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.remotey.core.BackgroundDriver
import app.remotey.core.Capabilities
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteDriver
import app.remotey.core.RemoteKey
import app.remotey.core.TextBox
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.core.TvBrand
import app.remotey.data.SavedApp
import app.remotey.data.SavedTv
import app.remotey.data.TvFinder
import app.remotey.data.TvRepository
import app.remotey.net.WakeOnLan
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class RemoteState(
    val tv: SavedTv? = null,
    val brand: TvBrand? = null,
    val link: Link = Link.Connecting,
    val capabilities: Capabilities = Capabilities(),
    /** Every app we can offer, in the TV's own order. */
    val apps: List<TvApp> = emptyList(),
    /** The shortcuts shown on the remote. */
    val favorites: List<TvApp> = emptyList(),
    /** True when the phone is on no network that could have a TV on it. */
    val offline: Boolean = false,
    /** How long the TV took to answer the last command. */
    val answerMs: Long? = null,
    /** True when the TV no longer exists in the saved list. */
    val gone: Boolean = false,
)

/** The connection as the user experiences it: retries are hidden until they run out. */
sealed interface Link {
    data object Connecting : Link
    data object Ready : Link
    data object Waking : Link
    /** @param rejections how many codes the TV has turned down so far. */
    data class Pairing(val challenge: PairingChallenge, val checking: Boolean = false, val rejections: Int = 0) : Link
    data class Problem(val reason: FailureReason) : Link
}

class RemoteViewModel(
    private val tvId: String,
    private val repository: TvRepository,
    private val finder: TvFinder,
    private val brandById: (String) -> TvBrand?,
    private val onLocalNetwork: StateFlow<Boolean>,
    private val wake: suspend (mac: String, host: String) -> Unit = WakeOnLan::wake,
    private val now: () -> Long = System::currentTimeMillis,
    private val background: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state.asStateFlow()

    private var driver: RemoteDriver? = null
    private var session: Job? = null
    private var leaving: Job? = null
    private val commands = Channel<QueuedCommand>(Channel.UNLIMITED)
    private val _failedLaunches = MutableSharedFlow<TvApp>(extraBufferCapacity = 1)

    /** Apps the TV refused to open, most likely because it does not have them. */
    val failedLaunches: SharedFlow<TvApp> = _failedLaunches.asSharedFlow()

    /** Commands not yet delivered, including the one on its way. */
    private var undelivered = 0

    private val _typed = MutableStateFlow("")

    /**
     * What the user typed so far. Kept here, and never saved, so that it survives a rotation but a
     * password does not end up on disk.
     */
    val typed: StateFlow<String> = _typed.asStateFlow()

    /** The text the TV has received, which the next edit builds on. */
    private var textOnTv = ""
    private var lastTypedAt = NEVER

    private val icons = mutableMapOf<String, ByteArray>()

    /** When Power was last pressed, to tell a TV that was switched off from one that got lost. */
    private var powerPressedAt = NEVER
    private var readyAt = NEVER

    /** Counts the times the phone joined a network while waiting for the TV. Each earns fresh attempts. */
    private var joins = 0

    /** @param command decided at delivery, because an edit depends on what arrived before it. */
    private class QueuedCommand(val at: Long, val command: () -> RemoteCommand?)

    init {
        viewModelScope.launch {
            repository.tvs.collect { tvs ->
                val tv = tvs.find { it.id == tvId }
                val brand = tv?.let { brandById(it.brandId) }
                _state.update { current ->
                    // Until the TV answers, hide what it could not do last time.
                    val capabilities = if (current.tv == null && tv != null) Capabilities(missingKeys = tv.knownMissingKeys()) else current.capabilities
                    current.copy(tv = tv, brand = brand, gone = tv == null || brand == null, capabilities = capabilities).withFavorites()
                }
                // A forgotten TV must not pair itself again in the background.
                if (tv == null) endSession()
            }
        }
        viewModelScope.launch { onLocalNetwork.collect(::onNetworkChange) }
        viewModelScope.launch { deliverCommands() }
    }

    private fun onNetworkChange(online: Boolean) {
        val joined = online && _state.value.offline
        val link = _state.value.link
        val waiting = link == Link.Connecting ||
            link is Link.Problem && link.reason.mayPass && link.reason != FailureReason.TurnedOff
        // Whatever went wrong without Wi-Fi says nothing about the TV, so start afresh.
        val afresh = joined && waiting && session?.isActive == true
        if (afresh) joins++
        _state.update { it.copy(offline = !online, link = if (afresh) Link.Connecting else it.link) }
    }

    /**
     * The remote came on screen. Problems that only the user can solve stay as they are: asking a
     * TV again that just said no, or waking one that was switched off, is for the user to decide.
     */
    fun start() {
        leaving?.cancel()
        if (session?.isActive == true) return
        val problem = (_state.value.link as? Link.Problem)?.reason
        when {
            problem == FailureReason.TurnedOff -> connect(ConnectIntent.Reconnect, quietly = true)
            problem == null || problem.mayPass -> connect()
        }
    }

    /**
     * The remote left the screen. The connection lingers briefly so that glancing at another app
     * does not cost a reconnect. Attempts to connect only outlive a rotation: nobody is there to
     * answer the questions they may put on the TV.
     */
    fun stop() {
        leaving = viewModelScope.launch {
            val link = _state.value.link
            delay(if (link == Link.Ready || link is Link.Pairing) LINGER_MS else ROTATION_MS)
            endSession()
        }
    }

    fun retry() = connect()

    /** Wakes a sleeping TV over the network and keeps trying until it has had time to start. */
    fun turnOn() {
        powerPressedAt = NEVER
        connect(ConnectIntent.TurnOn)
    }

    /** The user confirmed that a TV with a new certificate is still theirs. */
    fun pairAgain() {
        viewModelScope.launch {
            repository.unpair(tvId)
            connect()
        }
    }

    fun submitCode(code: String) {
        val pairing = _state.value.link as? Link.Pairing ?: return
        _state.update { it.copy(link = pairing.copy(checking = true)) }
        viewModelScope.launch {
            val driver = driver ?: return@launch
            driver.submitPairingCode(code)
            // Still pairing means the code was wrong. A second wrong code leaves the driver's state
            // unchanged, so this count is what tells the screen about each one.
            if (driver.state.value !is ConnectionState.Pairing) return@launch
            _state.update { current ->
                val link = current.link as? Link.Pairing ?: return@update current
                current.copy(link = link.copy(checking = false, rejections = link.rejections + 1))
            }
        }
    }

    /**
     * @param repeated true while a key is held down. Those presses never queue up: the key has to
     *   stop acting the moment the finger lifts, however slowly the TV answers.
     */
    fun press(key: RemoteKey, repeated: Boolean = false) {
        if (repeated && (undelivered > 0 || _state.value.link != Link.Ready)) return
        if (key == RemoteKey.Power) powerPressedAt = now()
        send { RemoteCommand.Press(key) }
    }

    fun launchApp(app: TvApp) = send { RemoteCommand.LaunchApp(app.id) }

    /** The keyboard panel opens with what is in the TV's text box, or empty if the TV does not say. */
    fun startTyping() {
        textOnTv = driver?.textBox?.value?.text.orEmpty()
        _typed.value = textOnTv
    }

    /**
     * Another text box opened on the TV. The panel follows it rather than typing the old text into
     * a box the user may not have meant it for.
     */
    private fun onTextBox(box: TextBox) {
        // Right after typing this is the TV repeating itself, possibly a letter behind.
        if (undelivered > 0 || now() - lastTypedAt < ECHO_MS) return
        textOnTv = box.text
        _typed.value = box.text
    }

    fun type(text: String) {
        lastTypedAt = now()
        _typed.value = text
        send { if (text == textOnTv) null else RemoteCommand.EditText(textOnTv, text) }
    }

    fun toggleFavorite(app: TvApp) {
        val suggested = _state.value.favorites.map(TvApp::toSavedApp)
        viewModelScope.launch {
            repository.updateFavoriteApps(tvId) { saved ->
                val current = saved ?: suggested
                if (current.any { it.id == app.id }) current.filterNot { it.id == app.id } else current + app.toSavedApp()
            }
        }
    }

    /** Waits for the connection, because shortcuts are drawn before there is one. */
    suspend fun icon(app: TvApp): ByteArray? {
        if (app.iconRef == null) return null
        icons[app.iconRef]?.let { return it }
        state.first { it.link == Link.Ready }
        return driver?.appIcon(app)?.also { icons[app.iconRef] = it }
    }

    private fun send(command: () -> RemoteCommand?) {
        undelivered++
        commands.trySend(QueuedCommand(now(), command))
    }

    /**
     * Delivers commands one at a time, in order. A press made while still connecting is kept for
     * a moment, so opening the app and immediately hitting pause works.
     */
    private suspend fun deliverCommands() {
        for (queued in commands) {
            val patience = KEEP_COMMAND_MS - (now() - queued.at)
            val ready = patience > 0 && withTimeoutOrNull(patience) { state.first { it.link == Link.Ready } } != null
            if (ready) queued.command()?.let { deliver(it) }
            undelivered--
        }
    }

    private suspend fun deliver(command: RemoteCommand) {
        val driver = driver ?: return
        val started = now()
        val result = driver.send(command)
        if (result.isSuccess) {
            if (command is RemoteCommand.EditText) {
                textOnTv = command.current
                lastTypedAt = now()
            }
            _state.update { it.copy(answerMs = now() - started) }
        } else if (command is RemoteCommand.LaunchApp && driver.state.value is ConnectionState.Connected) {
            _state.value.run { apps + favorites }.find { it.id == command.appId }?.let(_failedLaunches::tryEmit)
        }
    }

    /** @param quietly keeps showing the current problem until the TV answers. */
    private fun connect(intent: ConnectIntent = ConnectIntent.Open, quietly: Boolean = false) {
        val previous = session
        session = viewModelScope.launch {
            previous?.cancel()
            previous?.join()
            if (!quietly) _state.update { it.copy(link = intent.link) }
            runSession(intent, quietly)
        }
    }

    private val ConnectIntent.link: Link get() = if (this == ConnectIntent.TurnOn) Link.Waking else Link.Connecting

    /**
     * Keeps the TV connected. After a few failures it shows the problem, then goes on trying in the
     * background, so the remote comes back by itself when the TV or the Wi-Fi does.
     */
    private suspend fun runSession(first: ConnectIntent, startQuietly: Boolean) {
        var intent = first
        var quiet = startQuietly
        var joinsSeen = joins
        var tv = repository.get(tvId) ?: return
        val brand = brandById(tv.brandId) ?: return
        val started = now()
        if (intent == ConnectIntent.TurnOn) tv.mac?.let { wake(it, tv.host) }

        var retries = if (intent == ConnectIntent.TurnOn) WAKE_RETRIES else QUICK_RETRIES
        while (true) {
            val reason = runConnection(brand, tv, intent, onReady = {
                readyAt = now()
                joinsSeen = joins
                retries = LOST_RETRIES
                intent = ConnectIntent.Reconnect
                quiet = false
            })
            if (!reason.mayPass) {
                _state.update { it.copy(link = Link.Problem(reason)) }
                return
            }
            if (joins != joinsSeen) {
                joinsSeen = joins
                _state.update { it.copy(link = Link.Connecting) }
                quiet = false
                retries = QUICK_RETRIES
                delay(JOIN_PACE_MS)
                continue
            }
            val switchedOff = intent != ConnectIntent.TurnOn && lostToPower()
            val outOfTime = intent == ConnectIntent.TurnOn && now() - started > WAKE_BUDGET_MS
            val problem = Link.Problem(if (switchedOff) FailureReason.TurnedOff else reason)
            if (quiet) {
                // A TV known to be off stays "off" when it later drops off the network altogether.
                val outdated = problem.reason == FailureReason.TurnedOff || _state.value.link !is Link.Problem
                if (outdated) _state.update { it.copy(link = problem) }
            } else if (problem.reason == FailureReason.TurnedOff || outOfTime || retries == 0) {
                _state.update { it.copy(link = problem) }
                quiet = true
                intent = ConnectIntent.Reconnect
            }
            if (quiet) {
                // At once when the phone joins a network, otherwise every few seconds.
                withTimeoutOrNull(QUIET_RETRY_MS) { onLocalNetwork.drop(1).first { it } }
            } else {
                retries--
                _state.update { it.copy(link = intent.link) }
            }
            if (reason == FailureReason.Unreachable && !_state.value.offline && joins == joinsSeen) {
                // The router may have given the TV a new address. This also paces the retries.
                finder.locate(tv)
            }
            tv = repository.get(tvId) ?: return
        }
    }

    /**
     * Whether the TV went away because the user just switched it off. Some TVs accept one more
     * connection on their way down; one that stays connected for longer was switched on again.
     */
    private fun lostToPower(): Boolean {
        val pressedRecently = now() - powerPressedAt < SWITCH_OFF_MS
        val cameBack = readyAt > powerPressedAt && now() - readyAt > GOING_DOWN_MS
        return pressedRecently && !cameBack
    }

    /** Connects once and stays until the connection ends. Returns why it ended. */
    private suspend fun runConnection(
        brand: TvBrand,
        tv: SavedTv,
        intent: ConnectIntent,
        onReady: () -> Unit,
    ): FailureReason {
        val driver = BackgroundDriver(
            brand.driver(TvAddress(tv.host, tv.mac), repository.credentials(tv.id)),
            background.limitedParallelism(1),
        )
        this.driver = driver
        return withDriver(driver) {
            launch { driver.connect(intent) }
            launch { driver.textBox.filterNotNull().collect(::onTextBox) }
            var reason: FailureReason? = null
            driver.state.first { connection ->
                when (connection) {
                    ConnectionState.Idle, ConnectionState.Connecting -> Unit
                    is ConnectionState.Pairing ->
                        _state.update { current ->
                            val link = current.link as? Link.Pairing
                            current.copy(link = link?.copy(challenge = connection.challenge) ?: Link.Pairing(connection.challenge))
                        }

                    is ConnectionState.Connected -> {
                        onReady()
                        _state.update { it.copy(link = Link.Ready, capabilities = connection.capabilities) }
                        launch { repository.setMissingKeys(tv.id, connection.capabilities.missingKeys) }
                        launch { loadApps(brand, driver, connection.capabilities) }
                    }

                    is ConnectionState.Failed -> reason = connection.reason
                }
                reason != null
            }
            checkNotNull(reason)
        }.also { if (intent == ConnectIntent.TurnOn) delay(WAKE_PACE_MS) }
    }

    private suspend fun <T> withDriver(driver: RemoteDriver, block: suspend CoroutineScope.() -> T): T =
        try {
            coroutineScope { block().also { coroutineContext.cancelChildren() } }
        } finally {
            withContext(NonCancellable) { driver.disconnect() }
        }

    private suspend fun loadApps(brand: TvBrand, driver: RemoteDriver, capabilities: Capabilities) {
        val installed = if (capabilities.installedApps) driver.installedApps().getOrNull().orEmpty() else emptyList()
        _state.update { it.copy(apps = installed.ifEmpty { brand.popularApps }).withFavorites() }
    }

    private suspend fun endSession() {
        session?.cancel()
        session?.join()
        session = null
    }

    private fun RemoteState.withFavorites(): RemoteState {
        val chosen = tv?.favoriteApps?.map { TvApp(it.id, it.name, it.iconRef) }
        return copy(favorites = chosen ?: suggestedApps(apps, brand?.popularApps.orEmpty()))
    }

    internal companion object {
        const val LINGER_MS = 30_000L
        const val KEEP_COMMAND_MS = 4_000L
        const val QUICK_RETRIES = 1
        const val LOST_RETRIES = 1
        const val QUIET_RETRY_MS = 5_000L
        const val ROTATION_MS = 1_500L
        const val JOIN_PACE_MS = 500L
        const val ECHO_MS = 1_000L
        const val WAKE_RETRIES = 5
        const val WAKE_PACE_MS = 1_000L
        const val WAKE_BUDGET_MS = 40_000L

        /** Losing the TV this soon after Power means the press worked. */
        const val SWITCH_OFF_MS = 60_000L
        const val GOING_DOWN_MS = 10_000L
        private const val NEVER = Long.MIN_VALUE / 2
        private const val MAX_SUGGESTED = 8
        private const val MIN_SUGGESTED = 4

        /** The popular apps this TV has, topped up with others only when there are very few. */
        fun suggestedApps(apps: List<TvApp>, popular: List<TvApp>): List<TvApp> {
            val order = popular.withIndex().associate { (index, app) -> app.id to index }
            val (wellKnown, others) = apps.partition { it.id in order }
            val suggested = wellKnown.sortedBy { order[it.id] }.take(MAX_SUGGESTED)
            return suggested + others.take((MIN_SUGGESTED - suggested.size).coerceAtLeast(0))
        }
    }
}

/** Problems that can go away without the user doing anything on this screen. */
private val FailureReason.mayPass: Boolean
    get() = this == FailureReason.Unreachable || this == FailureReason.ConnectionLost || this == FailureReason.TurnedOff

private fun TvApp.toSavedApp() = SavedApp(id, name, iconRef)

/** Skips names this version does not know, e.g. after going back to an older one. */
private fun SavedTv.knownMissingKeys(): Set<RemoteKey> =
    RemoteKey.entries.filterTo(mutableSetOf()) { it.name in missingKeys }
