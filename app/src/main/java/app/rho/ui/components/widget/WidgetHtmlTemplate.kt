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
    return """
<meta http-equiv="Content-Security-Policy" content="$cspPolicy">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
<style id="rho-host-theme">
:root {
${theme.toCssVariablesBlock()}
}
</style>
<style id="rho-host-base">
*, *::before, *::after { box-sizing: border-box; }
html {
  margin: 0;
  padding: 0;
  background: $bodyBg;
  color: var(--text);
  font-family: system-ui, -apple-system, "Segoe UI", Roboto, "Noto Sans SC", sans-serif;
  font-size: 14px;
  line-height: 1.5;
  -webkit-text-size-adjust: 100%;
}
body {
  margin: 0;
  padding: $bodyPadding;
  background: $bodyBg;
  color: var(--text);
  $overflowRule
  -webkit-tap-highlight-color: transparent;
}
h1, h2, h3, h4 { margin: 0 0 8px; line-height: 1.3; font-weight: 600; color: var(--text); }
h1 { font-size: 18px; }
h2 { font-size: 16px; }
h3 { font-size: 14px; }
h4 { font-size: 13px; color: var(--text-muted); }
p { margin: 0 0 8px; }
p:last-child { margin-bottom: 0; }
small, .muted { color: var(--text-muted); font-size: 12px; }
a { color: var(--primary); text-decoration: underline; text-underline-offset: 2px; }
hr { border: none; border-top: 1px solid var(--border); margin: 10px 0; }
code, pre {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  background: var(--surface-2);
  border-radius: 6px;
}
code { padding: 1px 5px; }
pre { padding: 8px 10px; overflow-x: auto; margin: 6px 0; }
svg { max-width: 100%; height: auto; display: block; }
canvas {
  width: 100%;
  max-width: 100%;
  display: block;
  border-radius: var(--radius);
  background: var(--surface-2);
}
canvas[data-interactive], [data-interactive] { touch-action: none; }

/* Pre-styled form controls driven by theme CSS vars */
label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
  color: var(--text-muted);
}
label:not(.row):has(input[type="range"]),
label:not(.row):has(input[type="text"]),
label:not(.row):has(input[type="number"]),
label:not(.row):has(select),
label:not(.row):has(textarea) {
  flex-direction: column;
  align-items: stretch;
  gap: 4px;
}
label.row {
  flex-direction: row;
  align-items: center;
  justify-content: flex-start;
  flex-wrap: wrap;
}
label.row > span { white-space: nowrap; }
label.row > input[type="text"],
label.row > input[type="number"],
label.row > input[type="search"],
label.row > input[type="email"],
label.row > input[type="password"],
label.row > select {
  width: auto;
  min-width: 64px;
  max-width: 100%;
  flex: 0 1 auto;
}
button {
  appearance: none;
  border: 1px solid var(--border);
  background: var(--secondary-container);
  color: var(--on-secondary-container);
  border-radius: 18px;
  padding: 7px 14px;
  min-height: 36px;
  max-width: 100%;
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.25;
  text-align: center;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  white-space: normal;
  overflow-wrap: anywhere;
  transition: opacity 0.15s ease, transform 0.1s ease;
}
button:active { transform: scale(0.97); opacity: 0.9; }
button:disabled { opacity: 0.45; cursor: not-allowed; }
button.primary, .btn-primary {
  background: var(--primary);
  color: var(--on-primary);
  border-color: transparent;
}
button.ghost, .btn-ghost {
  background: transparent;
  color: var(--primary);
  border-color: var(--border);
}

input[type="text"],
input[type="number"],
input[type="search"],
input[type="email"],
input[type="password"],
select,
textarea {
  appearance: none;
  width: 100%;
  min-height: 36px;
  padding: 6px 10px;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
  color: var(--text);
  font: inherit;
  font-size: 13.5px;
  outline: none;
}
input[type="text"]:focus,
input[type="number"]:focus,
input[type="search"]:focus,
select:focus,
textarea:focus {
  border-color: var(--primary);
}
textarea { resize: vertical; min-height: 68px; }
input[type="checkbox"], input[type="radio"] {
  accent-color: var(--primary);
  width: 16px;
  height: 16px;
  margin: 0;
}

/* M3-inspired range slider with generous touch target */
input[type="range"] {
  -webkit-appearance: none;
  appearance: none;
  width: 100%;
  height: 28px;
  margin: 2px 0;
  background: transparent;
  cursor: pointer;
  touch-action: none;
}
input[type="range"]::-webkit-slider-runnable-track {
  height: 6px;
  border-radius: 999px;
  background: var(--surface-2);
  border: 1px solid var(--border);
}
input[type="range"]::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  width: 20px;
  height: 20px;
  margin-top: -8px;
  border-radius: 50%;
  background: var(--primary);
  border: 2px solid var(--bg);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.25);
}

/* Data display */
table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
}
table[data-overflow-x] {
  display: block;
  max-width: 100%;
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
  overscroll-behavior-x: contain;
}
th, td {
  padding: 5px 6px;
  border-bottom: 1px solid var(--border);
  text-align: left;
  vertical-align: middle;
}
th { color: var(--text-muted); font-weight: 500; font-size: 11.5px; white-space: nowrap; }
progress, meter {
  width: 100%;
  height: 8px;
  accent-color: var(--primary);
  border-radius: 999px;
}

/* Compact utility classes */
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  padding: 12px;
}
.stack { display: flex; flex-direction: column; gap: 10px; }
.row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.between { justify-content: space-between; }
.grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(96px, 1fr)); gap: 8px; }
.seg {
  display: flex;
  width: 100%;
  padding: 3px;
  border-radius: 999px;
  background: var(--surface-2);
  border: 1px solid var(--border);
  overflow-x: auto;
  overflow-y: hidden;
  -webkit-overflow-scrolling: touch;
  overscroll-behavior-x: contain;
  scrollbar-width: none;
}
.seg::-webkit-scrollbar { display: none; }
.seg > button {
  flex: 1 0 auto;
  max-width: none;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--text-muted);
  min-height: 32px;
  padding: 4px 10px;
  white-space: nowrap;
  overflow-wrap: normal;
}
.seg > button + button {
  margin-left: 3px;
}
.seg[data-scrollable]::before,
.seg[data-scrollable]::after {
  content: "";
  position: sticky;
  top: 0;
  flex: 0 0 24px;
  width: 24px;
  align-self: stretch;
  pointer-events: none;
  z-index: 2;
  opacity: 0;
  transition: opacity 0.15s ease;
}
.seg[data-scrollable]::before {
  left: -3px;
  margin-right: -24px;
  background: linear-gradient(to right, var(--surface-2) 38%, transparent);
}
.seg[data-scrollable]::after {
  right: -3px;
  margin-left: -24px;
  background: linear-gradient(to left, var(--surface-2) 38%, transparent);
}
.seg[data-fade-left]::before { opacity: 1; }
.seg[data-fade-right]::after { opacity: 1; }
.seg > button.primary, .seg > button.active {
  background: var(--primary);
  color: var(--on-primary);
}
.control { display: flex; flex-direction: column; gap: 4px; }
.num { font-variant-numeric: tabular-nums; font-weight: 600; color: var(--text); }
.pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 12px;
  background: var(--primary-container);
  color: var(--on-primary-container);
}
</style>
<script src="$WIDGET_RUNTIME_SCRIPT_URL"></script>$chartJsTag$initialStateTag
<script id="rho-host-preact">
if (window.preact && window.preactHooks && window.htm) {
  window.hooks = window.hooks || window.preactHooks;
  window.h = window.preact.h;
  window.render = window.preact.render;
  window.Fragment = window.preact.Fragment;
  window.html = window.htm.bind(window.preact.h);
  window.useEffect = window.preactHooks.useEffect;
  window.useMemo = window.preactHooks.useMemo;
  window.useRef = window.preactHooks.useRef;
  window.useCallback = window.preactHooks.useCallback;
  window.useReducer = window.preactHooks.useReducer;

  var __rhoRawUseState = window.preactHooks.useState;
  var __rhoNextHookSlot = 0;
  var __rhoHookValues = Object.create(null);
  window.__rhoHookValues = __rhoHookValues;

  function __rhoCanPersist(v) {
    if (v === null || v === undefined) return true;
    var t = typeof v;
    if (t === 'boolean' || t === 'string') return true;
    if (t === 'number') return isFinite(v);
    if (t !== 'object') return false;
    if (typeof Node !== 'undefined' && v instanceof Node) return false;
    try {
      var s = JSON.stringify(v);
      return typeof s === 'string' && s.length <= 4096;
    } catch (_) {
      return false;
    }
  }

  function __rhoMatchesType(saved, initVal) {
    if (initVal === null || initVal === undefined) return true;
    if (Array.isArray(initVal)) return Array.isArray(saved);
    return typeof saved === typeof initVal;
  }

  window.useState = function(initialState) {
    var slotRef = window.preactHooks.useRef(null);
    var isFirstMount = slotRef.current === null;
    if (isFirstMount) {
      slotRef.current = 'h' + (__rhoNextHookSlot++);
    }
    var slotKey = slotRef.current;
    var pair = __rhoRawUseState(function() {
      var resolvedInit = typeof initialState === 'function' ? initialState() : initialState;
      var savedHooks = window.__rhoInitialState && window.__rhoInitialState.__hooks;
      if (isFirstMount && savedHooks && Object.prototype.hasOwnProperty.call(savedHooks, slotKey)) {
        var restored = savedHooks[slotKey];
        if (__rhoMatchesType(restored, resolvedInit)) {
          __rhoHookValues[slotKey] = restored;
          return restored;
        }
      }
      if (__rhoCanPersist(resolvedInit)) {
        __rhoHookValues[slotKey] = resolvedInit;
      }
      return resolvedInit;
    });
    var rawSet = pair[1];
    var setterRef = window.preactHooks.useRef(null);
    if (!setterRef.current) {
      setterRef.current = function(next) {
        if (typeof next === 'function') {
          rawSet(function(prev) {
            var computed = next(prev);
            if (__rhoCanPersist(computed)) {
              __rhoHookValues[slotKey] = computed;
              if (window.__rhoNotifyStateChange) window.__rhoNotifyStateChange();
            }
            return computed;
          });
        } else {
          if (__rhoCanPersist(next)) {
            __rhoHookValues[slotKey] = next;
            if (window.__rhoNotifyStateChange) window.__rhoNotifyStateChange();
          }
          rawSet(next);
        }
      };
    }
    return [pair[0], setterRef.current];
  };
}
</script>
<script id="rho-host-bridge">
(function() {
  var bridge = window.$WIDGET_JS_BRIDGE_NAME || null;
  var lastHeight = 0;
  var rafId = 0;
  var touchLocked = false;
  var saveStateTimer = 0;
  var isRestoringState = false;

  function controlKey(el, idx) {
    var tag = (el.tagName || '').toLowerCase();
    var type = (el.type || '').toLowerCase();
    var stable = el.id || el.name || '';
    return stable ? (tag + ':' + type + ':' + stable + ':' + idx) : (tag + ':' + type + ':#' + idx);
  }

  function collectControlState() {
    var state = {};
    var hooks = window.__rhoHookValues;
    if (hooks) {
      var hookKeys = Object.keys(hooks);
      if (hookKeys.length > 0) {
        var hooksCopy = {};
        for (var hi = 0; hi < hookKeys.length; hi++) {
          var hk = hookKeys[hi];
          hooksCopy[hk] = hooks[hk];
        }
        state.__hooks = hooksCopy;
      }
    }
    var els = document.querySelectorAll('input, select, textarea');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var type = (el.type || '').toLowerCase();
      if (type === 'password' || type === 'file' || type === 'button' || type === 'submit' || type === 'reset') continue;
      var k = controlKey(el, i);
      if (type === 'checkbox' || type === 'radio') {
        state[k] = { t: type, c: !!el.checked, v: el.value };
      } else {
        state[k] = { t: type || el.tagName.toLowerCase(), v: el.value };
      }
    }
    return state;
  }

  function scheduleSaveState() {
    if (isRestoringState || !bridge || !bridge.onStateChange) return;
    if (saveStateTimer) clearTimeout(saveStateTimer);
    saveStateTimer = setTimeout(function() {
      saveStateTimer = 0;
      try {
        bridge.onStateChange(JSON.stringify(collectControlState()));
      } catch (_) {}
    }, 180);
  }
  window.__rhoNotifyStateChange = scheduleSaveState;

  function setNativeValue(el, value) {
    var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype
      : el.tagName === 'SELECT' ? window.HTMLSelectElement.prototype
      : window.HTMLInputElement.prototype;
    var desc = proto && Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) desc.set.call(el, value);
    else el.value = value;
  }

  function restoreControlState() {
    var saved = window.__rhoInitialState;
    if (!saved || typeof saved !== 'object') return;
    window.__rhoInitialState = null;
    isRestoringState = true;
    try {
      var els = document.querySelectorAll('input, select, textarea');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        var type = (el.type || '').toLowerCase();
        var k = controlKey(el, i);
        var entry = saved[k];
        if (!entry || typeof entry !== 'object') continue;
        var expectedType = type || el.tagName.toLowerCase();
        if (entry.t !== expectedType) continue;
        if (type === 'checkbox' || type === 'radio') {
          if (!!el.checked !== !!entry.c) {
            el.checked = !!entry.c;
            el.dispatchEvent(new Event('change', { bubbles: true }));
          }
        } else if (entry.v !== undefined && String(el.value) !== String(entry.v)) {
          setNativeValue(el, String(entry.v));
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
        }
      }
    } catch (_) {}
    setTimeout(function() { isRestoringState = false; }, 50);
  }

  function updateSegFade(seg) {
    if (!seg) return;
    var maxScroll = seg.scrollWidth - seg.clientWidth;
    if (maxScroll > 2) {
      if (!seg.hasAttribute('data-scrollable')) seg.setAttribute('data-scrollable', '1');
      if (seg.scrollLeft > 2) {
        if (!seg.hasAttribute('data-fade-left')) seg.setAttribute('data-fade-left', '1');
      } else if (seg.hasAttribute('data-fade-left')) {
        seg.removeAttribute('data-fade-left');
      }
      if (seg.scrollLeft < maxScroll - 2) {
        if (!seg.hasAttribute('data-fade-right')) seg.setAttribute('data-fade-right', '1');
      } else if (seg.hasAttribute('data-fade-right')) {
        seg.removeAttribute('data-fade-right');
      }
    } else {
      if (seg.hasAttribute('data-scrollable')) seg.removeAttribute('data-scrollable');
      if (seg.hasAttribute('data-fade-left')) seg.removeAttribute('data-fade-left');
      if (seg.hasAttribute('data-fade-right')) seg.removeAttribute('data-fade-right');
    }
  }

  function hasHorizontalScrollAncestor(el) {
    var p = el.parentElement;
    while (p && p !== document.body && p !== document.documentElement) {
      var ox = getComputedStyle(p).overflowX;
      if (ox === 'auto' || ox === 'scroll') return true;
      p = p.parentElement;
    }
    return false;
  }

  function updateTableOverflow(table) {
    if (!table || hasHorizontalScrollAncestor(table)) {
      if (table && table.hasAttribute('data-overflow-x')) table.removeAttribute('data-overflow-x');
      return;
    }
    var parent = table.parentElement;
    var pcs = parent ? getComputedStyle(parent) : null;
    var padX = pcs ? ((parseFloat(pcs.paddingLeft) || 0) + (parseFloat(pcs.paddingRight) || 0)) : 0;
    var avail = parent ? Math.max(0, parent.clientWidth - padX) : (document.documentElement ? document.documentElement.clientWidth : 0);
    if (!avail) return;
    var overflowing = table.hasAttribute('data-overflow-x')
      ? (table.scrollWidth > table.clientWidth + 2)
      : (table.scrollWidth > avail + 2);
    if (overflowing) {
      if (!table.hasAttribute('data-overflow-x')) table.setAttribute('data-overflow-x', '1');
    } else if (table.hasAttribute('data-overflow-x')) {
      table.removeAttribute('data-overflow-x');
    }
  }

  function updateOverflowHints() {
    var segs = document.querySelectorAll('.seg');
    for (var i = 0; i < segs.length; i++) updateSegFade(segs[i]);
    var tables = document.querySelectorAll('table');
    for (var j = 0; j < tables.length; j++) updateTableOverflow(tables[j]);
  }

  function revealActiveSegButtons() {
    var segs = document.querySelectorAll('.seg');
    for (var i = 0; i < segs.length; i++) {
      var seg = segs[i];
      if (seg.scrollWidth <= seg.clientWidth + 2) continue;
      var activeBtn = seg.querySelector('button.primary, button.active');
      if (!activeBtn) continue;
      var br = activeBtn.getBoundingClientRect();
      var sr = seg.getBoundingClientRect();
      if (br.right > sr.right - 12) {
        seg.scrollLeft += (br.right - sr.right) + 16;
      } else if (br.left < sr.left + 12) {
        seg.scrollLeft = Math.max(0, seg.scrollLeft - (sr.left - br.left) - 16);
      }
      updateSegFade(seg);
    }
  }

  function reportHeight() {
    rafId = 0;
    updateOverflowHints();
    if (!bridge || !bridge.onHeight) return;
    var root = document.documentElement;
    var body = document.body;
    var app = document.getElementById('app');
    var h = 0;
    if (body) {
      var children = body.children;
      for (var i = 0; i < children.length; i++) {
        var child = children[i];
        if (!child || child.tagName === 'SCRIPT' || child.tagName === 'STYLE') continue;
        var cr = child.getBoundingClientRect();
        if (cr.height > 0) {
          var cs = getComputedStyle(child);
          var mb = parseFloat(cs && cs.marginBottom) || 0;
          h = Math.max(h, Math.ceil(cr.bottom + mb));
        }
      }
    }
    if (app) {
      var appRect = app.getBoundingClientRect();
      if (appRect.height > 0) {
        h = Math.max(h, Math.ceil(appRect.bottom));
      }
    }
    if (h <= 0 && body) {
      var bodyRect = body.getBoundingClientRect();
      h = Math.max(Math.ceil(bodyRect.height), body.scrollHeight);
    }
    if (h <= 0 && root) h = root.scrollHeight;
    if (h > 0) {
      var reported = h + 2;
      if (Math.abs(reported - lastHeight) >= 2) {
        lastHeight = reported;
        try { bridge.onHeight(reported); } catch (_) {}
      }
    }
  }

  function scheduleHeight() {
    if (rafId) return;
    rafId = (window.requestAnimationFrame || setTimeout)(reportHeight);
  }

  function setTouchLock(locked) {
    var next = !!locked;
    if (next === touchLocked) return;
    touchLocked = next;
    if (bridge && bridge.onTouchLock) {
      try { bridge.onTouchLock(next); } catch (_) {}
    }
  }

  function isInteractiveTarget(el) {
    while (el && el !== document.body && el !== document.documentElement) {
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'input' && (el.type === 'range' || el.type === 'color')) return true;
      if (el.hasAttribute && el.hasAttribute('data-interactive')) return true;
      el = el.parentElement;
    }
    return false;
  }

  function reportError(message) {
    if (!bridge || !bridge.onError) return;
    try { bridge.onError(String(message || 'Unknown script error').slice(0, 400)); } catch (_) {}
  }

  window.__rhoApplyTheme = function(vars, isDark) {
    var root = document.documentElement;
    if (!root) return;
    root.setAttribute('data-theme', isDark ? 'dark' : 'light');
    root.style.colorScheme = isDark ? 'dark' : 'light';
    // The host reapplies the theme when a pooled WebView is attached to a new card.
    lastHeight = 0;
    scheduleHeight();
    if (vars && typeof vars === 'object') {
      Object.keys(vars).forEach(function(k) { root.style.setProperty(k, vars[k]); });
    }
    try {
      window.dispatchEvent(new CustomEvent('rho-theme-change', { detail: { isDark: !!isDark, vars: vars } }));
    } catch (_) {}
  };

  window.readTheme = function() {
    var cs = getComputedStyle(document.documentElement);
    function g(n) { return (cs.getPropertyValue(n) || '').trim(); }
    return {
      isDark: document.documentElement.getAttribute('data-theme') === 'dark',
      bg: g('--bg'),
      surface: g('--surface'),
      surface2: g('--surface-2'),
      text: g('--text'),
      muted: g('--text-muted'),
      primary: g('--primary'),
      onPrimary: g('--on-primary'),
      primaryContainer: g('--primary-container'),
      onPrimaryContainer: g('--on-primary-container'),
      secondaryContainer: g('--secondary-container'),
      onSecondaryContainer: g('--on-secondary-container'),
      border: g('--border'),
      ok: g('--ok'),
      warn: g('--warn'),
      error: g('--error')
    };
  };

  window.setupCanvas = function(canvas) {
    if (!canvas) return null;
    var dpr = Math.min(2, window.devicePixelRatio || 1);
    var w = canvas.clientWidth;
    var h = canvas.clientHeight;
    if (!w || !h) return null;
    var cw = Math.round(w * dpr);
    var ch = Math.round(h * dpr);
    if (canvas.width !== cw || canvas.height !== ch) {
      canvas.width = cw;
      canvas.height = ch;
    }
    var ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    return { ctx: ctx, w: w, h: h };
  };

  window.rhoWidget = {
    setTouchLock: setTouchLock,
    refreshHeight: scheduleHeight,
    reportError: reportError,
    isDark: function() { return document.documentElement.getAttribute('data-theme') === 'dark'; }
  };

  window.addEventListener('error', function(e) {
    if (e && e.message) reportError(e.message);
  });
  window.addEventListener('unhandledrejection', function(e) {
    var r = e && e.reason;
    reportError(r && (r.message || String(r)));
  });

  document.addEventListener('touchstart', function(e) {
    if (isInteractiveTarget(e.target)) setTouchLock(true);
  }, { passive: true, capture: true });
  document.addEventListener('touchend', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('touchcancel', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('pointerdown', function(e) {
    if (isInteractiveTarget(e.target)) setTouchLock(true);
  }, { passive: true, capture: true });
  document.addEventListener('pointerup', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('pointercancel', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('focusin', function(e) {
    if (bridge && bridge.onEditorFocus && (e.target.matches('input, textarea') || e.target.isContentEditable)) {
      bridge.onEditorFocus();
    }
  }, true);
  document.addEventListener('input', scheduleSaveState, { passive: true, capture: true });
  document.addEventListener('change', scheduleSaveState, { passive: true, capture: true });
  document.addEventListener('scroll', function(e) {
    var target = e.target;
    if (target && target.classList && target.classList.contains('seg')) {
      updateSegFade(target);
    }
  }, { passive: true, capture: true });
  document.addEventListener('click', function(e) {
    var btn = e.target && e.target.closest ? e.target.closest('.seg > button') : null;
    if (!btn) return;
    var seg = btn.parentElement;
    if (!seg || seg.scrollWidth <= seg.clientWidth + 2) return;
    var br = btn.getBoundingClientRect();
    var sr = seg.getBoundingClientRect();
    if (br.right > sr.right - 16) {
      seg.scrollTo({ left: seg.scrollLeft + (br.right - sr.right) + 16, behavior: 'smooth' });
    } else if (br.left < sr.left + 16) {
      seg.scrollTo({ left: Math.max(0, seg.scrollLeft - (sr.left - br.left) - 16), behavior: 'smooth' });
    }
  }, true);
  window.addEventListener('resize', updateOverflowHints);

  window.addEventListener('load', function() {
    setTimeout(function() {
      restoreControlState();
      revealActiveSegButtons();
    }, 30);
    scheduleHeight();
    setTimeout(scheduleHeight, 120);
    setTimeout(scheduleHeight, 400);
    setTimeout(scheduleHeight, 800);
    if (window.ResizeObserver && document.body) {
      try {
        var ro = new ResizeObserver(scheduleHeight);
        ro.observe(document.body);
        var appEl = document.getElementById('app');
        if (appEl) ro.observe(appEl);
      } catch (_) {}
    }
    if (window.MutationObserver && document.body) {
      try {
        new MutationObserver(scheduleHeight).observe(document.body, {
          childList: true,
          subtree: true,
          attributes: true,
          attributeFilter: ['style', 'class', 'open', 'hidden']
        });
      } catch (_) {}
    }
  });
  document.addEventListener('DOMContentLoaded', scheduleHeight);
})();
</script>
""".trimIndent()
}

private fun escapeJsString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")
