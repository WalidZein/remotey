package app.remotey.core

/**
 * Every key any supported remote can have.
 *
 * Brands list the keys they want in a [RemoteLayout] and translate them to their own protocol in
 * a [RemoteDriver]. The UI owns the icon and the spoken label of each key.
 */
enum class RemoteKey {
    Power,

    Up, Down, Left, Right, Select,
    Back, Home, Menu, Exit,

    /** Roku's ✱ key. */
    Options,
    Info, Guide, Search, Settings,

    /** Opens the TV's own input/source picker. */
    Input,
    InputHdmi1, InputHdmi2, InputHdmi3, InputHdmi4, InputTuner,

    /** Roku's instant replay: jump back a few seconds. */
    Replay,
    Rewind, PlayPause, FastForward, Previous, Next, Stop,

    VolumeUp, VolumeDown, Mute,
    ChannelUp, ChannelDown,

    Digit0, Digit1, Digit2, Digit3, Digit4, Digit5, Digit6, Digit7, Digit8, Digit9,
    Red, Green, Yellow, Blue,

    /** Text editing. Never shown as remote buttons; sent by the on-phone keyboard. */
    Backspace, Enter,
    ;

    /** Keys that make sense to hold down. */
    val repeats: Boolean
        get() = this in REPEATING

    private companion object {
        val REPEATING = setOf(Up, Down, Left, Right, VolumeUp, VolumeDown, ChannelUp, ChannelDown, Backspace)
    }
}
