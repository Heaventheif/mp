package app.player.playback.engine.transcode

import app.player.core.suspendCatching
import android.net.Uri
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.playback.engine.AttemptEventBus
import app.player.core.android.TranscodeState
import app.player.playback.client.TranscodeOutput

class TranscodeRepository(
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val log: AppLogger = NoopAppLogger,
    cacheDirProvider: () -> File
) : TranscodeCoordinator {

    private val cacheDir = cacheDirProvider

    private val _state = MutableStateFlow<TranscodeState>(TranscodeState.Idle)
    override val state: StateFlow<TranscodeState> = _state.asStateFlow()

    private val attemptBus = AttemptEventBus<TranscodeState>()
    override val events: SharedFlow<Pair<Long, TranscodeState>> = attemptBus.events

    @Synchronized
    override fun beginTranscodeAttempt(): Long = attemptBus.beginAttempt()

    private val attempted: MutableSet<Uri> = ConcurrentHashMap.newKeySet<Uri>()

    override fun markAttempted(uri: Uri): Boolean = attempted.add(uri)

    override fun clearAttempt(uri: Uri) {
        attempted.remove(uri)
    }

    override fun wasAttempted(uri: Uri): Boolean = uri in attempted

    private val activeWrites: MutableSet<File> = ConcurrentHashMap.newKeySet()

    // Finished outputs the player may still be reading; released on delete.
    private val finishedOutputs: MutableSet<File> = ConcurrentHashMap.newKeySet()

    val outputDir: File
        get() = File(cacheDir(), TranscodeOutput.OUTPUT_DIR_NAME).apply { mkdirs() }

    override fun newOutputFile(): File {
        val f = File(outputDir, "transcoded_${UUID.randomUUID()}.mp4")
        activeWrites.add(f)
        return f
    }

    override fun finishWrite(file: File) {
        // Publish before releasing the write so clear() never sees a gap.
        // Canonical paths make the set match File(uri.path) and listFiles() entries.
        if (file.exists()) finishedOutputs.add(canonical(file))
        activeWrites.remove(file)
    }

    private fun canonical(file: File): File = try {
        file.canonicalFile
    } catch (e: java.io.IOException) {
        file.absoluteFile
    }

    /** True while [file] is an in-flight transcode output the encoder still owns. */
    fun isActiveWrite(file: File): Boolean = file in activeWrites

    /** True while the Settings cache clear must keep [file]. */
    fun isProtectedOutput(file: File): Boolean = file in activeWrites || canonical(file) in finishedOutputs

    @Synchronized
    override fun updateState(newState: TranscodeState) {
        publishState(attemptBus.currentAttemptId(), newState)
    }

    @Synchronized
    override fun updateStateForAttempt(attemptId: Long, newState: TranscodeState) {
        // Untagged or invalid attempts must never touch the active attempt's state.
        if (attemptId <= 0L) {
            if (newState is TranscodeState.Success) deleteResult(newState.resultUri)
            return
        }
        if (attemptId == attemptBus.currentAttemptId()) {
            publishState(attemptId, newState)
        } else if (newState is TranscodeState.Success) {
            deleteResult(newState.resultUri)
        }
    }

    @Synchronized
    override fun abandonAttempt(attemptId: Long) {
        if (attemptId <= 0L) return
        attemptBus.invalidateAttempt(attemptId)
        if (stateAttemptId != attemptId) return
        when (val st = _state.value) {
            is TranscodeState.Running -> _state.value = TranscodeState.Idle
            is TranscodeState.Success -> {
                _state.value = TranscodeState.Idle
                deleteResult(st.resultUri)
            }
            else -> Unit
        }
        stateAttemptId = 0L
    }

    private var stateAttemptId = 0L

    private fun publishState(tag: Long, newState: TranscodeState) {
        _state.value = newState
        stateAttemptId = tag
        attemptBus.emitFor(tag, newState)
    }

    @Synchronized
    override fun acknowledgeTerminal(state: TranscodeState) {
        if (state !is TranscodeState.Failed) return
        if (_state.value == state) {
            _state.value = TranscodeState.Idle
            stateAttemptId = 0L
        }
    }

    override fun deleteResult(resultUri: Uri) {
        val path = resultUri.path ?: return

        ioScope.launch(Dispatchers.IO) {
            suspendCatching {
                val f = File(path)

                if (f.canonicalPath.startsWith(outputDir.canonicalPath + File.separator)) {
                    f.delete()
                    finishedOutputs.remove(canonical(f))
                }
            }.onFailure { log.warn("Transcode", "failed to delete transcode output", it) }
        }
    }

    private var sessionEpoch = 0

    @Synchronized
    override fun beginSession(): Int = ++sessionEpoch

    override fun endSessionIfCurrent(epoch: Int) {
        val ended = synchronized(this) {
            if (sessionEpoch != epoch) return@synchronized false
            onPlaybackSessionEnded()
            _state.value = TranscodeState.Idle
            stateAttemptId = 0L
            true
        }
        if (ended) cleanupAll()
    }

    override fun cleanupAll() {
        outputDir.listFiles()?.forEach { file ->
            if (!activeWrites.contains(file)) {
                finishedOutputs.remove(canonical(file))
                suspendCatching { file.delete() }
                    .onFailure { log.warn("Transcode", "failed to clean cached output", it) }
            }
        }
    }

    fun onPlaybackSessionEnded() {
        attempted.clear()
        attemptBus.invalidateCurrent()
    }
}
