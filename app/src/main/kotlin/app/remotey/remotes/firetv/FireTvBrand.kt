package app.remotey.remotes.firetv

import app.remotey.R
import app.remotey.core.RemoteKey.Back
import app.remotey.core.RemoteKey.FastForward
import app.remotey.core.RemoteKey.Home
import app.remotey.core.RemoteKey.Menu
import app.remotey.core.RemoteKey.PlayPause
import app.remotey.core.RemoteKey.Rewind
import app.remotey.core.RemoteKey.Settings
import app.remotey.core.RemoteLayout
import app.remotey.core.TvApp
import app.remotey.core.TvBrand

/**
 * Amazon Fire TV sticks, cubes and TVs, paired once with the PIN shown on screen. There is no
 * channel or number key in Fire TV's phone API; sticks that cannot change the TV's volume say so
 * when connecting, and the driver reports those keys as missing.
 */
val FireTv = TvBrand(
    id = "firetv",
    displayName = "Fire TV",
    accent = 0xFFFF8A3D,
    beta = false,
    canWake = true,
    layout = RemoteLayout(
        navigation = listOf(Back, Home, Menu),
        keypad = listOf(Settings),
        channels = false,
        playback = listOf(Rewind, PlayPause, FastForward),
    ),
    popularApps = listOf(
        TvApp("com.netflix.ninja", "Netflix"),
        TvApp("com.amazon.firetv.youtube", "YouTube"),
        TvApp("com.amazon.cloud9", "Prime Video"),
        TvApp("com.disney.disneyplus", "Disney+"),
        TvApp("com.hulu.plus", "Hulu"),
    ),
    troubleshooting = listOf(R.string.firetv_help_1, R.string.firetv_help_2, R.string.firetv_help_3),
    discovery = { tools -> FireTvDiscovery(tools) },
    driver = { address, credentials -> FireTvDriver(address, credentials) },
)
