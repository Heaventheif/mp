package app.player.playback.engine

internal class SaveQueue(private val capacity: Int = 32) {

    sealed interface Task {
        val key: String

        val coalescable: Boolean
    }

    data class Save(override val key: String, val positionMs: Long, val speed: Float) : Task {
        override val coalescable get() = true
    }

    data class BumpPlayCount(override val key: String) : Task {
        override val coalescable get() = false
    }

    data class ResolveDuration(override val key: String, val durationMs: Long) : Task {
        override val coalescable get() = true
    }

    data class DeleteKey(override val key: String) : Task {
        override val coalescable get() = false
    }

    private val lock = Any()
    private val tasks = ArrayDeque<Task>()

    val size: Int get() = synchronized(lock) { tasks.size }

    fun offer(task: Task): Boolean = synchronized(lock) {

        if (task.coalescable) {
            val idx = tasks.indexOfFirst { it.key == task.key && it::class == task::class }
            if (idx >= 0) {
                tasks[idx] = task
                return true
            }
        }
        if (tasks.size < capacity) {
            tasks.addLast(task)
            return true
        }
        if (task.coalescable) return false

        // DeleteKey/BumpPlayCount must not be dropped silently: evict a coalescable
        // task first, and allow a bounded overflow when none is available.
        val oldest = tasks.indexOfFirst { it.coalescable }
        if (oldest >= 0) {
            tasks.removeAt(oldest)
            tasks.addLast(task)
            return true
        }
        if (tasks.size < capacity * 4) {
            tasks.addLast(task)
            return true
        }
        false
    }

    fun poll(): Task? = synchronized(lock) { if (tasks.isEmpty()) null else tasks.removeFirst() }
}
