package app.player.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.unit.dp
import app.player.ui.theme.IconSize
import app.player.feature.settings.R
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

        SectionHeader(stringResource(R.string.subtitle), icon = AppIcons.Subtitles)
        SubtitleSection(vm, onEditStyle = { showStyleSheet = true })

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        SectionHeader(stringResource(R.string.sub_server_section), icon = AppIcons.Subtitles)
        SubServerSection(vm, onMessage)

        Spacer(Modifier.size(96.dp))
    }

    if (showStyleSheet) {
        SubtitleStyleSheet(
            style = subtitleStyle,
            onSave = { style ->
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(R.string.settings_lang), modifier = Modifier.weight(1f))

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
        Row(verticalAlignment = Alignment.CenterVertically) {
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
private fun SubtitleSection(
    vm: SettingsViewModel,
    onEditStyle: () -> Unit
) {

    val subLang by vm.preferredSubLanguage.collectAsStateWithLifecycle(initialValue = "ar")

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
        Row(verticalAlignment = Alignment.CenterVertically) {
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

    val urlInvalid = urlText.isNotBlank() && !ServerEndpoint.looksAcceptable(urlText)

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
        TextButton(onClick = {
            urlText = ""; tokenText = ""
            vm.applyClearSubServer()
        }) { Text(stringResource(R.string.sub_server_clear)) }
        TextButton(
            enabled = !urlInvalid,
            onClick = {
                vm.applySubServer(urlText, tokenText.takeIf { it.isNotBlank() })
            }
        ) { Text(stringResource(R.string.sub_server_save)) }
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
