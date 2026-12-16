package app.remotey.core

/** One thing the user asked the TV to do, independent of any protocol. */
sealed interface RemoteCommand {

    data class Press(val key: RemoteKey) : RemoteCommand

    /** [appId] is whatever the brand uses to launch an app: a channel id, a package name, a URL. */
    data class LaunchApp(val appId: String) : RemoteCommand

    /**
     * The text being typed on the phone changed from [previous] to [current].
     *
     * Protocols that replace the whole field send [current]. Protocols that only know single
     * keystrokes use [deletions] and [additions] to send the difference.
     */
    data class EditText(val previous: String, val current: String) : RemoteCommand {

        private val commonLength: Int = safePrefixLength(previous, current)

        /** Number of characters (code points) to delete from the end of [previous]. */
        val deletions: Int get() = previous.codePointCount(commonLength, previous.length)

        /** Text to append after the deletions. */
        val additions: String get() = current.substring(commonLength)

        private companion object {
            /** Common prefix that never splits an emoji's surrogate pair. */
            fun safePrefixLength(a: String, b: String): Int {
                val length = a.commonPrefixWith(b).length
                return if (length > 0 && a[length - 1].isHighSurrogate()) length - 1 else length
            }
        }
    }
}
