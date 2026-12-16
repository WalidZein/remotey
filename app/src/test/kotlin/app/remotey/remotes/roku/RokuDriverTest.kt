package app.remotey.remotes.roku

import app.remotey.core.Capabilities
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.FailureReason
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey
import app.remotey.core.TvApp
import app.remotey.tvsim.roku.FakeRoku
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RokuDriverTest {

    private val roku = FakeRoku.loopback().apply { start() }
    private val drivers = mutableListOf<RokuDriver>()

    @After
    fun tearDown() = runBlocking {
        drivers.forEach { it.disconnect() }
        roku.close()
    }

    private fun driver(checkEvery: Duration = 1.hours): RokuDriver =
        testDriver(roku.httpPort, checkEvery = checkEvery).also(drivers::add)

    private suspend fun connected(): RokuDriver = driver().also {
        it.connect()
        assertTrue("${it.state.value}", it.state.value is ConnectionState.Connected)
    }

    private suspend fun RokuDriver.press(key: RemoteKey) = send(RemoteCommand.Press(key))

    private suspend fun RokuDriver.type(previous: String, current: String) =
        send(RemoteCommand.EditText(previous, current))

    private fun RokuDriver.capabilities() = (state.value as ConnectionState.Connected).capabilities

    private fun failed(reason: FailureReason) = ConnectionState.Failed(reason)

    @Test
    fun `a TV has every key, text and its own app list`() = runBlocking {
        assertEquals(
            Capabilities(textInput = true, installedApps = true, missingKeys = emptySet()),
            connected().capabilities(),
        )
    }

    @Test
    fun `a streaming player hides inputs, channels, volume and power`() = runBlocking {
        roku.isTv = false

        assertEquals(
            setOf(
                RemoteKey.InputHdmi1, RemoteKey.InputHdmi2, RemoteKey.InputHdmi3, RemoteKey.InputHdmi4,
                RemoteKey.InputTuner, RemoteKey.ChannelUp, RemoteKey.ChannelDown,
                RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute, RemoteKey.Power,
            ),
            connected().capabilities().missingKeys,
        )
    }

    @Test
    fun `a player that controls its TV keeps volume and power`() = runBlocking {
        roku.isTv = false
        roku.playerControlsTv = true

        val missing = connected().capabilities().missingKeys

        assertTrue(RemoteKey.InputHdmi1 in missing)
        assertTrue(RemoteKey.VolumeUp !in missing && RemoteKey.Power !in missing)
    }

    @Test
    fun `every key on the remote reaches the TV under its Roku name`() = runBlocking {
        val expected = mapOf(
            RemoteKey.Up to "Up", RemoteKey.Down to "Down", RemoteKey.Left to "Left",
            RemoteKey.Right to "Right", RemoteKey.Select to "Select", RemoteKey.Back to "Back",
            RemoteKey.Home to "Home", RemoteKey.Options to "Info", RemoteKey.Replay to "InstantReplay",
            RemoteKey.Search to "Search", RemoteKey.Rewind to "Rev", RemoteKey.PlayPause to "Play",
            RemoteKey.FastForward to "Fwd", RemoteKey.VolumeUp to "VolumeUp",
            RemoteKey.VolumeDown to "VolumeDown", RemoteKey.Mute to "VolumeMute",
            RemoteKey.ChannelUp to "ChannelUp", RemoteKey.ChannelDown to "ChannelDown",
            RemoteKey.InputHdmi1 to "InputHDMI1", RemoteKey.InputHdmi2 to "InputHDMI2",
            RemoteKey.InputHdmi3 to "InputHDMI3", RemoteKey.InputHdmi4 to "InputHDMI4",
            RemoteKey.InputTuner to "InputTuner", RemoteKey.Backspace to "Backspace",
            RemoteKey.Enter to "Enter", RemoteKey.Power to "PowerOff",
        )
        assertEquals(RokuTv.layout.allKeys + RemoteKey.Backspace + RemoteKey.Enter, expected.keys)
        val driver = connected()

        expected.keys.sortedBy { it == RemoteKey.Power }.forEach {
            assertTrue("$it", driver.press(it).isSuccess)
        }

        assertEquals(expected.entries.sortedBy { it.key == RemoteKey.Power }.map { it.value }, roku.keys)
    }

    @Test
    fun `a key Roku does not have fails without dropping the connection`() = runBlocking {
        val driver = connected()

        assertTrue(driver.press(RemoteKey.Red).isFailure)

        assertTrue(driver.state.value is ConnectionState.Connected)
        assertEquals(emptyList<String>(), roku.keys)
    }

    @Test
    fun `keys sent without waiting arrive in order`() = runBlocking {
        val driver = connected()
        val keys = List(20) { if (it % 3 == 0) RemoteKey.Up else RemoteKey.Left }

        keys.map { launch(start = CoroutineStart.UNDISPATCHED) { driver.press(it) } }.joinAll()

        assertEquals(keys.map { it.name }, roku.keys)
    }

    @Test
    fun `power turns a TV in standby on, then off again`() = runBlocking {
        val driver = connected()
        roku.powerMode = "Ready"

        driver.press(RemoteKey.Power)
        assertEquals("PowerOn", roku.powerMode)
        driver.press(RemoteKey.Power)

        assertEquals("Ready", roku.powerMode)
        assertEquals(listOf("PowerOn", "PowerOff"), roku.keys)
    }

    @Test
    fun `turning on a TV in standby switches its screen on, plain connecting leaves it off`() = runBlocking {
        roku.powerMode = "Ready"
        val driver = driver()
        driver.connect(ConnectIntent.Reconnect)
        assertEquals(failed(FailureReason.TurnedOff), driver.state.value)
        driver.connect()
        assertEquals(failed(FailureReason.TurnedOff), driver.state.value)
        assertEquals(emptyList<String>(), roku.keys)

        driver.connect(ConnectIntent.TurnOn)
        assertTrue(driver.state.value is ConnectionState.Connected)
        assertEquals(listOf("PowerOn"), roku.keys)

        driver.connect(ConnectIntent.TurnOn)
        assertEquals("a TV that is already on is left alone", listOf("PowerOn"), roku.keys)
    }

    @Test
    fun `a TV that goes to standby but keeps answering is reported as off`() = runBlocking {
        val driver = driver(checkEvery = 50.milliseconds)
        driver.connect()
        assertTrue(driver.state.value is ConnectionState.Connected)

        driver.press(RemoteKey.Power)

        eventually { driver.state.value == failed(FailureReason.TurnedOff) }
        assertEquals(listOf("PowerOff"), roku.keys)
    }

    @Test
    fun `a streaming player that is not on still connects`() = runBlocking {
        roku.isTv = false
        roku.powerMode = "Ready"

        assertTrue(connected().state.value is ConnectionState.Connected)
    }

    @Test
    fun `a pasted password arrives intact`() = runBlocking {
        val password = "P@ss w0rd+/?#&=%~'\"\\ñ€漢😀.."
        val driver = connected()

        assertTrue(driver.type("", password).isSuccess)

        assertEquals(password, roku.text)
    }

    @Test
    fun `editing sends backspaces for what was removed`() = runBlocking {
        val driver = connected()

        driver.type("", "hi teh😀")
        driver.type("hi teh😀", "hi the")

        assertEquals("hi the", roku.text)
        assertEquals(3, roku.keys.count { it == "Backspace" })
    }

    @Test
    fun `line breaks in pasted text are not typed or deleted`() = runBlocking {
        val driver = connected()

        driver.type("", "ab\n")
        driver.type("ab\n", "a")

        assertEquals("a", roku.text)
    }

    @Test
    fun `lists installed channels in the TV's order, without its inputs`() = runBlocking {
        val apps = connected().installedApps().getOrThrow()

        assertEquals(listOf("Netflix", "YouTube", "Disney Plus", "Prime Video", "A&E"), apps.map { it.name })
    }

    @Test
    fun `fetches an app icon from the TV`() = runBlocking {
        val driver = connected()

        val icon = driver.appIcon(TvApp("12", "Netflix"))

        assertNotNull(icon)
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte()), icon!!.copyOf(2))
        assertNull(driver.appIcon(TvApp("999", "Gone")))
    }

    @Test
    fun `launches an app, and survives one that is not installed`() = runBlocking {
        val driver = connected()

        assertTrue(driver.send(RemoteCommand.LaunchApp("837")).isSuccess)
        assertTrue(driver.send(RemoteCommand.LaunchApp("999")).isFailure)

        assertEquals(listOf("837"), roku.launched)
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `limited and disabled control are reported as such`() = runBlocking {
        for (mode in listOf("limited", "disabled")) {
            roku.controlMode = mode
            val driver = driver()

            driver.connect()

            assertEquals(mode, failed(FailureReason.RemoteControlDisabled), driver.state.value)
        }
    }

    @Test
    fun `permissive control connects`() = runBlocking {
        roku.controlMode = "permissive"

        connected()
        Unit
    }

    @Test
    fun `limited control is noticed on versions that do not report the setting`() = runBlocking {
        roku.controlMode = "limited"
        roku.reportsControlMode = false
        val driver = driver()

        driver.connect()

        assertEquals(failed(FailureReason.RemoteControlDisabled), driver.state.value)
    }

    @Test
    fun `an older version without the setting connects`() = runBlocking {
        roku.reportsControlMode = false

        connected()
        Unit
    }

    @Test
    fun `a key refused after the setting changed reports control disabled`() = runBlocking {
        val driver = connected()
        roku.controlMode = "limited"

        assertTrue(driver.press(RemoteKey.Home).isFailure)

        assertEquals(failed(FailureReason.RemoteControlDisabled), driver.state.value)
    }

    @Test
    fun `the setting changing is noticed without pressing anything`() = runBlocking {
        val driver = driver(checkEvery = 50.milliseconds)
        driver.connect()

        roku.controlMode = "limited"

        assertEquals(
            failed(FailureReason.RemoteControlDisabled),
            driver.awaitState { it is ConnectionState.Failed },
        )
    }

    @Test
    fun `a TV that goes away is noticed without pressing anything`() = runBlocking {
        val driver = driver(checkEvery = 50.milliseconds)
        driver.connect()

        roku.close()

        assertEquals(failed(FailureReason.ConnectionLost), driver.awaitState { it is ConnectionState.Failed })
    }

    @Test
    fun `one unanswered health check request is forgiven`() = runBlocking {
        val driver = driver(checkEvery = 100.milliseconds)
        driver.connect()

        roku.unanswered.set(1)
        eventually { roku.requests.size >= 4 }

        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `a key that may have arrived is never sent twice`() = runBlocking {
        val driver = connected()
        roku.unanswered.set(1)

        assertTrue(driver.press(RemoteKey.Down).isFailure)

        assertEquals(listOf("Down"), roku.keys)
        assertTrue(driver.state.value is ConnectionState.Connected)
        assertTrue(driver.press(RemoteKey.Up).isSuccess)
    }

    @Test
    fun `a key that never left is sent again`() = runBlocking {
        val refusals = AtomicInteger(1)
        val client = testClient().newBuilder().socketFactory(FlakySocketFactory(refusals)).build()
        val ecp = RokuEcp.create(LOOPBACK, roku.httpPort, client)!!

        val reply = ecp.post("keypress/Home")

        assertTrue(reply is EcpReply.Answered && reply.ok)
        assertEquals(0, refusals.get())
        assertEquals(listOf("Home"), roku.keys)
        ecp.close()
    }

    @Test
    fun `pressing a key on a TV that has gone reports the lost connection`() = runBlocking {
        val driver = connected()
        roku.close()

        assertTrue(driver.press(RemoteKey.Home).isFailure)

        assertEquals(failed(FailureReason.ConnectionLost), driver.state.value)
        assertTrue(driver.press(RemoteKey.Home).isFailure)
    }

    @Test
    fun `reconnects after losing the connection`() = runBlocking {
        val driver = connected()
        roku.unanswered.set(3) // The key, then the check that follows it and its retry.
        driver.press(RemoteKey.Home)
        assertEquals(failed(FailureReason.ConnectionLost), driver.state.value)

        driver.connect()

        assertTrue(driver.state.value is ConnectionState.Connected)
        assertTrue(driver.press(RemoteKey.Back).isSuccess)
    }

    @Test
    fun `nothing listening is unreachable`() = runBlocking {
        val port = roku.httpPort
        roku.close()
        val driver = testDriver(port).also(drivers::add)

        driver.connect()

        assertEquals(failed(FailureReason.Unreachable), driver.state.value)
    }

    @Test
    fun `an address that cannot exist is unreachable`() = runBlocking {
        val driver = testDriver(roku.httpPort, host = "not a host").also(drivers::add)

        driver.connect()

        assertEquals(failed(FailureReason.Unreachable), driver.state.value)
    }

    @Test
    fun `something else on the port is unsupported`() = runBlocking {
        MockWebServer().use { other ->
            other.enqueue(MockResponse().setBody("<html>A printer</html>"))
            other.start()
            val driver = testDriver(other.port).also(drivers::add)

            driver.connect()

            assertEquals(failed(FailureReason.Unsupported), driver.state.value)
        }
    }

    @Test
    fun `disconnecting while connecting stops at once`() = runBlocking {
        roku.delayMillis = 800
        val driver = testDriver(roku.httpPort, client = testClient(5_000)).also(drivers::add)
        val connecting = launch { driver.connect() }
        eventually { roku.requests.isNotEmpty() }

        driver.disconnect()

        withTimeout(500.milliseconds) { connecting.join() }
        assertEquals(ConnectionState.Idle, driver.state.value)
    }

    @Test
    fun `cancelling connect leaves the driver idle`() = runBlocking {
        roku.delayMillis = 800
        val driver = testDriver(roku.httpPort, checkEvery = 50.milliseconds, client = testClient(5_000))
            .also(drivers::add)
        val connecting = launch { driver.connect() }
        eventually { roku.requests.isNotEmpty() }

        withTimeout(500.milliseconds) { connecting.cancelAndJoin() }
        delay(1.seconds)

        assertEquals(ConnectionState.Idle, driver.state.value)
        assertEquals(1, roku.requests.size)
    }

    @Test
    fun `disconnecting ends the health checks and refuses keys`() = runBlocking {
        val driver = driver(checkEvery = 20.milliseconds)
        driver.connect()

        driver.disconnect()
        driver.disconnect()
        delay(100) // Lets a check that was already on the wire arrive.
        val seen = roku.requests.size
        delay(200)

        assertEquals(seen, roku.requests.size)
        assertEquals(ConnectionState.Idle, driver.state.value)
        assertTrue(driver.press(RemoteKey.Home).isFailure)
        assertTrue(driver.installedApps().isFailure)
    }
}
