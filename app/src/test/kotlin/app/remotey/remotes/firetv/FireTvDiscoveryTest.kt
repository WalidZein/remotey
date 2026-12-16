package app.remotey.remotes.firetv

import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsClient
import app.remotey.core.MdnsService
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import app.remotey.net.LanHttp
import app.remotey.tvsim.firetv.FakeFireTv
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FireTvDiscoveryTest {

    private val tv = FakeFireTv(InetAddress.getLoopbackAddress(), 0, 0, 0, wakeDelayMs = 0).apply { start() }
    private val others = mutableListOf<MockWebServer>()

    private val expected = DiscoveredTv(
        id = tv.udn,
        brandId = "firetv",
        name = "Living Room Fire TV",
        host = HOST,
        model = "AFTSSS",
        mac = "00:00:5e:00:53:01",
    )

    @After
    fun tearDown() {
        tv.close()
        others.forEach { it.shutdown() }
    }

    private fun discovery(ssdp: List<SsdpReply> = emptyList(), mdns: List<MdnsService> = emptyList(), descriptionPort: Int = tv.descriptionPort) =
        FireTvDiscovery(tools(ssdp, mdns), LanHttp.client, descriptionPort, identifyTimeoutMs = 1_500)

    private fun fireTvReply(wakeup: String? = "MAC=00:00:5E:00:53:01;Timeout=20") = reply(
        "http://$HOST:${tv.descriptionPort}/dd.xml",
        "uuid:${tv.udn}::urn:dial-multiscreen-org:service:dial:1",
        wakeup,
    )

    @Test
    fun `finds a Fire TV and ignores everything else that answers DIAL`() = runBlocking {
        val samsung = describedBy(manufacturer = "Samsung Electronics", model = "UN55TU7000")
        val echoShow = describedBy(manufacturer = "Amazon.com, Inc.", model = "AEOKN", dialApps = MockResponse().setResponseCode(404))
        val broken = server(MockResponse().setResponseCode(500))
        val replies = listOf(
            reply(broken.at("/dd.xml"), "uuid:broken"),
            reply("http://192.0.2.9/dd.xml", "uuid:elsewhere"),
            reply(samsung.at("/dd.xml"), "uuid:samsung"),
            reply(echoShow.at("/dd.xml"), "uuid:echo"),
            SsdpReply(HOST, mapOf("st" to FireTvApi.DIAL_SEARCH_TARGET)),
            fireTvReply(),
        )

        val found = mutableListOf<DiscoveredTv>()
        withTimeoutOrNull(1_500) { discovery(replies).discover().collect { found += it } }

        assertEquals(listOf(expected), found)
    }

    @Test
    fun `finds Fire TV Edition TVs sold under other makers' names`() = runBlocking {
        val toshiba = describedBy(manufacturer = "Toshiba", model = "AFTHA004", udn = "toshiba-1")

        val found = withTimeout(5_000) {
            discovery(listOf(reply(toshiba.at("/dd.xml"), "uuid:toshiba-1"))).discover().take(1).toList()
        }

        assertEquals("toshiba-1", found.single().id)
        assertEquals("Bedroom TV", found.single().name)
    }

    @Test
    fun `an Amazon device with the Fire TV remote app counts even without a Fire TV model code`() = runBlocking {
        val dial = server(MockResponse().setBody("<service><name>FireTVRemote</name></service>"))
        val device = describedBy(manufacturer = "Amazon", model = "Fire TV Cube", applicationUrl = dial.at("/apps/"))

        val found = withTimeout(5_000) { discovery(listOf(reply(device.at("/dd.xml"), "uuid:x"))).discover().take(1).toList() }

        assertEquals("Fire TV Cube", found.single().model)
    }

    @Test
    fun `identify gives the same id as discovery`() = runBlocking {
        val discovered = withTimeout(5_000) { discovery(listOf(fireTvReply())).discover().take(1).toList() }.single()

        val direct = discovery().identify(HOST)
        val bySsdp = discovery(listOf(fireTvReply()), descriptionPort = closedPort()).identify(HOST)

        assertEquals(discovered.id, direct?.id)
        assertEquals(discovered.id, bySsdp?.id)
        assertEquals(expected.copy(mac = null), direct)
    }

    @Test
    fun `identify gives up on something that is not a Fire TV`() = runBlocking {
        val samsung = describedBy(manufacturer = "Samsung Electronics", model = "UN55TU7000")

        val result = withTimeoutOrNull(3_000) { discovery(descriptionPort = samsung.port).identify(HOST) }

        assertNull(result)
    }

    @Test
    fun `an mDNS announcement leads to the same TV`() = runBlocking {
        val announced = MdnsService("amzn.dmgr:123", HOST, 53315, mapOf("n" to "Living Room Fire TV"))

        val found = withTimeout(5_000) { discovery(mdns = listOf(announced)).discover().take(1).toList() }

        assertEquals(expected.copy(mac = null), found.single())
    }

    @Test
    fun `reads the MAC address from the WAKEUP header`() {
        assertEquals("aa:bb:cc:dd:ee:ff", FireTvDiscovery.mac("MAC=AA:BB:CC:DD:EE:FF;Timeout=35"))
        assertNull(FireTvDiscovery.mac("Timeout=35"))
        assertNull(FireTvDiscovery.mac(null))
    }

    private fun describedBy(
        manufacturer: String,
        model: String,
        udn: String = "other",
        applicationUrl: String? = null,
        dialApps: MockResponse? = null,
    ): MockWebServer {
        val server = MockWebServer().also { others += it }
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when {
                request.path == "/dd.xml" -> MockResponse()
                    .setHeader("Application-URL", applicationUrl ?: server.at("/apps/"))
                    .setBody(
                        "<root><device><friendlyName>Bedroom TV</friendlyName><manufacturer>$manufacturer</manufacturer>" +
                            "<modelName>$model</modelName><UDN>uuid:$udn</UDN></device></root>",
                    )
                dialApps != null -> dialApps
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getLoopbackAddress(), 0)
        return server
    }

    private fun server(response: MockResponse) = MockWebServer().also {
        others += it
        it.enqueue(response)
        it.start(InetAddress.getLoopbackAddress(), 0)
    }

    /** MockWebServer names loopback "localhost"; SSDP replies carry the IP address. */
    private fun MockWebServer.at(path: String) = "http://$HOST:$port$path"

    private fun closedPort() = ServerSocket(0).use { it.localPort }

    private companion object {
        const val HOST = "127.0.0.1"

        fun reply(location: String, usn: String, wakeup: String? = null) = SsdpReply(
            HOST,
            buildMap {
                put("st", FireTvApi.DIAL_SEARCH_TARGET)
                put("location", location)
                put("usn", usn)
                wakeup?.let { put("wakeup", it) }
            },
        )

        fun tools(ssdp: List<SsdpReply>, mdns: List<MdnsService>) = object : DiscoveryTools {
            override val ssdp = object : SsdpClient {
                override fun search(searchTarget: String): Flow<SsdpReply> = forever(ssdp)
            }
            override val mdns = object : MdnsClient {
                override fun browse(serviceType: String): Flow<MdnsService> = forever(mdns)
            }
        }

        /** Like the real clients: answers come in, then the search goes on until cancelled. */
        fun <T> forever(items: List<T>): Flow<T> = flow {
            items.forEach { emit(it) }
            awaitCancellation()
        }
    }
}
