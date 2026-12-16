package app.remotey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.ui.components.CenteredMessage
import app.remotey.ui.components.MainButton
import app.remotey.ui.components.TvSearchArt
import app.remotey.ui.theme.RemoteyTheme

/** Shown once, the first time the app opens. */
@Composable
fun WelcomeScreen(onStart: () -> Unit) {
    Box(Modifier.fillMaxSize().background(RemoteyTheme.colors.ground).windowInsetsPadding(WindowInsets.safeDrawing)) {
        CenteredMessage(
            title = stringResource(R.string.welcome_title),
            body = stringResource(R.string.welcome_body),
            art = { TvSearchArt(Modifier.size(260.dp)) },
        ) {
            MainButton(stringResource(R.string.find_my_tv), onStart, Modifier.fillMaxWidth())
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.welcome_promise),
                style = MaterialTheme.typography.bodySmall,
                color = RemoteyTheme.colors.inkSoft,
                textAlign = TextAlign.Center,
            )
        }
    }
}
