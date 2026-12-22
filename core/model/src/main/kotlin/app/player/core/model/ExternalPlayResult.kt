package app.player.core.model

sealed interface ExternalPlayResult {

    data class Playable(val type: MediaType) : ExternalPlayResult

    data object Unknown : ExternalPlayResult

    data object RemoteBlocked : ExternalPlayResult

    data object NoAccess : ExternalPlayResult
}
