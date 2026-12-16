package app.remotey.ui.tvlist

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.remotey.R
import app.remotey.core.TvBrand
import app.remotey.ui.components.CenteredMessage
import app.remotey.ui.components.KeyIcon
import app.remotey.ui.components.MainButton
import app.remotey.ui.components.QuietButton
import app.remotey.ui.components.RemoteySheet
import app.remotey.ui.components.RoundAction
import app.remotey.ui.components.TvSearchArt
import app.remotey.ui.components.WifiSettingsButton
import app.remotey.ui.remote.Steps
import app.remotey.ui.theme.RemoteyTheme
import app.remotey.ui.theme.readableInk

/**
 * Every TV we know of or can find, in one list. There is nothing to "add": tapping a TV uses it.
 *
 * @param onBack null when there is no remote to go back to.
 */
@Composable
fun TvListScreen(
    viewModel: TvListViewModel,
    onOpen: (String) -> Unit,
    onForgotten: (String) -> Unit,
    onSettings: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val currentOnOpen by rememberUpdatedState(onOpen)
    LaunchedEffect(viewModel) { viewModel.opened.collect { currentOnOpen(it) } }
    var helping by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<TvListItem?>(null) }
    var forgetting by remember { mutableStateOf<TvListItem?>(null) }

    Box(
        Modifier.fillMaxSize().background(RemoteyTheme.colors.ground).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) RoundAction(R.drawable.ic_arrow_back, R.string.back, onBack)
                Spacer(Modifier.weight(1f))
                RoundAction(R.drawable.ic_settings, R.string.settings, onSettings, tint = RemoteyTheme.colors.inkSoft)
            }
            when {
                state.loading -> Unit
                !state.onLocalNetwork && state.tvs.isEmpty() -> NoWifi(Modifier.weight(1f))
                state.tvs.isEmpty() -> Searching(state.searching, { helping = true }, viewModel::searchAgain, Modifier.weight(1f))
                else -> TvList(
                    state = state,
                    onOpen = { viewModel.choose(it) },
                    onRename = { renaming = it },
                    onForget = { forgetting = it },
                    onHelp = { helping = true },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (helping) {
        val lookup by viewModel.addressLookup.collectAsStateWithLifecycle()
        FindHelpSheet(
            lookup = lookup,
            onConnect = { address -> viewModel.connectToAddress(address) },
            onAddressChange = viewModel::resetAddressLookup,
            onDismiss = {
                helping = false
                viewModel.resetAddressLookup()
            },
        )
    }
    renaming?.let { tv ->
        RenameDialog(
            current = tv.name,
            onRename = { viewModel.rename(tv.id, it) },
            onDismiss = { renaming = null },
        )
    }
    forgetting?.let { tv ->
        ForgetDialog(
            name = tv.name,
            onForget = { viewModel.forget(tv.id); onForgotten(tv.id) },
            onDismiss = { forgetting = null },
        )
    }
}

@Composable
private fun TvList(
    state: TvListState,
    onOpen: (String) -> Unit,
    onRename: (TvListItem) -> Unit,
    onForget: (TvListItem) -> Unit,
    onHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                stringResource(R.string.choose_tv),
                style = MaterialTheme.typography.displaySmall,
                color = RemoteyTheme.colors.ink,
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp).semantics { heading() },
            )
            Text(
                stringResource(
                    when {
                        !state.onLocalNetwork -> R.string.no_wifi_short
                        state.searching -> R.string.searching_short
                        else -> R.string.tap_to_open
                    },
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = RemoteyTheme.colors.inkSoft,
                modifier = Modifier.padding(start = 4.dp, bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        items(state.tvs, key = { it.id }) { tv ->
            TvRow(tv, { onOpen(tv.id) }, { onRename(tv) }, { onForget(tv) }, Modifier.animateItem())
        }
        item {
            QuietButton(stringResource(R.string.cant_find_tv), onHelp, Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
private fun TvRow(tv: TvListItem, onOpen: () -> Unit, onRename: () -> Unit, onForget: () -> Unit, modifier: Modifier = Modifier) {
    val colors = RemoteyTheme.colors
    val missing = tv.status == TvStatus.NotFound
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(colors.panel)
            .clickable(role = Role.Button, onClick = onOpen)
            .heightIn(min = 84.dp)
            .padding(start = 16.dp, end = if (tv.status == TvStatus.New) 20.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandBadge(tv.brand, Modifier.alpha(if (missing) 0.4f else 1f))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 14.dp)) {
            Text(
                tv.name,
                style = MaterialTheme.typography.titleMedium,
                color = if (missing) colors.inkSoft else colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (missing) stringResource(R.string.not_found_now, tv.brand.displayName) else tv.brandLine(),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSoft,
                maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (tv.status == TvStatus.New) NewTag() else RowMenu(onRename, onForget)
    }
}

@Composable
private fun TvListItem.brandLine(): String {
    val brandName = if (brand.beta) stringResource(R.string.brand_beta, brand.displayName) else brand.displayName
    // Many TVs are simply named after their model; saying it twice helps nobody.
    return model?.takeUnless { name.contains(it, ignoreCase = true) }?.let { "$brandName · $it" } ?: brandName
}

@Composable
private fun BrandBadge(brand: TvBrand, modifier: Modifier = Modifier) {
    val accent = Color(brand.accent)
    Box(modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(accent), contentAlignment = Alignment.Center) {
        KeyIcon(R.drawable.ic_tv, tint = accent.readableInk, size = 28.dp)
    }
}

@Composable
private fun NewTag() {
    val colors = RemoteyTheme.colors
    Text(
        stringResource(R.string.new_tag),
        style = MaterialTheme.typography.labelMedium,
        color = colors.onBrand,
        modifier = Modifier.clip(CircleShape).background(colors.brand).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun RowMenu(onRename: () -> Unit, onForget: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundAction(R.drawable.ic_more_vert, R.string.tv_options, { open = true }, tint = RemoteyTheme.colors.inkSoft)
        DropdownMenu(
            open,
            { open = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = if (RemoteyTheme.colors.isDark) RemoteyTheme.colors.keyTop else RemoteyTheme.colors.panel,
            shadowElevation = 8.dp,
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename), style = MaterialTheme.typography.bodyLarge) },
                leadingIcon = { KeyIcon(R.drawable.ic_edit, size = 22.dp) },
                onClick = { open = false; onRename() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.forget), style = MaterialTheme.typography.bodyLarge) },
                leadingIcon = { KeyIcon(R.drawable.ic_delete, size = 22.dp) },
                onClick = { open = false; onForget() },
            )
        }
    }
}

@Composable
private fun Searching(searching: Boolean, onHelp: () -> Unit, onSearchAgain: () -> Unit, modifier: Modifier) {
    CenteredMessage(
        title = stringResource(if (searching) R.string.searching_title else R.string.none_found_title),
        body = stringResource(if (searching) R.string.searching_body else R.string.none_found_body),
        modifier = modifier,
        art = { TvSearchArt(Modifier.size(240.dp), active = searching) },
    ) {
        if (searching) {
            QuietButton(stringResource(R.string.cant_find_tv), onHelp)
        } else {
            MainButton(stringResource(R.string.search_again), onSearchAgain, Modifier.fillMaxWidth())
            QuietButton(stringResource(R.string.get_help_finding), onHelp)
        }
    }
}

@Composable
private fun NoWifi(modifier: Modifier) {
    CenteredMessage(
        title = stringResource(R.string.no_wifi_title),
        body = stringResource(R.string.no_wifi_body),
        modifier = modifier,
        art = {
            Box(Modifier.size(112.dp).clip(CircleShape).background(RemoteyTheme.colors.panel), contentAlignment = Alignment.Center) {
                KeyIcon(R.drawable.ic_wifi_off, tint = RemoteyTheme.colors.inkSoft, size = 52.dp)
            }
        },
    ) { WifiSettingsButton(Modifier.fillMaxWidth()) }
}

@Composable
private fun FindHelpSheet(
    lookup: AddressLookup,
    onConnect: (String) -> Unit,
    onAddressChange: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RemoteyTheme.colors
    var askAddress by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    RemoteySheet(
        stringResource(if (askAddress) R.string.address_title else R.string.cant_find_tv),
        onDismiss,
        onBack = { askAddress = false; onAddressChange() }.takeIf { askAddress },
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .animateContentSize(),
        ) {
            // One thing at a time: with the phone's keyboard open there is no room for both.
            if (!askAddress) {
                Steps(
                    listOf(R.string.find_help_1, R.string.find_help_2, R.string.find_help_3).map { stringResource(it) },
                    Modifier.padding(top = 8.dp),
                )
                Spacer(Modifier.height(12.dp))
                QuietButton(stringResource(R.string.use_address), { askAddress = true }, Modifier.fillMaxWidth())
            } else {
                Text(stringResource(R.string.address_hint), style = MaterialTheme.typography.bodyMedium, color = colors.inkSoft)
                Spacer(Modifier.height(10.dp))
                val error = when (lookup) {
                    AddressLookup.NothingThere -> R.string.address_nothing_there
                    AddressLookup.NotAnAddress -> R.string.address_invalid
                    AddressLookup.Idle, AddressLookup.Looking -> null
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; onAddressChange() },
                    label = { Text(stringResource(R.string.address_label)) },
                    placeholder = { Text(stringResource(R.string.address_example)) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(stringResource(it)) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onConnect(address) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                val looking = lookup == AddressLookup.Looking
                MainButton(
                    stringResource(if (looking) R.string.address_looking else R.string.connect),
                    { onConnect(address) },
                    Modifier.fillMaxWidth(),
                    enabled = !looking && address.isNotBlank(),
                )
            }
        }
    }
}

@Composable
private fun RenameDialog(current: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = RemoteyTheme.colors.panel,
        title = { Text(stringResource(R.string.rename_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(name, { name = it.take(MAX_NAME) }, singleLine = true, label = { Text(stringResource(R.string.rename_label)) })
        },
        confirmButton = { QuietButton(stringResource(R.string.save), { onRename(name); onDismiss() }) },
        dismissButton = { QuietButton(stringResource(R.string.cancel), onDismiss) },
    )
}

@Composable
private fun ForgetDialog(name: String, onForget: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = RemoteyTheme.colors.panel,
        title = { Text(stringResource(R.string.forget_title, name), style = MaterialTheme.typography.titleLarge) },
        text = { Text(stringResource(R.string.forget_body), style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { QuietButton(stringResource(R.string.forget_confirm), { onForget(); onDismiss() }, color = RemoteyTheme.colors.danger) },
        dismissButton = { QuietButton(stringResource(R.string.cancel), onDismiss) },
    )
}

private const val MAX_NAME = 40
