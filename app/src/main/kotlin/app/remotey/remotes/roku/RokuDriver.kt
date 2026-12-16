package app.remotey.remotes.roku

import app.remotey.core.Capabilities
import app.remotey.core.ConnectIntent
import app.remotey.core.ConnectionState
import app.remotey.core.FailureReason
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteDriver
import app.remotey.core.RemoteKey
import app.remotey.core.TvAddress
import app.remotey.core.TvApp
import app.remotey.net.LanHttp
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

private val SWITCH_ON_POLL = 500.milliseconds

/**
 * A Roku TV or player over ECP. There is no pairing and no lasting session, so "connected" means
 * the Roku keeps answering and allows key presses.
 *
 * @param checkEvery how often to ask whether the Roku is still there.
 * @param typingGap pause between the characters of pasted text; Roku's on-screen keyboard can
 *   lose characters that arrive faster than it redraws.
 * @param switchOnTimeout how long a TV in standby gets to switch its screen on.
 */
class RokuDriver(
    private val address: TvAddress,
    private val port: Int = ECP_PORT,
    private val http: OkHttpClient = LanHttp.client,
    private val checkEvery: Duration = 4.seconds,
    private val typingGap: Duration = 30.milliseconds,
    private val switchOnTimeout: Duration = 10.seconds,
) : RemoteDriver {

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    /** Everything belonging to one connection, so that ending it ends all its requests. */
    private class Session(val ecp: RokuEcp) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun close() {
            scope.cancel()
            ecp.close()
        }
    }

    /** Guards [session] together with the state it explains. */
    private val guard = Any()

    @Volatile
    private var session: Session? = null

    private val keyOrder = Mutex()

    /** Keeps a screen full of app icons from crowding out key presses. */
    private val iconRequests = Semaphore(2)

    override suspend fun connect(intent: ConnectIntent) {
        val ecp = RokuEcp.create(address.host, port, http)
        val next = synchronized(guard) {
            session?.close()
            session = ecp?.let(::Session)
            mutableState.value =
                if (ecp == null) ConnectionState.Failed(FailureReason.Unreachable) else ConnectionState.Connecting
            session
        } ?: return
        val outcome = try {
            next.perform { open(next.ecp, intent) } ?: return
        } catch (e: CancellationException) {
            end(next, ConnectionState.Idle)
            throw e
        }
        if (outcome !is ConnectionState.Connected) {
            end(next, outcome)
            return
        }
        synchronized(guard) {
            if (session !== next) return
            mutableState.value = outcome
            next.scope.launch { watch(next) }
        }
    }

    override suspend fun disconnect() {
        synchronized(guard) {
            session?.close()
            session = null
            mutableState.value = ConnectionState.Idle
        }
    }

    // The lock is taken before anything else suspends, so keys queue in the order they were sent.
    override suspend fun send(command: RemoteCommand): Result<Unit> = keyOrder.withLock {
        val current = connected() ?: return@withLock notConnected()
        current.perform {
            when (command) {
                is RemoteCommand.Press -> press(current, command.key)
                is RemoteCommand.LaunchApp -> post(current, "launch/${RokuEcp.encode(command.appId)}")
                is RemoteCommand.EditText -> type(current, command)
            }
        } ?: notConnected()
    }

    override suspend fun installedApps(): Result<List<TvApp>> {
        val current = connected() ?: return notConnected()
        return current.perform {
            val reply = current.ecp.get("query/apps")
            if (reply is EcpReply.Answered && reply.ok) {
                Result.success(parseRokuApps(reply.text))
            } else {
                Result.failure(IOException("The Roku did not list its apps"))
            }
        } ?: notConnected()
    }

    override suspend fun appIcon(app: TvApp): ByteArray? {
        val current = connected() ?: return null
        return iconRequests.withPermit {
            current.perform {
                val reply = current.ecp.get("query/icon/${RokuEcp.encode(app.id)}")
                (reply as? EcpReply.Answered)?.takeIf { it.ok }?.body?.takeIf { it.isNotEmpty() }
            }
        }
    }

    private fun connected(): Session? = session?.takeIf { state.value is ConnectionState.Connected }

    private fun <T> notConnected(): Result<T> = Result.failure(IOException("Not connected to the Roku"))

    /** Runs [block] as part of this session; null when disconnecting cut it short. */
    private suspend fun <T> Session.perform(block: suspend () -> T): T? {
        val work = scope.async { block() }
        return try {
            work.await()
        } catch (e: CancellationException) {
            work.cancel()
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun end(ended: Session, outcome: ConnectionState) {
        synchronized(guard) {
            if (session !== ended) return
            session = null
            mutableState.value = outcome
            ended.close()
        }
    }

    private fun fail(failed: Session, reason: FailureReason) = end(failed, ConnectionState.Failed(reason))

    private suspend fun open(ecp: RokuEcp, intent: ConnectIntent): ConnectionState {
        val reply = ecp.deviceInfo() as? EcpReply.Answered
            ?: return ConnectionState.Failed(FailureReason.Unreachable)
        if (reply.refused) return ConnectionState.Failed(FailureReason.RemoteControlDisabled)
        val info = RokuDeviceInfo.parse(reply.text)?.takeIf { reply.ok }
            ?: return ConnectionState.Failed(FailureReason.Unsupported)
        // Without the setting in device-info, a query that needs the same permission tells.
        val blocked = info.blocksControl
            ?: ((ecp.get("query/apps") as? EcpReply.Answered)?.refused == true)
        if (blocked) return ConnectionState.Failed(FailureReason.RemoteControlDisabled)
        // A Roku TV that is off goes on answering, with a dark screen and keys that do nothing.
        if (info.inStandby && (intent != ConnectIntent.TurnOn || !switchOn(ecp))) {
            return ConnectionState.Failed(FailureReason.TurnedOff)
        }
        return ConnectionState.Connected(
            Capabilities(textInput = true, installedApps = true, missingKeys = info.missingKeys),
        )
    }

    private suspend fun switchOn(ecp: RokuEcp): Boolean {
        ecp.post("keypress/PowerOn")
        return withTimeoutOrNull(switchOnTimeout) {
            while ((ecp.deviceInfo() as? EcpReply.Answered)?.let { RokuDeviceInfo.parse(it.text) }?.inStandby != false) {
                delay(SWITCH_ON_POLL)
            }
            true
        } ?: false
    }

    /** ECP has no connection to drop, so the only way to notice a TV leaving is to ask. */
    private suspend fun watch(watched: Session) {
        while (true) {
            delay(checkEvery)
            // One lost request is not a lost TV: a question is only unanswered after its retry.
            val reply = watched.ecp.deviceInfo()
            val info = (reply as? EcpReply.Answered)?.let { RokuDeviceInfo.parse(it.text) }
            when {
                reply !is EcpReply.Answered -> fail(watched, FailureReason.ConnectionLost)
                reply.refused || info?.blocksControl == true -> fail(watched, FailureReason.RemoteControlDisabled)
                info?.inStandby == true -> fail(watched, FailureReason.TurnedOff)
            }
        }
    }

    private suspend fun press(current: Session, key: RemoteKey): Result<Unit> {
        val name = (if (key == RemoteKey.Power) powerKey(current.ecp) else key.ecpName)
            ?: return Result.failure(UnsupportedOperationException("A Roku has no $key key"))
        return post(current, "keypress/$name")
    }

    /** Asks first, because the Roku's own remote may have switched it since the last look. */
    private suspend fun powerKey(ecp: RokuEcp): String {
        val reply = ecp.deviceInfo() as? EcpReply.Answered
        return when (reply?.let { RokuDeviceInfo.parse(it.text) }?.isOn) {
            true -> "PowerOff"
            false -> "PowerOn"
            null -> "Power"
        }
    }

    /**
     * Roku only takes single keystrokes. Typing stops at the first one that fails: text cut short
     * is easier to notice in a password than a character missing from the middle.
     */
    private suspend fun type(current: Session, edit: RemoteCommand.EditText): Result<Unit> {
        val removed = edit.previous.substring(
            edit.previous.offsetByCodePoints(edit.previous.length, -edit.deletions),
        )
        val strokes = List(removed.typedCharacters().size) { "Backspace" } +
            edit.additions.typedCharacters().map { "Lit_${RokuEcp.encode(it)}" }
        strokes.forEachIndexed { index, stroke ->
            if (index > 0) delay(typingGap)
            val result = post(current, "keypress/$stroke")
            if (result.isFailure) return result
        }
        return Result.success(Unit)
    }

    /** Whole characters, emoji included, without line breaks and other controls a key cannot type. */
    private fun String.typedCharacters(): List<String> {
        val characters = mutableListOf<String>()
        var index = 0
        while (index < length) {
            val codePoint = codePointAt(index)
            val next = index + Character.charCount(codePoint)
            if (!Character.isISOControl(codePoint)) characters += substring(index, next)
            index = next
        }
        return characters
    }

    private suspend fun post(current: Session, path: String): Result<Unit> {
        val reply = current.ecp.post(path)
        if (reply is EcpReply.Answered) {
            if (reply.ok) return Result.success(Unit)
            if (reply.refused) fail(current, FailureReason.RemoteControlDisabled)
            return Result.failure(IOException("The Roku answered HTTP ${reply.code}"))
        }
        // Not repeated, as it may have arrived. Only give up if the Roku no longer answers at all.
        if (current.ecp.deviceInfo() is EcpReply.Silent) fail(current, FailureReason.ConnectionLost)
        return Result.failure(IOException("The Roku did not answer"))
    }
}
