package app.remotey.ui

import androidx.lifecycle.viewModelScope
import app.remotey.FakeDiscovery
import app.remotey.FakeDriver
import app.remotey.MainDispatcherRule
import app.remotey.MemoryDataStore
import app.remotey.NoNetwork
import app.remotey.core.Capabilities
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState.Connected
import app.remotey.core.ConnectionState.Connecting
import app.remotey.core.ConnectionState.Failed
import app.remotey.core.ConnectionState.Pairing
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey
import app.remotey.core.TextBox
import app.remotey.core.TvApp
import app.remotey.data.TvFinder
import app.remotey.data.TvRepository
import app.remotey.testBrand
import app.remotey.testTv
import app.remotey.ui.remote.Link
import app.remotey.ui.remote.RemoteViewModel
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val discovery = FakeDiscovery()
    private val drivers = mutableListOf<FakeDriver>()
    private var onConnect: suspend (FakeDriver) -> Unit = { it.state.value = Connected(Capabilities()) }
    private val popular = listOf(TvApp("n", "Netflix"), TvApp("y", "YouTube"))
    private val brand = testBrand(discovery = discovery, popularApps = popular) { address, credentials ->
        FakeDriver(address, credentials).also {
            it.onConnect = { driver -> onConnect(driver) }
            drivers += it
        }
    }
    private val repository = TvRepository(MemoryDataStore())
    private val online = MutableStateFlow(true)

    private val viewModels = mutableListOf<RemoteViewModel>()

    /** An open remote never stops looking for its TV, so the clock only runs out once it is closed. */
    private fun remoteTest(body: suspend TestScope.() -> Unit) = runTest(main.dispatcher, timeout = 10.seconds) {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private suspend fun TestScope.viewModel(): RemoteViewModel {
        repository.markUsed(testTv("1"), now = 1)
        return RemoteViewModel(
            "test:1",
            repository,
            TvFinder(listOf(brand), NoNetwork, repository, main.dispatcher),
            { id -> brand.takeIf { it.id == id } },
            online,
            wake = { _, _ -> },
            now = { testScheduler.currentTime },
            background = main.dispatcher,
        ).also { viewModels += it }
    }

    /** Long enough to see where things end up. A missing TV is looked for as long as the remote is open. */
    private fun TestScope.settle() = advanceTimeBy(60_000)

    private fun fail(reason: FailureReason): suspend (FakeDriver) -> Unit = { it.state.value = Failed(reason) }

    @Test
    fun `connects when shown and delivers keys in order`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        assertEquals(Link.Ready, vm.state.value.link)

        vm.press(RemoteKey.Up)
        vm.press(RemoteKey.Select)
        runCurrent()
        assertEquals(
            listOf(RemoteCommand.Press(RemoteKey.Up), RemoteCommand.Press(RemoteKey.Select)),
            drivers.single().sent,
        )
    }

    @Test
    fun `a key pressed while connecting is delivered once connected`() = remoteTest {
        onConnect = { kotlinx.coroutines.delay(1_000); it.state.value = Connected(Capabilities()) }
        val vm = viewModel()
        vm.start()
        runCurrent()
        vm.press(RemoteKey.PlayPause)
        advanceTimeBy(1_500)
        assertEquals(listOf(RemoteCommand.Press(RemoteKey.PlayPause)), drivers.single().sent)
    }

    @Test
    fun `a key pressed long before the connection is forgotten`() = remoteTest {
        onConnect = { kotlinx.coroutines.delay(10_000); it.state.value = Connected(Capabilities()) }
        val vm = viewModel()
        vm.start()
        runCurrent()
        vm.press(RemoteKey.Power)
        advanceTimeBy(11_000)
        assertEquals(Link.Ready, vm.state.value.link)
        assertTrue(drivers.single().sent.isEmpty())
    }

    @Test
    fun `a dropped connection is restored without bothering the user`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        drivers.single().state.value = Failed(FailureReason.ConnectionLost)
        runCurrent()
        assertEquals(Link.Ready, vm.state.value.link)
        assertEquals(2, drivers.size)
        assertTrue(drivers.first().disconnected)
    }

    @Test
    fun `an unreachable TV is reported after retrying`() = remoteTest {
        onConnect = fail(FailureReason.Unreachable)
        val vm = viewModel()
        vm.start()
        settle()
        assertEquals(Link.Problem(FailureReason.Unreachable), vm.state.value.link)
    }

    @Test
    fun `the remote comes back by itself when the TV does`() = remoteTest {
        onConnect = fail(FailureReason.Unreachable)
        val vm = viewModel()
        vm.start()
        settle()
        val shown = mutableListOf<Link>()
        backgroundScope.launch { vm.state.collect { if (shown.lastOrNull() != it.link) shown += it.link } }
        settle()
        onConnect = { it.state.value = Connected(Capabilities()) }
        settle()
        assertEquals(listOf(Link.Problem(FailureReason.Unreachable), Link.Ready), shown)
        assertEquals(ConnectIntent.Reconnect, drivers.last().intents.single())
    }

    @Test
    fun `pairing that breaks off does not leave its screen behind`() = remoteTest {
        onConnect = fail(FailureReason.TurnedOff)
        val vm = viewModel()
        vm.start()
        settle()
        onConnect = { it.state.value = Pairing(PairingChallenge.ApproveOnTv) }
        settle()
        assertTrue(vm.state.value.link is Link.Pairing)

        onConnect = fail(FailureReason.Unreachable)
        drivers.last().state.value = Failed(FailureReason.ConnectionLost)
        runCurrent()
        assertEquals(Link.Problem(FailureReason.ConnectionLost), vm.state.value.link)
    }

    @Test
    fun `an unreachable TV that turns out to be in standby is called off, and stays so`() = remoteTest {
        onConnect = fail(FailureReason.Unreachable)
        val vm = viewModel()
        vm.start()
        settle()
        onConnect = fail(FailureReason.TurnedOff)
        settle()
        assertEquals(Link.Problem(FailureReason.TurnedOff), vm.state.value.link)
        onConnect = fail(FailureReason.Unreachable)
        settle()
        assertEquals(Link.Problem(FailureReason.TurnedOff), vm.state.value.link)
    }

    @Test
    fun `tries at once when the phone is back on Wi-Fi`() = remoteTest {
        online.value = false
        onConnect = fail(FailureReason.ConnectionLost)
        val vm = viewModel()
        vm.start()
        runCurrent()
        assertTrue(vm.state.value.offline)
        assertEquals(Link.Problem(FailureReason.ConnectionLost), vm.state.value.link)

        onConnect = { it.state.value = Connected(Capabilities()) }
        online.value = true
        runCurrent()
        assertFalse(vm.state.value.offline)
        assertEquals(Link.Ready, vm.state.value.link)
    }

    @Test
    fun `joining Wi-Fi never shows a problem from before`() = remoteTest {
        online.value = false
        onConnect = fail(FailureReason.Unreachable)
        val vm = viewModel()
        vm.start()
        settle()
        val shown = mutableListOf<Link>()
        backgroundScope.launch { vm.state.collect { if (!it.offline && shown.lastOrNull() != it.link) shown += it.link } }
        online.value = true
        runCurrent()
        onConnect = { it.state.value = Connected(Capabilities()) }
        settle()
        assertEquals(listOf(Link.Connecting, Link.Ready), shown)
    }

    @Test
    fun `losing the TV after Wi-Fi came back is noticed at once`() = remoteTest {
        online.value = false
        onConnect = fail(FailureReason.Unreachable)
        val vm = viewModel()
        vm.start()
        settle()
        onConnect = { it.state.value = Connected(Capabilities()) }
        online.value = true
        settle()
        assertEquals(Link.Ready, vm.state.value.link)

        vm.press(RemoteKey.Power)
        runCurrent()
        onConnect = fail(FailureReason.Unreachable)
        drivers.last().state.value = Failed(FailureReason.ConnectionLost)
        runCurrent()
        assertEquals(Link.Problem(FailureReason.TurnedOff), vm.state.value.link)
    }

    @Test
    fun `Wi-Fi that comes and goes twice shows no old problem`() = remoteTest {
        online.value = false
        onConnect = fail(FailureReason.Unreachable)
        val vm = viewModel()
        vm.start()
        settle()
        onConnect = { it.state.value = Connecting }
        online.value = true
        runCurrent()
        val attempt = drivers.last()
        online.value = false
        runCurrent()
        online.value = true
        runCurrent()
        onConnect = { it.state.value = Connected(Capabilities()) }
        attempt.state.value = Failed(FailureReason.Unreachable)
        runCurrent()
        assertEquals(Link.Connecting, vm.state.value.link)
        advanceTimeBy(1_000)
        assertEquals(Link.Ready, vm.state.value.link)
    }

    @Test
    fun `coming back to the screen neither asks again nor wakes the TV`() = remoteTest {
        onConnect = fail(FailureReason.PairingRejected)
        val declined = viewModel()
        declined.start()
        settle()
        declined.stop()
        settle()
        declined.start()
        settle()
        assertEquals(1, drivers.size)

        drivers.clear()
        onConnect = fail(FailureReason.TurnedOff)
        val off = viewModel()
        off.start()
        settle()
        off.stop()
        settle()
        drivers.clear()
        off.start()
        settle()
        assertEquals(Link.Problem(FailureReason.TurnedOff), off.state.value.link)
        assertEquals(setOf(ConnectIntent.Reconnect), drivers.flatMap { it.intents }.toSet())
    }

    @Test
    fun `follows the TV to a new address`() = remoteTest {
        onConnect = {
            it.state.value = if (it.address.host == "192.168.1.77") Connected(Capabilities()) else Failed(FailureReason.Unreachable)
        }
        discovery.announced = flowOf(testTv("1", host = "192.168.1.77"))
        val vm = viewModel()
        vm.start()
        advanceUntilIdle()
        assertEquals(Link.Ready, vm.state.value.link)
    }

    @Test
    fun `being declined on the TV is not retried`() = remoteTest {
        onConnect = fail(FailureReason.PairingRejected)
        val vm = viewModel()
        vm.start()
        advanceUntilIdle()
        assertEquals(Link.Problem(FailureReason.PairingRejected), vm.state.value.link)
        assertEquals(1, drivers.size)
    }

    @Test
    fun `a second wrong code still lets the user try again`() = remoteTest {
        val wrong = Pairing(PairingChallenge.EnterCode(4, wrongCode = true))
        onConnect = { driver ->
            driver.state.value = Pairing(PairingChallenge.EnterCode(4))
            driver.onCode = { driver.state.value = wrong }
        }
        val vm = viewModel()
        vm.start()
        runCurrent()
        repeat(2) { attempt ->
            vm.submitCode("1234")
            assertTrue((vm.state.value.link as Link.Pairing).checking)
            runCurrent()
            assertEquals(Link.Pairing(wrong.challenge, rejections = attempt + 1), vm.state.value.link)
        }
    }

    @Test
    fun `says so when the TV cannot open an app`() = remoteTest {
        val vm = viewModel()
        val failed = mutableListOf<TvApp>()
        backgroundScope.launch { vm.failedLaunches.collect(failed::add) }
        vm.start()
        runCurrent()
        vm.launchApp(popular[0])
        runCurrent()
        assertEquals(emptyList<TvApp>(), failed)

        drivers.single().answer = Result.failure(IOException("404"))
        vm.launchApp(popular[1])
        runCurrent()
        assertEquals(listOf(popular[1]), failed)
    }

    @Test
    fun `the connection outlives a glance at another app but not a long absence`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        vm.stop()
        advanceTimeBy(RemoteViewModel.LINGER_MS - 1)
        vm.start()
        advanceUntilIdle()
        assertFalse(drivers.single().disconnected)

        vm.stop()
        advanceUntilIdle()
        assertTrue(drivers.single().disconnected)

        vm.start()
        runCurrent()
        assertEquals(2, drivers.size)
        assertEquals(Link.Ready, vm.state.value.link)
    }

    @Test
    fun `a TV switched off with Power stays off`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        vm.press(RemoteKey.Power)
        runCurrent()
        onConnect = fail(FailureReason.Unreachable)
        drivers.single().state.value = Failed(FailureReason.ConnectionLost)
        settle()
        assertEquals(Link.Problem(FailureReason.TurnedOff), vm.state.value.link)
        assertEquals(setOf(ConnectIntent.Reconnect), drivers.drop(1).flatMap { it.intents }.toSet())

        onConnect = { it.state.value = Connected(Capabilities()) }
        vm.turnOn()
        runCurrent()
        assertEquals(Link.Ready, vm.state.value.link)
        assertEquals(listOf(ConnectIntent.TurnOn), drivers.last().intents)
    }

    @Test
    fun `a TV lost after it was switched on again is not called off`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        vm.press(RemoteKey.Power)
        runCurrent()
        drivers.last().state.value = Failed(FailureReason.TurnedOff)
        runCurrent()
        assertEquals(Link.Problem(FailureReason.TurnedOff), vm.state.value.link)
        advanceTimeBy(RemoteViewModel.QUIET_RETRY_MS + 1)
        assertEquals(Link.Ready, vm.state.value.link)

        advanceTimeBy(RemoteViewModel.GOING_DOWN_MS + 1)
        onConnect = fail(FailureReason.ConnectionLost)
        drivers.last().state.value = Failed(FailureReason.ConnectionLost)
        runCurrent()
        assertEquals(Link.Problem(FailureReason.ConnectionLost), vm.state.value.link)
    }

    @Test
    fun `reconnecting after a drop never wakes the TV`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        drivers.single().state.value = Failed(FailureReason.ConnectionLost)
        advanceUntilIdle()
        assertEquals(listOf(ConnectIntent.Open, ConnectIntent.Reconnect), drivers.flatMap { it.intents })
    }

    @Test
    fun `a held key does not outlive the finger on a slow TV`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        drivers.single().sendDelayMs = 1_000
        vm.press(RemoteKey.VolumeUp)
        repeat(10) { vm.press(RemoteKey.VolumeUp, repeated = true) }
        vm.press(RemoteKey.Right)
        vm.press(RemoteKey.Right)
        advanceUntilIdle()
        assertEquals(listOf(RemoteKey.VolumeUp, RemoteKey.Right, RemoteKey.Right).map(RemoteCommand::Press), drivers.single().sent)
    }

    @Test
    fun `typing builds on what the TV received`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        val driver = drivers.single()
        vm.startTyping()
        vm.type("a")
        runCurrent()
        driver.answer = Result.failure(IOException("lost"))
        vm.type("ab")
        runCurrent()
        driver.answer = Result.success(Unit)
        vm.type("abc")
        runCurrent()
        assertEquals("abc", vm.typed.value)
        assertEquals(RemoteCommand.EditText("a", "abc"), driver.sent.last())
    }

    @Test
    fun `typing starts from the text box on the TV`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        val driver = drivers.single()
        driver.textBox.value = TextBox("old")
        runCurrent()
        vm.startTyping()
        assertEquals("old", vm.typed.value)
        vm.type("older")
        runCurrent()
        assertEquals(RemoteCommand.EditText("old", "older"), driver.sent.last())

        // Another box, opened while the panel still shows what went into the first one.
        advanceTimeBy(RemoteViewModel.ECHO_MS + 1)
        driver.textBox.value = TextBox("")
        runCurrent()
        assertEquals("", vm.typed.value)
        vm.type("n")
        runCurrent()
        assertEquals(RemoteCommand.EditText("", "n"), driver.sent.last())
    }

    @Test
    fun `two quick shortcut changes both count`() = remoteTest {
        onConnect = { driver ->
            driver.apps = popular
            driver.state.value = Connected(Capabilities(installedApps = true))
        }
        val vm = viewModel()
        vm.start()
        runCurrent()
        popular.forEach(vm::toggleFavorite)
        runCurrent()
        assertEquals(emptyList<TvApp>(), vm.state.value.favorites)
    }

    @Test
    fun `keys a TV lacks stay hidden before it answers next time`() = remoteTest {
        onConnect = { it.state.value = Connected(Capabilities(missingKeys = setOf(RemoteKey.Mute))) }
        viewModel().start()
        runCurrent()
        onConnect = {}
        val next = viewModel()
        next.start()
        runCurrent()
        assertEquals(setOf(RemoteKey.Mute), next.state.value.capabilities.missingKeys)
    }

    @Test
    fun `forgetting the TV ends its connection at once`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        repository.forget("test:1")
        runCurrent()
        assertTrue(drivers.single().disconnected)
        assertTrue(vm.state.value.gone)
    }

    @Test
    fun `an attempt to connect outlives a rotation but not leaving`() = remoteTest {
        onConnect = { it.state.value = Connecting }
        val vm = viewModel()
        vm.start()
        runCurrent()
        vm.stop()
        advanceTimeBy(RemoteViewModel.ROTATION_MS - 1)
        vm.start()
        advanceUntilIdle()
        assertFalse(drivers.single().disconnected)

        vm.stop()
        advanceUntilIdle()
        assertTrue(drivers.single().disconnected)
    }

    @Test
    fun `shortcuts start with popular apps and then follow the user`() = remoteTest {
        onConnect = { driver ->
            driver.apps = listOf(TvApp("z", "Zoo"), TvApp("y", "YouTube"))
            driver.state.value = Connected(Capabilities(installedApps = true))
        }
        val vm = viewModel()
        vm.start()
        runCurrent()
        assertEquals(listOf("YouTube", "Zoo"), vm.state.value.favorites.map { it.name })

        vm.toggleFavorite(TvApp("y", "YouTube"))
        runCurrent()
        assertEquals(listOf("Zoo"), vm.state.value.favorites.map { it.name })
    }

    @Test
    fun `popular apps are offered when the TV cannot list its own`() = remoteTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        assertEquals(popular, vm.state.value.apps)
    }

    @Test
    fun `forgetting the TV closes its remote`() = remoteTest {
        val vm = viewModel()
        runCurrent()
        repository.forget("test:1")
        runCurrent()
        assertTrue(vm.state.value.gone)
    }
}
