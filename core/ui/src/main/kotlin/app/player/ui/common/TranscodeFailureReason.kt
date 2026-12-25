package app.player.ui.common

import androidx.annotation.StringRes
import app.player.core.ui.R

enum class TranscodeFailureReason(@StringRes val messageRes: Int) {
    NO_SPACE(R.string.transcode_no_space),
    TIMEOUT(R.string.transcode_reason_timeout),
    TOO_LONG(R.string.transcode_reason_too_long),
    DURATION_UNKNOWN(R.string.transcode_reason_duration_unknown),
    AUDIO_DECODER_UNSUPPORTED(R.string.transcode_reason_audio_decoder_unsupported),
    FGS_NOT_ALLOWED(R.string.transcode_reason_fgs_not_allowed),
    CANCELLED(R.string.transcode_cancelled),
    IO(R.string.transcode_reason_io),
    DECODE(R.string.transcode_reason_decode),
    ENCODE(R.string.transcode_reason_encode),
    PROCESSING(R.string.transcode_reason_processing),
    WRITE(R.string.transcode_reason_write),
    GENERIC(R.string.transcode_failed);

    companion object {

        fun of(reason: String?): TranscodeFailureReason {
            if (reason.isNullOrBlank()) return GENERIC
            return when {
                reason == "no_space" -> NO_SPACE
                reason == "timeout" -> TIMEOUT
                reason == "too_long" -> TOO_LONG
                reason == "duration_unknown" -> DURATION_UNKNOWN
                reason == "audio_decoder_unsupported" -> AUDIO_DECODER_UNSUPPORTED
                reason == "fgs_not_allowed" || reason == "fgs_start_failed" -> FGS_NOT_ALLOWED
                reason == "cancelled" -> CANCELLED
                reason.startsWith("ERROR_CODE_IO") -> IO
                reason.startsWith("ERROR_CODE_DECOD") -> DECODE
                reason.startsWith("ERROR_CODE_ENCOD") -> ENCODE
                reason.startsWith("ERROR_CODE_VIDEO_FRAME_PROCESSING") ||
                        reason.startsWith("ERROR_CODE_AUDIO_PROCESSING") ||
                        reason.startsWith("ERROR_CODE_INVALID_OUTPUT_AUDIO_TRACK_TYPE") -> PROCESSING
                reason.startsWith("ERROR_CODE_MUXING") ||
                        reason.startsWith("ERROR_CODE_OUTPUT_FILE_IO_ERROR") -> WRITE
                else -> GENERIC
            }
        }
    }
}
