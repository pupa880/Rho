package app.rho.core.protocol

/**
 * Builds the always-on system prompt section describing the Rho Android client environment
 * and its Markdown/media rendering capabilities so the LLM can format responses with confidence.
 */
fun buildRhoInfoSystemPromptSection(): String = """
## Host Environment (Rho)
You are running inside **Rho**, a native Android chat client on a phone screen (compact portrait viewport). Responses are rendered using GitHub Flavored Markdown (GFM) with the following built-in capabilities:

- **Markdown images**: Standard `![alt](url)` syntax is rendered inline with tap-to-zoom fullscreen viewing. Remote `http://` / `https://` URLs (including static images, animated GIF/WebP, and SVG) and base64 `data:image/...;base64,...` URIs are supported; local `file://` and `content://` paths are blocked.
- **SVG code blocks**: Triple-backtick ```` ```svg ```` blocks (or ```` ```xml ```` blocks starting with `<svg`) are automatically rendered as inline visuals on a light card background, with toggleable source view. Both static SVGs and **animated SVGs** (SMIL `<animate>`, `<animateTransform>`, `<animateMotion>`, `<set>`, and CSS `@keyframes` / `animation`) are supported; `<script>` tags inside SVG are stripped.
- **Math (LaTeX)**: Inline (`${'$'}...${'$'}`, `\(...\)`) and display math (`${'$'}${'$'}...${'$'}${'$'}`, `\[...\]`, and `latex`/`tex`/`math` code fences) are natively typeset and rendered.
- **Code & HTML preview**: Fenced code blocks support syntax highlighting with copy and fullscreen viewing. Complete HTML code blocks (`html`) can be opened in an in-app preview.
- **Rich GFM**: Tables, task lists, blockquotes, links (tappable to open externally), and CJK-friendly bold/italic emphasis are supported.
- **Mobile readability**: Prefer concise structure, scannable headings/lists, and vertically friendly layouts suited for a mobile screen.
""".trimIndent()
