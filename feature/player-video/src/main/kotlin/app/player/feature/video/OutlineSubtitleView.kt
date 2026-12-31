package app.player.feature.video

import androidx.core.graphics.withSave

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import app.player.playback.client.SubtitleAnchor
import app.player.playback.client.SubtitleCue
import kotlin.math.ceil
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

    // M7: view-local bounds of the last drawn text flow; hitSubtitle uses them
    // instead of a hardcoded strip. -1 until something was drawn.
    var textTopPx: Int = -1
        private set
    var textBottomPx: Int = -1
        private set

    /** Shrinks text until the bottom flow fits, for small windows. */
    var fitToBounds = false
    private var fitScale = 1f

    private var cues: List<SubtitleCue> = emptyList()

    private var bitmapCues: List<SubtitleCue> = emptyList()

    private var layoutsDirty = true

    private data class TextBlock(
        val textLayout: StaticLayout,
        val borderLayout: StaticLayout?,
        val align: Layout.Alignment,
        // Anchored (\pos / \an / TTML origin) blocks: explicit left/top in px.
        // null left = horizontally centered, null top = bottom flow.
        val left: Float? = null,
        val top: Float? = null
    )

    private var textBlocks: List<TextBlock> = emptyList()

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
            textBlocks = emptyList()
            bitmapCues = emptyList()
            placedBitmaps = emptyList()
            flowBitmaps = emptyList()
            flowHeight = 0f
            return
        }
        val widthPx = (width * 0.9f).toInt().coerceAtLeast(100)
        textPaint.textSize = textSizePx * fitScale
        textPaint.color = textColor
        borderPaint.textSize = textSizePx * fitScale
        borderPaint.color = outlineColor
        // M3: crisp stroke of exactly outlineWidthPx instead of a filled glyph
        // that thinned connected Arabic strokes at larger outline widths.
        borderPaint.style = Paint.Style.STROKE
        borderPaint.strokeWidth = outlineWidthPx * 2f
        borderPaint.strokeJoin = Paint.Join.ROUND
        borderPaint.strokeCap = Paint.Cap.ROUND

        bitmapCues = cues.filter { it.bitmap != null }
        textBlocks = cues.mapNotNull { cue ->
            if (cue.bitmap != null) return@mapNotNull null
            val text = cue.text ?: return@mapNotNull null
            val (plain, an) = plainTextFor(text)

            val align = alignmentFor(cue, an)
            val direction = textDirectionFor(plain)

            // Positioned cues (\pos fraction or a left/right \an column) use a
            // tight layout width; a 90%-wide layout traps them in the clamp.
            val positioned = cue.positionFraction != null || (an != null && an.col != 1)
            val layoutWidth = if (positioned) {
                val desired = ceil(Layout.getDesiredWidth(plain, textPaint)).toInt() + 2
                desired.coerceIn(1, widthPx)
            } else widthPx

            val textLayout = StaticLayout.Builder
                .obtain(plain, 0, plain.length, textPaint, layoutWidth)
                .setAlignment(align)
                .setTextDirection(direction)
                .setLineSpacing(0f, 1f)
                .build()
            val borderLayout = if (outlineWidthPx > 0f) {
                StaticLayout.Builder
                    .obtain(plain, 0, plain.length, borderPaint, layoutWidth)
                    .setAlignment(align)
                    .setTextDirection(direction)
                    .setLineSpacing(0f, 1f)
                    .build()
            } else null

            // M3: honor \an8/TTML origin for text cues too, so top-aligned
            // sign/song cues no longer overlap bottom dialogue. Positioned
            // anchors use the inked line bounds, not the 90% layout width.
            val left = when {
                cue.positionFraction != null -> positionedLeft(cue.positionFraction!!, cue.positionAnchor, textLayout)
                an != null -> anPositionedLeft(an.col, textLayout)
                else -> null
            }
            val top = when {
                cue.lineFraction != null -> anchoredTop(cue.lineFraction!!, cue.lineAnchor, textLayout.height.toFloat())
                an != null && an.row != 0 -> anAnchoredTop(an.row, textLayout.height.toFloat())
                // an row 0 (an1-3) and unmarked cues fall back to the bottom flow.
                else -> null
            }
            TextBlock(textLayout, borderLayout, align, left, top)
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
        textBlocks.forEach { b -> if (b.top == null) h += b.textLayout.height }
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

    /** \an placement: row 0=bottom,1=middle,2=top; col 0=left,1=center,2=right. */
    private data class AnPlacement(val row: Int, val col: Int)

    /**
     * Drops all embedded styling (spans and <i>/<b>/<u> tags) and every {\anN}
     * marker, so cues always use the user's style. The first valid marker is
     * returned as the cue's placement.
     */
    private fun plainTextFor(text: CharSequence): Pair<String, AnPlacement?> {
        val an = AN_MARKER.findAll(text)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .firstOrNull { it in 1..9 }
            ?.let { AnPlacement((it - 1) / 3, (it - 1) % 3) }
        return text.toString().replace(AN_MARKER, "").replace(STYLE_TAG, "") to an
    }

    private fun textDirectionFor(text: CharSequence): TextDirectionHeuristic =
        if (containsRtl(text)) TextDirectionHeuristics.ANYRTL_LTR
        else TextDirectionHeuristics.LTR

    private fun containsRtl(text: CharSequence): Boolean {
        for (i in 0 until text.length) {
            val c = text[i]
            if (c in '\u0590'..'\u05FF' || c in '\u0600'..'\u06FF' ||
                c in '\u08A0'..'\u08FF' || c in '\uFB1D'..'\uFDFF' ||
                c in '\uFE70'..'\uFEFF'
            ) return true
        }
        return false
    }

    private fun alignmentFor(cue: SubtitleCue, an: AnPlacement?): Layout.Alignment =
        cue.textAlignment ?: when (an?.col) {
            0 -> Layout.Alignment.ALIGN_NORMAL
            2 -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }

    /** Left/right inked bounds of all lines inside the layout box (RTL-safe). */
    private fun inkBounds(layout: StaticLayout): Pair<Float, Float> {
        var inkLeft = Float.MAX_VALUE
        var inkRight = Float.MIN_VALUE
        for (i in 0 until layout.lineCount) {
            val l = layout.getLineLeft(i)
            val r = layout.getLineRight(i)
            if (l < inkLeft) inkLeft = l
            if (r > inkRight) inkRight = r
        }
        if (inkRight <= inkLeft) return 0f to layout.width.toFloat()
        return inkLeft to inkRight
    }

    private fun positionedLeft(
        fraction: Float,
        anchor: SubtitleAnchor?,
        layout: StaticLayout
    ): Float {
        val anchorX = width * fraction
        val (inkLeft, inkRight) = inkBounds(layout)
        val raw = when (anchor) {
            SubtitleAnchor.END -> anchorX - inkRight
            SubtitleAnchor.MIDDLE -> anchorX - (inkLeft + inkRight) / 2f
            else -> anchorX - inkLeft
        }
        return raw.coerceIn(0f, (width - layout.width).toFloat().coerceAtLeast(0f))
    }

    private fun anPositionedLeft(col: Int, layout: StaticLayout): Float = when (col) {
        0 -> positionedLeft(0.05f, SubtitleAnchor.START, layout)
        2 -> positionedLeft(0.95f, SubtitleAnchor.END, layout)
        else -> (width - layout.width).toFloat() / 2f
    }

    private fun anchoredTop(
        fraction: Float,
        anchor: SubtitleAnchor?,
        h: Float
    ): Float {
        val anchorY = height * fraction
        return when (anchor) {
            SubtitleAnchor.END -> anchorY - h
            SubtitleAnchor.MIDDLE -> anchorY - h / 2f
            else -> anchorY
        }.coerceIn(0f, (height - h).coerceAtLeast(0f))
    }

    private fun anAnchoredTop(row: Int, h: Float): Float = when (row) {
        // Row 0 (an1-3) never reaches here; it stays in the bottom flow.
        2 -> anchoredTop(0.05f, SubtitleAnchor.START, h)
        else -> anchoredTop(0.5f, SubtitleAnchor.MIDDLE, h)
    }

    private companion object {
        val AN_MARKER = Regex("""\{\\an(\d)\}""")
        val STYLE_TAG = Regex("""</?(i|b|u)>""", RegexOption.IGNORE_CASE)
    }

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
            fitScale = 1f
            rebuildLayouts()
            while (fitToBounds && fitScale > 0.4f && flowHeight > height * 0.9f) {
                fitScale -= 0.1f
                rebuildLayouts()
            }
            layoutsDirty = false
        }
        if (textBlocks.isEmpty() && bitmapCues.isEmpty()) {
            // Nothing drawn: the hit-test band must not keep stale bounds.
            textTopPx = -1
            textBottomPx = -1
            return
        }

        val placed = placedBitmaps
        val sizedBitmaps = flowBitmaps
        var drawY = ((height * (1f - bottomPaddingFraction)) - flowHeight).coerceAtLeast(0f)
        val cx = width / 2f

        // Hit-test band via the shared decision helper: only bottom-flow
        // blocks contribute, so an \an8 top cue cannot stretch the band.
        val bounds = ArrayList<SubtitleBlockBounds>()
        textBlocks.forEach { block ->
            val (textLayout, borderLayout) = block
            val left = block.left ?: (cx - textLayout.width / 2f)
            val top = block.top ?: drawY
            if (outlineWidthPx > 0f && borderLayout != null) {
                canvas.withSave {
                    translate(left, top)
                    borderLayout.draw(this)
                }
            }
            canvas.withSave {
                translate(left, top)
                textLayout.draw(this)
            }
            bounds.add(
                SubtitleBlockBounds(top, top + textLayout.height, anchored = block.top != null)
            )
            if (block.top == null) drawY += textLayout.height
        }
        val band = subtitleHitBand(bounds)
        textTopPx = band?.first ?: -1
        textBottomPx = band?.second ?: -1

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
