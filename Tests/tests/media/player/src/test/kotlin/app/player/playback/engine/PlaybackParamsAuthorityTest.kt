package app.player.playback.engine

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import app.player.playback.client.EXTRA_MEDIA_TYPE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §5 next-item speed behavior over a proxy Player: an automatic transition to
 * the next item RETAINS the active queue speed (saved per-item speeds are
 * restored only when a new queue is started via playItems/playSingle - the
 * established product behavior, documented here as a regression contract).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackParamsAuthorityTest {

    private fun videoItem(id: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setExtras(Bundle().apply { putInt(EXTRA_MEDIA_TYPE, 1) })
                    .build()
            )
            .build()

    private fun playerWith(item: MediaItem, speed: Float): Player =
        FakePlayer.create(
            mapOf(
                "currentMediaItem" to item,
                "playbackParameters" to PlaybackParameters(speed, 1f)
            )
        )

    private fun audioItem(id: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setExtras(Bundle().apply { putInt(EXTRA_MEDIA_TYPE, 0) })
                    .build()
            )
            .build()

    @Test
    fun `audio track does not inherit the previous speed`() {
        val player = playerWith(audioItem("a1"), speed = 1.5f)
        PlaybackParamsAuthority(player).onItemTransition(isVideo = false, declaredSpeed = null)
        assertEquals(1f, player.playbackParameters.speed)
    }

    @Test
    fun `saved audio speed applies only to its own track`() {
        val player = playerWith(audioItem("a2"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)
        authority.onSavedAudioSpeed("other", 2f)
        assertEquals(1f, player.playbackParameters.speed)
        authority.onSavedAudioSpeed("a2", 1.25f)
        assertEquals(1.25f, player.playbackParameters.speed)
    }

    @Test
    fun `next item transition retains the active queue speed`() {
        val player = playerWith(videoItem("k1"), speed = 1.5f)
        val authority = PlaybackParamsAuthority(player)

        // AUTO transition to the next item: no declared speed on the item.
        authority.onItemTransition(isVideo = true, declaredSpeed = null)

        assertEquals(1.5f, player.playbackParameters.speed)
    }

    @Test
    fun `declared item speed applies on transition when in range`() {
        val player = playerWith(videoItem("k2"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)

        authority.onItemTransition(isVideo = true, declaredSpeed = 1.25f)

        assertEquals(1.25f, player.playbackParameters.speed)
    }

    @Test
    fun `explicit speed request applies to the transition of that item`() {
        val player = playerWith(videoItem("k3"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)

        authority.onSpeedRequest(2f)
        // onSpeedRequest writes immediately...
        assertEquals(2f, player.playbackParameters.speed)
        // ...and survives the item transition (requestedSpeed is consumed by it).
        player.seekTo(0) // no-op on the proxy; keeps intent explicit
        authority.onItemTransition(isVideo = true, declaredSpeed = null)
        assertEquals(2f, player.playbackParameters.speed)
    }

    @Test
    fun `speed request is consumed by the transition and does not leak to later items`() {
        val player = playerWith(videoItem("k4"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)

        authority.onSpeedRequest(2f)
        authority.onItemTransition(isVideo = true, declaredSpeed = null)
        assertEquals(2f, player.playbackParameters.speed)

        // Second transition (next item): no explicit request anymore; the active
        // speed (2f) is retained rather than reverting to the old default.
        authority.onItemTransition(isVideo = true, declaredSpeed = null)
        assertEquals(2f, player.playbackParameters.speed)
    }

    @Test
    fun `item transition during a hold restores the new item speed on release`() {
        val player = playerWith(videoItem("k6"), speed = 1.5f)
        val authority = PlaybackParamsAuthority(player)

        assertTrue(authority.beginHold(3f))
        authority.onItemTransition(isVideo = true, declaredSpeed = 1.25f)
        assertEquals(3f, player.playbackParameters.speed)

        authority.restoreHoldSpeed()
        assertEquals(1.25f, player.playbackParameters.speed)
    }

    @Test
    fun `beginHold stores pre-hold speed and restoreHoldSpeed returns to it`() {
        val player = playerWith(videoItem("k5"), speed = 1.5f)
        val authority = PlaybackParamsAuthority(player)

        assertTrue(authority.beginHold(3f))
        assertEquals(3f, player.playbackParameters.speed)
        assertEquals(1.5f, authority.persistedSpeed())

        authority.restoreHoldSpeed()
        assertEquals(1.5f, player.playbackParameters.speed)
        authority.clearHoldTransient()
        assertEquals(false, authority.holdActive)
    }

    @Test
    fun `non-finite and non-positive speed requests are ignored`() {
        val player = playerWith(videoItem("k6"), speed = 1.25f)
        val authority = PlaybackParamsAuthority(player)

        authority.onSpeedRequest(Float.NaN)
        authority.onSpeedRequest(Float.POSITIVE_INFINITY)
        authority.onSpeedRequest(0f)
        authority.onSpeedRequest(-2f)

        assertEquals(1.25f, player.playbackParameters.speed)
    }

    @Test
    fun `non-finite and non-positive audio fx pitch is ignored`() {
        val player = playerWith(videoItem("k7"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)

        authority.onAudioFxPitch(Float.NaN)
        authority.onAudioFxPitch(Float.NEGATIVE_INFINITY)
        authority.onAudioFxPitch(0f)
        authority.onAudioFxPitch(-1f)

        assertEquals(1f, player.playbackParameters.pitch)
    }

    @Test
    fun `non-finite and non-positive restored speed is ignored`() {
        val player = playerWith(videoItem("k8"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)

        authority.onRestoredVideoSpeed(Float.NaN, isVideo = true)
        authority.onRestoredVideoSpeed(0f, isVideo = true)
        authority.onRestoredVideoSpeed(-1f, isVideo = true)
        assertEquals(1f, player.playbackParameters.speed)

        authority.onRestoredVideoSpeed(1.5f, isVideo = true)
        assertEquals(1.5f, player.playbackParameters.speed)
    }

    @Test
    fun `hold with invalid speed is rejected`() {
        val player = playerWith(videoItem("k9"), speed = 1f)
        val authority = PlaybackParamsAuthority(player)

        assertEquals(false, authority.beginHold(Float.NaN))
        assertEquals(false, authority.beginHold(0f))
        assertEquals(1f, player.playbackParameters.speed)
    }

    @Test
    fun `manual pitch clears voice parameters for audio only`() {
        val audioItem = MediaItem.Builder().setMediaId("a1").build()
        val player = FakePlayer.create(
            mapOf(
                "currentMediaItem" to audioItem,
                "playbackParameters" to PlaybackParameters(1f, 1f)
            )
        )
        var applied: Float? = null
        val authority = PlaybackParamsAuthority(
            player,
            isVideo = { false },
            applyManualVoicePitch = { applied = it }
        )

        authority.onManualPitch(1.25f)

        assertEquals(1.25f, applied)
        assertEquals(1.25f, player.playbackParameters.pitch)
    }

    @Test
    fun `manual pitch leaves video voice settings untouched`() {
        val player = playerWith(videoItem("v1"), speed = 1f)
        var applied: Float? = null
        val authority = PlaybackParamsAuthority(
            player,
            applyManualVoicePitch = { applied = it }
        )

        authority.onManualPitch(1.25f)

        // Video keeps its voice settings and its pitch stays at 1x.
        assertEquals(null, applied)
        assertEquals(1f, player.playbackParameters.pitch)
    }

    @Test
    fun `invalid manual pitch is ignored`() {
        val audioItem = MediaItem.Builder().setMediaId("a2").build()
        val player = FakePlayer.create(
            mapOf(
                "currentMediaItem" to audioItem,
                "playbackParameters" to PlaybackParameters(1f, 1f)
            )
        )
        var applied: Float? = null
        val authority = PlaybackParamsAuthority(
            player,
            isVideo = { false },
            applyManualVoicePitch = { applied = it }
        )

        authority.onManualPitch(Float.NaN)
        authority.onManualPitch(0f)
        authority.onManualPitch(-1f)

        assertEquals(null, applied)
        assertEquals(1f, player.playbackParameters.pitch)
    }
}
