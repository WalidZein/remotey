package app.remotey.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.core.RemoteKey
import app.remotey.core.RemoteLayout
import app.remotey.ui.components.KeyIcon
import app.remotey.ui.components.KeySurface
import app.remotey.ui.components.LocalActOnRelease
import app.remotey.ui.components.TightText
import app.remotey.ui.components.keySemantics
import app.remotey.ui.components.raised
import app.remotey.ui.components.remoteKey
import app.remotey.ui.theme.RemoteyTheme

/**
 * Key sizes: roomy where the screen allows, compact so a small phone still shows every key at once.
 * No key gets smaller than 48 dp: compact remotes lay their rockers flat instead.
 *
 * @param tall the height of upright rockers, null when there is no room for them.
 */
private enum class Sizes(val row: Dp, val tall: Dp?, val gap: Dp) {
    Roomy(row = 60.dp, tall = 152.dp, gap = 16.dp),
    Wide(row = 60.dp, tall = 152.dp, gap = 12.dp),
    Compact(row = 48.dp, tall = null, gap = 8.dp),
}

private val SIDE = 20.dp
private val WIDE_GAP = 32.dp

/** Room for two flat rockers side by side without any part of them getting smaller than 48 dp. */
private val MIN_KEYS_WIDTH = 284.dp
private val VOLUME_WIDTH = 48.dp * 3
private val CHANNEL_WIDTH = 48.dp * 2 + 28.dp

/** The whole remote when the pad sits beside the keys. */
val WIDE_PAD_WIDTH = 912.dp

private val GAP = 10.dp
val MAX_WIDTH = 460.dp

/** On a tablet the keys stay within reach of each other instead of spreading over the screen. */
val MAX_HEIGHT = 888.dp

/** Called when a key goes down, and again with `repeated` for as long as it is held. */
typealias KeyPress = (key: RemoteKey, repeated: Boolean) -> Unit

/** A layout with the keys this particular TV lacks taken out. */
data class PadKeys(
    val navigation: List<RemoteKey>,
    val keypad: List<RemoteKey>,
    val playback: List<RemoteKey>,
    val volume: Boolean,
    val mute: Boolean,
    val channels: Boolean,
) {
    /** Remotes with many keys get upright volume and channel rockers with the keypad between. */
    val tall: Boolean get() = channels || keypad.size > 2

    companion object {
        fun of(layout: RemoteLayout, missing: Set<RemoteKey>) = PadKeys(
            navigation = layout.navigation - missing,
            keypad = layout.keypad - missing,
            playback = layout.playback - missing,
            volume = layout.volume && RemoteKey.VolumeUp !in missing,
            mute = layout.volume && RemoteKey.Mute !in missing,
            channels = layout.channels && RemoteKey.ChannelUp !in missing,
        )
    }
}

/**
 * The keys of a remote, arranged to fill whatever space there is: one column on a phone, the
 * direction pad beside the other keys when the screen is wide.
 *
 * @param apps the row of app shortcuts, which scrolls under the given distance from the screen edge.
 * @param onMore opens the extra keys; null when this remote has none.
 */
