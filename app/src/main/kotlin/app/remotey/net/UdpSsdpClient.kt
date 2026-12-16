package app.remotey.net

import android.content.Context
import android.net.wifi.WifiManager
import app.remotey.core.SsdpClient
import app.remotey.core.SsdpReply
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * SSDP over plain UDP. Many phones drop multicast replies unless an app holds a Wi-Fi multicast
 * lock, so one is held for exactly as long as a search is being collected.
 */
class UdpSsdpClient(
    private val target: SocketAddress = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 1900),
    private val acquireLock: () -> AutoCloseable = { AutoCloseable { } },
) : SsdpClient {

    constructor(context: Context) : this(
        acquireLock = {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            val lock = wifi.createMulticastLock("remotey-ssdp").apply { setReferenceCounted(false) }
            lock.acquire()
            AutoCloseable { lock.release() }
        },
    )

    override fun search(searchTarget: String): Flow<SsdpReply> = callbackFlow {
        val lock = runCatching(acquireLock).getOrNull()
        val socket = try {
            DatagramSocket()
        } catch (_: IOException) {
            lock?.close()
            close()
            return@callbackFlow
        }

        launch {
            val request = request(searchTarget).toByteArray()
            var wait = FIRST_RETRY_MS
            while (isActive) {
                // No network right now is normal (Wi-Fi reconnecting); the next round may work.
                runCatching { socket.send(DatagramPacket(request, request.size, target)) }
                delay(wait)
                wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
        launch {
            val buffer = ByteArray(BUFFER_BYTES)
            while (isActive) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: IOException) {
                    break // Closed by awaitClose below.
                }
                val host = packet.address.hostAddress ?: continue
                val headers = parseHeaders(String(packet.data, 0, packet.length, Charsets.UTF_8))
                if (headers["st"].equals(searchTarget, ignoreCase = true)) trySend(SsdpReply(host, headers))
            }
        }

        awaitClose {
            // receive() ignores coroutine cancellation; closing the socket is what releases it.
            socket.close()
            runCatching { lock?.close() }
        }
    }.flowOn(Dispatchers.IO)

    internal companion object {
        private const val FIRST_RETRY_MS = 400L
        private const val MAX_RETRY_MS = 3_000L
        private const val BUFFER_BYTES = 4096

        private fun request(searchTarget: String) =
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 1\r\n" +
                "ST: $searchTarget\r\n\r\n"

        fun parseHeaders(message: String): Map<String, String> =
            message.lineSequence().drop(1)
                .mapNotNull { line ->
                    val colon = line.indexOf(':')
                    if (colon <= 0) null else line.take(colon).trim().lowercase() to line.drop(colon + 1).trim()
                }
                .toMap()
    }
}
