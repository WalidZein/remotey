package app.remotey

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.DeviceDiscovery
import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsClient
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteDriver
import app.remotey.core.RemoteKey
import app.remotey.core.RemoteLayout
import app.remotey.core.SsdpClient
import app.remotey.core.TextBox
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.core.TvBrand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Runs view models on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule : TestWatcher() {
    val dispatcher = StandardTestDispatcher()
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

class MemoryDataStore : DataStore<Preferences> {
    private val current = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = current
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(current.value).also { updated -> current.update { updated } }
}

object NoNetwork : DiscoveryTools {
    override val ssdp = object : SsdpClient {
        override fun search(searchTarget: String) = emptyFlow<app.remotey.core.SsdpReply>()
    }
    override val mdns = object : MdnsClient {
        override fun browse(serviceType: String) = emptyFlow<app.remotey.core.MdnsService>()
    }
}

/** A discovery whose results the test controls. */
class FakeDiscovery(
    var announced: Flow<DiscoveredTv> = emptyFlow(),
    var atHost: Map<String, DiscoveredTv> = emptyMap(),
) : DeviceDiscovery {
    var identifyDelayMs = 0L

    override fun discover(): Flow<DiscoveredTv> = announced
    override suspend fun identify(host: String): DiscoveredTv? {
        delay(identifyDelayMs)
        return atHost[host]
    }
}

class FakeDriver(val address: TvAddress, val credentials: Credentials) : RemoteDriver {
    override val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val textBox = MutableStateFlow<TextBox?>(null)
    val sent = mutableListOf<RemoteCommand>()
    val intents = mutableListOf<ConnectIntent>()
    var disconnected = false
    var onConnect: suspend (FakeDriver) -> Unit = {}
    var onCode: suspend (String) -> Unit = {}
    var apps: List<TvApp> = emptyList()
    var sendDelayMs = 0L
    var answer: Result<Unit> = Result.success(Unit)

    override suspend fun connect(intent: ConnectIntent) {
        intents += intent
        onConnect(this)
    }
    override suspend fun submitPairingCode(code: String) = onCode(code)
    override suspend fun disconnect() { disconnected = true }
    override suspend fun send(command: RemoteCommand): Result<Unit> {
        delay(sendDelayMs)
        return answer.also { sent += command }
    }
    override suspend fun installedApps(): Result<List<TvApp>> = Result.success(apps)
}

fun testBrand(
    id: String = "test",
    discovery: DeviceDiscovery = FakeDiscovery(),
    popularApps: List<TvApp> = emptyList(),
    driver: (TvAddress, Credentials) -> RemoteDriver = ::FakeDriver,
) = TvBrand(
    id = id,
    displayName = id.replaceFirstChar(Char::uppercase),
    accent = 0xFF808080,
    layout = RemoteLayout(navigation = listOf(RemoteKey.Back, RemoteKey.Home), keypad = emptyList(), playback = emptyList()),
    popularApps = popularApps,
    troubleshooting = emptyList(),
    discovery = { discovery },
    driver = driver,
)

fun testTv(id: String = "1", brandId: String = "test", name: String = "Living Room", host: String = "192.168.1.20") =
    DiscoveredTv(id = id, brandId = brandId, name = name, host = host)
