package app.remotey.ui.remote

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.remotey.R
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.TvBrand
import app.remotey.ui.components.CodeField
import app.remotey.ui.components.MainButton
import app.remotey.ui.components.QuietButton
import app.remotey.ui.components.TvCodeArt
import app.remotey.ui.components.TvSearchArt
import app.remotey.ui.components.WifiSettingsButton
import app.remotey.ui.theme.RemoteyTheme

/** Type the code that the TV is showing. Sends itself once the last character is in. */
@Composable
fun EnterCodePanel(
    challenge: PairingChallenge.EnterCode,
    checking: Boolean,
    rejections: Int,
    accent: Color,
    onSubmit: (String) -> Unit,
    onNewCode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var code by rememberSaveable { mutableStateOf("") }
    var rejected by rememberSaveable { mutableStateOf(false) }
    var seenRejections by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(rejections) {
        if (rejections > seenRejections) {
            code = ""
            rejected = true
        }
        seenRejections = rejections
    }
    Panel(modifier.imePadding(), verticalArrangement = Arrangement.Top) {
        TvCodeArt(challenge.length, accent, Modifier.padding(top = 16.dp).size(width = 190.dp, height = 136.dp))
        Spacer(Modifier.height(24.dp))
        Title(stringResource(R.string.enter_code_title))
        Body(stringResource(R.string.enter_code_body))
        Spacer(Modifier.height(28.dp))
        CodeField(
            code = code,
            onCodeChange = { typed ->
                val finished = typed.length == challenge.length && typed != code
                code = typed
                if (typed.isNotEmpty()) rejected = false
                if (finished) onSubmit(typed)
            },
            length = challenge.length,
            alphabet = challenge.alphabet,
            label = pluralStringResource(R.plurals.enter_code_label, challenge.length, challenge.length),
            accent = accent,
            isWrong = rejected,
            enabled = !checking,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            when {
                checking -> stringResource(R.string.checking_code)
                rejected -> stringResource(R.string.wrong_code)
                else -> ""
            },
            style = MaterialTheme.typography.titleSmall,
            color = if (rejected && !checking) RemoteyTheme.colors.danger else RemoteyTheme.colors.inkSoft,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.height(8.dp))
        QuietButton(stringResource(R.string.new_code), onNewCode)
    }
}

@Composable
fun ApproveOnTvPanel(brand: TvBrand, accent: Color, modifier: Modifier = Modifier) {
    Panel(modifier) {
        TvSearchArt(Modifier.size(200.dp), accent = accent)
        Spacer(Modifier.height(24.dp))
        Title(stringResource(R.string.approve_title))
        Body(stringResource(R.string.approve_body, brand.displayName))
    }
}

@Composable
fun ProblemPanel(
    reason: FailureReason,
    tvName: String,
    brand: TvBrand,
    accent: Color,
    canTurnOn: Boolean,
    offline: Boolean,
    onRetry: () -> Unit,
    onTurnOn: () -> Unit,
    onPairAgain: () -> Unit,
    onChooseTv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val noWifi = offline && reason.mightBeOff
    val undoDeny = reason == FailureReason.PairingRejected && brand.deniedHelp.isNotEmpty()
    val words = when {
        noWifi -> ProblemWords(R.string.no_wifi_title, R.string.problem_offline_body)
        undoDeny -> ProblemWords(R.string.problem_rejected, R.string.problem_remembered_body)
        else -> reason.words
    }
    Panel(modifier) {
        TvSearchArt(Modifier.size(150.dp), active = false, accent = Color(0xFF7C8296))
        Spacer(Modifier.height(16.dp))
        Title(stringResource(words.title, tvName))
        words.body?.let { Body(stringResource(it, tvName)) }
        val steps = if (undoDeny) brand.deniedHelp else brand.troubleshooting.takeIf { words.showSteps }.orEmpty()
        if (steps.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Steps(
                steps.map { stringResource(it) },
                Modifier.clip(RoundedCornerShape(22.dp)).background(RemoteyTheme.colors.panel).padding(18.dp),
            )
        }
        Spacer(Modifier.height(28.dp))
        if (reason == FailureReason.IdentityChanged) {
            MainButton(stringResource(R.string.pair_again), onPairAgain, Modifier.fillMaxWidth(), accent)
        } else if (noWifi) {
            WifiSettingsButton(Modifier.fillMaxWidth(), accent)
        } else if (canTurnOn && reason.mightBeOff) {
            MainButton(stringResource(R.string.turn_on_tv), onTurnOn, Modifier.fillMaxWidth(), accent)
            QuietButton(stringResource(R.string.try_again), onRetry)
        } else {
            MainButton(stringResource(R.string.try_again), onRetry, Modifier.fillMaxWidth(), accent)
        }
        QuietButton(stringResource(R.string.choose_another_tv), onChooseTv)
    }
}

/** Short numbered instructions. */
@Composable
fun Steps(steps: List<String>, modifier: Modifier = Modifier) {
    val colors = RemoteyTheme.colors
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        steps.forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(colors.well), contentAlignment = Alignment.Center) {
                    Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = colors.ink)
                }
                Text(step, style = MaterialTheme.typography.bodyMedium, color = colors.ink, modifier = Modifier.weight(1f).padding(top = 3.dp))
            }
        }
    }
}

private class ProblemWords(@param:StringRes val title: Int, @param:StringRes val body: Int? = null, val showSteps: Boolean = false)

private val FailureReason.words: ProblemWords
    get() = when (this) {
        FailureReason.Unreachable -> ProblemWords(R.string.problem_unreachable, showSteps = true)
        FailureReason.ConnectionLost -> ProblemWords(R.string.problem_lost, showSteps = true)
        FailureReason.TurnedOff -> ProblemWords(R.string.problem_off, R.string.problem_off_body)
        FailureReason.IdentityChanged -> ProblemWords(R.string.problem_changed, R.string.problem_changed_body)
        FailureReason.RemoteControlDisabled -> ProblemWords(R.string.problem_disabled, showSteps = true)
        FailureReason.PairingRejected -> ProblemWords(R.string.problem_rejected, R.string.problem_rejected_body)
        FailureReason.PairingTimedOut -> ProblemWords(R.string.problem_timed_out, R.string.problem_timed_out_body)
        FailureReason.Unsupported -> ProblemWords(R.string.problem_unsupported, R.string.problem_unsupported_body)
    }

private val FailureReason.mightBeOff: Boolean
    get() = this in setOf(FailureReason.Unreachable, FailureReason.ConnectionLost, FailureReason.TurnedOff)

@Composable
private fun Panel(
    modifier: Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Center,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = verticalArrangement,
    ) {
        Column(Modifier.widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.headlineMedium,
        color = RemoteyTheme.colors.ink,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Body(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = RemoteyTheme.colors.inkSoft,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 10.dp),
    )
}
