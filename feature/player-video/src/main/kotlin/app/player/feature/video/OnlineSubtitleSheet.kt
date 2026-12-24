package app.player.feature.video

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.player.feature.player_video.R
import app.player.core.model.OnlineSubtitle
import app.player.playback.client.PlayerConnection
import app.player.playback.client.attachExternalSubtitle
import app.player.ui.common.AppIcons
import app.player.ui.common.KeyboardAwareSheet
import app.player.ui.common.SkeletonList
import java.util.Locale

@Composable
fun OnlineSubtitleSheet(
    conn: PlayerConnection,

    controller: OnlineSubtitleController,
    releaseSession: (String) -> Unit,

    videoKey: String,
    delayUs: Long,
    onSetDelay: (Long) -> Unit,
    onSubAttached: () -> Unit,

    onMessage: (Int) -> Unit = {},
    onDismiss: () -> Unit
) {

    val state by controller.state.collectAsStateWithLifecycle()

    LaunchedEffect(videoKey) { controller.onSheetOpened() }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { tree -> controller.onFolderPicked(tree) }

    fun deliverAndAttach(item: OnlineSubtitle) {
        controller.deliver(item) { hint -> folderPicker.launch(hint) }
    }

    LaunchedEffect(conn, controller) {
        controller.savedSubtitleEvents.collect { saved ->
            if (attachIfSaved(conn, saved, onMessage)) onSubAttached()
        }
    }

    KeyboardAwareSheet(
        onDismiss = {

            releaseSession(videoKey)
            onDismiss()
        },
        title = stringResource(R.string.sub_online_title)
    ) {

        // KeyboardAwareSheet already applies imePadding() on the Surface and
        // navigationBarsPadding() on the content Column; duplicating them here
        // made the sheet jump by 2x IME + 2x nav-bar height when typing.
        Column(
            Modifier
                .padding(horizontal = 20.dp)
        ) {

            OutlinedTextField(
                value = state.query,
                onValueChange = { controller.updateQuery(it) },
                singleLine = true,
                label = { Text(stringResource(R.string.sub_online_query_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { controller.search() }),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {

                Text(
                    stringResource(R.string.sub_online_search),
                    color = if (!state.searching) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = !state.searching, onClick = { controller.search() })
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { controller.search(forceRefresh = true) },
                        enabled = !state.searching
                    ) {
                        Icon(
                            AppIcons.Refresh,
                            contentDescription = stringResource(R.string.sub_online_refresh)
                        )
                    }
                    TextButton(onClick = { onSetDelay(delayUs - 500_000) }) {
                        Text(stringResource(R.string.subtitle_delay_minus))
                    }
                    Text(String.format(Locale.US, stringResource(R.string.subtitle_delay_value_fmt), delayUs / 1_000_000.0))
                    TextButton(onClick = { onSetDelay(delayUs + 500_000) }) {
                        Text(stringResource(R.string.subtitle_delay_plus))
                    }
                }
            }

            if (state.searching) {
                SkeletonList(count = 3)
            }
            state.statusRes?.let { res ->
                val arg = state.statusArg
                Text(
                    if (arg != null) stringResource(res, arg) else stringResource(res),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }

            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(state.results, key = { it.id }) { r ->
                    ResultRow(r, busy = state.busyId == r.id, enabled = state.busyId == null) {
                        deliverAndAttach(r)
                    }
                    HorizontalDivider()
                }
            }
            Spacer(Modifier.size(24.dp))
        }
    }
}

private suspend fun attachIfSaved(
    conn: PlayerConnection,
    saved: OnlineSubtitleController.SavedSubtitleEvent,
    onMessage: (Int) -> Unit
): Boolean {
    val shown = conn.attachExternalSubtitle(saved.uri, saved.name.takeIf { it.isNotBlank() })
    if (!shown) {
        onMessage(R.string.subtitle_load_failed)
    }
    return shown
}

@Composable
private fun ResultRow(r: OnlineSubtitle, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val exactLabel = stringResource(R.string.sub_online_hash_match)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                r.release.ifBlank { stringResource(R.string.sub_online_unnamed) },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.Medium
            )
            val meta = buildList {

                if (r.hashMatch) add(stringResource(R.string.online_badge_hash, exactLabel))
                add(r.lang.uppercase())
                add(r.source)
                r.rating?.takeIf { it > 0 }?.let {
                    add(stringResource(R.string.online_badge_rating, String.format(Locale.US, "%.1f", it)))
                }
                r.downloads?.takeIf { it > 0 }?.let {
                    add(stringResource(R.string.online_badge_downloads, it))
                }

                if (r.hearingImpaired) add(stringResource(R.string.sub_online_hi))
            }.joinToString(" · ")
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (busy) {
            CircularProgressIndicator(Modifier.size(22.dp))
        } else {
            Text(
                "${r.match}%",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
