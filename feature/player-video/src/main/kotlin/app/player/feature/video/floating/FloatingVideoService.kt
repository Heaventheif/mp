package app.player.feature.video.floating

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import app.player.core.model.SubtitleStyle
import app.player.core.suspendCatching
import app.player.feature.player_video.R
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Implemented by the Application so the service can reach app-scoped objects. */
interface FloatingVideoHost {
    val floatingState: FloatingVideoState
    val floatingSubtitleStyle: Flow<SubtitleStyle>
    val floatingBackgroundAudio: Flow<Boolean>
    val floatingSeekStepSeconds: Flow<Int>
    fun acquireFloatingConnection(): PlayerConnection
    fun releaseFloatingConnection()
}

class FloatingVideoService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val host get() = application as FloatingVideoHost

    private var conn: PlayerConnection? = null
    private var window: FloatingVideoWindowManager? = null
    private var view: FloatingVideoOverlayView? = null
    private var controller: FloatingVideoController? = null
    private var backgroundAudio = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!backgroundAudio) conn?.pause()
        }
    }

    private val gestures = object : FloatingGestureListener {
        override fun onDragStart() { window?.beginGesture() }
        override fun onDrag(dx: Int, dy: Int) { window?.drag(dx, dy) }
        override fun onResize(dx: Int, dy: Int) { window?.resize(dx, dy) }
        override fun onGestureEnd(resized: Boolean) { if (!resized) window?.snap() }
        override fun onDoubleTap() = openPlayer()
        override fun onLongPress() = close()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Also here: a stop that arrives before onStartCommand must not crash a foreground start.
        startInForeground()
        ContextCompat.registerReceiver(
            this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        scope.launch { host.floatingBackgroundAudio.collect { backgroundAudio = it } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must run first: the service was started with startForegroundService.
        startInForeground()
        when {
            intent?.action == ACTION_CLOSE -> close()
            !Settings.canDrawOverlays(this) || !host.floatingState.active.value -> stopSelf()
            view == null -> open()
        }
        return START_NOT_STICKY
    }

    private fun open() {
        val connection = host.acquireFloatingConnection().also { conn = it }
        val windowManager = FloatingVideoWindowManager(this).also { window = it }
        val overlay = FloatingVideoOverlayView(windowManager.context, gestures) {
            when (it) {
                FloatingButton.EXPAND -> openPlayer()
                FloatingButton.CLOSE -> close()
                else -> controller?.onButton(it)
            }
        }
        val mode = host.floatingState.aspectMode
        overlay.setAspectMode(mode)
        view = overlay
        overlay.setSubtitleBottom(host.floatingState.subtitleBottom)
        val aspect = FloatingGeometry.windowAspect(
            mode, connection.videoSize.value?.aspectRatio ?: (16f / 9f), host.floatingState.screenRatio
        )
        if (!windowManager.show(overlay, aspect)) {
            toast(R.string.floating_permission_needed)
            // The activity is already in the back: honour the background-audio setting.
            close()
            return
        }
        controller = FloatingVideoController(
            connection, overlay, windowManager, scope, mode, host.floatingState.screenRatio
        ).also {
            it.start(host.floatingSubtitleStyle, host.floatingSeekStepSeconds) { stopSelf() }
        }
        overlay.showControls()
        if (!connection.isConnected.value) scope.launch { suspendCatching { connection.connect() } }
    }

    /** Closes the window without stopping the session; honours the background-audio setting. */
    private fun close() {
        scope.launch {
            val keepPlaying = suspendCatching { host.floatingBackgroundAudio.first() }.getOrDefault(false)
            if (!keepPlaying) conn?.pause()
            stopSelf()
        }
    }

    private fun openPlayer() {
        host.floatingState.requestReturn()
        returnIntent()?.let { startActivity(it) }
    }

    private fun returnIntent(): Intent? =
        packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.floating_video), NotificationManager.IMPORTANCE_LOW)
        )
        val closeIntent = PendingIntent.getService(
            this, 1, Intent(this, FloatingVideoService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.floating_video))
            .setContentText(getString(R.string.floating_hint))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.floating_close), closeIntent).build())
        returnIntent()?.let {
            builder.setContentIntent(PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE))
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(ID, builder.build())
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Posted so the window context has the new metrics.
        view?.post { window?.onConfigurationChanged() }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(screenOff)
        controller?.stop()
        view?.dispose()
        window?.remove()
        controller = null
        view = null
        window = null
        host.floatingState.closed()
        if (conn != null) host.releaseFloatingConnection()
        conn = null
        super.onDestroy()
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_LONG).show()

    companion object {
        private const val CHANNEL = "floating_video"
        private const val ID = 4207
        private const val ACTION_CLOSE = "app.player.floating.close"

        fun hasPermission(context: Context): Boolean = Settings.canDrawOverlays(context)

        /** Opens the system screen; the user grants the permission there. */
        fun requestPermission(context: Context) {
            Toast.makeText(context, R.string.floating_permission_needed, Toast.LENGTH_LONG).show()
            val perApp = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")
            )
            runCatching { context.startActivity(perApp) }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
            }
        }

        fun start(
            context: Context,
            state: FloatingVideoState,
            subtitleBottom: Float,
            aspectMode: Int,
            screenRatio: Float
        ): Boolean {
            state.open(subtitleBottom, aspectMode, screenRatio)
            return runCatching {
                ContextCompat.startForegroundService(context, Intent(context, FloatingVideoService::class.java))
            }.onFailure { state.closed() }.isSuccess
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingVideoService::class.java))
        }
    }
}
