package app.rho.ui.components.widget

/**
 * Base M3-inspired stylesheet injected into every `rho-widget` document.
 * Driven exclusively by host CSS variables (`--bg`, `--surface`, `--surface-2`, etc.)
 * so live theme switches require zero WebView reload.
 */
internal fun buildWidgetHostBaseCss(
    bodyBg: String,
    bodyPadding: String,
    overflowRule: String,
): String = """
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
""".trimIndent()
