package app.remotey.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetToolsTest {

    @Test
    fun `magic packet is six FF bytes and the MAC sixteen times`() {
        val packet = WakeOnLan.magicPacket("01:23:45:67:89:ab")!!
        val mac = byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xab.toByte())
        assertEquals(102, packet.size)
        assertTrue(packet.take(6).all { it == 0xFF.toByte() })
        assertArrayEquals(mac, packet.copyOfRange(96, 102))
    }

    @Test
    fun `a malformed MAC wakes nothing`() {
        assertNull(WakeOnLan.magicPacket(""))
        assertNull(WakeOnLan.magicPacket("01:23:45"))
        assertNull(WakeOnLan.magicPacket("01:23:45:67:89:zz"))
    }

    @Test
    fun `xml text is unescaped`() {
        val xml = "<device><friendlyName>Mom &amp; Dad&#39;s TV</friendlyName><empty></empty></device>"
        assertEquals("Mom & Dad's TV", Xml.text(xml, "friendlyName"))
        assertNull(Xml.text(xml, "empty"))
        assertNull(Xml.text(xml, "missing"))
    }

    @Test
    fun `ssdp search emits matching replies and ignores others`() = runBlocking {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { tv ->
            thread(isDaemon = true) {
                val packet = DatagramPacket(ByteArray(2048), 2048)
                tv.receive(packet)
                fun reply(st: String, location: String) {
                    val text = "HTTP/1.1 200 OK\r\nSt: $st\r\nLocation: $location\r\nUSN: uuid:1::x\r\n\r\n".toByteArray()
                    tv.send(DatagramPacket(text, text.size, packet.socketAddress))
                }
                reply("upnp:rootdevice", "http://wrong/")
                reply("roku:ecp", "http://10.0.0.5:8060/")
            }
            val client = UdpSsdpClient(InetSocketAddress(InetAddress.getLoopbackAddress(), tv.localPort))

            val reply = withTimeout(5_000) { client.search("roku:ecp").first() }

            assertEquals("http://10.0.0.5:8060/", reply.location)
            assertEquals("uuid:1::x", reply.usn)
        }
    }
}
