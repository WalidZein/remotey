package app.remotey.ui.remote

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.remotey.R
import app.remotey.core.RemoteKey
import app.remotey.ui.components.KeyIcon
import app.remotey.ui.components.keySemantics
import app.remotey.ui.components.rememberHaptics
import app.remotey.ui.components.remoteKey
import app.remotey.ui.theme.RemoteyTheme
import app.remotey.ui.theme.readableInk
import kotlin.math.abs
import kotlin.math.hypot

private val ARROWS = listOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right)

/** Share of the disc's radius that belongs to OK. */
private const val OK_RADIUS = 0.42f

/**
 * The arrow disc with OK in the middle. The whole disc is touchable: a press counts as whichever
 * direction it is closest to, so nobody has to aim for the arrow itself.
 */
@Composable
fun DirectionPad(size: Dp, accent: Color, onPress: KeyPress, modifier: Modifier = Modifier) {
    val colors = RemoteyTheme.colors
    val diameter = with(LocalDensity.current) { size.toPx() }
    var pressed by remember { mutableStateOf<RemoteKey?>(null) }

    fun keyAt(position: Offset): RemoteKey {
        val fromCenter = position - Offset(diameter / 2, diameter / 2)
        return when {
            hypot(fromCenter.x, fromCenter.y) < diameter / 2 * OK_RADIUS -> RemoteKey.Select
            abs(fromCenter.x) > abs(fromCenter.y) -> if (fromCenter.x > 0) RemoteKey.Right else RemoteKey.Left
            else -> if (fromCenter.y > 0) RemoteKey.Down else RemoteKey.Up
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .shadow(10.dp, CircleShape, spotColor = Color.Black)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(colors.keyTop, colors.keyBottom)))
            .border(1.dp, Brush.verticalGradient(listOf(colors.keyEdge, Color.Transparent)), CircleShape)
            .remoteKey(
                repeats = { keyAt(it).repeats },
                onPressedAt = { pressed = it?.let(::keyAt) },
                onRepeat = { onPress(keyAt(it), true) },
                onPress = { onPress(keyAt(it), false) },
            ),
    ) {
        ARROWS.forEach { arrow -> PressGlow(arrow, lit = pressed == arrow, accent = accent) }
        ARROWS.forEach { arrow -> Arrow(arrow, size, lit = pressed == arrow, accent = accent, onPress = onPress) }
        OkButton(size * OK_RADIUS, pressed == RemoteKey.Select, accent, onPress)
    }
}

/** Light spilling from the edge of the disc under the finger. */
@Composable
private fun PressGlow(key: RemoteKey, lit: Boolean, accent: Color) {
    val strength by animateFloatAsState(if (lit) 1f else 0f)
    Canvas(Modifier.fillMaxSize()) {
        if (strength == 0f) return@Canvas
        val (x, y) = key.unit
        val middle = Offset(size.width / 2 * (1 + x), size.height / 2 * (1 + y))
        drawCircle(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.55f * strength), Color.Transparent),
                center = middle,
                radius = size.minDimension * 0.42f,
            ),
        )
    }
}

@Composable
private fun BoxScope.Arrow(key: RemoteKey, padSize: Dp, lit: Boolean, accent: Color, onPress: KeyPress) {
    val colors = RemoteyTheme.colors
    val (x, y) = key.unit
    val look = key.look
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .align(BiasAbsoluteAlignment(x, y))
            .size(padSize * 0.29f)
            .keySemantics(stringResource(look.label)) { onPress(key, false) },
    ) {
        KeyIcon(checkNotNull(look.icon), tint = if (lit) lerp(accent, colors.ink, 0.6f) else colors.ink, size = padSize * 0.13f)
    }
}

@Composable
private fun OkButton(size: Dp, pressed: Boolean, accent: Color, onPress: KeyPress) {
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(8.dp, CircleShape, ambientColor = accent, spotColor = accent)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(lerp(accent, Color.White, 0.14f), lerp(accent, Color.Black, 0.10f))))
            .keySemantics(stringResource(RemoteKey.Select.look.label)) { onPress(RemoteKey.Select, false) },
    ) {
        Text(
            stringResource(R.string.ok),
            style = MaterialTheme.typography.titleLarge,
            fontSize = 22.sp,
            color = accent.readableInk,
        )
    }
}

private val RemoteKey.unit: Pair<Float, Float>
    get() = when (this) {
        RemoteKey.Up -> 0f to -1f
        RemoteKey.Down -> 0f to 1f
        RemoteKey.Left -> -1f to 0f
        else -> 1f to 0f
    }

/**
 * Swipe to move, tap for OK. A field of dots lights up around the finger, so the pad answers
 * touch even though the user is looking at the TV.
 */
