package app.remotey.ui.remote

import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.core.TvApp
import app.remotey.ui.components.KeyIcon
import app.remotey.ui.components.KeySurface
import app.remotey.ui.components.RemoteySheet
import app.remotey.ui.components.TightText
import app.remotey.ui.components.rememberHaptics
import app.remotey.ui.theme.RemoteyTheme
import app.remotey.ui.theme.readableInk
import app.remotey.ui.theme.visibleOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val APP_STRIP_HEIGHT = 60.dp
private val TILE_SHAPE = RoundedCornerShape(16.dp)
private val TILE_GAP = 10.dp
private val MIN_TILE = 80.dp
private val PEEK = 14.dp

/** A single shortcut does not stretch over the whole row. */
private const val MIN_SHARE = 3

/** Loads an app's picture from the TV, or null when it has none. */
typealias LoadIcon = suspend (TvApp) -> ByteArray?

@Composable
fun AppStrip(
    apps: List<TvApp>,
    loadIcon: LoadIcon,
    onLaunch: (TvApp) -> Unit,
    onShowAll: () -> Unit,
    edge: Dp,
    modifier: Modifier = Modifier,
) {
    val tick = rememberHaptics()
    Row(
        modifier.fillMaxWidth().height(APP_STRIP_HEIGHT).padding(end = edge),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (apps.isEmpty()) ChooseFavorites(onShowAll, Modifier.weight(1f).padding(start = edge))
        else BoxWithConstraints(Modifier.weight(1f)) {
            val tile = tileWidth(maxWidth - edge, apps.size)
            val scroll = rememberLazyListState()
            LazyRow(
                state = scroll,
                flingBehavior = rememberSnapFlingBehavior(scroll, SnapPosition.Start),
                horizontalArrangement = Arrangement.spacedBy(TILE_GAP),
                contentPadding = PaddingValues(start = edge),
            ) {
                items(apps, key = { it.id }) { app ->
                    val description = stringResource(R.string.open_app, app.name)
                    // Part of a letter in the glimpse of the next tile looks like a mistake.
                    val showName by remember(app.id) { derivedStateOf { scroll.layoutInfo.showsMostOf(app.id) } }
                    AppPicture(
                        app,
                        loadIcon,
                        Modifier
                            .size(width = tile, height = APP_STRIP_HEIGHT)
                            .clip(TILE_SHAPE)
                            .clickable(role = Role.Button) {
                                tick(HapticFeedbackConstants.KEYBOARD_TAP)
                                onLaunch(app)
                            }
                            .semantics { contentDescription = description },
                        nameAlpha = if (showName) 1f else 0f,
                    )
                }
            }
        }
        KeySurface(
            stringResource(R.string.all_apps),
            onShowAll,
            Modifier.size(width = 60.dp, height = APP_STRIP_HEIGHT),
            shape = TILE_SHAPE,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                KeyIcon(R.drawable.ic_apps, size = 24.dp)
                TightText {
                    Text(
                        stringResource(R.string.apps),
                        style = MaterialTheme.typography.labelSmall,
                        color = RemoteyTheme.colors.inkSoft,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }
            }
        }
    }
}

/** As many whole tiles as fit, plus a glimpse of the next one to show that the row scrolls. */
private fun tileWidth(room: Dp, count: Int): Dp {
    val fit = ((room - PEEK) / (MIN_TILE + TILE_GAP)).toInt().coerceAtLeast(1)
    return if (count <= fit) (room - TILE_GAP * (count - 1)) / count.coerceAtLeast(MIN_SHARE).toFloat()
    else (room - PEEK) / fit.toFloat() - TILE_GAP
}

private fun LazyListLayoutInfo.showsMostOf(key: Any): Boolean {
    val tile = visibleItemsInfo.find { it.key == key } ?: return false
    return tile.offset + tile.size * 2 / 3 <= viewportEndOffset
}

@Composable
private fun ChooseFavorites(onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier.fillMaxHeight().clip(TILE_SHAPE).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(R.string.choose_favorites), style = MaterialTheme.typography.titleSmall, color = RemoteyTheme.colors.inkSoft)
    }
}

