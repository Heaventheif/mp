package io.ffmedia3.common

import androidx.media3.common.util.UnstableApi

// The codes of libavutil/error.h that the Kotlin side compares native results with. They are
// declared once here: a literal copied into each module is a literal that can be mistyped.

/** End of file (the native layer usually answers 0 for it instead). */
@UnstableApi
const val AVERROR_EOF: Int = -541478725

/** Resource temporarily unavailable: the decoder has room for neither input nor output yet. */
@UnstableApi
const val AVERROR_EAGAIN: Int = -11

/** Invalid data found when processing input. */
@UnstableApi
const val AVERROR_INVALIDDATA: Int = -1094995529

/** Not enough memory. */
@UnstableApi
const val AVERROR_ENOMEM: Int = -12
