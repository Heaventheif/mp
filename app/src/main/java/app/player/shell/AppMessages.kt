package app.player.shell

import app.player.core.android.TranscodeState
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.player.playback.client.PlaybackErrorKind
import app.player.R
import app.player.domain.MediaLibraryRepository
import app.player.domain.VideoPreferencesRepository
import app.player.core.android.gates.TranscodeEventsGate
import app.player.core.log.AppLogger
import app.player.playback.client.PlayerConnection
import app.player.ui.common.AppSnackbar
import app.player.ui.common.PlayerDialog
import app.player.ui.common.TranscodeFailureReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Dismisses the visible snackbar unless it is an indefinite one (e.g. reconnect with an action);
 * new messages then queue behind it instead of erasing the action.
 */
private fun SnackbarHostState.dismissTransient() {
    val current = currentSnackbarData ?: return
    if (current.visuals.duration == SnackbarDuration.Indefinite) return
    current.dismiss()
}

class AppMessagesState(private val scope: CoroutineScope) {

    val snackbar = SnackbarHostState()

    class ResMessage(@StringRes val res: Int, val args: Array<out Any>)

    var resMessage by mutableStateOf<ResMessage?>(null)
        private set

    fun showMessage(@StringRes res: Int, vararg args: Any) {
        snackbar.dismissTransient()
        resMessage = ResMessage(res, args)
    }

    fun showMessage(text: String) {
        scope.launch {
            snackbar.dismissTransient()
            snackbar.showSnackbar(text)
        }
    }

    fun clearResMessage() {
        resMessage = null
    }
}

@Composable
fun rememberAppMessagesState(
    conn: PlayerConnection,

    library: MediaLibraryRepository,
    transcodeEventsGate: TranscodeEventsGate,
    videoPrefs: VideoPreferencesRepository,
    log: AppLogger = app.player.core.log.NoopAppLogger
): AppMessagesState {
    val scope = rememberCoroutineScope()
    val state = remember { AppMessagesState(scope) }

    val resMessage = state.resMessage
    val resText = resMessage?.let { stringResource(it.res, *it.args) }
    LaunchedEffect(resMessage) {
        val text = resText ?: return@LaunchedEffect
        state.snackbar.dismissTransient()
        state.snackbar.showSnackbar(text)
        state.clearResMessage()
    }

    val connectFailed by conn.connectFailed.collectAsStateWithLifecycle()
    val connectFailedText = stringResource(R.string.player_connect_failed)
    val reconnectText = stringResource(R.string.player_reconnect)
    LaunchedEffect(connectFailed) {
        if (!connectFailed) return@LaunchedEffect
        val r = state.snackbar.showSnackbar(
            message = connectFailedText,
            actionLabel = reconnectText,
            duration = SnackbarDuration.Indefinite
        )
        if (r == SnackbarResult.ActionPerformed) conn.retryConnect()
    }

    val scanErrors by library.lastScanErrors
        .collectAsStateWithLifecycle(initialValue = emptyList())
    LaunchedEffect(scanErrors) {
        if (scanErrors.isNotEmpty()) {
            state.showMessage(R.string.scan_partial)
        }
    }

    val prefsImportFailed by videoPrefs.legacyImportFailed
        .collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(prefsImportFailed) {
        if (!prefsImportFailed) return@LaunchedEffect
        videoPrefs.acknowledgeLegacyImportFailure()
        state.showMessage(R.string.prefs_import_failed)
    }

    val playStartFailed by conn.playStartFailed.collectAsStateWithLifecycle()
    val playStartFailedText = stringResource(R.string.play_start_failed)
    LaunchedEffect(playStartFailed) {
        if (!playStartFailed) return@LaunchedEffect
        conn.clearPlayStartFailed()
        state.showMessage(playStartFailedText)
    }

    val transcodeState by transcodeEventsGate.state
        .collectAsStateWithLifecycle(initialValue = TranscodeState.Idle)
    LaunchedEffect(transcodeState) {
        when (val st = transcodeState) {
            is TranscodeState.Running -> if (st.progress <= 0) {
                state.showMessage(R.string.transcode_running)
            }

            is TranscodeState.Failed -> {

                log.warn("TranscodeUI", "transcode failed: ${st.reason}")
                if (st.reason != "cancelled") {
                    state.showMessage(TranscodeFailureReason.of(st.reason).messageRes)
                }
                transcodeEventsGate.acknowledgeTerminal(st)
            }
            else -> {}
        }
    }
    return state
}

@Composable
fun AppMessagesHostContent(state: AppMessagesState) {
    SnackbarHost(state.snackbar) { data -> AppSnackbar(data) }
}

@Composable
fun AppMessagesDialogs(conn: PlayerConnection) {

    val unsupported by conn.unsupported.collectAsStateWithLifecycle()
    unsupported?.let { u ->
        val names = u.names.joinToString(stringResource(R.string.list_separator))
        val message = stringResource(R.string.unsupported_video, names)
        PlayerDialog(
            onDismiss = { conn.clearUnsupported() },
            title = stringResource(R.string.unsupported_title),
            confirmLabel = stringResource(R.string.ok),
            onConfirm = { conn.clearUnsupported() }
        ) {
            Text(message)
        }
    }

    val playerError by conn.error.collectAsStateWithLifecycle()

    playerError?.takeIf { unsupported == null }?.let { err ->

        val message = when (err.kind) {
            PlaybackErrorKind.ACCESS ->
                stringResource(R.string.error_access)

            PlaybackErrorKind.DECODER ->
                stringResource(R.string.error_decoder)

            PlaybackErrorKind.VIDEO_DECODER ->
                stringResource(R.string.error_video_decoder)

            else -> stringResource(R.string.error_format)
        }
        PlayerDialog(
            onDismiss = { conn.clearError() },
            title = stringResource(R.string.error_title),
            confirmLabel = stringResource(R.string.ok),
            onConfirm = { conn.clearError() }
        ) {
            Text(message)
        }
    }
}
