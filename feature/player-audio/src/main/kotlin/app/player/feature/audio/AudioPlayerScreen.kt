package app.player.feature.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.player.core.model.RepeatMode
import app.player.feature.player_audio.R
import app.player.core.model.UiMedia
import app.player.ui.common.AppIcons
import app.player.ui.common.AutoMirroredBackIcon
import app.player.ui.common.MediaThumb
import app.player.ui.common.SpeedSheet
import app.player.ui.common.formatDuration
import app.player.playback.client.PlayerConnection
import app.player.playback.client.friendlyFormatName


@Composable
fun AudioPlayerScreen(
    conn: PlayerConnection,
    onBack: () -> Unit,
    onOpenEqualizer: () -> Unit,

    feature: app.player.feature.audio.AudioPlayerFeature
) {
    val vm: AudioPlayerViewModel = viewModel(factory = feature.viewModelFactory(conn))
    val ui by vm.ui.collectAsStateWithLifecycle()
    val entity = ui.entity

    val title by conn.title.collectAsStateWithLifecycle()
    val artist by conn.artist.collectAsStateWithLifecycle()
    val isPlaying by conn.isPlaying.collectAsStateWithLifecycle()
    val duration by conn.durationMs.collectAsStateWithLifecycle()
    val repeatMode by conn.repeatMode.collectAsStateWithLifecycle()
    val shuffle by conn.shuffle.collectAsStateWithLifecycle()

    val pitch by conn.effectivePitch.collectAsStateWithLifecycle()

    var showAudioMenu by remember { mutableStateOf(false) }
    val speed by conn.speed.collectAsStateWithLifecycle()
    var showSpeed by remember { mutableStateOf(false) }

    val repeatDesc = stringResource(

        when (repeatMode) {
            RepeatMode.ONE -> R.string.repeat_one
            RepeatMode.ALL -> R.string.repeat_all
            RepeatMode.OFF -> R.string.repeat_off
        }
    )

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                AutoMirroredBackIcon(stringResource(R.string.back))
            }
            Text(
                text = title ?: "",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )

            TextButton(onClick = { showSpeed = true }) {
                Text(
                    stringResource(
                        R.string.value_multiplier,
                        String.format(java.util.Locale.US, "%.2f", speed)
                    )
                )
            }

            IconButton(onClick = { showAudioMenu = true }) {
                Icon(AppIcons.MoreVert, stringResource(R.string.audio_options))
            }
        }

        if (showSpeed) {
            SpeedSheet(
                current = speed,
                onSpeed = { conn.setSpeed(it) },
                onSetDefault = null,
                onDismiss = { showSpeed = false }
            )
        }

        if (showAudioMenu) {
            AudioOptionsSheet(
                pitch = pitch,
                onPitch = { conn.setPitch(it) },
                onEqualizer = {
                    showAudioMenu = false
                    onOpenEqualizer()
                },
                onDismiss = { showAudioMenu = false }
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            val fontScale = LocalDensity.current.fontScale
            // The cover is a fraction of the width, so the fixed-height threshold must
            // scale with width and with the user's font size.
            val compact = maxHeight < maxWidth * 0.92f + 280.dp * fontScale
            val coverFraction = when {
                maxHeight < 480.dp -> 0.34f
                compact -> 0.52f
                else -> 0.92f
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                verticalArrangement = if (compact) Arrangement.spacedBy(14.dp)
                else Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

            CoverBox(entity, feature.thumbs, coverFraction)

            // U3: the title already sits in the header bar; the body shows the
            // artist (or folder) instead of duplicating it under the cover art.
            val subtitle = artist?.takeIf { it.isNotBlank() }
                ?: entity?.folderPath?.takeIf { it.isNotBlank() }?.substringAfterLast('/')
            Text(
                text = subtitle ?: "",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr
            ) {

                AudioTimeline(
                    conn = conn,
                    durationMs = duration,
                    onSeek = { conn.seekTo(it) }
                )
            }

            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr
            ) {
                TransportRow(conn = conn, isPlaying = isPlaying)
            }

            ModeRow(
                conn = conn,
                repeatMode = repeatMode,
                repeatDesc = repeatDesc,
                shuffle = shuffle,
                abStartMs = ui.abStartMs,
                abEndMs = ui.abEndMs,
                onMarkAbPoint = { vm.markAbPoint(conn.positionMs.value) }
            )

            entity?.let { e -> MediaMetaLine(e) }
            }
        }
    }
}

