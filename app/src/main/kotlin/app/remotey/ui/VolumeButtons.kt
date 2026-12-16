package app.remotey.ui

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import app.remotey.core.RemoteKey
import app.remotey.ui.remote.KeyPress

/**
 * Routes the phone's volume buttons to the TV while a remote is on screen. Compose only sees key
 * events when something has focus, so the activity hands them over here instead.
 */
class VolumeButtons {
    private var handler: (KeyPress)? = null

    fun handles(keyCode: Int): Boolean = handler != null && keyCode in KEYS

    /** Returns true when the press went to the TV and the phone's own volume should stay put. */
    fun onKeyDown(keyCode: Int, repeated: Boolean): Boolean {
        val press = handler ?: return false
        press(KEYS[keyCode] ?: return false, repeated)
        return true
    }

    @Composable
    fun Handle(enabled: Boolean, onPress: KeyPress) {
        val currentPress by rememberUpdatedState(onPress)
        DisposableEffect(enabled) {
            val mine: KeyPress = { key, repeated -> currentPress(key, repeated) }
            if (enabled) handler = mine
            onDispose { if (handler === mine) handler = null }
        }
    }

    private companion object {
        val KEYS = mapOf(
            KeyEvent.KEYCODE_VOLUME_UP to RemoteKey.VolumeUp,
            KeyEvent.KEYCODE_VOLUME_DOWN to RemoteKey.VolumeDown,
        )
    }
}

val LocalVolumeButtons = staticCompositionLocalOf { VolumeButtons() }
