package app.player.core.model

enum class SubtitleError {
    NotConfigured,
    Unauthorized,
    RateLimited,
    QuotaExhausted,
    Network,

    TooLarge,
    Server
}
