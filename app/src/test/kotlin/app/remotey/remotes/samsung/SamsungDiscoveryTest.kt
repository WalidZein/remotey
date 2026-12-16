package app.remotey.remotes.samsung

import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsClient
import app.remotey.core.MdnsService
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import app.remotey.net.LanHttp
import app.remotey.tvsim.samsung.FakeSamsung
import java.net.ServerSocket
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SamsungDiscoveryTest {

    private val tv = FakeSamsung.onLoopback().apply { start() }

    @After
    fun stop() = tv.close()

    private fun discovery(tools: DiscoveryTools = FakeTools(), port: Int = tv.boundHttpPort) =
        SamsungDiscovery(tools, LanHttp.client, port, identifyTimeoutMs = 1_000)

    @Test
    fun `reads the owner's name, a stable id and the MAC`() {
        val info = SamsungInfo.parse(
            """
            {"device":{"FrameTVSupport":"true","OS":"Tizen","PowerState":"on","TokenAuthSupport":"true",
              "duid":"uuid:be9554b9-c9fb-41f4-8920-22da015376a4","modelName":"UE43LS003",
              "name":"[TV] Living Room","type":"Samsung SmartTV","wifiMac":"AA:BB:CC:DD:EE:FF"},
             "id":"uuid:be9554b9-c9fb-41f4-8920-22da015376a4","name":"[TV] Living Room","type":"Samsung SmartTV"}
            """,
        )

        assertEquals(
            SamsungInfo(
                id = "be9554b9-c9fb-41f4-8920-22da015376a4",
                name = "Living Room",
                model = "UE43LS003",
                mac = "aa:bb:cc:dd:ee:ff",
                tokenAuth = true,
                standby = false,
            ),
            info,
        )
    }

    @Test
    fun `a 2016 TV without power state or token support still parses`() {
        val info = SamsungInfo.parse(
            """
            {"id":"uuid:0dd7f9c9-b9a0-4b7e-8c3e-1f2b3c4d5e6f","name":"[TV]Samsung 6 Series (55)",
             "device":{"type":"Samsung SmartTV","duid":"uuid:0dd7f9c9-b9a0-4b7e-8c3e-1f2b3c4d5e6f",
               "model":"16_JAZZL_UHD_BASIC","modelName":"UN55KU6290","name":"[TV]Samsung 6 Series (55)","wifiMac":"none"}}
            """,
        )

        assertEquals("Samsung 6 Series (55)", info?.name)
        assertEquals(false, info?.tokenAuth)
        assertEquals(false, info?.standby)
        assertNull(info?.mac)
    }

    @Test
    fun `2015 TVs that need PIN pairing are left out`() {
        val info = SamsungInfo.parse(
            """
            {"id":"uuid:223da676-497a-4e06-9507-5e27ec4f0fb3","name":"[TV] TV-UE48JU6470",
             "device":{"type":"Samsung SmartTV","duid":"uuid:223da676-497a-4e06-9507-5e27ec4f0fb3",
               "model":"15_HAWKM_UHD_2D","modelName":"UE48JU6400","name":"[TV] TV-UE48JU6470"}}
            """,
        )

        assertNull(info)
    }

    @Test
    fun `a TV without a name gets a recognisable one`() {
        val info = SamsungInfo.parse("""{"id":"uuid:1","device":{"type":"Samsung SmartTV","name":"[TV] "}}""")

        assertEquals("Samsung TV", info?.name)
        assertEquals("1", info?.id)
    }

    @Test
    fun `standby is read from the power state`() {
        val info = SamsungInfo.parse("""{"id":"x","device":{"type":"Samsung SmartTV","PowerState":"standby"}}""")

        assertEquals(true, info?.standby)
    }

    @Test
    fun `other devices and broken replies are not TVs`() {
        assertNull(SamsungInfo.parse("""{"id":"x","device":{"type":"Samsung Soundbar"}}"""))
        assertNull(SamsungInfo.parse("""{"id":"x","type":"Samsung SmartTV"}"""))
        assertNull(SamsungInfo.parse("""{"device":{"type":"Samsung SmartTV"}}"""))
        assertNull(SamsungInfo.parse("<root/>"))
        assertNull(SamsungInfo.parse("[]"))
    }

    @Test
    fun `discovery confirms a TV and gives it the same id as identify`() = runBlocking {
        val tools = FakeTools(
            ssdpHosts = mapOf(
                SamsungDiscovery.REMOTE_CONTROL_RECEIVER to listOf(LOCALHOST),
                SamsungDiscovery.DIAL to listOf(LOCALHOST),
            ),
        )

        val found = withTimeout(5_000) { discovery(tools).discover().first() }

        assertEquals(discovery().identify(LOCALHOST), found)
        assertEquals(
            DiscoveredTv(
                id = tv.id.removePrefix("uuid:"),
                brandId = "samsung",
                name = "Living Room",
                host = LOCALHOST,
                model = "QE55Q65AAUXXC",
                mac = "8c:ea:48:63:07:28",
            ),
            found,
        )
    }

    @Test
    fun `a TV found by several routes is reported once`() = runBlocking {
        val tools = FakeTools(
            ssdpHosts = mapOf(
                SamsungDiscovery.REMOTE_CONTROL_RECEIVER to listOf(LOCALHOST, LOCALHOST),
                SamsungDiscovery.DIAL to listOf(LOCALHOST),
            ),
            mdnsHosts = listOf(LOCALHOST),
        )

        assertEquals(1, collectFor(1_000, discovery(tools).discover()).size)
    }

    @Test
    fun `a failing search does not stop discovery`() = runBlocking {
        val tools = FakeTools(mdnsHosts = listOf(LOCALHOST), failingSsdp = true)

        val found = withTimeout(5_000) { discovery(tools).discover().first() }

        assertEquals("Living Room", found.name)
    }

    @Test
    fun `devices of other brands are ignored`() = runBlocking {
        MockWebServer().use { roku ->
            roku.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse().setBody("""{"device":{"type":"Roku"}}""")
            }
            roku.start()
            val tools = FakeTools(ssdpHosts = mapOf(SamsungDiscovery.DIAL to listOf(roku.hostName)))

            assertEquals(0, collectFor(500, discovery(tools, port = roku.port).discover()).size)
            assertNull(discovery(port = roku.port).identify(roku.hostName))
        }
    }

    @Test
    fun `identify gives up quickly on silent or invalid hosts`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }

        assertNull(discovery(port = closedPort).identify(LOCALHOST))
        assertNull(discovery().identify("not a host"))
    }

    private suspend fun <T> collectFor(ms: Long, flow: Flow<T>): List<T> {
        val items = mutableListOf<T>()
        withTimeoutOrNull(ms) { flow.collect { items += it } }
        return items
    }

    /** Answers searches with the given hosts, then stays quiet like a real search. */
    private class FakeTools(
        private val ssdpHosts: Map<String, List<String>> = emptyMap(),
        private val mdnsHosts: List<String> = emptyList(),
        private val failingSsdp: Boolean = false,
    ) : DiscoveryTools {
        override val ssdp = object : SsdpClient {
            override fun search(searchTarget: String): Flow<SsdpReply> = flow {
                if (failingSsdp) error("No multicast on this network")
                ssdpHosts[searchTarget].orEmpty().forEach { host ->
                    emit(SsdpReply(host, mapOf("st" to searchTarget, "location" to "http://$host:7676/smp_7_")))
                }
                awaitCancellation()
            }
        }

        override val mdns = object : MdnsClient {
            override fun browse(serviceType: String): Flow<MdnsService> =
                if (serviceType == SamsungDiscovery.MULTISCREEN) {
                    flow {
                        mdnsHosts.forEach { emit(MdnsService("uuid:tv", it, 8001, emptyMap())) }
                        awaitCancellation()
                    }
                } else {
                    flowOf()
                }
        }
    }

    private companion object {
        const val LOCALHOST = "127.0.0.1"
    }
}
