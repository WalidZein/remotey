package app.remotey.remotes.lg

import app.remotey.core.RemoteKey

/**
 * Button names for the pointer socket, as webOS spells them.
 *
 * [RemoteKey.Power], [RemoteKey.Input], [RemoteKey.PlayPause], [RemoteKey.Backspace] and
 * [RemoteKey.Enter] are not plain buttons; [LgDriver] handles them with requests instead.
 */
internal object LgKeys {

    val BUTTONS: Map<RemoteKey, String> = mapOf(
        RemoteKey.Up to "UP",
        RemoteKey.Down to "DOWN",
        RemoteKey.Left to "LEFT",
        RemoteKey.Right to "RIGHT",
        RemoteKey.Select to "ENTER",
        RemoteKey.Back to "BACK",
        RemoteKey.Exit to "EXIT",
        RemoteKey.Home to "HOME",
        // Opens the quick settings menu, which is what LG's own Settings button does.
        RemoteKey.Settings to "MENU",
        RemoteKey.Info to "INFO",
        RemoteKey.Guide to "GUIDE",
        RemoteKey.Rewind to "REWIND",
        RemoteKey.FastForward to "FASTFORWARD",
        RemoteKey.Stop to "STOP",
        RemoteKey.VolumeUp to "VOLUMEUP",
        RemoteKey.VolumeDown to "VOLUMEDOWN",
        RemoteKey.Mute to "MUTE",
        RemoteKey.ChannelUp to "CHANNELUP",
        RemoteKey.ChannelDown to "CHANNELDOWN",
        RemoteKey.Red to "RED",
        RemoteKey.Green to "GREEN",
        RemoteKey.Yellow to "YELLOW",
        RemoteKey.Blue to "BLUE",
        RemoteKey.Digit0 to "0",
        RemoteKey.Digit1 to "1",
        RemoteKey.Digit2 to "2",
        RemoteKey.Digit3 to "3",
        RemoteKey.Digit4 to "4",
        RemoteKey.Digit5 to "5",
        RemoteKey.Digit6 to "6",
        RemoteKey.Digit7 to "7",
        RemoteKey.Digit8 to "8",
        RemoteKey.Digit9 to "9",
    )

    private val SPECIAL = setOf(RemoteKey.Power, RemoteKey.Input, RemoteKey.PlayPause, RemoteKey.Backspace, RemoteKey.Enter)

    val SUPPORTED: Set<RemoteKey> = BUTTONS.keys + SPECIAL

    /** Apps that show the input list. Not every webOS version has both; LG's Connect SDK tries them in this order. */
    val INPUT_PICKERS = listOf("com.webos.app.inputpicker", "com.webos.app.inputmgr")
}
