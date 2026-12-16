package app.remotey.remotes.googletv

import app.remotey.R
import app.remotey.core.KeyGroup
import app.remotey.core.RemoteKey.Back
import app.remotey.core.RemoteKey.FastForward
import app.remotey.core.RemoteKey.Guide
import app.remotey.core.RemoteKey.Home
import app.remotey.core.RemoteKey.Info
import app.remotey.core.RemoteKey.Input
import app.remotey.core.RemoteKey.InputHdmi1
import app.remotey.core.RemoteKey.InputHdmi2
import app.remotey.core.RemoteKey.InputHdmi3
import app.remotey.core.RemoteKey.InputHdmi4
import app.remotey.core.RemoteKey.InputTuner
import app.remotey.core.RemoteKey.Menu
import app.remotey.core.RemoteKey.Next
import app.remotey.core.RemoteKey.PlayPause
import app.remotey.core.RemoteKey.Previous
import app.remotey.core.RemoteKey.Rewind
import app.remotey.core.RemoteKey.Search
import app.remotey.core.RemoteKey.Settings
import app.remotey.core.RemoteLayout
import app.remotey.core.TvApp
import app.remotey.core.TvBrand

/**
 * TVs and boxes running Google TV or Android TV, controlled through the Android TV Remote v2
 * protocol.
 *
 * Apps open through links the app claims on the TV, the way Home Assistant does it. Package names
 * would go through `market://launch?id=`, which a Play Store change broke for many apps.
 */
val GoogleTv = TvBrand(
    id = "googletv",
    displayName = "Google TV",
    accent = 0xFF5B9DFF,
    beta = true,
    // The remote service stays reachable in standby, so Power works as a toggle without waking.
    canWake = false,
    layout = RemoteLayout(
        // Google's own remotes have no Menu key; it lives in "more" for apps that still use it.
        navigation = listOf(Back, Home),
        keypad = listOf(Search, Input, Settings, Guide),
        channels = true,
        playback = listOf(Previous, Rewind, PlayPause, FastForward, Next),
        more = listOf(
            KeyGroup(R.string.keys_inputs, listOf(InputHdmi1, InputHdmi2, InputHdmi3, InputHdmi4, InputTuner)),
            KeyGroup(R.string.keys_numbers, KeyGroup.DIGITS),
            KeyGroup(R.string.keys_colors, KeyGroup.COLORS),
            KeyGroup(R.string.keys_other, listOf(Menu, Info)),
        ),
    ),
    popularApps = listOf(
        TvApp("netflix://", "Netflix"),
        TvApp("https://www.youtube.com", "YouTube"),
        TvApp("https://app.primevideo.com", "Prime Video"),
        TvApp("https://www.disneyplus.com", "Disney+"),
        TvApp("spotify://", "Spotify"),
        TvApp("plex://", "Plex"),
        TvApp("twitch://home", "Twitch"),
    ),
    troubleshooting = listOf(R.string.googletv_help_1, R.string.googletv_help_2, R.string.googletv_help_3),
    discovery = { tools -> GoogleTvDiscovery(tools) },
    driver = { address, credentials -> GoogleTvDriver(address, credentials) },
)
