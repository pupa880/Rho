#!/usr/bin/env python3
"""
Downloads static Lucide SVGs from lucide-static (pinned version) and generates
Compose ImageVector declarations in app/src/main/java/app/rho/ui/icons/LucideVectors.kt.

Icons are committed into source so normal builds remain 100% offline-safe and
zero icon requests happen at runtime.
"""
from __future__ import annotations

import concurrent.futures
import math
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

LUCIDE_VERSION = "1.96.0"
CDN_BASE = f"https://unpkg.com/lucide-static@{LUCIDE_VERSION}/icons"
STROKE_WIDTH = 1.85

# (lucide_kebab_name, kotlin_property_name, auto_mirror)
ICONS: list[tuple[str, str, bool]] = [
    # Navigation & chrome
    ("arrow-left", "ArrowLeft", True),
    ("chevron-right", "ChevronRight", True),
    ("chevron-left", "ChevronLeft", True),
    ("chevron-down", "ChevronDown", False),
    ("chevrons-up-down", "ChevronsUpDown", False),
    ("chevrons-down-up", "ChevronsDownUp", False),
    ("menu", "Menu", False),
    ("ellipsis-vertical", "EllipsisVertical", False),
    ("external-link", "ExternalLink", True),
    ("maximize-2", "Maximize2", False),
    # Common actions
    ("plus", "Plus", False),
    ("x", "X", False),
    ("check", "Check", False),
    ("copy", "Copy", False),
    ("pencil", "Pencil", False),
    ("trash-2", "Trash2", False),
    ("brush-cleaning", "BrushCleaning", False),
    ("refresh-cw", "RefreshCw", False),
    ("rotate-ccw", "RotateCcw", True),
    ("search", "Search", False),
    ("share-2", "Share2", False),
    ("download", "Download", False),
    ("cloud-download", "CloudDownload", False),
    ("upload", "Upload", False),
    ("arrow-up-down", "ArrowUpDown", False),
    ("send-horizontal", "SendHorizontal", True),
    ("square", "Square", False),
    ("play", "Play", False),
    ("pause", "Pause", False),
    ("square-pen", "SquarePen", False),
    ("eye", "Eye", False),
    ("eye-off", "EyeOff", False),
    # Status & time
    ("circle-check", "CircleCheck", False),
    ("circle-alert", "CircleAlert", False),
    ("triangle-alert", "TriangleAlert", False),
    ("info", "Info", False),
    ("circle-question-mark", "CircleQuestionMark", True),
    ("history", "History", False),
    ("clock", "Clock", False),
    ("bell", "Bell", False),
    # AI, Agent, tools & domain
    ("sparkles", "Sparkles", False),
    ("sliders-horizontal", "SlidersHorizontal", False),
    ("brain", "Brain", False),
    ("wrench", "Wrench", False),
    ("cpu", "Cpu", False),
    ("waypoints", "Waypoints", False),
    ("plug", "Plug", False),
    ("smartphone", "Smartphone", False),
    ("globe", "Globe", False),
    ("terminal", "Terminal", False),
    ("code-xml", "CodeXml", False),
    ("layout-grid", "LayoutGrid", False),
    ("sigma", "Sigma", False),
    ("scroll-text", "ScrollText", False),
    ("wrap-text", "WrapText", True),
    # Files & media
    ("folder", "Folder", False),
    ("folder-open", "FolderOpen", False),
    ("file", "File", False),
    ("file-text", "FileText", False),
    ("file-audio", "FileAudio", False),
    ("file-archive", "FileArchive", False),
    ("paperclip", "Paperclip", False),
    ("camera", "Camera", False),
    ("images", "Images", False),
    ("image", "Image", False),
    ("scan-search", "ScanSearch", False),
    ("image-off", "ImageOff", False),
    ("video", "Video", False),
    ("link", "Link", False),
    # Settings, account & security
    ("settings", "Settings", False),
    ("contrast", "Contrast", False),
    ("sun", "Sun", False),
    ("moon", "Moon", False),
    ("hard-drive", "HardDrive", False),
    ("chart-column", "ChartColumn", False),
    ("coins", "Coins", False),
    ("shield-check", "ShieldCheck", False),
    ("lock", "Lock", False),
    ("key-round", "KeyRound", False),
    ("log-in", "LogIn", True),
    ("log-out", "LogOut", True),
    ("user", "User", False),
    ("message-square", "MessageSquare", False),
    ("qr-code", "QrCode", False),
    ("notebook-text", "NotebookText", False),
]

