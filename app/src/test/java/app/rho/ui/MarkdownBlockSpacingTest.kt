package app.rho.ui

import androidx.compose.ui.unit.dp
import app.rho.ui.components.markdown.MarkdownBlockKind
import app.rho.ui.components.markdown.RHO_MARKDOWN_PARSER
import app.rho.ui.components.markdown.classifyMarkdownAstNodeKind
import app.rho.ui.components.markdown.computeProseBlockSpacing
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownBlockSpacingTest {

    @Test
    fun classifyMarkdownAstNodeKind_mapsAllTopLevelBlockTypes() {
        val sample = """
            # 一级标题

            ### 三级标题

            普通段落

            - 列表一
            - 列表二

            > 引用

            | A | B |
            | --- | --- |
            | 1 | 2 |

            ---

            ![图](https://example.com/a.png)
        """.trimIndent()

        val root = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(sample as CharSequence)
        val kinds = root.children
            .filter {
                it.type != MarkdownTokenTypes.EOL &&
                    it.type != MarkdownTokenTypes.WHITE_SPACE &&
                    it.type != MarkdownElementTypes.LINK_DEFINITION
            }
            .map(::classifyMarkdownAstNodeKind)

        assertEquals(
            listOf(
                MarkdownBlockKind.HEADING_MAJOR,
                MarkdownBlockKind.HEADING_MINOR,
                MarkdownBlockKind.PARAGRAPH,
                MarkdownBlockKind.LIST,
                MarkdownBlockKind.QUOTE,
                MarkdownBlockKind.TABLE,
                MarkdownBlockKind.DIVIDER,
                MarkdownBlockKind.IMAGE,
            ),
            kinds,
        )
    }

    @Test
    fun computeProseBlockSpacing_matchesPrimerRhythmAndCompensatesListTop() {
        assertEquals(10.dp, computeProseBlockSpacing(MarkdownBlockKind.HEADING_MAJOR, MarkdownBlockKind.HEADING_MINOR))
        assertEquals(15.dp, computeProseBlockSpacing(MarkdownBlockKind.PARAGRAPH, MarkdownBlockKind.HEADING_MINOR))
        assertEquals(10.dp, computeProseBlockSpacing(MarkdownBlockKind.HEADING_MAJOR, MarkdownBlockKind.PARAGRAPH))
        assertEquals(6.dp, computeProseBlockSpacing(MarkdownBlockKind.HEADING_MAJOR, MarkdownBlockKind.LIST))
        assertEquals(6.dp, computeProseBlockSpacing(MarkdownBlockKind.PARAGRAPH, MarkdownBlockKind.LIST))
        assertEquals(12.dp, computeProseBlockSpacing(MarkdownBlockKind.PARAGRAPH, MarkdownBlockKind.TABLE))
        assertEquals(12.dp, computeProseBlockSpacing(MarkdownBlockKind.TABLE, MarkdownBlockKind.PARAGRAPH))
        assertEquals(8.dp, computeProseBlockSpacing(MarkdownBlockKind.TABLE, MarkdownBlockKind.LIST))
        assertEquals(15.dp, computeProseBlockSpacing(MarkdownBlockKind.QUOTE, MarkdownBlockKind.DIVIDER))
        assertEquals(11.dp, computeProseBlockSpacing(MarkdownBlockKind.DIVIDER, MarkdownBlockKind.LIST))
    }
}
