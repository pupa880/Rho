package app.rho.core.protocol

/** Fence language tag for inline interactive visualization widgets. */
const val WIDGET_FENCE_LANGUAGE: String = "rho-widget"

private val WIDGET_ATTR_RE = Regex("""([a-zA-Z_][\w-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
private const val MIN_HEIGHT_HINT_DP = 120
private const val MAX_HEIGHT_HINT_DP = 1200

data class WidgetFenceMeta(
    val title: String = "",
    val heightHintDp: Int? = null,
)

/**
 * Parses optional metadata from a `rho-widget` code fence info string, e.g.:
 * `rho-widget title="简谐振动模拟器" height="320"`
 */
fun parseWidgetFenceMeta(info: String): WidgetFenceMeta {
    val trimmed = info.trim()
    val wsIndex = trimmed.indexOfFirst { it == ' ' || it == '\t' }
    if (wsIndex < 0) return WidgetFenceMeta()
    val afterLang = trimmed.substring(wsIndex + 1).trim()
    if (afterLang.isEmpty()) return WidgetFenceMeta()

    var title = ""
    var heightHintDp: Int? = null
    for (match in WIDGET_ATTR_RE.findAll(afterLang)) {
        val key = match.groupValues[1].lowercase()
        val value = match.groupValues[2]
            .ifEmpty { match.groupValues[3] }
            .ifEmpty { match.groupValues[4] }
            .trim()
        when (key) {
            "title" -> if (value.isNotEmpty()) title = value
            "height" -> heightHintDp = value
                .removeSuffix("dp")
                .removeSuffix("px")
                .toIntOrNull()
                ?.coerceIn(MIN_HEIGHT_HINT_DP, MAX_HEIGHT_HINT_DP)
        }
    }
    return WidgetFenceMeta(title = title, heightHintDp = heightHintDp)
}

/**
 * Builds the concise system prompt section teaching the LLM when and how to emit
 * inline interactive `rho-widget` blocks using the offline-bundled Preact + htm runtime.
 */
fun buildWidgetSystemPromptSection(): String = """
## Inline Interactive Visualization (`rho-widget`)
When an interactive visual or live chart clearly aids understanding (physics/math simulations, algorithm animations, calculators, interactive charts), emit a triple-backtick Markdown code fence starting with ```` ```rho-widget ```` directly in your reply; answer ordinary Q&A with plain text.

Wrap the widget in triple backticks (```` ```rho-widget title="..." ```` ... ```` ``` ````) exactly as shown below. The host pre-injects `<div id="app"></div>` and the offline `preact + hooks + htm` runtime; call the globals directly and write templates with ``html`...` ``:
```rho-widget title="Short Title"
<script>
function App() {
  const [n, setN] = useState(5);
  return html`<div class="card stack">
    <label><span>Value</span><span class="num">${'$'}{n}</span></label>
    <input type="range" min="1" max="10" value=${'$'}{n} onInput=${'$'}{(e) => setN(+e.target.value)} />
  </div>`;
}
render(html`<${'$'}{App} />`, document.getElementById('app'));
</script>
```

- **Pre-injected globals (call directly)**: `html`, `render`, `h`, `Fragment`, `useState`, `useEffect`, `useMemo`, `useRef`, `useCallback`, `useReducer`, `setupCanvas(canvas)` (DPR-aware resize & clear, returns `{ctx,w,h}`), `readTheme()`. For standard line/bar/pie/scatter/radar charts, use the offline-bundled **`Chart` (Chart.js 4.6)** (auto-loaded when `Chart` appears in code).
- **Pre-styled elements & mobile layout**: `button` (`.primary`/`.ghost`), `input`, `select`, `textarea`, `label`, `table`, `progress`, `code`, `canvas` already carry full default styles. Lay out vertically for a phone screen (~360×560px) with natural auto-height: place controls next to the visual or metric they drive, and put secondary breakdowns below. Layout classes: `.card`, `.stack`, `.row`, `.grid` (equal-width columns), `.seg` (full-width segmented bar). Text classes: `.num`, `.muted`, `.pill`.
- **Theme variables**: `--bg`, `--surface`, `--surface-2`, `--text`, `--text-muted`, `--primary`, `--on-primary`, `--primary-container`, `--on-primary-container`, `--secondary-container`, `--on-secondary-container`, `--border`, `--ok`, `--warn`, `--error`, `--radius` (listen to `rho-theme-change` on `window` to repaint Canvas on live theme switches).
- **Runtime conventions**: Keep all HTML, CSS, SVG, Canvas, data, and JS self-contained offline inline. Add `data-interactive` to draggable `<canvas>` elements. Compute numerical values in JS, briefly note the formula, and keep code concise.
""".trimIndent()
