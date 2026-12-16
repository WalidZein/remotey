package app.remotey.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.remotey.ui.remote.deleteBack
import app.remotey.ui.remote.onOneLine
import org.junit.Assert.assertEquals
import org.junit.Test

class TypePanelTest {

    @Test
    fun `backspace deletes where the cursor is`() {
        assertEquals(at("helo", 2), at("hello", 3).deleteBack())
        assertEquals(at("hello", 0), at("hello", 0).deleteBack())
        assertEquals(at("a", 1), at("a\uD83D\uDE00", 3).deleteBack())
        assertEquals(at("ho", 1), TextFieldValue("hello", TextRange(4, 1)).deleteBack())
    }

    @Test
    fun `pasted line breaks are dropped and the rest is kept`() {
        assertEquals(at("secret", 6), at("secret\n", 7).onOneLine())
        assertEquals(at("abcd", 2), at("a\nb\ncd", 4).onOneLine())
    }

    private fun at(text: String, cursor: Int) = TextFieldValue(text, TextRange(cursor))
}
