package app.rho.ui.components.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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

/**
 * Plain non-snapshot holder populated by the outer [Layout] measure pass before measuring
 * the horizontally scrollable table, avoiding `BoxWithConstraints` subcomposition inside LazyColumn.
 */
private class TableViewportWidthHolder {
    var availableWidthPx: Int = 0
}

/**
 * Plain non-snapshot holder populated by the inner table [Layout] measure pass and read in
 * `drawBehind` to paint the header fill and grid dividers in one canvas pass with zero extra LayoutNodes.
 */
private class TableGridGeometry {
    var totalWidth: Int = 0
    var totalHeight: Int = 0
    var headerHeight: Int = 0
    var horizontalDividerYs: IntArray = IntArray(0)
    var verticalDividerXs: IntArray = IntArray(0)
}

@Immutable
internal data class MarkdownTableStyle(
    val codeBg: Color,
    val codeColor: Color = Color.Unspecified,
    val primaryColor: Color,
    val mutedColor: Color,
    val textColor: Color,
    val headerBg: Color,
    val bodyBg: Color,
    val borderColor: Color,
)

@Composable
internal fun MarkdownTableCard(
    rows: List<List<String>>,
    alignments: List<TableColumnAlign>,
    style: MarkdownTableStyle,
    onLinkClick: ((String) -> Unit)? = null,
) {
    val colCount = remember(rows, alignments) {
        maxOf(rows.maxOfOrNull { it.size } ?: 0, alignments.size)
    }
    if (rows.isEmpty() || colCount == 0) return

    val rowCount = rows.size
    val parsedRows = remember(
        rows,
        colCount,
        style.codeBg,
        style.codeColor,
        style.primaryColor,
        style.mutedColor,
        onLinkClick,
    ) {
        rows.map { row ->
            List(colCount) { c ->
                val raw = row.getOrElse(c) { "" }
                parseInlineMarkdown(raw, style.codeBg, style.primaryColor, style.mutedColor, onLinkClick, style.codeColor)
            }
        }
    }
    val resolvedAlignments = remember(alignments, colCount) {
        List(colCount) { c -> alignments.getOrElse(c) { TableColumnAlign.START } }
    }
    val headerStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
    val bodyStyle = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp)
    val outerBorderColor = style.borderColor.copy(alpha = 0.7f)
    val headerDividerColor = style.borderColor.copy(alpha = 0.7f)
    val innerDividerColor = style.borderColor.copy(alpha = 0.4f)

    val density = LocalDensity.current
    val fallbackViewportWidthPx = with(density) { 360.dp.roundToPx() }
    val maxColCapPx = with(density) { 240.dp.roundToPx() }
    val minMaxColCapPx = with(density) { 80.dp.roundToPx() }
    val minColWidthPx = with(density) { 40.dp.roundToPx() }
    val thinDividerPx = with(density) { 0.5.dp.roundToPx().coerceAtLeast(1) }
    val headerDividerPx = with(density) { 1.dp.roundToPx().coerceAtLeast(1) }
    val widthHolder = remember { TableViewportWidthHolder() }
    val gridGeometry = remember { TableGridGeometry() }

    Surface(
        color = style.bodyBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, outerBorderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    Layout(
                        modifier = Modifier.drawBehind {
                            val totalW = gridGeometry.totalWidth.toFloat()
                            val totalH = gridGeometry.totalHeight.toFloat()
                            if (totalW <= 0f || totalH <= 0f) return@drawBehind
                            if (gridGeometry.headerHeight > 0) {
                                drawRect(
                                    color = style.headerBg,
                                    topLeft = Offset.Zero,
                                    size = Size(totalW, gridGeometry.headerHeight.toFloat()),
                                )
                            }
                            val hYs = gridGeometry.horizontalDividerYs
                            for (r in hYs.indices) {
                                val h = (if (r == 0) headerDividerPx else thinDividerPx).toFloat()
                                drawRect(
                                    color = if (r == 0) headerDividerColor else innerDividerColor,
                                    topLeft = Offset(0f, hYs[r].toFloat()),
                                    size = Size(totalW, h),
                                )
                            }
                            val vXs = gridGeometry.verticalDividerXs
                            val vW = thinDividerPx.toFloat()
                            val halfV = thinDividerPx / 2f
                            for (c in vXs.indices) {
                                drawRect(
                                    color = innerDividerColor,
                                    topLeft = Offset(vXs[c].toFloat() - halfV, 0f),
                                    size = Size(vW, totalH),
                                )
                            }
                        },
                        content = {
                            // Cells in row-major order only; header fill & dividers are painted via drawBehind.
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
                                            color = style.textColor,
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
                                            color = style.textColor,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        },
                    ) { cellMeasurables, _ ->
                        val viewportWidthPx = widthHolder.availableWidthPx.takeIf { it > 0 } ?: fallbackViewportWidthPx
                        val maxColWidthPx = minOf(maxColCapPx, (viewportWidthPx * 0.72f).toInt())
                            .coerceAtLeast(minMaxColCapPx)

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
                        val hDivCount = rowCount - 1
                        val hDivYs = IntArray(hDivCount)
                        var yAcc = 0
                        for (r in 0 until rowCount) {
                            rowOffsetsY[r] = yAcc
                            yAcc += rowHeights[r]
                            if (r < hDivCount) {
                                hDivYs[r] = yAcc
                                yAcc += if (r == 0) headerDividerPx else thinDividerPx
                            }
                        }
                        val totalHeight = yAcc
                        val vDivCount = colCount - 1
                        val vDivXs = IntArray(vDivCount) { c -> colOffsetsX[c + 1] }

                        gridGeometry.totalWidth = totalWidth
                        gridGeometry.totalHeight = totalHeight
                        gridGeometry.headerHeight = rowHeights[0]
                        gridGeometry.horizontalDividerYs = hDivYs
                        gridGeometry.verticalDividerXs = vDivXs

                        layout(totalWidth, totalHeight) {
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
            },
        ) { measurables, constraints ->
            widthHolder.availableWidthPx = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                fallbackViewportWidthPx
            }
            val child = measurables.first().measure(constraints)
            layout(child.width, child.height) {
                child.placeRelative(0, 0)
            }
        }
    }
}
