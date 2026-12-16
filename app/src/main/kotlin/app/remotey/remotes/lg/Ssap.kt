package app.remotey.remotes.lg

import app.remotey.net.NoDelaySocketFactory
import app.remotey.net.PinningTrustManager
import app.remotey.net.trusting
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** A WebSocket to the TV. [closed] completes when it goes away for any reason, including [close]. */
internal open class WsLink : WebSocketListener() {

    private val opened = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()

    @Volatile
    private var socket: WebSocket? = null

    /** Suspends until the upgrade succeeds; throws [OpenFailure] otherwise. */
    suspend fun open(client: OkHttpClient, url: String) {
        val webSocket = client.newWebSocket(Request.Builder().url(url).build(), this)
        socket = webSocket
        try {
            opened.await()
        } catch (e: Throwable) {
            webSocket.cancel()
            throw e
        }
    }

    fun sendText(text: String): Boolean = socket?.send(text) ?: false

    /** Drops the connection at once. A polite close would keep the socket around waiting for the TV. */
    open fun close() {
        socket?.cancel()
        closed.complete(Unit)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        opened.complete(Unit)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.cancel()
        onGone()
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = onGone()

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        opened.completeExceptionally(OpenFailure(t, answered = response != null))
        onGone()
    }

    protected open fun onGone() {
        closed.complete(Unit)
    }
}

/** @param answered true when something answered on the port, so the TV is there but unusable. */
internal class OpenFailure(cause: Throwable, val answered: Boolean) : IOException(cause.message, cause)

/** The TV answered a request with an error, e.g. `401 insufficient permissions`. */
internal class SsapError(message: String) : IOException(message)

/** The main SSAP connection: JSON requests matched to their replies by `id`. */
internal class SsapSocket : WsLink() {

    private val ids = AtomicInteger()
    private val waiting = ConcurrentHashMap<String, SendChannel<JsonObject>>()

    override fun onMessage(webSocket: WebSocket, text: String) {
        // A malformed message must not take the connection down with it.
        val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val id = (message["id"] as? JsonPrimitive)?.contentOrNull ?: return
        waiting[id]?.trySend(message)
    }

    override fun onGone() {
        super.onGone()
        waiting.values.forEach { it.close(IOException("The TV closed the connection")) }
    }

    /**
     * Sends one message and returns every reply to it, in order, until the caller cancels the
     * channel. Registration and subscriptions get more than one reply.
     */
    fun exchange(type: String, uri: String?, payload: JsonObject): ReceiveChannel<JsonObject> {
        val id = "remotey_${ids.incrementAndGet()}"
        val replies = Channel<JsonObject>(Channel.UNLIMITED)
        waiting[id] = replies
        replies.invokeOnClose { waiting.remove(id) }
        val sent = !closed.isCompleted && sendText(message(id, type, uri, payload))
        if (!sent || closed.isCompleted) replies.close(IOException("Not connected to the TV"))
        return replies
    }

    /** Sends a request without waiting, for requests the TV may not live to answer. */
    fun fire(uri: String, payload: JsonObject = EMPTY): Boolean =
        sendText(message("remotey_${ids.incrementAndGet()}", "request", uri, payload))

    suspend fun request(uri: String, payload: JsonObject = EMPTY, timeoutMs: Long): JsonObject {
        val replies = exchange("request", uri, payload)
        try {
            val reply = withTimeoutOrNull(timeoutMs) { replies.receive() }
                ?: throw IOException("The TV did not answer $uri")
            return reply.payloadOrThrow()
        } finally {
            replies.cancel()
        }
    }

    private fun message(id: String, type: String, uri: String?, payload: JsonObject) = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("type", JsonPrimitive(type))
        if (uri != null) put("uri", JsonPrimitive(uri))
        put("payload", payload)
    }.toString()

    companion object {
        val EMPTY = JsonObject(emptyMap())
    }
}

internal val JsonObject.type: String? get() = (this["type"] as? JsonPrimitive)?.contentOrNull

internal val JsonObject.payload: JsonObject get() = this["payload"] as? JsonObject ?: SsapSocket.EMPTY

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

/** The reply's payload, or [SsapError] for an `error` reply or `returnValue: false`. */
internal fun JsonObject.payloadOrThrow(): JsonObject {
    if (type == "error") throw SsapError(string("error") ?: "error")
    val payload = payload
    if (payload["returnValue"]?.jsonPrimitive?.booleanOrNull == false) {
        throw SsapError(payload.string("errorText") ?: "request failed")
    }
    return payload
}

/** The pointer socket: remote buttons as `type:button` text frames. */
internal class PointerSocket : WsLink() {
    fun button(name: String): Boolean = sendText("type:button\nname:$name\n\n")
}

/** A client for this TV: pinned TLS, keys sent without Nagle delay, and pings to notice a dead TV. */
internal fun OkHttpClient.forTv(trust: PinningTrustManager, timing: LgTiming): OkHttpClient = newBuilder()
    .socketFactory(NoDelaySocketFactory)
    .connectTimeout(timing.connectMs, TimeUnit.MILLISECONDS)
    // Only bounds the upgrade: OkHttp lifts it once the WebSocket is open.
    .readTimeout(timing.connectMs, TimeUnit.MILLISECONDS)
    .pingInterval(timing.pingMs, TimeUnit.MILLISECONDS)
    .build()
    .trusting(trust)
