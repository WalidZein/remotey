package app.remotey.core

import org.junit.Assert.assertEquals
import org.junit.Test

class EditTextTest {

    private fun diff(previous: String, current: String) =
        RemoteCommand.EditText(previous, current).let { it.deletions to it.additions }

    @Test
    fun `typing adds only the new letters`() = assertEquals(0 to "lo", diff("hel", "hello"))

    @Test
    fun `deleting removes only the missing letters`() = assertEquals(2 to "", diff("hello", "hel"))

    @Test
    fun `autocorrect replaces the changed end`() = assertEquals(2 to "he", diff("teh", "the"))

    @Test
    fun `an emoji counts as one deletion`() = assertEquals(1 to "", diff("hi😀", "hi"))

    @Test
    fun `emoji sharing a surrogate are replaced whole`() = assertEquals(1 to "😁", diff("😀", "😁"))
}
