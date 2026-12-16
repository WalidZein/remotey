package app.remotey.remotes

import app.remotey.core.RemoteLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules every brand follows so that its remote fits the shared screen. */
class TvBrandsTest {

    @Test
    fun `ids are unique and look like ids`() {
        val ids = TvBrands.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        ids.forEach { assertTrue(it, it.matches(Regex("[a-z]+"))) }
    }

    @Test
    fun `layouts fit their slots`() = forEachLayout { id, layout ->
        assertTrue("$id navigation", layout.navigation.size in 2..3)
        assertTrue("$id keypad", layout.keypad.size <= 4)
        assertTrue("$id playback", layout.playback.size <= 5)
    }

    @Test
    fun `no key appears twice on the main screen`() = forEachLayout { id, layout ->
        val keys = layout.navigation + layout.keypad + layout.playback
        assertEquals(id, keys.size, keys.toSet().size)
    }

    @Test
    fun `popular apps have unique ids`() = TvBrands.all.forEach { brand ->
        val ids = brand.popularApps.map { it.id }
        assertEquals(brand.id, ids.size, ids.toSet().size)
    }

    private fun forEachLayout(check: (String, RemoteLayout) -> Unit) =
        TvBrands.all.forEach { check(it.id, it.layout) }
}
