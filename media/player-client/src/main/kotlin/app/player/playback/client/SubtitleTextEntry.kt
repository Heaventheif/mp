package app.player.playback.client

data class SubtitleTextEntry(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

internal fun app.player.media.subtitle.ExternalSubtitle.Entry.toTextEntry(): SubtitleTextEntry =
    SubtitleTextEntry(startMs = startMs, endMs = endMs, text = text)
