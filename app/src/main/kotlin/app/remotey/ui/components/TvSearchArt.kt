package app.remotey.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import app.remotey.ui.theme.RemoteyTheme

/** A TV sending out ripples. The picture for welcoming, searching and waiting. */
@Composable
fun TvSearchArt(modifier: Modifier = Modifier, active: Boolean = true, accent: Color = RemoteyTheme.colors.brand) {
    val colors = RemoteyTheme.colors
    val phase = if (active) {
        val transition = rememberInfiniteTransition()
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2_800, easing = LinearEasing), RepeatMode.Restart),
        )
    } else {
        null
    }
    Canvas(modifier) {
        val center = Offset(size.width / 2, size.height / 2)
        val reach = size.minDimension / 2
        if (phase != null) {
            repeat(RIPPLES) { index ->
                val progress = (phase.value + index / RIPPLES.toFloat()) % 1f
                drawCircle(
                    color = accent.copy(alpha = (1f - progress) * 0.35f),
                    radius = reach * (0.45f + 0.55f * progress),
                    center = center,
                    style = Stroke(width = reach * 0.012f),
                )
            }
        }
        drawTv(center, width = reach * 1.05f, edge = if (colors.isDark) colors.line else SET) { middle, height ->
            // A directional pad on the screen, the same shape as the app icon.
            val radius = height * 0.24f
            drawCircle(accent, radius, middle, style = Stroke(radius * 0.36f))
            drawCircle(accent, radius * 0.34f, middle)
        }
    }
}

/** The same TV with a code of [length] characters on its screen, to show where to look. */
@Composable
fun TvCodeArt(length: Int, accent: Color, modifier: Modifier = Modifier) {
    val colors = RemoteyTheme.colors
    Canvas(modifier) {
        val center = Offset(size.width / 2, size.height / 2)
        drawTv(center, width = size.width, edge = if (colors.isDark) colors.line else SET) { middle, height ->
            val mark = Size(height * 0.12f, height * 0.17f)
            val step = mark.width * 1.7f
            repeat(length) { index ->
                val x = middle.x + (index - (length - 1) / 2f) * step - mark.width / 2
                drawRoundRect(accent, Offset(x, middle.y - mark.height / 2), mark, CornerRadius(mark.width * 0.35f))
            }
        }
    }
}

private const val RIPPLES = 3

/** A TV set is dark in either theme. */
private val SET = Color(0xFF343844)
private val SCREEN = Color(0xFF0D0E12)

private inline fun DrawScope.drawTv(center: Offset, width: Float, edge: Color, picture: DrawScope.(middle: Offset, height: Float) -> Unit) {
    val height = width * 0.62f
    val topLeft = Offset(center.x - width / 2, center.y - height / 2 - height * 0.06f)
    val corner = CornerRadius(width * 0.09f)
    val stand = topLeft.y + height + height * 0.15f
    drawLine(edge, Offset(center.x - width * 0.18f, stand), Offset(center.x + width * 0.18f, stand), width * 0.045f, StrokeCap.Round)
    drawRoundRect(SET, topLeft, Size(width, height), corner)
    val bezel = width * 0.05f
    drawRoundRect(
        SCREEN,
        topLeft + Offset(bezel, bezel),
        Size(width - bezel * 2, height - bezel * 2),
        CornerRadius(width * 0.05f),
    )
    picture(Offset(center.x, topLeft.y + height / 2), height)
}
