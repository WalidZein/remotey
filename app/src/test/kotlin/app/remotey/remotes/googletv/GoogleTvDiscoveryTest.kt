package app.remotey.remotes.googletv

import app.remotey.core.DiscoveryTools
import app.remotey.core.MdnsClient
import app.remotey.core.MdnsService
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import java.net.ServerSocket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleTvDiscoveryTest {

    private val tv = fakeTv()

    @After
    fun tearDown() = tv.close()

    private fun discovery(vararg services: MdnsService) = GoogleTvDiscovery(
        object : DiscoveryTools {
            override val ssdp = object : SsdpClient {
                override fun search(searchTarget: String): Flow<SsdpReply> = emptyFlow()
            }
            override val mdns = object : MdnsClient {
                override fun browse(serviceType: String): Flow<MdnsService> =
                    if (serviceType == "_androidtvremote2._tcp") flowOf(*services) else emptyFlow()
            }
        },
        pairingPort = tv.pairingPort,
        timeoutMs = 1_000,
    )

    @Test
    fun `the owner's name and the bt address identify a TV`() = runBlocking {
        val tvs = discovery(MdnsService("Living Room TV", "192.168.1.20", 6466, mapOf("bt" to "3C:5A:B4:12:34:56"))).discover().toList()

        assertEquals(1, tvs.size)
        assertEquals("3c:5a:b4:12:34:56", tvs[0].id)
        assertEquals("Living Room TV", tvs[0].name)
        assertEquals("googletv", tvs[0].brandId)
        assertEquals("192.168.1.20", tvs[0].host)
    }

    @Test
    fun `discovery and identify agree on the id`() = runBlocking {
        val discovery = discovery(MdnsService("Bedroom", "127.0.0.1", 6466, mapOf("bt" to tv.mac)))

        val discovered = discovery.discover().toList().single()
        val identified = discovery.identify("127.0.0.1")!!

        assertEquals(discovered.id, identified.id)
        assertEquals("Chromecast", identified.name)
        assertEquals("Chromecast", identified.model)
    }

    @Test
    fun `without the TXT record the certificate gives the same id`() = runBlocking {
        val discovered = discovery(MdnsService("Bedroom", "127.0.0.1", 6466, emptyMap())).discover().toList().single()

        assertEquals("3c:5a:b4:12:34:56", discovered.id)
        assertEquals("Bedroom", discovered.name)
    }

    @Test
    fun `identifying leaves nothing paired or on screen`() = runBlocking {
        discovery().identify("127.0.0.1")

        assertNull(tv.pairingCode)
        assertEquals(0, tv.pairedDevices)
    }

    @Test
    fun `a bad reply does not end discovery`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val tvs = GoogleTvDiscovery(
            object : DiscoveryTools {
                override val ssdp = object : SsdpClient {
                    override fun search(searchTarget: String): Flow<SsdpReply> = emptyFlow()
                }
                override val mdns = object : MdnsClient {
                    override fun browse(serviceType: String): Flow<MdnsService> = flowOf(
                        MdnsService("Broken", "127.0.0.1", 6466, mapOf("bt" to "not a mac")),
                        MdnsService("Kitchen", "192.168.1.21", 6466, mapOf("bt" to "AA-BB-CC-DD-EE-01")),
                    )
                }
            },
            pairingPort = closedPort,
            timeoutMs = 1_000,
        ).discover().toList()

        assertEquals(listOf("aa:bb:cc:dd:ee:01"), tvs.map { it.id })
    }

    @Test
    fun `a name that is only an address is replaced`() = runBlocking {
        val tvs = discovery(MdnsService("192.168.1.20", "192.168.1.20", 6466, mapOf("bt" to tv.mac))).discover().toList()

        assertEquals("Google TV", tvs.single().name)
    }

    @Test
    fun `identify gives up quickly when nothing answers`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val started = System.nanoTime()

        assertNull(GoogleTvDiscovery(discoveryToolsWithNothing(), closedPort, 1_000).identify("127.0.0.1"))
        assertTrue(System.nanoTime() - started < 3_000_000_000)
    }

    @Test
    fun `both certificate layouts give a name and the MAC`() {
        val shield = HeldCertificate.Builder().commonName("atvremote/darcy/darcy/SHIELD Android TV/00:04:4B:AA:BB:CC").build()
        assertEquals(TvIdentity("00:04:4b:aa:bb:cc", "SHIELD Android TV"), tvIdentity(shield.certificate))

        val bare = HeldCertificate.Builder().commonName("atvremote/00:04:4B:AA:BB:CC").build()
        assertEquals(TvIdentity("00:04:4b:aa:bb:cc", null), tvIdentity(bare.certificate))

        val escaped = HeldCertificate.Builder().commonName("atvremote/x/y/Living, Room+TV/00:04:4B:AA:BB:CD").build()
        assertEquals(TvIdentity("00:04:4b:aa:bb:cd", "Living, Room+TV"), tvIdentity(escaped.certificate))
    }

    @Test
    fun `a certificate without a MAC still has a stable id`() {
        val certificate = HeldCertificate.Builder().commonName("something else").build().certificate

        val id = tvIdentity(certificate).id
        assertTrue(id.startsWith("key-"))
        assertEquals(id, tvIdentity(certificate).id)
    }

    @Test
    fun `MAC addresses are normalised and placeholders refused`() {
        assertEquals("aa:bb:cc:dd:ee:ff", normalizeMac("AABBCCDDEEFF"))
        assertEquals("aa:bb:cc:dd:ee:ff", normalizeMac("aa-bb-cc-dd-ee-ff"))
        assertNull(normalizeMac("02:00:00:00:00:00"))
        assertNull(normalizeMac("aa:bb:cc"))
        assertNull(normalizeMac(null))
    }

    private fun discoveryToolsWithNothing() = object : DiscoveryTools {
        override val ssdp = object : SsdpClient {
            override fun search(searchTarget: String): Flow<SsdpReply> = emptyFlow()
        }
        override val mdns = object : MdnsClient {
            override fun browse(serviceType: String): Flow<MdnsService> = emptyFlow()
        }
    }
}
