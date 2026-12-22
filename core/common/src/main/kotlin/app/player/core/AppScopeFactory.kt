package app.player.core

import app.player.core.log.AppLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

object AppScopeFactory {

    private const val DEFAULT_TAG = "AppScope"

    fun loggingScope(
        dispatcher: CoroutineDispatcher,
        log: AppLogger,
        tag: String = DEFAULT_TAG
    ): CoroutineScope = CoroutineScope(
        SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, throwable ->
            log.warn(tag, "unhandled background failure", throwable)
        }
    )

    fun defaultAppScope(log: AppLogger): CoroutineScope =
        loggingScope(Dispatchers.Default, log)

    fun ioWriteScope(log: AppLogger): CoroutineScope =
        loggingScope(Dispatchers.IO, log, tag = "AppIoScope")

    fun scanScope(appScope: CoroutineScope, log: AppLogger): CoroutineScope =
        CoroutineScope(
            SupervisorJob(appScope.coroutineContext[Job]) + Dispatchers.IO +
                CoroutineExceptionHandler { _, throwable ->
                    log.warn("ScanScope", "unhandled scan failure", throwable)
                }
        )
}
