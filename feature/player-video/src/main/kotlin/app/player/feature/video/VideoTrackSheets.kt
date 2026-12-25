package app.player.feature.video

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.semantics.Role
import app.player.core.suspendCatching
import app.player.playback.client.MediaTrackGroup
import app.player.playback.client.MediaTrackInfo
import app.player.playback.client.MediaTrackTypes
import app.player.playback.client.PlayerConnection
import app.player.playback.client.attachExternalSubtitle
import app.player.playback.client.clearExternalSubtitle
import app.player.playback.client.setExternalVisible
import app.player.playback.client.subtitleTrackKey
import app.player.ui.theme.*
import app.player.ui.common.AppIcons
import app.player.feature.player_video.R

private data class AudioTrackRow(
    val groupId: Int,
    val trackId: Int,
    val seq: Int,
    val track: MediaTrackInfo
)

private fun audioTrackLabel(
    seq: Int,
    track: MediaTrackInfo,
    channelsText: String?,
    sampleRateText: String?
): String {
    val name = track.label ?: track.language
        ?: track.sampleMimeType?.substringAfter('/')
    val extras = listOfNotNull(channelsText, sampleRateText)
    return buildString {
        append(seq + 1)
        if (!name.isNullOrBlank()) append(" · ").append(name)
        if (extras.isNotEmpty()) append(" · ").append(extras.joinToString(" "))
    }
}

@Composable
fun AudioTrackSheet(
    conn: PlayerConnection,
    onDismiss: () -> Unit
) {
    val tracks by conn.currentTracks.collectAsStateWithLifecycle()

    val audioRows = remember(tracks) {
        val rows = mutableListOf<AudioTrackRow>()
        tracks?.forEach { group: MediaTrackGroup ->
            if (group.type != MediaTrackTypes.AUDIO) return@forEach
            for (track in group.tracks) {
                if (!track.supported) continue
                rows += AudioTrackRow(
                    groupId = group.groupId,
                    trackId = track.id,
                    seq = rows.size,
                    track = track
                )
            }
        }
        rows
    }

    FloatingVideoCard(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            FloatingCardTitle(stringResource(R.string.audio_track))
            if (audioRows.isEmpty()) {
                CardRow(stringResource(R.string.audio_track_none), selected = false) { }
            } else {
                audioRows.forEach { row ->
                    val ch = row.track.channels?.takeIf { it > 0 }?.let {
                        stringResource(R.string.track_channels, it)
                    }
                    val hz = row.track.sampleRate?.takeIf { it > 0 }?.let {
                        stringResource(R.string.track_sample_rate, it / 1000)
                    }
                    CardRow(
                        audioTrackLabel(row.seq, row.track, ch, hz),
                        selected = row.track.selected
                    ) {
                        conn.selectAudioTrack(row.groupId, row.trackId)
                    }
                }
            }
        }
    }
}

@Composable
fun SubtitleTrackSheet(
    conn: PlayerConnection,
    onOnline: () -> Unit,
    onDelay: () -> Unit,
    onStyle: () -> Unit,
    onDismiss: () -> Unit,
    onEnabledChanged: (Boolean) -> Unit = {},
    onEmbeddedPicked: (String) -> Unit = {},
    onSubAttached: () -> Unit = {},

    onMessage: (Int) -> Unit = {}
) {
    val tracks by conn.currentTracks.collectAsStateWithLifecycle()

    val embeddedSelected = remember(tracks) {
        tracks?.any { g: MediaTrackGroup ->
            g.type == MediaTrackTypes.TEXT && g.tracks.any { it.selected }
        } ?: false
    }
    val external by conn.externalSubs.collectAsStateWithLifecycle()
    val externalVisible by conn.externalVisible.collectAsStateWithLifecycle()
    val textSelected = if (external != null) externalVisible else embeddedSelected

    fun setTextEnabled(enabled: Boolean) {
        onEnabledChanged(enabled)
        if (conn.externalSubs.value != null) { conn.setExternalVisible(enabled); return }
        conn.setEmbeddedSubtitles(enabled)
    }

    fun selectTrack(group: MediaTrackGroup, track: MediaTrackInfo) {
        onEmbeddedPicked(subtitleTrackKey(track.language, track.label, track.id))
        onEnabledChanged(true)
        conn.clearExternalSubtitle()
        conn.selectSubtitleTrack(group.groupId, track.id)
    }

    FloatingVideoCard(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            FloatingCardTitle(stringResource(R.string.subtitle))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = textSelected,
                        role = Role.Switch,
                        onValueChange = { setTextEnabled(it) }
                    )
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.subtitle),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = textSelected,
                    onCheckedChange = null
                )
            }

            val subLoadLauncher = rememberSubtitleOpenLauncher(conn, onEnabledChanged, onSubAttached, onMessage)

            val externalName by conn.externalName.collectAsStateWithLifecycle()
            if (external != null) {
                CardRow(
                    "↳ " + (externalName ?: stringResource(R.string.subtitle_load)),
                    selected = externalVisible
                ) { onEnabledChanged(true); conn.setExternalVisible(true) }
            }

            tracks?.forEach { group: MediaTrackGroup ->
                if (group.type == MediaTrackTypes.TEXT) {
                    for (track in group.tracks) {
                        if (!track.supported) continue
                        val label = track.label ?: track.language ?: track.sampleMimeType ?: ""
                        CardRow("↳ $label", selected = external == null && track.selected) {
                            selectTrack(group, track)
                        }
                    }
                }
            }

            CardRow(stringResource(R.string.subtitle_load)) {
                subLoadLauncher.launch(arrayOf("*/*"))
            }

            CardRow(stringResource(R.string.subtitle_online)) {
                onOnline()
                onDismiss()
            }
            CardRow(stringResource(R.string.subtitle_delay)) { onDelay() }
            CardRow(stringResource(R.string.subtitle_style)) { onStyle() }
        }
    }
}

@Composable
private fun rememberSubtitleOpenLauncher(
    conn: PlayerConnection,
    onEnabledChanged: (Boolean) -> Unit,
    onSubAttached: () -> Unit,
    onMessage: (Int) -> Unit
): androidx.activity.result.ActivityResultLauncher<Array<String>> {
    return rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            conn.launchDurable {
                val ok = suspendCatching { conn.attachExternalSubtitle(uri) }.getOrDefault(false)
                if (ok) {
                    onEnabledChanged(true)
                    onSubAttached()
                } else {
                    onMessage(R.string.subtitle_load_failed)
                }
            }
        }
    }
}

@Composable
private fun CardRow(label: String, selected: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()

            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                AppIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