@Composable
fun SwipePad(accent: Color, onPress: KeyPress, modifier: Modifier = Modifier) {
    val colors = RemoteyTheme.colors
    val shape = RoundedCornerShape(36.dp)
    val tick = rememberHaptics()
    val currentPress by rememberUpdatedState(onPress)
    var finger by remember { mutableStateOf<Offset?>(null) }
    var lastSeen by remember { mutableStateOf(Offset.Zero) }
    val glow by animateFloatAsState(if (finger != null) 1f else 0f)
    var learned by rememberSaveable { mutableStateOf(false) }
    val hint by animateFloatAsState(if (learned) 0f else 1f)
    val firstStepPx = with(LocalDensity.current) { FIRST_STEP.toPx() }
    val stepPx = with(LocalDensity.current) { SWIPE_STEP.toPx() }

    val description = stringResource(R.string.swipe_pad_description)
    val actions = ARROWS.map { key ->
        CustomAccessibilityAction(stringResource(key.look.label)) { onPress(key, false); true }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(colors.keyTop, colors.keyBottom)))
            .border(1.dp, Brush.verticalGradient(listOf(colors.keyEdge, Color.Transparent)), shape)
            .semantics {
                contentDescription = description
                customActions = actions
                onClick { onPress(RemoteKey.Select, false); true }
            }
            .pointerInput(firstStepPx, stepPx) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    finger = down.position
                    lastSeen = down.position
                    val swipe = Swipe(down.position, viewConfiguration.touchSlop, firstStepPx, stepPx)
                    while (true) {
                        val change = awaitPointerEvent().changes.find { it.id == down.id }
                        if (change == null || change.isConsumed) { swipe.cancel(); break }
                        // The last event counts too: a quick flick may move only as the finger lifts.
                        finger = change.position
                        lastSeen = change.position
                        swipe.moveTo(change.position)?.let { key ->
                            learned = true
                            tick(HapticFeedbackConstants.CLOCK_TICK)
                            currentPress(key, false)
                        }
                        if (!change.pressed) break
                        change.consume()
                    }
                    finger = null
                    if (swipe.isTap) {
                        tick(HapticFeedbackConstants.KEYBOARD_TAP)
                        currentPress(RemoteKey.Select, false)
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val gap = DOT_GAP.toPx()
            val columns = (size.width / gap).toInt()
            val rows = (size.height / gap).toInt()
            val start = Offset((size.width - (columns - 1) * gap) / 2, (size.height - (rows - 1) * gap) / 2)
            val reach = GLOW_REACH.toPx()
            val corner = CORNER_BUTTON.toPx()
            for (row in 0 until rows) for (column in 0 until columns) {
                val dot = start + Offset(column * gap, row * gap)
                val underCorner = dot.y > size.height - corner && (dot.x < corner || dot.x > size.width - corner)
                if (underCorner) continue
                val heat = glow * (1f - (dot - lastSeen).getDistance() / reach).coerceAtLeast(0f)
                drawCircle(
                    color = lerp(colors.inkSoft.copy(alpha = 0.28f), accent, heat),
                    radius = DOT_RADIUS.toPx() * (1f + 1.6f * heat),
                    center = dot,
                )
            }
        }
        Text(
            stringResource(R.string.swipe_pad_hint),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            color = colors.ink,
            modifier = Modifier
                .graphicsLayer { alpha = hint }
                .clip(CircleShape)
                .background(colors.keyBottom)
                .padding(horizontal = 18.dp, vertical = 10.dp)
                .clearAndSetSemantics { },
        )
    }
}

/** How far a finger moves for the first step on the TV, and for each one after it. */
private val FIRST_STEP = 28.dp
private val SWIPE_STEP = 44.dp
/** Dots leave room for the buttons in the pad's bottom corners. */
private val CORNER_BUTTON = 76.dp
private val DOT_GAP = 22.dp
private val DOT_RADIUS = 1.5.dp
private val GLOW_REACH = 92.dp

/** One touch on the swipe pad, from finger down to finger up. Distances are in pixels. */
internal class Swipe(private val start: Offset, private val slop: Float, private val firstStep: Float, private val step: Float) {
    private var stepStart = start
    private var stepped = false

    /** Once a finger slides it is no longer a tap, even if it stops short of a step or comes back. */
    var isTap = true
        private set

    fun cancel() { isTap = false }

    /** The direction to send when the finger has come far enough for another step. */
    fun moveTo(position: Offset): RemoteKey? {
        if ((position - start).getDistance() > slop) isTap = false
        val key = directionOf(position - stepStart, if (stepped) step else firstStep) ?: return null
        isTap = false
        stepped = true
        stepStart = position
        return key
    }
}

private fun directionOf(travelled: Offset, step: Float): RemoteKey? = when {
    maxOf(abs(travelled.x), abs(travelled.y)) < step -> null
    abs(travelled.x) > abs(travelled.y) -> if (travelled.x > 0) RemoteKey.Right else RemoteKey.Left
    else -> if (travelled.y > 0) RemoteKey.Down else RemoteKey.Up
}
