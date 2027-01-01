package app.player.playback.engine

import androidx.media3.common.Player
import kotlin.math.abs
import app.player.playback.client.EXTRA_MEDIA_TYPE

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackParamsAuthority(
    private val player: Player,

    private val isVideo: () -> Boolean = {
        player.currentMediaItem?.mediaMetadata?.extras
            ?.getInt(EXTRA_MEDIA_TYPE) == 1
    },

    // Audio only: clears preset formant/EQ bands and sets pitch in one snapshot.
    private val applyManualVoicePitch: ((Float) -> Unit)? = null
) {

    @Volatile
    private var audioPitch = 1f

    @Volatile
    private var requestedSpeed: Pair<String, Float>? = null

    @Volatile
    private var holdPreSpeed: Float? = null

    // Audio speed is per track: remember what the user picked in this session.
    private val audioSpeeds = java.util.concurrent.ConcurrentHashMap<String, Float>()

    @Volatile
    private var lastItemId: String? = null

    val holdActive: Boolean get() = holdPreSpeed != null

    fun persistedSpeed(): Float = holdPreSpeed ?: player.playbackParameters.speed

    fun beginHold(speed: Float): Boolean {
        if (!speed.isFinite() || speed <= 0f) return false
        if (holdPreSpeed != null) restoreHoldSpeed()
        holdPreSpeed = player.playbackParameters.speed
        writeIfChanged(paramsFor(isVideo(), speed.coerceIn(SPEED_MIN, SPEED_MAX), audioPitch))
        return true
    }

    fun restoreHoldSpeed() {
        val pre = holdPreSpeed ?: return
        writeIfChanged(paramsFor(isVideo(), pre, audioPitch))
    }

    fun clearHoldTransient() {
        holdPreSpeed = null
    }

    fun holdSnapshotForMigration(): Float? = holdPreSpeed

    fun adoptHoldSnapshot(preSpeed: Float) {
        holdPreSpeed = preSpeed
    }

    fun onAudioFxPitch(pitch: Float) {
        if (!pitch.isFinite() || pitch <= 0f) return
        audioPitch = pitch
        applyForCurrent()
    }

    /**
     * Live pitch drag: switches the processor to manual voice (no preset formant/EQ
     * bands) together with the new pitch. Video keeps its own voice settings.
     */
    fun onManualPitch(pitch: Float) {
        if (!pitch.isFinite() || pitch <= 0f) return
        if (!isVideo()) applyManualVoicePitch?.invoke(pitch)
        onAudioFxPitch(pitch)
    }

    private fun applyForCurrent() {
        val cur = player.playbackParameters
        transitionPlaybackParameters(
            isVideo = isVideo(),
            currentSpeed = cur.speed,
            currentPitch = cur.pitch,
            storedPitch = audioPitch
        )?.let { player.playbackParameters = it }
    }

    fun onItemTransition(isVideo: Boolean, declaredSpeed: Float? = null) {
        val mediaId = player.currentMediaItem?.mediaId
        val explicit = requestedSpeed?.takeIf { it.first == mediaId }?.second
        requestedSpeed = null
        val sameItem = mediaId != null && mediaId == lastItemId
        lastItemId = mediaId
        val sessionSpeed = if (isVideo) null else mediaId?.let { audioSpeeds[it] }
        val held = holdPreSpeed
        val speed = resolveItemTransitionSpeed(
            requestedForItem = explicit ?: sessionSpeed,
            declaredSpeed = declaredSpeed,
            // A new audio track never inherits the previous item's speed.
            currentSpeed = if (isVideo || sameItem) held ?: player.playbackParameters.speed else 1f
        )
        if (held != null) {
            // Keep the hold speed playing; releasing must restore the new item's speed.
            holdPreSpeed = speed
            writeIfChanged(paramsFor(isVideo, player.playbackParameters.speed, audioPitch))
        } else {
            writeIfChanged(paramsFor(isVideo, speed, audioPitch))
        }
    }

    fun onSpeedRequest(speed: Float) {
        if (!speed.isFinite() || speed <= 0f) return
        val clamped = speed.coerceIn(SPEED_MIN, SPEED_MAX)
        player.currentMediaItem?.mediaId?.let {
            requestedSpeed = it to clamped
            if (!isVideo()) audioSpeeds[it] = clamped
        }
        writeIfChanged(paramsFor(isVideo(), clamped, audioPitch))
    }

    /** Applies a persisted per-track speed unless the track changed or the user already chose one. */
    fun onSavedAudioSpeed(mediaId: String, speed: Float) {
        if (!speed.isFinite() || speed <= 0f) return
        if (player.currentMediaItem?.mediaId != mediaId || audioSpeeds.containsKey(mediaId)) return
        val clamped = speed.coerceIn(SPEED_MIN, SPEED_MAX)
        if (holdPreSpeed != null) holdPreSpeed = clamped
        else writeIfChanged(paramsFor(false, clamped, audioPitch))
    }

    fun onRestoredVideoSpeed(speed: Float, isVideo: Boolean) {
        if (!speed.isFinite() || speed <= 0f) return
        writeIfChanged(paramsFor(isVideo, speed, audioPitch))
    }

    private fun writeIfChanged(target: androidx.media3.common.PlaybackParameters) {
        val cur = player.playbackParameters
        if (abs(cur.speed - target.speed) > EPS || abs(cur.pitch - target.pitch) > EPS) {
            player.playbackParameters = target
        }
    }

    private companion object {
        const val EPS = 0.001f
        const val SPEED_MIN = 0.25f
        const val SPEED_MAX = 3f
    }
}
