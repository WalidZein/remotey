package app.remotey.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Talks to one TV for as long as its remote is on screen.
 *
 * Rules every driver follows:
 * - **Never throw.** Report problems through [state] or a failed [Result]. The exception is
 *   `CancellationException`, which must always be rethrown.
 * - **Never block the caller.** Move I/O to `Dispatchers.IO`. The app calls drivers on one
 *   background thread at a time (see [BackgroundDriver]), and a blocked call holds up the next key.
 * - **[state] is the single source of truth.** A connection that drops on its own must move to
 *   [ConnectionState.Failed] with [FailureReason.ConnectionLost]; the app decides when to
 *   reconnect by calling [connect] again.
 * - **Keys stay in order.** Two [send] calls reach the TV in the order they were made.
 */
interface RemoteDriver {

    val state: StateFlow<ConnectionState>

    /** The text box the TV's keyboard is editing, on TVs that say so. Each box is a new object. */
    val textBox: StateFlow<TextBox?> get() = NO_TEXT_BOX

    /**
     * Connects, or reconnects after a failure. Returns once [state] has settled on
     * [ConnectionState.Connected], [ConnectionState.Failed], or a
     * [PairingChallenge.EnterCode] that needs the user to type something.
     */
    suspend fun connect(intent: ConnectIntent = ConnectIntent.Open)

    /**
     * Answers a [PairingChallenge.EnterCode]. A wrong code returns to
     * [ConnectionState.Pairing] with `wrongCode = true`, showing a fresh code when the TV needs one.
     */
    suspend fun submitPairingCode(code: String) = Unit

    /** Closes the connection and frees everything. Safe to call more than once. */
    suspend fun disconnect()

    suspend fun send(command: RemoteCommand): Result<Unit>

    /** Apps installed on the TV. Only called when [Capabilities.installedApps] is true. */
    suspend fun installedApps(): Result<List<TvApp>> = Result.success(emptyList())

    /** Raw image bytes of an app's icon fetched from the TV, or null when it has none. */
    suspend fun appIcon(app: TvApp): ByteArray? = null
}

private val NO_TEXT_BOX = MutableStateFlow<TextBox?>(null)

/** @param text what the box holds; drivers keep it up to date. */
class TextBox(@Volatile var text: String)

sealed interface ConnectionState {
    data object Idle : ConnectionState

    data object Connecting : ConnectionState

    data class Pairing(val challenge: PairingChallenge) : ConnectionState

    data class Connected(val capabilities: Capabilities) : ConnectionState

    data class Failed(val reason: FailureReason) : ConnectionState
}

sealed interface PairingChallenge {

    /** The TV is showing a code the user has to type on the phone. */
    data class EnterCode(
        val length: Int,
        val alphabet: CodeAlphabet = CodeAlphabet.Digits,
        val wrongCode: Boolean = false,
    ) : PairingChallenge

    /** The TV is asking "Allow this device?"; the user answers with the TV's own remote. */
    data object ApproveOnTv : PairingChallenge
}

enum class CodeAlphabet { Digits, Hexadecimal }

/** What a connection is for, which decides how far a driver may go to rouse the TV. */
enum class ConnectIntent {
    /** The user opened the remote. A dozing streaming stick may be roused; a TV that is off stays off. */
    Open,

    /** The connection dropped. The TV may just have been switched off, so nothing may wake it. */
    Reconnect,

    /** The user asked to turn the TV on. */
    TurnOn,
}

/** Why a connection failed. The UI turns these into words and next steps. */
enum class FailureReason {
    /** Nothing answered: the TV is off, asleep, or on another network. */
    Unreachable,

    /** It was working, then the TV went away. */
    ConnectionLost,

    /** The TV says it is off, or was just switched off. Only the user turns it back on. */
    TurnedOff,

    /**
     * A device with another certificate answers where the paired TV was: the TV was reset, or
     * something is posing as it. Only the user can tell, so never pair again without asking.
     */
    IdentityChanged,

    /** The user pressed "Deny" on the TV. */
    PairingRejected,

    /** Nobody answered the TV's prompt in time. */
    PairingTimedOut,

    /** The TV answered but has phone remotes switched off in its settings. */
    RemoteControlDisabled,

    /** The TV answered but does not speak a protocol we support, e.g. it is too old. */
    Unsupported,
}

/** What this particular TV can do, learned while connecting. */
data class Capabilities(
    val textInput: Boolean = false,
    val installedApps: Boolean = false,
    /** Keys in the brand's layout that this model does not have, e.g. volume on a streaming stick. */
    val missingKeys: Set<RemoteKey> = emptySet(),
)

/** An app on the TV. [iconRef] is private to the driver that produced it. */
data class TvApp(val id: String, val name: String, val iconRef: String? = null)
