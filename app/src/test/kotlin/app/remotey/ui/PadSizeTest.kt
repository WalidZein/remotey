package app.remotey.ui

import androidx.compose.ui.unit.dp
import app.remotey.ui.remote.padHeight
import org.junit.Assert.assertEquals
import org.junit.Test

class PadSizeTest {

    @Test
    fun `the pad fits any window`() {
        assertEquals(250.dp, padHeight(room = 250.dp, largest = 330.dp))
        assertEquals(330.dp, padHeight(room = 900.dp, largest = 330.dp))
        assertEquals(190.dp, padHeight(room = 20.dp, largest = 330.dp))
        assertEquals(150.dp, padHeight(room = 400.dp, largest = 150.dp))
        assertEquals(48.dp, padHeight(room = (-50).dp, largest = (-10).dp))
    }
}
