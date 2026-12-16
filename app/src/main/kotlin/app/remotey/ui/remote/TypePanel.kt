package app.remotey.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.core.RemoteKey
import app.remotey.ui.components.RoundAction
import app.remotey.ui.theme.RemoteyTheme
import app.remotey.ui.theme.visibleOn

/**
 * Types on the TV as the user types on the phone. [text] is what they typed so far.
 *
 * @param hasEnter whether the TV can be told to start the search or go to the next box.
 */
@Composable
fun TypePanel(
    text: String,
    accent: Color,
    hasEnter: Boolean,
    onTextChange: (String) -> Unit,
    onPress: (RemoteKey) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemoteyTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The cursor lives here and the text outside. Text that arrives from outside gets the cursor at its end.
    // Only the cursor is kept through a rotation here; what was typed is never written to storage.
    var cursor by rememberSaveable { mutableIntStateOf(text.length) }
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(cursor.coerceAtMost(text.length)))) }
    if (field.text != text) {
        field = TextFieldValue(text, TextRange(text.length))
        cursor = text.length
    }
    fun edit(value: TextFieldValue) {
        field = value
        cursor = value.selection.end
        if (value.text != text) onTextChange(value.text)
    }

    val short = LocalWindowInfo.current.containerSize.run { width > height }
    val input = @Composable { modifier: Modifier ->
        TextField(
            value = field,
            onValueChange = { edit(it.onOneLine()) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            shape = FIELD_SHAPE,
            placeholder = { Text(stringResource(R.string.type_placeholder), color = colors.inkSoft) },
            trailingIcon = {
                RoundAction(R.drawable.ic_backspace, R.string.key_backspace, onClick = {
                    if (text.isEmpty()) onPress(RemoteKey.Backspace) else edit(field.deleteBack())
                }, tint = colors.inkSoft)
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = colors.well,
                unfocusedContainerColor = colors.well,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = if (colors.isDark) accent else colors.ink,
            ),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = if (hasEnter) ImeAction.Search else ImeAction.Done),
            keyboardActions = KeyboardActions(onSearch = { onPress(RemoteKey.Enter) }, onDone = { onClose() }),
            modifier = modifier
                .border(2.dp, accent.visibleOn(colors.well, fallback = colors.ink), FIELD_SHAPE)
                .focusRequester(focus)
                .onPreviewKeyEvent { event ->
                    // With nothing typed here, backspace still clears text already on the TV.
                    val clearsTv = event.key == Key.Backspace && text.isEmpty()
                    if (clearsTv && event.type == KeyEventType.KeyDown) onPress(RemoteKey.Backspace)
                    clearsTv
                },
        )
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(colors.panel)
            // Touches on the panel itself stop here instead of pressing the keys underneath.
            .pointerInput(Unit) { }
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
    ) {
        val close = @Composable { RoundAction(R.drawable.ic_close, R.string.close_keyboard, onClose) }
        if (short) {
            // Next to the phone's own keyboard there is only room for what matters.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                input(Modifier.weight(1f))
                close()
            }
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.type_on_tv),
                style = MaterialTheme.typography.titleLarge,
                color = colors.ink,
                modifier = Modifier.weight(1f),
            )
            close()
        }
        Text(
            stringResource(R.string.type_on_tv_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSoft,
            modifier = Modifier.padding(end = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        input(Modifier.fillMaxWidth().padding(end = 8.dp))
    }
}

private val FIELD_SHAPE = RoundedCornerShape(18.dp)

/** Pasted text often ends in a line break, which a text box on a TV has no use for. */
internal fun TextFieldValue.onOneLine(): TextFieldValue {
    if ('\n' !in text) return this
    fun shifted(position: Int) = position - text.take(position).count { it == '\n' }
    return TextFieldValue(text.replace("\n", ""), TextRange(shifted(selection.start), shifted(selection.end)))
}

/** What the backspace key does: removes the selection, or else the character before the cursor. */
internal fun TextFieldValue.deleteBack(): TextFieldValue {
    val end = selection.max
    val start = when {
        !selection.collapsed -> selection.min
        end == 0 -> return this
        else -> text.offsetByCodePoints(end, -1)
    }
    return TextFieldValue(text.removeRange(start, end), TextRange(start))
}