CMD_ARITY: dict[str, int] = {
    "M": 2, "m": 2,
    "L": 2, "l": 2,
    "H": 1, "h": 1,
    "V": 1, "v": 1,
    "C": 6, "c": 6,
    "S": 4, "s": 4,
    "Q": 4, "q": 4,
    "T": 2, "t": 2,
    "A": 7, "a": 7,
    "Z": 0, "z": 0,
}

NUM_RE = re.compile(r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?")


def strip_ns(tag: str) -> str:
    return tag.split("}", 1)[-1] if "}" in tag else tag


def f(v: float) -> str:
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    if s in ("", "-0"):
        s = "0"
    return f"{s}f"


def parse_path_commands(d: str) -> list[str]:
    """Converts an SVG path `d` string into Compose PathBuilder DSL statements."""
    stmts: list[str] = []
    i = 0
    n = len(d)
    cmd: str | None = None

    def skip():
        nonlocal i
        while i < n and d[i] in " \t\r\n,":
            i += 1

    def read_num() -> float:
        nonlocal i
        skip()
        m = NUM_RE.match(d, i)
        if not m:
            raise ValueError(f"Expected number at {i} in {d!r}")
        i = m.end()
        return float(m.group(0))

    def read_flag() -> bool:
        nonlocal i
        skip()
        if i < n and d[i] in ("0", "1"):
            val = d[i] == "1"
            i += 1
            return val
        raise ValueError(f"Expected flag at {i} in {d!r}")

    while True:
        skip()
        if i >= n:
            break
        ch = d[i]
        if ch.isalpha():
            cmd = ch
            i += 1
            if cmd in ("Z", "z"):
                stmts.append("close()")
                cmd = None
                continue
        elif cmd is None:
            raise ValueError(f"Unexpected char {ch!r} at {i} in {d!r}")
        elif cmd == "M":
            cmd = "L"
        elif cmd == "m":
            cmd = "l"

        if cmd == "M":
            x, y = read_num(), read_num()
            stmts.append(f"moveTo({f(x)}, {f(y)})")
        elif cmd == "m":
            dx, dy = read_num(), read_num()
            stmts.append(f"moveToRelative({f(dx)}, {f(dy)})")
        elif cmd == "L":
            x, y = read_num(), read_num()
            stmts.append(f"lineTo({f(x)}, {f(y)})")
        elif cmd == "l":
            dx, dy = read_num(), read_num()
            stmts.append(f"lineToRelative({f(dx)}, {f(dy)})")
        elif cmd == "H":
            x = read_num()
            stmts.append(f"horizontalLineTo({f(x)})")
        elif cmd == "h":
            dx = read_num()
            stmts.append(f"horizontalLineToRelative({f(dx)})")
        elif cmd == "V":
            y = read_num()
            stmts.append(f"verticalLineTo({f(y)})")
        elif cmd == "v":
            dy = read_num()
            stmts.append(f"verticalLineToRelative({f(dy)})")
        elif cmd == "C":
            vals = [read_num() for _ in range(6)]
            stmts.append("curveTo(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "c":
            vals = [read_num() for _ in range(6)]
            stmts.append("curveToRelative(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "S":
            vals = [read_num() for _ in range(4)]
            stmts.append("reflectiveCurveTo(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "s":
            vals = [read_num() for _ in range(4)]
            stmts.append("reflectiveCurveToRelative(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "Q":
            vals = [read_num() for _ in range(4)]
            stmts.append("quadTo(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "q":
            vals = [read_num() for _ in range(4)]
            stmts.append("quadToRelative(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "T":
            vals = [read_num() for _ in range(2)]
            stmts.append("reflectiveQuadTo(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd == "t":
            vals = [read_num() for _ in range(2)]
            stmts.append("reflectiveQuadToRelative(" + ", ".join(f(v) for v in vals) + ")")
        elif cmd in ("A", "a"):
            rx = read_num()
            ry = read_num()
            theta = read_num()
            large_arc = "true" if read_flag() else "false"
            sweep = "true" if read_flag() else "false"
            x = read_num()
            y = read_num()
            fn = "arcTo" if cmd == "A" else "arcToRelative"
            stmts.append(f"{fn}({f(rx)}, {f(ry)}, {f(theta)}, {large_arc}, {sweep}, {f(x)}, {f(y)})")
        else:
            raise ValueError(f"Unsupported SVG command {cmd!r}")

    return stmts


def element_to_stmts(el: ET.Element) -> list[str]:
    tag = strip_ns(el.tag)
    if tag == "path":
        return parse_path_commands(el.attrib["d"])
    if tag == "line":
        x1 = float(el.attrib.get("x1", 0))
        y1 = float(el.attrib.get("y1", 0))
        x2 = float(el.attrib.get("x2", 0))
        y2 = float(el.attrib.get("y2", 0))
        return [f"moveTo({f(x1)}, {f(y1)})", f"lineTo({f(x2)}, {f(y2)})"]
    if tag == "circle":
        cx = float(el.attrib.get("cx", 0))
        cy = float(el.attrib.get("cy", 0))
        r = float(el.attrib.get("r", 0))
        return [
            f"moveTo({f(cx - r)}, {f(cy)})",
            f"arcToRelative({f(r)}, {f(r)}, 0f, true, false, {f(2 * r)}, 0f)",
            f"arcToRelative({f(r)}, {f(r)}, 0f, true, false, {f(-2 * r)}, 0f)",
        ]
    if tag == "ellipse":
        cx = float(el.attrib.get("cx", 0))
        cy = float(el.attrib.get("cy", 0))
        rx = float(el.attrib.get("rx", 0))
        ry = float(el.attrib.get("ry", 0))
        return [
            f"moveTo({f(cx - rx)}, {f(cy)})",
            f"arcToRelative({f(rx)}, {f(ry)}, 0f, true, false, {f(2 * rx)}, 0f)",
            f"arcToRelative({f(rx)}, {f(ry)}, 0f, true, false, {f(-2 * rx)}, 0f)",
        ]
    if tag == "rect":
        x = float(el.attrib.get("x", 0))
        y = float(el.attrib.get("y", 0))
        w = float(el.attrib.get("width", 0))
        h = float(el.attrib.get("height", 0))
        rx = float(el.attrib.get("rx", el.attrib.get("ry", 0)) or 0)
        ry = float(el.attrib.get("ry", rx) or 0)
        rx = min(rx, w / 2)
        ry = min(ry, h / 2)
        if rx <= 0 or ry <= 0:
            return [
                f"moveTo({f(x)}, {f(y)})",
                f"horizontalLineToRelative({f(w)})",
                f"verticalLineToRelative({f(h)})",
                f"horizontalLineToRelative({f(-w)})",
                "close()",
            ]
        return [
            f"moveTo({f(x + rx)}, {f(y)})",
            f"horizontalLineTo({f(x + w - rx)})",
            f"arcTo({f(rx)}, {f(ry)}, 0f, false, true, {f(x + w)}, {f(y + ry)})",
            f"verticalLineTo({f(y + h - ry)})",
            f"arcTo({f(rx)}, {f(ry)}, 0f, false, true, {f(x + w - rx)}, {f(y + h)})",
            f"horizontalLineTo({f(x + rx)})",
            f"arcTo({f(rx)}, {f(ry)}, 0f, false, true, {f(x)}, {f(y + h - ry)})",
            f"verticalLineTo({f(y + ry)})",
            f"arcTo({f(rx)}, {f(ry)}, 0f, false, true, {f(x + rx)}, {f(y)})",
            "close()",
        ]
    if tag in ("polyline", "polygon"):
        pts = [float(p) for p in NUM_RE.findall(el.attrib.get("points", ""))]
        if len(pts) < 4:
            return []
        stmts = [f"moveTo({f(pts[0])}, {f(pts[1])})"]
        for idx in range(2, len(pts) - 1, 2):
            stmts.append(f"lineTo({f(pts[idx])}, {f(pts[idx + 1])})")
        if tag == "polygon":
            stmts.append("close()")
        return stmts
    return []


def fetch_svg(lucide_name: str) -> str:
    url = f"{CDN_BASE}/{lucide_name}.svg"
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=20) as resp:
        return resp.read().decode("utf-8")


def build_icon_code(lucide_name: str, prop_name: str, auto_mirror: bool, svg_text: str) -> str:
    root = ET.fromstring(svg_text)
    all_paths: list[list[str]] = []
    for child in root:
        stmts = element_to_stmts(child)
        if stmts:
            all_paths.append(stmts)
    if not all_paths:
        raise ValueError(f"No drawable primitives found in {lucide_name}.svg")

    lines = [
        f"    val {prop_name}: ImageVector by lazy {{",
        f'        lucideIcon(name = "{prop_name}", autoMirror = {"true" if auto_mirror else "false"}) {{',
    ]
    for stmts in all_paths:
        lines.append("            strokePath {")
        for s in stmts:
            lines.append(f"                {s}")
        lines.append("            }")
    lines.append("        }")
    lines.append("    }")
    return "\n".join(lines)


def main() -> int:
    repo_root = Path(__file__).resolve().parent.parent
    out_file = repo_root / "app" / "src" / "main" / "java" / "app" / "rho" / "ui" / "icons" / "LucideVectors.kt"
    out_file.parent.mkdir(parents=True, exist_ok=True)

    svgs: dict[str, str] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
        futures = {pool.submit(fetch_svg, name): name for name, _, _ in ICONS}
        for fut in concurrent.futures.as_completed(futures):
            name = futures[fut]
            svgs[name] = fut.result()

    icon_blocks = [
        build_icon_code(lucide_name, prop_name, auto_mirror, svgs[lucide_name])
        for lucide_name, prop_name, auto_mirror in ICONS
    ]

    header = f"""// Generated by scripts/sync_lucide_icons.py from lucide-static@{LUCIDE_VERSION} (ISC License).
// Do not edit by hand; update scripts/sync_lucide_icons.py and re-run instead.
package app.rho.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

private val LucideStrokeBrush = SolidColor(Color.Black)
internal const val LUCIDE_STROKE_WIDTH = {STROKE_WIDTH}f

private inline fun lucideIcon(
    name: String,
    autoMirror: Boolean = false,
    block: ImageVector.Builder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = "Lucide.$name",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
    autoMirror = autoMirror,
).apply(block).build()

private inline fun ImageVector.Builder.strokePath(
    pathBuilder: PathBuilder.() -> Unit,
) {{
    path(
        fill = null,
        stroke = LucideStrokeBrush,
        strokeLineWidth = LUCIDE_STROKE_WIDTH,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = pathBuilder,
    )
}}

internal object LucideVectors {{
"""
    footer = "\n}\n"
    out_file.write_text(header + "\n\n".join(icon_blocks) + footer, encoding="utf-8")
    print(f"[ok] Generated {len(ICONS)} Lucide icons -> {out_file}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
