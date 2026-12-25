package app.player.service

import app.player.core.android.TranscodeState
import app.player.core.suspendCatching
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import app.player.playback.engine.PlaybackServiceHost
import app.player.media.player.R
import app.player.playback.engine.transcode.TranscodeCoordinator
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@UnstableApi
class TranscodeForegroundService : Service() {

    companion object {
        const val ACTION_START = "app.player.transcode.START"
        const val ACTION_CANCEL = "app.player.transcode.CANCEL"
        const val EXTRA_SOURCE_URI = "app.player.transcode.SOURCE_URI"
        const val EXTRA_DISPLAY_NAME = "app.player.transcode.DISPLAY_NAME"
        const val EXTRA_ATTEMPT_ID = "app.player.transcode.ATTEMPT_ID"
        private const val NOTIFICATION_ID = 47_11
        private const val CHANNEL_ID = "transcoding"

        private const val PROGRESS_POLL_MS = 1000L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var repo: TranscodeCoordinator

    private lateinit var appLogger: app.player.core.log.AppLogger
    private lateinit var notificationManager: NotificationManager

    private var transformer: Transformer? = null
    private var progressJob: Job? = null
    private var activeOutput: File? = null
    private var activeSourceUri: Uri? = null
    private var activeDisplayName: String = ""
    private var activeAttemptId: Long = 0L
    private var lastNotifiedProgress = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val deps = (application as PlaybackServiceHost).playbackServiceDeps
        repo = deps.transcodeRepository
        appLogger = deps.appLogger
        notificationManager = getSystemService(NotificationManager::class.java)
        createChannel()

    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {

                val sourceUri = IntentCompat.getParcelableExtra(
                    intent, EXTRA_SOURCE_URI, Uri::class.java
                )
                val displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty()
                val attemptId = intent.getLongExtra(EXTRA_ATTEMPT_ID, 0L)

                val started = startForegroundWithType(
                    buildNotification(0, displayName)
                )
                if (!started) {
                    sourceUri?.takeIf { attemptId > 0L }?.let {
                        updateState(attemptId, TranscodeState.Failed(it, "fgs_not_allowed"))
                    }
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }

                if (sourceUri == null || attemptId <= 0L) {
                    // Missing identity must not run an untagged transcode, and
                    // must not cancel or stop a valid one that is already running.
                    if (transformer == null) {
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelfResult(startId)
                    }
                    return START_NOT_STICKY
                }

                cancelActiveJob()
                runTranscode(sourceUri, displayName, attemptId)
            }

            ACTION_CANCEL -> {
                // The cancel notification can outlive the service process: tapping
                // it starts the service with startForegroundService (PendingIntent
                // .getForegroundService), so the service must either enter the
                // foreground promptly or stop before the FGS timeout. Attempt the
                // promotion, use its result instead of assuming success, and always
                // stop promptly so no ForegroundServiceDidNotStartInTimeException
                // can be raised by a stale cancel while the process was dead.
                val promoted = startForegroundWithType(buildNotification(0, activeDisplayName))
                cancelActiveJob()
                if (promoted) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                }
                stopSelf()
            }

            else -> {
                val promoted = startForegroundWithType(buildNotification(0, activeDisplayName))
                if (promoted) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun runTranscode(sourceUri: Uri, displayName: String, attemptId: Long) {
        activeSourceUri = sourceUri
        activeDisplayName = displayName
        activeAttemptId = attemptId
        lastNotifiedProgress = -1
        if (app.player.domain.usecase.ResolveExternalPlayUseCase.isRemoteScheme(sourceUri.scheme)) {
            appLogger.warn("Transcode", "remote transcode source blocked")
            updateState(attemptId, TranscodeState.Failed(sourceUri, "remote_blocked"))
            stopAfterFinish()
            return
        }
        val output = try {
            repo.newOutputFile()
        } catch (e: Exception) {
            appLogger.warn("Transcode", "failed to allocate transcode output file", e)
            updateState(attemptId, TranscodeState.Failed(sourceUri, "output_alloc_failed"))
            stopAfterFinish()
            return
        }
        activeOutput = output
        updateState(attemptId, TranscodeState.Running(sourceUri, 0))

        var self: Transformer? = null

        val listener = object : Transformer.Listener {

            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                val t = self ?: return
                if (transformer !== t) return
                transformer = null
                repo.finishWrite(output)
                if (activeOutput === output) activeOutput = null
                updateState(attemptId, TranscodeState.Success(sourceUri, Uri.fromFile(output)))
                stopAfterFinish()
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exception: ExportException
            ) {
                val t = self ?: return
                if (transformer !== t) return
                transformer = null
                repo.finishWrite(output)
                suspendCatching { output.delete() }
                if (activeOutput === output) activeOutput = null
                appLogger.warn("Transcode", "transcode failed: ${exception.errorCodeName}", exception)
                updateState(attemptId, TranscodeState.Failed(sourceUri, exception.errorCodeName))
                stopAfterFinish()
            }
        }

        val decoderFactory = DefaultDecoderFactory.Builder(this)
            .setEnableDecoderFallback(true)
            .build()

        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(sourceUri)).build()

