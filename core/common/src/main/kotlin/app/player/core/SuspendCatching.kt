package app.player.core

import kotlinx.coroutines.CancellationException

inline fun <T> suspendCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
