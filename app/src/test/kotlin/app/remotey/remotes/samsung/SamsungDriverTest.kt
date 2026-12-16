package app.remotey.remotes.samsung

import app.remotey.core.Capabilities
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.tvsim.samsung.FakeSamsung
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SamsungDriverTest {

    private val tv = FakeSamsung.onLoopback().apply { answerDelayMs = 50 }
    private val credentials = MemoryCredentials()
    private val drivers = mutableListOf<SamsungDriver>()

    @Before
    fun start() = tv.start()

    @After
    fun stop() = runBlocking {
        drivers.forEach { it.disconnect() }
        tv.close()
    }

    private fun driver(
        target: FakeSamsung = tv,
        saved: Credentials = credentials,
        mac: String? = null,
        wake: suspend (String, String) -> Unit = { _, _ -> },
    ) = SamsungDriver(
        TvAddress(LOCALHOST, mac),
        saved,
        SamsungDriver.Config(
            httpPort = target.boundHttpPort,
            tlsPort = target.boundTlsPort,
            promptGraceMs = 400,
            pairingTimeoutMs = 3_000,
            wakeTimeoutMs = 500,
            wakePollMs = 20,
            healthIntervalMs = 100,
            replyTimeoutMs = 500,
        ),
        wake,
    ).also { drivers += it }

    /** Connects and records every state on the way. */
    private suspend fun SamsungDriver.connectRecording(): List<ConnectionState> {
        val seen = CopyOnWriteArrayList<ConnectionState>()
        val watcher = CoroutineScope(Dispatchers.Default).launch { state.collect { seen += it } }
        connect()
        watcher.cancel()
        // The watcher runs beside the driver and may be stopped before it sees the last state.
        return if (seen.lastOrNull() == state.value) seen else seen + state.value
    }

    private suspend fun connected(): SamsungDriver = driver().apply {
        connect()
        assertTrue(state.value is ConnectionState.Connected)
    }

    @Test
    fun `first connection waits for Allow on the TV and saves the token`() = runTest {
        val states = driver().connectRecording()

        assertTrue(ConnectionState.Pairing(PairingChallenge.ApproveOnTv) in states)
        assertTrue(states.last() is ConnectionState.Connected)
        assertNotNull(credentials.values["token"])
        assertNotNull(credentials.values["certificate"])
        assertEquals(1, tv.prompts)
    }

    @Test
    fun `a saved token connects without showing the prompt`() = runTest {
        connected().disconnect()

        val states = driver().connectRecording()

        assertTrue(states.last() is ConnectionState.Connected)
        assertTrue(states.none { it is ConnectionState.Pairing })
        assertEquals(1, tv.prompts)
    }

    @Test
    fun `a TV that issues a new token on every connection has the latest one saved`() = runTest {
        tv.rotatesTokens = true
        connected().disconnect()
        val first = credentials.values["token"]

        driver().connect()

        assertNotEquals(first, credentials.values["token"])
        assertEquals(1, tv.prompts)
    }

    @Test
    fun `pressing Deny on the TV is reported and forgets the pairing`() = runTest {
        tv.answer = FakeSamsung.Answer.Deny
        val driver = driver()

        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.PairingRejected), driver.state.value)
        assertTrue(credentials.values.isEmpty())
    }

    @Test
    fun `nobody answering the prompt is a timeout`() = runTest {
        tv.answer = FakeSamsung.Answer.Ignore
        tv.promptTimeoutMs = 200
        val driver = driver()

        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.PairingTimedOut), driver.state.value)
    }

    @Test
    fun `a TV that never answers the prompt also times out`() = runTest {
        tv.answer = FakeSamsung.Answer.Ignore
        val driver = SamsungDriver(
            TvAddress(LOCALHOST),
            credentials,
            SamsungDriver.Config(httpPort = tv.boundHttpPort, tlsPort = tv.boundTlsPort, pairingTimeoutMs = 300),
            { _, _ -> },
        ).also { drivers += it }

        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.PairingTimedOut), driver.state.value)
    }

    @Test
    fun `a revoked token asks on the TV again and saves the new one`() = runTest {
        connected().disconnect()
        val old = credentials.values["token"]
        tv.forgetDevices()
        tv.answerDelayMs = 800 // People take longer to find the remote than a saved token takes to connect.

        val states = driver().connectRecording()

        assertTrue(ConnectionState.Pairing(PairingChallenge.ApproveOnTv) in states)
        assertTrue(states.last() is ConnectionState.Connected)
        assertNotEquals(old, credentials.values["token"])
        assertEquals(2, tv.prompts)
    }

    @Test
    fun `a changed certificate is left for the user to judge`() = runTest {
        connected().disconnect()
        val paired = credentials.values.toMap()
        val impostor = FakeSamsung.onLoopback()
        impostor.start()
        try {
            val states = driver(target = impostor).connectRecording()

            assertEquals(ConnectionState.Failed(FailureReason.IdentityChanged), states.last())
            assertEquals(0, impostor.prompts)
            assertEquals(paired, credentials.values.toMap())
        } finally {
            drivers.forEach { it.disconnect() }
            impostor.close()
        }
    }

    @Test
    fun `a 2016 TV without tokens pairs once on the plain socket`() = runTest {
        tv.tokenAuth = false
        connected().disconnect()

        val states = driver().connectRecording()

        assertTrue(states.last() is ConnectionState.Connected)
        assertTrue(states.none { it is ConnectionState.Pairing })
        assertNull(credentials.values["token"])
        assertEquals(1, tv.prompts)
    }

    @Test
    fun `every key on the Samsung remote reaches the TV`() = runTest {
        val driver = connected()
        val keys = SamsungTv.layout.allKeys - RemoteKey.PlayPause

        keys.forEach { key -> assertTrue("$key", driver.send(RemoteCommand.Press(key)).isSuccess) }

        eventually { tv.keys.size == keys.size }
        assertEquals(keys.map { SamsungProtocol.KEYS.getValue(it) }, tv.keys)
        assertTrue(RemoteKey.PlayPause in SamsungTv.layout.allKeys)
    }

    @Test
    fun `colour blue and volume use Samsung's own key codes`() = runTest {
        val driver = connected()

        driver.send(RemoteCommand.Press(RemoteKey.Blue))
        driver.send(RemoteCommand.Press(RemoteKey.VolumeUp))
        driver.send(RemoteCommand.Press(RemoteKey.Select))

        eventually { tv.keys == listOf("KEY_CYAN", "KEY_VOLUP", "KEY_ENTER") }
    }

    @Test
    fun `play pause alternates between pause and play`() = runTest {
        val driver = connected()

        repeat(3) { driver.send(RemoteCommand.Press(RemoteKey.PlayPause)) }

        eventually { tv.keys == listOf("KEY_PAUSE", "KEY_PLAY", "KEY_PAUSE") }
    }

    @Test
    fun `keys arrive in the order they were pressed`() = runTest {
        val driver = connected()
        val presses = List(60) { listOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right)[it % 4] }

        presses.forEach { driver.send(RemoteCommand.Press(it)) }

        eventually { tv.keys.size == presses.size }
        assertEquals(presses.map { SamsungProtocol.KEYS.getValue(it) }, tv.keys)
    }

    @Test
    fun `typing replaces the TV's text field as the user types`() = runTest {
        val driver = connected()
        tv.showKeyboard()
        eventually { driver.textBox.value != null }

        driver.send(RemoteCommand.EditText("", "hel"))
        driver.send(RemoteCommand.EditText("hel", "hello 😀"))
        eventually { tv.textField == "hello 😀" }

        driver.send(RemoteCommand.Press(RemoteKey.Backspace))
        eventually { tv.textField == "hello " }

        driver.send(RemoteCommand.Press(RemoteKey.Enter))
        eventually { tv.textField == null }
        assertTrue(tv.keys.isEmpty())
    }

    @Test
    fun `another text box on the TV starts empty`() = runTest {
        val driver = connected()
        tv.showKeyboard()
        eventually { driver.textBox.value != null }
        val first = driver.textBox.value
        driver.send(RemoteCommand.EditText("", "dune"))
        assertEquals("dune", first?.text)

        tv.showKeyboard()
        eventually { driver.textBox.value !== first }
        assertEquals("", driver.textBox.value?.text)
    }

    @Test
    fun `Enter without a keyboard on screen presses OK`() = runTest {
        val driver = connected()

        driver.send(RemoteCommand.Press(RemoteKey.Enter))

        eventually { tv.keys == listOf("KEY_ENTER") }
    }

    @Test
    fun `apps open through the REST API`() = runTest {
        val driver = connected()

        assertTrue(driver.send(RemoteCommand.LaunchApp("111299001912")).isSuccess)

        assertEquals(listOf("111299001912"), tv.launched)
    }

    @Test
    fun `an app from another model year opens by its other id`() = runTest {
        tv.apps = listOf(FakeSamsung.App("11101200001", "Netflix"))
        val driver = connected()

        assertTrue(driver.send(RemoteCommand.LaunchApp("3201907018807")).isSuccess)

        assertEquals(listOf("11101200001"), tv.launched)
    }

    @Test
    fun `TVs that refuse REST launches open apps over the socket`() = runTest {
        tv.refusesRestLaunch = true
        val driver = connected()

        assertTrue(driver.send(RemoteCommand.LaunchApp("3201606009684")).isSuccess)

        assertEquals(listOf("3201606009684"), tv.launched)
    }

    @Test
    fun `an app that is not installed fails`() = runTest {
        val driver = connected()

        assertTrue(driver.send(RemoteCommand.LaunchApp("3201901017640")).isFailure)
        assertTrue(tv.launched.isEmpty())
    }

    @Test
    fun `the TV's own app list and icons are used when it sends them`() = runTest {
        val driver = connected()

        val capabilities = driver.state.first { (it as? ConnectionState.Connected)?.capabilities?.installedApps == true }
        val apps = driver.installedApps().getOrThrow()

        assertEquals(Capabilities(textInput = true, installedApps = true), (capabilities as ConnectionState.Connected).capabilities)
        assertEquals(tv.apps.map { it.id }, apps.map { it.id })
        assertArrayEquals(tv.iconBytes, driver.appIcon(apps.first()))
        assertNull(driver.appIcon(TvApp("none", "None", "/not/there.png")))
    }

    @Test
    fun `TVs that never list their apps keep the popular apps`() = runTest {
        tv.listsApps = false
        val driver = connected()

        delay(700) // Longer than the reply timeout: the list never arrives.

        assertEquals(Capabilities(textInput = true), (driver.state.value as ConnectionState.Connected).capabilities)
        assertTrue(driver.installedApps().isFailure)
    }

    @Test
    fun `a dropped connection is noticed`() = runTest {
        val driver = connected()

        tv.dropConnections()

        driver.state.first { it == ConnectionState.Failed(FailureReason.ConnectionLost) }
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Up)).isFailure)
    }

    @Test
    fun `a TV switched to standby is noticed`() = runTest {
        val driver = connected()

        tv.standby = true

        driver.state.first { it == ConnectionState.Failed(FailureReason.TurnedOff) }
    }

    @Test
    fun `a TV that disappears is noticed`() = runTest {
        val driver = connected()

        tv.close()

        driver.state.first { it == ConnectionState.Failed(FailureReason.ConnectionLost) }
    }

    @Test
    fun `turning on wakes a TV in standby`() = runTest {
        connected().disconnect()
        tv.standby = true
        val woken = CopyOnWriteArrayList<String>()
        val driver = driver(wake = { mac, _ ->
            woken += mac
            tv.standby = false
        })

        driver.connect(ConnectIntent.TurnOn)

        assertTrue(driver.state.value is ConnectionState.Connected)
        assertEquals(listOf("8c:ea:48:63:07:28"), woken)
    }

    @Test
    fun `opening the remote of a TV that is off leaves it off`() = runTest {
        tv.standby = true

        val states = driver(wake = { _, _ -> error("must not wake") }).connectRecording()

        assertEquals(ConnectionState.Failed(FailureReason.TurnedOff), states.last())
        assertTrue(states.none { it is ConnectionState.Pairing })
    }

    @Test
    fun `nothing at the address is unreachable`() = runTest {
        val port = ServerSocket(0).use { it.localPort }
        val driver = SamsungDriver(
            TvAddress(LOCALHOST),
            credentials,
            SamsungDriver.Config(httpPort = port, tlsPort = port),
            { _, _ -> },
        ).also { drivers += it }

        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), driver.state.value)
    }

    @Test
    fun `a TV older than 2016 is unsupported`() = runTest {
        MockWebServer().use { old ->
            old.enqueue(MockResponse().setResponseCode(404))
            old.start()
            val driver = SamsungDriver(
                TvAddress(old.hostName),
                credentials,
                SamsungDriver.Config(httpPort = old.port, tlsPort = old.port),
                { _, _ -> },
            ).also { drivers += it }

            driver.connect()

            assertEquals(ConnectionState.Failed(FailureReason.Unsupported), driver.state.value)
        }
    }

    @Test
    fun `disconnecting while the TV is asking closes everything`() = runTest {
        tv.answer = FakeSamsung.Answer.Ignore
        val driver = driver()
        val connecting = async(Dispatchers.Default) { driver.connect() }
        driver.state.first { it is ConnectionState.Pairing }

        driver.disconnect()

        connecting.await()
        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually { tv.openConnections == 0 }
    }

    @Test
    fun `cancelling connect while the TV is asking closes everything`() = runTest {
        tv.answer = FakeSamsung.Answer.Ignore
        val driver = driver()
        val connecting = launch(Dispatchers.Default) { driver.connect() }
        driver.state.first { it is ConnectionState.Pairing }

        connecting.cancel()
        connecting.join()

        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually { tv.openConnections == 0 }
    }

    @Test
    fun `disconnect is safe to repeat`() = runTest {
        val driver = connected()

        driver.disconnect()
        driver.disconnect()

        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually { tv.openConnections == 0 }
    }

    private fun runTest(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private suspend fun eventually(condition: () -> Boolean) {
        withTimeout(3_000) {
            while (!condition()) delay(10)
        }
    }

    private class MemoryCredentials : Credentials {
        val values = ConcurrentHashMap<String, String>()

        override suspend fun get(name: String): String? = values[name]

        override suspend fun set(name: String, value: String?) {
            if (value == null) values.remove(name) else values[name] = value
        }
    }

    private companion object {
        const val LOCALHOST = "127.0.0.1"
    }
}
