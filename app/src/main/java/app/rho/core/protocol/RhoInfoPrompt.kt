package app.rho.core.protocol

/**
 * Builds the always-on system prompt section describing the Rho Android client environment
 * and its Markdown/media rendering capabilities so the LLM can format responses with confidence.
 */
fun buildRhoInfoSystemPromptSection(): String = """
## Host: Rho (Android portrait)
GFM rendering capabilities:
- **Images**: `![alt](url)` supports `http(s)://` (GIF/WebP/SVG) and `data:image/...;base64,...`; `file://` and `content://` are blocked.
- **SVG**: ```` ```svg ```` blocks (or ```` ```xml ```` starting with `<svg`) render inline on a light card; static and animated SVGs (SMIL, CSS `@keyframes`) supported, `<script>` stripped.
- **Math**: LaTeX inline (`${'$'}...${'$'}`, `\(...\)`) and display (`${'$'}${'$'}...${'$'}${'$'}`, `\[...\]`, `latex`/`tex`/`math` fences).
- **HTML & layout**: Complete `html` fences have in-app preview. Prefer concise, vertically friendly mobile formatting.
""".trimIndent()
