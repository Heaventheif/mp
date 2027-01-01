package app.player.playback.client

import app.player.core.suspendCatching
import android.content.Context
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ControllerConnector(
    context: Context,

    private val tokenFactory: (Context) -> SessionToken,
    private val onDisconnected: (MediaController) -> Unit = {},
    private val onStaleDisconnected: (MediaController) -> Unit = {}
) {

    private val appContext = context.applicationContext

    private val readyGate = ReadyGate<MediaController>()

    private val disconnectListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            handleDisconnected(controller)
        }
    }

    private val gate = ConnectGate(
        build = { buildWithRetries() },
        dispose = { c -> runCatching { c.release() } },
        onPublished = { c -> readyGate.publish(c) },
        onFailed = { t -> readyGate.fail(t) },
        onCleared = { readyGate.invalidate() },

        onAttemptStarted = { readyGate.beginAttempt() }
    )

    val controller: MediaController? get() = gate.value

    val connecting: Boolean get() = gate.isBusy

    private val _connectFailed = MutableStateFlow(false)
    val connectFailed: StateFlow<Boolean> = _connectFailed

    suspend fun connect(): MediaController = gate.connect()

    /** Surfaces the manual retry UI when automatic reconnection gives up. */
    fun markFailed() {
        _connectFailed.value = true
    }

    private suspend fun buildWithRetries(): MediaController {

        _connectFailed.value = false
        var failure: Throwable? = null
        var built: MediaController? = null

        for (attempt in 0 until 3) {
            try {
                val token = tokenFactory(appContext)
                built = buildController(token)
                break
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                failure = t
                if (attempt < 2) delay(500L shl attempt)
            }
        }
        val c = built
        if (c == null) {
            val err = failure ?: IllegalStateException("controller connection failed")

            _connectFailed.value = true
            throw err
        }

        return c
    }

    private suspend fun buildController(token: SessionToken): MediaController =
        suspendCancellableCoroutine { cont ->

            val hints = Bundle().apply { putBoolean(SessionContract.HINT_UI_CONTROLLER, true) }
            val future = MediaController.Builder(appContext, token)
                .setConnectionHints(hints)
                .setListener(disconnectListener)
                .buildAsync()
            future.addListener({
                val value = try {
                    future.get()
                } catch (t: Throwable) {
                    cont.resumeWithException(t)
                    return@addListener
                }
                cont.resume(value) { suspendCatching { value.release() } }
            }, DirectExecutor)
            cont.invokeOnCancellation { suspendCatching { future.cancel(false) } }
        }

    fun canRetry(): Boolean = controller == null && !connecting

    suspend fun awaitReadyOrNull(): MediaController? = readyGate.awaitReadyOrNull()


    fun release(listener: androidx.media3.common.Player.Listener) {

        gate.clear()?.run {
            removeListener(listener)
            release()
        }

    }

    private fun handleDisconnected(c: MediaController) {
        if (!gate.clearIfCurrent(c)) {
            // Stale callback: a newer controller (or none) is current; never touch it.
            runCatching { c.release() }
            onStaleDisconnected(c)
            return
        }
        runCatching { c.release() }
        onDisconnected(c)
    }
}
