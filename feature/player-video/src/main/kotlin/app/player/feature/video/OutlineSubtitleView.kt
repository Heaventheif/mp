package app.player.feature.video

import androidx.core.graphics.withSave

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import app.player.playback.client.SubtitleAnchor
import app.player.playback.client.SubtitleCue
import kotlin.math.min

class OutlineSubtitleView(context: Context) : View(context) {

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val bitmapRect = RectF()

    var textColor: Int = 0xFFFFFFFF.toInt()
        set(value) { if (field == value) return; field = value; layoutsDirty = true; invalidate() }

    var outlineColor: Int = 0xFF000000.toInt()
        set(value) { if (field == value) return; field = value; layoutsDirty = true; invalidate() }

    var outlineWidthPx: Float = 0f
        set(value) { if (field == value) return; field = value; layoutsDirty = true; invalidate() }

    var textSizePx: Float = 40f
        set(value) { if (field == value) return; field = value; layoutsDirty = true; invalidate() }

    var bottomPaddingFraction: Float = 0.08f
        set(value) { if (field == value) return; field = value; invalidate() }

    var ignoreEmbeddedStyling: Boolean = true
        set(value) { if (field == value) return; field = value; layoutsDirty = true; invalidate() }

    private var cues: List<SubtitleCue> = emptyList()

    private var bitmapCues: List<SubtitleCue> = emptyList()

    private var layoutsDirty = true

    private var layouts: List<Pair<StaticLayout, StaticLayout?>> = emptyList()

    // Derived in rebuildLayouts() so onDraw does not allocate per frame.
    private var placedBitmaps: List<SizedBitmap> = emptyList()
    private var flowBitmaps: List<SizedBitmap> = emptyList()
    private var flowHeight = 0f

    fun setCues(newCues: List<SubtitleCue>) {
        if (newCues == cues) return
        cues = newCues
        layoutsDirty = true
        invalidate()
    }

    private fun rebuildLayouts() {
        if (width <= 0) {
            layouts = emptyList()
            bitmapCues = emptyList()
            placedBitmaps = emptyList()
            flowBitmaps = emptyList()
            flowHeight = 0f
            return
        }
        val widthPx = (width * 0.9f).toInt().coerceAtLeast(100)
        textPaint.textSize = textSizePx
        textPaint.color = textColor
        borderPaint.textSize = textSizePx
        borderPaint.color = outlineColor
        borderPaint.style = Paint.Style.FILL_AND_STROKE
        borderPaint.strokeWidth = outlineWidthPx
        borderPaint.strokeJoin = Paint.Join.ROUND

        bitmapCues = cues.filter { it.bitmap != null }
        layouts = cues.mapNotNull { cue ->
            if (cue.bitmap != null) return@mapNotNull null
            val text = cue.text ?: return@mapNotNull null
            val builder = SpannableStringBuilder(text)
            if (ignoreEmbeddedStyling) builder.clearSpans()

            val align = cue.textAlignment ?: Layout.Alignment.ALIGN_CENTER

            val textLayout = StaticLayout.Builder
                .obtain(builder, 0, builder.length, textPaint, widthPx)
                .setAlignment(align)
                .setLineSpacing(0f, 1f)
                .build()
            val borderLayout = if (outlineWidthPx > 0f) {
                StaticLayout.Builder
                    .obtain(builder, 0, builder.length, borderPaint, widthPx)
                    .setAlignment(align)
                    .setLineSpacing(0f, 1f)
                    .build()
            } else null
            textLayout to borderLayout
        }

        if (bitmapCues.isEmpty()) {
            placedBitmaps = emptyList()
            flowBitmaps = emptyList()
        } else {
            val pair = bitmapCues.mapNotNull(::sizedBitmap).partition { it.top != null }
            placedBitmaps = pair.first
            flowBitmaps = pair.second
        }
        var h = 0f
        layouts.forEach { (t, _) -> h += t.height }
        flowBitmaps.forEach { h += it.h }
        flowHeight = h
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutsDirty = true
    }

    private data class SizedBitmap(
        val bmp: android.graphics.Bitmap,
        val w: Float,
        val h: Float,
        val left: Float? = null,
        val top: Float? = null
    )

    private fun sizedBitmap(cue: SubtitleCue): SizedBitmap? {
        val bmp = cue.bitmap ?: return null
        if (bmp.width <= 0 || bmp.height <= 0) return null
        val maxW = width * 0.9f
        val maxH = height * 0.6f
        var scale = min(1f, min(maxW / bmp.width, maxH / bmp.height))

        val bitmapHeight = cue.bitmapHeightFraction
        if (bitmapHeight != null && bitmapHeight > 0f) {
            scale = min(width.toFloat() / bmp.width, (height * bitmapHeight) / bmp.height)
        }
        val w = bmp.width * scale
        val h = bmp.height * scale

        val hasPos = cue.positionFraction != null
        val hasLine = cue.lineFraction != null
        if (!hasPos && !hasLine) return SizedBitmap(bmp, w, h)

        val left = if (hasPos) {
            val anchorX = width * (cue.positionFraction ?: 0f)
            when (cue.positionAnchor) {
                SubtitleAnchor.END -> anchorX - w
                SubtitleAnchor.MIDDLE -> anchorX - w / 2f
                else -> anchorX
            }.coerceIn(0f, (width - w).coerceAtLeast(0f))
        } else (width - w) / 2f
        val top = if (hasLine) {
            val anchorY = height * (cue.lineFraction ?: 0f)
            when (cue.lineAnchor) {
                SubtitleAnchor.END -> anchorY - h
                SubtitleAnchor.MIDDLE -> anchorY - h / 2f
                else -> anchorY
            }.coerceIn(0f, (height - h).coerceAtLeast(0f))
        } else null
        return SizedBitmap(bmp, w, h, left, top)
    }

    override fun onDraw(canvas: Canvas) {

        if (layoutsDirty) {
            rebuildLayouts()
            layoutsDirty = false
        }
        if (layouts.isEmpty() && bitmapCues.isEmpty()) return

        val placed = placedBitmaps
        val sizedBitmaps = flowBitmaps
        val y = flowHeight

        val startY = ((height * (1f - bottomPaddingFraction)) - y).coerceAtLeast(0f)
        var drawY = startY
        val cx = width / 2f

        layouts.forEach { (textLayout, borderLayout) ->
            if (outlineWidthPx > 0f && borderLayout != null) {
                canvas.withSave {
                    translate(cx - borderLayout.width / 2f, drawY)
                    borderLayout.draw(this)
                }
            }
            canvas.withSave {
                translate(cx - textLayout.width / 2f, drawY)
                textLayout.draw(this)
            }
            drawY += textLayout.height
        }

        placed.forEach { sb ->
            if (sb.bmp.isRecycled) return@forEach
            val left = sb.left ?: ((width - sb.w) / 2f)
            val top = sb.top ?: 0f
            bitmapRect.set(left, top, left + sb.w, top + sb.h)
            canvas.drawBitmap(sb.bmp, null, bitmapRect, null)
        }
        sizedBitmaps.forEach { sb ->
            if (sb.bmp.isRecycled) return@forEach
            val left = sb.left ?: ((width - sb.w) / 2f)
            bitmapRect.set(left, drawY, left + sb.w, drawY + sb.h)
            canvas.drawBitmap(sb.bmp, null, bitmapRect, null)
            drawY += sb.h
        }
    }
}
