package app.rho.ui.components.widget

import app.rho.ui.components.extractHtmlTitle
import java.util.Locale

const val WIDGET_BASE_URL: String = "https://rho-widget.local/"
const val PREVIEW_BASE_URL: String = "https://rho.local/"
const val WIDGET_RUNTIME_SCRIPT_URL: String = "https://rho-widget.local/__rho__/preact-htm.min.js"
const val WIDGET_CHARTJS_SCRIPT_URL: String = "https://rho-widget.local/__rho__/chart.umd.min.js"
const val WIDGET_JS_BRIDGE_NAME: String = "RhoWidgetBridge"

/**
 * Strict offline CSP that still permits same-origin virtual host (`https://rho-widget.local`),
 * allowing sandboxed conversation workspace files (audio, video, images, JSON) to load safely
 * while blocking external network access, forms, and iframes.
 */
const val WIDGET_CSP_POLICY: String =
    "default-src 'none'; script-src 'unsafe-inline' https://rho-widget.local; " +
        "style-src 'unsafe-inline' https://rho-widget.local; " +
        "img-src https://rho-widget.local data: blob:; " +
        "media-src https://rho-widget.local data: blob:; " +
        "font-src https://rho-widget.local data:; " +
        "connect-src https://rho-widget.local data: blob:; " +
        "form-action 'none'; frame-src 'none'; base-uri 'none';"

/**
 * Network-capable CSP used when the user selects ALLOW or ASK so external HTTP(S) requests
 * reach [android.webkit.WebViewClient.shouldInterceptRequest], where Rho enforces the active
 * network permission policy (allow immediately or prompt before loading).
 */
const val WIDGET_NETWORK_CSP_POLICY: String =
    "default-src 'none'; script-src 'unsafe-inline' https://rho-widget.local https: http:; " +
        "style-src 'unsafe-inline' https://rho-widget.local https: http:; " +
        "img-src https://rho-widget.local https: http: data: blob:; " +
        "media-src https://rho-widget.local https: http: data: blob:; " +
        "font-src https://rho-widget.local https: http: data:; " +
        "connect-src https://rho-widget.local https: http: data: blob:; " +
        "form-action 'none'; frame-src 'none'; base-uri 'none';"

fun buildWidgetCspPolicy(allowExternalNetworkInCsp: Boolean): String =
    if (allowExternalNetworkInCsp) WIDGET_NETWORK_CSP_POLICY else WIDGET_CSP_POLICY

data class WidgetThemeTokens(
    val isDark: Boolean,
    val bg: String,
    val surface: String,
    val surface2: String,
    val text: String,
    val textMuted: String,
    val primary: String,
    val onPrimary: String,
    val primaryContainer: String,
    val onPrimaryContainer: String,
    val secondaryContainer: String,
    val onSecondaryContainer: String,
    val border: String,
    val ok: String,
    val warn: String,
    val error: String,
) {
    fun toCssVariablesBlock(): String = buildString {
        appendLine("color-scheme: ${if (isDark) "dark" else "light"};")
        appendLine("--bg: $bg;")
        appendLine("--surface: $surface;")
        appendLine("--surface-2: $surface2;")
        appendLine("--text: $text;")
        appendLine("--text-muted: $textMuted;")
        appendLine("--primary: $primary;")
        appendLine("--on-primary: $onPrimary;")
        appendLine("--primary-container: $primaryContainer;")
        appendLine("--on-primary-container: $onPrimaryContainer;")
        appendLine("--secondary-container: $secondaryContainer;")
        appendLine("--on-secondary-container: $onSecondaryContainer;")
        appendLine("--border: $border;")
        appendLine("--ok: $ok;")
        appendLine("--warn: $warn;")
        appendLine("--error: $error;")
        append("--radius: 12px;")
    }

    fun toJsonObject(): String = buildString {
        append('{')
        appendJsonEntry("--bg", bg); append(',')
        appendJsonEntry("--surface", surface); append(',')
        appendJsonEntry("--surface-2", surface2); append(',')
        appendJsonEntry("--text", text); append(',')
        appendJsonEntry("--text-muted", textMuted); append(',')
        appendJsonEntry("--primary", primary); append(',')
        appendJsonEntry("--on-primary", onPrimary); append(',')
        appendJsonEntry("--primary-container", primaryContainer); append(',')
        appendJsonEntry("--on-primary-container", onPrimaryContainer); append(',')
        appendJsonEntry("--secondary-container", secondaryContainer); append(',')
        appendJsonEntry("--on-secondary-container", onSecondaryContainer); append(',')
        appendJsonEntry("--border", border); append(',')
        appendJsonEntry("--ok", ok); append(',')
        appendJsonEntry("--warn", warn); append(',')
        appendJsonEntry("--error", error)
        append('}')
    }

    private fun StringBuilder.appendJsonEntry(key: String, value: String) {
        append('"').append(key).append("\":\"").append(escapeJsString(value)).append('"')
    }
}

