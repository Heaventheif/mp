package app.player.feature.library

import app.player.core.model.MediaType
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.player.feature.library.R
import app.player.core.model.SortField
import app.player.ui.common.AppIcons
import app.player.ui.common.ScreenHeader

@Composable
fun LibraryToolbar(
    type: MediaType,
    state: LibraryScreenState,
    sort: SortField,
    asc: Boolean,
    scanning: Boolean,
    permissionGranted: Boolean,
    partialVideoAccess: Boolean = false,
    onReselectVideos: () -> Unit = {},
    onRegrant: () -> Unit,
    onMenu: () -> Unit,
    onSort: (SortField, Boolean) -> Unit
) {

    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(state.searchOpen) {
        if (state.searchOpen) {
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }

    ScreenHeader(
        title = stringResource(if (type == MediaType.AUDIO) R.string.section_audio else R.string.section_video),
        onMenu = onMenu,
        subtitle = if (!state.searching && state.browse != null) {

            val target = state.browseTarget
            val path = target?.path ?: ""
            if (path.isEmpty()) {
                // A volume root is "Root"; no volume at all means "All files".
                if (target?.volume.isNullOrEmpty()) stringResource(R.string.all_files)
                else stringResource(R.string.folder_root)
            } else folderTitle(path)
        } else null,

        onBack = if (state.searchOpen || (state.browse != null && !state.searching)) {
            {
                if (state.searchOpen) state.closeSearch()
                else state.closeFolder()
            }
        } else null,
        actions = {
            IconButton(onClick = {
                if (state.searchOpen) state.closeSearch()
                else state.openSearch()
            }) {
                Icon(AppIcons.Search, stringResource(R.string.search_hint))
            }

            SortMenuButton(sort = sort, asc = asc) { field, newAsc ->
                onSort(field, newAsc)
            }
        }
    )

    if (state.searchOpen) {
        OutlinedTextField(
            value = state.query,
            onValueChange = { state.query = it },
            placeholder = { Text(stringResource(R.string.search_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .focusRequester(searchFocus),
            trailingIcon = {

                IconButton(onClick = { state.closeSearch() }) {
                    Icon(AppIcons.Close, contentDescription = stringResource(R.string.close))
                }
            }
        )
    }

    if (scanning) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }

    if (partialVideoAccess) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.partial_video_access),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onReselectVideos) {
                Text(stringResource(R.string.reselect_videos))
            }
        }
    }
    if (!permissionGranted) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.perm_denied_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRegrant) {
                Text(stringResource(R.string.regrant))
            }
        }
    }
}
