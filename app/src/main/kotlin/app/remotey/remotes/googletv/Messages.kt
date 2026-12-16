package app.remotey.remotes.googletv

import java.math.BigInteger
import java.security.MessageDigest
import java.security.PublicKey
import java.security.interfaces.RSAPublicKey

/**
 * Pairing messages ("Polo", port 6467): an `OuterMessage` carrying a protocol version, a status
 * and one of the steps below. Field numbers follow Google's polo.proto as used by
 * androidtvremote2 and androidtv-remote.
 */
internal object Polo {
    const val STATUS_OK = 200
    const val STATUS_BAD_SECRET = 402

    const val STATUS = 2
    const val PAIRING_REQUEST_ACK = 11
    const val OPTIONS = 20
    const val CONFIGURATION_ACK = 31
    const val SECRET_ACK = 41

    private const val PROTOCOL_VERSION = 2
    private const val ENCODING_HEXADECIMAL = 3
    private const val ROLE_INPUT = 1

    fun pairingRequest(clientName: String) = outer {
        // The service name is a convention, not checked: Home Assistant sends "atvremote" too.
        message(10) { string(1, "atvremote"); string(2, clientName) }
    }

    /** We can type a six-digit hexadecimal code shown by the TV. */
    fun options() = outer {
        message(OPTIONS) { message(1) { hexCode() }; varint(3, ROLE_INPUT) }
    }

    fun configuration() = outer {
        message(30) { message(1) { hexCode() }; varint(2, ROLE_INPUT) }
    }

    fun secret(secret: ByteArray) = outer { message(40) { bytes(1, secret) } }

    private fun ProtoWriter.hexCode() {
        varint(1, ENCODING_HEXADECIMAL)
        varint(2, PairingSecret.CODE_LENGTH)
    }

    private fun outer(body: ProtoWriter.() -> Unit) = proto {
        varint(1, PROTOCOL_VERSION)
        varint(STATUS, STATUS_OK)
        body()
    }
}

/**
 * The proof that the user read the code off the TV: SHA-256 over both certificates' RSA keys and
 * the code's last four digits. The code's first two digits are the hash's first byte, so a typo
 * is caught here without telling the TV.
 */
internal object PairingSecret {
    const val CODE_LENGTH = 6

    /** Returns the secret to send, or null when [code] cannot be the one on the TV's screen. */
    fun compute(client: PublicKey, server: PublicKey, code: String): ByteArray? {
        if (client !is RSAPublicKey || server !is RSAPublicKey) return null
        val digits = code.trim()
        if (digits.length != CODE_LENGTH || !digits.all { it.isHexDigit() }) return null
        val bytes = digits.chunked(2).map { it.toInt(16).toByte() }
        val hash = MessageDigest.getInstance("SHA-256").run {
            listOf(client.modulus, client.publicExponent, server.modulus, server.publicExponent)
                .forEach { update(it.unsignedBytes()) }
            update(bytes.drop(1).toByteArray())
            digest()
        }
        return hash.takeIf { it[0] == bytes[0] }
    }

    /** Big-endian without the sign byte Java adds, as the TV hashes it. */
    private fun BigInteger.unsignedBytes(): ByteArray = toByteArray().dropWhile { it == 0.toByte() }.toByteArray()

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

/**
 * Remote messages (port 6466): a `RemoteMessage` with exactly one field set. Field numbers follow
 * remotemessage.proto from androidtv-remote, which androidtvremote2 also uses.
 */
internal object Remote {
    const val CONFIGURE = 1
    const val SET_ACTIVE = 2
    const val PING_REQUEST = 8
    const val IME_KEY_INJECT = 20
    const val IME_BATCH_EDIT = 21
    const val IME_SHOW_REQUEST = 22
    const val START = 40

    /** Feature bits both sides announce in `remote_configure`; the AND of the two is in use. */
    const val FEATURE_PING = 1
    const val FEATURE_KEY = 2
    const val FEATURE_IME = 4
    const val FEATURE_POWER = 32
    const val FEATURE_VOLUME = 64
    const val FEATURE_APP_LINK = 512

    const val WANTED_FEATURES =
        FEATURE_PING or FEATURE_KEY or FEATURE_IME or FEATURE_POWER or FEATURE_VOLUME or FEATURE_APP_LINK

    /** A whole press and release; long presses would need a START_LONG/END_LONG pair. */
    private const val DIRECTION_SHORT = 3

    fun configure(features: Int) = proto {
        message(CONFIGURE) {
            varint(1, features)
            message(2) {
                // The same device details Home Assistant sends; the TV does not check them.
                varint(3, 1)
                string(4, "1")
                string(5, "atvremote")
                string(6, "1.0.0")
            }
        }
    }

    fun setActive(features: Int) = proto { message(SET_ACTIVE) { varint(1, features) } }

    fun pingResponse(value: Long) = proto { message(9) { varint(1, value) } }

    fun key(keyCode: Int) = proto { message(10) { varint(1, keyCode); varint(2, DIRECTION_SHORT) } }

    fun appLink(link: String) = proto { message(90) { string(1, link) } }

    /** Commits [text] at the cursor of the focused field, leaving the cursor after it. */
    fun insertText(imeCounter: Int, fieldCounter: Int, text: String) = proto {
        message(IME_BATCH_EDIT) {
            varint(1, imeCounter)
            varint(2, fieldCounter)
            message(3) {
                varint(1, 1)
                message(2) {
                    varint(1, text.length)
                    varint(2, text.length)
                    string(3, text)
                }
            }
        }
    }
}
