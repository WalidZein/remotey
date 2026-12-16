package app.remotey.tvsim.firetv

import app.remotey.tvsim.FakeTv
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * A Fire TV stick as a phone sees it: the HTTPS API that Amazon's Fire TV app uses on port 8080,
 * DIAL on 8009 and the UPnP description on 60000.
 *
 * Built from the decompiled official app (Edx0n/firetv-remote-control-adfree), live captures in
 * Firehose Remote, hms-firetv and SLC-Josh/FireTVRest, including how the real thing refuses bad
 * requests: 403 without the API key or a valid token, 400 for a body that is not JSON, and an
 * empty `description` for a wrong PIN.
 *
 * @param apiInstalled false for a device that answers DIAL but has no phone API.
 * @param volumeSupported whether the stick can change the TV's volume over HDMI-CEC.
 * @param wakeDelayMs how long the API takes to open after a DIAL launch.
 */
class FakeFireTv(
    private val bindAddress: InetAddress,
    apiPort: Int,
    dialPort: Int,
    descriptionPort: Int,
    private val apiInstalled: Boolean = true,
    private val volumeSupported: Boolean = true,
    private val wakeDelayMs: Long = 500,
) : FakeTv {

    constructor() : this(InetAddress.getByName("0.0.0.0"), 8080, 8009, 60000)

    override val name = "Fire TV"
    val friendlyName = "Living Room Fire TV"
    val model = "AFTSSS"
    val udn = "6a3f0e52-8c1d-4b7e-9f20-5d4c3b2a1908"

    var apiPort = apiPort
        private set
    var dialPort = dialPort
        private set
    var descriptionPort = descriptionPort
        private set

    /** The PIN on the TV's screen, or null when none is showing. */
    @Volatile var shownPin: String? = null
        private set

    /** Keys and launches in the order they arrived, e.g. `dpad_up`, `scan:back`, `app:com.netflix.ninja`. */
    val presses: List<String> get() = pressLog

    /** Whether a text field has focus; the keyboard then takes the whole field at once. */
    @Volatile var keyboardVisible = true

    @Volatile var fieldText = ""
        private set

    /** How many times pairing answers "not yet" before it hands out the token. */
    @Volatile var tokenPendingReplies = 0

    /** DIAL launches received, which is how a phone wakes the API. */
    @Volatile var dialLaunches = 0
        private set

    override val activity get() = mapOf("PIN on screen" to shownPin, "key" to presses, "text" to fieldText)

    override val actions: Map<String, () -> Unit>
        get() = mapOf("idle" to { goIdle() }, "forget" to ::revokeAll, "reset" to ::replaceCertificate)

    private val pressLog = CopyOnWriteArrayList<String>()
    private val tokens = ConcurrentHashMap.newKeySet<String>()
    private val random = SecureRandom()
    private val wakeTimer = Executors.newSingleThreadScheduledExecutor { Thread(it, "FakeFireTv wake").apply { isDaemon = true } }
    private var wrongPins = 0
    private var pinShownAt = 0L
    private var certificates = newCertificates()
    /** Guards opening and closing [api]; requests are served under `this`, so one never waits on the other. */
    private val apiLock = Any()

    @Volatile private var api: MockWebServer? = null
    private var dial: MockWebServer? = null
    private var description: MockWebServer? = null

    @Volatile private var closed = false

    override fun start() {
        if (apiPort == 0) apiPort = ServerSocket(0, 1, bindAddress).use { it.localPort }
        dial = server(dialPort, ::handleDial).also { dialPort = it.port }
        description = server(descriptionPort, ::handleDescription).also { descriptionPort = it.port }
        openApi()
    }

    override fun close() {
        closed = true
        wakeTimer.shutdownNow()
        closeApi()
        dial?.shutdown()
        description?.shutdown()
    }

    /** Like a Fire TV idling into its screen saver: the API port closes until DIAL launches it again. */
    fun goIdle() = closeApi()

    /** As if the owner removed every paired remote, or reset the TV. */
    fun revokeAll() = tokens.clear()

    /** A new TLS certificate, as after a factory reset, or a different device at the same address. */
    fun replaceCertificate() {
        certificates = newCertificates()
        if (closeApi()) openApi()
    }

    private fun openApi() = synchronized(apiLock) {
        if (api != null || !apiInstalled || closed) return
        api = MockWebServer().apply {
            useHttps(certificates.sslSocketFactory(), false)
            protocols = listOf(Protocol.HTTP_1_1)
            dispatcher = handler(::handleApi)
            start(bindAddress, apiPort)
        }
    }

    /** Returns whether the API was open. */
    private fun closeApi(): Boolean = synchronized(apiLock) {
        val open = api ?: return false
        open.shutdown()
        api = null
        true
    }

    private fun server(port: Int, handle: (RecordedRequest) -> MockResponse) = MockWebServer().apply {
        dispatcher = handler(handle)
        start(bindAddress, port)
    }

    private fun handler(handle: (RecordedRequest) -> MockResponse) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) = handle(request)
    }

    private fun handleDial(request: RecordedRequest): MockResponse {
        if (request.requestUrl?.encodedPath != "/apps/$DIAL_APP") return MockResponse().setResponseCode(404)
        return when (request.method) {
            "POST" -> {
                dialLaunches++
                if (wakeDelayMs == 0L) openApi() else wakeTimer.schedule(Runnable { openApi() }, wakeDelayMs, TimeUnit.MILLISECONDS)
                MockResponse().setResponseCode(201)
                    .setHeader("Content-Type", "text/plain")
                    .setHeader("Location", "http://${request.getHeader("Host")}/apps/$DIAL_APP/run")
            }
            "GET" -> MockResponse().setHeader("Content-Type", "text/xml").setBody(
                """<?xml version="1.0" encoding="UTF-8"?>
                |<service xmlns="urn:dial-multiscreen-org:schemas:dial" dialVer="1.7">
                |<name>$DIAL_APP</name><options allowStop="false"/><state>${if (api != null) "running" else "stopped"}</state>
                |</service>""".trimMargin(),
            )
            else -> MockResponse().setResponseCode(405)
        }
    }

    private fun handleDescription(request: RecordedRequest): MockResponse {
        if (request.method != "GET" || request.requestUrl?.encodedPath != "/dd.xml") return MockResponse().setResponseCode(404)
        val host = request.getHeader("Host")?.substringBeforeLast(':')
        return MockResponse()
            .setHeader("Content-Type", "text/xml")
            .setHeader("Application-URL", "http://$host:$dialPort/apps/")
            .setBody(
                """<?xml version="1.0" encoding="UTF-8"?>
                |<root xmlns="urn:schemas-upnp-org:device-1-0">
                |<specVersion><major>1</major><minor>0</minor></specVersion>
                |<device>
                |<deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>
                |<friendlyName>$friendlyName</friendlyName>
                |<manufacturer>Amazon</manufacturer>
                |<modelName>$model</modelName>
                |<UDN>uuid:$udn</UDN>
                |</device>
                |</root>""".trimMargin(),
            )
    }

    @Synchronized
    private fun handleApi(request: RecordedRequest): MockResponse {
        if (request.getHeader("x-api-key") != API_KEY) return describe(403, "Request unauthorized, missing api key")
        val url = request.requestUrl ?: return describe(400, BAD_ARGUMENTS)
        val text = request.body.readUtf8()
        val body = if (text.isEmpty()) null else parse(text) ?: return describe(400, BAD_ARGUMENTS)
        val isJson = request.getHeader("Content-Type")?.startsWith("application/json") == true
        if (body != null && !isJson) return describe(400, BAD_ARGUMENTS)
        val path = url.encodedPath
        val post = request.method == "POST"

        when (path) {
            "/v1/FireTV/pin/display" -> return if (post) showPin(body) else NOT_ALLOWED
            "/v1/FireTV/pin/verify" -> return if (post) verifyPin(body) else NOT_ALLOWED
        }
        val token = request.getHeader("x-client-token")
        if (token == null || token !in tokens) return describe(403, "Request unauthorized, missing client token")

        return when {
            path == "/v1/FireTV" && post -> key(url.queryParameter("action"), body)
            path == "/v1/FireTV" || path == "/v1/FireTV2" -> json(deviceInfo())
            path == "/v1/FireTV/status" -> if (post) NOT_ALLOWED else json(STATUS)
            path == "/v1/media" && post -> media(url.queryParameter("action"), body)
            path == "/v1/FireTV/keyboard" && post -> replaceText(body)
            path == "/v1/FireTV/keyboard" -> json(buildJsonObject { put("state", if (keyboardVisible) "visible" else "hidden") })
            path == "/v1/FireTV/text" && post -> typeText(body)
            path == "/v1/FireTV/apps" || path == "/v1/FireTV/appsV2" -> if (post) NOT_ALLOWED else json(apps())
            path.startsWith("/v1/FireTV/app/") && post -> launch(url.pathSegments.last())
            else -> describe(404, "Not found")
        }
    }

    private fun showPin(body: JsonObject?): MockResponse {
        if (body.text("friendlyName") == null) return describe(400, BAD_ARGUMENTS)
        if (wrongPins >= MAX_WRONG_PINS) return describe(429, "Too many requests")
        shownPin = (0 until PIN_LENGTH).joinToString("") { random.nextInt(10).toString() }
        pinShownAt = System.nanoTime()
        return describe(200, "OK")
    }

    private fun verifyPin(body: JsonObject?): MockResponse {
        val pin = body.text("pin") ?: return describe(400, BAD_ARGUMENTS)
        if (wrongPins >= MAX_WRONG_PINS) return describe(429, "Too many requests")
        if (pin == CANCEL_PIN) {
            shownPin = null
            return describe(200, "OK")
        }
        if (System.nanoTime() - pinShownAt > PIN_LIFETIME_NANOS) shownPin = null
        if (pin != shownPin) {
            // A wrong guess throws the PIN away; the phone has to ask for a new one.
            shownPin = null
            wrongPins++
            return describe(200, "")
        }
        if (tokenPendingReplies > 0) {
            tokenPendingReplies--
            return describe(200, "OK")
        }
        shownPin = null
        wrongPins = 0
        val token = (1..TOKEN_LENGTH).map { TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.length)] }.joinToString("")
        tokens += token
        return describe(200, token)
    }

    private fun key(action: String?, body: JsonObject?): MockResponse {
        if (action !in KEY_ACTIONS) return describe(400, BAD_ARGUMENTS)
        val keyAction = body?.let { it.text("keyActionType") ?: return describe(400, BAD_ARGUMENTS) }
        if (keyAction != null && keyAction !in KEY_ACTION_TYPES) return describe(400, BAD_ARGUMENTS)
        pressLog += if (keyAction == null) action!! else "$action:$keyAction"
        if (action == "backspace" && keyAction != "keyUp") {
            fieldText = fieldText.dropLast(if (fieldText.lastOrNull()?.isLowSurrogate() == true) 2 else 1)
        }
        return describe(200, "OK")
    }

    private fun media(action: String?, body: JsonObject?): MockResponse = when (action) {
        "play" -> {
            pressLog += "play"
            describe(200, "OK")
        }
        "scan" -> {
            val direction = body.text("direction")
            if (direction != "back" && direction != "forward") {
                describe(400, BAD_ARGUMENTS)
            } else {
                pressLog += "scan:$direction"
                describe(200, "OK")
            }
        }
        else -> describe(400, BAD_ARGUMENTS)
    }

    private fun replaceText(body: JsonObject?): MockResponse {
        fieldText = body.text("text") ?: return describe(400, BAD_ARGUMENTS)
        return describe(200, "OK")
    }

    private fun typeText(body: JsonObject?): MockResponse {
        fieldText += body.text("text") ?: return describe(400, BAD_ARGUMENTS)
        return describe(200, "OK")
    }

    private fun launch(appId: String): MockResponse {
        if (appId != "settings" && APPS.none { it.first == appId }) return describe(400, BAD_ARGUMENTS)
        pressLog += "app:$appId"
        return describe(200, "OK")
    }

    private fun deviceInfo() = buildJsonObject {
        put("isEpgSupported", true)
        put("isInternalIntentSupported", true)
        put("isPropertiesApiSupported", true)
        put("isVolumeControlsSupported", volumeSupported)
        put("powerCapabilityLevelOfSupport", if (volumeSupported) "Supported" else "NotSupported")
        put("ringableRemoteCount", 0)
        put("volumeCapabilityLevelOfSupport", if (volumeSupported) "Supported" else "NotSupported")
    }

    private fun apps() = buildJsonArray {
        APPS.forEach { (id, name) ->
            add(
                buildJsonObject {
                    put("appId", id)
                    put("name", name)
                    put("tvIconArt", "https://m.media-amazon.com/images/I/$id.png")
                    put("isInstalled", true)
                },
            )
        }
        add(
            buildJsonObject {
                put("appId", "com.amazon.tv.livetv")
                put("name", "Live")
                put("isShortcutApp", true)
                put("appShortcutLaunchIntent", "amazon.intent.action.LIVE")
            },
        )
    }

    private fun newCertificates(): HandshakeCertificates {
        val root = HeldCertificate.Builder().certificateAuthority(1)
            .commonName("Turnstile Server").organizationalUnit("Lab 126").build()
        val subordinate = HeldCertificate.Builder().certificateAuthority(0)
            .commonName("Turnstile Server Subordinate - 5").signedBy(root).build()
        val leaf = HeldCertificate.Builder().commonName("Aralink").signedBy(subordinate).build()
        return HandshakeCertificates.Builder()
            .heldCertificate(leaf, subordinate.certificate, root.certificate)
            .build()
    }

    private companion object {
        const val API_KEY = "0987654321"
        const val DIAL_APP = "FireTVRemote"
        const val BAD_ARGUMENTS = "Bad arguments supplied. Please check inputs."
        const val CANCEL_PIN = "-1"
        const val PIN_LENGTH = 4
        const val TOKEN_LENGTH = 7
        const val TOKEN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

        /** The sources only say a TV throttles repeated wrong PINs with HTTP 429, not after how many. */
        const val MAX_WRONG_PINS = 5
        val PIN_LIFETIME_NANOS = TimeUnit.MINUTES.toNanos(5)

        val KEY_ACTIONS = setOf(
            "dpad_up", "dpad_down", "dpad_left", "dpad_right", "select", "back", "home", "menu",
            "sleep", "wakeup", "mute", "volume_up", "volume_down", "backspace", "epg", "power",
        )
        val KEY_ACTION_TYPES = setOf("keyDown", "keyUp")
        val APPS = listOf(
            "com.netflix.ninja" to "Netflix",
            "com.amazon.firetv.youtube" to "YouTube",
            "com.amazon.cloud9" to "Prime Video",
        )
        val STATUS = buildJsonObject {
            put("osVersion", "0036005356164")
            put("platformType", "android")
            put("turnstileVersion", "0.1.147068")
        }
        val NOT_ALLOWED: MockResponse get() = describe(405, "Method not allowed")

        fun describe(code: Int, description: String) = json(buildJsonObject { put("description", description) }, code)

        fun json(element: JsonElement, code: Int = 200): MockResponse =
            MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(element.toString())

        fun parse(text: String): JsonObject? = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

        fun JsonObject?.text(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
