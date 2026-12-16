package app.remotey.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.remotey.core.CodeAlphabet
import app.remotey.ui.theme.RemoteyTheme

/** One box per character of the code on the TV. */
@Composable
fun CodeField(
    code: String,
    onCodeChange: (String) -> Unit,
    length: Int,
    alphabet: CodeAlphabet,
    label: String,
    accent: Color,
    isWrong: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = RemoteyTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(enabled) { if (enabled) focus.requestFocus() }
    BasicTextField(
        value = TextFieldValue(code, TextRange(code.length)),
        onValueChange = { typed -> onCodeChange(typed.text.uppercase().filter(alphabet::accepts).take(length)) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            // The password type keeps suggestions and autocorrect away from letters in a code.
            keyboardType = if (alphabet == CodeAlphabet.Digits) KeyboardType.Number else KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        modifier = modifier.focusRequester(focus).semantics { contentDescription = label },
        decorationBox = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                repeat(length) { index ->
                    val shape = RoundedCornerShape(14.dp)
                    val active = index == code.length && enabled
                    val edge = when {
                        isWrong -> colors.danger
                        active -> if (colors.isDark) accent else colors.ink
                        else -> colors.outline
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .widthIn(max = 60.dp)
                            .aspectRatio(0.82f)
                            .clip(shape)
                            .background(colors.panel)
                            .border(if (active) 3.dp else 1.5.dp, edge, shape),
                    ) {
                        Text(code.getOrNull(index)?.toString().orEmpty(), style = MaterialTheme.typography.headlineMedium, color = colors.ink)
                    }
                }
            }
        },
    )
}

private fun CodeAlphabet.accepts(char: Char): Boolean = when (this) {
    CodeAlphabet.Digits -> char in '0'..'9'
    CodeAlphabet.Hexadecimal -> char in '0'..'9' || char in 'A'..'F'
}
