package app.remotey.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * For words inside keys, which cannot grow with the text: they follow the phone's text size only
 * as far as they still fit, because half a word helps nobody.
 */
@Composable
fun TightText(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(LARGEST_THAT_FITS)),
        content = content,
    )
}

private const val LARGEST_THAT_FITS = 1.3f
