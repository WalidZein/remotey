package app.remotey.remotes.roku

import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsClient
import app.remotey.core.MdnsService
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import app.remotey.net.UdpSsdpClient
import app.remotey.tvsim.roku.FakeRoku
import java.net.InetSocketAddress
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RokuDiscoveryTest {

    private val roku = FakeRoku.loopback(ssdpPort = 0).apply { start() }

    @After
    fun tearDown() = roku.close()

    private fun tools(ssdpClient: SsdpClient) = object : DiscoveryTools {
        override val ssdp = ssdpClient
        override val mdns = object : MdnsClient {
            override fun browse(serviceType: String): Flow<MdnsService> = emptyFlow()
        }
    }

    private fun discovery(ssdp: SsdpClient = UdpSsdpClient(InetSocketAddress(LOOPBACK, roku.discoveryPort))) =
        RokuDiscovery(tools(ssdp), roku.httpPort, testClient())

    private fun first(discovery: RokuDiscovery): DiscoveredTv = runBlocking {
        withTimeout(5.seconds) { discovery.discover().first() }
    }

    private val expected = DiscoveredTv(
        id = "X00400ABC123",
        brandId = "roku",
        name = "Living Room TV",
        host = LOOPBACK,
        model = "Onn Roku TV",
        mac = "d8:13:99:f8:b0:c6",
    )

    @Test
    fun `finds a Roku by searching, with the owner's name for it`() {
        assertEquals(expected, first(discovery()))
    }

    @Test
    fun `identify gives the same TV as searching`() = runBlocking {
        assertEquals(expected, discovery().identify(LOOPBACK))
    }

    @Test
    fun `a Roku that fails to answer once is asked again`() {
        roku.unanswered.set(1)
        val replies = object : SsdpClient {
            override fun search(searchTarget: String) = flow {
                repeat(10) {
                    emit(SsdpReply(LOOPBACK, emptyMap()))
                    delay(200)
                }
            }
        }

        assertEquals(expected, first(discovery(replies)))
    }

    @Test
    fun `a wired Roku is woken by its Ethernet address`() = runBlocking {
        roku.networkType = "ethernet"
        roku.wakeOnWlan = false

        assertEquals("d4:3a:2e:07:fd:cb", discovery().identify(LOOPBACK)?.mac)
    }

    @Test
    fun `a Wi-Fi Roku that cannot wake has no wake address`() = runBlocking {
        roku.wakeOnWlan = false

        assertNull(discovery().identify(LOOPBACK)?.mac)
    }

    @Test
    fun `other devices are ignored`() = runBlocking {
        MockWebServer().use { other ->
            other.enqueue(MockResponse().setBody("<root><friendlyName>Printer</friendlyName></root>"))
            other.enqueue(MockResponse().setResponseCode(404))
            other.start()
            val discovery = RokuDiscovery(tools(UdpSsdpClient()), other.port, testClient())

            assertNull(discovery.identify(LOOPBACK))
            assertNull(discovery.identify(LOOPBACK))
        }
    }

    @Test
    fun `nothing there, or not an address, is no TV`() = runBlocking {
        val discovery = discovery()
        roku.close()

        assertNull(discovery.identify(LOOPBACK))
        assertNull(discovery.identify("not a host"))
    }
}
