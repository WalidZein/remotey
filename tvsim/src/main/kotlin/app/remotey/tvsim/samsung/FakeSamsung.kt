package app.remotey.tvsim.samsung

import app.remotey.tvsim.FakeTv
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * A 2016-or-later Samsung Tizen TV: the REST API on 8001 and the `samsung.remote.control`
 * WebSocket, plain on 8001 and over TLS with tokens on 8002.
 *
 * Behaviour follows Home Assistant's samsungtv tests, samsung-tv-ws-api's fixtures and the
 * documented captures of a 2021 TV, including what a real set does with traffic it dislikes:
 * unknown methods get `ms.error`, commands before the user allowed the device are ignored, and
 * a denied device gets `ms.channel.unauthorized` before the socket closes.
 *
 * Everything a test may change is a property; set it before or while a client connects.
 *
 * The full constructor is private because `Main` refers to `::FakeSamsung`, which only resolves
 * while a single constructor is visible; tests use [onLoopback].
 */
class FakeSamsung private constructor(
    private val bindAddress: InetAddress,
    private val httpPort: Int,
    private val tlsPort: Int,
    certificate: HeldCertificate,
) : FakeTv {

    /** The TV on its real ports, reachable from an emulator at 10.0.2.2. Someone takes a moment to allow the phone. */
    constructor() : this(InetAddress.getByName("0.0.0.0"), 8001, 8002, newCertificate()) {
        answerDelayMs = 4_000
    }

    override val name = "Samsung"

    /** How the viewer answers the TV's "Allow?" prompt. */
    enum class Answer { Allow, Deny, Ignore }

    @Volatile var answer: Answer = Answer.Allow
    @Volatile var answerDelayMs: Long = 300

    /** A real TV drops its prompt after about 30 seconds and sends `ms.channel.timeOut`. */
    @Volatile var promptTimeoutMs: Long = 30_000

    /** False for 2016 models, which only have the plain socket on 8001 and no tokens. */
    @Volatile var tokenAuth: Boolean = true
    @Volatile var standby: Boolean = false

    /** Some TVs hand out a new token every time a client connects. */
    @Volatile var rotatesTokens: Boolean = false

    /** Many 2020 and newer TVs never answer `ed.installedApp.get`. */
    @Volatile var listsApps: Boolean = true

    /** Some newer firmware refuses launching apps through REST. */
    @Volatile var refusesRestLaunch: Boolean = false

    @Volatile var apps: List<App> = listOf(
        App("3201907018807", "Netflix"),
        App("111299001912", "YouTube"),
        App("3201606009684", "Spotify - Music and Podcasts"),
        App("org.tizen.browser", "Internet", type = 4),
    )

    data class App(val id: String, val name: String, val type: Int = 2) {
        val iconPath = "/opt/share/webappservice/apps_icon/FirstScreen/$id/250x250.png"
    }

    /** Key codes received, in order. A press and release counts once. */
    val keys: MutableList<String> = CopyOnWriteArrayList()

    /** App ids launched, in order, by either route. */
    val launched: MutableList<String> = CopyOnWriteArrayList()

    /** How many times the "Allow?" prompt was shown. */
    @Volatile var prompts = 0
        private set

    /** The field the on-screen keyboard is editing, or null when no keyboard is open. */
    @Volatile var textField: String? = null
        private set

    val id = "uuid:" + UUID.nameUUIDFromBytes("remotey-samsung".toByteArray())
    val iconBytes = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

    val boundHttpPort: Int get() = http.port
    val boundTlsPort: Int get() = tls.port

    /** Remotes currently connected, allowed or not. */
    val openConnections: Int get() = clients.size

    private val tokens = mutableSetOf<String>()
    private val denied = mutableSetOf<String>()

    /** Without tokens, the plain socket remembers allowed devices by the name they connect with. */
    private val allowedNames = mutableSetOf<String>()
    private val clients = CopyOnWriteArrayList<Client>()
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "fake-samsung").apply { isDaemon = true } }
    private val http = MockWebServer()
    private val tls = MockWebServer().apply {
        val handshake = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        useHttps(handshake.sslSocketFactory(), false)
    }

    override val activity
        get() = mapOf("prompts" to prompts, "key" to keys, "app" to launched, "text" to textField)

    override val actions
        get() = mapOf(
            "keyboard" to ::showKeyboard,
            "drop" to ::dropConnections,
            "forget" to ::forgetDevices,
            "allow" to { answer = Answer.Allow },
            "deny" to { answer = Answer.Deny },
            "ignore" to { answer = Answer.Ignore },
        )

    override fun start() {
        http.dispatcher = Routes(secure = false)
        tls.dispatcher = Routes(secure = true)
        http.start(bindAddress, httpPort)
        tls.start(bindAddress, tlsPort)
    }

    /** Switches the TV off: every connection dies without a closing handshake. */
    override fun close() {
        timer.shutdownNow()
        http.shutdown()
        tls.shutdown()
    }

    /** The user opened a text field, so the on-screen keyboard is up. */
    fun showKeyboard() {
        textField = ""
        broadcast(event("ms.remote.imeStart"))
    }

    /** The user reset the TV or removed every device from its Device Connection Manager. */
    fun forgetDevices() = synchronized(tokens) {
        tokens.clear()
        denied.clear()
        allowedNames.clear()
    }

    /** The TV's network went away for a moment: it ends every remote connection. */
    fun dropConnections() {
        clients.forEach { it.socket?.close(GOING_AWAY, null) }
    }

    private inner class Routes(private val secure: Boolean) : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl ?: return notFound()
            val path = url.encodedPath
            return when {
                path == "/api/v2/" && request.method == "GET" -> json(deviceInfo())
                path.startsWith(APPS_PATH) -> application(request.method.orEmpty(), path.removePrefix(APPS_PATH))
                path == CHANNEL_PATH && request.getHeader("Upgrade").equals("websocket", ignoreCase = true) ->
                    connect(url.queryParameter("name"), url.queryParameter("token"))
                else -> notFound()
            }
        }

        private fun connect(encodedName: String?, token: String?): MockResponse {
            val clientName = encodedName?.let(::decodeBase64)?.toString(Charsets.UTF_8)
                ?: return MockResponse().setResponseCode(400)
            return MockResponse().withWebSocketUpgrade(Client(clientName, if (secure) token else null, secure))
        }
    }

    private fun application(method: String, id: String): MockResponse {
        val app = apps.find { it.id == id } ?: return json(NOT_FOUND, 404)
        return when (method) {
            "GET" -> json(buildJsonObject {
                put("id", app.id)
                put("name", app.name)
                put("running", app.id == launched.lastOrNull())
                put("version", "1.0.0")
                put("visible", app.id == launched.lastOrNull())
            })
            "POST" -> if (refusesRestLaunch) {
                json(buildJsonObject { put("code", 401); put("message", "Unauthorized"); put("status", 401) }, 401)
            } else {
                launched += app.id
                MockResponse().setBody("true")
            }
            else -> json(NOT_FOUND, 404)
        }
    }

    private fun deviceInfo() = buildJsonObject {
        putJsonObject("device") {
            put("FrameTVSupport", "false")
            put("OS", "Tizen")
            put("PowerState", if (standby) "standby" else "on")
            if (tokenAuth) put("TokenAuthSupport", "true")
            put("duid", id)
            put("id", id)
            put("model", "21_NIKEL_UHD")
            put("modelName", "QE55Q65AAUXXC")
            put("name", "[TV] Living Room")
            put("networkType", "wireless")
            put("type", "Samsung SmartTV")
            put("udn", id)
            put("wifiMac", "8C:EA:48:63:07:28")
        }
        put("id", id)
        put("name", "[TV] Living Room")
        put("type", "Samsung SmartTV")
        put("uri", "https://127.0.0.1:8002/api/v2/")
        put("version", "2.0.25")
    }

    /** One remote connected to the TV. */
    private inner class Client(
        private val clientName: String,
        private val token: String?,
        private val secure: Boolean,
    ) : WebSocketListener() {

        @Volatile var socket: WebSocket? = null
        @Volatile private var allowed = false
        @Volatile private var decided = false
        private val clientId = UUID.randomUUID().toString()

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            clients += this
            when {
                // Asleep: the socket opens, but nothing behind it answers.
                standby -> refuse(webSocket, "ms.channel.timeOut")
                synchronized(tokens) { clientName in denied } -> refuse(webSocket, "ms.channel.unauthorized")
                secure && token != null && synchronized(tokens) { token in tokens } -> allow(webSocket)
                !secure && synchronized(tokens) { clientName in allowedNames } -> allow(webSocket)
                else -> ask(webSocket)
            }
        }

        private fun ask(webSocket: WebSocket) {
            prompts++
            val answerNow = answer
            if (answerNow == Answer.Ignore) {
                later(promptTimeoutMs) { refuse(webSocket, "ms.channel.timeOut") }
                return
            }
            later(answerDelayMs) {
                when (answerNow) {
                    Answer.Allow -> allow(webSocket)
                    else -> {
                        synchronized(tokens) { denied += clientName }
                        refuse(webSocket, "ms.channel.unauthorized")
                    }
                }
            }
        }

        private fun allow(webSocket: WebSocket) {
            if (decided) return
            decided = true
            allowed = true
            val issued = synchronized(tokens) {
                if (!secure) {
                    allowedNames += clientName
                    null
                } else if (token != null && token in tokens && !rotatesTokens) {
                    token
                } else {
                    newToken()
                }
            }
            webSocket.send(event("ms.channel.connect") {
                putJsonObject("data") {
                    putJsonArray("clients") {
                        addJsonObject {
                            put("deviceName", Base64.getEncoder().encodeToString(clientName.toByteArray(Charsets.UTF_8)))
                            put("id", clientId)
                            put("isHost", false)
                        }
                    }
                    put("id", clientId)
                    if (issued != null) put("token", issued)
                }
            })
            // Real TVs follow up with status chatter that clients must tolerate.
            webSocket.send(event("ed.edenTV.update") { putJsonObject("data") { put("update_type", "ed.edenApp.update") } })
        }

        private fun refuse(webSocket: WebSocket, event: String) {
            if (decided) return
            decided = true
            webSocket.send(event(event))
            webSocket.close(1000, null)
        }

        private fun newToken(): String = (10_000_000..99_999_999).random().toString().also { tokens += it }

        override fun onMessage(webSocket: WebSocket, text: String) {
            // A TV ignores everything until the user has allowed the device.
            if (!allowed) return
            val message = try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: return
            val params = message["params"] as? JsonObject
            when (val method = message.text("method")) {
                "ms.remote.control" -> remoteControl(webSocket, params)
                "ms.channel.emit" -> emit(webSocket, params)
                else -> webSocket.send(error("unrecognized method value : $method"))
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            clients -= this
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            clients -= this
        }

        private fun remoteControl(webSocket: WebSocket, params: JsonObject?) {
            when (params?.text("TypeOfRemote")) {
                "SendRemoteKey" -> {
                    val code = params.text("DataOfCmd")
                    when (params.text("Cmd")) {
                        "Click", "Press" -> if (code != null && code.startsWith("KEY_")) keys += code
                        "Release" -> Unit
                        else -> webSocket.send(error("unrecognized Cmd value"))
                    }
                }
                "SendInputString" -> {
                    if (params.text("DataOfCmd") != "base64") return
                    val text = params.text("Cmd")?.let(::decodeBase64) ?: return
                    if (textField != null) textField = text.toString(Charsets.UTF_8)
                }
                "SendInputEnd" -> if (textField != null) {
                    textField = null
                    broadcast(event("ms.remote.imeEnd"))
                }
                else -> webSocket.send(error("unrecognized TypeOfRemote value"))
            }
        }

        private fun emit(webSocket: WebSocket, params: JsonObject?) {
            val data = params?.get("data") as? JsonObject
            when (params?.text("event")) {
                "ed.installedApp.get" -> if (listsApps) webSocket.send(event("ed.installedApp.get") {
                    putJsonObject("data") {
                        putJsonArray("data") {
                            apps.forEach { app ->
                                addJsonObject {
                                    put("appId", app.id)
                                    put("app_type", app.type)
                                    put("icon", app.iconPath)
                                    put("is_lock", 0)
                                    put("name", app.name)
                                }
                            }
                        }
                    }
                })
                "ed.apps.launch" -> {
                    val app = apps.find { it.id == data?.text("appId") }
                    val actionValid = data?.text("action_type") in setOf("DEEP_LINK", "NATIVE_LAUNCH")
                    if (app != null && actionValid) launched += app.id
                    webSocket.send(event("ed.apps.launch") { put("data", if (app != null && actionValid) 200 else 404) })
                }
                "ed.apps.icon" -> {
                    val path = data?.text("iconPath")
                    if (apps.any { it.iconPath == path }) webSocket.send(event("ed.apps.icon") {
                        putJsonObject("data") {
                            put("iconPath", path)
                            put("imageBase64", Base64.getEncoder().encodeToString(iconBytes))
                        }
                    })
                }
                "custom.remote.textReceived" -> Unit
                else -> webSocket.send(error("unrecognized event value"))
            }
        }
    }

    private fun broadcast(message: String) {
        clients.forEach { it.socket?.send(message) }
    }

    private fun later(delayMs: Long, action: () -> Unit) {
        if (!timer.isShutdown) timer.schedule(action, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun event(name: String, body: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        body()
        put("event", name)
        put("from", "host")
    }.toString()

    private fun error(message: String) =
        buildJsonObject { putJsonObject("data") { put("message", message) }; put("event", "ms.error") }.toString()

    private fun json(body: JsonObject, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body.toString())

    private fun notFound() = MockResponse().setResponseCode(404)

    private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.content

    private fun decodeBase64(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        /** A TV on free loopback ports, for tests. A new [certificate] makes it look like another (or a reset) TV. */
        fun onLoopback(certificate: HeldCertificate = newCertificate()) =
            FakeSamsung(InetAddress.getLoopbackAddress(), 0, 0, certificate)

        fun newCertificate(): HeldCertificate = HeldCertificate.Builder().commonName("SmartViewSDK").build()

        private const val GOING_AWAY = 1001
        private const val APPS_PATH = "/api/v2/applications/"
        private const val CHANNEL_PATH = "/api/v2/channels/samsung.remote.control"
        private val NOT_FOUND = buildJsonObject { put("code", 404); put("message", "Not found error."); put("status", 404) }
    }
}
