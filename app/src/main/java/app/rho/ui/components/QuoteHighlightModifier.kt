package app.rho.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp

/**
 * Draws rounded background pills behind inline quoted spans in both the composer input and user bubbles.
 */
fun Modifier.quoteHighlights(
    layoutResultProvider: () -> TextLayoutResult?,
    spans: List<QuoteVisualSpan>,
    backgroundColor: Color,
    scrollOffsetYProvider: () -> Float = { 0f },
): Modifier = if (spans.isEmpty()) {
    this
} else {
    clipToBounds().drawBehind {
        val layout = layoutResultProvider() ?: return@drawBehind
        val textLen = layout.layoutInput.text.length
        val scrollY = scrollOffsetYProvider()
        val corner = CornerRadius(8.dp.toPx(), 8.dp.toPx())
        val hPad = 1.dp.toPx()
        val vPad = 1.dp.toPx()
        for (span in spans) {
            if (span.transformedStart < 0 || span.transformedEnd <= span.transformedStart || span.transformedEnd > textLen) {
                continue
            }
            val startLine = layout.getLineForOffset(span.transformedStart)
            val endLine = layout.getLineForOffset(span.transformedEnd - 1)
            for (line in startLine..endLine) {
                val segStart = if (line == startLine) span.transformedStart else layout.getLineStart(line)
                val segEnd = if (line == endLine) {
                    span.transformedEnd - 1
                } else {
                    (layout.getLineEnd(line, true) - 1).coerceAtLeast(segStart)
                }
                val firstBox = layout.getBoundingBox(segStart)
                val lastBox = layout.getBoundingBox(segEnd)
                val left = minOf(firstBox.left, lastBox.left) + hPad
                val right = maxOf(firstBox.right, lastBox.right) - hPad
                val top = layout.getLineTop(line) - scrollY + vPad
                val bottom = layout.getLineBottom(line) - scrollY - vPad
                if (bottom < 0f || top > size.height) continue
                if (right > left && bottom > top) {
                    drawRoundRect(
                        color = backgroundColor,
                        topLeft = Offset(left, top),
                        size = Size(right - left, bottom - top),
                        cornerRadius = corner,
                    )
                }
            }
        }
    }
}
