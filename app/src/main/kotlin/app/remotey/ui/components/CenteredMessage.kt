package app.remotey.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.remotey.ui.theme.RemoteyTheme

/**
 * A full-screen picture and message with its actions at the bottom, under the thumb. The actions
 * keep a fixed place, so nothing jumps when one message follows another. On a phone held sideways
 * the picture moves next to the words, so that the actions stay on screen.
 */
@Composable
fun CenteredMessage(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    art: @Composable () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val screenHeight = maxHeight
        if (screenHeight < SHORT && maxWidth > screenHeight) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { art() }
                Column(
                    Modifier
                        .weight(1.2f)
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = screenHeight)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Words(title, body)
                    Spacer(Modifier.height(20.dp))
                    actions()
                }
            }
            return@BoxWithConstraints
        }
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = screenHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                Modifier.heightIn(min = screenHeight - ACTIONS_HEIGHT).padding(horizontal = 32.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                art()
                Spacer(Modifier.height(36.dp))
                Words(title, body)
            }
            Column(
                Modifier.fillMaxWidth().heightIn(min = ACTIONS_HEIGHT).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { actions() }
        }
    }
}

@Composable
private fun Words(title: String, body: String) {
    Text(
        title,
        style = MaterialTheme.typography.displaySmall,
        color = RemoteyTheme.colors.ink,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
    )
    Spacer(Modifier.height(12.dp))
    Text(
        body,
        style = MaterialTheme.typography.bodyLarge,
        color = RemoteyTheme.colors.inkSoft,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = 340.dp),
    )
}

private val ACTIONS_HEIGHT = 140.dp
private val SHORT = 420.dp
