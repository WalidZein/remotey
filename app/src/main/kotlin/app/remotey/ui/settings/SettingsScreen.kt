package app.remotey.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.remotey.BuildConfig
import app.remotey.R
import app.remotey.data.Settings
import app.remotey.data.ThemeMode
import app.remotey.ui.components.RoundAction
import app.remotey.ui.theme.RemoteyTheme

@Composable
fun SettingsScreen(
    settings: Settings,
    onThemeChange: (ThemeMode) -> Unit,
    onVolumeButtonsChange: (Boolean) -> Unit,
    onHapticsChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val colors = RemoteyTheme.colors
    Box(
        Modifier.fillMaxSize().background(colors.ground).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Row(Modifier.height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundAction(R.drawable.ic_arrow_back, R.string.back, onBack)
            }
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.settings),
                    style = MaterialTheme.typography.displaySmall,
                    color = colors.ink,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() },
                )
                Card {
                    SwitchRow(R.string.setting_volume, R.string.setting_volume_body, settings.volumeButtons, onVolumeButtonsChange)
                    SwitchRow(R.string.setting_haptics, R.string.setting_haptics_body, settings.haptics, onHapticsChange)
                }
                Card {
                    Text(
                        stringResource(R.string.setting_theme),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.ink,
                        modifier = Modifier.padding(start = 18.dp, top = 16.dp),
                    )
                    ThemePicker(settings.theme, onThemeChange)
                }
                Card {
                    val links = LocalUriHandler.current
                    LinkRow(R.string.about_source, R.string.about_source_body) { links.openUri(SOURCE_URL) }
                    LinkRow(R.string.about_privacy, R.string.about_privacy_body) { links.openUri("$SOURCE_URL/blob/main/PRIVACY.md") }
                    LinkRow(R.string.about_problem, R.string.about_problem_body) { links.openUri("$SOURCE_URL/issues") }
                }
                Text(
                    stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSoft,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
                Text(
                    stringResource(R.string.about_trademarks),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSoft,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

private const val SOURCE_URL = "https://github.com/WalidZein/remotey"

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(RemoteyTheme.colors.panel), content = content)
}

@Composable
private fun SwitchRow(title: Int, body: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = RemoteyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RowText(title, body, Modifier.weight(1f))
        Switch(
            checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                // Lime on white is hard to see, so in light the lime moves to the thumb.
                checkedTrackColor = if (colors.isDark) colors.brand else colors.ink,
                checkedThumbColor = if (colors.isDark) colors.onBrand else colors.brand,
                uncheckedTrackColor = colors.well,
                uncheckedThumbColor = colors.inkSoft,
                uncheckedBorderColor = colors.inkSoft,
            ),
        )
    }
}

@Composable
private fun LinkRow(title: Int, body: Int, onClick: () -> Unit) {
    RowText(title, body, Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 14.dp))
}

@Composable
private fun RowText(title: Int, body: Int, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = RemoteyTheme.colors.ink)
        Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = RemoteyTheme.colors.inkSoft)
    }
}

@Composable
private fun ThemePicker(selected: ThemeMode, onChange: (ThemeMode) -> Unit) {
    val colors = RemoteyTheme.colors
    Row(
        Modifier
            .padding(14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.well)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        ThemeMode.entries.forEach { mode ->
            val isSelected = mode == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isSelected) colors.keyTop else colors.well)
                    .then(if (isSelected) Modifier.border(2.dp, if (colors.isDark) colors.brand else colors.ink, RoundedCornerShape(12.dp)) else Modifier)
                    .selectable(isSelected, role = Role.RadioButton) { onChange(mode) }
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        when (mode) {
                            ThemeMode.System -> R.string.theme_system
                            ThemeMode.Dark -> R.string.theme_dark
                            ThemeMode.Light -> R.string.theme_light
                        },
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) colors.ink else colors.inkSoft,
                )
            }
        }
    }
}
