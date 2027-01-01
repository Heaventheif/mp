package app.player.feature.video.floating

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.player.core.model.SubtitleStyle
import app.player.feature.player_video.R
import app.player.feature.video.OutlineSubtitleView
import kotlin.math.abs
import kotlin.math.roundToInt

internal interface FloatingGestureListener {
    fun onDragStart()
    fun onDrag(dx: Int, dy: Int)
    fun onResize(dx: Int, dy: Int)
    fun onGestureEnd(resized: Boolean)
    fun onDoubleTap()
    fun onLongPress()
}

internal enum class FloatingButton { BACK, PLAY_PAUSE, FORWARD, EXPAND, CLOSE }

/** Square-cornered video, subtitles, playback buttons, expand and close. */
@SuppressLint("ViewConstructor")
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class FloatingVideoOverlayView(
    context: Context,
    private val listener: FloatingGestureListener,
    private val onButton: (FloatingButton) -> Unit
) : FrameLayout(context) {

    val playerView = PlayerView(context).apply {
        useController = false
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        subtitleView?.visibility = View.GONE
    }
    val subtitleView = OutlineSubtitleView(context).apply { fitToBounds = true }

    var style = SubtitleStyle()
        set(value) { field = value; applyStyle() }

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private val controlsHeight = dp(48)
    private val handleSize = dp(32)

    private val back = icon(R.drawable.ic_float_rewind, FloatingButton.BACK)
    private val forward = icon(R.drawable.ic_float_forward, FloatingButton.FORWARD)
    private val expand = icon(R.drawable.ic_float_expand, FloatingButton.EXPAND).apply {
        contentDescription = context.getString(R.string.floating_expand)
        visibility = View.GONE
    }
    private val close = icon(R.drawable.ic_float_close, FloatingButton.CLOSE).apply {
        contentDescription = context.getString(R.string.floating_close)
        visibility = View.GONE
    }
    private val playPause = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setOnClickListener { press(FloatingButton.PLAY_PAUSE) }
    }

    private val controls = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        listOf<View>(back, playPause, forward).forEach {
            addView(it, LinearLayout.LayoutParams(dp(40), controlsHeight))
        }
        visibility = View.GONE
    }

    private val handle = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = 2 * density
            setShadowLayer(3 * density, 0f, 0f, Color.BLACK)
        }

        override fun onDraw(canvas: Canvas) {
            val e = width - 4 * density
            for (i in 1..2) canvas.drawLine(e - i * 7 * density, e, e, e - i * 7 * density, paint)
        }
    }.apply { visibility = View.GONE }

    private val hide = Runnable { if (!gesturing) setControlsVisible(false) }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastTap = 0L
    private var gesturing = false
    private var moved = false
    private var resizing = false
    private var longFired = false
    private val longPress = Runnable { longFired = true; listener.onLongPress() }

    init {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        clipChildren = true
        addView(playerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(subtitleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, controlsHeight, Gravity.BOTTOM))
        addView(handle, LayoutParams(handleSize, handleSize, Gravity.BOTTOM or Gravity.RIGHT))
        addView(expand, LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.LEFT))
        addView(close, LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.RIGHT))
        setSeekStep(10)
        setPlaying(false)
    }

    private fun icon(res: Int, button: FloatingButton) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setImageResource(res)
        // A dim circle keeps white icons readable over bright video.
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x66000000)
        }
        setOnClickListener { press(button) }
    }

    fun setSeekStep(seconds: Int) {
        back.contentDescription = context.getString(R.string.floating_back_seconds, seconds)
        forward.contentDescription = context.getString(R.string.floating_forward_seconds, seconds)
    }

    /** Mirrors the full-screen player: 1 = zoom, 2 and 3 = fill, else fit. */
    fun setAspectMode(mode: Int) {
        playerView.resizeMode = when (mode) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            2, 3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    private fun press(button: FloatingButton) {
        showControls()
        onButton(button)
    }

    fun setPlaying(playing: Boolean) {
        playPause.setImageResource(
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        playPause.contentDescription = context.getString(if (playing) R.string.pause else R.string.play)
    }

    fun showControls() {
        setControlsVisible(true)
        removeCallbacks(hide)
        postDelayed(hide, AUTO_HIDE_MS)
    }

    private fun setControlsVisible(visible: Boolean) {
        listOf(controls, handle, expand, close).forEach { v ->
            v.animate().cancel()
            if (visible) {
                if (v.visibility != View.VISIBLE) v.alpha = 0f
                v.visibility = View.VISIBLE
                v.animate().alpha(1f).setDuration(150).withEndAction(null)
            } else {
                v.animate().alpha(0f).setDuration(150).withEndAction { v.visibility = View.GONE }
            }
        }
        // Shrink the subtitle area so no cue (bottom or positioned) sits behind the buttons.
        (subtitleView.layoutParams as LayoutParams).bottomMargin = if (visible) controlsHeight else 0
        subtitleView.requestLayout()
        applyBottom(visible)
    }

    private var baseBottom = 0.08f

    fun setSubtitleBottom(fraction: Float) {
        baseBottom = fraction
        applyBottom(controls.visibility == View.VISIBLE)
    }

    private fun applyBottom(controlsShown: Boolean) {
        subtitleView.bottomPaddingFraction = if (controlsShown) 0.02f else baseBottom
    }

    private fun applyStyle() {
        val h = height.toFloat()
        subtitleView.textSizePx = style.sizeFraction * h
        subtitleView.outlineWidthPx = style.outlineFraction * h
        subtitleView.textColor = style.textColor
        subtitleView.outlineColor = style.outlineColor
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyStyle()
    }

    private fun hits(v: View, ev: MotionEvent): Boolean {
        if (controls.visibility != View.VISIBLE) return false
        val r = Rect()
        v.getHitRect(r)
        if (v.parent === controls) r.offset(controls.left, controls.top)
        return r.contains(ev.x.toInt(), ev.y.toInt())
    }

    // Everything except the buttons is handled here (drag / resize / taps).
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        // Decided on DOWN only: stealing a button's gesture later would move the window from stale coordinates.
        ev.actionMasked == MotionEvent.ACTION_DOWN &&
            listOf(back, playPause, forward, expand, close).none { hits(it, ev) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                gesturing = true
                moved = false
                longFired = false
                resizing = hits(handle, ev)
                removeCallbacks(hide)
                listener.onDragStart()
                if (!resizing) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!moved && abs(dx) < slop && abs(dy) < slop) return true
                moved = true
                removeCallbacks(longPress)
                if (resizing) listener.onResize(dx.toInt(), dy.toInt())
                else listener.onDrag(dx.toInt(), dy.toInt())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                gesturing = false
                if (moved) {
                    listener.onGestureEnd(resizing)
                    showControls()
                } else if (ev.actionMasked == MotionEvent.ACTION_UP && !longFired) {
                    val now = ev.eventTime
                    if (now - lastTap < ViewConfiguration.getDoubleTapTimeout()) {
                        // A third quick tap must not count as another double tap.
                        lastTap = 0L
                        listener.onDoubleTap()
                    } else {
                        showControls()
                        lastTap = now
                    }
                }
            }
        }
        return true
    }

    fun dispose() {
        removeCallbacks(hide)
        removeCallbacks(longPress)
    }

    private companion object {
        const val AUTO_HIDE_MS = 3_000L
    }
}
