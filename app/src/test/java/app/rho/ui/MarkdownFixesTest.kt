package app.rho.ui

import app.rho.ui.components.markdown.MdBlock
import app.rho.ui.components.markdown.parseMarkdownBlocks
import app.rho.ui.components.markdown.renderLatexToUnicode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownFixesTest {

    @Test
    fun renderLatexToUnicode_matchesWholeCommandNames() {
        assertEquals("A⊤ + B⊥", renderLatexToUnicode("""A\top + B\bot"""))
        assertEquals("a → b", renderLatexToUnicode("""a \to b"""))
        assertEquals("x ∈ ℝ", renderLatexToUnicode("""x \in ℝ"""))
    }

    @Test
    fun parseMarkdownBlocks_supportsNestedCodeFence() {
        val md = """
            ````markdown
            Example:
            ```kotlin
            println("hi")
            ```
            ````
        """.trimIndent()
        val blocks = parseMarkdownBlocks(md)
        assertEquals(1, blocks.size)
        val codeBlock = blocks.single() as MdBlock.CodeBlock
        assertEquals("markdown", codeBlock.language)
        assertTrue(codeBlock.isClosed)
        assertTrue(codeBlock.code.contains("```kotlin"))
        assertTrue(codeBlock.code.contains("println(\"hi\")"))
    }
}
