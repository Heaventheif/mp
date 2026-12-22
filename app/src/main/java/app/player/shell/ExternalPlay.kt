package app.player.shell

import android.net.Uri
import app.player.core.model.ExternalPlayResult

data class ExternalPlay(
    val uri: Uri,
    val name: String,
    val result: ExternalPlayResult,

    val nonce: Long = System.nanoTime()
)
