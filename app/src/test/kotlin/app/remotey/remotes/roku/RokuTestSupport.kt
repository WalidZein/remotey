package app.remotey.remotes.roku

import app.remotey.core.ConnectionState
import app.remotey.core.RemoteDriver
import app.remotey.core.TvAddress
import app.remotey.net.LanHttp
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient

const val LOOPBACK = "127.0.0.1"

fun testClient(timeoutMillis: Long = 1_000): OkHttpClient = LanHttp.client.newBuilder()
    .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
    .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
    .build()

/** Health checks are effectively off unless a test asks for them. */
fun testDriver(
    port: Int,
    host: String = LOOPBACK,
    checkEvery: Duration = 1.hours,
    client: OkHttpClient = testClient(),
) = RokuDriver(TvAddress(host), port, client, checkEvery, typingGap = Duration.ZERO)

suspend fun RemoteDriver.awaitState(matches: (ConnectionState) -> Boolean): ConnectionState =
    withTimeout(5.seconds) { state.first(matches) }

suspend fun eventually(condition: () -> Boolean) = withTimeout(5.seconds) {
    while (!condition()) delay(10)
}

/** Refuses the next [refusals] connection attempts, as a TV that is briefly off the network does. */
class FlakySocketFactory(private val refusals: AtomicInteger) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            if (refusals.getAndUpdate { maxOf(it - 1, 0) } > 0) throw ConnectException("Refused")
            super.connect(endpoint, timeout)
        }
    }

    override fun createSocket(host: String, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        createSocket(address, port)
}
