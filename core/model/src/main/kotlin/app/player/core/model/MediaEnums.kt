package app.player.core.model

enum class MediaType(val code: Int) {
    AUDIO(0),
    VIDEO(1);

    val isVideo: Boolean get() = this == VIDEO

    companion object {

        fun fromCode(code: Int): MediaType =
            entries.firstOrNull { it.code == code } ?: AUDIO

        fun fromCodeOrNull(code: Int): MediaType? =
            entries.firstOrNull { it.code == code }
    }
}

enum class MediaSource(val code: Int) {
    MEDIA_STORE(0),
    SAF(1);

    companion object {
        fun fromCode(code: Int): MediaSource =
            entries.firstOrNull { it.code == code } ?: MEDIA_STORE
    }
}

enum class RepeatMode(val code: Int) {
    OFF(0),
    ONE(1),
    ALL(2);

    companion object {

        fun fromCode(code: Int): RepeatMode =
            entries.firstOrNull { it.code == code } ?: OFF
    }
}