@Composable
fun RemotePad(
    keys: PadKeys,
    accent: Color,
    swipePad: Boolean,
    onSwipePadChange: (Boolean) -> Unit,
    onPress: KeyPress,
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
    apps: @Composable (edge: Dp) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (maxWidth > maxHeight && maxWidth >= 600.dp) {
            val sizes = if (keys.heightBelowPad(Sizes.Wide) <= maxHeight) Sizes.Wide else Sizes.Compact
            val scrolls = keys.heightBelowPad(sizes) > maxHeight
            val keysWidth = ((minOf(maxWidth, WIDE_PAD_WIDTH) - SIDE * 2 - WIDE_GAP) / 2).coerceAtLeast(MIN_KEYS_WIDTH)
            val padWidth = minOf(maxWidth, WIDE_PAD_WIDTH) - SIDE * 2 - WIDE_GAP - keysWidth
            val padHeight = padHeight(maxHeight - 24.dp, minOf(320.dp, padWidth * 0.82f))
            Row(
                Modifier.widthIn(max = WIDE_PAD_WIDTH).fillMaxSize().padding(horizontal = SIDE),
                horizontalArrangement = Arrangement.spacedBy(WIDE_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Navigator(padHeight, accent, swipePad, onSwipePadChange, onPress, onMore, Modifier.weight(1f))
                CompositionLocalProvider(LocalActOnRelease provides scrolls) {
                    Column(
                        Modifier.width(keysWidth).then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                        verticalArrangement = Arrangement.spacedBy(sizes.gap),
                    ) {
                        KeyRows(keys, sizes, onPress)
                        apps(0.dp)
                    }
                }
            }
        } else {
            val sizes = if (maxHeight - keys.heightBelowPad(Sizes.Roomy) >= MIN_PAD) Sizes.Roomy else Sizes.Compact
            val room = maxHeight - keys.heightBelowPad(sizes)
            val scrolls = room < MIN_PAD
            // Wider than this and the disc would run into the buttons in its corners. Remotes with
            // many keys get a smaller one, which also brings its upper arrow closer to the thumb.
            val largest = if (keys.tall) 300.dp else 330.dp
            val padHeight = padHeight(room, minOf(largest, (minOf(maxWidth, MAX_WIDTH) - SIDE * 2) * 0.86f))
            CompositionLocalProvider(LocalActOnRelease provides scrolls) {
                Column(
                    Modifier
                        .widthIn(max = MAX_WIDTH)
                        .fillMaxSize()
                        .then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(bottom = 8.dp),
                    verticalArrangement = if (scrolls) Arrangement.spacedBy(sizes.gap) else Arrangement.SpaceEvenly,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Navigator(padHeight, accent, swipePad, onSwipePadChange, onPress, onMore, Modifier.padding(horizontal = SIDE))
                    KeyRows(keys, sizes, onPress, Modifier.padding(horizontal = SIDE))
                    apps(SIDE)
                }
            }
        }
    }
}

private val MIN_PAD = 190.dp

/** [room] within comfortable limits. In a very narrow window the [largest] disc that fits wins. */
internal fun padHeight(room: Dp, largest: Dp): Dp = room.coerceAtLeast(MIN_PAD).coerceAtMost(largest).coerceAtLeast(48.dp)

/** Everything except the direction pad, with the smallest comfortable gaps. */
private fun PadKeys.heightBelowPad(sizes: Sizes): Dp {
    var height = APP_STRIP_HEIGHT + sizes.gap * 2 + 8.dp
    if (navigation.isNotEmpty()) height += sizes.row + sizes.gap
    height += when {
        tall && sizes.tall != null -> sizes.tall + sizes.gap
        tall && keypad.isNotEmpty() -> (sizes.row + sizes.gap) * 2
        volume || channels || keypad.isNotEmpty() -> sizes.row + sizes.gap
        else -> 0.dp
    }
    if (playback.isNotEmpty()) height += sizes.row + sizes.gap
    return height
}

/** The direction or swipe pad, with the phone-side switches tucked into its corners. */
@Composable
private fun Navigator(
    height: Dp,
    accent: Color,
    swipePad: Boolean,
    onSwipePadChange: (Boolean) -> Unit,
    onPress: KeyPress,
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val inset = if (swipePad) 8.dp else 0.dp
    Box(modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
        if (swipePad) SwipePad(accent, onPress, Modifier.fillMaxSize()) else DirectionPad(height, accent, onPress)
        CornerAction(
            icon = if (swipePad) R.drawable.ic_gamepad else R.drawable.ic_swipe,
            text = if (swipePad) R.string.arrows_short else R.string.swipe_short,
            label = if (swipePad) R.string.use_arrows else R.string.use_swipe_pad,
            onClick = { onSwipePadChange(!swipePad) },
            modifier = Modifier.align(Alignment.BottomStart).padding(inset),
        )
        if (onMore != null) {
            CornerAction(
                icon = R.drawable.ic_more_horiz,
                text = R.string.more_short,
                label = R.string.more_keys,
                onClick = onMore,
                modifier = Modifier.align(Alignment.BottomEnd).padding(inset),
            )
        }
    }
}

