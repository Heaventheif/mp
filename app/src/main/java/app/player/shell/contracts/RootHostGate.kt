package app.player.shell.contracts

import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.flow.Flow

interface RootHostGate {

    fun newPlayerConnection(context: android.content.Context): PlayerConnection

    fun bindPlayerConnection(connection: PlayerConnection)
    fun unbindPlayerConnection(connection: PlayerConnection)
    val activePlayerConnection: PlayerConnection?

    val videoBackgroundAudio: Flow<Boolean>

    suspend fun setLastSection(section: String)

    val startupSection: Flow<String>

    val language: Flow<String?>
}
