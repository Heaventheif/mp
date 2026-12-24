package app.player.playback.client

import android.content.Context
import android.net.Uri
import app.player.core.log.AppLogger
import app.player.core.suspendCatching
import app.player.domain.DurableSubtitleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Consumes external-subtitle choices on an app-scoped [scope] so the durable
 * copy/delete and the coordinator write survive [PlayerConnection.release]
 * (activity recreation). The producer channel is closed on release; buffered
 * choices are drained before the collector completes.
 */
internal class ExternalSubtitleChoicePersister(
    private val appContext: Context,
    private val durableSubs: DurableSubtitleRepository,
    private val keyResolver: (String) -> String,
    private val durableResultSink: (suspend (key: String, uri: String?) -> Unit)?,
    private val log: AppLogger,
    private val scope: CoroutineScope
) {
    fun consumeFrom(
        producer: Flow<Pair<String, Uri?>>,
        onEvent: (key: String, uri: String?) -> Unit
    ) {
        scope.launch {
            producer.collect { (k, uri) ->
                val (resolvedKey, result) = withContext(NonCancellable) {
                    if (uri == null) {
                        val key = keyResolver(k)
                        durableSubs.releaseFor(key)
                        key to null
                    } else {
                        persistExternalSubtitleChoiceResolved(
                            appContext, durableSubs, k, uri, log, keyResolver
                        )
                    }
                }

                onEvent(resolvedKey, result)
                // Screen-independent persistence of the choice (RISK-6 / D-23).
                durableResultSink?.let { sink ->
                    suspendCatching { withContext(NonCancellable) { sink(resolvedKey, result) } }
                        .onFailure { log.warn(TAG, "durable subtitle choice persistence failed", it) }
                }
            }
        }
    }

    private companion object {
        const val TAG = "PlaybackDiag"
    }
}
