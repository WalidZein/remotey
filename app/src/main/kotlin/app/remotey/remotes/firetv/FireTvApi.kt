package app.remotey.remotes.firetv

import app.remotey.core.RemoteKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The local HTTPS API ("Turnstile") that Amazon's own Fire TV phone app uses. It needs nothing
 * switched on: no developer options and no ADB, which made every key take seconds.
 *
 * Checked against the decompiled official app, live captures in Firehose Remote, and the
 * hms-firetv and SLC-Josh/FireTVRest projects.
 */
internal object FireTvApi {
    const val API_PORT = 8080

    /** DIAL. It still answers when the API port has closed because the Fire TV went idle. */
    const val DIAL_PORT = 8009

    /** Where older Fire OS builds serve their UPnP description; newer ones are only found by SSDP. */
    const val DESCRIPTION_PORT = 60000

    /** The DIAL app whose launch starts the API. */
    const val DIAL_APP = "FireTVRemote"

    /** Shared by every Fire TV and every copy of Amazon's app. The token from pairing is the secret. */
    const val API_KEY = "0987654321"

    /** The name the Fire TV shows while pairing and lists under its paired remotes. */
    const val CLIENT_NAME = "Remotey"

    const val PIN_LENGTH = 4

    /** Pairing answers this while the PIN was right but the token is not ready yet. */
    const val TOKEN_PENDING = "OK"

    const val DIAL_SEARCH_TARGET = "urn:dial-multiscreen-org:service:dial:1"
    const val MDNS_SERVICE = "_amzn-wplay._tcp"

    /** One request under `https://<tv>:8080/v1/`; each of [path] is one URL path segment. */
    data class Call(val path: List<String>, val action: String? = null, val body: JsonObject? = null, val get: Boolean = false) {
        constructor(path: String, action: String? = null, body: JsonObject? = null, get: Boolean = false) :
            this(path.split('/'), action, body, get)
    }

    val status = Call("FireTV/status", get = true)
    val deviceInfo = Call("FireTV", get = true)
    val keyboardState = Call("FireTV/keyboard", get = true)

    fun apps(modern: Boolean) = Call(if (modern) "FireTV/appsV2" else "FireTV/apps", get = true)

    fun showPin() = Call("FireTV/pin/display", body = buildJsonObject { put("friendlyName", CLIENT_NAME) })

    /** `-1` takes the PIN off the TV's screen, as Amazon's app does when pairing is abandoned. */
    fun verifyPin(pin: String) = Call("FireTV/pin/verify", body = buildJsonObject { put("pin", pin) })

    fun launch(appId: String) = Call(listOf("FireTV", "app", appId))

    /** Replaces the whole text of the focused field; the TV answers keyboard state `visible` or `text`. */
    fun replaceText(text: String) = Call("FireTV/keyboard", body = buildJsonObject { put("text", text) })

    /** Types one character, for TVs whose keyboard state is anything else. */
    fun typeCharacter(character: String) = Call("FireTV/text", body = buildJsonObject { put("text", character) })

    val backspace = key("backspace")

    /** Every key the API has. A body-less press is a complete press: nothing is left held down. */
    fun keyCall(key: RemoteKey): Call? = when (key) {
        RemoteKey.Up -> key("dpad_up")
        RemoteKey.Down -> key("dpad_down")
        RemoteKey.Left -> key("dpad_left")
        RemoteKey.Right -> key("dpad_right")
        RemoteKey.Select -> key("select")
        RemoteKey.Back -> key("back")
        RemoteKey.Home -> key("home")
        RemoteKey.Menu -> key("menu")
        RemoteKey.Power -> key("power")
        RemoteKey.VolumeUp -> key("volume_up")
        RemoteKey.VolumeDown -> key("volume_down")
        RemoteKey.Mute -> key("mute")
        RemoteKey.Backspace -> backspace
        RemoteKey.PlayPause -> Call("media", action = "play")
        RemoteKey.Rewind -> scan("back")
        RemoteKey.FastForward -> scan("forward")
        RemoteKey.Settings -> launch("settings")
        else -> null
    }

    private fun key(action: String) = Call("FireTV", action = action)

    /**
     * Starts rewinding or fast-forwarding; each further press speeds it up and Play stops it.
     * The values are strings because that is what Amazon's app sends.
     */
    private fun scan(direction: String) = Call(
        "media",
        action = "scan",
        body = buildJsonObject {
            put("direction", direction)
            put("durationInSeconds", "10")
            put("speed", "1")
        },
    )
}
