package app.player.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "media",
    indices = [

        Index("type", "available", "dateModifiedSec"),
        Index("type", "available", "sizeBytes"),
        Index("type", "available", "durationMs"),
        Index("type", "available", "folderPath"),
        Index("dupKey"),
        Index("type", "available", "sortKey"),
        Index("source", "volume")
    ]
)
data class MediaEntity(
    @PrimaryKey val key: String,
    val type: Int,
    val uri: String,
    val displayName: String,
    val artist: String? = null,
    val sortKey: String,
    val searchKey: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val mime: String? = null,
    val volume: String,
    val source: Int,

    @ColumnInfo(defaultValue = "")
    val folderPath: String = "",
    val contentHash: String? = null,
    val dupKey: String? = null,
    val available: Boolean = true,
    @ColumnInfo(defaultValue = "0")
    val missingAt: Long = 0L
) {
    companion object {

        const val DURATION_PROBE_FAILED: Long = -1L
    }
}

@Entity(tableName = "playback_state", indices = [Index("lastPlayedAt")])
data class PlaybackStateEntity(
    @PrimaryKey val mediaKey: String,
    val positionMs: Long,
    val speed: Float,
    val lastPlayedAt: Long,
    val playCount: Int
)

@Entity(tableName = "video_prefs")
data class VideoPrefsEntity(
    @PrimaryKey val mediaKey: String,
    val delayUs: Long = 0L,
    val subBottom: Float? = null,
    // AUTO by default; matches the model/VM default (schema 10 has no column
    // default, so no migration is needed).
    val rotate: Int = 0,
    val aspect: Int = 3,
    val brightness: Float = -1f,
    val subEnabled: Boolean? = null,
    val subDelayUs: Long? = null,
    val subSize: Float? = null,
    val subColor: Int? = null,
    val extSubUri: String? = null,
    val subTrack: String? = null,
    val modifiedAt: Long = 0L
)
