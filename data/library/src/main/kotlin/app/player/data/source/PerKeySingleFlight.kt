package app.player.data.source

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PerKeySingleFlight<K : Any> {

    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val entries = HashMap<K, Entry>()

    suspend fun <R> withKey(key: K, block: suspend () -> R): R {
        val entry = synchronized(entries) {
            entries.getOrPut(key) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(entries) {
                entry.users--
                if (entry.users == 0) entries.remove(key)
            }
        }
    }
}
