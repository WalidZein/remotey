package app.remotey.remotes.lg

import app.remotey.R
import app.remotey.core.KeyGroup
import app.remotey.core.RemoteKey.Back
import app.remotey.core.RemoteKey.Exit
import app.remotey.core.RemoteKey.FastForward
import app.remotey.core.RemoteKey.Guide
import app.remotey.core.RemoteKey.Home
import app.remotey.core.RemoteKey.Info
import app.remotey.core.RemoteKey.Input
import app.remotey.core.RemoteKey.PlayPause
import app.remotey.core.RemoteKey.Rewind
import app.remotey.core.RemoteKey.Settings
import app.remotey.core.RemoteKey.Stop
import app.remotey.core.RemoteLayout
import app.remotey.core.TvApp
import app.remotey.core.TvBrand

/** LG smart TVs running webOS, controlled over a local WebSocket (SSAP). */
val LgTv = TvBrand(
    id = "lg",
    displayName = "LG",
    accent = 0xFFF0527A,
    beta = true,
    canWake = true,
    layout = RemoteLayout(
        navigation = listOf(Back, Home, Settings),
        keypad = listOf(Input, Guide, Info, Exit),
        channels = true,
        playback = listOf(Rewind, PlayPause, FastForward, Stop),
        more = listOf(
            KeyGroup(R.string.keys_numbers, KeyGroup.DIGITS),
            KeyGroup(R.string.keys_colors, KeyGroup.COLORS),
        ),
    ),
    popularApps = listOf(
        TvApp("netflix", "Netflix"),
        TvApp("youtube.leanback.v4", "YouTube"),
        TvApp("amazon", "Prime Video"),
        TvApp("com.disney.disneyplus-prod", "Disney+"),
    ),
    troubleshooting = listOf(R.string.lg_help_1, R.string.lg_help_2, R.string.lg_help_3),
    discovery = { tools -> LgDiscovery(tools) },
    driver = { address, credentials -> LgDriver(address, credentials) },
)
