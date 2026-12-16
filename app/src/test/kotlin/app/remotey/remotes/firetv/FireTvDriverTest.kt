package app.remotey.remotes.firetv

import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.tvsim.firetv.FakeFireTv
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FireTvDriverTest {

    private val tvs = mutableListOf<FakeFireTv>()
    private val drivers = mutableListOf<FireTvDriver>()
    private val credentials = MemoryCredentials()

    private val timing = FireTvDriver.Timing(
        probeMs = 500,
        requestMs = 2_000,
        wakeBudgetMs = 1_000,
        wakeIntervalMs = 300,
        pollMs = 20,
        heartbeatMs = 100,
        tokenRetryMs = 10,
    )

    @After
    fun tearDown() = runBlocking {
        drivers.forEach { it.disconnect() }
        tvs.forEach { it.close() }
    }

    private fun tv(apiInstalled: Boolean = true, volumeSupported: Boolean = true) =
        FakeFireTv(InetAddress.getLoopbackAddress(), 0, 0, 0, apiInstalled, volumeSupported, wakeDelayMs = 0)
            .also { it.start(); tvs += it }

    private fun driver(tv: FakeFireTv, timing: FireTvDriver.Timing = this.timing) =
        driver(tv.apiPort, tv.dialPort, timing)

    private fun driver(apiPort: Int, dialPort: Int, timing: FireTvDriver.Timing = this.timing) =
        FireTvDriver(TvAddress("127.0.0.1"), credentials, apiPort, dialPort, timing).also { drivers += it }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000) { block() } }

    private suspend fun FireTvDriver.pairWith(tv: FakeFireTv): ConnectionState.Connected {
        connect()
        assertEquals(ConnectionState.Pairing(PairingChallenge.EnterCode(4)), state.value)
        submitPairingCode(checkNotNull(tv.shownPin))
        return state.value as ConnectionState.Connected
    }

    private suspend fun FireTvDriver.awaitState(expected: ConnectionState) = withTimeout(5_000) {
        state.first { it == expected }
    }

    @Test
    fun `pairs with the PIN on the TV and remembers it`() = test {
        val tv = tv()
        val connected = driver(tv).pairWith(tv)

        assertTrue(connected.capabilities.textInput)
        assertTrue(connected.capabilities.installedApps)
        assertEquals(setOf(RemoteKey.Enter), connected.capabilities.missingKeys)
        assertNull("the PIN leaves the screen", tv.shownPin)
        assertNotNull(credentials.values["token"])
        assertNotNull(credentials.values["certificate"])
    }

    @Test
    fun `a wrong code shows a fresh PIN and the right one then pairs`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.connect()
        val first = tv.shownPin

        driver.submitPairingCode(if (first == "0000") "1111" else "0000")

        assertEquals(ConnectionState.Pairing(PairingChallenge.EnterCode(4, wrongCode = true)), driver.state.value)
        assertNotNull(tv.shownPin)
        driver.submitPairingCode(tv.shownPin!!)
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `waits while the TV accepts the PIN but has no token yet`() = test {
        val tv = tv()
        tv.tokenPendingReplies = 2
        val connected = driver(tv).pairWith(tv)
        assertNotNull(connected)
    }

    @Test
    fun `too many wrong codes end pairing as rejected`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.connect()
        repeat(5) { driver.submitPairingCode("abcd") }

        assertEquals(ConnectionState.Failed(FailureReason.PairingRejected), driver.state.value)
        assertNull(credentials.values["token"])
    }

    @Test
    fun `an unanswered PIN times out and leaves the screen`() = test {
        val tv = tv()
        val driver = driver(tv, timing.copy(pinLifetimeMs = 200))
        driver.connect()
        assertNotNull(tv.shownPin)

        driver.awaitState(ConnectionState.Failed(FailureReason.PairingTimedOut))
        assertNull(tv.shownPin)
    }

    @Test
    fun `disconnecting while pairing takes the PIN off the TV`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.connect()
        driver.disconnect()

        assertEquals(ConnectionState.Idle, driver.state.value)
        assertNull(tv.shownPin)
    }

    @Test
    fun `reconnects with saved credentials without a PIN`() = test {
        val tv = tv()
        driver(tv).apply { pairWith(tv); disconnect() }

        val again = driver(tv)
        again.connect()

        assertTrue(again.state.value is ConnectionState.Connected)
        assertNull(tv.shownPin)
    }

    @Test
    fun `pairs again when the TV forgot this phone`() = test {
        val tv = tv()
        driver(tv).apply { pairWith(tv); disconnect() }
        val oldToken = credentials.values["token"]
        tv.revokeAll()

        val again = driver(tv)
        val connected = again.pairWith(tv)

        assertNotNull(connected)
        assertNotEquals(oldToken, credentials.values["token"])
    }

    @Test
    fun `a token revoked while connected drops the connection and the token`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)
        tv.revokeAll()

        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Home)).isFailure)
        assertEquals(ConnectionState.Failed(FailureReason.ConnectionLost), driver.state.value)
        assertNull(credentials.values["token"])
    }

    @Test
    fun `a different certificate is left for the user to judge`() = test {
        val tv = tv()
        driver(tv).apply { pairWith(tv); disconnect() }
        val paired = credentials.values.toMap()
        tv.replaceCertificate()

        val again = driver(tv)
        again.connect()

        assertEquals(ConnectionState.Failed(FailureReason.IdentityChanged), again.state.value)
        assertEquals(paired, credentials.values.toMap())
        assertNull(tv.shownPin)
    }

    @Test
    fun `every key on the remote reaches the TV`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)
        val keys = FireTv.layout.allKeys + RemoteKey.Backspace

        for (key in keys) assertTrue("$key", driver.send(RemoteCommand.Press(key)).isSuccess)

        val expected = keys.map { EXPECTED_ON_TV.getValue(it) }
        assertEquals(expected, tv.presses)
    }

    @Test
    fun `every layout key has an API call`() {
        val unsupported = (FireTv.layout.allKeys + RemoteKey.Backspace).filter { FireTvApi.keyCall(it) == null }
        assertEquals(emptyList<RemoteKey>(), unsupported)
    }

    @Test
    fun `keys the API does not have fail instead of vanishing`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)

        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Enter)).isFailure)
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `keys arrive in the order they were sent`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)
        val keys = List(30) { if (it % 2 == 0) RemoteKey.Up else RemoteKey.Down }

        keys.map { key -> launch(start = CoroutineStart.UNDISPATCHED) { driver.send(RemoteCommand.Press(key)) } }.joinAll()

        assertEquals(keys.map { EXPECTED_ON_TV.getValue(it) }, tv.presses)
    }

    @Test
    fun `sticks without TV volume control report those keys missing`() = test {
        val tv = tv(volumeSupported = false)
        val connected = driver(tv).pairWith(tv)

        val expected = setOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute, RemoteKey.Power)
        assertEquals(expected + RemoteKey.Enter, connected.capabilities.missingKeys)
    }

    @Test
    fun `typing replaces the field when the TV keyboard is up`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)

        for ((previous, current) in listOf("" to "he", "he" to "hello", "hello" to "help me 😀")) {
            assertTrue(driver.send(RemoteCommand.EditText(previous, current)).isSuccess)
        }

        assertEquals("help me 😀", tv.fieldText)
    }

    @Test
    fun `typing goes letter by letter on TVs that only take keystrokes`() = test {
        val tv = tv()
        tv.keyboardVisible = false
        val driver = driver(tv)
        driver.pairWith(tv)

        for ((previous, current) in listOf("" to "teh", "teh" to "the", "the" to "the 😀", "the 😀" to "the ")) {
            assertTrue(driver.send(RemoteCommand.EditText(previous, current)).isSuccess)
        }

        assertEquals("the ", tv.fieldText)
    }

    @Test
    fun `launches apps and lists the installed ones`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)

        assertTrue(driver.send(RemoteCommand.LaunchApp("com.netflix.ninja")).isSuccess)
        assertEquals(listOf("app:com.netflix.ninja"), tv.presses)

        val apps = driver.installedApps().getOrThrow()
        assertEquals(
            listOf(TvApp("com.netflix.ninja", "Netflix"), TvApp("com.amazon.firetv.youtube", "YouTube"), TvApp("com.amazon.cloud9", "Prime Video")),
            apps,
        )
    }

    @Test
    fun `notices on its own when the TV goes away`() = test {
        val tv = tv()
        val driver = driver(tv)
        driver.pairWith(tv)

        tv.goIdle()

        driver.awaitState(ConnectionState.Failed(FailureReason.ConnectionLost))
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Home)).isFailure)
    }

    @Test
    fun `wakes an idle TV while connecting`() = test {
        val tv = tv()
        driver(tv).apply { pairWith(tv); disconnect() }
        tv.goIdle()

        val again = driver(tv)
        again.connect()

        assertTrue(again.state.value is ConnectionState.Connected)
        assertTrue(tv.dialLaunches > 0)
    }

    @Test
    fun `leaves an idle TV alone when only reconnecting`() = test {
        val tv = tv()
        driver(tv).apply { pairWith(tv); disconnect() }
        tv.goIdle()

        val again = driver(tv)
        again.connect(ConnectIntent.Reconnect)

        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), again.state.value)
        assertEquals(0, tv.dialLaunches)
    }

    @Test
    fun `a device that answers DIAL but has no remote API is unsupported`() = test {
        val tv = tv(apiInstalled = false)
        val driver = driver(tv)
        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.Unsupported), driver.state.value)
        assertTrue(tv.dialLaunches > 0)
    }

    @Test
    fun `nothing answering is unreachable`() = test {
        val driver = driver(freePort(), freePort())
        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), driver.state.value)
    }

    @Test
    fun `cancelling a connect stops waking the TV`() = test {
        val tv = tv(apiInstalled = false)
        val driver = driver(tv, timing.copy(wakeBudgetMs = 60_000, wakeIntervalMs = 50))

        val connecting = launch { driver.connect() }
        withTimeout(5_000) { while (tv.dialLaunches == 0) delay(10) }
        connecting.cancel()
        connecting.join()
        val launches = tv.dialLaunches
        delay(300)

        assertEquals(ConnectionState.Idle, driver.state.value)
        assertEquals(launches, tv.dialLaunches)
    }

    @Test
    fun `sending before connecting fails`() = test {
        val driver = driver(tv())
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Home)).isFailure)
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private class MemoryCredentials : Credentials {
        val values = ConcurrentHashMap<String, String>()

        override suspend fun get(name: String): String? = values[name]

        override suspend fun set(name: String, value: String?) {
            if (value == null) values.remove(name) else values[name] = value
        }
    }

    private companion object {
        val EXPECTED_ON_TV = mapOf(
            RemoteKey.Power to "power",
            RemoteKey.Up to "dpad_up",
            RemoteKey.Down to "dpad_down",
            RemoteKey.Left to "dpad_left",
            RemoteKey.Right to "dpad_right",
            RemoteKey.Select to "select",
            RemoteKey.Back to "back",
            RemoteKey.Home to "home",
            RemoteKey.Menu to "menu",
            RemoteKey.VolumeUp to "volume_up",
            RemoteKey.VolumeDown to "volume_down",
            RemoteKey.Mute to "mute",
            RemoteKey.Rewind to "scan:back",
            RemoteKey.PlayPause to "play",
            RemoteKey.FastForward to "scan:forward",
            RemoteKey.Settings to "app:settings",
            RemoteKey.Backspace to "backspace",
        )
    }
}
