package app.remotey.ui

import androidx.compose.ui.geometry.Offset
import app.remotey.core.RemoteKey
import app.remotey.ui.remote.Swipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeTest {
    private val swipe = Swipe(Offset(100f, 100f), slop = 8f, firstStep = 28f, step = 44f)

    @Test
    fun `a finger that barely moves is a tap`() {
        assertNull(swipe.moveTo(Offset(104f, 103f)))
        assertTrue(swipe.isTap)
    }

    @Test
    fun `a flick whose only movement arrives as the finger lifts is not a tap`() {
        assertEquals(RemoteKey.Right, swipe.moveTo(Offset(160f, 100f)))
        assertFalse(swipe.isTap)
    }

    @Test
    fun `a swipe that stops short does nothing, even if the finger comes back`() {
        assertNull(swipe.moveTo(Offset(100f, 80f)))
        assertNull(swipe.moveTo(Offset(100f, 100f)))
        assertFalse(swipe.isTap)
    }

    @Test
    fun `later steps take longer than the first`() {
        assertEquals(RemoteKey.Down, swipe.moveTo(Offset(100f, 130f)))
        assertNull(swipe.moveTo(Offset(100f, 160f)))
        assertEquals(RemoteKey.Down, swipe.moveTo(Offset(100f, 175f)))
        assertEquals(RemoteKey.Left, swipe.moveTo(Offset(50f, 175f)))
    }
}
