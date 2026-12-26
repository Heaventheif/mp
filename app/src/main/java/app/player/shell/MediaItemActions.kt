package app.player.shell

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.player.R
import app.player.domain.MediaActions
import app.player.domain.usecase.DeleteMediaUseCase
import app.player.core.model.MediaSource
import app.player.core.model.MediaType
import app.player.core.model.UiMedia
import app.player.core.suspendCatching
import app.player.playback.client.PlayerConnection
import app.player.ui.common.ConfirmDialog
import app.player.ui.common.InputDialog
import kotlinx.coroutines.CoroutineScope

private const val SAVE_FIELD_SEP = "\u001F"

internal fun encodeUiMediaItem(item: UiMedia?): String? {
    if (item == null) return null
    return listOf(
        item.key, item.type.name, item.uri, item.displayName, item.artist ?: "",
        item.durationMs.toString(), item.sizeBytes.toString(), item.dateModifiedSec.toString(),
        item.mime ?: "", item.volume, item.source.name, item.folderPath
    ).joinToString(SAVE_FIELD_SEP) { escapeSaveToken(it) }
}

internal fun decodeUiMediaItem(encoded: String?): UiMedia? {
    if (encoded == null) return null
    return suspendCatching {
        val f = encoded.split(SAVE_FIELD_SEP).map(::unescapeSaveToken)
        check(f.size == 12)
        UiMedia(
            key = f[0],
            type = MediaType.valueOf(f[1]),
            uri = f[2],
            displayName = f[3],
            artist = f[4].takeIf(String::isNotEmpty),
            durationMs = f[5].toLong(),
            sizeBytes = f[6].toLong(),
            dateModifiedSec = f[7].toLong(),
            mime = f[8].takeIf(String::isNotEmpty),
            volume = f[9],
            source = MediaSource.valueOf(f[10]),
            folderPath = f[11]
        )
    }.getOrNull()
}

internal fun encodeMediaKeys(items: List<UiMedia>): String? =
    encodeKeyList(items.map { it.key })

internal fun decodeMediaKeys(encoded: String?): List<String> =
    decodeKeyList(encoded)

