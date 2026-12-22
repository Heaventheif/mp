package app.player.feature.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.player.feature.about.R
import app.player.ui.common.AppIcons
import app.player.ui.common.ScreenHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreenContent(onBack: () -> Unit, feature: AboutFeature) {
    val vm: AboutViewModel = viewModel(
        modelClass = AboutViewModel::class.java,
        key = "about",
        factory = feature.viewModelFactory()
    )
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.load() }

    var showLgpl by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(R.string.about),
            onBack = onBack
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                AppIcons.Music,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Text(
                state.appName.ifBlank { stringResource(R.string.app_name) },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 16.dp)
            )
            Text(
                if (state.versionName.isBlank()) "…"
                else stringResource(R.string.version, state.versionName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )

            Spacer(Modifier.size(24.dp))
            Text(
                stringResource(R.string.about_third_party),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
            )
            Column(Modifier.fillMaxWidth()) {
                LicenseRow(
                    component = stringResource(R.string.license_ffmpeg),
                    license = "LGPL-2.1+",
                    onView = { showLgpl = true }
                )
                LicenseRow(stringResource(R.string.license_nextlib), "GPL-3.0", null)
                LicenseRow(stringResource(R.string.license_libvpx), "BSD-3-Clause", null)
                LicenseRow(stringResource(R.string.license_dav1d), "BSD-2-Clause", null)
                LicenseRow(stringResource(R.string.license_signalsmith), "MIT", null)
                LicenseRow(stringResource(R.string.license_androidx), "Apache-2.0", null)
            }
            Spacer(Modifier.size(12.dp))
            Text(
                stringResource(R.string.about_license_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(R.string.about_source_offer_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 2.dp)
            )
            Text(
                stringResource(
                    R.string.about_source_offer_text,
                    stringResource(R.string.about_source_offer_url)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (showLgpl) {
        LgplLicenseSheet(onDismiss = { showLgpl = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LgplLicenseSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current

    // Read off the main thread; the sheet shows an empty list until loaded.
    val lines: List<String> by androidx.compose.runtime.produceState(emptyList<String>()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            context.resources.openRawResource(R.raw.lgpl2_1_license)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readLines() }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Text(
            stringResource(R.string.lgpl_viewer_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp)
                .padding(bottom = 24.dp)
        ) {
            items(lines) { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 1.dp)
                )
            }
        }
    }
}

@Composable
private fun LicenseRow(
    component: String,
    license: String,
    onView: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(component, modifier = Modifier.weight(1f))
        Text(
            license,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
        if (onView != null) {
            TextButton(onClick = onView) {
                Text(stringResource(R.string.license_view))
            }
        }
    }
}
