package app.remotey.tvsim.googletv

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** Protocol buffer encoding as the TV writes it: tag, then a varint or a length and bytes. */
internal class Fields {
    private val out = ByteArrayOutputStream()

    fun int(field: Int, value: Long) {
        varint(out, (field.toLong() shl 3) or 0L)
        varint(out, value)
    }

    fun bytes(field: Int, value: ByteArray) {
        varint(out, (field.toLong() shl 3) or 2L)
        varint(out, value.size.toLong())
        out.write(value)
    }

    fun text(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun nested(field: Int, build: Fields.() -> Unit) = bytes(field, encode(build))

    fun toBytes(): ByteArray = out.toByteArray()

    companion object {
        fun encode(build: Fields.() -> Unit): ByteArray = Fields().apply(build).toBytes()
    }
}

/** Thrown for bytes a protobuf parser would reject. */
internal class MalformedException(message: String) : Exception(message)

/** A parsed message. Repeated fields keep every value; singular reads take the last, as protobuf does. */
internal class Decoded(private val values: Map<Int, List<Any>>) {
    fun has(field: Int) = field in values

    fun int(field: Int): Long? = values[field]?.last()?.let { it as? Long ?: throw MalformedException("Field $field is not a number") }

    fun bytes(field: Int): ByteArray? = values[field]?.last()?.let { it as? ByteArray ?: throw MalformedException("Field $field is not bytes") }

    fun text(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)

    fun nested(field: Int): Decoded? = bytes(field)?.let(::decode)

    fun allNested(field: Int): List<Decoded> =
        values[field].orEmpty().map { decode(it as? ByteArray ?: throw MalformedException("Field $field is not a message")) }

    companion object {
        fun decode(bytes: ByteArray): Decoded {
            val values = mutableMapOf<Int, MutableList<Any>>()
            val input = bytes.inputStream()
            try {
                while (input.available() > 0) {
                    val key = varint(input)
                    val field = (key ushr 3).toInt()
                    if (field == 0) throw MalformedException("Field number 0")
                    val value: Any = when ((key and 7).toInt()) {
                        0 -> varint(input)
                        1 -> exactly(input, 8)
                        2 -> {
                            val length = varint(input)
                            if (length > input.available()) throw MalformedException("Field overruns message")
                            exactly(input, length.toInt())
                        }
                        5 -> exactly(input, 4)
                        else -> throw MalformedException("Wire type ${key and 7}")
                    }
                    values.getOrPut(field) { mutableListOf() } += value
                }
            } catch (_: EOFException) {
                throw MalformedException("Truncated")
            }
            return Decoded(values)
        }
    }
}

/** Reads one varint-length-prefixed message, or null when the peer closed between messages. */
internal fun InputStream.readMessage(): ByteArray? {
    val first = read()
    if (first < 0) return null
    val length = varint(this, first)
    if (length > MAX_MESSAGE) throw MalformedException("Message of $length bytes")
    return exactly(this, length.toInt())
}

internal fun OutputStream.writeMessage(message: ByteArray) {
    varint(this, message.size.toLong())
    write(message)
    flush()
}

private const val MAX_MESSAGE = 1L shl 20

private fun varint(out: OutputStream, value: Long) {
    var v = value
    do {
        val low = (v and 0x7F).toInt()
        v = v ushr 7
        out.write(if (v != 0L) low or 0x80 else low)
    } while (v != 0L)
}

private fun varint(input: InputStream, first: Int = input.read()): Long {
    var result = 0L
    var byte = first
    for (shift in 0 until 64 step 7) {
        if (byte < 0) throw EOFException()
        result = result or ((byte and 0x7F).toLong() shl shift)
        if (byte and 0x80 == 0) return result
        byte = input.read()
    }
    throw MalformedException("Varint too long")
}

private fun exactly(input: InputStream, count: Int): ByteArray = ByteArray(count).also { DataInputStream(input).readFully(it) }
