package app.rho.ui.components.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans

private val TABLE_INLINE_CODE_PAINTER = InlineCodePillPainter(
    cornerRadius = 4.sp,
    horizontalPadding = 3.sp,
    minHorizontalGap = 3.sp,
    minVerticalGap = 1.5.sp,
)

@Composable
internal fun MarkdownTableCard(
    rows: List<List<String>>,
    alignments: List<TableColumnAlign>,
    codeBg: Color,
    primaryColor: Color,
    mutedColor: Color,
    textColor: Color,
    headerBg: Color,
    bodyBg: Color,
    borderColor: Color,
    onLinkClick: ((String) -> Unit)? = null,
) {
    val colCount = remember(rows, alignments) {
        maxOf(rows.maxOfOrNull { it.size } ?: 0, alignments.size)
    }
    if (rows.isEmpty() || colCount == 0) return

    val rowCount = rows.size
    val parsedRows = remember(rows, colCount, codeBg, primaryColor, mutedColor, onLinkClick) {
        rows.map { row ->
            List(colCount) { c ->
                val raw = row.getOrElse(c) { "" }
                parseInlineMarkdown(raw, codeBg, primaryColor, mutedColor, onLinkClick)
            }
        }
    }
    val resolvedAlignments = remember(alignments, colCount) {
        List(colCount) { c -> alignments.getOrElse(c) { TableColumnAlign.START } }
    }
    val headerStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
    val bodyStyle = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp)
    val outerBorderColor = borderColor.copy(alpha = 0.7f)
    val headerDividerColor = borderColor.copy(alpha = 0.7f)
    val innerDividerColor = borderColor.copy(alpha = 0.4f)

    Surface(
        color = bodyBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, outerBorderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val availableWidth = if (constraints.hasBoundedWidth) maxWidth else 360.dp
            val viewportWidthPx = with(density) { availableWidth.roundToPx() }
            val maxColWidthPx = with(density) {
                minOf(240.dp, availableWidth * 0.72f).coerceAtLeast(80.dp).roundToPx()
            }
            val minColWidthPx = with(density) { 40.dp.roundToPx() }
            val thinDividerPx = with(density) { 0.5.dp.roundToPx().coerceAtLeast(1) }
            val headerDividerPx = with(density) { 1.dp.roundToPx().coerceAtLeast(1) }

            Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Layout(
                    content = {
                        // 0: Header background
                        Box(modifier = Modifier.background(headerBg))

                        // 1 .. rowCount - 1: Horizontal dividers between rows
                        for (r in 0 until rowCount - 1) {
                            Box(
                                modifier = Modifier.background(
                                    if (r == 0) headerDividerColor else innerDividerColor
                                )
                            )
                        }

                        // Vertical dividers between columns
                        for (c in 0 until colCount - 1) {
                            Box(modifier = Modifier.background(innerDividerColor))
                        }

                        // Cells in row-major order
                        for (r in 0 until rowCount) {
                            val isHeader = r == 0
                            val row = parsedRows[r]
                            for (c in 0 until colCount) {
                                val textAlign = when (resolvedAlignments[c]) {
                                    TableColumnAlign.START -> TextAlign.Start
                                    TableColumnAlign.CENTER -> TextAlign.Center
                                    TableColumnAlign.END -> TextAlign.End
                                }
                                val cellText = row[c]
                                val hasInlineCodeBg = remember(cellText) {
                                    cellText.spanStyles.any { it.item.background != Color.Unspecified }
                                }
                                if (hasInlineCodeBg) {
                                    val cellSpans = remember { ExtendedSpans(TABLE_INLINE_CODE_PAINTER) }
                                    val extendedText = remember(cellText, cellSpans) { cellSpans.extend(cellText) }
                                    var cellLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                                    Text(
                                        text = extendedText,
                                        style = (if (isHeader) headerStyle else bodyStyle).copy(textAlign = textAlign),
                                        color = textColor,
                                        onTextLayout = { cellLayout = it },
                                        modifier = Modifier
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                            .drawBehind {
                                                cellLayout?.let { TABLE_INLINE_CODE_PAINTER.drawPills(this, it) }
                                            },
                                    )
                                } else {
                                    Text(
                                        text = cellText,
                                        style = (if (isHeader) headerStyle else bodyStyle).copy(textAlign = textAlign),
                                        color = textColor,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    },
                ) { measurables, _ ->
                    val hDivCount = rowCount - 1
                    val vDivCount = colCount - 1
                    val headerBgMeasurable = measurables[0]
                    val hDivMeasurables = measurables.subList(1, 1 + hDivCount)
                    val vDivMeasurables = measurables.subList(1 + hDivCount, 1 + hDivCount + vDivCount)
                    val cellMeasurables = measurables.subList(1 + hDivCount + vDivCount, measurables.size)

                    val colWidths = IntArray(colCount)
                    for (c in 0 until colCount) {
                        var maxNatural = 0
                        for (r in 0 until rowCount) {
                            val w = cellMeasurables[r * colCount + c].maxIntrinsicWidth(Constraints.Infinity)
                            if (w > maxNatural) maxNatural = w
                        }
                        colWidths[c] = maxNatural.coerceIn(minColWidthPx, maxColWidthPx)
                    }

                    val totalNaturalWidth = colWidths.sum()
                    if (totalNaturalWidth < viewportWidthPx) {
                        val extra = viewportWidthPx - totalNaturalWidth
                        val weightSum = totalNaturalWidth.coerceAtLeast(1)
                        var distributed = 0
                        for (c in 0 until colCount) {
                            val share = if (c == colCount - 1) {
                                extra - distributed
                            } else {
                                (extra.toLong() * colWidths[c] / weightSum).toInt()
                            }
                            colWidths[c] += share
                            distributed += share
                        }
                    }

                    val colOffsetsX = IntArray(colCount)
                    var xAcc = 0
                    for (c in 0 until colCount) {
                        colOffsetsX[c] = xAcc
                        xAcc += colWidths[c]
                    }
                    val totalWidth = xAcc

                    val rowHeights = IntArray(rowCount)
                    val cellPlaceables = ArrayList<Placeable>(rowCount * colCount)
                    for (r in 0 until rowCount) {
                        var maxH = 0
                        for (c in 0 until colCount) {
                            val p = cellMeasurables[r * colCount + c].measure(
                                Constraints.fixedWidth(colWidths[c])
                            )
                            cellPlaceables.add(p)
                            if (p.height > maxH) maxH = p.height
                        }
                        rowHeights[r] = maxH
                    }

                    val rowOffsetsY = IntArray(rowCount)
                    var yAcc = 0
                    for (r in 0 until rowCount) {
                        rowOffsetsY[r] = yAcc
                        yAcc += rowHeights[r]
                        if (r < rowCount - 1) {
                            yAcc += if (r == 0) headerDividerPx else thinDividerPx
                        }
                    }
                    val totalHeight = yAcc

                    val headerBgPlaceable = headerBgMeasurable.measure(
                        Constraints.fixed(totalWidth, rowHeights[0])
                    )
                    val hDivPlaceables = hDivMeasurables.mapIndexed { idx, m ->
                        m.measure(Constraints.fixed(totalWidth, if (idx == 0) headerDividerPx else thinDividerPx))
                    }
                    val vDivPlaceables = vDivMeasurables.map { m ->
                        m.measure(Constraints.fixed(thinDividerPx, totalHeight))
                    }

                    layout(totalWidth, totalHeight) {
                        headerBgPlaceable.placeRelative(0, 0)
                        for (r in 0 until hDivCount) {
                            hDivPlaceables[r].placeRelative(0, rowOffsetsY[r] + rowHeights[r])
                        }
                        for (c in 0 until vDivCount) {
                            vDivPlaceables[c].placeRelative(colOffsetsX[c + 1] - thinDividerPx / 2, 0)
                        }
                        for (r in 0 until rowCount) {
                            val rowY = rowOffsetsY[r]
                            val rowH = rowHeights[r]
                            for (c in 0 until colCount) {
                                val p = cellPlaceables[r * colCount + c]
                                val cellY = rowY + (rowH - p.height) / 2
                                p.placeRelative(colOffsetsX[c], cellY)
                            }
                        }
                    }
                }
            }
        }
    }
}
