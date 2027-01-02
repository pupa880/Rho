package app.rho.ui

import app.rho.core.protocol.agent.buildRhoInfoSystemPromptSection
import app.rho.core.protocol.widget.buildWidgetSystemPromptSection
import app.rho.core.protocol.widget.parseWidgetFenceMeta
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.isAnimatedSvg
import app.rho.ui.components.markdown.splitMarkdownIntoRenderChunks
import app.rho.ui.components.markdown.wrapSvgForWebView
import app.rho.ui.components.widget.WIDGET_CHARTJS_SCRIPT_URL
import app.rho.ui.components.widget.WIDGET_CSP_POLICY
import app.rho.ui.components.widget.WIDGET_RUNTIME_SCRIPT_URL
import app.rho.ui.components.widget.WidgetThemeTokens
import app.rho.ui.components.widget.buildThemeUpdateScript
import app.rho.ui.components.widget.extractWidgetTitle
import app.rho.ui.components.widget.isAllowedWidgetRequestUrl
import app.rho.ui.components.widget.isExternalWidgetLinkUrl
import app.rho.ui.components.widget.prepareWidgetHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetProtocolAndTemplateTest {

    private val darkTheme = WidgetThemeTokens(
        isDark = true,
        bg = "#141218",
        surface = "#1D1B20",
        surface2 = "#2B2930",
        text = "#E6E0E9",
        textMuted = "#CAC4D0",
        primary = "#D0BCFF",
        onPrimary = "#381E72",
        primaryContainer = "#4F378B",
        onPrimaryContainer = "#EADDFF",
        secondaryContainer = "#4A4458",
        onSecondaryContainer = "#E8DEF8",
        border = "#49454F",
        ok = "#81C995",
        warn = "#FDD663",
        error = "#F2B8B5",
    )

    @Test
    fun parsesWidgetFenceMetadata() {
        val empty = parseWidgetFenceMeta("rho-widget")
        assertEquals("", empty.title)
        assertNull(empty.heightHintDp)

        val full = parseWidgetFenceMeta("""rho-widget title="简谐振动模拟器" height="320"""")
        assertEquals("简谐振动模拟器", full.title)
        assertEquals(320, full.heightHintDp)

        val singleQuotes = parseWidgetFenceMeta("rho-widget title='Bubble Sort' height=480dp")
        assertEquals("Bubble Sort", singleQuotes.title)
        assertEquals(480, singleQuotes.heightHintDp)

        val clampedLow = parseWidgetFenceMeta("rho-widget height=40")
        assertEquals(120, clampedLow.heightHintDp)

        val clampedHigh = parseWidgetFenceMeta("rho-widget height=3000")
        assertEquals(1200, clampedHigh.heightHintDp)
    }

    @Test
    fun splitsRhoWidgetFenceWithoutAffectingHtml() {
        val md = """
            前文说明

            ```rho-widget title="阻尼振动" height="280"
            <div class="card"><input type="range" min="1" max="10"></div>
            ```

            ```html
            <div>plain html</div>
            ```
        """.trimIndent()

        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(3, chunks.size)
        assertTrue(chunks[0] is MarkdownRenderChunk.Prose)

        val widget = chunks[1] as MarkdownRenderChunk.WidgetBlock
        assertEquals("阻尼振动", widget.title)
        assertEquals(280, widget.heightHintDp)
        assertTrue(widget.isClosed)
        assertTrue(widget.code.contains("input type=\"range\""))

        val html = chunks[2] as MarkdownRenderChunk.CodeBlock
        assertEquals("html", html.language)
    }

    @Test
    fun marksUnclosedWidgetFenceAsNotClosed() {
        val md = "```rho-widget title=\"流式中\"\n<div>hello"
        val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
        assertEquals(1, chunks.size)
        val widget = chunks[0] as MarkdownRenderChunk.WidgetBlock
        assertEquals("流式中", widget.title)
        assertFalse(widget.isClosed)
    }

    @Test
    fun wrapsFragmentWithCspThemeBaseStylesAndBridge() {
        val html = prepareWidgetHtml(
            rawContent = "<div class=\"card\"><button class=\"primary\">Run</button></div>",
            theme = darkTheme,
            isInline = true,
        )
        assertTrue(html.contains("<!DOCTYPE html>"))
        assertTrue(html.contains("data-theme=\"dark\""))
        assertTrue(html.contains(WIDGET_CSP_POLICY))
        assertTrue(html.contains(WIDGET_RUNTIME_SCRIPT_URL))
        assertFalse(html.contains(WIDGET_CHARTJS_SCRIPT_URL))
        assertTrue(html.contains("window.html = window.htm.bind(window.preact.h);"))
        assertTrue(html.contains("var __rhoRawUseState = window.preactHooks.useState;"))
        assertTrue(html.contains("var __rhoHooks = Object.assign({}, window.preactHooks, { useState: __rhoUseState });"))
        assertTrue(html.contains("window.hooks = __rhoHooks;"))
        assertTrue(html.contains("window.useState = __rhoHooks.useState;"))
        assertTrue(html.contains("window.__rhoHookValues = __rhoHookValues;"))
        assertTrue(html.contains("window.__rhoNotifyStateChange = scheduleSaveState;"))
        assertTrue(html.contains("onStateChange"))
        assertTrue(html.contains("restoreControlState"))
        assertTrue(html.contains("<div id=\"app\"></div>"))
        assertTrue(html.contains("--primary: #D0BCFF;"))
        assertTrue(html.contains("input[type=\"range\"]"))
        assertTrue(html.contains("label:not(.row):has(input[type=\"number\"])"))
        assertTrue(html.contains("label.row {"))
        assertTrue(html.contains("flex-wrap: wrap;"))
        assertTrue(html.contains("max-width: 100%;"))
        assertTrue(html.contains("white-space: nowrap;"))
        assertTrue(html.contains("table[data-overflow-x]"))
        assertTrue(html.contains(".pill {\n  display: inline-flex;\n  align-items: center;\n  gap: 4px;"))
        assertTrue(html.contains(".seg {"))
        assertTrue(html.contains(".seg[data-scrollable]::before"))
        assertTrue(html.contains(".seg[data-fade-left]::before"))
        assertTrue(html.contains(".seg[data-fade-right]::after"))
        assertTrue(html.contains("updateSegFade"))
        assertTrue(html.contains("updateTableOverflow"))
        assertTrue(html.contains("repeat(auto-fit, minmax(96px, 1fr))"))
        assertTrue(html.contains("background: var(--surface-2);"))
        assertTrue(html.contains("window.__rhoApplyTheme"))
        assertTrue(html.contains("window.readTheme = function()"))
        assertTrue(html.contains("window.setupCanvas = function(canvas)"))
        assertTrue(html.contains("window.rhoWidget"))
        assertTrue(html.contains("button class=\"primary\">Run</button>"))
    }

    @Test
    fun stripsUntrustedCspFromFullDocumentAndInjectsHostCsp() {
        val raw = """
            <!DOCTYPE html>
            <html>
            <head>
            <meta http-equiv="Content-Security-Policy" content="default-src *">
            <title>Custom</title>
            </head>
            <body><p>ok</p></body>
            </html>
        """.trimIndent()
        val prepared = prepareWidgetHtml(rawContent = raw, theme = darkTheme, isInline = false)
        assertFalse(prepared.contains("default-src *"))
        assertTrue(prepared.contains(WIDGET_CSP_POLICY))
        assertTrue(prepared.contains("<title>Custom</title>"))
    }

    @Test
    fun enforcesOfflineRequestAllowList() {
        assertTrue(isAllowedWidgetRequestUrl("https://rho-widget.local/"))
        assertTrue(isAllowedWidgetRequestUrl("about:blank"))
        assertTrue(isAllowedWidgetRequestUrl("data:image/png;base64,abc"))
        assertTrue(isAllowedWidgetRequestUrl("blob:https://rho-widget.local/123"))

        assertFalse(isAllowedWidgetRequestUrl("https://cdn.jsdelivr.net/npm/chart.js"))
        assertFalse(isAllowedWidgetRequestUrl("http://example.com/script.js"))
        assertFalse(isAllowedWidgetRequestUrl("file:///etc/passwd"))
        assertFalse(isAllowedWidgetRequestUrl(null))
        assertFalse(isAllowedWidgetRequestUrl(""))
    }

    @Test
    fun validatesExternalWidgetLinkUrls() {
        assertTrue(isExternalWidgetLinkUrl("https://example.com"))
        assertTrue(isExternalWidgetLinkUrl("http://example.com/path?a=1#b"))
        assertTrue(isExternalWidgetLinkUrl("mailto:test@example.com"))

        assertFalse(isExternalWidgetLinkUrl("javascript:alert(1)"))
        assertFalse(isExternalWidgetLinkUrl("file:///etc/passwd"))
        assertFalse(isExternalWidgetLinkUrl("content://media/external/images/1"))
        assertFalse(isExternalWidgetLinkUrl("intent://scan/#Intent;end"))
        assertFalse(isExternalWidgetLinkUrl("https://"))
        assertFalse(isExternalWidgetLinkUrl("https://example .com"))
        assertFalse(isExternalWidgetLinkUrl("mailto:"))
        assertFalse(isExternalWidgetLinkUrl(null))
        assertFalse(isExternalWidgetLinkUrl(""))
    }

    @Test
    fun buildsRhoInfoPromptDescribingImageAndAnimatedSvgSupport() {
        val prompt = buildRhoInfoSystemPromptSection()
        assertTrue(prompt.contains("Rho"))
        assertTrue(prompt.contains("![alt](url)"))
        assertTrue(prompt.contains("![alt](url \"referer: https://source.example/\")"))
        assertTrue(prompt.contains("```svg"))
        assertTrue(prompt.contains("animated SVGs"))
        assertTrue(prompt.contains("data:image/"))
    }

    @Test
    fun buildsThemeUpdateScriptAndTitleFallback() {
        val script = buildThemeUpdateScript(darkTheme)
        assertTrue(script.contains("window.__rhoApplyTheme"))
        assertTrue(script.contains("\"--primary\":\"#D0BCFF\""))
        assertTrue(script.contains(", true);"))

        assertEquals("围栏标题", extractWidgetTitle("<title>文档标题</title>", fenceTitle = "围栏标题"))
        assertEquals("文档标题", extractWidgetTitle("<title>文档标题</title>", fenceTitle = ""))
        assertEquals("交互演示", extractWidgetTitle("<div>no title</div>", fenceTitle = ""))

        val prompt = buildWidgetSystemPromptSection()
        assertTrue(prompt.contains("rho-widget"))
        assertTrue(prompt.contains("rho-theme-change"))
        assertTrue(prompt.contains("setupCanvas(canvas)"))
        assertTrue(prompt.contains("readTheme()"))
        assertTrue(prompt.contains("Chart.js"))
        assertTrue(prompt.contains("~360×560px"))
        assertTrue(prompt.contains("useState"))
        assertTrue(prompt.contains("render(html`<\${App} />`, document.getElementById('app'));"))
    }

    @Test
    fun lazyInjectsChartJsAndSafelyEscapesInitialState() {
        val chartHtml = prepareWidgetHtml(
            rawContent = "<canvas id='c'></canvas><script>new Chart(document.getElementById('c'), {});</script>",
            theme = darkTheme,
            isInline = true,
            initialStateJson = """{"input:text:q:0":{"t":"text","v":"</script><img src=x>"}}""",
        )
        assertTrue(chartHtml.contains(WIDGET_CHARTJS_SCRIPT_URL))
        assertTrue(chartHtml.contains("window.__rhoInitialState ="))
        assertFalse(chartHtml.contains("</script><img src=x>"))
        assertTrue(chartHtml.contains("""<\/script><img src=x>"""))
    }

    @Test
    fun detectsAnimatedSvgAndWrapsDeclarativelyForWebView() {
        val staticSvg = """<svg viewBox="0 0 100 100"><circle cx="50" cy="50" r="30"/></svg>"""
        val smilSvg = """<svg viewBox="0 0 100 100"><circle cx="50" cy="50" r="10"><animate attributeName="r" from="10" to="40" dur="1s" repeatCount="indefinite"/></circle></svg>"""
        val cssSvg = """<svg viewBox="0 0 100 100"><style>@keyframes spin{to{transform:rotate(360deg)}}</style><rect width="20" height="20"/></svg>"""
        val scriptSvg = """<svg><script>alert(1)</script><circle cx="10" cy="10" r="5"/></svg>"""

        assertFalse(isAnimatedSvg(staticSvg))
        assertTrue(isAnimatedSvg(smilSvg))
        assertTrue(isAnimatedSvg(cssSvg))

        val wrapped = wrapSvgForWebView(scriptSvg)
        assertTrue(wrapped.contains("rho-svg-card"))
        assertFalse(wrapped.contains("<script"))
        assertTrue(wrapped.contains("<circle"))
    }
}
