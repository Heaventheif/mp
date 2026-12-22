package app.player.ui.common
import app.player.core.model.MediaType

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.player.ui.theme.IconSize
import app.player.core.ui.R
import app.player.ui.theme.Space
import app.player.core.model.UiMedia
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "--"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}

private val dateFmt: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)

fun formatDate(sec: Long): String {
    if (sec <= 0) return "--"
    return Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault()).format(dateFmt)
}

@Composable
fun ScreenHeader(
    title: String,
    onMenu: (() -> Unit)? = null,
    subtitle: String? = null,

    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                AutoMirroredBackIcon(stringResource(R.string.back))
            }
        } else if (onMenu != null) {
            IconButton(onClick = onMenu) {

                Icon(AppIcons.ViewList, stringResource(R.string.menu))
            }
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 6.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        actions()
    }
}

@Composable
fun EmptyState(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(Modifier.size(16.dp))
        }
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
fun rememberThumb(item: UiMedia?, px: Int, thumbLoader: app.player.core.android.gates.ThumbGate): Bitmap? {
    if (item == null) return null
    return produceState<Bitmap?>(null, item.key, px, item.dateModifiedSec, item.sizeBytes) {
        value = thumbLoader.load(item, px)
    }.value
}

@Composable
fun MediaThumb(
    item: UiMedia?,
    thumbLoader: app.player.core.android.gates.ThumbGate,
    modifier: Modifier = Modifier,
    corner: Dp = 10.dp,
    contentScale: ContentScale = ContentScale.Crop,

    requestSize: Dp = 96.dp
) {
    val density = LocalDensity.current
    val px = with(density) { requestSize.toPx() }.toInt()
    val bmp = rememberThumb(item, px, thumbLoader)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {

        val image = remember(bmp) { bmp?.asImageBitmap() }
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale
            )
        } else {
            Icon(
                imageVector = if (item?.type == MediaType.VIDEO) AppIcons.Video else AppIcons.Music,
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(IconSize.standard),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SelectionIndicator(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainerHighest
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(
                AppIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaRow(
    entity: UiMedia,
    thumbLoader: app.player.core.android.gates.ThumbGate,

    progress: Float? = null,

    dupCount: Int = 1,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,

    onDupClick: (() -> Unit)? = null,
    onLongClick: () -> Unit,

    selectionMode: Boolean = false,
    selected: Boolean = false
) {
    val dupActionLabel =
        if (dupCount > 1 && onDupClick != null) stringResource(R.string.duplicates, dupCount) else null
    Row(
        modifier = modifier
            .fillMaxWidth()

            .semantics(mergeDescendants = true) {
                if (selectionMode) this.selected = selected
                val label = dupActionLabel
                val onDup = onDupClick
                if (label != null && onDup != null) {
                    customActions = listOf(
                        CustomAccessibilityAction(label) { onDup(); true }
                    )
                }
            }
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = Space.M, vertical = Space.M),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            SelectionIndicator(selected)
            Spacer(Modifier.size(Space.M))
        }

        MediaThumb(entity, thumbLoader, Modifier.size(54.dp), requestSize = 54.dp)
        Spacer(Modifier.size(Space.M))
        Column(Modifier.weight(1f)) {
            Text(
                text = entity.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.size(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatDuration(entity.durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "  ·  ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    formatSize(entity.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "  ·  ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    formatDate(entity.dateModifiedSec),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )

                if (dupCount > 1) {
                    Text(
                        "  ·  " + stringResource(R.string.duplicates, dupCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.clickable(
                            enabled = onDupClick != null,
                            onClick = { onDupClick?.invoke() }
                        )
                    )
                }
            }
            if (progress != null && progress > 0.01f) {
                Spacer(Modifier.size(6.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(50)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                    gapSize = 0.dp,
                    drawStopIndicator = {}
                )
            }
        }
    }
}

@Composable
fun DrawerLogo(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = AppIcons.Play,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(IconSize.standard)
            )
        }
        Spacer(Modifier.size(12.dp))
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/** Drops the fraction for whole values ("2" instead of "2.0") for multiplier labels. */
fun formatMultiplierValue(x: Float): String = if (x % 1f == 0f) "${x.toInt()}" else "$x"