        val t = Transformer.Builder(this)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)

            .setAssetLoaderFactory(
                DefaultAssetLoaderFactory(
                    this, decoderFactory, Clock.DEFAULT,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        android.media.metrics.LogSessionId.LOG_SESSION_ID_NONE
                    } else {
                        null
                    }
                )
            )
            .addListener(listener)
            .build()
        transformer = t

        self = t

        try {
            t.start(editedItem, output.absolutePath)
        } catch (e: Exception) {
            appLogger.warn("Transcode", "transcode start failed", e)
            if (transformer === t) transformer = null
            repo.finishWrite(output)
            suspendCatching { output.delete() }
            activeOutput = null
            updateState(attemptId, TranscodeState.Failed(sourceUri, "start_failed"))
            stopAfterFinish()
            return
        }

        progressJob = serviceScope.launch {
            val holder = ProgressHolder()
            while (isActive && transformer === t) {
                delay(PROGRESS_POLL_MS)
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE &&
                    holder.progress != lastNotifiedProgress
                ) {
                    lastNotifiedProgress = holder.progress
                    updateState(attemptId, TranscodeState.Running(sourceUri, holder.progress))
                    notificationManager.notify(
                        NOTIFICATION_ID, buildNotification(holder.progress, displayName)
                    )
                }
            }
        }
    }

    private fun updateState(attemptId: Long, state: TranscodeState) {
        repo.updateStateForAttempt(attemptId, state)
    }

    private fun cancelActiveJob(failureReason: String? = "cancelled") {
        progressJob?.cancel()
        progressJob = null
        val t = transformer
        transformer = null
        t?.let { transformerToCancel ->
            suspendCatching { transformerToCancel.cancel() }
                .onFailure { appLogger.warn("Transcode", "transformer cancel failed", it) }
        }
        activeOutput?.let { file ->
            repo.finishWrite(file)
            suspendCatching { file.delete() }
                .onFailure { appLogger.warn("Transcode", "output delete failed", it) }
        }
        activeOutput = null
        val uri = activeSourceUri
        val attemptId = activeAttemptId
        activeSourceUri = null
        activeAttemptId = 0L
        if (failureReason != null && uri != null) {
            val st = repo.state.value
            if (st is TranscodeState.Running && st.sourceUri == uri) {
                updateState(attemptId, TranscodeState.Failed(uri, failureReason))
            }
            // A user-initiated cancel must not leave the source marked as
            // attempted, so the file can be retried later in the same session.
            if (failureReason == "cancelled") repo.clearAttempt(uri)
        }
    }

    private fun stopAfterFinish() {
        progressJob?.cancel()
        progressJob = null
        activeSourceUri = null
        activeAttemptId = 0L
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        onTranscodeTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        onTranscodeTimeout()
    }

    private fun onTranscodeTimeout() {
        appLogger.warn("Transcode", "transcode service timed out")
        cancelActiveJob(failureReason = "timeout")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelActiveJob()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithType(notification: Notification): Boolean =
        try {
            startForegroundUnsafe(notification)
            true
        } catch (e: RuntimeException) {

            appLogger.warn("Transcode", "startForeground rejected", e)
            false
        }

    private fun startForegroundUnsafe(notification: Notification) {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,

                // Media processing alone on API 35+: DATA_SYNC adds quota/policy limits.
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            )
        } else {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.transcode_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.transcode_channel_desc)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(progress: Int, displayName: String): Notification {

        val cancelIntent = PendingIntent.getForegroundService(
            this,
            1,
            Intent(this, TranscodeForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val contentIntent = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transcode)
            .setContentTitle(getString(R.string.transcode_notification_title))
            .setContentText(displayName.ifEmpty { activeDisplayName })
            .setProgress(100, progress.coerceIn(0, 100), progress <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.cancel), cancelIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
