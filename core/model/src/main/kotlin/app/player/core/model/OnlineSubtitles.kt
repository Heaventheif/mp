package app.player.core.model

data class OnlineSubtitle(
    val id: String,
    val source: String,
    val lang: String,
    val release: String,
    val match: Int,
    val rating: Double?,
    val downloads: Long?,
    val format: String,
    val hearingImpaired: Boolean,

    val hashMatch: Boolean = false,

    val fps: Double? = null
)

data class SearchResponse(
    val title: String,
    val tier: Int,
    val cached: Boolean,
    val results: List<OnlineSubtitle>,

    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null
)

data class DownloadedSubtitle(val bytes: ByteArray, val format: String, val lang: String)
