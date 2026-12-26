package app.player.feature.video

import androidx.core.graphics.withSave

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.graphics.Typeface
import android.view.View
import app.player.playback.client.SubtitleAnchor
import app.player.playback.client.SubtitleCue
import kotlin.math.ceil
import kotlin.math.min

/** Background padding around subtitle text, proportional to the font size. */
internal fun subtitleBackgroundPad(textSizePx: Float): Float = textSizePx * 0.18f

class OutlineSubtitleView(context: Context) : View(context) {

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val bitmapRect = RectF()
    private val textBlockRect = RectF()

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

    var ignoreEmbeddedStyling: Boolean = false
        set(value) { if (field == value) return; field = value; layoutsDirty = true; invalidate() }

    var backgroundOpacity: Float = 0f
        set(value) { if (field == value) return; field = value; invalidate() }

    // M7: view-local bounds of the last drawn text flow; hitSubtitle uses them
    // instead of a hardcoded strip. -1 until something was drawn.
    var textTopPx: Int = -1
        private set
    var textBottomPx: Int = -1
        private set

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
        textPaint.textSize = textSizePx
        textPaint.color = textColor
        borderPaint.textSize = textSizePx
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
            val (builder, an) = styledTextFor(text)

            val align = alignmentFor(cue, an)
            val direction = textDirectionFor(builder)

            // Positioned cues (\pos fraction or a left/right \an column) use a
            // tight layout width; a 90%-wide layout traps them in the clamp.
            val positioned = cue.positionFraction != null || (an != null && an.col != 1)
            val layoutWidth = if (positioned) {
                val desired = ceil(Layout.getDesiredWidth(builder, textPaint)).toInt() + 2
                desired.coerceIn(1, widthPx)
            } else widthPx

