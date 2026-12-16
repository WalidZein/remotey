package app.remotey.net

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** The HTTP client for talking to TVs. Derive variants with `newBuilder()` to share its threads. */
object LanHttp {

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        // A TV never has a reason to send the phone somewhere else.
        .followRedirects(false)
        .followSslRedirects(false)
        // A proxy set for the Wi-Fi cannot reach the TV, and must not see what is sent to it.
        .proxy(Proxy.NO_PROXY)
        .build()
}

/** Runs the call without blocking a thread; cancelling the coroutine cancels the request. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, unclaimed, _ -> unclaimed.close() }
        }
    })
}

/** More than any TV's reply or app icon needs, and little enough to hold in memory. */
private const val MAX_BODY_BYTES = 2L * 1024 * 1024

/** The body, cut off at 2 MB so that no device on the network can fill the phone's memory. Blocks. */
fun Response.cappedBytes(): ByteArray = peekBody(MAX_BODY_BYTES).bytes()

/** Like [cappedBytes], as text. */
fun Response.cappedText(): String = peekBody(MAX_BODY_BYTES).string()

/** GETs [url] and returns the body, or null on any failure or non-2xx answer. */
suspend fun OkHttpClient.getOrNull(url: String): String? = try {
    newCall(Request.Builder().url(url).build()).await().use { response ->
        // Reading the body blocks, so it happens off the caller's thread.
        if (!response.isSuccessful) null else runInterruptible(Dispatchers.IO) {
            response.cappedText()
        }
    }
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null // Not a valid URL, e.g. a malformed LOCATION header.
}
