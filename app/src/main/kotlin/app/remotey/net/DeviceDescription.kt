package app.remotey.net

import okhttp3.OkHttpClient

/** The fields we use from the UPnP device description that an SSDP `LOCATION` points to. */
data class DeviceDescription(
    val friendlyName: String?,
    val manufacturer: String?,
    val modelName: String?,
    val udn: String?,
)

suspend fun OkHttpClient.fetchDeviceDescription(location: String): DeviceDescription? {
    val xml = getOrNull(location) ?: return null
    return DeviceDescription(
        friendlyName = Xml.text(xml, "friendlyName"),
        manufacturer = Xml.text(xml, "manufacturer"),
        modelName = Xml.text(xml, "modelName"),
        udn = Xml.text(xml, "UDN")?.removePrefix("uuid:"),
    )
}

/** Just enough XML for the small, flat documents TVs return. */
object Xml {
    fun text(xml: String, tag: String): String? =
        Regex("<$tag(?:\\s[^>]*)?>([^<]*)</$tag>").find(xml)?.groupValues?.get(1)
            ?.let(::unescape)?.trim()?.takeIf { it.isNotEmpty() }

    fun unescape(text: String): String = ENTITY.replace(text) { match ->
        val name = match.groupValues[1]
        when {
            name == "amp" -> "&"
            name == "lt" -> "<"
            name == "gt" -> ">"
            name == "quot" -> "\""
            name == "apos" -> "'"
            name.startsWith("#x") -> codePoint(name.drop(2).toIntOrNull(16)) ?: match.value
            name.startsWith("#") -> codePoint(name.drop(1).toIntOrNull()) ?: match.value
            else -> match.value
        }
    }

    private fun codePoint(value: Int?): String? =
        value?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }

    private val ENTITY = Regex("&(#?\\w+);")
}
