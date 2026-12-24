package app.player.ui.common
import app.player.core.model.MediaSource
import app.player.core.model.MediaType

import app.player.core.suspendCatching
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.player.ui.theme.Corner
import app.player.ui.theme.MinTouchTarget
import app.player.ui.theme.Space
import app.player.ui.theme.IconSize
import app.player.core.ui.R
import app.player.core.model.UiMedia

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    full: Boolean = true,

    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = full),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = Corner.large, topEnd = Corner.large)
    ) {
        Column(
            Modifier
                .padding(bottom = Space.M)
                .heightIn(max = 640.dp)

                .then(
                    if (scrollable) Modifier.verticalScroll(rememberScrollState())
                    else Modifier
                )
        ) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,

                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = Space.XXL, vertical = Space.S)
                )
            }
            content()
        }
    }
}

@Composable
fun KeyboardAwareSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {

        val window = (androidx.compose.ui.platform.LocalView.current.parent
                as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            // Edge-to-edge insets: on API 30+ rely on WindowInsets.ime + imePadding()
            // only (ADJUST_RESIZE would resize the window on top of the inset and
            // double-shift the sheet). On API < 30 IME insets are not dispatched,
            // so the window resize is the only mechanism that lifts the sheet.
            val softInputMode = if (android.os.Build.VERSION.SDK_INT >= 30)
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            window?.setSoftInputMode(softInputMode)
            window?.setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.MATCH_PARENT
            )
        }
        androidx.compose.foundation.layout.Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable(
                    interactionSource = androidx.compose.runtime.remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            androidx.compose.material3.Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()

                    .pointerInput(Unit) { detectTapGestures { } },
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                Column(
                    Modifier
                        .navigationBarsPadding()
                        .padding(bottom = 12.dp)
                        .heightIn(max = 640.dp)
                ) {
                    if (title != null) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                        )
                    }
                    content()
                }
            }
        }
    }
}

@Composable
fun SheetActionRow(
    icon: ImageVector?,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    iconTint: Color = tint,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.XXL, vertical = Space.M),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(IconSize.standard))
            Spacer(Modifier.size(Space.L))
        }
        Text(
            label,
            color = tint,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
    }
}

@Composable
private fun DialogTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
fun PlayerDialog(
    onDismiss: () -> Unit,
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String? = null,
    destructive: Boolean = false,
    dismissOnConfirm: Boolean = true,
    body: @Composable ColumnScope.() -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { DialogTitle(title) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(Space.S),
                content = body
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                if (dismissOnConfirm) onDismiss()
            }) {
                Text(
                    confirmLabel,
                    color = if (destructive) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            if (dismissLabel != null) {
                TextButton(onClick = onDismiss) {
                    Text(
                        dismissLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

@Composable
fun LongPressSheet(
    entity: UiMedia,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onPlayFromStart: () -> Unit,
    onPlayNext: () -> Unit,
    onDelete: () -> Unit,
    onInfo: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,

    onSelect: (() -> Unit)? = null
) {
    PlayerSheet(onDismiss = onDismiss, title = entity.displayName) {
        SheetActionRow(AppIcons.Play, stringResource(R.string.action_play), onPlay)
        SheetActionRow(AppIcons.Refresh, stringResource(R.string.start_over), onPlayFromStart)
        SheetActionRow(AppIcons.Next, stringResource(R.string.action_play_next), onPlayNext)
        if (onSelect != null) {
            SheetActionRow(AppIcons.SelectAll, stringResource(R.string.action_select), onSelect)
        }
        SheetActionRow(AppIcons.Info, stringResource(R.string.action_info), onInfo)
        SheetActionRow(AppIcons.Share, stringResource(R.string.action_share), onShare)
        SheetActionRow(AppIcons.Rename, stringResource(R.string.action_rename), onRename)
        SheetActionRow(
            AppIcons.Delete,
            stringResource(R.string.action_delete),
            onDelete,
            tint = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
fun FileInfoDialog(
    entity: UiMedia,
    loadDuplicates: suspend (UiMedia) -> List<UiMedia>,
    onDismiss: () -> Unit
) {
    var copies by remember { mutableStateOf<List<UiMedia>>(emptyList()) }
    LaunchedEffect(entity.key) {
        copies = suspendCatching { loadDuplicates(entity) }
            .getOrDefault(emptyList())
    }

    PlayerDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.action_info),
        confirmLabel = stringResource(R.string.ok),
        onConfirm = onDismiss
    ) {
        InfoRow(stringResource(R.string.info_name), entity.displayName)

        InfoRow(
            stringResource(R.string.info_path),
            if (entity.folderPath.isNotBlank()) "${entity.folderPath}/${entity.displayName}"
            else entity.displayName
        )
        InfoRow(
            stringResource(R.string.info_type),
            stringResource(if (entity.type == MediaType.VIDEO) R.string.video else R.string.audio)
        )
        InfoRow(stringResource(R.string.info_size), formatSize(entity.sizeBytes))
        InfoRow(stringResource(R.string.info_duration), formatDuration(entity.durationMs))
        InfoRow(stringResource(R.string.info_added), formatDate(entity.dateModifiedSec))
        entity.mime?.let { InfoRow(stringResource(R.string.info_codec), it) }
        if (copies.size > 1) {
            Spacer(Modifier.size(4.dp))
            Text(
                stringResource(R.string.duplicates, copies.size),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            copies.forEach { copy ->
                Text(
                    text = "• ${copy.displayName}" +
                            if (copy.source == MediaSource.SAF) "  (SAF)" else "  (${copy.volume})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,

            modifier = Modifier.widthIn(min = 72.dp)
        )
        Text(
            value,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun InputDialog(
    title: String,
    label: String,
    initial: String = "",
    onOk: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { DialogTitle(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onOk(text.trim()) },
                enabled = text.isNotBlank()
            ) {
                Text(
                    stringResource(R.string.save),
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    stringResource(R.string.cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    detail: String? = null,
    confirmLabel: String = stringResource(R.string.delete)
) {
    PlayerDialog(
        onDismiss = onDismiss,
        title = title,
        confirmLabel = confirmLabel,
        dismissLabel = stringResource(R.string.cancel),
        destructive = true,
        onConfirm = onConfirm
    ) {
        Text(text)
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
