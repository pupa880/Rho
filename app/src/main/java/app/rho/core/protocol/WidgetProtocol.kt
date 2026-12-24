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
## Widgets (`rho-widget`)
For interactive demos/calculators/charts, emit ```` ```rho-widget title="..." ```` (plain text otherwise). Pre-injected: `<div id="app"></div>`, Preact+hooks+htm:
```rho-widget title="T"
<script>
function App(){const[n,s]=useState(5);return html`<input type="range" value=${'$'}{n} onInput=${'$'}{e=>s(+e.target.value)}/>`;}
render(html`<${'$'}{App} />`, document.getElementById('app'));
</script>
```
Globals: `html`,`render`,`h`,`Fragment`,`useState`/`useEffect`/`useMemo`/`useRef`/`useCallback`/`useReducer`,`setupCanvas(canvas)`,`readTheme()`,`Chart`(Chart.js 4.6).
UI (~360×560px, vertical): styled `button`(`.primary`/`.ghost`),`input`,`select`,`table`,`progress`,`code`,`canvas`; classes `.card`,`.stack`,`.row`,`.grid`,`.seg`,`.num`,`.muted`,`.pill`.
Theme vars: `--bg`,`--surface`,`--surface-2`,`--text`,`--text-muted`,`--primary`,`--on-primary`,`--primary-container`,`--on-primary-container`,`--secondary-container`,`--on-secondary-container`,`--border`,`--ok`,`--warn`,`--error`,`--radius`; event `rho-theme-change`.
Offline inline; `data-interactive` on draggable `<canvas>`; compute in JS; keep concise.
""".trimIndent()
