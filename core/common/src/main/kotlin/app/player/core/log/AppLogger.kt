package app.player.core.log

interface AppLogger {
    fun warn(tag: String, message: String, error: Throwable? = null)
    fun debug(tag: String, message: String, error: Throwable? = null)
}

inline fun <T> tryOrLog(log: AppLogger, tag: String, block: () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    log.warn(tag, "tryOrLog", e)
    null
}
