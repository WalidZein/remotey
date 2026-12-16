package app.remotey.remotes.googletv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.ProtocolException

/**
 * Just enough protocol buffers for the Android TV Remote messages. The schemas are small and
 * stable, so a generated library would add far more than it saves.
 */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long) {
        tag(field, WIRE_VARINT)
        writeVarint(out, value)
    }

    fun varint(field: Int, value: Int) = varint(field, value.toLong())

    fun bytes(field: Int, value: ByteArray) {
        tag(field, WIRE_LENGTH)
        writeVarint(out, value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, proto(build))

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wireType: Int) = writeVarint(out, (field.toLong() shl 3) or wireType.toLong())
}

internal fun proto(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()

/** A decoded message: every field number with its values in arrival order. */
internal class ProtoMessage private constructor(private val fields: Map<Int, List<Any>>) {

    fun has(field: Int): Boolean = field in fields

    fun long(field: Int): Long? = fields[field]?.lastOrNull() as? Long

    fun int(field: Int): Int? = long(field)?.toInt()

    fun bytes(field: Int): ByteArray? = fields[field]?.lastOrNull() as? ByteArray

    fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)

    fun message(field: Int): ProtoMessage? = bytes(field)?.let(::parse)

    companion object {
        /** @throws ProtocolException when [data] is not a well-formed message. */
        fun parse(data: ByteArray): ProtoMessage {
            val fields = mutableMapOf<Int, MutableList<Any>>()
            val input = data.inputStream()
            try {
                while (input.available() > 0) {
                    val tag = readVarint(input)
                    val field = (tag ushr 3).toInt()
                    if (field <= 0) throw ProtocolException("Bad field number")
                    val value: Any = when ((tag and 7).toInt()) {
                        WIRE_VARINT -> readVarint(input)
                        WIRE_LENGTH -> readExactly(input, readLength(input, input.available()))
                        WIRE_FIXED64 -> readExactly(input, 8)
                        WIRE_FIXED32 -> readExactly(input, 4)
                        else -> throw ProtocolException("Unsupported wire type")
                    }
                    fields.getOrPut(field) { mutableListOf() } += value
                }
            } catch (_: EOFException) {
                throw ProtocolException("Truncated message")
            }
            return ProtoMessage(fields)
        }
    }
}

/** Writes one message preceded by its length, the framing both ports use. */
internal fun OutputStream.writeFrame(message: ByteArray) {
    writeVarint(this, message.size.toLong())
    write(message)
}

/**
 * Reads one length-prefixed message.
 *
 * @throws EOFException when the TV closed the connection.
 * @throws ProtocolException when the length is impossible.
 */
internal fun InputStream.readFrame(): ByteArray {
    val first = read()
    if (first < 0) throw EOFException("Closed by the TV")
    val length = readVarint(this, first)
    if (length !in 0..MAX_FRAME_BYTES) throw ProtocolException("Message too large")
    return readExactly(this, length.toInt())
}

private const val WIRE_VARINT = 0
private const val WIRE_FIXED64 = 1
private const val WIRE_LENGTH = 2
private const val WIRE_FIXED32 = 5

/** Far above any message the TV sends; anything bigger means the stream is out of step. */
private const val MAX_FRAME_BYTES = 1L shl 20

private fun writeVarint(out: OutputStream, value: Long) {
    var rest = value
    while (rest and 0x7FL.inv() != 0L) {
        out.write(((rest and 0x7F) or 0x80).toInt())
        rest = rest ushr 7
    }
    out.write(rest.toInt())
}

private fun readVarint(input: InputStream, firstByte: Int = input.read()): Long {
    var result = 0L
    var shift = 0
    var byte = firstByte
    while (true) {
        if (byte < 0) throw EOFException("Truncated number")
        if (shift > 63) throw ProtocolException("Number too long")
        result = result or ((byte and 0x7F).toLong() shl shift)
        if (byte and 0x80 == 0) return result
        shift += 7
        byte = input.read()
    }
}

private fun readLength(input: InputStream, limit: Int): Int {
    val length = readVarint(input)
    if (length !in 0..limit.toLong()) throw ProtocolException("Field longer than its message")
    return length.toInt()
}

private fun readExactly(input: InputStream, count: Int): ByteArray {
    val bytes = ByteArray(count)
    var read = 0
    while (read < count) {
        val n = input.read(bytes, read, count - read)
        if (n < 0) throw EOFException("Truncated message")
        read += n
    }
    return bytes
}