@Composable
private fun CornerAction(icon: Int, text: Int, label: Int, onClick: () -> Unit, modifier: Modifier) {
    val description = stringResource(label)
    Column(
        modifier
            .size(56.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick { onClick(); true }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KeyIcon(icon, tint = RemoteyTheme.colors.inkSoft, size = 24.dp)
        TightText { Text(stringResource(text), style = MaterialTheme.typography.labelSmall, color = RemoteyTheme.colors.inkSoft, maxLines = 1) }
    }
}

@Composable
private fun KeyRows(keys: PadKeys, sizes: Sizes, onPress: KeyPress, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(sizes.gap)) {
        if (keys.navigation.isNotEmpty()) KeyRow(keys.navigation, onPress, Modifier.height(sizes.row), captioned = true)
        if (keys.tall && sizes.tall == null) {
            if (keys.volume || keys.channels) {
                Row(Modifier.fillMaxWidth().height(sizes.row), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    if (keys.volume) VolumeRocker(keys.mute, onPress, Modifier.weight(VOLUME_WIDTH.value))
                    if (keys.channels) {
                        WideRocker(RemoteKey.ChannelDown, RemoteKey.ChannelUp, null, R.string.channel_short, onPress, Modifier.weight(CHANNEL_WIDTH.value))
                    }
                }
            }
            if (keys.keypad.isNotEmpty()) KeyRow(keys.keypad, onPress, Modifier.height(sizes.row), captioned = true)
        } else if (keys.tall) {
            Row(
                Modifier.fillMaxWidth().height(checkNotNull(sizes.tall)),
                horizontalArrangement = Arrangement.spacedBy(GAP + 4.dp),
            ) {
                if (keys.volume) {
                    TallRocker(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute.takeIf { keys.mute }, R.string.volume_short, onPress)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(GAP)) {
                    keys.keypad.chunked(2).forEach { pair ->
                        KeyRow(pair, onPress, Modifier.weight(1f), captioned = true)
                    }
                }
                if (keys.channels) {
                    TallRocker(RemoteKey.ChannelUp, RemoteKey.ChannelDown, null, R.string.channel_short, onPress)
                }
            }
        } else if (keys.volume || keys.keypad.isNotEmpty()) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(sizes.row)) {
                // The rocker comes first: the keys beside it shrink before its parts get too small to hit.
                val beside = keys.keypad.size.coerceAtLeast(1)
                val side = ((maxWidth - VOLUME_WIDTH) / beside - GAP).coerceIn(48.dp, 82.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GAP, Alignment.CenterHorizontally)) {
                    keys.keypad.getOrNull(0)?.let { SideKey(it, side, onPress) }
                    if (keys.volume) VolumeRocker(keys.mute, onPress, Modifier.weight(1f))
                    keys.keypad.getOrNull(1)?.let { SideKey(it, side, onPress) }
                }
            }
        }
        if (keys.playback.isNotEmpty()) {
            // Rewind points left and fast forward points right in every language.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                KeyRow(keys.playback, onPress, Modifier.height(sizes.row))
            }
        }
    }
}

@Composable
private fun KeyRow(
    keys: List<RemoteKey>,
    onPress: KeyPress,
    modifier: Modifier = Modifier,
    captioned: Boolean = false,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GAP)) {
        keys.forEach { key ->
            TvKey(key, onPress, Modifier.weight(1f).fillMaxHeight(), captioned)
        }
    }
}

@Composable
private fun SideKey(key: RemoteKey, width: Dp, onPress: KeyPress) =
    TvKey(key, onPress, Modifier.width(width).fillMaxHeight(), captioned = true)

