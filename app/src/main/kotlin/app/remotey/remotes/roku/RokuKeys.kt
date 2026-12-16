package app.remotey.remotes.roku

import app.remotey.core.RemoteKey

/**
 * The ECP name of a key, or null when a Roku has no such key.
 *
 * [RemoteKey.Power] is absent because which of `PowerOn` and `PowerOff` it means depends on the TV.
 */
internal val RemoteKey.ecpName: String?
    get() = when (this) {
        RemoteKey.Up -> "Up"
        RemoteKey.Down -> "Down"
        RemoteKey.Left -> "Left"
        RemoteKey.Right -> "Right"
        RemoteKey.Select -> "Select"
        RemoteKey.Back -> "Back"
        RemoteKey.Home -> "Home"
        // The ✱ button on a Roku remote is called Info in ECP.
        RemoteKey.Options, RemoteKey.Info -> "Info"
        RemoteKey.Replay -> "InstantReplay"
        RemoteKey.Search -> "Search"
        RemoteKey.Rewind -> "Rev"
        RemoteKey.PlayPause -> "Play"
        RemoteKey.FastForward -> "Fwd"
        RemoteKey.VolumeUp -> "VolumeUp"
        RemoteKey.VolumeDown -> "VolumeDown"
        RemoteKey.Mute -> "VolumeMute"
        RemoteKey.ChannelUp -> "ChannelUp"
        RemoteKey.ChannelDown -> "ChannelDown"
        RemoteKey.InputHdmi1 -> "InputHDMI1"
        RemoteKey.InputHdmi2 -> "InputHDMI2"
        RemoteKey.InputHdmi3 -> "InputHDMI3"
        RemoteKey.InputHdmi4 -> "InputHDMI4"
        RemoteKey.InputTuner -> "InputTuner"
        RemoteKey.Backspace -> "Backspace"
        RemoteKey.Enter -> "Enter"
        RemoteKey.Power,
        RemoteKey.Menu, RemoteKey.Exit, RemoteKey.Guide, RemoteKey.Settings, RemoteKey.Input,
        RemoteKey.Previous, RemoteKey.Next, RemoteKey.Stop,
        RemoteKey.Digit0, RemoteKey.Digit1, RemoteKey.Digit2, RemoteKey.Digit3, RemoteKey.Digit4,
        RemoteKey.Digit5, RemoteKey.Digit6, RemoteKey.Digit7, RemoteKey.Digit8, RemoteKey.Digit9,
        RemoteKey.Red, RemoteKey.Green, RemoteKey.Yellow, RemoteKey.Blue,
        -> null
    }
