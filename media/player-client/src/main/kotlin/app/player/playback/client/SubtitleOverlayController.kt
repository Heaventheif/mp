package app.player.playback.client

import kotlinx.coroutines.flow.receiveAsFlow
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import app.player.media.subtitle.ExternalSubtitle
import app.player.core.android.UriDisplayNameResolver
import app.player.core.model.CharsetDetector
import app.player.core.model.SubtitleEncoding
import app.player.core.suspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SubtitleOverlayController(
    private val appContext: Context,
    private val scope: CoroutineScope,

    private val controllerNow: () -> MediaController?,

    private val awaitController: suspend () -> MediaController?,

    private val charsetDetector: CharsetDetector? = null
) {

    private val _externalSubs = MutableStateFlow<List<ExternalSubtitle.Entry>?>(null)
    private val _externalSubsModel = MutableStateFlow<List<SubtitleTextEntry>?>(null)

    val externalSubs: StateFlow<List<SubtitleTextEntry>?> = _externalSubsModel.asStateFlow()

    private val _externalName = MutableStateFlow<String?>(null)
    val externalName: StateFlow<String?> = _externalName.asStateFlow()

    private val _externalVisible = MutableStateFlow(true)
    val externalVisible: StateFlow<Boolean> = _externalVisible.asStateFlow()

    private val _subDelayUs = MutableStateFlow(0L)
    val subDelayUs: StateFlow<Long> = _subDelayUs.asStateFlow()

    // Buffered channel: persistence requests are never dropped while no collector is attached.
    private val _externalChoice = kotlinx.coroutines.channels.Channel<Pair<String, Uri?>>(
        kotlinx.coroutines.channels.Channel.BUFFERED
    )
    val externalChoice: kotlinx.coroutines.flow.Flow<Pair<String, Uri?>> =
        _externalChoice.receiveAsFlow()

    /** Closes the choice channel; buffered choices drain before collectors complete (H4). */
    fun closeChoices() {
        _externalChoice.close()
    }

    var externalFor: String? = null

    private var lastSeenMediaId: String? = null

    /** Keeps in-memory external subtitles and delay when the active item is renamed. */
    fun remapKey(oldKey: String, newKey: String) {
        if (externalFor == oldKey) externalFor = newKey
        if (lastSeenMediaId == oldKey) lastSeenMediaId = newKey
    }

    fun clearIfNotCurrent(mediaId: String?, initialDelayUs: Long? = null) {
        if (mediaId != lastSeenMediaId) {
            lastSeenMediaId = mediaId
            _subDelayUs.value = initialDelayUs ?: 0L
        }
        if (mediaId != externalFor) {
            val hadExternal = _externalSubs.value != null
            _externalSubs.value = null
            _externalSubsModel.value = null
            _externalName.value = null

            if (hadExternal) {
                controllerNow()?.let { c ->
                    suspendCatching {
                        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .build()
                    }
                }
            }
        }

    }

    private fun displayNameOf(uri: Uri): String? =
        UriDisplayNameResolver.queryDisplayNameNotBlank(appContext.contentResolver, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

    suspend fun attachExternalSubtitle(
        uri: Uri,
        label: String? = null,

        announce: Boolean = true
    ): Boolean {
        val c = controllerNow() ?: awaitController() ?: return false
        val key = c.currentMediaItem?.mediaId ?: return false
        val entries = withContext(Dispatchers.IO) {
            suspendCatching {

                val bytes = appContext.contentResolver.openInputStream(uri)?.use {
                    app.player.core.readBoundedOrNull(it)
                }
                if (bytes == null || bytes.isEmpty()) null
                else ExternalSubtitle.parse(SubtitleEncoding.decodeToString(bytes, charsetDetector))
            }.getOrNull()
        }
        if (entries.isNullOrEmpty()) return false
        val name = label ?: withContext(Dispatchers.IO) { displayNameOf(uri) }
        // The user may have skipped to another item while the file was parsed.
        if (c.currentMediaItem?.mediaId != key) return false
        externalFor = key
        _externalName.value = name
        _externalVisible.value = true
        _externalSubs.value = entries
        _externalSubsModel.value = entries.map { it.toTextEntry() }
        if (announce) _externalChoice.trySend(key to uri)

        suspendCatching {
            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
        return true
    }

    fun setExternalVisible(visible: Boolean) { _externalVisible.value = visible }

    fun clearExternalSubtitle() {
        if (_externalSubs.value == null) return
        externalFor?.let { _externalChoice.trySend(it to null) }
        _externalSubs.value = null
        _externalSubsModel.value = null
        _externalName.value = null

        controllerNow()?.let { c ->
            suspendCatching {
                c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .build()
            }
        }
        scope.launch { sendDelayToService(_subDelayUs.value) }
    }

    suspend fun setSubtitleDelay(us: Long) {
        _subDelayUs.value = us

        if (_externalSubs.value != null) return
        sendDelayToService(us)
    }

    fun activeExternalTextAt(posMs: Long): String? =
        _externalSubs.value?.let { ExternalSubtitle.activeAt(it, posMs) }

    fun activeExternalEntriesAt(posMs: Long): List<String> =
        _externalSubs.value?.let { ExternalSubtitle.activeEntriesAt(it, posMs) } ?: emptyList()

    /** Next cue start/end transition after [posMs], used to sleep until the change. */
    fun nextExternalBoundaryMs(posMs: Long): Long? {
        val list = _externalSubs.value ?: return null
        var next: Long? = null
        for (e in list) {
            if (e.startMs > posMs) {
                if (next == null || e.startMs < next) next = e.startMs
            } else if (e.endMs > posMs) {
                if (next == null || e.endMs < next) next = e.endMs
            }
        }
        return next
    }

    private suspend fun sendDelayToService(us: Long) {

        val c = controllerNow() ?: awaitController() ?: return
        SessionCommands.setDelay(c, us)
    }
}