            val textLayout = StaticLayout.Builder
                .obtain(builder, 0, builder.length, textPaint, layoutWidth)
                .setAlignment(align)
                .setTextDirection(direction)
                .setLineSpacing(0f, 1f)
                .build()
            val borderLayout = if (outlineWidthPx > 0f) {
                // M3: color spans in the shared builder would override
                // borderPaint.color, so the border gets its own copy without
                // color/background spans.
                val borderText = stripColorSpans(builder)
                StaticLayout.Builder
                    .obtain(borderText, 0, borderText.length, borderPaint, layoutWidth)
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
     * Normalizes a cue's text for rendering. Extracts the first valid {\anN}
     * placement override and removes EVERY {\anN} marker and <i>/<b>/<u> tag
     * by deleting matched ranges in reverse offset order, so Media3 embedded
     * spans (Spanned) copied into the builder keep correct bounds. Tag spans
     * are re-applied on the cleaned text unless styling is ignored entirely.
     */
    private fun styledTextFor(text: CharSequence): Pair<CharSequence, AnPlacement?> {
        var an: AnPlacement? = null
        val deletions = ArrayList<IntRange>()
        for (m in AN_MARKER.findAll(text)) {
            val n = m.groupValues[1].toIntOrNull()
            if (an == null && n != null && n in 1..9) {
                an = AnPlacement((n - 1) / 3, (n - 1) % 3)
            }
            deletions.add(m.range)
        }
        val tagRequests = ArrayList<Triple<String, Int, Int>>()
        if (!ignoreEmbeddedStyling) {
            // Pair open/close tags into (name, contentStart, contentEnd) ranges in
            // ORIGINAL offsets; unclosed tags cover the remainder.
            val opens = ArrayList<Pair<String, Int>>()
            for (m in STYLE_TAG.findAll(text)) {
                val name = m.groupValues[1].lowercase()
                if (m.value.startsWith("</", ignoreCase = true)) {
                    val idx = opens.indexOfLast { it.first == name }
                    if (idx >= 0) {
                        val (n, start) = opens.removeAt(idx)
                        tagRequests.add(Triple(n, start, m.range.first))
                    }
                } else {
                    opens.add(name to m.range.last + 1)
                }
            }
            opens.forEach { (name, start) -> tagRequests.add(Triple(name, start, text.length)) }
        }
        STYLE_TAG.findAll(text).forEach { deletions.add(it.range) }

        val result = if (ignoreEmbeddedStyling) {
            // Plain text only: spans and markup are both dropped. Ranges are
            // drained in forward order because the builder cursor only moves
            // forward; overlapping ranges are skipped after the first one.
            val sb = StringBuilder(text.length)
            var cursor = 0
            for (r in deletions.sortedBy { it.first }) {
                if (r.first < cursor) continue
                if (r.first > text.length) break
                sb.append(text, cursor, r.first)
                cursor = (r.last + 1).coerceAtMost(text.length)
            }
            if (cursor < text.length) sb.append(text, cursor, text.length)
            SpannableStringBuilder(sb)
        } else {
            // Copy keeps every Media3 span; reverse-order deletion shifts span
            // bounds for us, then tag spans are re-applied at mapped offsets.
            val sb = SpannableStringBuilder(text)
            deletions.sortedByDescending { it.first }.forEach { r -> sb.delete(r.first, r.last + 1) }
            val sorted = deletions.sortedBy { it.first }
            fun finalOffset(orig: Int): Int {
                var cut = 0
                for (r in sorted) if (r.last + 1 <= orig) cut += r.last + 1 - r.first
                return orig - cut
            }
            tagRequests.forEach { (name, start, end) ->
                val s = finalOffset(start).coerceIn(0, sb.length)
                val e = finalOffset(end).coerceIn(0, sb.length)
                if (e > s) {
                    sb.setSpan(styleSpanFor(name), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            sb
        }
        return result to an
    }

    private fun styleSpanFor(name: String): Any = when (name) {
        "i" -> StyleSpan(Typeface.ITALIC)
        "b" -> StyleSpan(Typeface.BOLD)
        else -> UnderlineSpan()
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

    private fun stripColorSpans(text: CharSequence): CharSequence {
        if (text !is Spanned) return text
        val spans = text.getSpans(0, text.length, CharacterStyle::class.java)
            .filter { it is ForegroundColorSpan || it is BackgroundColorSpan }
        if (spans.isEmpty()) return text
        val sb = SpannableStringBuilder(text)
        spans.forEach { sb.removeSpan(it) }
        return sb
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
            rebuildLayouts()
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
        val bgAlpha = (backgroundOpacity.coerceIn(0f, 1f) * 255f).toInt()
        // Padding scales with the font, not with the whole block height, so a
        // two-line or three-line cue keeps a normal background border.
        val pad = subtitleBackgroundPad(textSizePx)
        // Each flow block with a background advances by its padding as well.
        var y = flowHeight
        if (bgAlpha > 0) {
            for (block in textBlocks) {
                if (block.top == null) y += pad * 2f
            }
        }

        val startY = ((height * (1f - bottomPaddingFraction)) - y).coerceAtLeast(0f)
        // Shift the flow by one padding so the last background box ends exactly
        // at the bottom margin instead of one padding above or below it.
        val hasFlowBackground = bgAlpha > 0 && textBlocks.any { it.top == null }
        var drawY = startY + if (hasFlowBackground) pad else 0f
        val cx = width / 2f

        if (bgAlpha > 0) backgroundPaint.color = (bgAlpha shl 24) or 0x000000

        // Hit-test band via the shared decision helper: only bottom-flow
        // blocks contribute, so an \an8 top cue cannot stretch the band.
        val bounds = ArrayList<SubtitleBlockBounds>()
        textBlocks.forEach { block ->
            val (textLayout, borderLayout) = block
            val left = block.left ?: (cx - textLayout.width / 2f)
            val top = block.top ?: drawY
            if (bgAlpha > 0) {
                // M1: box the real line bounds of every line (getLineLeft /
                // getLineRight), which follow RTL and per-line alignment.
                val (inkLeft, inkRight) = inkBounds(textLayout)
                textBlockRect.set(
                    left + inkLeft - pad,
                    top - pad,
                    left + inkRight + pad,
                    top + textLayout.height + pad
                )
                canvas.drawRoundRect(textBlockRect, pad * 0.6f, pad * 0.6f, backgroundPaint)
            }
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
            if (block.top == null) drawY += textLayout.height + if (bgAlpha > 0) pad * 2f else 0f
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