@Composable
private fun CoverBox(
    entity: UiMedia?,
    thumbLoader: app.player.core.android.gates.ThumbGate,
    coverFraction: Float
) {
    Box(
        Modifier
            .fillMaxWidth(coverFraction)
            .aspectRatio(1f),
        contentAlignment = Alignment.Center
    ) {
        if (entity != null) {
            MediaThumb(
                item = entity,
                thumbLoader = thumbLoader,
                modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f),
                corner = 20.dp,

                requestSize = 360.dp
            )
        } else {
            Icon(
                AppIcons.Music,
                contentDescription = null,
                modifier = Modifier.size(120.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TransportRow(conn: PlayerConnection, isPlaying: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { conn.previous() }, modifier = Modifier.size(56.dp)) {
            Icon(
                AppIcons.Previous,
                stringResource(R.string.previous),
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.onSurface
            )
        }
        FilledIconButton(
            onClick = { conn.togglePlayPause() },
            modifier = Modifier.size(76.dp),
            shape = RoundedCornerShape(50)
        ) {
            Icon(
                if (isPlaying) AppIcons.Pause else AppIcons.Play,
                stringResource(if (isPlaying) R.string.pause else R.string.play),
                modifier = Modifier.size(36.dp)
            )
        }
        IconButton(onClick = { conn.next() }, modifier = Modifier.size(56.dp)) {
            Icon(
                AppIcons.Next,
                stringResource(R.string.next),
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ModeRow(
    conn: PlayerConnection,
    repeatMode: RepeatMode,
    repeatDesc: String,
    shuffle: Boolean,
    abStartMs: Long,
    abEndMs: Long,
    onMarkAbPoint: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            IconButton(onClick = {
                conn.setRepeatMode(
                    when (repeatMode) {
                        RepeatMode.OFF -> RepeatMode.ALL
                        RepeatMode.ALL -> RepeatMode.ONE
                        RepeatMode.ONE -> RepeatMode.OFF
                    }
                )
            }) {
                Icon(
                    if (repeatMode == RepeatMode.ONE) AppIcons.RepeatOne
                    else AppIcons.Repeat,
                    contentDescription = repeatDesc,
                    tint = if (repeatMode != RepeatMode.OFF)
                        MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            TextButton(onClick = onMarkAbPoint) {
                Text(

                    text = stringResource(
                        if (abStartMs >= 0 && abEndMs < 0) R.string.ab_point_a
                        else R.string.ab_repeat
                    ),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (abStartMs >= 0)
                        MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { conn.toggleShuffle() }) {
                Icon(
                    AppIcons.Shuffle,
                    contentDescription = stringResource(R.string.shuffle),
                    tint = if (shuffle) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (abStartMs >= 0) {
            Text(
                text = if (abEndMs >= 0)

                    stringResource(R.string.ab_range, formatDuration(abStartMs), formatDuration(abEndMs))
                else stringResource(R.string.ab_pick_b, formatDuration(abStartMs)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun MediaMetaLine(entity: UiMedia) {
    // U3: audio-centric metadata — codec, average bitrate, duration — instead of
    // size/date that duplicate the library list.
    // Friendly names (MP3, AAC, Dolby Digital Plus...) instead of raw MIME
    // subtypes like MPEG or X-MATROSKA.
    val codec = entity.mime?.let { friendlyFormatName(it) }
    val seconds = entity.durationMs / 1000
    val avgBitrate = if (seconds > 0) entity.sizeBytes * 8 / seconds else -1
    val parts = buildList {
        codec?.let { add(it) }
        if (avgBitrate > 0) add("${avgBitrate / 1000} kbps")
        if (entity.durationMs > 0) add(formatDuration(entity.durationMs))
    }
    if (parts.isEmpty()) return
    Text(
        text = parts.joinToString("  •  "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}
