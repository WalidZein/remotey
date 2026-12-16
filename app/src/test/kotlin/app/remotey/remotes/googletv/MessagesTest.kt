package app.remotey.remotes.googletv

import app.remotey.core.RemoteCommand
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.ProtocolException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Byte-for-byte examples from the Aymkdn wiki's "Google TV (aka Android TV) Remote Control (v2)". */
class MessagesTest {

    private fun bytes(vararg values: Int) = values.map { it.toByte() }.toByteArray()

    @Test
    fun `pairing options match the wiki`() =
        assertArrayEquals(bytes(8, 2, 16, 200, 1, 162, 1, 8, 10, 4, 8, 3, 16, 6, 24, 1), Polo.options())

    @Test
    fun `pairing configuration matches the wiki`() =
        assertArrayEquals(bytes(8, 2, 16, 200, 1, 242, 1, 8, 10, 4, 8, 3, 16, 6, 16, 1), Polo.configuration())

    @Test
    fun `the secret is field 40 with 32 bytes, as in the wiki`() {
        val message = Polo.secret(ByteArray(32))
        assertArrayEquals(bytes(8, 2, 16, 200, 1, 194, 2, 34, 10, 32), message.copyOf(10))
        assertEquals(42, message.size)
    }

    @Test
    fun `set active matches the wiki`() = assertArrayEquals(bytes(18, 3, 8, 238, 4), Remote.setActive(622))

    @Test
    fun `a pong matches the wiki`() = assertArrayEquals(bytes(74, 2, 8, 25), Remote.pingResponse(25))

    @Test
    fun `a key press is a short press`() = assertArrayEquals(bytes(82, 4, 8, 24, 16, 3), Remote.key(24))

    @Test
    fun `an app link matches the wiki`() {
        val link = "https://www.netflix.com/title.*"
        assertArrayEquals(bytes(210, 5, 33, 10, 31) + link.toByteArray(), Remote.appLink(link))
    }

    @Test
    fun `text goes into a batch edit with the counters`() {
        val edit = ProtoMessage.parse(Remote.insertText(5, 68, "stranger")).message(Remote.IME_BATCH_EDIT)!!
        assertEquals(5, edit.int(1))
        assertEquals(68, edit.int(2))
        val info = edit.message(3)!!
        assertEquals(1, info.int(1))
        assertEquals("stranger", info.message(2)!!.string(3))
        assertEquals(8, info.message(2)!!.int(1))
    }

    @Test
    fun `frames round trip and long ones keep their length`() {
        val big = ByteArray(300) { it.toByte() }
        val out = ByteArrayOutputStream()
        out.writeFrame(big)
        out.writeFrame(byteArrayOf())
        val input = ByteArrayInputStream(out.toByteArray())

        assertArrayEquals(big, input.readFrame())
        assertArrayEquals(byteArrayOf(), input.readFrame())
        assertThrows(EOFException::class.java) { input.readFrame() }
    }

    @Test
    fun `malformed messages are rejected`() {
        assertThrows(ProtocolException::class.java) { ProtoMessage.parse(bytes(10, 5, 1)) } // Field longer than message.
        assertThrows(ProtocolException::class.java) { ProtoMessage.parse(bytes(11)) } // Group wire type.
        assertThrows(ProtocolException::class.java) { ProtoMessage.parse(bytes(8)) } // Truncated number.
        assertThrows(ProtocolException::class.java) { ByteArrayInputStream(bytes(0xFF, 0xFF, 0xFF, 0x7F)).readFrame() }
    }

    @Test
    fun `the TV's batch-edit counters only count when the field announced none`() {
        val counters = ImeCounters()
        counters.onBatchEdit(1, 3)
        assertCounters(1, 3, counters)

        counters.onKeyInject(5, 68)
        counters.onBatchEdit(1, 3)
        assertCounters(5, 68, counters)

        counters.onShowRequest(71)
        assertCounters(5, 71, counters)

        counters.onKeyInject(0, 0) // Another app, no field: its zeros replace the old numbers.
        counters.onBatchEdit(1, 1)
        assertCounters(1, 1, counters)
    }

    @Test
    fun `edits send deletions as Delete presses and additions as text`() {
        val frames = ImeCounters().frames(RemoteCommand.EditText("teh", "the"))
        assertEquals(listOf(Remote.key(AndroidKeys.DEL), Remote.key(AndroidKeys.DEL)).map { it.toList() }, frames.take(2).map { it.toList() })
        assertEquals("he", ProtoMessage.parse(frames[2]).message(Remote.IME_BATCH_EDIT)!!.message(3)!!.message(2)!!.string(3))
    }

    @Test
    fun `package names launch through the Play Store link`() {
        assertEquals("market://launch?id=com.netflix.ninja", appLink("com.netflix.ninja"))
        assertEquals("https://www.youtube.com", appLink("https://www.youtube.com"))
        assertEquals("twitch://home", appLink("twitch://home"))
    }

    @Test
    fun `codes that are not six hex digits are refused before hashing`() {
        val key = okhttp3.tls.HeldCertificate.Builder().rsa2048().build().keyPair.public
        assertNull(PairingSecret.compute(key, key, "12345"))
        assertNull(PairingSecret.compute(key, key, "12345G"))
    }

    private fun assertCounters(ime: Int, field: Int, counters: ImeCounters) {
        val edit = ProtoMessage.parse(counters.frames(RemoteCommand.EditText("", "a")).single()).message(Remote.IME_BATCH_EDIT)!!
        assertEquals(ime to field, edit.int(1) to edit.int(2))
    }
}
