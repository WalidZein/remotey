package app.remotey.remotes.samsung

import app.remotey.core.RemoteKey
import app.remotey.net.await
import app.remotey.net.cappedText
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The parts of Samsung's Tizen "multiscreen" API that a remote needs, shared by discovery and the
 * driver so both read a TV the same way.
 *
 * Every TV from 2016 on answers `GET http://<tv>:8001/api/v2/` without pairing, even in standby.
 * Older sets (2014-2015 encrypted, and earlier) do not, which is how they are told apart.
 */
internal object SamsungProtocol {

    const val HTTP_PORT = 8001
    const val TLS_PORT = 8002

    /** Shown in the TV's "Allow?" prompt and its Device Connection Manager. */
    const val CLIENT_NAME = "Remotey"

    private const val CHANNEL = "samsung.remote.control"

    fun infoUrl(host: String, port: Int): HttpUrl = baseUrl("http", host, port).build()

    fun appUrl(host: String, port: Int, appId: String): HttpUrl =
        baseUrl("http", host, port).addPathSegment("applications").addPathSegment(appId).build()

    /**
     * TVs that report `TokenAuthSupport` pair over TLS on 8002 and hand out a token; earlier 2016
     * sets only have the plain socket on 8001, where no token exists.
     */
    fun remoteUrl(host: String, port: Int, tls: Boolean, token: String?): HttpUrl =
        baseUrl(if (tls) "https" else "http", host, port)
            .addPathSegments("channels/$CHANNEL")
            .addQueryParameter("name", base64(CLIENT_NAME))
            .apply { if (tls && token != null) addQueryParameter("token", token) }
            .build()

    private fun baseUrl(scheme: String, host: String, port: Int) =
        HttpUrl.Builder().scheme(scheme).host(host).port(port).addPathSegments("api/v2/")

    fun base64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    // Messages to the TV.

    fun key(code: String, action: String = "Click"): String = remoteControl {
        put("Cmd", action)
        put("DataOfCmd", code)
        put("Option", "false")
        put("TypeOfRemote", "SendRemoteKey")
    }

    /** Replaces the whole text of the field the TV's keyboard is editing. */
    fun inputString(text: String): String = remoteControl {
        put("Cmd", base64(text))
        put("DataOfCmd", "base64")
        put("TypeOfRemote", "SendInputString")
    }

    /** The "Done" key of the TV's on-screen keyboard. */
    fun inputEnd(): String = remoteControl { put("TypeOfRemote", "SendInputEnd") }

    fun installedApps(): String = emit("ed.installedApp.get")

    fun launchApp(appId: String, nativeLaunch: Boolean): String = emit("ed.apps.launch") {
        put("action_type", if (nativeLaunch) "NATIVE_LAUNCH" else "DEEP_LINK")
        put("appId", appId)
        put("metaTag", "")
    }

    fun appIcon(iconPath: String): String = emit("ed.apps.icon") { put("iconPath", iconPath) }

    /** Some TVs only accept typed text after this broadcast, once per keyboard session. */
    fun textReceived(): String = emit("custom.remote.textReceived", to = "broadcast")

    private fun remoteControl(params: JsonObjectBuilder.() -> Unit): String =
        buildJsonObject {
            put("method", "ms.remote.control")
            putJsonObject("params", params)
        }.toString()

    private fun emit(
        event: String,
        to: String = "host",
        data: (JsonObjectBuilder.() -> Unit)? = null,
    ): String = buildJsonObject {
        put("method", "ms.channel.emit")
        putJsonObject("params") {
            put("event", event)
            put("to", to)
            if (data != null) putJsonObject("data", data)
        }
    }.toString()

    // Messages from the TV.

    fun parse(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null // Not JSON. SerializationException is an IllegalArgumentException.
    }

    val JsonObject.event: String? get() = string("event")

    fun JsonObject.string(name: String): String? = get(name).asText()

    fun JsonObject.obj(name: String): JsonObject? = get(name) as? JsonObject

