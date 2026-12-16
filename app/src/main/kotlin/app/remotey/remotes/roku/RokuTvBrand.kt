package app.remotey.remotes.roku

import app.remotey.R
import app.remotey.core.KeyGroup
import app.remotey.core.RemoteKey.Back
import app.remotey.core.RemoteKey.ChannelDown
import app.remotey.core.RemoteKey.ChannelUp
import app.remotey.core.RemoteKey.FastForward
import app.remotey.core.RemoteKey.Home
import app.remotey.core.RemoteKey.InputHdmi1
import app.remotey.core.RemoteKey.InputHdmi2
import app.remotey.core.RemoteKey.InputHdmi3
import app.remotey.core.RemoteKey.InputHdmi4
import app.remotey.core.RemoteKey.InputTuner
import app.remotey.core.RemoteKey.Options
import app.remotey.core.RemoteKey.PlayPause
import app.remotey.core.RemoteKey.Replay
import app.remotey.core.RemoteKey.Rewind
import app.remotey.core.RemoteKey.Search
import app.remotey.core.RemoteLayout
import app.remotey.core.TvApp
import app.remotey.core.TvBrand

/** Roku TVs and players, controlled through the External Control Protocol (ECP). */
val RokuTv = TvBrand(
    id = "roku",
    displayName = "Roku",
    accent = 0xFF7D4CF0,
    beta = false,
    canWake = true,
    layout = RemoteLayout(
        navigation = listOf(Back, Home, Options),
        keypad = listOf(Replay, Search),
        channels = false,
        playback = listOf(Rewind, PlayPause, FastForward),
        more = listOf(
            KeyGroup(R.string.keys_inputs, listOf(InputHdmi1, InputHdmi2, InputHdmi3, InputHdmi4, InputTuner)),
            KeyGroup(R.string.keys_channels, listOf(ChannelUp, ChannelDown)),
        ),
    ),
    popularApps = listOf(
        TvApp("12", "Netflix"),
        TvApp("837", "YouTube"),
        TvApp("291097", "Disney+"),
        TvApp("13", "Prime Video"),
        TvApp("2285", "Hulu"),
        TvApp("61322", "HBO Max"),
        TvApp("551012", "Apple TV"),
        TvApp("22297", "Spotify"),
    ),
    troubleshooting = listOf(R.string.roku_help_1, R.string.roku_help_2, R.string.roku_help_3),
    discovery = { tools -> RokuDiscovery(tools) },
    driver = { address, _ -> RokuDriver(address) },
)
