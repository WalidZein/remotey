package app.remotey

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.remotey.data.Settings
import app.remotey.ui.LocalVolumeButtons
import app.remotey.ui.RemoteyUi
import app.remotey.ui.VolumeButtons
import app.remotey.ui.theme.RemoteyTheme
import app.remotey.ui.theme.isDark
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val volumeButtons = VolumeButtons()

    private class Start(val settings: Settings, val lastTvId: String?)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val container = (application as RemoteyApp).container
        val start = mutableStateOf<Start?>(null)
        // Hold the splash for the moment it takes to read which TV was used last.
        splash.setKeepOnScreenCondition { start.value == null }
        lifecycleScope.launch {
            start.value = Start(
                settings = container.settings.settings.first(),
                lastTvId = container.tvs.tvs.first().firstOrNull { container.brands.byId(it.brandId) != null }?.id,
            )
        }
        enableEdgeToEdge()
        setContent {
            val ready = start.value ?: return@setContent
            val settings by container.settings.settings.collectAsStateWithLifecycle(ready.settings)
            val dark = settings.theme.isDark()
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            RemoteyTheme(settings.theme) {
                CompositionLocalProvider(LocalVolumeButtons provides volumeButtons) {
                    RemoteyUi(container, settings, ready.lastTvId)
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        volumeButtons.onKeyDown(keyCode, repeated = event.repeatCount > 0) || super.onKeyDown(keyCode, event)

    // Letting the release through would make the phone beep at its own volume.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        volumeButtons.handles(keyCode) || super.onKeyUp(keyCode, event)
}