@Composable
fun rememberMediaItemActionsState(
    conn: PlayerConnection,
    mediaActions: MediaActions,
    messages: AppMessagesState,

    appScope: CoroutineScope,

    deleteMedia: DeleteMediaUseCase
): MediaActionsCoordinator {
    val context = LocalContext.current

    // Fix (review): the coordinator below is created ONCE in remember{} and
    // captured the composition-time context; after an in-app locale change the
    // share-chooser title would resolve against the OLD context. Keep the
    // latest context in a state object the lambdas read at call time instead.
    val currentContext by rememberUpdatedState(context)
    val shareTitle by rememberUpdatedState(stringResource(R.string.action_share))

    val savedDeleteTarget = rememberSaveable { mutableStateOf<String?>(null) }
    val savedRenameTarget = rememberSaveable { mutableStateOf<String?>(null) }

    val deleteTarget = remember { mutableStateOf<UiMedia?>(decodeUiMediaItem(savedDeleteTarget.value)) }
    val renameTarget = remember { mutableStateOf<UiMedia?>(decodeUiMediaItem(savedRenameTarget.value)) }

    val pendingDeleteKey = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingRenameKey = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingRenameName = rememberSaveable { mutableStateOf<String?>(null) }

    val retryRenameKey = rememberSaveable { mutableStateOf<String?>(null) }
    val retryRenameName = rememberSaveable { mutableStateOf<String?>(null) }
    val savedDeleteManyKeys = rememberSaveable { mutableStateOf<String?>(null) }
    val deleteManyTarget = remember { mutableStateOf<List<UiMedia>>(emptyList()) }
    val deleteManyRestored = remember { mutableStateOf(false) }
    val pendingDeleteManyKeys = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteManyResumeKeys = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteManySafKeys = rememberSaveable { mutableStateOf<String?>(null) }
    val deletePathHint = rememberSaveable { mutableStateOf<String?>(null) }
    val deleteHiddenCopies = rememberSaveable { mutableStateOf(false) }
    val deleteManyHiddenCopies = rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(deleteTarget.value) {
        savedDeleteTarget.value = encodeUiMediaItem(deleteTarget.value)
    }
    LaunchedEffect(renameTarget.value) {
        savedRenameTarget.value = encodeUiMediaItem(renameTarget.value)
    }
    LaunchedEffect(Unit) {
        val keys = decodeMediaKeys(savedDeleteManyKeys.value)
        if (keys.isNotEmpty() && deleteManyTarget.value.isEmpty()) {
            val found = deleteMedia.byKeys(keys).associateBy { it.key }
            val restored = keys.mapNotNull { found[it] }
            if (deleteManyTarget.value.isEmpty()) deleteManyTarget.value = restored
        }
        deleteManyRestored.value = true
    }
    LaunchedEffect(deleteManyTarget.value, deleteManyRestored.value) {
        if (deleteManyRestored.value) {
            savedDeleteManyKeys.value = encodeMediaKeys(deleteManyTarget.value)
        }
    }

    val stateRef = remember { mutableStateOf<MediaActionsCoordinator?>(null) }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result -> stateRef.value?.onDeleteConsentResult(result.resultCode) }

    val writeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result -> stateRef.value?.onRenameConsentResult(result.resultCode) }

    val state = remember {
        MediaActionsCoordinator(
            deleteMedia, mediaActions, conn, appScope,
            showMessageRes = { res, args -> messages.showMessage(res, *args) },
            requestDeleteConsent = { sender ->
                deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
            },
            requestWriteConsent = { sender ->
                writeLauncher.launch(IntentSenderRequest.Builder(sender).build())
            },

            launchShareChooser = { intent, title ->
                suspendCatching {
                    currentContext.startActivity(Intent.createChooser(intent, title))
                }
            },
            shareChooserTitle = { shareTitle },
            state = MediaActionsUiState(
                deleteTarget, renameTarget, pendingDeleteKey, pendingRenameKey,
                pendingRenameName, retryRenameKey, retryRenameName,
                deleteManyTarget, pendingDeleteManyKeys, pendingDeleteManyResumeKeys,
                deletePathHint, deleteHiddenCopies, deleteManyHiddenCopies,
                pendingDeleteManySafKeys
            )
        )
    }
    stateRef.value = state

    LaunchedEffect(state.state.retryRenameKey.value, state.state.retryRenameName.value) {
        state.handleRetryRename()
    }
    return state
}

@Composable
fun MediaItemActionsDialogs(state: MediaActionsCoordinator) {

    state.state.deleteTarget.value?.let { target ->
        val pathDetail = state.state.deletePathHint.value?.let {
            stringResource(R.string.delete_path_hint, it)
        }
        // H6: warn about hidden duplicate copies on single-item delete too,
        // not only in the bulk-delete confirmation.
        val copiesDetail = if (state.state.deleteHiddenCopies.value)
            stringResource(R.string.delete_many_copies_hint) else null
        val detail = listOfNotNull(pathDetail, copiesDetail).takeIf { it.isNotEmpty() }?.joinToString("\n")
        ConfirmDialog(
            title = stringResource(R.string.delete_title),
            text = stringResource(R.string.delete_text, target.displayName),
            detail = detail,
            onConfirm = { state.confirmDelete(target) },
            onDismiss = { state.dismissDelete() }
        )
    }

    state.state.deleteManyTarget.value.takeIf { it.isNotEmpty() }?.let { targets ->
        if (state.state.deleteManyHiddenCopies.value) {

            ConfirmDialog(
                title = stringResource(R.string.delete_many_title, targets.size),
                text = stringResource(R.string.delete_many_text),
                detail = stringResource(R.string.delete_many_copies_hint),
                onConfirm = { state.confirmDeleteMany(targets) },
                onDismiss = { state.dismissDeleteMany() }
            )
        } else ConfirmDialog(
            title = stringResource(R.string.delete_many_title, targets.size),
            text = stringResource(R.string.delete_many_text),
            onConfirm = { state.confirmDeleteMany(targets) },
            onDismiss = { state.dismissDeleteMany() }
        )
    }

    state.state.renameTarget.value?.let { target ->
        InputDialog(
            title = stringResource(R.string.rename_title),
            label = stringResource(R.string.rename_label),
            initial = target.displayName,
            onOk = { newName ->
                state.dismissRename()
                state.performRename(target, newName)
            },
            onDismiss = { state.dismissRename() }
        )
    }
}
