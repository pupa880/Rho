package app.rho.ui

import app.rho.ui.components.markdown.TableColumnAlign
import app.rho.ui.components.markdown.parseTableSeparator
import app.rho.ui.components.markdown.splitTableRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkdownTableTest {

    @Test
    fun splitTableRow_preservesEmptyEdgeCellsEscapedPipesAndInlineCode() {
        assertEquals(
            listOf("名称", "说明", "状态"),
            splitTableRow("| 名称 | 说明 | 状态 |"),
        )
        assertEquals(
            listOf("", "中间", ""),
            splitTableRow("| | 中间 | |"),
        )
        assertEquals(
            listOf("a|b", "`x|y`", "ok"),
            splitTableRow("""| a\|b | `x|y` | ok |"""),
        )
    }

    @Test
    fun parseTableSeparator_parsesAlignmentsAndRejectsContentRows() {
        assertEquals(
            listOf(TableColumnAlign.START, TableColumnAlign.CENTER, TableColumnAlign.END),
            parseTableSeparator("| :--- | :---: | ---: |"),
        )
        assertEquals(
            listOf(TableColumnAlign.START, TableColumnAlign.START),
            parseTableSeparator("| --- | --- |"),
        )
        assertNull(parseTableSeparator("| 名称 | 说明 |"))
        assertNull(parseTableSeparator("| --- | abc |"))
    }
}
