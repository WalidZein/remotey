package app.remotey.remotes.lg

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The `register` payload that asks a webOS TV for permission to control it.
 *
 * webOS only grants the permissions in `signed` when the manifest carries LG's signature over it.
 * Every open-source client sends the same manifest, signed with LG's public test key for
 * `com.lge.test`, because the signature only matches these exact values; it is protocol data, not a
 * secret.
 *
 * webOS 26 refuses that signature ("403 Pairing rejected: blacklisted certificate detected") but
 * accepts an unsigned manifest that simply lists every permission, so [unsigned] is the fallback.
 */
internal object LgManifest {

    fun register(clientKey: String?, signed: Boolean): JsonObject = buildJsonObject {
        put("forcePairing", false)
        put("pairingType", "PROMPT")
        if (clientKey != null) put("client-key", clientKey)
        put("manifest", if (signed) SIGNED else UNSIGNED)
    }

    private val PERMISSIONS = listOf(
        "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CLOSE", "TEST_OPEN", "TEST_PROTECTED",
        "CONTROL_AUDIO", "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_RECORDING",
        "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_TV", "CONTROL_POWER", "CONTROL_TV_SCREEN",
        "READ_APP_STATUS", "READ_CURRENT_CHANNEL", "READ_INPUT_DEVICE_LIST", "READ_NETWORK_STATE",
        "READ_RUNNING_APPS", "READ_TV_CHANNEL_LIST", "WRITE_NOTIFICATION_TOAST", "READ_POWER_STATE",
        "READ_COUNTRY_INFO", "READ_SETTINGS",
    )

    private val SIGNED_PERMISSIONS = listOf(
        "TEST_SECURE", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS",
        "READ_LGE_SDX", "READ_NOTIFICATIONS", "SEARCH", "WRITE_SETTINGS", "WRITE_NOTIFICATION_ALERT",
        "CONTROL_POWER", "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS", "READ_UPDATE_INFO",
        "UPDATE_FROM_REMOTE_APP", "READ_LGE_TV_INPUT_EVENTS", "READ_TV_CURRENT_TIME",
    )

    private const val SIGNATURE =
        "eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbmctY2VydCIsInNpZ25hdHVyZVZlcnNpb24iOjF9." +
            "hrVRgjCwXVvE2OOSpDZ58hR+59aFNwYDyjQgKk3auukd7pcegmE2CzPCa0bJ0ZsRAcKkCTJrWo5iDzNhMBWRyaMOv5zWSrthlf7G" +
            "128qvIlpMT0YNY+n/FaOHE73uLrS/g7swl3/qH/BGFG2Hu4RlL48eb3lLKqTt2xKHdCs6Cd4RMfJPYnzgvI4BNrFUKsjkcu+WD4O" +
            "O2A27Pq1n50cMchmcaXadJhGrOqH5YmHdOCj5NSHzJYrsW0HPlpuAx/ECMeIZYDh6RMqaFM2DXzdKX9NmmyqzJ3o/0lkk/N97gfV" +
            "RLW5hA29yeAwaCViZNCP8iC9aO0q9fQojoa7NQnAtw=="

    private val SIGNED: JsonObject = buildJsonObject {
        put("manifestVersion", 1)
        put("appVersion", "1.1")
        putJsonObject("signed") {
            put("created", "20140509")
            put("appId", "com.lge.test")
            put("vendorId", "com.lge")
            putJsonObject("localizedAppNames") {
                put("", "LG Remote App")
                put("ko-KR", "리모컨 앱")
                put("zxx-XX", "ЛГ Rэмotэ AПП")
            }
            putJsonObject("localizedVendorNames") { put("", "LG Electronics") }
            put("permissions", strings(SIGNED_PERMISSIONS))
            put("serial", "2f930e2d2cfe083771f68e4fe7bb07")
        }
        put("permissions", strings(PERMISSIONS))
        putJsonArray("signatures") {
            add(
                buildJsonObject {
                    put("signatureVersion", 1)
                    put("signature", SIGNATURE)
                },
            )
        }
    }

    private val UNSIGNED: JsonObject = buildJsonObject {
        put("manifestVersion", 1)
        put("appVersion", "1.1")
        put("permissions", strings((PERMISSIONS + SIGNED_PERMISSIONS).distinct()))
    }

    private fun strings(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
}
