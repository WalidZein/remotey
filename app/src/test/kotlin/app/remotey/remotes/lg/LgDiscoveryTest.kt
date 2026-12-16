package app.remotey.remotes.lg

import app.remotey.core.DiscoveredTv
import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsClient
import app.remotey.core.MdnsService
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import app.remotey.net.LanHttp
import app.remotey.net.UdpSsdpClient
import app.remotey.tvsim.lg.FakeLg
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LgDiscoveryTest {

    private val tv = FakeLg(
        bindHost = "127.0.0.1",
        requestedSecurePort = 0,
        requestedPlainPort = 0,
        requestedSsdpPort = 0,
        requestedDescriptionPort = 0,
        friendlyName = "Bedroom & Co",
    )
    private val web = MockWebServer()

    @After
    fun tearDown() {
        tv.close()
        web.shutdown()
    }

    private fun toTv() = UdpSsdpClient(InetSocketAddress("127.0.0.1", tv.ssdpPort))

    private fun tools(ssdp: SsdpClient) = object : DiscoveryTools {
        override val ssdp = ssdp
        override val mdns = object : MdnsClient {
            override fun browse(serviceType: String): Flow<MdnsService> = emptyFlow()
        }
    }

    private val silent = object : SsdpClient {
        override fun search(searchTarget: String): Flow<SsdpReply> = flow { awaitCancellation() }
    }

    @Test
    fun `discover and identify agree on the TV`() = runBlocking {
        tv.start()
        val expected = DiscoveredTv(
            id = tv.udn,
            brandId = "lg",
            name = "Bedroom & Co",
            host = "127.0.0.1",
            model = "OLED55C1PUB",
        )
        val discovery = LgDiscovery(tools(toTv()), LanHttp.client, { toTv() })
        assertEquals(expected, withTimeout(3_000) { discovery.discover().first() })

        // Multicast blocked: only the direct question to the address gets an answer.
        val direct = LgDiscovery(tools(silent), LanHttp.client, { toTv() })
        assertEquals(expected, withTimeout(4_000) { direct.identify("127.0.0.1") })
    }

    @Test
    fun `identify gives up quickly on something that is not an LG`() = runBlocking {
        val discovery = LgDiscovery(tools(silent), LanHttp.client, { silent }, replyMs = 200)
        assertNull(discovery.identify("127.0.0.1"))
    }

    @Test
    fun `bad replies and other brands are skipped`() = runBlocking {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/samsung" -> MockResponse().setBody(
                    "<root><device><friendlyName>Samsung TV</friendlyName><manufacturer>Samsung Electronics</manufacturer></device></root>",
                )
                else -> MockResponse().setResponseCode(500)
            }
        }
        web.start()
        val samsung = web.url("/samsung").toString()
        val broken = web.url("/broken").toString()
        fun reply(usn: String?, location: String?) =
            SsdpReply("127.0.0.1", listOfNotNull(usn?.let { "usn" to it }, location?.let { "location" to it }).toMap())

        val replies = object : SsdpClient {
            override fun search(searchTarget: String): Flow<SsdpReply> = flow {
                emit(reply(usn = null, location = broken))
                emit(reply(usn = "not-a-uuid", location = broken))
                emit(reply(usn = "uuid:AAAA::urn:x", location = samsung))
                emit(reply(usn = "uuid:BBBB::urn:x", location = "::not a url::"))
                emit(reply(usn = "uuid:CCCC::urn:x", location = broken))
                awaitCancellation()
            }
        }
        val found = withTimeout(5_000) { LgDiscovery(tools(replies), LanHttp.client, { silent }).discover().take(2).toList() }

        // AAAA said it is a Samsung; the others could not be described, so they keep a plain name.
        assertEquals(setOf("bbbb", "cccc"), found.map { it.id }.toSet())
        assertEquals(setOf("LG TV"), found.map { it.name }.toSet())
    }
}
