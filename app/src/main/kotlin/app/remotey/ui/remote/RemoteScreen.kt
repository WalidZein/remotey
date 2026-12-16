package app.remotey.ui.remote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.remotey.BuildConfig
import app.remotey.R
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteKey
import app.remotey.core.TvBrand
import app.remotey.data.Settings
import app.remotey.ui.LocalVolumeButtons
import app.remotey.ui.components.KeyIcon
import app.remotey.ui.components.KeySurface
import app.remotey.ui.components.RoundAction
import app.remotey.ui.theme.RemoteyTheme
import kotlinx.coroutines.flow.collectLatest

private enum class Overlay { None, Typing, MoreKeys, Apps }

@Composable
fun RemoteScreen(
    viewModel: RemoteViewModel,
    settings: Settings,
    onSwipePadChange: (Boolean) -> Unit,
    onChooseTv: () -> Unit,
    onGone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.start()
        onStopOrDispose { viewModel.stop() }
    }
    LaunchedEffect(state.gone) { if (state.gone) onGone() }

    val messages = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.failedLaunches.collectLatest { app -> messages.showSnackbar(resources.getString(R.string.app_did_not_open, app.name)) }
    }

    val brand = state.brand ?: return
    var overlay by rememberSaveable { mutableStateOf(Overlay.None) }
    val accent = Color(brand.accent)
    val keys = PadKeys.of(brand.layout, state.capabilities.missingKeys)

    val more = brand.layout.more.map { it.copy(keys = it.keys - state.capabilities.missingKeys) }.filter { it.keys.isNotEmpty() }

    LocalVolumeButtons.current.Handle(enabled = settings.volumeButtons && keys.volume && state.link == Link.Ready, viewModel::press)
    BackHandler(enabled = overlay == Overlay.Typing) { overlay = Overlay.None }

    Box(Modifier.fillMaxSize().background(RemoteyTheme.colors.ground), contentAlignment = Alignment.Center) {
        // On a tablet the name stays with the keys instead of at the far end of the screen.
        Column(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing).heightIn(max = MAX_HEIGHT).fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TopBar(
                name = state.tv?.name.orEmpty(),
                status = state.link.status(brand),
                // For judging button speed on real TVs; test builds only.
                answerMs = state.answerMs.takeIf { BuildConfig.DEBUG && state.link == Link.Ready },
                ready = state.link == Link.Ready,
                showPower = brand.layout.power && RemoteKey.Power !in state.capabilities.missingKeys && state.link == Link.Ready,
                showKeyboard = state.capabilities.textInput && state.link == Link.Ready,
                onChooseTv = onChooseTv,
                onKeyboard = {
                    viewModel.startTyping()
                    overlay = Overlay.Typing
                },
                onPower = { viewModel.press(RemoteKey.Power) },
                modifier = Modifier.widthIn(max = if (isLandscape()) WIDE_PAD_WIDTH else MAX_WIDTH),
            )
            Crossfade(state.link.screen, Modifier.weight(1f)) { screen ->
                // The panels fade out with the last state they had, so each reads its own.
                when (screen) {
                    LinkScreen.Pad -> RemotePad(
                        keys = keys,
                        accent = accent,
                        swipePad = settings.swipePad,
                        onSwipePadChange = onSwipePadChange,
                        onPress = viewModel::press,
                        onMore = { overlay = Overlay.MoreKeys }.takeIf { more.isNotEmpty() },
                        modifier = Modifier.alpha(if (state.link == Link.Ready) 1f else 0.45f),
                    ) { edge ->
                        AppStrip(state.favorites, viewModel::icon, viewModel::launchApp, { overlay = Overlay.Apps }, edge)
                    }

                    LinkScreen.EnterCode -> {
                        val pairing = state.link as? Link.Pairing
                        val challenge = pairing?.challenge as? PairingChallenge.EnterCode ?: return@Crossfade
                        EnterCodePanel(challenge, pairing.checking, pairing.rejections, accent, viewModel::submitCode, viewModel::retry)
                    }

                    LinkScreen.Approve -> ApproveOnTvPanel(brand, accent)

                    LinkScreen.Problem -> ProblemPanel(
                        reason = (state.link as? Link.Problem ?: return@Crossfade).reason,
                        tvName = state.tv?.name.orEmpty(),
                        brand = brand,
                        accent = accent,
                        canTurnOn = brand.canWake,
                        offline = state.offline,
                        onRetry = viewModel::retry,
                        onTurnOn = viewModel::turnOn,
                        onPairAgain = viewModel::pairAgain,
                        onChooseTv = onChooseTv,
                    )
                }
            }
        }

        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)) { message ->
            Snackbar(message, containerColor = RemoteyTheme.colors.ink, contentColor = RemoteyTheme.colors.ground, shape = RoundedCornerShape(16.dp))
        }

        AnimatedVisibility(
            visible = overlay == Overlay.Typing,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val typed by viewModel.typed.collectAsStateWithLifecycle()
            TypePanel(
                text = typed,
                accent = accent,
                hasEnter = RemoteKey.Enter !in state.capabilities.missingKeys,
                onTextChange = viewModel::type,
                onPress = { viewModel.press(it) },
                onClose = { overlay = Overlay.None },
            )
        }
    }

    when (overlay) {
        Overlay.None, Overlay.Typing -> Unit
        Overlay.MoreKeys -> MoreKeysSheet(
            groups = more,
            onPress = viewModel::press,
            onDismiss = { overlay = Overlay.None },
        )

        Overlay.Apps -> AllAppsSheet(
            apps = state.apps,
            favorites = state.favorites,
            accent = accent,
            loadIcon = viewModel::icon,
            onLaunch = { app ->
                viewModel.launchApp(app)
                overlay = Overlay.None
            },
            onToggleFavorite = viewModel::toggleFavorite,
            onDismiss = { overlay = Overlay.None },
        )
    }
}

