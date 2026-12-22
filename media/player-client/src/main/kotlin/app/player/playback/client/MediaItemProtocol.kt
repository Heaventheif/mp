package app.player.playback.client

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.player.core.model.MediaType
import app.player.core.model.UiMedia

const val EXTRA_MEDIA_TYPE = "app.player.media_type"

const val EXTRA_INITIAL_SPEED = "app.player.initial_speed"

const val EXTRA_SUBTITLE_DELAY_US = "app.player.initial_subtitle_delay_us"

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun MediaItem.withInitialSpeed(speed: Float): MediaItem {
    if (speed <= 0f) return this
    val extras = Bundle(mediaMetadata.extras ?: Bundle())
    extras.putFloat(EXTRA_INITIAL_SPEED, speed)
    return buildUpon()
        .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
        .build()
}

fun MediaItem.declaredInitialSpeed(): Float? =
    mediaMetadata.extras?.getFloat(EXTRA_INITIAL_SPEED, 0f)?.takeIf { it > 0f }

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun MediaItem.withInitialSubtitleDelay(delayUs: Long): MediaItem {
    val extras = Bundle(mediaMetadata.extras ?: Bundle())
    extras.putLong(EXTRA_SUBTITLE_DELAY_US, delayUs)
    return buildUpon()
        .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
        .build()
}

fun MediaItem.declaredSubtitleDelayUs(): Long? {
    val extras = mediaMetadata.extras ?: return null
    return if (extras.containsKey(EXTRA_SUBTITLE_DELAY_US)) {
        extras.getLong(EXTRA_SUBTITLE_DELAY_US)
    } else null
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun UiMedia.toMediaItem(uriFactory: (String) -> Uri = Uri::parse): MediaItem {
    val builder = MediaItem.Builder()
        .setMediaId(key)
        .setUri(uriFactory(uri))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(displayName)
                .setArtist(artist)
                .setMediaType(
                    if (type == MediaType.VIDEO) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC
                )
                .setExtras(Bundle().apply { putInt(EXTRA_MEDIA_TYPE, type.code) })
                .build()
        )
    mime?.takeIf { it.isNotBlank() }?.let { builder.setMimeType(it) }
    return builder.build()
}