/** The TV's own picture of the app, or else its name (just the first letter unless [named]) on the app's colour. */
@Composable
private fun AppPicture(app: TvApp, loadIcon: LoadIcon, modifier: Modifier = Modifier, named: Boolean = true, nameAlpha: Float = 1f) {
    val picture by produceState<ImageBitmap?>(null, app.id, app.iconRef) {
        value = loadIcon(app)?.let { bytes ->
            withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }
    }
    val known = knownAppColor(app.name)
    val tint = known ?: if (RemoteyTheme.colors.isDark) RemoteyTheme.colors.keyTop else RemoteyTheme.colors.line
    Box(modifier.background(tint), contentAlignment = Alignment.Center) {
        val loaded = picture
        if (loaded != null) {
            Image(loaded, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            TightText {
                Text(
                    if (named) app.shortName else app.name.take(1).uppercase(),
                    style = if (named) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleLarge,
                    color = known?.readableInk ?: RemoteyTheme.colors.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alpha(nameAlpha).padding(horizontal = 6.dp).clearAndSetSemantics { },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllAppsSheet(
    apps: List<TvApp>,
    favorites: List<TvApp>,
    accent: Color,
    loadIcon: LoadIcon,
    onLaunch: (TvApp) -> Unit,
    onToggleFavorite: (TvApp) -> Unit,
    onDismiss: () -> Unit,
) {
    val favoriteIds = favorites.mapTo(mutableSetOf()) { it.id }
    // Shortcuts chosen earlier stay listed even if the TV stops reporting them, so they can be removed.
    val listed = apps + favorites.filter { favorite -> apps.none { it.id == favorite.id } }
    RemoteySheet(title = stringResource(R.string.apps), onDismiss = onDismiss) {
        Text(
            stringResource(R.string.apps_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = RemoteyTheme.colors.inkSoft,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(12.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.navigationBarsPadding()) {
            items(listed, key = { it.id }) { app ->
                AppRow(app, app.id in favoriteIds, accent, loadIcon, { onLaunch(app) }, { onToggleFavorite(app) })
            }
        }
    }
}

@Composable
private fun AppRow(
    app: TvApp,
    favorite: Boolean,
    accent: Color,
    loadIcon: LoadIcon,
    onLaunch: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val colors = RemoteyTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.open_app, app.name), onClick = onLaunch)
            .heightIn(min = 68.dp)
            .padding(start = 24.dp, end = 12.dp),
    ) {
        AppPicture(app, loadIcon, Modifier.width(74.dp).aspectRatio(1.5f).clip(RoundedCornerShape(12.dp)), named = false)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(app.name, style = MaterialTheme.typography.titleMedium, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val label = stringResource(if (favorite) R.string.remove_shortcut else R.string.add_shortcut, app.name)
        IconToggleButton(checked = favorite, onCheckedChange = { onToggleFavorite() }, modifier = Modifier.size(48.dp)) {
            Icon(
                painterResource(if (favorite) R.drawable.ic_star else R.drawable.ic_star_outline),
                contentDescription = label,
                tint = if (favorite) accent.visibleOn(colors.panel, fallback = colors.ink) else colors.inkSoft,
            )
        }
    }
}

/** "Spotify - Music and Podcasts" is just "Spotify" on a small tile. */
private val TvApp.shortName: String get() = name.split(" - ", " – ", ": ").first().ifBlank { name }

/** Colours people associate with the big apps, so they can be found without reading. */
private fun knownAppColor(name: String): Color? = KNOWN_COLORS.entries.firstOrNull { name.contains(it.key, ignoreCase = true) }?.value

private val KNOWN_COLORS = mapOf(
    "Netflix" to Color(0xFFB81D24),
    "YouTube" to Color(0xFFE62117),
    "Prime" to Color(0xFF1A6FB0),
    "Disney" to Color(0xFF14307E),
    "Hulu" to Color(0xFF1CB764),
    "Max" to Color(0xFF2A2AB8),
    "Apple" to Color(0xFF2C2C30),
    "Spotify" to Color(0xFF1DB954),
    "Plex" to Color(0xFFE5A00D),
    "Twitch" to Color(0xFF8147E8),
    "Paramount" to Color(0xFF0B57D8),
    "Peacock" to Color(0xFF1D1D22),
    "Tubi" to Color(0xFF6C21D9),
)