private enum class LinkScreen { Pad, EnterCode, Approve, Problem }

private val Link.screen: LinkScreen
    get() = when (this) {
        Link.Ready, Link.Connecting, Link.Waking -> LinkScreen.Pad
        is Link.Pairing -> if (challenge is PairingChallenge.EnterCode) LinkScreen.EnterCode else LinkScreen.Approve
        is Link.Problem -> LinkScreen.Problem
    }

@Composable
private fun Link.status(brand: TvBrand): String = when (this) {
    Link.Ready -> if (brand.beta) stringResource(R.string.brand_beta, brand.displayName) else brand.displayName
    Link.Connecting -> stringResource(R.string.connecting)
    Link.Waking -> stringResource(R.string.turning_on)
    is Link.Pairing -> stringResource(R.string.pairing)
    is Link.Problem -> stringResource(R.string.not_connected)
}

@Composable
private fun isLandscape() = LocalWindowInfo.current.containerSize.run { width > height }

/** The name and power button line up with the keys below them. */
@Composable
private fun TopBar(
    name: String,
    status: String,
    answerMs: Long?,
    ready: Boolean,
    showPower: Boolean,
    showKeyboard: Boolean,
    onChooseTv: () -> Unit,
    onKeyboard: () -> Unit,
    onPower: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemoteyTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 68.dp).padding(start = 8.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClickLabel = stringResource(R.string.change_tv), role = Role.Button, onClick = onChooseTv)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                    maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                KeyIcon(R.drawable.ic_expand_more, tint = colors.inkSoft, size = 24.dp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (ready) colors.good else colors.inkSoft))
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (answerMs != null) Text("$answerMs ms", style = MaterialTheme.typography.bodySmall, color = colors.inkSoft)
            }
        }
        if (showKeyboard) RoundAction(R.drawable.ic_keyboard, R.string.type_on_tv, onKeyboard)
        if (showPower) {
            KeySurface(stringResource(R.string.key_power), onPower, Modifier.size(48.dp)) {
                KeyIcon(R.drawable.ic_power_settings_new, tint = colors.danger, size = 24.dp)
            }
        }
    }
}