    /** Values such as tokens arrive as a string on most TVs and as a bare number on some. */
    fun JsonElement?.asText(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    /** `ed.apps.launch` answers with 200 as a number on most TVs and as a string on others. */
    fun JsonObject.isOk(): Boolean = get("data").asText() == "200"

    /**
     * Samsung key codes. Blue is `KEY_CYAN` in Samsung's own key table. Samsung has separate play and
     * pause keys, so [RemoteKey.PlayPause] is resolved by the driver.
     */
    val KEYS: Map<RemoteKey, String> = mapOf(
        RemoteKey.Power to "KEY_POWER",
        RemoteKey.Up to "KEY_UP",
        RemoteKey.Down to "KEY_DOWN",
        RemoteKey.Left to "KEY_LEFT",
        RemoteKey.Right to "KEY_RIGHT",
        RemoteKey.Select to "KEY_ENTER",
        RemoteKey.Back to "KEY_RETURN",
        RemoteKey.Home to "KEY_HOME",
        RemoteKey.Menu to "KEY_MENU",
        RemoteKey.Settings to "KEY_MENU",
        RemoteKey.Exit to "KEY_EXIT",
        RemoteKey.Options to "KEY_TOOLS",
        RemoteKey.Info to "KEY_INFO",
        RemoteKey.Guide to "KEY_GUIDE",
        RemoteKey.Input to "KEY_SOURCE",
        RemoteKey.InputHdmi1 to "KEY_HDMI1",
        RemoteKey.InputHdmi2 to "KEY_HDMI2",
        RemoteKey.InputHdmi3 to "KEY_HDMI3",
        RemoteKey.InputHdmi4 to "KEY_HDMI4",
        RemoteKey.InputTuner to "KEY_TV",
        RemoteKey.Rewind to "KEY_REWIND",
        RemoteKey.FastForward to "KEY_FF",
        RemoteKey.Stop to "KEY_STOP",
        RemoteKey.VolumeUp to "KEY_VOLUP",
        RemoteKey.VolumeDown to "KEY_VOLDOWN",
        RemoteKey.Mute to "KEY_MUTE",
        RemoteKey.ChannelUp to "KEY_CHUP",
        RemoteKey.ChannelDown to "KEY_CHDOWN",
        RemoteKey.Digit0 to "KEY_0",
        RemoteKey.Digit1 to "KEY_1",
        RemoteKey.Digit2 to "KEY_2",
        RemoteKey.Digit3 to "KEY_3",
        RemoteKey.Digit4 to "KEY_4",
        RemoteKey.Digit5 to "KEY_5",
        RemoteKey.Digit6 to "KEY_6",
        RemoteKey.Digit7 to "KEY_7",
        RemoteKey.Digit8 to "KEY_8",
        RemoteKey.Digit9 to "KEY_9",
        RemoteKey.Red to "KEY_RED",
        RemoteKey.Green to "KEY_GREEN",
        RemoteKey.Yellow to "KEY_YELLOW",
        RemoteKey.Blue to "KEY_CYAN",
    )

    /**
     * Store ids of the same app that changed between model years. A launch that the TV answers
     * with "not installed" is retried with the other id.
     */
    val APP_ALIASES: Map<String, String> = mapOf(
        "3201907018807" to "11101200001", // Netflix, 2019 on / before
        "11101200001" to "3201907018807",
        "3201910019365" to "3201512006785", // Prime Video, 2019 on / before
        "3201512006785" to "3201910019365",
    )
}

/** What `GET /api/v2/` says about a TV. */
internal data class SamsungInfo(
    val id: String,
    val name: String,
    val model: String?,
    val mac: String?,
    val tokenAuth: Boolean,
    val standby: Boolean,
) {
    companion object {
        private val TV_PREFIX = Regex("^\\[TV]\\s*")
        private val MODEL_YEAR = Regex("^(\\d{2})_")
        private const val FIRST_YEAR = 16
        private val MAC = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

        /** Null for anything that is not a Samsung TV, such as a Samsung soundbar or another brand. */
        fun parse(json: String): SamsungInfo? = with(SamsungProtocol) {
            val root = parse(json) ?: return null
            val device = root.obj("device") ?: return null
            if ((device.string("type") ?: root.string("type")) != "Samsung SmartTV") return null
            // 2014-2015 sets answer here too, but only pair through an encrypted PIN protocol.
            // Their platform name starts with the model year, e.g. "15_HAWKM_UHD_2D".
            val year = device.string("model")?.let(MODEL_YEAR::find)?.groupValues?.get(1)?.toInt()
            if (year != null && year < FIRST_YEAR) return null
            val id = (device.string("duid") ?: device.string("udn") ?: device.string("id") ?: root.string("id"))
                ?.removePrefix("uuid:")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            // The owner can rename the TV in its settings; it reports that name as "[TV] Living Room".
            val name = (device.string("name") ?: root.string("name"))?.replace(TV_PREFIX, "")?.trim()
            SamsungInfo(
                id = id,
                name = name?.takeIf { it.isNotEmpty() } ?: "Samsung TV",
                model = device.string("modelName")?.takeIf { it.isNotBlank() },
                // Some sets report "none" or an empty value here.
                mac = device.string("wifiMac")?.lowercase()?.replace('-', ':')?.takeIf { MAC.matches(it) },
                tokenAuth = device.string("TokenAuthSupport") == "true",
                // Older firmware omits PowerState; it only answers at all when it is on.
                standby = device.string("PowerState")?.equals("standby", ignoreCase = true) == true,
            )
        }
    }
}

/** The result of asking a host for its Samsung device info. */
internal sealed interface InfoReply {
    data class Tv(val info: SamsungInfo) : InfoReply

    /** Something answered, but not as a 2016-or-later Samsung TV. */
    data object NotSupported : InfoReply

    data object NoAnswer : InfoReply
}

internal suspend fun OkHttpClient.fetchInfo(host: String, port: Int): InfoReply {
    // A host typed by hand may not even be a valid address.
    val url = try {
        SamsungProtocol.infoUrl(host, port)
    } catch (_: IllegalArgumentException) {
        return InfoReply.NoAnswer
    }
    val (code, body) = request(url) ?: return InfoReply.NoAnswer
    if (code !in 200..299) return InfoReply.NotSupported
    return SamsungInfo.parse(body)?.let(InfoReply::Tv) ?: InfoReply.NotSupported
}

/** Returns the status code and body, or null when nothing answered. */
internal suspend fun OkHttpClient.request(url: HttpUrl, post: Boolean = false): Pair<Int, String>? = try {
    val request = Request.Builder().url(url)
        .apply { if (post) post(ByteArray(0).toRequestBody()) }
        .build()
    newCall(request).await().use { response ->
        response.code to runInterruptible(Dispatchers.IO) { response.cappedText() }
    }
} catch (_: IOException) {
    null
}
