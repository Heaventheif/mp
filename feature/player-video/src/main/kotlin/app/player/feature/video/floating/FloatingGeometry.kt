package app.player.feature.video.floating

import kotlin.math.abs
import kotlin.math.roundToInt

/** Screen area (px) not covered by system bars or cutouts. */
data class SafeArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = (right - left).coerceAtLeast(1)
    val height get() = (bottom - top).coerceAtLeast(1)
}

data class WindowBounds(val x: Int, val y: Int, val width: Int, val height: Int)

/** Pure window math; no Android types so it runs in plain JVM tests. */
object FloatingGeometry {

    /** Window ratio for the player's aspect mode: 1 = zoom, 2 = stretch, 3 = 4:3, else the video's own. */
    fun windowAspect(mode: Int, videoRatio: Float, screenRatio: Float): Float = when (mode) {
        1, 2 -> screenRatio
        3 -> 4f / 3f
        else -> videoRatio
    }

    /** Width limited to [minWidth, largest width that fits]; height follows the video aspect. */
    fun size(width: Int, aspect: Float, area: SafeArea, minWidth: Int): Pair<Int, Int> {
        val a = if (aspect.isNaN() || aspect <= 0f) 16f / 9f else aspect
        val max = minOf(area.width, (area.height * a).toInt()).coerceAtLeast(1)
        val w = width.coerceIn(minOf(minWidth, max), max)
        return w to (w / a).roundToInt().coerceIn(1, area.height)
    }

    fun clamp(b: WindowBounds, area: SafeArea): WindowBounds = b.copy(
        x = b.x.coerceIn(area.left, maxOf(area.left, area.right - b.width)),
        y = b.y.coerceIn(area.top, maxOf(area.top, area.bottom - b.height))
    )

    /** Clamps, then sticks each axis to an edge closer than [threshold]. */
    fun snap(b: WindowBounds, area: SafeArea, threshold: Int): WindowBounds {
        val c = clamp(b, area)
        val x = when {
            c.x - area.left <= threshold -> area.left
            area.right - (c.x + c.width) <= threshold -> area.right - c.width
            else -> c.x
        }
        val y = when {
            c.y - area.top <= threshold -> area.top
            area.bottom - (c.y + c.height) <= threshold -> area.bottom - c.height
            else -> c.y
        }
        return c.copy(x = x, y = y)
    }

    /** Resize from the bottom-right handle; the dominant drag axis drives the width. */
    fun resize(
        start: WindowBounds, dx: Int, dy: Int, aspect: Float, area: SafeArea, minWidth: Int
    ): WindowBounds {
        val byY = (dy * aspect).roundToInt()
        val delta = if (abs(dx) >= abs(byY)) dx else byY
        val (w, h) = size(start.width + delta, aspect, area, minWidth)
        return clamp(start.copy(width = w, height = h), area)
    }

    /** New position after the safe area changes (rotation), keeping the relative placement. */
    fun reposition(b: WindowBounds, from: SafeArea, to: SafeArea, aspect: Float, minWidth: Int): WindowBounds {
        fun ratio(pos: Int, start: Int, free: Int) = if (free <= 0) 0f else (pos - start).toFloat() / free
        val rx = ratio(b.x, from.left, from.width - b.width).coerceIn(0f, 1f)
        val ry = ratio(b.y, from.top, from.height - b.height).coerceIn(0f, 1f)
        val (w, h) = size(b.width, aspect, to, minWidth)
        return WindowBounds(
            to.left + (rx * (to.width - w)).roundToInt(),
            to.top + (ry * (to.height - h)).roundToInt(),
            w, h
        ).let { clamp(it, to) }
    }

    /** Seek target that never leaves [0, duration]; unknown duration (<= 0) only floors at 0. */
    fun seekTarget(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        val t = (positionMs + deltaMs).coerceAtLeast(0L)
        return if (durationMs > 0) t.coerceAtMost(durationMs) else t
    }

    /** Converts a full-screen bottom fraction (of the box) into a fraction of the video frame. */
    fun frameBottom(boxBottom: Float, boxWidth: Int, boxHeight: Int, aspect: Float): Float {
        if (boxWidth <= 0 || boxHeight <= 0 || aspect <= 0f) return 0.08f
        val frame = minOf(boxHeight.toFloat(), boxWidth / aspect)
        val gap = (boxHeight - frame) / 2f
        return ((boxBottom * boxHeight - gap) / frame).coerceIn(0.02f, 0.6f)
    }
}
