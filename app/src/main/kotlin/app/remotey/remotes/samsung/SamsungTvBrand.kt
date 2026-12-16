package app.remotey.remotes.samsung

import app.remotey.R
import app.remotey.core.KeyGroup
import app.remotey.core.RemoteKey.Back
import app.remotey.core.RemoteKey.Exit
import app.remotey.core.RemoteKey.FastForward
import app.remotey.core.RemoteKey.Guide
import app.remotey.core.RemoteKey.Home
import app.remotey.core.RemoteKey.Info
import app.remotey.core.RemoteKey.Input
import app.remotey.core.RemoteKey.Menu
import app.remotey.core.RemoteKey.PlayPause
import app.remotey.core.RemoteKey.Rewind
import app.remotey.core.RemoteKey.Stop
import app.remotey.core.RemoteLayout
import app.remotey.core.TvApp
import app.remotey.core.TvBrand

/** Samsung smart TVs from 2016 onwards (Tizen), controlled over a local WebSocket. */
val SamsungTv = TvBrand(
    id = "samsung",
    displayName = "Samsung",
    accent = 0xFF4F8CFF,
    beta = true,
    canWake = true,
    layout = RemoteLayout(
        navigation = listOf(Back, Home, Menu),
        keypad = listOf(Input, Guide, Info, Exit),
        channels = true,
        playback = listOf(Rewind, PlayPause, FastForward, Stop),
        more = listOf(
            KeyGroup(R.string.keys_numbers, KeyGroup.DIGITS),
            KeyGroup(R.string.keys_colors, KeyGroup.COLORS),
        ),
    ),
    // Store ids from 2019 on; the driver falls back to the older Netflix and Prime Video ids.
    popularApps = listOf(
        TvApp("3201907018807", "Netflix"),
        TvApp("111299001912", "YouTube"),
        TvApp("3201910019365", "Prime Video"),
        TvApp("3201901017640", "Disney+"),
        TvApp("3201606009684", "Spotify"),
    ),
    troubleshooting = listOf(R.string.samsung_help_1, R.string.samsung_help_3),
    deniedHelp = listOf(R.string.samsung_denied_1, R.string.samsung_denied_2, R.string.samsung_denied_3),
    discovery = { tools -> SamsungDiscovery(tools) },
    driver = { address, credentials -> SamsungDriver(address, credentials) },
)
