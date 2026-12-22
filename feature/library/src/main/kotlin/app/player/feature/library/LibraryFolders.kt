package app.player.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.player.feature.library.R
import app.player.core.model.FolderCount
import app.player.ui.theme.IconSize
import app.player.ui.common.AppIcons
import app.player.ui.common.SelectionIndicator

@Composable
internal fun FolderListView(
    folders: List<FolderCount>,
    allCount: Int,
    onOpen: (String?, String) -> Unit,

    libraryRepo: app.player.domain.MediaLibraryRepository,

    selectedFolders: Set<String> = emptySet(),
    selectionMode: Boolean = false,
    onToggle: (String) -> Unit = {},
    onLongClick: (String) -> Unit = {}
) {
    LazyColumn(Modifier.fillMaxSize()) {

        item(key = "__all__") {
            FolderRow(
                title = stringResource(R.string.all_files),
                subtitle = null,
                icon = AppIcons.ViewList,
                volumeBadge = null,
                count = allCount,

                onClick = { if (!selectionMode) onOpen(null, "") }
            )
        }
        item(key = "__div__") { HorizontalDivider(Modifier.padding(vertical = 2.dp)) }

        itemsIndexed(folders, key = { _, f -> f.volume + "|" + f.folderPath }) { _, folder ->
            val title = folder.folderPath.substringAfterLast('/').ifBlank { "" }
            FolderRow(
                title = title.ifBlank { stringResource(R.string.folder_root) },
                subtitle = folder.folderPath.ifBlank { null },
                icon = AppIcons.Folder,
                volumeBadge = volumeLabel(folder.volume, libraryRepo),
                count = folder.count,
                selectionMode = selectionMode,
                selected = encodeBrowse(folder.volume, folder.folderPath) in selectedFolders,
                onLongClick = { onLongClick(encodeBrowse(folder.volume, folder.folderPath)) },
                onClick = {
                    if (selectionMode) onToggle(encodeBrowse(folder.volume, folder.folderPath))
                    else onOpen(folder.volume, folder.folderPath)
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,

    volumeBadge: String?,
    count: Int,
    onClick: () -> Unit,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode && onLongClick != null) {
            SelectionIndicator(selected)
            Spacer(Modifier.size(14.dp))
        }
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(IconSize.standard)
        )
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (volumeBadge != null) {
            Text(
                text = volumeBadge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
            Spacer(Modifier.size(8.dp))
        }
        Text(
            text = stringResource(R.string.items_count, count),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
