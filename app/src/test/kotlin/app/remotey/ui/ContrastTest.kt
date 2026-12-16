package app.remotey.ui

import androidx.compose.ui.graphics.Color
import app.remotey.remotes.TvBrands
import app.remotey.ui.theme.contrast
import app.remotey.ui.theme.readableInk
import app.remotey.ui.theme.visibleOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContrastTest {

    @Test
    fun `words on every brand colour are readable`() = TvBrands.all.forEach { brand ->
        val accent = Color(brand.accent)
        assertTrue("${brand.id}: ${accent.contrast(accent.readableInk)}", accent.contrast(accent.readableInk) >= 4.5f)
    }

    @Test
    fun `a colour that would disappear is replaced`() {
        assertEquals(Color.Black, Color.Yellow.visibleOn(Color.White, fallback = Color.Black))
        assertEquals(Color.Yellow, Color.Yellow.visibleOn(Color.Black, fallback = Color.White))
    }
}
