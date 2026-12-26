package app.player.core.model

data class VideoPrefs(

    @Deprecated("Global offset since 1.5.x — see SubtitleSettingsRepository.globalSubDelayUs")
    val delayUs: Long = 0L,

    val subBottom: Float? = null,

    // M12: 0 = AUTO (sensor/smart orientation) so a 16:9 movie opens in
    // landscape instead of being forced upright in portrait.
    val rotate: Int = 0,

    val aspect: Int = 3,

    val brightness: Float = -1f,

    val subEnabled: Boolean? = null,

    val subDelayUs: Long? = null,

    // subSize/subColor: subtitle style is global now; kept only so the Room schema and
    // legacy import stay unchanged.
    val subSize: Float? = null,

    val subColor: Int? = null,

    val extSubUri: String? = null,

    val subTrack: String? = null,

    val modifiedAt: Long = 0L
)
