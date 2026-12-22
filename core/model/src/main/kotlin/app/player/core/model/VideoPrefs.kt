package app.player.core.model

data class VideoPrefs(

    @Deprecated("Global offset since 1.5.x — see SubtitleSettingsRepository.globalSubDelayUs")
    val delayUs: Long = 0L,

    val subBottom: Float? = null,

    val rotate: Int = 1,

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
