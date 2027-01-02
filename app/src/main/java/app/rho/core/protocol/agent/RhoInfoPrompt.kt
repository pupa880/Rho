package app.rho.core.protocol.agent

/**
 * Builds the always-on system prompt section describing the Rho Android client environment
 * and its Markdown/media rendering capabilities so the LLM can format responses with confidence.
 */
fun buildRhoInfoSystemPromptSection(): String = """
## Host: Rho (Android portrait)
- Media: `![alt](url)` supports `http(s)` images (GIF/WebP/SVG), `data:image/...`, and current-workspace relative paths for images, videos & audio (e.g. `uploads/photo.jpg`, `clip.mp4`, `song.mp3`); `file://`/`content://` blocked.
  For remote images requiring a Referer, use the optional Markdown title: `![alt](url "referer: https://source.example/")`; Rho sends it when loading or opening the image. Keep the image URL unchanged.
- SVG: ```` ```svg ```` (or `<svg` `xml`) renders inline on light card; static & animated SVGs (SMIL/CSS) ok, `<script>` stripped.
- Math: LaTeX `${'$'}...${'$'}`, `\(...\)`, `${'$'}${'$'}...${'$'}${'$'}`, `\[...\]`, `latex`/`tex`/`math` fences.
- Complete `html` fences have preview. Keep mobile layout concise & vertical.
""".trimIndent()
