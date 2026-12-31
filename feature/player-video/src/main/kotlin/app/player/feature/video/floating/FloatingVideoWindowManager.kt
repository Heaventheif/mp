package app.player.feature.video.floating

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt

/** Owns the single overlay window: add, move, resize, snap, remove. */
internal class FloatingVideoWindowManager(service: Context) {

    val context: Context = if (Build.VERSION.SDK_INT >= 30) {
        val display = service.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)
        service.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else service

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val minWidth = (200 * density).roundToInt()
    private val snapDistance = (24 * density).roundToInt()

    private var view: View? = null
    private var area = safeArea()
    private var aspect = 16f / 9f
    private var start = WindowBounds(0, 0, 0, 0)
    private var animator: ValueAnimator? = null

    private val params = WindowManager.LayoutParams(
        0, 0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private var bounds: WindowBounds
        get() = WindowBounds(params.x, params.y, params.width, params.height)
        set(b) {
            params.x = b.x
            params.y = b.y
            params.width = b.width
            params.height = b.height
            view?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, params) }
        }

    /** Returns false when the system refuses the window (permission revoked). */
    fun show(content: View, videoAspect: Float): Boolean {
        aspect = videoAspect
        area = safeArea()
        val (w, h) = FloatingGeometry.size((area.width * 0.6f).roundToInt(), aspect, area, minWidth)
        bounds = WindowBounds(area.right - w, area.top, w, h)
        return try {
            wm.addView(content, params)
            view = content
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    fun setAspect(value: Float) {
        if (value <= 0f || value == aspect) return
        aspect = value
        val (w, h) = FloatingGeometry.size(params.width, aspect, area, minWidth)
        bounds = FloatingGeometry.clamp(WindowBounds(params.x, params.y, w, h), area)
    }

    fun beginGesture() {
        animator?.cancel()
        start = bounds
    }

    fun drag(dx: Int, dy: Int) {
        bounds = FloatingGeometry.clamp(start.copy(x = start.x + dx, y = start.y + dy), area)
    }

    fun resize(dx: Int, dy: Int) {
        bounds = FloatingGeometry.resize(start, dx, dy, aspect, area, minWidth)
    }

    fun snap() {
        val from = bounds
        val to = FloatingGeometry.snap(from, area, snapDistance)
        if (to == from) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160
            addUpdateListener {
                val f = it.animatedValue as Float
                bounds = from.copy(
                    x = from.x + ((to.x - from.x) * f).roundToInt(),
                    y = from.y + ((to.y - from.y) * f).roundToInt()
                )
            }
            start()
        }
    }

    fun onConfigurationChanged() {
        animator?.cancel()
        val old = area
        area = safeArea()
        bounds = FloatingGeometry.reposition(bounds, old, area, aspect, minWidth)
    }

    fun remove() {
        animator?.cancel()
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
    }

    private fun safeArea(): SafeArea {
        if (Build.VERSION.SDK_INT >= 30) {
            val m = wm.currentWindowMetrics
            val i = m.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return SafeArea(i.left, i.top, m.bounds.width() - i.right, m.bounds.height() - i.bottom)
        }
        @Suppress("DEPRECATION")
        val display = wm.defaultDisplay
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        @Suppress("DEPRECATION")
        val cutout = if (Build.VERSION.SDK_INT >= 29) display.cutout else null
        val status = barHeight("status_bar_height")
        val nav = barHeight("navigation_bar_height")
        // Below API 30 the nav bar side is unknown in landscape, so reserve both sides.
        val landscape = size.x > size.y
        return SafeArea(
            maxOf(cutout?.safeInsetLeft ?: 0, if (landscape) nav else 0),
            maxOf(cutout?.safeInsetTop ?: 0, status),
            size.x - maxOf(cutout?.safeInsetRight ?: 0, if (landscape) nav else 0),
            size.y - maxOf(cutout?.safeInsetBottom ?: 0, if (landscape) 0 else nav)
        )
    }

    @Suppress("DiscouragedApi", "InternalInsetResource")
    private fun barHeight(name: String): Int {
        val id = context.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
    }
}
