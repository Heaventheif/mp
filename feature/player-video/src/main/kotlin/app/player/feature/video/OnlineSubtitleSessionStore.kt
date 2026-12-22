package app.player.feature.video

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class OnlineSubtitleSessionStore {

    private val controllers = LinkedHashMap<String, OnlineSubtitleController>()

    val size: Int get() = synchronized(this) { controllers.size }

    fun acquire(
        videoKey: String,
        create: (scope: CoroutineScope) -> OnlineSubtitleController
    ): OnlineSubtitleController = synchronized(this) {
        controllers.getOrPut(videoKey) {
            create(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        }
    }

    fun release(videoKey: String) {
        val removed: OnlineSubtitleController?
        synchronized(this) {
            removed = controllers.remove(videoKey)
        }
        removed?.close()
    }

    fun releaseOthers(keeping: String?) {
        val removed: List<OnlineSubtitleController>
        synchronized(this) {
            val iter = controllers.entries.iterator()
            removed = buildList {
                while (iter.hasNext()) {
                    val e = iter.next()
                    if (e.key != keeping) {
                        add(e.value)
                        iter.remove()
                    }
                }
            }
        }
        removed.forEach { it.close() }
    }

    fun clear() {
        val removed: List<OnlineSubtitleController>
        synchronized(this) {
            removed = controllers.values.toList()
            controllers.clear()
        }
        removed.forEach { it.close() }
    }
}