private val HEAD_OPEN_RE = Regex("""<head[^>]*>""", RegexOption.IGNORE_CASE)
private val HTML_OPEN_RE = Regex("""<html[^>]*>""", RegexOption.IGNORE_CASE)
private val META_CSP_RE = Regex("""<meta\s+[^>]*http-equiv\s*=\s*["']content-security-policy["']""", RegexOption.IGNORE_CASE)
private val APP_CONTAINER_RE = Regex("""\bid\s*=\s*["']app["']""", RegexOption.IGNORE_CASE)
private val CHART_USAGE_RE = Regex("""\bChart\b""")
private val SCRIPT_CLOSE_RE = Regex("""</script""", RegexOption.IGNORE_CASE)

/** Resolves the display title for a widget: fence title -> HTML `<title>` -> default. */
fun extractWidgetTitle(rawContent: String, fenceTitle: String = "", fallback: String = "交互演示"): String {
    val cleanFence = fenceTitle.trim()
    if (cleanFence.isNotEmpty()) return cleanFence
    return extractHtmlTitle(rawContent, fallback = fallback)
}

/** Allows only offline virtual base URL and inline data/blob schemes. */
fun isAllowedWidgetRequestUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.trim().lowercase(Locale.ROOT)
    return lower == "about:blank" ||
        lower.startsWith(WIDGET_BASE_URL) ||
        lower.startsWith("data:") ||
        lower.startsWith("blob:")
}

/**
 * Generates JavaScript that swaps theme CSS variables in-place with zero WebView reload
 * and notifies Canvas/SVG widgets via a `rho-theme-change` CustomEvent.
 */
fun buildThemeUpdateScript(theme: WidgetThemeTokens): String =
    "window.__rhoApplyTheme && window.__rhoApplyTheme(${theme.toJsonObject()}, ${theme.isDark});"

internal data class WidgetPage(
    val code: String,
    val theme: WidgetThemeTokens,
    val state: String?,
    val allowExternalNetworkInCsp: Boolean = false,
) {
    fun prepare() = prepareWidgetHtml(
        rawContent = code,
        theme = theme,
        initialStateJson = state,
        allowExternalNetworkInCsp = allowExternalNetworkInCsp,
    )
}

/**
 * Wraps a model-emitted `rho-widget` HTML fragment (or injects into a full HTML document)
 * with host CSP, M3-inspired pre-styled form controls & layout helpers,
 * live theme CSS variables, and the thin host bridge runtime.
 */
