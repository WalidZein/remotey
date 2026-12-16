package app.remotey.tvsim.roku

import app.remotey.tvsim.FakeTv
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer

/**
 * A pretend Roku: ECP over HTTP and the SSDP answer that advertises it.
 *
 * Modelled on Roku's External Control Protocol documentation, the python-rokuecp captures and
 * published observations of real devices (the 403 text of Limited mode, 401 when control is
 * disabled, 403 for a `Host` that is a name, `Ready` as the standby power mode). What a real Roku
 * answers to a malformed `Lit_` or an unknown key is not documented; this one refuses them.
 */
class FakeRoku private constructor(
    private val port: Int,
    private val address: InetAddress,
    private val ssdpPort: Int?,
) : FakeTv {

    /** On the real ports, reachable from the whole network. */
    constructor() : this(8060, InetAddress.getByName("0.0.0.0"), 1900)

    override val name = "Roku"

    /** The "Control by mobile apps" setting: enabled, permissive, limited or disabled. */
    @Volatile var controlMode = "enabled"

    /** Older Roku OS versions leave `ecp-setting-mode` out of device-info. */
    @Volatile var reportsControlMode = true

    @Volatile var isTv = true

    /** Streaming players on Roku OS 15 say whether they can reach the TV's volume and power. */
    @Volatile var playerControlsTv: Boolean? = null

    @Volatile var userDeviceName: String? = "Living Room TV"
    @Volatile var serialNumber = "X00400ABC123"
    @Volatile var networkType = "wifi"
    @Volatile var wakeOnWlan = true
    @Volatile var powerMode = "PowerOn"

    /** How many of the coming requests are acted on but never answered. */
    val unanswered = AtomicInteger()

    /** Delays every answer, to catch a client in the middle of a request. */
    @Volatile var delayMillis = 0L

    /** Accepted key names in the order they arrived; typed characters appear as `Lit_x`. */
    val keys: MutableList<String> = CopyOnWriteArrayList()

    /** Every request line received, e.g. `GET /query/apps`. */
    val requests: MutableList<String> = CopyOnWriteArrayList()

    val launched: MutableList<String> = CopyOnWriteArrayList()

    private val typed = StringBuffer()

    /** What the on-screen keyboard holds. */
    val text: String get() = typed.toString()

    override val activity get() = mapOf("key" to keys, "app" to launched, "text" to text)

    private val server = MockWebServer()
    private var ssdp: DatagramSocket? = null

    /** The HTTP port actually listening. */
    val httpPort: Int get() = server.port

    /** The UDP port answering searches, when discovery is on. */
    val discoveryPort: Int get() = requireNotNull(ssdp) { "Discovery is off" }.localPort

    override fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += "${request.method} ${request.path}"
                val response = answer(request)
                if (unanswered.getAndUpdate { maxOf(it - 1, 0) } > 0) {
                    response.socketPolicy = SocketPolicy.DISCONNECT_AFTER_REQUEST
                }
                return response.setHeadersDelay(delayMillis, TimeUnit.MILLISECONDS)
            }
        }
        server.start(address, port)
        ssdpPort?.let(::startDiscovery)
    }

    override fun close() {
        ssdp?.close()
        server.shutdown()
    }

    private fun answer(request: RecordedRequest): MockResponse {
        if (!isAddressLiteral(request.getHeader("Host"))) return status(403)
        if (controlMode == "disabled") return status(401)
        val path = request.requestUrl?.encodedPath ?: return status(400)
        val command = COMMAND.matchEntire(path)
        val isQuery = path.startsWith("/query/")
        if (command == null && !isQuery) return status(404)
        if (request.method != if (isQuery) "GET" else "POST") return status(400)
        if (controlMode == "limited" && path !in OPEN_WHEN_LIMITED) {
            return status(403).text("text/plain", "ECP command not allowed in Limited mode.")
        }
        if (command != null) {
            val (verb, argument) = command.destructured
            return if (verb == "launch") launch(argument) else key(argument)
        }
        return when {
            path == "/query/device-info" -> xml(deviceInfo())
            path == "/query/apps" -> xml(appList())
            path == "/query/active-app" -> xml("<active-app><app>Roku</app></active-app>")
            path.startsWith("/query/icon/") -> icon(path.removePrefix("/query/icon/"))
            else -> status(404)
        }
    }

    private fun key(argument: String): MockResponse {
        val name = if (argument.startsWith("Lit_")) {
            "Lit_" + (literal(argument.removePrefix("Lit_")) ?: return status(400))
        } else {
            KEY_NAMES.find { it.equals(argument, ignoreCase = true) } ?: return status(404)
        }
        keys += name
        press(name)
        return status(202)
    }

    /** One character, percent-encoded as UTF-8. */
    private fun literal(encoded: String): String? {
        val bytes = ArrayList<Byte>()
        var index = 0
        while (index < encoded.length) {
            if (encoded[index] == '%') {
                val value = encoded.substring(index + 1, minOf(index + 3, encoded.length))
                bytes += (value.takeIf { it.length == 2 }?.toIntOrNull(16) ?: return null).toByte()
                index += 3
            } else {
                bytes += encoded[index].code.toByte()
                index++
            }
        }
        val character = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return character.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) == 1 }
    }

    @Synchronized
    private fun press(key: String) {
        // In standby only the keys that switch the TV on do anything.
        if (powerMode != "PowerOn" && key != "PowerOn" && key != "Power") return
        if (key in TV_POWER_KEYS && !isTv && playerControlsTv != true) return
        when {
            key.startsWith("Lit_") -> typed.append(key.removePrefix("Lit_"))
            key == "Backspace" && typed.isNotEmpty() ->
                typed.delete(typed.offsetByCodePoints(typed.length, -1), typed.length)
            key == "PowerOn" -> powerMode = "PowerOn"
            key == "PowerOff" -> powerMode = "Ready"
            key == "Power" -> powerMode = if (powerMode == "PowerOn") "Ready" else "PowerOn"
        }
    }

    private fun launch(appId: String): MockResponse {
        if (APPS.none { it.id == appId }) return status(404)
        launched += appId
        return status(200)
    }

    private fun icon(appId: String): MockResponse =
        if (APPS.none { it.id == appId }) {
            status(404)
        } else {
            status(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(ICON))
        }

    private fun status(code: Int) = MockResponse()
        .setResponseCode(code)
        .setHeader("Server", SERVER)

    private fun MockResponse.text(type: String, body: String) =
        setHeader("Content-Type", "$type; charset=\"utf-8\"").setBody(body)

    private fun xml(body: String) = status(200)
        .setHeader("Cache-Control", "no-cache")
        .text("text/xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n$body\n")

    private fun deviceInfo(): String {
        val model = if (isTv) "Onn Roku TV" else "Roku Streaming Stick 4K"
        val fields = buildList {
            add("udn" to "015e5108-9000-1046-8035-b0a737964dfb")
            add("serial-number" to serialNumber)
            add("device-id" to serialNumber)
            add("vendor-name" to if (isTv) "Onn" else "Roku")
            add("model-name" to if (isTv) "100005844" else model)
            add("is-tv" to isTv.toString())
            add("is-stick" to (!isTv).toString())
            add("wifi-mac" to WIFI_MAC)
            add("ethernet-mac" to ETHERNET_MAC)
            add("network-type" to networkType)
            add("friendly-device-name" to (userDeviceName ?: "$model - $serialNumber"))
            add("friendly-model-name" to model)
            add("default-device-name" to "$model - $serialNumber")
            userDeviceName?.let { add("user-device-name" to it) }
            add("software-version" to "14.6.0")
            add("power-mode" to powerMode)
            add("supports-wake-on-wlan" to wakeOnWlan.toString())
            playerControlsTv?.let {
                add("supports-tv-power-control" to it.toString())
                add("supports-audio-volume-control" to it.toString())
            }
            if (reportsControlMode) add("ecp-setting-mode" to controlMode)
        }
        return fields.joinToString("\n", "<device-info>\n", "\n</device-info>") { (tag, value) ->
            "\t<$tag>${escape(value)}</$tag>"
        }
    }

    private fun appList(): String {
        val inputs = if (isTv) INPUTS else emptyList()
        return (inputs + APPS).joinToString("\n", "<apps>\n", "\n</apps>") {
            "\t<app id=\"${it.id}\" type=\"${it.type}\" version=\"1.0.0\">${escape(it.name)}</app>"
        }
    }

    private fun escape(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun isAddressLiteral(host: String?): Boolean {
        if (host == null) return false
        return host.startsWith("[") || host.substringBefore(':').let { it == "localhost" || IPV4.matches(it) }
    }

    private fun startDiscovery(port: Int) {
        val socket = MulticastSocket(null as SocketAddress?).apply { reuseAddress = true }
        try {
            socket.bind(InetSocketAddress(address, port))
        } catch (e: IOException) {
            socket.close()
            println("Roku discovery is off: ${e.message}")
            return
        }
        // Unicast searches still work on machines that refuse the multicast group.
        runCatching { socket.joinGroup(InetSocketAddress("239.255.255.250", 1900), null) }
        ssdp = socket
        thread(isDaemon = true, name = "fake-roku-ssdp") {
            val buffer = ByteArray(2048)
            while (!socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val search = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    if (isRokuSearch(search)) {
                        val reply = ssdpReply(packet.address).toByteArray()
                        socket.send(DatagramPacket(reply, reply.size, packet.socketAddress))
                    }
                } catch (_: IOException) {
                    // Closed, or one search that could not be answered.
                }
            }
        }
    }

    private fun isRokuSearch(message: String): Boolean {
        val lines = message.split("\r\n")
        val headers = lines.drop(1).filter { ':' in it }.associate {
            it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
        }
        return lines.first() == "M-SEARCH * HTTP/1.1" &&
            headers["man"] == "\"ssdp:discover\"" &&
            (headers["st"] == "roku:ecp" || headers["st"] == "ssdp:all")
    }

    private fun ssdpReply(searcher: InetAddress): String {
        // The address of whichever network interface leads back to whoever asked.
        val own = DatagramSocket().use {
            it.connect(searcher, 1900)
            it.localAddress.hostAddress
        }
        return "HTTP/1.1 200 OK\r\n" +
            "Cache-Control: max-age=3600\r\n" +
            "ST: roku:ecp\r\n" +
            "USN: uuid:roku:ecp:$serialNumber\r\n" +
            "Ext: \r\n" +
            "Server: $SERVER\r\n" +
            "LOCATION: http://$own:$httpPort/\r\n" +
            "WAKEUP: MAC=${WIFI_MAC.replace(':', '-')};Timeout=10\r\n\r\n"
    }

    private class App(val id: String, val name: String, val type: String = "appl")

    companion object {
        /** On a free port of this computer only. Discovery is off unless [ssdpPort] is given (0: any). */
        fun loopback(ssdpPort: Int? = null) = FakeRoku(0, InetAddress.getByName("127.0.0.1"), ssdpPort)

        private const val SERVER = "Roku/14.6.0 UPnP/1.0 Roku/14.6.0"
        private const val WIFI_MAC = "d8:13:99:f8:b0:c6"
        private const val ETHERNET_MAC = "d4:3a:2e:07:fd:cb"

        private val COMMAND = Regex("/(keypress|launch)/([^/]+)")
        private val IPV4 = Regex("(\\d{1,3}\\.){3}\\d{1,3}")
        private val OPEN_WHEN_LIMITED = setOf("/query/device-info", "/query/active-app")

        private val KEY_NAMES = listOf(
            "Home", "Rev", "Fwd", "Play", "Select", "Left", "Right", "Down", "Up", "Back",
            "InstantReplay", "Info", "Backspace", "Search", "Enter", "FindRemote",
            "VolumeDown", "VolumeUp", "VolumeMute", "Power", "PowerOn", "PowerOff",
            "ChannelUp", "ChannelDown",
            "InputTuner", "InputHDMI1", "InputHDMI2", "InputHDMI3", "InputHDMI4", "InputAV1",
        )
        private val TV_POWER_KEYS = setOf("VolumeDown", "VolumeUp", "VolumeMute", "Power", "PowerOn", "PowerOff")

        private val INPUTS = listOf(
            App("tvinput.hdmi1", "Blu-ray player", "tvin"),
            App("tvinput.dtv", "Antenna TV", "tvin"),
        )

        /** In the order the TV lists them, which is not alphabetical. */
        private val APPS = listOf(
            App("12", "Netflix"),
            App("837", "YouTube"),
            App("291097", "Disney Plus"),
            App("13", "Prime Video"),
            App("12716", "A&E"),
        )

        private val ICON: ByteArray = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M/wHwAEhgJ/1m1vGQAAAABJRU5ErkJggg==",
        )
    }
}
