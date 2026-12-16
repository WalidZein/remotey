package app.remotey.remotes.googletv

import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey

/** Android `KeyEvent` codes, which the TV injects as if its own remote sent them. */
internal object AndroidKeys {
    const val DEL = 67

    fun code(key: RemoteKey): Int? = when (key) {
        RemoteKey.Power -> 26 // POWER toggles; the TV keeps the remote service up in standby.
        RemoteKey.Up -> 19
        RemoteKey.Down -> 20
        RemoteKey.Left -> 21
        RemoteKey.Right -> 22
        RemoteKey.Select -> 23
        RemoteKey.Back -> 4
        RemoteKey.Home -> 3
        RemoteKey.Menu -> 82
        RemoteKey.Info -> 165
        RemoteKey.Guide -> 172
        RemoteKey.Search -> 84
        RemoteKey.Settings -> 176
        RemoteKey.Input -> 178
        RemoteKey.InputHdmi1 -> 243
        RemoteKey.InputHdmi2 -> 244
        RemoteKey.InputHdmi3 -> 245
        RemoteKey.InputHdmi4 -> 246
        RemoteKey.InputTuner -> 170 // KEYCODE_TV: back to live TV.
        RemoteKey.Replay -> 273 // KEYCODE_MEDIA_SKIP_BACKWARD
        RemoteKey.Rewind -> 89
        RemoteKey.PlayPause -> 85
        RemoteKey.FastForward -> 90
        RemoteKey.Previous -> 88
        RemoteKey.Next -> 87
        RemoteKey.Stop -> 86
        RemoteKey.VolumeUp -> 24
        RemoteKey.VolumeDown -> 25
        RemoteKey.Mute -> 164 // VOLUME_MUTE; plain MUTE silences the microphone.
        RemoteKey.ChannelUp -> 166
        RemoteKey.ChannelDown -> 167
        RemoteKey.Digit0 -> 7
        RemoteKey.Digit1 -> 8
        RemoteKey.Digit2 -> 9
        RemoteKey.Digit3 -> 10
        RemoteKey.Digit4 -> 11
        RemoteKey.Digit5 -> 12
        RemoteKey.Digit6 -> 13
        RemoteKey.Digit7 -> 14
        RemoteKey.Digit8 -> 15
        RemoteKey.Digit9 -> 16
        RemoteKey.Red -> 183
        RemoteKey.Green -> 184
        RemoteKey.Yellow -> 185
        RemoteKey.Blue -> 186
        RemoteKey.Backspace -> DEL
        RemoteKey.Enter -> 66
        RemoteKey.Exit, RemoteKey.Options -> null
    }
}

/**
 * Package names have no scheme, so they go through the Play Store's launcher link, as Home
 * Assistant does; links like `https://www.youtube.com` open the app that claims them.
 */
internal fun appLink(appId: String): String =
    if (SCHEME.containsMatchIn(appId)) appId else "market://launch?id=$appId"

private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

/**
 * The counters a text edit must carry, or the TV silently drops it.
 *
 * The TV announces a focused field in `remote_ime_key_inject` (keyboard counter and field
 * counter) and bumps the field counter in every `remote_ime_show_request` echo. Some TVs also send
 * `remote_ime_batch_edit` with other numbers; those only count when the key inject had none
 * (androidtvremote2 issue #51, confirmed on Sony, Sharp and Chromecast).
 */
internal class ImeCounters {
    private var ime = 0
    private var field = 0
    private var imeFromField = false
    private var fieldFromField = false

    /** Taken as they come, zeros included, so another app's numbers never linger. */
    @Synchronized
    fun onKeyInject(imeCounter: Int, fieldCounter: Int) {
        ime = imeCounter
        field = fieldCounter
        imeFromField = imeCounter != 0
        fieldFromField = fieldCounter != 0
    }

    @Synchronized
    fun onShowRequest(fieldCounter: Int) {
        field = fieldCounter
        fieldFromField = true
    }

    @Synchronized
    fun onBatchEdit(imeCounter: Int, fieldCounter: Int) {
        if (!imeFromField) ime = imeCounter
        if (!fieldFromField) field = fieldCounter
    }

    /**
     * What to send so the focused field follows the phone.
     *
     * Edits are committed at the TV's cursor on most fields (the Google TV search box, the Play
     * Store), but replace the whole field on a few (Spotify): androidtvremote2 issue #32. The
     * protocol has no "replace everything" edit, so only the difference is sent: new text as an
     * edit, removed text as Delete key presses, which need no counters. When nothing is focused
     * the TV drops edits silently, and YouTube's search box takes them without announcing a field,
     * so they are always sent rather than guessed away.
     */
    @Synchronized
    fun frames(edit: RemoteCommand.EditText): List<ByteArray> = buildList {
        repeat(edit.deletions) { add(Remote.key(AndroidKeys.DEL)) }
        if (edit.additions.isNotEmpty()) add(Remote.insertText(ime, field, edit.additions))
    }
}