fun prepareWidgetHtml(
    rawContent: String,
    theme: WidgetThemeTokens,
    isInline: Boolean = true,
    initialStateJson: String? = null,
    allowExternalNetworkInCsp: Boolean = false,
): String {
    val includeChartJs = CHART_USAGE_RE.containsMatchIn(rawContent)
    val headInjection = buildHostHeadInjection(
        theme = theme,
        isInline = isInline,
        includeChartJs = includeChartJs,
        initialStateJson = initialStateJson,
        allowExternalNetworkInCsp = allowExternalNetworkInCsp,
    )
    val trimmed = rawContent.trimStart()
    val hasDocRoot = trimmed.startsWith("<!doctype", ignoreCase = true) ||
        HTML_OPEN_RE.containsMatchIn(rawContent)

    if (!hasDocRoot) {
        val bodyContent = if (APP_CONTAINER_RE.containsMatchIn(rawContent)) {
            rawContent
        } else {
            "<div id=\"app\"></div>\n$rawContent"
        }
        return """
            <!DOCTYPE html>
            <html lang="zh-CN" data-theme="${if (theme.isDark) "dark" else "light"}">
            <head>
            <meta charset="UTF-8">
            $headInjection
            </head>
            <body>
            $bodyContent
            </body>
            </html>
        """.trimIndent()
    }

    // Strip any model-supplied CSP meta tag so the host policy is always authoritative.
    val sanitized = if (META_CSP_RE.containsMatchIn(rawContent)) {
        rawContent.replace(Regex("""<meta\s+[^>]*http-equiv\s*=\s*["']content-security-policy["'][^>]*>""", RegexOption.IGNORE_CASE), "")
    } else {
        rawContent
    }
    val headMatch = HEAD_OPEN_RE.find(sanitized)
    if (headMatch != null) {
        val insertAt = headMatch.range.last + 1
        return sanitized.substring(0, insertAt) + "\n" + headInjection + "\n" + sanitized.substring(insertAt)
    }
    val htmlMatch = HTML_OPEN_RE.find(sanitized)
    if (htmlMatch != null) {
        val insertAt = htmlMatch.range.last + 1
        return sanitized.substring(0, insertAt) + "\n<head>\n" + headInjection + "\n</head>\n" + sanitized.substring(insertAt)
    }
    return headInjection + "\n" + sanitized
}

private fun buildHostHeadInjection(
    theme: WidgetThemeTokens,
    isInline: Boolean,
    includeChartJs: Boolean,
    initialStateJson: String?,
    allowExternalNetworkInCsp: Boolean,
): String {
    // Always paint html/body with var(--bg) rather than `transparent`: under `color-scheme: dark`,
    // Android Chromium paints its opaque dark canvas (#121212) behind transparent roots, overriding
    // WebView.setBackgroundColor and leaving a visible dark box inside elevated surfaces.
    val bodyBg = "var(--bg)"
    val bodyPadding = if (isInline) "0" else "16px"
    val overflowRule = if (isInline) "overflow-x: hidden; overflow-y: hidden;" else "overflow-x: hidden;"
    val chartJsTag = if (includeChartJs) "\n<script src=\"$WIDGET_CHARTJS_SCRIPT_URL\"></script>" else ""
    val safeInitialState = initialStateJson
        ?.trim()
        ?.takeIf { it.startsWith("{") && it.endsWith("}") }
        ?.replace(SCRIPT_CLOSE_RE) { "<\\/script" }
    val initialStateTag = if (safeInitialState != null) {
        "\n<script id=\"rho-host-state\">window.__rhoInitialState = $safeInitialState;</script>"
    } else {
        ""
    }
    val cspPolicy = buildWidgetCspPolicy(allowExternalNetworkInCsp)
    val baseCss = buildWidgetHostBaseCss(bodyBg = bodyBg, bodyPadding = bodyPadding, overflowRule = overflowRule)
    val preactShimJs = buildWidgetPreactShimJs()
    val bridgeJs = buildWidgetBridgeJs(WIDGET_JS_BRIDGE_NAME)
    return """
<meta http-equiv="Content-Security-Policy" content="$cspPolicy">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
<style id="rho-host-theme">
:root {
${theme.toCssVariablesBlock()}
}
</style>
<style id="rho-host-base">
$baseCss
</style>
<script src="$WIDGET_RUNTIME_SCRIPT_URL"></script>$chartJsTag$initialStateTag
<script id="rho-host-preact">
$preactShimJs
</script>
<script id="rho-host-bridge">
$bridgeJs
</script>
""".trimIndent()
}

private fun escapeJsString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")
