package app.remotey.remotes.roku

import app.remotey.net.await
import app.remotey.net.cappedBytes
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The port every Roku serves the External Control Protocol (ECP) on. */
internal const val ECP_PORT = 8060

/** What came of one ECP request. */
internal sealed interface EcpReply {
    class Answered(val code: Int, val body: ByteArray) : EcpReply {
        val ok: Boolean get() = code in 200..299

        /** How a Roku says its owner has not allowed this: 403 when limited, 401 when off. */
        val refused: Boolean get() = code == 401 || code == 403

        val text: String get() = body.decodeToString()
    }

    /** @param mayHaveArrived false only when the request certainly never left the phone. */
    class Silent(val mayHaveArrived: Boolean) : EcpReply
}

/**
 * The HTTP side of ECP for one Roku. The connection is kept open between requests, and each
 * request is tried a second time only when that cannot make the TV act twice.
 */
internal class RokuEcp private constructor(private val root: HttpUrl, client: OkHttpClient) {

    private val pool = ConnectionPool(MAX_IDLE, IDLE_SECONDS, TimeUnit.SECONDS)

    private val http = client.newBuilder()
        .connectionPool(pool)
        // OkHttp's own retry can repeat a POST that already reached the TV.
        .retryOnConnectionFailure(false)
        // Network interceptors run only once there is a connection to write to.
        .addNetworkInterceptor { chain ->
            chain.request().tag(Delivery::class.java)?.started = true
            chain.proceed(chain.request())
        }
        .build()

    /** Reading changes nothing on the TV, so any silence is worth a second try. */
    suspend fun get(path: String): EcpReply = twiceIf({ true }) { request(path) }

    /** A command is only repeated when the first attempt never got as far as the TV. */
    suspend fun post(path: String): EcpReply = twiceIf({ !it.mayHaveArrived }) {
        request(path).post(ByteArray(0).toRequestBody())
    }

    suspend fun deviceInfo(): EcpReply = get("query/device-info")

    fun close() = pool.evictAll()

    private fun request(path: String): Request.Builder =
        Request.Builder().url(root.newBuilder().addEncodedPathSegments(path).build())

    private suspend fun twiceIf(
        safe: (EcpReply.Silent) -> Boolean,
        request: () -> Request.Builder,
    ): EcpReply {
        val first = exchange(request())
        if (first !is EcpReply.Silent || !safe(first)) return first
        currentCoroutineContext().ensureActive()
        return exchange(request())
    }

    private suspend fun exchange(request: Request.Builder): EcpReply {
        val delivery = Delivery()
        return try {
            http.newCall(request.tag(Delivery::class.java, delivery).build()).await().use { response ->
                val body = runInterruptible(Dispatchers.IO) { response.cappedBytes() }
                EcpReply.Answered(response.code, body)
            }
        } catch (_: IOException) {
            EcpReply.Silent(delivery.started)
        }
    }

    private class Delivery {
        @Volatile
        var started = false
    }

    companion object {
        private const val MAX_IDLE = 2

        /** Short, so a key is never written into a connection the TV has had time to drop. */
        private const val IDLE_SECONDS = 5L

        /** Null when [host] cannot be part of an address at all. */
        fun create(host: String, port: Int, client: OkHttpClient): RokuEcp? = try {
            RokuEcp(HttpUrl.Builder().scheme("http").host(host).port(port).build(), client)
        } catch (_: IllegalArgumentException) {
            null
        }

        /**
         * Percent-encodes every UTF-8 byte that is not plainly safe, so `+`, `/`, `?` or a
         * letter with an accent in a password reaches the TV as typed.
         */
        fun encode(text: String): String = buildString {
            text.encodeToByteArray().forEach { byte ->
                val char = byte.toInt().toChar()
                if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
                    append(char)
                } else {
                    append('%').append("%02X".format(byte))
                }
            }
        }
    }
}
