package app.rho.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import app.rho.ui.components.markdown.MdBlock
import app.rho.ui.components.markdown.parseInlineMarkdown
import app.rho.ui.components.markdown.parseMarkdownBlocks
import app.rho.ui.components.markdown.renderLatexToUnicode
import app.rho.ui.components.markdown.sanitizeHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun renderLatexToUnicode_handlesNestedBracesOperatorsAndAligned() {
        assertEquals(
            "x = (-b ± √(b² - 4ac)) / (2a)",
            renderLatexToUnicode("""x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}"""),
        )
        assertEquals(
            "lim_(n → ∞) (1 + (1) / (n))ⁿ = e",
            renderLatexToUnicode("""\lim_{n \to \infty} \left(1 + \frac{1}{n}\right)^n = e"""),
        )
        assertEquals(
            "a     b",
            renderLatexToUnicode("""a\qquad b"""),
        )
        assertEquals(
            "a = 1\nb = 2",
            renderLatexToUnicode("\\begin{aligned}\na &= 1 \\\\\nb &= 2\n\\end{aligned}"),
        )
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

    @Test
    fun parseInlineMarkdown_attachesClickableUrlForMarkdownAndBareLinks() {
        val annotated = parseInlineMarkdown(
            text = "看 [B站](https://www.bilibili.com/video/BV1F7SKzfErD) 或 https://b23.tv/WKcQMuG。",
            codeBg = Color.Gray,
            linkColor = Color.Blue,
            mutedColor = Color.DarkGray,
        )
        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(2, links.size)
        assertEquals(
            "https://www.bilibili.com/video/BV1F7SKzfErD",
            (links[0].item as LinkAnnotation.Url).url,
        )
        assertEquals("B站", annotated.text.substring(links[0].start, links[0].end))
        assertEquals("https://b23.tv/WKcQMuG", (links[1].item as LinkAnnotation.Url).url)
        assertEquals("https://b23.tv/WKcQMuG", annotated.text.substring(links[1].start, links[1].end))
    }

    @Test
    fun parseInlineMarkdown_handlesBalancedParensAndUnsafeSchemes() {
        val wiki = parseInlineMarkdown(
            text = "(见 https://en.wikipedia.org/wiki/Kotlin_(programming_language))",
            codeBg = Color.Gray,
            linkColor = Color.Blue,
            mutedColor = Color.DarkGray,
        )
        val wikiLinks = wiki.getLinkAnnotations(0, wiki.length)
        assertEquals(1, wikiLinks.size)
        assertEquals(
            "https://en.wikipedia.org/wiki/Kotlin_(programming_language)",
            (wikiLinks[0].item as LinkAnnotation.Url).url,
        )

        val bold = parseInlineMarkdown(
            text = "**https://b23.tv/WKcQMuG**",
            codeBg = Color.Gray,
            linkColor = Color.Blue,
            mutedColor = Color.DarkGray,
        )
        assertEquals(1, bold.getLinkAnnotations(0, bold.length).size)

        val unsafe = parseInlineMarkdown(
            text = "[点我](javascript:alert(1))",
            codeBg = Color.Gray,
            linkColor = Color.Blue,
            mutedColor = Color.DarkGray,
        )
        assertTrue(unsafe.getLinkAnnotations(0, unsafe.length).isEmpty())
        assertNull(sanitizeHttpUrl("javascript:alert(1)"))
    }
}
