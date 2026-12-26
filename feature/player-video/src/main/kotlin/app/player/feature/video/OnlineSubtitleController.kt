package app.player.feature.video

import android.net.Uri
import app.player.core.android.SaveLocation
import app.player.core.android.SaveResult
import app.player.core.android.gates.OnlineSubtitleGate
import app.player.core.model.DownloadedSubtitle
import app.player.core.model.OnlineSubtitle
import app.player.core.model.VideoMetadata
import app.player.feature.player_video.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class OnlineSubtitleController(

    private val videoKey: String,
    private val videoName: String,
    private val deps: OnlineSubtitleGate,

    private val lastSearchCache: LastSearchCache,

    private val scope: CoroutineScope,
    videoUri: Uri? = null
) {

    private val videoUri: Uri = videoUri ?: Uri.parse(videoKey)

    private data class Pending(val item: OnlineSubtitle, val file: DownloadedSubtitle)

    data class SavedSubtitleEvent(
        val uri: Uri,
        val format: String,
        val name: String
    )

    data class UiState(
        val query: String = "",
        val searching: Boolean = false,
        val results: List<OnlineSubtitle> = emptyList(),

        val statusRes: Int? = null,
        val statusArg: String? = null,
        val busyId: String? = null
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _savedSubtitleEvents = Channel<SavedSubtitleEvent>(Channel.BUFFERED)
    val savedSubtitleEvents: Flow<SavedSubtitleEvent> = _savedSubtitleEvents.receiveAsFlow()

    private var meta: VideoMetadata? = null
    private var prefilled = false
    private var initialAutoSearchDone = false
    private var pendingFolder: Pending? = null
    private var searchJob: Job? = null
    private var searchSeq = 0
    private var deliverJob: Job? = null

    suspend fun onSheetOpened() {
        if (initialAutoSearchDone) return
        initialAutoSearchDone = true
        val cached = lastSearchCache.get(cacheKey())
        if (cached != null) {
            prefilled = true
            _state.value = _state.value.copy(query = cached.first, results = cached.second)
            return
        }
        search(auto = true)
    }

    /** [auto] searches are deduplicated; an explicit (user) search supersedes any in-flight one. */
    fun search(forceRefresh: Boolean = false, auto: Boolean = false) {
        if (auto && _state.value.searching) return
        val requestId = ++searchSeq
        // Snapshot before awaiting metadata so typing during the wait cannot mix queries.
        val querySnapshot = _state.value.query.trim()
        searchJob?.cancel()
        _state.value = _state.value.copy(searching = true, statusRes = null, statusArg = null)
        searchJob = scope.launch {
            try {

                // Read the setting first: a disabled fingerprint must not open
                // the video file for hashing at all.
                val sendFingerprint = deps.sendFingerprintEnabled()
                val cached = meta
                val m = if (cached != null && (cached.hash != null || !sendFingerprint)) {
                    cached
                } else {
                    // A cached no-hash result is recomputed once the setting turns on.
                    withTimeoutOrNull(4_000) {
                        deps.collectMetadata(
                            videoUri, videoName,
                            deps.findLibraryEntity(videoUri.toString()),
                            includeHash = sendFingerprint
                        )
                    }?.also { meta = it } ?: cached
                }

                val mToSend = if (sendFingerprint) m else m?.copy(hash = null)

                val langs = searchLangs(deps.preferredSubLanguage())
                if (forceRefresh) lastSearchCache.remove(cacheKey())
                val r = deps.searchSubtitles(videoName, querySnapshot, mToSend, forceRefresh, langs)
                if (requestId != searchSeq) return@launch // superseded: never overwrite newer state
                var s = _state.value.copy(results = r.results)
                if (!prefilled && querySnapshot.isBlank() && _state.value.query.isBlank()) {
                    s = s.copy(query = r.title)
                    prefilled = true
                }

                lastSearchCache.put(
                    cacheKey(),
                    (if (r.title.isNotBlank()) r.title else querySnapshot) to r.results
                )
                if (r.results.isEmpty()) s = s.copy(statusRes = R.string.sub_online_none, statusArg = null)
                _state.value = s
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestId == searchSeq) {
                    _state.value = _state.value.copy(results = emptyList(), statusRes = errorMessage(e), statusArg = null)
                }
            } finally {
                if (requestId == searchSeq) _state.value = _state.value.copy(searching = false)
            }
        }
    }

    fun deliver(
        item: OnlineSubtitle,
        file: DownloadedSubtitle? = null,
        allowPrompt: Boolean = true,
        onNeedsFolder: (hint: Uri?) -> Unit
    ) {
        if (_state.value.busyId != null) return
        deliverJob?.cancel()
        _state.value = _state.value.copy(busyId = item.id, statusRes = null, statusArg = null)
        deliverJob = scope.launch {
            try {
                val dl = file ?: deps.downloadSubtitle(item.id)

                if (!app.player.core.model.SubtitleFormats.looksLikeSubtitle(dl.bytes)) {
                    _state.value = _state.value.copy(statusRes = R.string.sub_online_bad_content, statusArg = null)
                    return@launch
                }
                val entity = deps.findLibraryEntity(videoUri.toString())
                when (val res = deps.saveSubtitle(
                    videoUri, videoName, entity, dl.format, dl.bytes, allowPrompt
                )) {
                    is SaveResult.Saved -> {
                        _state.value = _state.value.copy(
                            busyId = null,
                            statusArg = res.displayName,
                            statusRes = savedMessage(res.location)
                        )

                        _savedSubtitleEvents.trySend(
                            SavedSubtitleEvent(res.uri, dl.format, res.displayName)
                        )
                    }
                    is SaveResult.NeedsFolder -> {
                        pendingFolder = Pending(item, dl)
                        _state.value = _state.value.copy(
                            busyId = null, statusRes = R.string.sub_online_pick_folder, statusArg = null
                        )
                        onNeedsFolder(res.hint)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(statusRes = errorMessage(e), statusArg = null)
            } finally {
                _state.value = _state.value.copy(busyId = null)
            }
        }
    }

    fun onFolderPicked(tree: Uri?) {
        val p = pendingFolder ?: return
        pendingFolder = null
        scope.launch {
            if (tree != null) deps.rememberTree(tree)
            deliver(p.item, p.file, allowPrompt = false) { }
        }
    }

    fun updateQuery(text: String) {
        _state.value = _state.value.copy(query = text)
    }

    fun close() {
        scope.cancel()
    }

    private fun savedMessage(location: SaveLocation) = when (location) {
        SaveLocation.BESIDE_VIDEO -> R.string.sub_online_saved_beside
        SaveLocation.DOWNLOADS -> R.string.sub_online_saved_downloads
        SaveLocation.CACHE -> R.string.sub_online_saved_cache
    }

    private suspend fun cacheKey(): String {
        val server = deps.subServerUrl()
        val fp = if (deps.sendFingerprintEnabled()) "1" else "0"
        return "$videoUri|$server|$fp|${deps.preferredSubLanguage()}"
    }

    private fun errorMessage(e: Throwable) = when (deps.errorOf(e)) {
        app.player.core.model.SubtitleError.NotConfigured -> R.string.sub_online_err_not_configured
        app.player.core.model.SubtitleError.Unauthorized -> R.string.sub_online_err_unauthorized
        app.player.core.model.SubtitleError.RateLimited -> R.string.sub_online_err_rate
        app.player.core.model.SubtitleError.QuotaExhausted -> R.string.sub_online_err_quota
        app.player.core.model.SubtitleError.Network -> R.string.sub_online_err_network

        app.player.core.model.SubtitleError.TooLarge -> R.string.sub_online_err_too_large
        else -> R.string.sub_online_err_server
    }

    companion object {

        fun searchLangs(preferred: String): List<String> =
            if (preferred.isBlank()) listOf("ar", "en")
            else listOf(preferred) + listOf("ar", "en").filter { it != preferred }
    }
}
