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
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.player.ui.common.AppIcons
import app.player.ui.common.ScreenHeader

/** A third-party row plus the bundled raw resource with its full license text. */
private data class LicenseEntry(
    val componentRes: Int,
    val licenseLabel: String,
    val rawRes: Int
)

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

    val licenses = listOf(
        LicenseEntry(R.string.license_dav1d, "BSD-2-Clause", R.raw.bsd2_dav1d_license),
        LicenseEntry(R.string.license_ffmpeg, "LGPL-2.1-or-later", R.raw.lgpl21_ffmpeg_license),
        LicenseEntry(R.string.license_ffmedia3, "Apache-2.0", R.raw.apache2_license),
        LicenseEntry(R.string.license_signalsmith, "MIT", R.raw.mit_signalsmith_license),
        LicenseEntry(R.string.license_androidx, "Apache-2.0", R.raw.apache2_license),
        LicenseEntry(R.string.license_kotlin, "Apache-2.0", R.raw.apache2_license),
        LicenseEntry(R.string.license_guava, "Apache-2.0", R.raw.apache2_license)
    )

    var openLicense by remember { mutableStateOf<LicenseEntry?>(null) }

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
                licenses.forEach { entry ->
                    LicenseRow(
                        component = stringResource(entry.componentRes),
                        license = entry.licenseLabel,
                        onView = { openLicense = entry }
                    )
                }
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

    openLicense?.let { entry ->
        LicenseTextSheet(
            licenseLabel = entry.licenseLabel,
            rawRes = entry.rawRes,
            onDismiss = { if (openLicense == entry) openLicense = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicenseTextSheet(
    licenseLabel: String,
    rawRes: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    // Read off the main thread; the sheet shows an empty list until loaded.
    val lines: List<String> by produceState(emptyList<String>(), rawRes) {
        value = withContext(Dispatchers.IO) {
            context.resources.openRawResource(rawRes)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readLines() }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Text(
            stringResource(R.string.license_viewer_title, licenseLabel),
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
