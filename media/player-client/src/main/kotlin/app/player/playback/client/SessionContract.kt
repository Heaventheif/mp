package app.player.playback.client

object SessionContract {

    const val ACTION_SET_DELAY = "app.player.set_delay"
    const val EXTRA_DELAY_US = "us"
    const val ACTION_EQ_INFO = "app.player.eq_info"

    const val ACTION_SET_SPEED = "app.player.set_speed"
    const val EXTRA_SPEED = "speed"

    // Live in-flight DSP pitch update during slider drags; persistence stays
    // debounced through AudioFxRepository.postPitch (M4).
    const val ACTION_SET_PITCH = "app.player.set_pitch"
    const val EXTRA_PITCH = "pitch"

    const val ACTION_BEGIN_HOLD = "app.player.begin_hold"
    const val EXTRA_HOLD_SPEED = "hold_speed"

    const val ACTION_END_HOLD = "app.player.end_hold"

    const val EXTRA_HOLD_APPLY_PLAY_STATE = "hold_apply_play_state"

    const val EXTRA_HOLD_FORWARD = "hold_forward"
    const val EXTRA_HOLD_WAS_PLAYING = "hold_was_playing"

    const val ACTION_STOP_PLAYBACK = "app.player.stop_playback"
    const val EXTRA_EXPECTED_KEY = "expected_key"

    const val ACTION_REMAP_KEY = "app.player.remap_key"
    const val EXTRA_OLD_KEY = "old_key"
    const val EXTRA_NEW_KEY = "new_key"

    const val ACTION_REPLACE_CURRENT = "app.player.replace_current"
    const val EXTRA_REPLACE_ITEM = "replace_item"

    const val ACTION_PAUSE_IF_PLAYING = "app.player.pause_if_playing"
    const val ACTION_TOGGLE_PLAY_PAUSE = "app.player.toggle_play_pause"
    const val ACTION_SEEK_TO_NEXT = "app.player.seek_to_next"

    // User-requested retry of the native pitch/voice engine after a crash marker.
    const val ACTION_RETRY_NATIVE_PITCH = "app.player.retry_native_pitch"

    const val HINT_UI_CONTROLLER = "app.player.ui_controller"
}

enum class HoldRestoreStep { RESTORE_SPEED, RESTORE_PLAY_STATE, CLEAR_TRANSIENT }

fun holdRestoreSequence(): List<HoldRestoreStep> = listOf(
    HoldRestoreStep.RESTORE_SPEED,
    HoldRestoreStep.RESTORE_PLAY_STATE,
    HoldRestoreStep.CLEAR_TRANSIENT
)
