package app.remotey.tvsim.lg

import app.remotey.tvsim.FakeTv
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer

/**
 * A pretend LG webOS TV speaking SSAP, built from what aiowebostv, lgtv2 and LG's Connect SDK
 * send and expect:
 * - SSAP on [securePort] (TLS) and [plainPort]; newer firmware has no plain port ([acceptsPlain]).
 * - `register` with LG's signed test manifest or, on webOS 26 ([rejectsSignedManifest]), only an
 *   unsigned one. A known client key registers silently; anything else shows the prompt.
 * - Requests before registration, or needing a permission the manifest did not get, fail with
 *   `401 insufficient permissions`; unknown URIs with `404 no such service or method`.
 * - Buttons arrive on a separate pointer socket as `type:button\nname:X\n\n` frames.
 * - SSDP answers for `urn:lge-com:service:webos-second-screen:1`, plus a UPnP description.
 *
 * Which permission each URI needs, and what an unsigned manifest gets on firmware before webOS 26,
 * are reasonable guesses: the sources only show that the pointer socket and text input need
 * `CONTROL_MOUSE_AND_KEYBOARD` / `CONTROL_INPUT_TEXT`.
 */
class FakeLg(
    private val bindHost: String,
    private val requestedSecurePort: Int = 3001,
    private val requestedPlainPort: Int = 3000,
    private val requestedSsdpPort: Int = 1900,
    private val requestedDescriptionPort: Int = 1754,
    private val acceptsPlain: Boolean = true,
    private val rejectsSignedManifest: Boolean = false,
    private val promptAnswerMs: Long = 50,
    private val promptExpiresMs: Long = 120_000,
    val udn: String = "9a3c2b11-5d0e-4f6a-8b7c-1e2d3f4a5b6c",
    val friendlyName: String = "Living Room TV",
    val macs: Pair<String, String> = "A8:23:FE:01:02:03" to "A8:23:FE:01:02:04",
    certificate: HeldCertificate = HeldCertificate.Builder().commonName("LGE TV SSG").build(),
) : FakeTv {

    /** On the real ports, for an emulator to reach at 10.0.2.2. Someone takes a moment to allow the phone. */
    constructor() : this(bindHost = "0.0.0.0", promptAnswerMs = 4_000)

    /** What the person in front of the TV does when the "Allow?" prompt appears. */
    enum class Prompt { Accept, Deny, Ignore }

    override val name = "LG"

    @Volatile
    var prompt = Prompt.Accept

    /** What the TV's focused text field holds; here the on-screen keyboard is always open. */
    @Volatile
    var textField = ""
        private set

    val buttons: MutableList<String> = CopyOnWriteArrayList()
    val launched: MutableList<String> = CopyOnWriteArrayList()
    val invalidFrames: MutableList<String> = CopyOnWriteArrayList()
    val enterPresses: MutableList<Unit> = CopyOnWriteArrayList()
    val pairingPrompts: MutableList<Unit> = CopyOnWriteArrayList()

    @Volatile
    var powerState = "Active"
        private set

    val securePort: Int get() = secure.port
    val plainPort: Int get() = plain?.port ?: -1
    val ssdpPort: Int get() = ssdp?.localPort ?: -1
    val descriptionPort: Int get() = description.port

    private val tls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
    private val secure = MockWebServer()
    private val plain = if (acceptsPlain) MockWebServer() else null
    private val description = MockWebServer()
    private var ssdp: DatagramSocket? = null
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "fake-lg-timer").apply { isDaemon = true } }

    private val keys = mutableSetOf<String>()
    private val mainSockets = CopyOnWriteArrayList<WebSocket>()
    private val pointerSockets = CopyOnWriteArrayList<WebSocket>()
    private val pointerToken = UUID.randomUUID().toString().replace("-", "")

    val apps = listOf(
        App("netflix", "Netflix"),
        App("youtube.leanback.v4", "YouTube"),
        App("amazon", "Prime Video"),
        App("com.webos.app.livetv", "Live TV"),
    )

    data class App(val id: String, val title: String)

    override val activity
        get() = mapOf(
            "prompts" to pairingPrompts.size,
            "key" to buttons,
            "app" to launched,
            "text" to textField,
            "enter presses" to enterPresses.size,
            "power" to powerState,
        )

    override val actions
        get() = mapOf(
            "on" to ::turnOn,
            "drop" to ::dropConnections,
            "forget" to ::forgetPairings,
            "allow" to { prompt = Prompt.Accept },
            "deny" to { prompt = Prompt.Deny },
            "ignore" to { prompt = Prompt.Ignore },
        )

    override fun start() {
        val address = InetAddress.getByName(bindHost)
        secure.useHttps(tls.sslSocketFactory(), false)
        secure.dispatcher = SsapDispatcher(secureScheme = true)
        secure.start(address, requestedSecurePort)
        plain?.let {
            it.dispatcher = SsapDispatcher(secureScheme = false)
            it.start(address, requestedPlainPort)
        }
        description.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path == "/") MockResponse().setBody(descriptionXml()).setHeader("Content-Type", "text/xml") else MockResponse().setResponseCode(404)
        }
        description.start(address, requestedDescriptionPort)
        startSsdp(address)
    }

    override fun close() {
        timer.shutdownNow()
        ssdp?.close()
        listOfNotNull(secure, plain, description).forEach { runCatching { it.shutdown() } }
    }

    /** Off for firmware that never answers questions about power. */
    @Volatile var reportsPower = true

    fun turnOn() {
        powerState = "Active"
    }

    /** As if the TV was reset or the user removed the phone from its list. */
    fun forgetPairings() = synchronized(keys) { keys.clear() }

    /** As if the TV went to standby: it closes every connection. */
    fun dropConnections() = (mainSockets + pointerSockets).forEach { it.close(GOING_AWAY, null) }

    fun dropPointerSockets() = pointerSockets.forEach { it.close(GOING_AWAY, null) }

    val openConnections: Int get() = mainSockets.size + pointerSockets.size

    private inner class SsapDispatcher(private val secureScheme: Boolean) : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            val upgrade = request.getHeader("Upgrade").equals("websocket", ignoreCase = true)
            val origin = "${if (secureScheme) "https" else "http"}://${request.getHeader("Host")}"
            return when {
                path == "/" && upgrade -> MockResponse().withWebSocketUpgrade(MainSocket(origin))
                path == "/resources/$pointerToken/netinput.pointer.sock" && upgrade ->
                    MockResponse().withWebSocketUpgrade(PointerListener())
                path.startsWith("/resources/") && path.endsWith("/icon.png") ->
                    MockResponse().setBody(Buffer().write(ICON)).setHeader("Content-Type", "image/png")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    /** One phone's SSAP connection. */
    private inner class MainSocket(private val origin: String) : WebSocketListener() {
        @Volatile
        private var granted: Set<String>? = null
        private val subscriptions = CopyOnWriteArrayList<String>()

        override fun onOpen(webSocket: WebSocket, response: Response) {
            mainSockets += webSocket
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            mainSockets -= webSocket
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            mainSockets -= webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            val id = message?.get("id")?.primitive
            if (message == null || id == null) {
                invalidFrames += text
                return
            }
            val payload = message["payload"] as? JsonObject ?: JsonObject(emptyMap())
            when (message["type"]?.primitive) {
                "register" -> register(webSocket, id, payload)
                "request" -> request(webSocket, id, message["uri"]?.primitive, payload, subscribe = false)
                "subscribe" -> request(webSocket, id, message["uri"]?.primitive, payload, subscribe = true)
                "unsubscribe" -> subscriptions -= id
                else -> webSocket.reply(id, "error", error = "400 unknown message type")
            }
        }

        private fun register(webSocket: WebSocket, id: String, payload: JsonObject) {
            val manifest = payload["manifest"] as? JsonObject
            val permissions = manifest?.strings("permissions")
            if (manifest == null || permissions == null) {
                webSocket.reply(id, "error", error = "400 invalid manifest")
                return
            }
            val signed = manifest["signed"] as? JsonObject
            val signedPermissions = when {
                manifest["signatures"] == null -> emptySet()
                rejectsSignedManifest -> {
                    webSocket.reply(id, "error", error = "403 Pairing rejected: blacklisted certificate detected")
                    return
                }
                !hasValidSignature(manifest, signed) -> {
                    webSocket.reply(id, "error", error = "403 invalid signature")
                    return
                }
                else -> signed?.strings("permissions").orEmpty()
            }
            // Before webOS 26 the protected permissions need LG's signature.
            val unsignedGrant = if (rejectsSignedManifest) permissions else permissions - PROTECTED
            val grant = unsignedGrant + signedPermissions

            val key = (payload["client-key"] as? JsonPrimitive)?.contentOrNull
            if (key != null && synchronized(keys) { key in keys }) {
                granted = grant
                webSocket.reply(id, "registered", buildJsonObject { put("client-key", key) })
                return
            }
            pairingPrompts += Unit
            webSocket.reply(id, "response", buildJsonObject {
                put("pairingType", "PROMPT")
                put("returnValue", true)
            })
            when (prompt) {
                Prompt.Accept -> timer.schedule({
                    val newKey = UUID.randomUUID().toString().replace("-", "")
                    synchronized(keys) { keys += newKey }
                    granted = grant
                    webSocket.reply(id, "registered", buildJsonObject { put("client-key", newKey) })
                }, promptAnswerMs, TimeUnit.MILLISECONDS)
                Prompt.Deny -> timer.schedule({ webSocket.reply(id, "error", error = "403 cancelled") }, promptAnswerMs, TimeUnit.MILLISECONDS)
                Prompt.Ignore -> timer.schedule({ webSocket.reply(id, "error", error = "403 cancelled") }, promptExpiresMs, TimeUnit.MILLISECONDS)
            }
        }

        private fun request(webSocket: WebSocket, id: String, uri: String?, payload: JsonObject, subscribe: Boolean) {
            val permissions = granted
            val needed = REQUIRED[uri]
            when {
                uri == null || needed == null -> webSocket.reply(id, "error", error = "404 no such service or method")
                permissions == null || needed !in permissions -> webSocket.reply(id, "error", error = "401 insufficient permissions")
                else -> answer(webSocket, id, uri, payload, subscribe)
            }
        }

        private fun answer(webSocket: WebSocket, id: String, uri: String, payload: JsonObject, subscribe: Boolean) {
            when (uri) {
                POINTER -> webSocket.ok(id) {
                    val scheme = if (origin.startsWith("https")) "wss" else "ws"
                    put("socketPath", "$scheme://${origin.substringAfter("://")}/resources/$pointerToken/netinput.pointer.sock")
                }
                LAUNCH_POINTS -> webSocket.ok(id) {
                    put("launchPoints", buildJsonArray {
                        apps.forEach { app ->
                            add(buildJsonObject {
                                put("id", app.id)
                                put("title", app.title)
                                put("icon", "$origin/resources/${app.id.hashCode().toUInt()}/icon.png")
                                put("largeIcon", "$origin/resources/${app.id.hashCode().toUInt()}/large/icon.png")
                            })
                        }
                    })
                }
                LAUNCH -> {
                    val appId = payload["id"]?.primitive
                    if (appId == null || (appId !in apps.map { it.id } && appId != INPUT_PICKER)) {
                        webSocket.ok(id) {
                            put("returnValue", false)
                            put("errorCode", -101)
                            put("errorText", "Invalid app id")
                        }
                    } else {
                        launched += appId
                        webSocket.ok(id) { put("id", appId) }
                    }
                }
                TURN_OFF -> {
                    webSocket.ok(id) {}
                    powerState = "Active Standby"
                    subscriptions.forEach { webSocket.ok(it) { put("state", powerState) } }
                }
                INSERT_TEXT -> {
                    val text = payload["text"]?.primitive
                    val replace = (payload["replace"] as? JsonPrimitive)?.booleanOrNull ?: false
                    if (text == null) {
                        webSocket.ok(id) { put("returnValue", false); put("errorText", "text is required") }
                    } else {
                        textField = if (replace) text else textField + text
                        webSocket.ok(id) {}
                    }
                }
                DELETE_CHARACTERS -> {
                    val count = (payload["count"] as? JsonPrimitive)?.intOrNull ?: 1
                    textField = textField.dropLastCodePoints(count)
                    webSocket.ok(id) {}
                }
                ENTER -> {
                    enterPresses += Unit
                    webSocket.ok(id) {}
                }
                CONNECTION_INFO -> webSocket.ok(id) {
                    put("wiredInfo", buildJsonObject { put("macAddress", macs.first) })
                    put("wifiInfo", buildJsonObject { put("macAddress", macs.second) })
                }
                POWER_STATE -> if (reportsPower) {
                    if (subscribe) subscriptions += id
                    webSocket.ok(id) {
                        put("state", powerState)
                        if (subscribe) put("subscribed", true)
                    }
                }
            }
        }
    }

    /** The pointer socket: only button frames, which have no reply. */
    private inner class PointerListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            pointerSockets += webSocket
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            pointerSockets -= webSocket
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            pointerSockets -= webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val fields = if (text.endsWith("\n\n")) {
                text.removeSuffix("\n\n").split('\n').associate { it.substringBefore(':') to it.substringAfter(':', "") }
            } else {
                emptyMap()
            }
            val name = fields["name"]
            if (fields["type"] == "button" && name in BUTTON_NAMES) buttons += name!! else invalidFrames += text
        }
    }

    private fun hasValidSignature(manifest: JsonObject, signed: JsonObject?): Boolean {
        val signature = (manifest["signatures"] as? JsonArray)?.firstOrNull() as? JsonObject
        return signature?.get("signature")?.primitive?.startsWith(SIGNATURE_PREFIX) == true &&
            signed?.get("appId")?.primitive == "com.lge.test" &&
            signed["serial"]?.primitive == "2f930e2d2cfe083771f68e4fe7bb07"
    }

    private fun startSsdp(address: InetAddress) {
        val socket = if (requestedSsdpPort == SSDP_PORT) {
            // Several pretend TVs share the real SSDP port, as they would share a multicast group.
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(address, SSDP_PORT))
                runCatching { joinGroup(InetSocketAddress(InetAddress.getByName("239.255.255.250"), 0), null) }
            }
        } else {
            DatagramSocket(InetSocketAddress(address, requestedSsdpPort))
        }
        ssdp = socket
        thread(isDaemon = true, name = "fake-lg-ssdp") {
            val buffer = ByteArray(2048)
            while (!socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                runCatching { socket.receive(packet) }.onFailure { return@thread }
                val reply = ssdpReply(String(packet.data, 0, packet.length, Charsets.UTF_8)) ?: continue
                val bytes = reply.toByteArray()
                runCatching { socket.send(DatagramPacket(bytes, bytes.size, packet.socketAddress)) }
            }
        }
    }

    /** Null for anything that is not a well-formed search for this TV, which real TVs ignore. */
    private fun ssdpReply(request: String): String? {
        val lines = request.split("\r\n")
        if (lines.first() != "M-SEARCH * HTTP/1.1") return null
        val headers = lines.drop(1).filter { ':' in it }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        if (headers["man"] != "\"ssdp:discover\"") return null
        val target = headers["st"]
        if (target != SEARCH_TARGET && target != "ssdp:all") return null
        return "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "EXT:\r\n" +
            "LOCATION: http://127.0.0.1:${description.port}/\r\n" +
            "SERVER: WebOS/4.1.0 UPnP/1.0 webOSTV/1.0\r\n" +
            "ST: $SEARCH_TARGET\r\n" +
            "USN: uuid:$udn::$SEARCH_TARGET\r\n\r\n"
    }

    private fun descriptionXml() = """
        <?xml version="1.0"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
        <specVersion><major>1</major><minor>0</minor></specVersion>
        <device>
        <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
        <friendlyName>${friendlyName.replace("&", "&amp;").replace("<", "&lt;")}</friendlyName>
        <manufacturer>LG Electronics</manufacturer>
        <manufacturerURL>http://www.lge.com</manufacturerURL>
        <modelName>OLED55C1PUB</modelName>
        <modelNumber>WEBOS6</modelNumber>
        <UDN>uuid:$udn</UDN>
        <serviceList><service>
        <serviceType>$SEARCH_TARGET</serviceType>
        <serviceId>urn:lge-com:serviceId:webos-second-screen-3000-3001</serviceId>
        <SCPDURL>/WebOS_SecondScreen/$udn/scpd.xml</SCPDURL>
        <controlURL>/WebOS_SecondScreen/$udn/control.xml</controlURL>
        <eventSubURL>/WebOS_SecondScreen/$udn/event.xml</eventSubURL>
        </service></serviceList>
        </device>
        </root>
    """.trimIndent()

    private fun WebSocket.reply(id: String, type: String, payload: JsonObject = JsonObject(emptyMap()), error: String? = null) {
        send(
            buildJsonObject {
                put("type", type)
                put("id", id)
                if (error != null) put("error", error)
                put("payload", payload)
            }.toString(),
        )
    }

    private fun WebSocket.ok(id: String, fields: JsonObjectBuilder.() -> Unit) =
        reply(id, "response", buildJsonObject {
            put("returnValue", true)
            fields()
        })

    private companion object {
        const val SSDP_PORT = 1900
        const val GOING_AWAY = 1001
        const val SEARCH_TARGET = "urn:lge-com:service:webos-second-screen:1"
        const val SIGNATURE_PREFIX = "eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbmctY2VydCIs"

        const val POINTER = "ssap://com.webos.service.networkinput/getPointerInputSocket"
        const val LAUNCH_POINTS = "ssap://com.webos.applicationManager/listLaunchPoints"
        const val LAUNCH = "ssap://system.launcher/launch"
        const val TURN_OFF = "ssap://system/turnOff"
        const val INSERT_TEXT = "ssap://com.webos.service.ime/insertText"
        const val DELETE_CHARACTERS = "ssap://com.webos.service.ime/deleteCharacters"
        const val ENTER = "ssap://com.webos.service.ime/sendEnterKey"
        const val CONNECTION_INFO = "ssap://com.webos.service.connectionmanager/getinfo"
        const val POWER_STATE = "ssap://com.webos.service.tvpower/power/getPowerState"
        const val INPUT_PICKER = "com.webos.app.inputpicker"

        val REQUIRED = mapOf(
            POINTER to "CONTROL_MOUSE_AND_KEYBOARD",
            LAUNCH_POINTS to "READ_INSTALLED_APPS",
            LAUNCH to "LAUNCH",
            TURN_OFF to "CONTROL_POWER",
            INSERT_TEXT to "CONTROL_INPUT_TEXT",
            DELETE_CHARACTERS to "CONTROL_INPUT_TEXT",
            ENTER to "CONTROL_INPUT_TEXT",
            CONNECTION_INFO to "READ_NETWORK_STATE",
            POWER_STATE to "READ_POWER_STATE",
        )

        /** Granted to an unsigned manifest only on webOS 26, which no longer checks signatures. */
        val PROTECTED = setOf("CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS")

        /** Button names aiowebostv lists as known to webOS. */
        val BUTTON_NAMES = setOf(
            "LEFT", "RIGHT", "UP", "DOWN", "RED", "GREEN", "YELLOW", "BLUE", "CHANNELUP", "CHANNELDOWN",
            "VOLUMEUP", "VOLUMEDOWN", "PLAY", "PAUSE", "STOP", "REWIND", "FASTFORWARD", "ASTERISK", "BACK",
            "EXIT", "ENTER", "AMAZON", "NETFLIX", "3D_MODE", "AD", "ASPECT_RATIO", "CC", "DASH", "GUIDE",
            "HOME", "INFO", "INPUT_HUB", "LIST", "LIVE_ZOOM", "MAGNIFIER_ZOOM", "MENU", "MUTE", "MYAPPS",
            "POWER", "PROGRAM", "QMENU", "RECENT", "RECORD", "SAP", "SCREEN_REMOTE", "TELETEXT", "TEXTOPTION",
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
        )

        val ICON = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)

        val JsonElement.primitive: String? get() = (this as? JsonPrimitive)?.contentOrNull

        fun JsonObject.strings(name: String): Set<String>? =
            (this[name] as? JsonArray)?.mapNotNull { it.primitive }?.toSet()

        fun String.dropLastCodePoints(count: Int): String {
            var end = length
            repeat(count.coerceAtMost(codePointCount(0, length))) { end = offsetByCodePoints(end, -1) }
            return substring(0, end)
        }
    }
}
