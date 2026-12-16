package app.remotey.remotes.roku

import app.remotey.core.RemoteKey
import app.remotey.core.TvApp
import app.remotey.net.Xml

/** The parts of `/query/device-info` that matter to a remote. */
internal class RokuDeviceInfo private constructor(private val xml: String, val id: String) {

    private val isTv = flag("is-tv")

    /** The owner's own name for it, else what the Roku calls itself. */
    val name: String
        get() = text("user-device-name")
            ?: text("friendly-device-name")
            ?: text("friendly-model-name")
            ?: model?.let { if ("Roku" in it) it else "Roku $it" }
            ?: "Roku"

    val model: String? get() = text("friendly-model-name") ?: text("model-name")

    /** The address to send a wake-up packet to; a Wi-Fi Roku only listens if it says so. */
    val mac: String?
        get() = when {
            text("network-type") == "ethernet" -> text("ethernet-mac")
            flag("supports-wake-on-wlan") -> text("wifi-mac")
            else -> null
        }?.lowercase()

    /** Null when the Roku does not say, which older versions of Roku OS do not. */
    val isOn: Boolean? get() = text("power-mode")?.let { it == "PowerOn" }

    /** Only TVs: a streaming player has no screen of its own, and says little about the TV it is plugged into. */
    val inStandby: Boolean get() = isTv && isOn == false

    /**
     * "Control by mobile apps" as reported by newer Roku OS versions: true when it keeps this app
     * from pressing keys, null when the Roku does not say.
     */
    val blocksControl: Boolean?
        get() = text("ecp-setting-mode")?.let { it.lowercase() in BLOCKING_MODES }

    /** Streaming players have no inputs or tuner, and only some can reach the TV's volume and power. */
    val missingKeys: Set<RemoteKey>
        get() = buildSet {
            if (isTv) return@buildSet
            addAll(TV_ONLY_KEYS)
            if (!flag("supports-audio-volume-control")) {
                addAll(listOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute))
            }
            if (!flag("supports-tv-power-control")) add(RemoteKey.Power)
        }

    private fun text(tag: String): String? = Xml.text(xml, tag)

    private fun flag(tag: String): Boolean = text(tag) == "true"

    companion object {
        private val BLOCKING_MODES = setOf("limited", "disabled")

        private val TV_ONLY_KEYS = setOf(
            RemoteKey.InputHdmi1, RemoteKey.InputHdmi2, RemoteKey.InputHdmi3, RemoteKey.InputHdmi4,
            RemoteKey.InputTuner, RemoteKey.ChannelUp, RemoteKey.ChannelDown,
        )

        /** Null when [xml] did not come from a Roku. */
        fun parse(xml: String): RokuDeviceInfo? {
            if ("<device-info" !in xml) return null
            val id = Xml.text(xml, "serial-number") ?: Xml.text(xml, "device-id") ?: return null
            return RokuDeviceInfo(xml, id)
        }
    }
}

private val APP = Regex("<app\\s([^>]*)>([^<]*)</app>")
private val ATTRIBUTE = Regex("([\\w-]+)=\"([^\"]*)\"")

/**
 * The channels in `/query/apps`, in the TV's order. Inputs, screensavers and menus share the list
 * but have another `type`.
 */
internal fun parseRokuApps(xml: String): List<TvApp> = APP.findAll(xml).mapNotNull { match ->
    val attributes = ATTRIBUTE.findAll(match.groupValues[1])
        .associate { it.groupValues[1] to Xml.unescape(it.groupValues[2]) }
    val id = attributes["id"]
    val name = Xml.unescape(match.groupValues[2]).trim()
    if (attributes["type"] != "appl" || id.isNullOrEmpty() || name.isEmpty()) null else TvApp(id, name)
}.toList()
