package app.remotey.remotes.googletv

import app.remotey.core.ConnectionState
import app.remotey.core.Credentials
import app.remotey.core.RemoteDriver
import app.remotey.core.TvAddress
import app.remotey.tvsim.googletv.FakeGoogleTv
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.fail

class MemoryCredentials : Credentials {
    val values = ConcurrentHashMap<String, String>()

    override suspend fun get(name: String): String? = values[name]

    override suspend fun set(name: String, value: String?) {
        if (value == null) values.remove(name) else values[name] = value
    }
}

/** A simulated TV on free loopback ports that pings ten times a second. */
fun fakeTv(): FakeGoogleTv = FakeGoogleTv("127.0.0.1", 0, 0, pingIntervalMs = 100).apply { start() }

internal fun FakeGoogleTv.settings(
    idleTimeoutMs: Int = 1_000,
    codeTimeoutMs: Int = 60_000,
) = GoogleTvSettings(
    remotePort = remotePort,
    pairingPort = pairingPort,
    connectTimeoutMs = 1_000,
    replyTimeoutMs = 2_000,
    refusalRetryMs = 50,
    idleTimeoutMs = idleTimeoutMs,
    codeTimeoutMs = codeTimeoutMs,
)

internal fun FakeGoogleTv.driver(credentials: Credentials, settings: GoogleTvSettings = settings()) =
    GoogleTvDriver(TvAddress("127.0.0.1"), credentials, settings)

suspend fun RemoteDriver.awaitState(predicate: (ConnectionState) -> Boolean): ConnectionState =
    withTimeout(5_000) { state.first(predicate) }

/** Polls [condition]; the simulator handles messages on its own threads. */
suspend fun eventually(condition: () -> Boolean) {
    repeat(300) {
        if (condition()) return
        delay(10)
    }
    fail("Condition not met in time")
}
