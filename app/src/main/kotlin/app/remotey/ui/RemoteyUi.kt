package app.remotey.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.remotey.AppContainer
import app.remotey.data.Settings
import app.remotey.ui.components.LocalHaptics
import app.remotey.ui.remote.RemoteScreen
import app.remotey.ui.remote.RemoteViewModel
import app.remotey.ui.settings.SettingsScreen
import app.remotey.ui.tvlist.TvListScreen
import app.remotey.ui.tvlist.TvListViewModel
import kotlinx.coroutines.launch

/** Deeper screens have a higher [depth], which decides the direction screens slide. */
private enum class Screen(val depth: Int) { Welcome(0), Remote(0), TvList(1), Settings(2) }

/**
 * The whole app: a remote, with the list of TVs and the settings behind it.
 *
 * @param lastTvId the TV to open straight away, or null when none has been used yet.
 */
@Composable
fun RemoteyUi(container: AppContainer, settings: Settings, lastTvId: String?) {
    var tvId by rememberSaveable { mutableStateOf(lastTvId) }
    var screen by rememberSaveable {
        mutableStateOf(if (lastTvId != null) Screen.Remote else if (settings.welcomed) Screen.TvList else Screen.Welcome)
    }
    val scope = rememberCoroutineScope()

    val leaveTvList = { screen = Screen.Remote }.takeIf { tvId != null }
    BackHandler(screen == Screen.TvList && leaveTvList != null) { leaveTvList?.invoke() }
    BackHandler(screen == Screen.Settings) { screen = Screen.TvList }

    CompositionLocalProvider(LocalHaptics provides settings.haptics) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                val direction = if (targetState.depth >= initialState.depth) 1 else -1
                (fadeIn() + slideInHorizontally { it / 8 * direction }) togetherWith
                    (fadeOut() + slideOutHorizontally { -it / 8 * direction })
            },
        ) { current ->
            when (current) {
                Screen.Welcome -> WelcomeScreen(
                    onStart = {
                        scope.launch { container.settings.setWelcomed() }
                        screen = Screen.TvList
                    },
                )

                Screen.TvList -> TvListScreen(
                    viewModel = viewModel(factory = tvListFactory(container)),
                    onOpen = { id ->
                        tvId = id
                        screen = Screen.Remote
                    },
                    onForgotten = { id -> if (id == tvId) tvId = null },
                    onSettings = { screen = Screen.Settings },
                    onBack = leaveTvList,
                )

                Screen.Remote -> tvId?.let { id ->
                    RemoteScreen(
                        viewModel = viewModel(key = id, factory = remoteFactory(container, id)),
                        settings = settings,
                        onSwipePadChange = { scope.launch { container.settings.setSwipePad(it) } },
                        onChooseTv = { screen = Screen.TvList },
                        onGone = {
                            tvId = null
                            screen = Screen.TvList
                        },
                    )
                }

                Screen.Settings -> SettingsScreen(
                    settings = settings,
                    onThemeChange = { scope.launch { container.settings.setTheme(it) } },
                    onVolumeButtonsChange = { scope.launch { container.settings.setVolumeButtons(it) } },
                    onHapticsChange = { scope.launch { container.settings.setHaptics(it) } },
                    onBack = { screen = Screen.TvList },
                )
            }
        }
    }
}

private fun tvListFactory(container: AppContainer) = viewModelFactory {
    initializer {
        TvListViewModel(container.tvs, container.finder, container.brands::byId, container.network.onLocalNetwork)
    }
}

private fun remoteFactory(container: AppContainer, tvId: String) = viewModelFactory {
    initializer { RemoteViewModel(tvId, container.tvs, container.finder, container.brands::byId, container.network.onLocalNetwork) }
}
