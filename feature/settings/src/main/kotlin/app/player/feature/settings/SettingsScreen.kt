package app.player.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.player.ui.theme.IconSize
import app.player.ui.theme.Space
import app.player.core.model.ServerEndpoint
import app.player.core.model.SubServerSave
import app.player.core.model.SubtitleStyle
import app.player.ui.common.AppIcons
import app.player.ui.common.ScreenHeader
import app.player.ui.common.formatMultiplierValue
import app.player.ui.common.SubtitleStyleSheet
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SettingsScreen(feature: SettingsFeature, onMenu: () -> Unit, onMessage: (Int) -> Unit = {}) {

    val vm: SettingsViewModel = viewModel(
        factory = feature.viewModelFactory()
    )

    var showStyleSheet by rememberSaveable { mutableStateOf(false) }

    val subtitleStyle by vm.subtitleStyle.collectAsStateWithLifecycle(initialValue = SubtitleStyle())

    // Any setting write that fails (storage full or unreadable) is reported once.
    LaunchedEffect(vm) {
        vm.saveFailed.collect { onMessage(R.string.settings_save_failed) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
    ) {

        ScreenHeader(title = stringResource(R.string.settings), onMenu = onMenu)

        SectionHeader(stringResource(R.string.settings_general), icon = AppIcons.Mixer)
        GeneralSection(vm)

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        // U4: playback defaults were only reachable inside player sheets.
        SectionHeader(stringResource(R.string.settings_playback), icon = AppIcons.Run)
        PlaybackSection(vm)

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        SectionHeader(stringResource(R.string.subtitle), icon = AppIcons.Subtitles)
        SubtitleSection(vm, onEditStyle = { showStyleSheet = true })

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        // U4: hidden files + SAF folders + cache had backend but no UI.
        SectionHeader(stringResource(R.string.settings_storage), icon = AppIcons.ViewList)
        StorageSection(vm, onMessage = onMessage)

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        SectionHeader(stringResource(R.string.sub_server_section), icon = AppIcons.Subtitles)
        SubServerSection(vm, onMessage)

        Spacer(Modifier.size(96.dp))
    }

    if (showStyleSheet) {
        SubtitleStyleSheet(
            style = subtitleStyle,
            onChange = { style ->
                vm.applySubtitleStyle(style)
            },
            onDismiss = { showStyleSheet = false }
        )
    }
}

@Composable
private fun GeneralSection(vm: SettingsViewModel) {

    val lang by vm.language.collectAsStateWithLifecycle(initialValue = null)

    val holdSpeed by vm.holdSpeed.collectAsStateWithLifecycle(initialValue = 2f)

    // U3: stacked layout — label on its own line, choices below, so 320-360 dp
    // screens and large font scales no longer cram label + 3 buttons in one row.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(R.string.settings_lang))
        Text(
            stringResource(R.string.settings_lang_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { vm.applyLanguage("") }) {
                Text(
                    stringResource(R.string.settings_lang_system),
                    fontWeight = if (lang.isNullOrEmpty()) FontWeight.Bold else FontWeight.Normal,
                    color = if (lang.isNullOrEmpty()) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { vm.applyLanguage("ar") }) {
                Text(
                    "العربية",
                    fontWeight = if (lang == "ar") FontWeight.Bold else FontWeight.Normal,
                    color = if (lang == "ar") MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { vm.applyLanguage("en") }) {
                Text(
                    "English",
                    fontWeight = if (lang == "en") FontWeight.Bold else FontWeight.Normal,
                    color = if (lang == "en") MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(R.string.settings_hold_speed))
        Text(
            stringResource(R.string.settings_hold_speed_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(1.5f, 2f, 3f).forEach { value ->
                val selected = holdSpeed == value
                TextButton(onClick = { vm.applyHoldSpeed(value) }) {
                    Text(
                        stringResource(
                            R.string.value_multiplier_suffix,
                            formatMultiplierValue(value)
                        ),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaybackSection(vm: SettingsViewModel) {
    val defaultSpeed by vm.defaultSpeed.collectAsStateWithLifecycle(initialValue = 1f)
    val videoBackgroundAudio by vm.videoBackgroundAudio.collectAsStateWithLifecycle(initialValue = false)

    val seekStep by vm.seekStepSeconds.collectAsStateWithLifecycle(initialValue = 10)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(R.string.settings_seek_step))
        Text(
            stringResource(R.string.settings_seek_step_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(5, 10, 15, 30, 60).forEach { value ->
                val selected = seekStep == value
                TextButton(onClick = { vm.applySeekStep(value) }) {
                    Text(
                        stringResource(R.string.settings_seek_step_value, value),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(app.player.core.ui.R.string.settings_default_speed))
        Text(
            stringResource(R.string.settings_default_speed_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(1f, 1.25f, 1.5f, 2f).forEach { value ->
                val selected = kotlin.math.abs(defaultSpeed - value) < 0.01f
                TextButton(onClick = { vm.applyDefaultSpeed(value) }) {
                    Text(
                        stringResource(
                            R.string.value_multiplier,
                            String.format(java.util.Locale.US, "%.2f", value)
                        ),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = videoBackgroundAudio,
                role = Role.Switch,
                onValueChange = { vm.applyVideoBackgroundAudio(it) }
            )
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_video_audio))
            Text(
                stringResource(R.string.settings_video_audio_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = videoBackgroundAudio, onCheckedChange = null)
    }
}

@Composable
private fun StorageSection(vm: SettingsViewModel, onMessage: (Int) -> Unit) {
    val showHidden by vm.showHiddenFiles.collectAsStateWithLifecycle(initialValue = false)
    val safTrees by vm.safTrees.collectAsStateWithLifecycle(initialValue = emptySet())
    val cacheUsage by vm.cacheUsage.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    androidx.compose.runtime.LaunchedEffect(Unit) { vm.refreshCacheUsage() }

    // Cache-clear feedback arrives only after clear() actually finished; a
    // failure reports an error instead of a premature success snackbar.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        vm.cacheCleared.collect { ok ->
            onMessage(
                if (ok) R.string.settings_cache_cleared
                else R.string.settings_cache_clear_failed
            )
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = showHidden,
                role = Role.Switch,
                onValueChange = { vm.applyShowHiddenFiles(it) }
            )
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_show_hidden))
            Text(
                stringResource(R.string.settings_show_hidden_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = showHidden, onCheckedChange = null)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(R.string.settings_saf_folders))
        Text(
            stringResource(R.string.settings_saf_folders_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        safTrees.sorted().forEach { tree ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = safDisplayName(tree),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.removeSafTree(tree) }) {
                    Text(stringResource(R.string.settings_saf_remove))
                }
            }
        }
        val treePicker = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
        ) { tree ->
            if (tree != null) {
                // Persist the tree ONLY after the persistable grant really
                // succeeded; a swallowed SecurityException would otherwise
                // write a dead URI into the store and fail every later scan.
                val granted = runCatching {
                    app.player.core.android.SafPermissionTaker(context.contentResolver)
                        .takePersistableRead(tree)
                }.isSuccess
                if (granted) {
                    vm.addSafTree(tree)
                } else {
                    onMessage(R.string.settings_saf_permission_failed)
                }
            }
        }
        TextButton(onClick = { treePicker.launch(null) }) {
            Text(stringResource(R.string.settings_saf_add))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_cache))
            Text(
                stringResource(
                    R.string.settings_cache_usage,
                    app.player.ui.common.formatSize(cacheUsage)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = { vm.clearCache() }) {
            Text(stringResource(R.string.settings_cache_clear))
        }
    }
}

/**
 * Readable label for a SAF tree URI: the decoded document id (e.g.
 * "primary:Movies") reduced to its trailing path segment, so the list shows
 * "Movies" instead of a raw content://...%3A... string.
 */
private fun safDisplayName(tree: String): String {
    val docId = android.net.Uri.parse(tree).lastPathSegment ?: return tree
    return docId.substringAfterLast(':').ifBlank { docId }
}

@Composable
private fun SubtitleSection(
    vm: SettingsViewModel,
    onEditStyle: () -> Unit
) {

    val subLang by vm.preferredSubLanguage.collectAsStateWithLifecycle(initialValue = "ar")
    val globalDelayUs by vm.globalSubDelayUs.collectAsStateWithLifecycle(initialValue = 0L)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(R.string.subtitle_style), modifier = Modifier.weight(1f))
        TextButton(onClick = onEditStyle) {

            Text(stringResource(R.string.settings_edit))
        }
    }

    // U4: global subtitle delay was wired in the domain/data layers but never
    // exposed; previously only per-video delay was adjustable.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(R.string.settings_global_delay))
        Text(
            stringResource(R.string.settings_global_delay_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = {
                vm.applyGlobalSubDelayUs((globalDelayUs - 500_000L).coerceIn(-30_000_000L, 30_000_000L))
            }) {
                Text(stringResource(R.string.settings_delay_minus))
            }
            Text(
                String.format(java.util.Locale.US, "%+.1f s", globalDelayUs / 1_000_000.0),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            TextButton(onClick = {
                vm.applyGlobalSubDelayUs((globalDelayUs + 500_000L).coerceIn(-30_000_000L, 30_000_000L))
            }) {
                Text(stringResource(R.string.settings_delay_plus))
            }
            TextButton(onClick = { vm.applyGlobalSubDelayUs(0L) }) {
                Text(stringResource(R.string.settings_delay_reset))
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Text(stringResource(R.string.settings_pref_sub_lang))
        Text(
            stringResource(R.string.settings_pref_sub_lang_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                "ar" to stringResource(R.string.settings_lang_ar),
                "en" to stringResource(R.string.settings_lang_en),
                "" to stringResource(R.string.settings_pref_sub_none)
            ).forEach { (code, label) ->
                val selected = subLang == code
                TextButton(onClick = {
                    vm.applyPreferredSubLanguage(code)
                }) {
                    Text(
                        label,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SubServerSection(vm: SettingsViewModel, onMessage: (Int) -> Unit) {
    val savedUrl by vm.subServerUrl.collectAsStateWithLifecycle(initialValue = null)
    val hasToken by vm.hasSubServerToken.collectAsStateWithLifecycle(initialValue = false)

    val sendHash by vm.sendSubFingerprint.collectAsStateWithLifecycle(initialValue = true)

    var urlText by rememberSaveable { mutableStateOf("") }
    var tokenText by remember { mutableStateOf("") }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    var urlLoaded by rememberSaveable { mutableStateOf(false) }
    // U3: confirm before clearing; error only after typing settles.
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var urlTyping by remember { mutableStateOf(false) }

    LaunchedEffect(savedUrl) {
        if (!urlLoaded && savedUrl != null) { urlText = savedUrl.orEmpty(); urlLoaded = true }
    }

    LaunchedEffect(vm) {
        vm.events.collect { result ->
            if (result == SubServerSave.Saved) {
                tokenText = ""
            }
            onMessage(subServerSavedMessage(result))
        }
    }

    // U3: the URL error must not activate mid-typing; validate after a pause.
    LaunchedEffect(urlText) {
        urlTyping = true
        kotlinx.coroutines.delay(700)
        urlTyping = false
    }

    val urlInvalid = !urlTyping && urlText.isNotBlank() && !ServerEndpoint.looksAcceptable(urlText)

    Text(
        stringResource(R.string.sub_server_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp)
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = sendHash,
                role = Role.Switch,
                onValueChange = {
                    vm.applySendSubFingerprint(it)
                }
            )
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_send_hash))
            Text(
                stringResource(R.string.settings_send_hash_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = sendHash, onCheckedChange = null)
    }
    OutlinedTextField(
        value = urlText,
        onValueChange = { urlText = it },
        label = { Text(stringResource(R.string.sub_server_url)) },
        placeholder = { Text(stringResource(R.string.sub_server_url_example)) },
        singleLine = true,
        isError = urlInvalid,
        supportingText = if (urlInvalid) {
            { Text(stringResource(R.string.sub_server_https_only)) }
        } else null,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp)
    )
    OutlinedTextField(
        value = tokenText,
        onValueChange = { tokenText = it },
        label = { Text(stringResource(R.string.sub_server_token)) },
        supportingText = if (hasToken) {
            { Text(stringResource(R.string.sub_server_token_kept)) }
        } else null,
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            autoCorrectEnabled = false
        ),
        visualTransformation = if (tokenVisible)
            androidx.compose.ui.text.input.VisualTransformation.None
        else androidx.compose.ui.text.input.PasswordVisualTransformation(),
        trailingIcon = {
            TextButton(onClick = { tokenVisible = !tokenVisible }) {
                Text(stringResource(if (tokenVisible) R.string.sub_server_hide else R.string.sub_server_show))
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.End
    ) {
        TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.sub_server_clear)) }
        TextButton(
            // Not debounced: an invalid URL must never be savable.
            enabled = urlText.isBlank() || ServerEndpoint.looksAcceptable(urlText),
            onClick = {
                // Saving an empty URL clears the server: confirm first.
                if (urlText.isBlank() && (!savedUrl.isNullOrEmpty() || hasToken)) {
                    confirmClear = true
                } else {
                    vm.applySubServer(urlText, tokenText.takeIf { it.isNotBlank() })
                }
            }
        ) { Text(stringResource(R.string.sub_server_save)) }
    }

    if (confirmClear) {
        app.player.ui.common.ConfirmDialog(
            title = stringResource(R.string.sub_server_clear_confirm_title),
            text = stringResource(R.string.sub_server_clear_confirm_text),
            onConfirm = {
                urlText = ""; tokenText = ""
                vm.applyClearSubServer()
                onMessage(R.string.sub_server_cleared)
            },
            onDismiss = { confirmClear = false },
            confirmLabel = stringResource(R.string.sub_server_clear)
        )
    }
}

@Composable
private fun SectionHeader(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Row(
        modifier = Modifier.padding(horizontal = Space.XXL, vertical = Space.S),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(IconSize.small)
            )
            Spacer(Modifier.size(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,

            color = MaterialTheme.colorScheme.primary
        )
    }
}
