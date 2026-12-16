package app.remotey.ui.components

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Whether keys vibrate, from the user's settings. */
val LocalHaptics = staticCompositionLocalOf { true }

/**
 * True inside anything that scrolls. A finger landing there may be about to scroll, so keys wait
 * until it lifts, or has clearly settled to hold the key, before they act.
 */
val LocalActOnRelease = staticCompositionLocalOf { false }

private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 120L

/**
 * Makes something behave like a key on a real remote: it acts the moment the finger lands rather
 * than when it lifts, and repeats while held when [repeats] says so. See [LocalActOnRelease] for
 * the exception.
 *
 * @param onPressedAt the finger's position while down, null once it lifts.
 * @param repeats asked with the position that was pressed.
 * @param onRepeat called over and over while a repeating key is held.
 */
fun Modifier.remoteKey(
    enabled: Boolean = true,
    repeats: (Offset) -> Boolean = { false },
    onPressedAt: (Offset?) -> Unit = {},
    onRepeat: (Offset) -> Unit = {},
    onPress: (Offset) -> Unit,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val tick = rememberHaptics()
    val currentPress by rememberUpdatedState(onPress)
    val currentRepeat by rememberUpdatedState(onRepeat)
    val currentRepeats by rememberUpdatedState(repeats)
    val currentPressedAt by rememberUpdatedState(onPressedAt)

    val onRelease = LocalActOnRelease.current

    if (!enabled) return@composed this
    pointerInput(onRelease) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val at = down.position
            currentPressedAt(at)
            var acted = false
            fun act() {
                acted = true
                tick(HapticFeedbackConstants.KEYBOARD_TAP)
                currentPress(at)
            }
            if (!onRelease) act()
            val repeating = if (currentRepeats(at)) {
                scope.launch {
                    delay(REPEAT_DELAY_MS)
                    if (!acted) act()
                    while (true) {
                        tick(HapticFeedbackConstants.CLOCK_TICK)
                        currentRepeat(at)
                        delay(REPEAT_INTERVAL_MS)
                    }
                }
            } else {
                null
            }
            try {
                val lifted = waitForUpOrCancellation() != null
                repeating?.cancel()
                if (lifted && !acted) act()
            } finally {
                repeating?.cancel()
                currentPressedAt(null)
            }
        }
    }
}

@Composable
fun rememberHaptics(): (Int) -> Unit {
    val view: View = LocalView.current
    val enabled by rememberUpdatedState(LocalHaptics.current)
    return { effect -> if (enabled) view.performHapticFeedback(effect) }
}
