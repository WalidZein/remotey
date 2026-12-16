package app.remotey.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.core.KeyGroup
import app.remotey.ui.components.LocalActOnRelease
import app.remotey.ui.components.RemoteySheet
import app.remotey.ui.theme.RemoteyTheme

/** The keys most people rarely need: numbers, colours and inputs. */
@Composable
fun MoreKeysSheet(groups: List<KeyGroup>, onPress: KeyPress, onDismiss: () -> Unit) {
    RemoteySheet(title = stringResource(R.string.more_keys), onDismiss = onDismiss) {
        CompositionLocalProvider(LocalActOnRelease provides true) { KeyGroups(groups, onPress) }
    }
}

@Composable
private fun KeyGroups(groups: List<KeyGroup>, onPress: KeyPress) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        groups.forEach { group ->
            Text(
                stringResource(group.title),
                style = MaterialTheme.typography.titleSmall,
                color = RemoteyTheme.colors.inkSoft,
                modifier = Modifier.padding(top = 10.dp).semantics { heading() },
            )
            val perRow = if (group.keys.size == 4) 4 else 3
            group.keys.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // A lone last key, the 0, sits in the middle as on every number pad.
                    val padding = perRow - row.size
                    repeat(padding / 2) { Box(Modifier.weight(1f)) }
                    row.forEach { key -> TvKey(key, onPress, Modifier.weight(1f).height(56.dp), captioned = true) }
                    repeat(padding - padding / 2) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
    }
