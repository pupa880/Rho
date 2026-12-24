package app.rho.core.protocol

/**
 * Builds the always-on system prompt section describing the Rho Android client environment
 * and its Markdown/media rendering capabilities so the LLM can format responses with confidence.
 */
fun buildRhoInfoSystemPromptSection(): String = """
## Host: Rho (Android portrait)
- Images: `![alt](url)` supports `http(s)` (GIF/WebP/SVG) & `data:image/...`; `file://`/`content://` blocked.
- SVG: ```` ```svg ```` (or `<svg` `xml`) renders inline on light card; static & animated SVGs (SMIL/CSS) ok, `<script>` stripped.
- Math: LaTeX `${'$'}...${'$'}`, `\(...\)`, `${'$'}${'$'}...${'$'}${'$'}`, `\[...\]`, `latex`/`tex`/`math` fences.
- Complete `html` fences have preview. Keep mobile layout concise & vertical.
""".trimIndent()
