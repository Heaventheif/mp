package app.player.feature.history
import app.player.core.model.MediaType

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.player.feature.history.R
import app.player.core.model.UiMedia
import app.player.ui.common.AppIcons
import app.player.ui.common.ConfirmDialog
import app.player.ui.common.EmptyState
import app.player.ui.common.MediaRow
import app.player.ui.common.ScreenHeader
import app.player.ui.common.formatDate
import app.player.ui.common.FileInfoDialog
import app.player.ui.common.LongPressSheet
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.launch

@Composable
fun HistoryScreen(
    conn: PlayerConnection,
    onOpenPlayer: (MediaType) -> Unit,
    onMenu: () -> Unit,
    onMessage: (String) -> Unit,
    onDelete: (UiMedia, hiddenCopies: Boolean) -> Unit = { _, _ -> },
    onShare: (UiMedia) -> Unit = {},
    onRename: (UiMedia) -> Unit = {},

    feature: app.player.feature.history.HistoryFeature
) {
    val vm: HistoryViewModel = viewModel(
        factory = feature.viewModelFactory()
    )
    val entries by vm.entries.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val entryKeys = remember(entries) { entries.map { it.media.key } }
    val positionRows by remember(entryKeys) { vm.positions(entryKeys) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val positions = remember(positionRows) { positionRows.associate { it.mediaKey to it.positionMs } }

    var sheetItem by remember { mutableStateOf<UiMedia?>(null) }
    var infoItem by remember { mutableStateOf<UiMedia?>(null) }

    fun playFrom(entity: UiMedia, startOver: Boolean = false) {
        // Same-type queue only: the player screen cannot switch between audio and video.
        val items = entries.map { it.media }.filter { it.type == entity.type }
        val index = items.indexOfFirst { it.key == entity.key }
        if (index < 0) return
        conn.launchDurable {
            // H6/BUG-2: navigate only after the player accepted the queue; a
            // rejected request leaves the user on History instead of a black screen.
            val ok = conn.playItems(
                items, index, app.player.core.model.PlaybackQueueContext.History.encode(), startOver
            )
            if (ok) onOpenPlayer(entity.type)
        }
    }

    var confirmClear by remember { mutableStateOf(false) }

    val historyClearedText = stringResource(R.string.history_cleared)
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.history_clear_title),
            text = stringResource(R.string.history_clear_text),
            confirmLabel = stringResource(R.string.history_clear_title),
            onConfirm = {

                vm.clearAll { onMessage(historyClearedText) }
            },
            onDismiss = { confirmClear = false }
        )
    }

    sheetItem?.let { entity ->
        LongPressSheet(
            entity = entity,
            onDismiss = { sheetItem = null },
            onPlay = { playFrom(entity); sheetItem = null },
            onPlayFromStart = { playFrom(entity, startOver = true); sheetItem = null },
            onPlayNext = {
                sheetItem = null
                conn.launchDurable { conn.playNext(entity) }
            },

            onDelete = {
                val target = entity
                sheetItem = null
                // H6: warn when other copies of this file stay in the library.
                scope.launch {
                    val count = feature.info.copyCounts(listOf(target.key))[target.key] ?: 0
                    onDelete(target, count > 1)
                }
            },
            onInfo = { infoItem = entity; sheetItem = null },
            onShare = { onShare(entity); sheetItem = null },
            onRename = { onRename(entity); sheetItem = null }
        )
    }
    infoItem?.let { entity ->

        FileInfoDialog(entity = entity, loadDuplicates = { feature.info.dupGroup(it.key) }, onDismiss = { infoItem = null })
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(R.string.history),
            onMenu = onMenu,
            actions = {

                IconButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) {
                    Icon(
                        AppIcons.Delete,
                        stringResource(R.string.history_clear_title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )

        if (entries.isEmpty()) {
            EmptyState(
                text = stringResource(R.string.history_empty),
                icon = AppIcons.History
            )
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(entries, key = { it.media.key }) { entry ->
                    Column {
                        MediaRow(
                            thumbLoader = feature.thumbs,
                            entity = entry.media,
                            progress = positions[entry.media.key]
                                ?.takeIf { entry.media.durationMs > 0 }
                                ?.let { (it.toFloat() / entry.media.durationMs).coerceIn(0f, 1f) },
                            onClick = { playFrom(entry.media) },
                            onLongClick = { sheetItem = entry.media }
                        )
                        Text(
                            text = formatDate(entry.lastPlayedAt / 1000),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 80.dp, bottom = 6.dp)
                        )
                    }
                }
            }
        }
    }
}
