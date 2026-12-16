package app.remotey.ui.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.remotey.ui.theme.RemoteyTheme

/** A raised, physical-looking key. Every button on the remote is one of these. */
@Composable
fun KeySurface(
    label: String,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    onRepeat: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(stiffness = Spring.StiffnessMedium))
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .raised(shape, pressed)
            .keySemantics(label, enabled, onPress)
            .remoteKey(
                enabled = enabled,
                repeats = { onRepeat != null },
                onRepeat = { onRepeat?.invoke() },
                onPressedAt = { pressed = it != null },
                onPress = { onPress() },
            ),
        content = content,
    )
}

@Composable
fun Modifier.raised(shape: Shape, pressed: Boolean = false, elevation: Dp = 3.dp): Modifier {
    val colors = RemoteyTheme.colors
    val fill = if (pressed) {
        Brush.verticalGradient(listOf(colors.keyPressed, colors.keyPressed))
    } else {
        Brush.verticalGradient(listOf(colors.keyTop, colors.keyBottom))
    }
    val edge = Brush.verticalGradient(listOf(colors.keyEdge, colors.keyEdge.copy(alpha = colors.keyEdge.alpha * 0.2f)))
    return this
        .shadow(if (pressed) 0.dp else elevation, shape, spotColor = Color.Black.copy(alpha = 0.5f))
        .clip(shape)
        .background(fill)
        .border(1.dp, edge, shape)
}

/** What a screen reader says. It replaces the key's own text, which would otherwise be read as well. */
fun Modifier.keySemantics(label: String, enabled: Boolean = true, onPress: () -> Unit): Modifier =
    clearAndSetSemantics {
        role = Role.Button
        contentDescription = label
        if (enabled) onClick { onPress(); true } else disabled()
    }

@Composable
fun KeyIcon(@DrawableRes icon: Int, tint: Color = RemoteyTheme.colors.ink, size: Dp = 26.dp) {
    Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(size))
}

/** A quiet round button for actions on the phone rather than the TV. */
@Composable
fun RoundAction(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = RemoteyTheme.colors.ink,
) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp)) {
        Icon(painterResource(icon), contentDescription = stringResource(label), tint = tint)
    }
}
