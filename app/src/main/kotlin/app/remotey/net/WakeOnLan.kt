package app.remotey.net

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Wakes a TV that is in standby. There is no reply, so callers retry connecting afterwards. */
object WakeOnLan {

    suspend fun wake(mac: String, host: String) = withContext(Dispatchers.IO) {
        val packet = magicPacket(mac) ?: return@withContext
        // The subnet broadcast reaches TVs behind routers that drop 255.255.255.255.
        val targets = listOf("255.255.255.255", host.substringBeforeLast('.', "") + ".255", host)
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                repeat(3) {
                    targets.forEach { target ->
                        runCatching {
                            socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(target), 9))
                        }
                    }
                    delay(100)
                }
            }
        } catch (_: IOException) {
            // Waking is best effort.
        }
    }

    internal fun magicPacket(mac: String): ByteArray? {
        val address = mac.split(':', '-').mapNotNull { it.toIntOrNull(16)?.toByte() }
        if (address.size != 6) return null
        return ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { address[it % 6] }
    }
}
