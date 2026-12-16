package app.remotey.ui.remote

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import app.remotey.R
import app.remotey.core.RemoteKey
import app.remotey.core.RemoteKey.*

/**
 * How a key looks and what a screen reader calls it.
 *
 * @param icon null for keys that are easier to recognise as a word or number.
 * @param color for the four colour keys.
 * @param caption the word under the icon where there is room for one; shorter than [label] if needed.
 */
data class KeyLook(
    @param:StringRes val label: Int,
    @param:DrawableRes val icon: Int? = null,
    val color: Color? = null,
    @param:StringRes val caption: Int = label,
)

val RemoteKey.look: KeyLook
    get() = when (this) {
        Power -> KeyLook(R.string.key_power, R.drawable.ic_power_settings_new)
        Up -> KeyLook(R.string.key_up, R.drawable.ic_keyboard_arrow_up)
        Down -> KeyLook(R.string.key_down, R.drawable.ic_keyboard_arrow_down)
        Left -> KeyLook(R.string.key_left, R.drawable.ic_keyboard_arrow_left)
        Right -> KeyLook(R.string.key_right, R.drawable.ic_keyboard_arrow_right)
        Select -> KeyLook(R.string.key_select)
        Back -> KeyLook(R.string.key_back, R.drawable.ic_arrow_back)
        Home -> KeyLook(R.string.key_home, R.drawable.ic_home)
        Menu -> KeyLook(R.string.key_menu, R.drawable.ic_menu)
        Exit -> KeyLook(R.string.key_exit, R.drawable.ic_logout)
        Options -> KeyLook(R.string.key_options, R.drawable.ic_asterisk)
        Info -> KeyLook(R.string.key_info, R.drawable.ic_info)
        Guide -> KeyLook(R.string.key_guide, R.drawable.ic_dvr, caption = R.string.key_guide_short)
        Search -> KeyLook(R.string.key_search, R.drawable.ic_search)
        Settings -> KeyLook(R.string.key_settings, R.drawable.ic_settings)
        Input -> KeyLook(R.string.key_input, R.drawable.ic_input, caption = R.string.key_input_short)
        InputHdmi1 -> KeyLook(R.string.key_hdmi_1)
        InputHdmi2 -> KeyLook(R.string.key_hdmi_2)
        InputHdmi3 -> KeyLook(R.string.key_hdmi_3)
        InputHdmi4 -> KeyLook(R.string.key_hdmi_4)
        InputTuner -> KeyLook(R.string.key_tuner)
        Replay -> KeyLook(R.string.key_replay, R.drawable.ic_replay, caption = R.string.key_replay_short)
        Rewind -> KeyLook(R.string.key_rewind, R.drawable.ic_fast_rewind)
        PlayPause -> KeyLook(R.string.key_play_pause, R.drawable.ic_play_pause)
        FastForward -> KeyLook(R.string.key_fast_forward, R.drawable.ic_fast_forward)
        Previous -> KeyLook(R.string.key_previous, R.drawable.ic_skip_previous)
        Next -> KeyLook(R.string.key_next, R.drawable.ic_skip_next)
        Stop -> KeyLook(R.string.key_stop, R.drawable.ic_stop)
        VolumeUp -> KeyLook(R.string.key_volume_up, R.drawable.ic_add)
        VolumeDown -> KeyLook(R.string.key_volume_down, R.drawable.ic_remove)
        Mute -> KeyLook(R.string.key_mute, R.drawable.ic_volume_off)
        ChannelUp -> KeyLook(R.string.key_channel_up, R.drawable.ic_keyboard_arrow_up)
        ChannelDown -> KeyLook(R.string.key_channel_down, R.drawable.ic_keyboard_arrow_down)
        Digit0 -> KeyLook(R.string.key_0)
        Digit1 -> KeyLook(R.string.key_1)
        Digit2 -> KeyLook(R.string.key_2)
        Digit3 -> KeyLook(R.string.key_3)
        Digit4 -> KeyLook(R.string.key_4)
        Digit5 -> KeyLook(R.string.key_5)
        Digit6 -> KeyLook(R.string.key_6)
        Digit7 -> KeyLook(R.string.key_7)
        Digit8 -> KeyLook(R.string.key_8)
        Digit9 -> KeyLook(R.string.key_9)
        Red -> KeyLook(R.string.key_red, color = Color(0xFFE5484D))
        Green -> KeyLook(R.string.key_green, color = Color(0xFF30A46C))
        Yellow -> KeyLook(R.string.key_yellow, color = Color(0xFFF5C644))
        Blue -> KeyLook(R.string.key_blue, color = Color(0xFF3E7BFA))
        Backspace -> KeyLook(R.string.key_backspace, R.drawable.ic_backspace)
        Enter -> KeyLook(R.string.key_enter, R.drawable.ic_keyboard_return)
    }