/**
 * Any key, drawn as its icon, its colour, or its name.
 *
 * @param captioned puts a word under the icon, for keys whose icons not everyone knows.
 */
@Composable
fun TvKey(key: RemoteKey, onPress: KeyPress, modifier: Modifier = Modifier, captioned: Boolean = false) {
    val look = key.look
    val label = stringResource(look.label)
    KeySurface(label, { onPress(key, false) }, modifier, onRepeat = { onPress(key, true) }.takeIf { key.repeats }) {
        when {
            (look.icon != null || look.color != null) && captioned -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (look.icon != null) KeyIcon(look.icon, size = 24.dp) else look.color?.let { Swatch(it) }
                TightText {
                    Text(
                        stringResource(look.caption),
                        style = MaterialTheme.typography.labelSmall,
                        color = RemoteyTheme.colors.inkSoft,
                        maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }
            }
            look.icon != null -> KeyIcon(look.icon)
            look.color != null -> Swatch(look.color)
            else -> Text(label, style = MaterialTheme.typography.titleMedium, color = RemoteyTheme.colors.ink, maxLines = 1)
        }
    }
}

/** The colour of a colour key. The edge keeps yellow visible on white. */
@Composable
private fun Swatch(color: Color) {
    Box(
        Modifier
            .padding(vertical = 6.dp)
            .size(width = 30.dp, height = 12.dp)
            .clip(CircleShape)
            .background(color)
            .border(1.dp, lerp(color, Color.Black, 0.45f), CircleShape),
    )
}

@Composable
private fun VolumeRocker(mute: Boolean, onPress: KeyPress, modifier: Modifier) =
    WideRocker(RemoteKey.VolumeDown, RemoteKey.VolumeUp, RemoteKey.Mute.takeIf { mute }, R.string.volume_short, onPress, modifier)

@Composable
private fun WideRocker(down: RemoteKey, up: RemoteKey, middle: RemoteKey?, caption: Int, onPress: KeyPress, modifier: Modifier) {
    Row(modifier.fillMaxHeight().raised(CircleShape), verticalAlignment = Alignment.CenterVertically) {
        RockerPart(down, onPress, Modifier.weight(1f).fillMaxHeight())
        if (middle != null) RockerPart(middle, onPress, Modifier.weight(1f).fillMaxHeight(), quiet = true)
        else RockerCaption(caption)
        RockerPart(up, onPress, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun TallRocker(up: RemoteKey, down: RemoteKey, middle: RemoteKey?, caption: Int, onPress: KeyPress) {
    Column(
        Modifier.width(72.dp).fillMaxHeight().raised(RoundedCornerShape(36.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RockerPart(up, onPress, Modifier.weight(1f).fillMaxWidth())
        if (middle != null) RockerPart(middle, onPress, Modifier.weight(1f).fillMaxWidth(), quiet = true)
        else Box(Modifier.weight(0.7f), contentAlignment = Alignment.Center) { RockerCaption(caption) }
        RockerPart(down, onPress, Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun RockerCaption(text: Int) {
    TightText {
        Text(
            stringResource(text),
            style = MaterialTheme.typography.labelMedium,
            color = RemoteyTheme.colors.inkSoft,
            maxLines = 1,
            // The keys on either side already say "Volume up" and "Volume down".
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@Composable
private fun RockerPart(key: RemoteKey, onPress: KeyPress, modifier: Modifier, quiet: Boolean = false) {
    var pressed by remember { mutableStateOf(false) }
    val colors = RemoteyTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .background(if (pressed) colors.keyPressed else Color.Transparent)
            .keySemantics(stringResource(key.look.label)) { onPress(key, false) }
            .remoteKey(
                repeats = { key.repeats },
                onPressedAt = { pressed = it != null },
                onRepeat = { onPress(key, true) },
                onPress = { onPress(key, false) },
            ),
    ) {
        KeyIcon(checkNotNull(key.look.icon), tint = if (quiet) colors.inkSoft else colors.ink, size = if (quiet) 22.dp else 26.dp)
    }
}
