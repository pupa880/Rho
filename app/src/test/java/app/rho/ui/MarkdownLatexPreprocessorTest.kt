package app.rho.ui

import app.rho.ui.components.markdown.preprocessLatexForMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownLatexPreprocessorTest {

    @Test
    fun convertsDisplayMathToMathFence() {
        val md = """
            前文
            $$
            a \to b
            $$
            后文
        """.trimIndent()
        val out = preprocessLatexForMarkdown(md)
        assertTrue(out.contains("```rho-math\na \\to b\n```"))
        assertTrue(out.startsWith("前文\n"))
        assertTrue(out.endsWith("\n后文"))
    }

    @Test
    fun convertsSingleLineDisplayMathAndBracketMath() {
        val md = """
            $$ x \in \mathbb{R} $$
            \[ A \top B \]
        """.trimIndent()
        val out = preprocessLatexForMarkdown(md)
        assertTrue(out.contains("```rho-math\nx \\in \\mathbb{R}\n```"))
        assertTrue(out.contains("```rho-math\nA \\top B\n```"))
    }

    @Test
    fun convertsInlineMathAndIgnoresCodeAndCurrency() {
        val md = "价格是 \$100 和 \$200，公式 \$a \\to b\$，代码 `\$x \\to y\$`。"
        val out = preprocessLatexForMarkdown(md)
        assertEquals("价格是 \$100 和 \$200，公式 a → b，代码 `\$x \\to y\$`。", out)
    }

    @Test
    fun leavesFencedCodeBlocksUntouched() {
        val md = """
            ```bash
            echo ${'$'}HOME
            $$
            a \to b
            $$
            ```
        """.trimIndent()
        assertEquals(md, preprocessLatexForMarkdown(md))
    }

    @Test
    fun handlesStreamingUnclosedDisplayMathGracefully() {
        val md = "推导：\n$$\na \\to"
        val out = preprocessLatexForMarkdown(md)
        assertTrue(out.contains("```rho-math\na \\to\n```"))
        assertFalse(out.contains("$$"))
    }
}
