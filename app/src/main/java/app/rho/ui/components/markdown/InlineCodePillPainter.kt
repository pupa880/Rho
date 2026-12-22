package app.rho.ui.components.markdown

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpanPainter
import com.mikepenz.markdown.compose.extendedspans.SpanDrawInstructions

private const val INLINE_CODE_PILL_TAG = "rho_inline_code_pill"

/**
 * Draws optically centered rounded pill backgrounds for inline code spans
 * (`SpanStyle(background = ...)`):
 * - Vertical bounds are anchored to the line baseline using the code span's font size (clamped
 *   within line bounds with [minVerticalGap]) so top and bottom padding stay visually symmetric
 *   even when body `lineHeight` is taller than the inline code font size;
 * - Horizontal bounds trim any accidental leading/trailing spaces so left and right padding remain
 *   symmetric both mid-line and at wrapped line ends, with automatic clamping when two pills sit
 *   close together on the same line;
 * - Zero text mutation (copy/selection stays verbatim).
 */
internal class InlineCodePillPainter(
    private val cornerRadius: TextUnit = 5.sp,
    private val horizontalPadding: TextUnit = 3.sp,
    private val minHorizontalGap: TextUnit = 3.sp,
    private val minVerticalGap: TextUnit = 1.5.sp,
    private val ascentRatio: Float = 0.98f,
    private val descentRatio: Float = 0.27f,
) : ExtendedSpanPainter() {

    override fun decorate(
        span: SpanStyle,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder,
    ): SpanStyle {
        if (span.background == Color.Unspecified) return span
        val fontSizePart = if (span.fontSize.isSp) span.fontSize.value.toString() else ""
        builder.addStringAnnotation(
            tag = INLINE_CODE_PILL_TAG,
            annotation = "${span.background.toArgb()}:$fontSizePart",
            start = start,
            end = end,
        )
        return span.copy(background = Color.Unspecified)
    }

    override fun decorate(
        linkAnnotation: LinkAnnotation,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder,
    ): LinkAnnotation = linkAnnotation

    override fun drawInstructionsFor(
        layoutResult: TextLayoutResult,
        color: Color?,
    ): SpanDrawInstructions {
        val text = layoutResult.layoutInput.text
        val annotations = text.getStringAnnotations(INLINE_CODE_PILL_TAG, 0, text.length)
        if (annotations.isEmpty()) {
            return SpanDrawInstructions { }
        }
        return SpanDrawInstructions {
            drawPills(this, layoutResult, annotations)
        }
    }

    fun drawPills(drawScope: DrawScope, layoutResult: TextLayoutResult) {
        val text = layoutResult.layoutInput.text
        val annotations = text.getStringAnnotations(INLINE_CODE_PILL_TAG, 0, text.length)
        if (annotations.isEmpty()) return
        drawPills(drawScope, layoutResult, annotations)
    }

    private fun drawPills(
        drawScope: DrawScope,
        layoutResult: TextLayoutResult,
        annotations: List<AnnotatedString.Range<String>>,
    ) = with(drawScope) {
        val radiusPx = cornerRadius.toPx()
        val padXPx = horizontalPadding.toPx()
        val minGapPx = minHorizontalGap.toPx()
        val minVertGapPx = minVerticalGap.toPx()
        val text = layoutResult.layoutInput.text
        val textLen = text.length
        val fallbackFontSizePx = layoutResult.layoutInput.style.fontSize.let {
            if (it.isSp) it.toPx() else 14.sp.toPx()
        }

        // Collect per-line rects first so we can clamp gaps between neighboring pills.
        val rectsByLine = HashMap<Int, MutableList<PillRect>>()

        for (ann in annotations) {
            val sep = ann.item.indexOf(':')
            val colorStr = if (sep >= 0) ann.item.substring(0, sep) else ann.item
            val fontSizeSp = if (sep >= 0 && sep + 1 < ann.item.length) {
                ann.item.substring(sep + 1).toFloatOrNull()
            } else {
                null
            }
            val bgColor = colorStr.toIntOrNull()?.let { Color(it) } ?: continue
            val codeFontSizePx = fontSizeSp?.sp?.toPx() ?: fallbackFontSizePx

            val start = ann.start.coerceIn(0, textLen)
            val end = ann.end.coerceIn(0, textLen)
            if (end <= start) continue

            val startLine = layoutResult.getLineForOffset(start)
            val endLine = layoutResult.getLineForOffset((end - 1).coerceAtLeast(start))
            for (line in startLine..endLine) {
                val lineStart = if (line == startLine) start else layoutResult.getLineStart(line)
                val lineEnd = if (line == endLine) end else layoutResult.getLineEnd(line, visibleEnd = true)
                if (lineEnd <= lineStart) continue

                var visStart = lineStart
                var visEnd = lineEnd
                while (visStart < visEnd && text[visStart] == ' ') visStart++
                while (visEnd > visStart && text[visEnd - 1] == ' ') visEnd--
                if (visEnd <= visStart) {
                    visStart = lineStart
                    visEnd = lineEnd
                }

                val startBox = layoutResult.getBoundingBox(visStart)
                val endBox = layoutResult.getBoundingBox((visEnd - 1).coerceAtLeast(visStart))
                val rawLeft = minOf(startBox.left, endBox.left)
                val rawRight = maxOf(startBox.right, endBox.right)
                if (rawRight <= rawLeft) continue

                val lineTop = layoutResult.getLineTop(line)
                val lineBottom = layoutResult.getLineBottom(line)
                val baseline = layoutResult.getLineBaseline(line)
                val idealTop = baseline - codeFontSizePx * ascentRatio
                val idealBottom = baseline + codeFontSizePx * descentRatio
                val top = idealTop.coerceIn(lineTop + minVertGapPx, lineBottom)
                val bottom = idealBottom.coerceIn(top, (lineBottom - minVertGapPx).coerceAtLeast(top))
                if (bottom <= top) continue

                rectsByLine.getOrPut(line) { ArrayList() }.add(
                    PillRect(
                        left = rawLeft - padXPx,
                        right = rawRight + padXPx,
                        top = top,
                        bottom = bottom,
                        color = bgColor,
                    )
                )
            }
        }

        val cr = CornerRadius(radiusPx, radiusPx)
        for (lineRects in rectsByLine.values) {
            lineRects.sortBy { it.left }
            for (i in 0 until lineRects.lastIndex) {
                val curr = lineRects[i]
                val next = lineRects[i + 1]
                val gap = next.left - curr.right
                if (gap < minGapPx) {
                    val mid = (curr.right + next.left) * 0.5f
                    val halfGap = minGapPx * 0.5f
                    curr.right = (mid - halfGap).coerceAtLeast(curr.left + 1f)
                    next.left = (mid + halfGap).coerceAtMost(next.right - 1f)
                }
            }
            for (rect in lineRects) {
                if (rect.right <= rect.left) continue
                drawRoundRect(
                    color = rect.color,
                    topLeft = Offset(rect.left, rect.top),
                    size = Size(rect.right - rect.left, rect.bottom - rect.top),
                    cornerRadius = cr,
                )
            }
        }
    }

    private data class PillRect(
        var left: Float,
        var right: Float,
        val top: Float,
        val bottom: Float,
        val color: Color,
    )
}
