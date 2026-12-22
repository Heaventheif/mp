package app.player.feature.video

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.content.pm.ActivityInfo

internal interface VideoSystemBridge {

    fun applyWindowBrightness(fraction: Float)

    fun resetWindowBrightness()

    fun setOrientation(rotateMode: Int)

    fun restoreOrientationAfterVideo()

    /** True while the activity is being recreated for a configuration change (rotation). */
    val isChangingConfigurations: Boolean

    fun enterImmersiveMode(view: View)

    fun hideSystemBars(view: View)

    fun exitImmersiveMode(view: View)

    fun observeSystemBarsVisibility(host: View, onChange: (visible: Boolean) -> Unit)

    fun removeSystemBarsObserver(host: View)

    fun musicStreamMaxVolume(): Int

    fun musicStreamVolume(): Int

    fun setMusicStreamVolume(volume: Int)

    fun systemBrightnessFraction(): Float

    val pipSupported: Boolean

    fun isInPipMode(): Boolean

    fun applyPipParams(params: PictureInPictureParams)

    fun enterPip(params: PictureInPictureParams)
}

internal class AndroidVideoSystemBridge(
    context: Context,
    private val activity: Activity?
) : VideoSystemBridge {

    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    // Insets probes added for observeSystemBarsVisibility, keyed by the requested host.
    private val insetsProbes = HashMap<View, View>()

    override fun applyWindowBrightness(fraction: Float) {
        val w = activity?.window ?: return
        val attrs = w.attributes
        attrs.screenBrightness =
            if (fraction >= 0f) fraction
            else android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        w.attributes = attrs
    }

    override fun resetWindowBrightness() {
        val w = activity?.window ?: return
        val attrs = w.attributes
        attrs.screenBrightness =
            android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        w.attributes = attrs
    }

    override fun setOrientation(rotateMode: Int) {
        activity?.requestedOrientation = when (rotateMode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    override fun restoreOrientationAfterVideo() {
        val a = activity ?: return
        a.requestedOrientation = orientationAfterVideo(
            a.resources.configuration.smallestScreenWidthDp
        )
    }

    override val isChangingConfigurations: Boolean
        get() = activity?.isChangingConfigurations == true

    override fun enterImmersiveMode(view: View) {
        val controller = controller(view) ?: return
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun hideSystemBars(view: View) {
        controller(view)?.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun exitImmersiveMode(view: View) {
        val controller = controller(view) ?: return
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    override fun observeSystemBarsVisibility(host: View, onChange: (Boolean) -> Unit) {
        // Observe through a dedicated probe child instead of replacing the host's
        // OnApplyWindowInsetsListener, which belongs to Compose/AppCompat.
        val container = activity?.window?.decorView as? ViewGroup
            ?: host as? ViewGroup
            ?: return
        val existing = insetsProbes[host]
        val probe = if (existing != null && existing.parent === container) existing
        else {
            existing?.let { old -> (old.parent as? ViewGroup)?.removeView(old) }
            View(container.context).also { p ->
                container.addView(p, ViewGroup.LayoutParams(0, 0))
                insetsProbes[host] = p
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(probe) { _, insets ->
            onChange(insets.isVisible(WindowInsetsCompat.Type.systemBars()))
            insets
        }
        ViewCompat.requestApplyInsets(probe)
    }

    override fun removeSystemBarsObserver(host: View) {
        val probe = insetsProbes.remove(host) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(probe, null)
        (probe.parent as? ViewGroup)?.removeView(probe)
    }

    override fun musicStreamMaxVolume(): Int =
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1

    override fun musicStreamVolume(): Int =
        audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0

    override fun setMusicStreamVolume(volume: Int) {
        audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
    }

    override fun systemBrightnessFraction(): Float =
        currentSystemBrightnessFraction(appContext)

    override val pipSupported: Boolean
        get() = Build.VERSION.SDK_INT >= 26

    override fun isInPipMode(): Boolean = activity?.isInPictureInPictureMode == true

    override fun applyPipParams(params: PictureInPictureParams) {
        activity?.setPictureInPictureParams(params)
    }

    override fun enterPip(params: PictureInPictureParams) {
        if (pipSupported) activity?.enterPictureInPictureMode(params)
    }

    private fun controller(view: View): WindowInsetsControllerCompat? {
        val w = activity?.window ?: return null
        return WindowCompat.getInsetsController(w, view)
    }
}
