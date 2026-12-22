package app.player.core.android

import android.net.Uri

sealed interface TranscodeState {

    data object Idle : TranscodeState

    data class Running(val sourceUri: Uri, val progress: Int) : TranscodeState

    data class Success(val sourceUri: Uri, val resultUri: Uri) : TranscodeState

    data class Failed(val sourceUri: Uri, val reason: String) : TranscodeState
}
