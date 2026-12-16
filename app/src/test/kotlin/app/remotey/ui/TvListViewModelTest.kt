package app.remotey.ui

import app.remotey.FakeDiscovery
import app.remotey.MainDispatcherRule
import app.remotey.MemoryDataStore
import app.remotey.NoNetwork
import app.remotey.data.TvFinder
import app.remotey.data.TvRepository
import app.remotey.testBrand
import app.remotey.testTv
import app.remotey.ui.tvlist.AddressLookup
import app.remotey.ui.tvlist.TvListViewModel
import app.remotey.ui.tvlist.TvStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TvListViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val announced = MutableSharedFlow<app.remotey.core.DiscoveredTv>()
    private val discovery = FakeDiscovery(announced)
    private val brand = testBrand(discovery = discovery)
    private val repository = TvRepository(MemoryDataStore())
    private val online = MutableStateFlow(true)
    private var time = 100L

    private fun TestScope.viewModel() = TvListViewModel(
        repository,
        TvFinder(listOf(brand), NoNetwork, repository, main.dispatcher),
        { id -> brand.takeIf { it.id == id } },
        online,
        now = { time++ },
    ).also { vm ->
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
    }

    @Test
    fun `used TVs come first, then new ones, then missing ones`() = runTest(main.dispatcher) {
        repository.markUsed(testTv("gone", name = "Old TV"), now = 5)
        repository.markUsed(testTv("used", name = "Den"), now = 1)
        val vm = viewModel()
        announced.emit(testTv("new", name = "Attic"))
        announced.emit(testTv("used", name = "Den"))
        advanceTimeBy(TvListViewModel.SETTLE_MS + 1)

        assertEquals(
            listOf("Den" to TvStatus.Ready, "Attic" to TvStatus.New, "Old TV" to TvStatus.NotFound),
            vm.state.value.tvs.map { it.name to it.status },
        )
        assertFalse(vm.state.value.searching)
    }

    @Test
    fun `a saved TV is checked at its address when multicast is blocked`() = runTest(main.dispatcher) {
        repository.markUsed(testTv("used"), now = 1)
        discovery.atHost = mapOf("192.168.1.20" to testTv("used"))
        assertEquals(TvStatus.Ready, viewModel().state.value.tvs.single().status)
    }

    @Test
    fun `another TV at a saved address is not mistaken for it`() = runTest(main.dispatcher) {
        repository.markUsed(testTv("used"), now = 1)
        discovery.atHost = mapOf("192.168.1.20" to testTv("other"))
        assertEquals(TvStatus.Checking, viewModel().state.value.tvs.single().status)
    }

    @Test
    fun `choosing a new TV saves it`() = runTest(main.dispatcher) {
        val vm = viewModel()
        announced.emit(testTv("new"))
        runCurrent()
        vm.choose("test:new")
        assertEquals("test:new", vm.opened.first())
        assertEquals("Living Room", repository.get("test:new")?.name)
    }

    @Test
    fun `losing Wi-Fi stops the search and getting it back starts over`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceTimeBy(TvListViewModel.SETTLE_MS + 1)
        online.value = false
        runCurrent()
        assertFalse(vm.state.value.onLocalNetwork)
        online.value = true
        runCurrent()
        assertTrue(vm.state.value.searching)
    }

    @Test
    fun `an address is checked before anything is saved`() = runTest(main.dispatcher) {
        val vm = viewModel()
        listOf("", "tv", "1.2.3", "1.2.3.256", "1.2.3.4.5", "8.8.8.8").forEach {
            vm.connectToAddress(it)
            assertEquals(AddressLookup.NotAnAddress, vm.addressLookup.value)
        }
        vm.connectToAddress("10.0.0.9")
        runCurrent()
        assertEquals(AddressLookup.NothingThere, vm.addressLookup.value)

        discovery.atHost = mapOf("10.0.0.9" to testTv("byhand", host = "10.0.0.9"))
        vm.connectToAddress(" 10.0.0.9 ")
        assertEquals("test:byhand", vm.opened.first())
        assertEquals(AddressLookup.Idle, vm.addressLookup.value)
    }

    @Test
    fun `a lookup nobody is waiting for opens nothing`() = runTest(main.dispatcher) {
        val vm = viewModel()
        discovery.atHost = mapOf("10.0.0.9" to testTv("byhand", host = "10.0.0.9"))
        discovery.identifyDelayMs = 1_000
        vm.connectToAddress("10.0.0.9")
        runCurrent()
        assertEquals(AddressLookup.Looking, vm.addressLookup.value)
        vm.resetAddressLookup()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(AddressLookup.Idle, vm.addressLookup.value)
        assertEquals(null, repository.get("test:byhand"))
    }
}
