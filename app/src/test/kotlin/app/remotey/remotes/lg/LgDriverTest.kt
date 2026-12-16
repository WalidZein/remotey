package app.remotey.remotes.lg

import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.net.LanHttp
import app.remotey.tvsim.lg.FakeLg
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LgDriverTest {

    private val fakes = mutableListOf<FakeLg>()
    private val drivers = mutableListOf<LgDriver>()
    private val credentials = MemoryCredentials()
    private val woken = CopyOnWriteArrayList<String>()

    @After
    fun tearDown() = runBlocking {
        drivers.forEach { it.disconnect() }
        fakes.forEach { it.close() }
    }

    private fun fake(
        rejectsSignedManifest: Boolean = false,
        acceptsPlain: Boolean = true,
        promptExpiresMs: Long = 120_000,
        securePort: Int = 0,
        plainPort: Int = 0,
    ) = FakeLg(
        bindHost = HOST,
        requestedSecurePort = securePort,
        requestedPlainPort = plainPort,
        requestedSsdpPort = 0,
        requestedDescriptionPort = 0,
        acceptsPlain = acceptsPlain,
        rejectsSignedManifest = rejectsSignedManifest,
        promptExpiresMs = promptExpiresMs,
    ).also { fakes += it }

    private fun driver(
        ports: LgPorts,
        timing: LgTiming = FAST,
        wake: suspend (String, String) -> Unit = { mac, _ -> woken += mac },
    ) = LgDriver(TvAddress(HOST), credentials, timing, ports, LanHttp.client, wake).also { drivers += it }

    private fun driver(tv: FakeLg, timing: LgTiming = FAST) = driver(LgPorts(tv.securePort, tv.plainPort), timing)

    private fun started(fake: FakeLg) = fake.also { it.start() }

    private suspend fun connected(driver: LgDriver) {
        driver.connect()
        assertTrue("state is ${driver.state.value}", driver.state.value is ConnectionState.Connected)
    }

    private suspend fun eventually(what: String, check: () -> Boolean) {
        withTimeout(3_000) {
            while (!check()) delay(10)
        }
        assertTrue(what, check())
    }

    @Test
    fun `first connection asks on the TV, then remembers the pairing`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)

        val prompt = launch(Dispatchers.Default) {
            assertEquals(
                ConnectionState.Pairing(PairingChallenge.ApproveOnTv),
                driver.state.first { it is ConnectionState.Pairing },
            )
        }
        connected(driver)
        prompt.join()

        assertNotNull(credentials.values[LgDriver.CLIENT_KEY])
        assertNotNull(credentials.values[LgDriver.CERTIFICATE])
        eventually("MAC addresses learned") {
            credentials.values[LgDriver.MACS] == "a8:23:fe:01:02:03,a8:23:fe:01:02:04"
        }
    }

    @Test
    fun `a saved pairing reconnects without asking again`() = runBlocking {
        val tv = started(fake())
        val first = driver(tv)
        connected(first)
        first.disconnect()

        val states = CopyOnWriteArrayList<ConnectionState>()
        val second = driver(tv)
        val watcher = launch(Dispatchers.Default) { second.state.collect { states += it } }
        connected(second)
        watcher.cancel()

        assertEquals(1, tv.pairingPrompts.size)
        assertTrue(states.none { it is ConnectionState.Pairing })
    }

    @Test
    fun `deny on the TV is reported as rejected`() = runBlocking {
        val tv = started(fake()).apply { prompt = FakeLg.Prompt.Deny }
        val driver = driver(tv)
        driver.connect()
        assertEquals(ConnectionState.Failed(FailureReason.PairingRejected), driver.state.value)
        assertNull(credentials.values[LgDriver.CLIENT_KEY])
    }

    @Test
    fun `a prompt the TV took down by itself is reported as timed out`() = runBlocking {
        val tv = started(fake(promptExpiresMs = 300)).apply { prompt = FakeLg.Prompt.Ignore }
        val driver = driver(tv, FAST.copy(promptExpiresMs = 200))
        driver.connect()
        assertEquals(ConnectionState.Failed(FailureReason.PairingTimedOut), driver.state.value)
    }

    @Test
    fun `a prompt nobody answers times out`() = runBlocking {
        val tv = started(fake()).apply { prompt = FakeLg.Prompt.Ignore }
        val driver = driver(tv, FAST.copy(promptMs = 300))
        driver.connect()
        assertEquals(ConnectionState.Failed(FailureReason.PairingTimedOut), driver.state.value)
    }

    @Test
    fun `a TV that forgot the phone asks again and the new key is kept`() = runBlocking {
        val tv = started(fake())
        val first = driver(tv)
        connected(first)
        first.disconnect()
        val oldKey = credentials.values[LgDriver.CLIENT_KEY]

        tv.forgetPairings()
        connected(driver(tv))

        assertEquals(2, tv.pairingPrompts.size)
        assertNotEquals(oldKey, credentials.values[LgDriver.CLIENT_KEY])
    }

    @Test
    fun `a changed certificate is left for the user to judge`() = runBlocking {
        val first = driver(started(fake()))
        connected(first)
        first.disconnect()
        val paired = credentials.values.toMap()

        val impostor = started(fake())
        val again = driver(impostor)
        again.connect()

        assertEquals(ConnectionState.Failed(FailureReason.IdentityChanged), again.state.value)
        assertEquals(paired, credentials.values.toMap())
        assertEquals(0, impostor.pairingPrompts.size)
    }

    @Test
    fun `webOS 26 pairs with the unsigned manifest and keeps using it`() = runBlocking {
        val tv = started(fake(rejectsSignedManifest = true))
        val first = driver(tv)
        connected(first)
        first.disconnect()
        assertEquals("unsigned", credentials.values[LgDriver.MANIFEST])

        val second = driver(tv)
        connected(second)
        assertEquals(1, tv.pairingPrompts.size)
        assertTrue(second.send(RemoteCommand.Press(RemoteKey.Home)).isSuccess)
        eventually("button arrived") { tv.buttons == listOf("HOME") }
    }

    @Test
    fun `an old TV without TLS is reached on the plain port`() = runBlocking {
        val tv = started(fake())
        val driver = driver(LgPorts(secure = closedPort(), plain = tv.plainPort))
        connected(driver)
        assertNull(credentials.values[LgDriver.CERTIFICATE])
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Up)).isSuccess)
        eventually("button arrived") { tv.buttons == listOf("UP") }
    }

    @Test
    fun `a TV paired over TLS is never tried without it`() = runBlocking {
        val tv = started(fake())
        val first = driver(tv)
        connected(first)
        first.disconnect()

        val downgraded = driver(LgPorts(secure = closedPort(), plain = tv.plainPort))
        downgraded.connect()
        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), downgraded.state.value)
    }

    @Test
    fun `every key on the LG remote is supported`() {
        val keys = LgTv.layout.allKeys + RemoteKey.Backspace + RemoteKey.Enter
        assertEquals(emptySet<RemoteKey>(), keys - LgKeys.SUPPORTED)
    }

    @Test
    fun `every key reaches the TV in order`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)
        val keys = LgTv.layout.allKeys - RemoteKey.Power - RemoteKey.Input

        keys.forEach { assertTrue("$it", driver.send(RemoteCommand.Press(it)).isSuccess) }
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Input)).isSuccess)
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Power)).isSuccess)

        val expected = keys.map { if (it == RemoteKey.PlayPause) "PAUSE" else LgKeys.BUTTONS.getValue(it) }
        eventually("all buttons arrived") { tv.buttons.size == expected.size }
        assertEquals(expected, tv.buttons)
        assertEquals(emptyList<String>(), tv.invalidFrames)
        assertEquals(listOf("com.webos.app.inputpicker"), tv.launched)
        eventually("TV switched off") { tv.powerState == "Active Standby" }
    }

    @Test
    fun `play and pause alternate`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)
        repeat(3) { driver.send(RemoteCommand.Press(RemoteKey.PlayPause)) }
        eventually("buttons arrived") { tv.buttons == listOf("PAUSE", "PLAY", "PAUSE") }
    }

    @Test
    fun `a TV that says nothing about power still connects`() = runBlocking {
        val tv = started(fake())
        tv.reportsPower = false
        connected(driver(tv))
    }

    @Test
    fun `a TV in standby stays off until the user turns it on`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)
        eventually("MAC learned") { credentials.values[LgDriver.MACS] != null }
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Power)).isSuccess)
        eventually("TV switched off") { tv.powerState == "Active Standby" }
        eventually("noticed") { driver.state.value == ConnectionState.Failed(FailureReason.TurnedOff) }

        val quiet = driver(tv)
        withTimeout(5_000) { quiet.connect(ConnectIntent.Reconnect) }
        assertEquals(ConnectionState.Failed(FailureReason.TurnedOff), quiet.state.value)
        assertEquals(emptyList<String>(), woken)

        val waking = driver(tv)
        launch { waking.connect(ConnectIntent.TurnOn) }
        eventually("woken") { woken.isNotEmpty() }
        assertEquals(listOf("a8:23:fe:01:02:03", "a8:23:fe:01:02:04"), woken.distinct())
        tv.turnOn()
        eventually("connected") { waking.state.value is ConnectionState.Connected }
    }

    @Test
    fun `typing keeps the TV's text field the same as the phone's`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)

        suspend fun type(previous: String, current: String) {
            assertTrue(driver.send(RemoteCommand.EditText(previous, current)).isSuccess)
            assertEquals(current, tv.textField)
        }
        type("", "h")
        type("h", "hel")
        type("hel", "he")
        type("he", "teh")
        type("teh", "the 😀")
        type("the 😀", "the ")
        type("the ", "")

        driver.send(RemoteCommand.EditText("", "ab"))
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Backspace)).isSuccess)
        assertEquals("a", tv.textField)
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Enter)).isSuccess)
        assertEquals(1, tv.enterPresses.size)
    }

    @Test
    fun `apps are listed, launched and their icons come from the TV`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)

        val apps = driver.installedApps().getOrThrow()
        assertEquals(tv.apps.map { it.id }, apps.map { it.id })
        assertEquals("Netflix", apps.first().name)
        assertNotNull(driver.appIcon(apps.first()))
        assertNull(driver.appIcon(TvApp("x", "Elsewhere", "http://203.0.113.9/icon.png")))

        assertTrue(driver.send(RemoteCommand.LaunchApp("netflix")).isSuccess)
        assertEquals(listOf("netflix"), tv.launched)
        assertTrue(driver.send(RemoteCommand.LaunchApp("not.installed")).isFailure)
    }

    @Test
    fun `a dropped connection is noticed`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)

        tv.dropConnections()
        withTimeout(3_000) { driver.state.first { it == ConnectionState.Failed(FailureReason.ConnectionLost) } }
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Up)).isFailure)
        connected(driver)
    }

    @Test
    fun `only the button connection dropping is repaired quietly`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)

        tv.dropPointerSockets()
        delay(100)
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Down)).isSuccess)
        eventually("button arrived") { tv.buttons == listOf("DOWN") }
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `nothing listening is unreachable, without waiting for a wake-up`() = runBlocking {
        val driver = driver(LgPorts(closedPort(), closedPort()))
        val started = System.nanoTime()
        driver.connect()
        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), driver.state.value)
        assertTrue(woken.isEmpty())
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000)
    }

    @Test
    fun `turning on wakes a paired TV and connects`() = runBlocking {
        val secure = closedPort()
        val plain = closedPort()
        val tv = fake(securePort = secure, plainPort = plain)
        credentials.values[LgDriver.MACS] = "a8:23:fe:01:02:03"
        val driver = driver(LgPorts(secure, plain), wake = { mac, _ ->
            woken += mac
            tv.start()
        })
        driver.connect(ConnectIntent.TurnOn)
        assertTrue(driver.state.value is ConnectionState.Connected)
        assertEquals(listOf("a8:23:fe:01:02:03"), woken)
    }

    @Test
    fun `only turning on wakes the TV`() = runBlocking {
        credentials.values[LgDriver.MACS] = "a8:23:fe:01:02:03"
        for (intent in listOf(ConnectIntent.Open, ConnectIntent.Reconnect)) {
            val driver = driver(LgPorts(closedPort(), closedPort()))
            driver.connect(intent)
            assertEquals(ConnectionState.Failed(FailureReason.Unreachable), driver.state.value)
        }
        assertEquals(emptyList<String>(), woken)
    }

    @Test
    fun `a TV that stays asleep fails after the wake window`() = runBlocking {
        credentials.values[LgDriver.MACS] = "a8:23:fe:01:02:03"
        val driver = driver(LgPorts(closedPort(), closedPort()))
        driver.connect(ConnectIntent.TurnOn)
        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), driver.state.value)
        assertEquals(listOf("a8:23:fe:01:02:03"), woken)
    }

    @Test
    fun `disconnecting while the TV asks leaves nothing open`() = runBlocking {
        val tv = started(fake()).apply { prompt = FakeLg.Prompt.Ignore }
        val driver = driver(tv)
        val connecting = launch(Dispatchers.Default) { driver.connect() }
        withTimeout(3_000) { driver.state.first { it is ConnectionState.Pairing } }

        driver.disconnect()
        withTimeout(1_000) { connecting.join() }
        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually("TV sees no connection") { tv.openConnections == 0 }
    }

    @Test
    fun `cancelling connect while the TV asks leaves nothing open`() = runBlocking {
        val tv = started(fake()).apply { prompt = FakeLg.Prompt.Ignore }
        val driver = driver(tv)
        val connecting = CoroutineScope(Dispatchers.Default).launch { driver.connect() }
        withTimeout(3_000) { driver.state.first { it is ConnectionState.Pairing } }

        connecting.cancel()
        withTimeout(1_000) { connecting.join() }
        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually("TV sees no connection") { tv.openConnections == 0 }
        assertFalse(driver.send(RemoteCommand.Press(RemoteKey.Up)).isSuccess)
    }

    @Test
    fun `disconnect closes both connections`() = runBlocking {
        val tv = started(fake())
        val driver = driver(tv)
        connected(driver)
        eventually("both connections open") { tv.openConnections == 2 }
        driver.disconnect()
        driver.disconnect()
        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually("TV sees no connection") { tv.openConnections == 0 }
    }

    private class MemoryCredentials : Credentials {
        val values = ConcurrentHashMap<String, String>()
        override suspend fun get(name: String): String? = values[name]
        override suspend fun set(name: String, value: String?) {
            if (value == null) values.remove(name) else values[name] = value
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
        val FAST = LgTiming(connectMs = 1_000, replyMs = 1_000, powerMs = 300, promptMs = 5_000, pingMs = 500, wakeWindowMs = 1_500, wakeRetryMs = 100)

        /** A port nobody listens on, so connecting is refused at once. */
        fun closedPort(): Int = ServerSocket(0).use { it.localPort }
    }
}
