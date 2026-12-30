package app.rho.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import app.rho.ui.components.createRhoMarkdownAnnotator
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.RHO_MARKDOWN_PARSER
import app.rho.ui.components.markdown.needsNativeCodeBackground
import app.rho.ui.components.markdown.splitMarkdownIntoRenderChunks
import com.mikepenz.markdown.annotator.DefaultAnnotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.model.DefaultMarkdownAnnotator
import com.mikepenz.markdown.model.DefaultMarkdownAnnotatorConfig
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownCjkAndChunkTest {

    private fun collectStrongTexts(markdown: String): List<String> {
        val root = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(markdown as CharSequence)
        val out = ArrayList<String>()
        fun walk(node: ASTNode) {
            if (node.type == MarkdownElementTypes.STRONG) {
                out.add(markdown.substring(node.startOffset, node.endOffset))
            }
            for (child in node.children) {
                walk(child)
            }
        }
        walk(root)
        return out
    }

    private fun collectEmphTexts(markdown: String): List<String> {
        val root = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(markdown as CharSequence)
        val out = ArrayList<String>()
        fun walk(node: ASTNode) {
            if (node.type == MarkdownElementTypes.EMPH) {
                out.add(markdown.substring(node.startOffset, node.endOffset))
            }
            for (child in node.children) {
                walk(child)
            }
        }
        walk(root)
        return out
    }

    @Test
    fun cjkBoldWithPunctuationParsesAsStrong() {
        val cases = listOf(
            "过搜索可以按**最新发布（`--sort pubdate`）**排序，所以只" to listOf("**最新发布（`--sort pubdate`）**"),
            "这是**「重点」**内容" to listOf("**「重点」**"),
            "**注意：**请查看" to listOf("**注意：**"),
            "**小提示**：`\\,` 用于调整间距" to listOf("**小提示**"),
            "1. **总论：他把 2026 年的一批动作称为“组合拳”**的解释" to listOf("**总论：他把 2026 年的一批动作称为“组合拳”**"),
            "气温 **12.1℃**左右，多云" to listOf("**12.1℃**"),
            "请看**（重要）**说明" to listOf("**（重要）**"),
            "使用**`code`**测试" to listOf("**`code`**"),
            "这是**「重点」**abc和xyz**「结尾」**" to listOf("**「重点」**", "**「结尾」**"),
        )
        for ((md, expected) in cases) {
            assertEquals("Failed for: $md", expected, collectStrongTexts(md))
        }
    }

    @Test
    fun snakeCaseAndMathMultiplyAreNotTreatedAsEmphasis() {
        assertTrue(collectEmphTexts("变量 foo_bar_baz 和 a_b_c 不应斜体").isEmpty())
        assertTrue(collectEmphTexts("计算 2 * 3 * 4 = 24").isEmpty())
    }

    @Test
    fun cjkAndEnglishBoldProduceFontWeightBoldSpans() {
        val sample = """
            1. **纯中文加粗**
            2. **bold text**
            21. **加粗。**后面紧跟汉字
            22. **加粗（括号）**后面紧跟汉字
            23. 前面汉字**（加粗）**
            24. 前面汉字**「加粗」**
            25. **加粗：**说明文字
            45. **中文“弯引号”与"直引号"**
        """.trimIndent()
        val root = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(sample as CharSequence)
        val settings = DefaultAnnotatorSettings(
            linkTextSpanStyle = TextLinkStyles(),
            codeSpanStyle = SpanStyle(),
            highlightSpanStyle = SpanStyle(),
            referenceLinkHandler = ReferenceLinkHandlerImpl(),
            annotator = DefaultMarkdownAnnotator(
                config = DefaultMarkdownAnnotatorConfig(),
                annotate = null,
            ),
        )
        val boldTexts = ArrayList<String>()
        fun walk(node: ASTNode) {
            if (node.type == MarkdownElementTypes.PARAGRAPH) {
                val annotated = buildAnnotatedString {
                    buildMarkdownAnnotatedString(
                        content = sample,
                        node = node,
                        annotatorSettings = settings,
                    )
                }
                annotated.spanStyles
                    .filter { it.item.fontWeight == FontWeight.Bold }
                    .forEach { boldTexts.add(annotated.text.substring(it.start, it.end)) }
                return
            }
            for (child in node.children) walk(child)
        }
        walk(root)
        assertEquals(
            listOf(
                "纯中文加粗",
                "bold text",
                "加粗。",
                "加粗（括号）",
                "（加粗）",
                "「加粗」",
                "加粗：",
                "中文“弯引号”与\"直引号\"",
            ),
            boldTexts,
        )
    }

    @Test
    fun chunkSplitterSeparatesLatexCodeSvgAndProse() {
        val md = """
            # 标题

            前文 ${'$'}E=mc^2${'$'} 说明：

            ```latex
            x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
            ```

            $$\int_{-\infty}^{+\infty} e^{-x^2}\,\mathrm{d}x = \sqrt{\pi}$$

            ```kotlin
            println("hello")
            ```

            ```svg
            <svg viewBox="0 0 10 10"><circle cx="5" cy="5" r="4"/></svg>
            ```

            总结文本。
        """.trimIndent()

        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(6, chunks.size)
        val leadProse = chunks[0] as MarkdownRenderChunk.Prose
        assertTrue(leadProse.markdown.contains("# 标题"))
        assertTrue(leadProse.markdown.contains("前文 ${'$'}E=mc^2${'$'} 说明："))

        val latex1 = chunks[1] as MarkdownRenderChunk.LatexBlock
        assertEquals("latex", latex1.languageLabel)
        assertTrue(latex1.isClosed)
        assertTrue(latex1.code.contains("\\frac"))

        val latex2 = chunks[2] as MarkdownRenderChunk.LatexBlock
        assertEquals("latex", latex2.languageLabel)
        assertTrue(latex2.isClosed)
        assertTrue(latex2.code.contains("\\int"))

        val code = chunks[3] as MarkdownRenderChunk.CodeBlock
        assertEquals("kotlin", code.language)
        assertTrue(code.isClosed)

        val svg = chunks[4] as MarkdownRenderChunk.SvgBlock
        assertTrue(svg.isClosed)

        val tail = chunks[5] as MarkdownRenderChunk.Prose
        assertEquals("总结文本。", tail.markdown)
    }

    @Test
    fun chunkSplitterMarksUnclosedStreamingMathAndCodeAsOpen() {
        val unclosedMath = "推导：\n$$\na + b"
        val chunks1 = splitMarkdownIntoRenderChunks(unclosedMath, useCache = false)
        assertEquals(2, chunks1.size)
        val math = chunks1[1] as MarkdownRenderChunk.LatexBlock
        assertFalse(math.isClosed)
        assertEquals("a + b", math.code)

        val unclosedCode = "示例：\n```python\nprint(1)"
        val chunks2 = splitMarkdownIntoRenderChunks(unclosedCode, useCache = false)
        assertEquals(2, chunks2.size)
        val code = chunks2[1] as MarkdownRenderChunk.CodeBlock
        assertFalse(code.isClosed)
        assertEquals("python", code.language)
    }

    @Test
    fun chunkSplitterMergesConsecutiveProseAcrossBlankLinesForCrossBlockSelection() {
        val md = """
            第一段介绍：

            - 列表项一
            - 列表项二

            ## 小标题

            > 引用文字

            结尾段落。
        """.trimIndent()

        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(1, chunks.size)
        val prose = chunks[0] as MarkdownRenderChunk.Prose
        assertTrue(prose.markdown.contains("第一段介绍："))
        assertTrue(prose.markdown.contains("- 列表项一\n- 列表项二"))
        assertTrue(prose.markdown.contains("## 小标题"))
        assertTrue(prose.markdown.contains("> 引用文字"))
        assertTrue(prose.markdown.contains("结尾段落。"))
    }

    @Test
    fun chunkSplitterOmitsStandaloneReferenceLinkDefinitionChunks() {
        val md = """
            第一段包含 [链接][ref]。

            ```kotlin
            println("sep")
            ```

            末尾段落。

            ```kotlin
            println("sep2")
            ```

            [ref]: https://example.com
        """.trimIndent()

        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(4, chunks.size)
        val first = chunks[0] as MarkdownRenderChunk.Prose
        assertTrue(chunks[1] is MarkdownRenderChunk.CodeBlock)
        val second = chunks[2] as MarkdownRenderChunk.Prose
        assertTrue(chunks[3] is MarkdownRenderChunk.CodeBlock)
        assertTrue(first.markdown.contains("[ref]: https://example.com"))
        assertTrue(second.markdown.contains("末尾段落。"))
        assertTrue(second.markdown.contains("[ref]: https://example.com"))
    }

    @Test
    fun imageBetweenTitleAndCodeSeparatesLayoutsEvenWithoutBlankLines() {
        val title = "**5. 标题保持透明**"
        val image = "![封面](https://example.com/cover.jpg)"
        val caption = "编号 · `BV1Abc123456`"
        val chunks = splitMarkdownIntoRenderChunks("$title\n$image\n$caption", useCache = false)
        assertEquals(
            listOf(
                MarkdownRenderChunk.Prose(title),
                MarkdownRenderChunk.ImageBlock("https://example.com/cover.jpg", "封面"),
                MarkdownRenderChunk.Prose(caption),
            ),
            chunks,
        )

        fun needsNativeBackground(text: String) = RHO_MARKDOWN_PARSER
            .buildMarkdownTreeFromString(text as CharSequence)
            .children.single { it.type == MarkdownElementTypes.PARAGRAPH }
            .needsNativeCodeBackground()

        assertTrue(needsNativeBackground("$title $image **$caption**"))
        assertFalse(needsNativeBackground("$title $caption"))
        assertFalse(needsNativeBackground("$title $image"))
        assertFalse(needsNativeBackground("`$image`"))
    }

    @Test
    fun chunkSplitterSeparatesStandaloneImagesWhileKeepingProseAndInlineImagesIntact() {
        val md = """
            前文段落一

            前文段落二，包含行内图 ![小图标](https://example.com/icon.png) 继续文字。

            ![主图一](https://example.com/1.jpg "referer: https://weibo.com/")
            ![主图二](https://example.com/2.jpg)

            ![引用图][photo]

            并排两图留在正文：
            ![a](https://example.com/a.png) ![b](https://example.com/b.png)

            - 列表内图片 ![item](https://example.com/item.png)

            [photo]: <https://example.com/ref.jpg> "referer: https://m.weibo.cn/"
        """.trimIndent()

        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(5, chunks.size)

        val leadProse = chunks[0] as MarkdownRenderChunk.Prose
        assertTrue(leadProse.markdown.contains("前文段落一"))
        assertTrue(leadProse.markdown.contains("前文段落二，包含行内图"))

        val img1 = chunks[1] as MarkdownRenderChunk.ImageBlock
        assertEquals("https://example.com/1.jpg", img1.url)
        assertEquals("主图一", img1.alt)
        assertEquals("https://weibo.com/", img1.referer)

        val img2 = chunks[2] as MarkdownRenderChunk.ImageBlock
        assertEquals("https://example.com/2.jpg", img2.url)
        assertEquals("主图二", img2.alt)
        assertEquals(null, img2.referer)

        val img3 = chunks[3] as MarkdownRenderChunk.ImageBlock
        assertEquals("https://example.com/ref.jpg", img3.url)
        assertEquals("引用图", img3.alt)
        assertEquals("https://m.weibo.cn/", img3.referer)

        val tailProse = chunks[4] as MarkdownRenderChunk.Prose
        assertTrue(tailProse.markdown.contains("![a](https://example.com/a.png) ![b](https://example.com/b.png)"))
        assertTrue(tailProse.markdown.contains("- 列表内图片"))
    }

    @Test
    fun chunkSplitterKeepsUnresolvedReferenceOrIndentedImagesInProse() {
        val md = """
            ![未定义引用]

                ![缩进代码块](https://example.com/code.png)

            [![外链图](https://example.com/badge.png)](https://example.com)
        """.trimIndent()

        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(1, chunks.size)
        assertTrue(chunks[0] is MarkdownRenderChunk.Prose)
    }

    @Test
    fun inlineCodeAnnotatorPreservesVerbatimSpanTextAndCleanOuterGaps() {
        val codeBg = Color(0xFFCCCCCC)
        val codeStyle = SpanStyle(background = codeBg)
        val annotator = createRhoMarkdownAnnotator(codeStyle)
        val settings = DefaultAnnotatorSettings(
            linkTextSpanStyle = TextLinkStyles(),
            codeSpanStyle = codeStyle,
            highlightSpanStyle = SpanStyle(),
            referenceLinkHandler = ReferenceLinkHandlerImpl(),
            annotator = annotator,
        )

        fun renderParagraph(md: String) = buildAnnotatedString {
            val root = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(md as CharSequence)
            val para = root.children.first { it.type == MarkdownElementTypes.PARAGRAPH }
            buildMarkdownAnnotatedString(content = md, node = para, annotatorSettings = settings)
        }

        val case1 = renderParagraph("标注`Full - Netflix`（意为解锁版）")
        assertEquals("标注 Full - Netflix（意为解锁版）", case1.text)
        val spans1 = case1.spanStyles.filter { it.item.background == codeBg }
        assertEquals(listOf("Full - Netflix"), spans1.map { case1.text.substring(it.start, it.end) })

        val case2 = renderParagraph("使用 `git status` 查看")
        assertEquals("使用 git status 查看", case2.text)
        val spans2 = case2.spanStyles.filter { it.item.background == codeBg }
        assertEquals(listOf("git status"), spans2.map { case2.text.substring(it.start, it.end) })

        val case3 = renderParagraph("`` `quoted` `` 结尾")
        assertEquals("`quoted` 结尾", case3.text)

        val case4 = renderParagraph("链接在这里，格式都是 `https://www.bilibili.com/video/BV号`：")
        assertEquals("链接在这里，格式都是 https://www.bilibili.com/video/BV号：", case4.text)
        val spans4 = case4.spanStyles.filter { it.item.background == codeBg }
        assertEquals(
            listOf("https://www.bilibili.com/video/BV号"),
            spans4.map { case4.text.substring(it.start, it.end) },
        )
        assertTrue(case4.getLinkAnnotations(0, case4.length).isEmpty())

        val case5 = renderParagraph("看 https://example.com，继续")
        assertEquals(1, case5.getLinkAnnotations(0, case5.length).size)
        val link5 = case5.getLinkAnnotations(0, case5.length).single()
        assertEquals("https://example.com", case5.text.substring(link5.start, link5.end))
        val spans3 = case3.spanStyles.filter { it.item.background == codeBg }
        assertEquals(listOf("`quoted`"), spans3.map { case3.text.substring(it.start, it.end) })
    }
}
