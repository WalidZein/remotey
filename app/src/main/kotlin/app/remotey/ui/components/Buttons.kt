package app.remotey.ui.components

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.ui.theme.RemoteyTheme
import app.remotey.ui.theme.readableInk

/** Opens the phone's Wi-Fi settings. */
@Composable
fun WifiSettingsButton(modifier: Modifier = Modifier, color: Color = RemoteyTheme.colors.brand) {
    val context = LocalContext.current
    MainButton(
        stringResource(R.string.open_wifi_settings),
        {
            try {
                context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                // Some locked-down phones have no such screen; the words above still say what to do.
            }
        },
        modifier,
        color,
    )
}

/** The one thing we expect the user to do on a screen. */
@Composable
fun MainButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = RemoteyTheme.colors.brand,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = color.readableInk,
            disabledContainerColor = RemoteyTheme.colors.line,
            disabledContentColor = RemoteyTheme.colors.inkSoft,
        ),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
        modifier = modifier.heightIn(min = 56.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = RemoteyTheme.colors.ink) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}
