package app.player.playback.client

import app.player.core.suspendCatching
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import app.player.playback.client.SessionContract
import app.player.playback.client.await

object SessionCommands {

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun replaceCurrent(c: MediaController, item: MediaItem, expectedKey: String) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_REPLACE_CURRENT, Bundle.EMPTY),
                Bundle().apply {
                    putBundle(SessionContract.EXTRA_REPLACE_ITEM, item.toBundleIncludeLocalConfiguration())
                    putString(SessionContract.EXTRA_EXPECTED_KEY, expectedKey)
                }
            ).await()
        }
    }

    suspend fun remapKey(c: MediaController, oldKey: String, newKey: String) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_REMAP_KEY, Bundle.EMPTY),
                Bundle().apply {
                    putString(SessionContract.EXTRA_OLD_KEY, oldKey)
                    putString(SessionContract.EXTRA_NEW_KEY, newKey)
                }
            ).await()
        }
    }

    suspend fun stopPlayback(c: MediaController, expectedKey: String?) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_STOP_PLAYBACK, Bundle.EMPTY),
                Bundle().apply { if (expectedKey != null) putString(SessionContract.EXTRA_EXPECTED_KEY, expectedKey) }
            ).await()
        }
    }

    suspend fun setDelay(c: MediaController, us: Long) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_SET_DELAY, Bundle.EMPTY),
                Bundle().apply { putLong(SessionContract.EXTRA_DELAY_US, us) }
            ).await()
        }
    }

    suspend fun equalizerInfo(c: MediaController): Bundle? {
        return suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_EQ_INFO, Bundle.EMPTY),
                Bundle.EMPTY
            ).await().extras
        }.getOrNull()
    }

    suspend fun setSpeed(c: MediaController, speed: Float) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_SET_SPEED, Bundle.EMPTY),
                Bundle().apply { putFloat(SessionContract.EXTRA_SPEED, speed) }
            ).await()
        }
    }

    suspend fun setPitch(c: MediaController, pitch: Float) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_SET_PITCH, Bundle.EMPTY),
                Bundle().apply { putFloat(SessionContract.EXTRA_PITCH, pitch) }
            ).await()
        }
    }

    suspend fun beginHold(c: MediaController, speed: Float) {
        suspendCatching {
            c.sendCustomCommand(
                SessionCommand(SessionContract.ACTION_BEGIN_HOLD, Bundle.EMPTY),
                Bundle().apply { putFloat(SessionContract.EXTRA_HOLD_SPEED, speed) }
            ).await()
        }
    }

    private fun sendEndHold(
        c: MediaController,
        applyPlayState: Boolean,
        forward: Boolean,
        wasPlaying: Boolean
    ) = c.sendCustomCommand(
        SessionCommand(SessionContract.ACTION_END_HOLD, Bundle.EMPTY),
        Bundle().apply {
            putBoolean(SessionContract.EXTRA_HOLD_APPLY_PLAY_STATE, applyPlayState)
            putBoolean(SessionContract.EXTRA_HOLD_FORWARD, forward)
            putBoolean(SessionContract.EXTRA_HOLD_WAS_PLAYING, wasPlaying)
        }
    )

    suspend fun endHold(
        c: MediaController,
        applyPlayState: Boolean,
        forward: Boolean = false,
        wasPlaying: Boolean = false
    ) {
        suspendCatching { sendEndHold(c, applyPlayState, forward, wasPlaying).await() }
    }

    fun endHoldNow(
        c: MediaController,
        applyPlayState: Boolean,
        forward: Boolean,
        wasPlaying: Boolean
    ) {
        suspendCatching { sendEndHold(c, applyPlayState, forward, wasPlaying) }
    }
}
