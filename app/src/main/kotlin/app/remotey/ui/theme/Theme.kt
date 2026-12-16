package app.remotey.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.remotey.data.ThemeMode

/**
 * The app's own colours. Screens use these rather than Material roles because a remote has parts,
 * such as raised keys, that Material has no name for.
 */
@Immutable
data class RemoteyColors(
    val isDark: Boolean,
    /** Behind everything. */
    val ground: Color,
    /** Cards, sheets and rows. */
    val panel: Color,
    /** Keys are lit from above: [keyTop] fades into [keyBottom]. */
    val keyTop: Color,
    val keyBottom: Color,
    val keyPressed: Color,
    val keyEdge: Color,
    /** The disc or pad that keys sit in. */
    val well: Color,
    val ink: Color,
    val inkSoft: Color,
    val line: Color,
    /** The edge of something to fill in, strong enough to find. */
    val outline: Color,
    /** Remotey's own colour, used where no TV brand applies. */
    val brand: Color,
    val onBrand: Color,
    val danger: Color,
    val good: Color,
)

private val Dark = RemoteyColors(
    isDark = true,
    ground = Color(0xFF0D0E12),
    panel = Color(0xFF181A21),
    keyTop = Color(0xFF2B2E38),
    keyBottom = Color(0xFF20222B),
    keyPressed = Color(0xFF3B3F4D),
    keyEdge = Color(0x1FFFFFFF),
    well = Color(0xFF15171D),
    ink = Color(0xFFF4F5F8),
    inkSoft = Color(0xFFA3A8B6),
    line = Color(0xFF2A2D37),
    outline = Color(0xFF747B8C),
    brand = Color(0xFFC8F169),
    onBrand = Color(0xFF16190C),
    danger = Color(0xFFFF6B64),
    good = Color(0xFF63D68C),
)

private val Light = RemoteyColors(
    isDark = false,
    ground = Color(0xFFEEF0F4),
    panel = Color(0xFFFFFFFF),
    keyTop = Color(0xFFFFFFFF),
    keyBottom = Color(0xFFF7F8FA),
    keyPressed = Color(0xFFDCDFE7),
    keyEdge = Color(0x14000000),
    well = Color(0xFFE1E4EB),
    ink = Color(0xFF15171D),
    inkSoft = Color(0xFF5A6070),
    line = Color(0xFFD9DCE4),
    outline = Color(0xFF737987),
    brand = Color(0xFFC8F169),
    onBrand = Color(0xFF16190C),
    danger = Color(0xFFC92A2A),
    good = Color(0xFF1E8E4E),
)

private val LocalColors = staticCompositionLocalOf { Dark }

object RemoteyTheme {
    val colors: RemoteyColors
        @Composable get() = LocalColors.current
}

@Composable
fun RemoteyTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val colors = if (mode.isDark()) Dark else Light
    val base = if (colors.isDark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colorScheme = base.copy(
            primary = if (colors.isDark) colors.brand else colors.ink,
            onPrimary = if (colors.isDark) colors.onBrand else colors.panel,
            background = colors.ground,
            onBackground = colors.ink,
            surface = colors.panel,
            onSurface = colors.ink,
            onSurfaceVariant = colors.inkSoft,
            surfaceContainerLow = colors.panel,
            surfaceContainer = colors.panel,
            surfaceContainerHigh = colors.panel,
            surfaceContainerHighest = colors.well,
            outline = colors.inkSoft,
            outlineVariant = colors.line,
            error = colors.danger,
        ),
        typography = RemoteyTypography,
    ) {
        CompositionLocalProvider(LocalColors provides colors, content = content)
    }
}

@Composable
fun ThemeMode.isDark(): Boolean = when (this) {
    ThemeMode.System -> isSystemInDarkTheme()
    ThemeMode.Dark -> true
    ThemeMode.Light -> false
}

/** Black or white, whichever is easier to read on this colour. */
val Color.readableInk: Color
    get() = if (contrast(DarkInk) > contrast(Color.White)) DarkInk else Color.White

private val DarkInk = Color(0xFF111318)

/** The WCAG contrast ratio, from 1 to 21. Text needs 4.5, and shapes that mean something need 3. */
fun Color.contrast(other: Color): Float {
    val (dark, light) = listOf(luminance(), other.luminance()).sorted()
    return (light + 0.05f) / (dark + 0.05f)
}

/** This colour where it can be seen on [background], otherwise [fallback]. */
fun Color.visibleOn(background: Color, fallback: Color): Color = if (contrast(background) >= 3f) this else fallback
