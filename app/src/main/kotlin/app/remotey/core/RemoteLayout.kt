package app.remotey.core

import androidx.annotation.StringRes

/**
 * Which keys a brand's remote has and where they go. Every brand shares the same screen design;
 * this only fills its slots, so a new brand never needs UI code.
 *
 * ```
 *   TV name ▾                ⏻   power
 *             ( ▲ )
 *           ( ◀ OK ▶ )           always present
 *             ( ▼ )
 *     [ Back ][ Home ][ ✱ ]      navigation, 2-3 keys
 *     [ vol ] [ ◦ ◦ ] [ ch ]     volume, keypad (0-4 keys), channels
 *     [ ◀◀ ]  [ ▶❚❚ ] [ ▶▶ ]     playback, 0-5 keys
 *     [ Netflix ][ YouTube ]…    apps
 * ```
 *
 * @param more everything else, shown in a sheet so the main screen stays simple.
 */
data class RemoteLayout(
    val power: Boolean = true,
    val navigation: List<RemoteKey>,
    val keypad: List<RemoteKey>,
    val volume: Boolean = true,
    val channels: Boolean = false,
    val playback: List<RemoteKey>,
    val more: List<KeyGroup> = emptyList(),
) {
    /** Every key the remote can send, used to check that the driver supports them all. */
    val allKeys: Set<RemoteKey> = buildSet {
        addAll(listOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select))
        if (power) add(RemoteKey.Power)
        addAll(navigation)
        addAll(keypad)
        if (volume) addAll(listOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute))
        if (channels) addAll(listOf(RemoteKey.ChannelUp, RemoteKey.ChannelDown))
        addAll(playback)
        more.forEach { addAll(it.keys) }
    }
}

data class KeyGroup(@param:StringRes val title: Int, val keys: List<RemoteKey>) {
    companion object {
        val DIGITS = listOf(
            RemoteKey.Digit1, RemoteKey.Digit2, RemoteKey.Digit3,
            RemoteKey.Digit4, RemoteKey.Digit5, RemoteKey.Digit6,
            RemoteKey.Digit7, RemoteKey.Digit8, RemoteKey.Digit9,
            RemoteKey.Digit0,
        )
        val COLORS = listOf(RemoteKey.Red, RemoteKey.Green, RemoteKey.Yellow, RemoteKey.Blue)
    }
}
