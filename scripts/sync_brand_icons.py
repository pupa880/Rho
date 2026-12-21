#!/usr/bin/env python3
"""
Downloads static AI vendor SVGs from @lobehub/icons-static-svg (pinned version)
and converts them into Android VectorDrawable XML files under app/src/main/res/drawable/.

Run manually or via `./gradlew syncBrandIcons` when updating bundled vendor icons.
Icons are committed/checked into res/drawable so normal app builds stay offline-friendly
and zero icon requests happen at runtime.
"""
from __future__ import annotations

import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ICON_PACKAGE_VERSION = "1.107.0"
CDN_BASE = f"https://unpkg.com/@lobehub/icons-static-svg@{ICON_PACKAGE_VERSION}/icons"

# Mapping: local drawable suffix -> lobehub icon filename (without .svg)
# Color variants used where official brands have color marks; monochrome brands follow theme onSurface.
ICONS: dict[str, str] = {
    "deepseek": "deepseek-color",
    "openai": "openai",
    "claude": "claude-color",
    "gemini": "gemini-color",
    "qwen": "qwen-color",
    "zhipu": "zhipu-color",
    "moonshot": "moonshot",
    "openrouter": "openrouter",
    "siliconflow": "siliconcloud-color",
    "grok": "grok",
    "mistral": "mistral-color",
    "meta": "meta-color",
}

NAMED_COLORS: dict[str, str] = {
    "black": "#FF000000",
    "white": "#FFFFFFFF",
    "red": "#FFFF0000",
    "green": "#FF008000",
    "blue": "#FF0000FF",
    "gold": "#FFFFD700",
    "orange": "#FFFFA500",
    "yellow": "#FFFFFF00",
    "purple": "#FF800080",
    "gray": "#FF808080",
    "grey": "#FF808080",
}

# Argument counts per SVG path command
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


def fmt(val: float) -> str:
    s = f"{val:.3f}".rstrip("0").rstrip(".")
    return "0" if s in ("", "-0") else s


def parse_color(value: str | None) -> str | None:
    if not value:
        return None
    v = value.strip()
    if v in ("none", "transparent"):
        return None
    if v.lower() == "currentcolor":
        return "#FF0F172A"
    if v.startswith("#"):
        h = v[1:]
        if len(h) == 3:
            return f"#FF{h[0]*2}{h[1]*2}{h[2]*2}".upper()
        if len(h) == 6:
            return f"#FF{h}".upper()
        if len(h) == 8:
            # CSS #RRGGBBAA -> Android #AARRGGBB
            return f"#{h[6:8]}{h[0:6]}".upper()
    rgb_m = re.match(r"rgba?\(([^)]+)\)", v, re.I)
    if rgb_m:
        parts = [p.strip() for p in rgb_m.group(1).split(",")]
        r, g, b = (int(float(parts[0])), int(float(parts[1])), int(float(parts[2])))
        a = int(round(float(parts[3]) * 255)) if len(parts) > 3 else 255
        return f"#{a:02X}{r:02X}{g:02X}{b:02X}"
    if v.lower() in NAMED_COLORS:
        return NAMED_COLORS[v.lower()]
    print(f"[warn] unknown color '{v}', falling back to #FF0F172A", file=sys.stderr)
    return "#FF0F172A"


def normalize_path_data(d: str) -> str:
    """
    Expands compact SVG path data into strictly whitespace-separated tokens so Android's
    VectorDrawable PathParser never misreads arc flags like `a5 5 0 110 10` as `dx=110`.
    """
    out: list[str] = []
    i = 0
    n = len(d)
    cmd: str | None = None

    def skip_ws_comma():
        nonlocal i
        while i < n and d[i] in " \t\r\n,":
            i += 1

    def read_num() -> str:
        nonlocal i
        skip_ws_comma()
        m = NUM_RE.match(d, i)
        if not m:
            raise ValueError(f"Expected number at pos {i} in path: {d[max(0,i-15):i+25]!r}")
        i = m.end()
        return m.group(0)

    def read_flag() -> str:
        nonlocal i
        skip_ws_comma()
        if i < n and d[i] in ("0", "1"):
            ch = d[i]
            i += 1
            return ch
        raise ValueError(f"Expected arc flag (0/1) at pos {i} in path: {d[max(0,i-15):i+25]!r}")

    while True:
        skip_ws_comma()
        if i >= n:
            break
        ch = d[i]
        if ch.isalpha():
            cmd = ch
            i += 1
            if cmd in ("Z", "z"):
                out.append(cmd)
                cmd = None
                continue
        elif cmd is None:
            raise ValueError(f"Unexpected char '{ch}' at pos {i}")
        elif cmd == "M":
            cmd = "L"
        elif cmd == "m":
            cmd = "l"

        arity = CMD_ARITY[cmd]
        if cmd in ("A", "a"):
            rx = read_num()
            ry = read_num()
            xrot = read_num()
            large_arc = read_flag()
            sweep = read_flag()
            x = read_num()
            y = read_num()
            out.append(f"{cmd} {rx} {ry} {xrot} {large_arc} {sweep} {x} {y}")
        else:
            args = [read_num() for _ in range(arity)]
            out.append(f"{cmd} {' '.join(args)}")

    return " ".join(out)


def parse_style(style: str | None) -> dict[str, str]:
    out: dict[str, str] = {}
    if not style:
        return out
    for part in style.split(";"):
        if ":" in part:
            k, v = part.split(":", 1)
            out[k.strip().lower()] = v.strip()
    return out


def rect_to_path(el: ET.Element) -> str:
    x = float(el.attrib.get("x", 0))
    y = float(el.attrib.get("y", 0))
    w = float(el.attrib.get("width", 0))
    h = float(el.attrib.get("height", 0))
    rx = float(el.attrib.get("rx", el.attrib.get("ry", 0)) or 0)
    ry = float(el.attrib.get("ry", rx) or 0)
    rx = min(rx, w / 2)
    ry = min(ry, h / 2)
    if rx <= 0 or ry <= 0:
        return f"M {fmt(x)} {fmt(y)} h {fmt(w)} v {fmt(h)} h {fmt(-w)} Z"
    return (
        f"M {fmt(x+rx)} {fmt(y)} H {fmt(x+w-rx)} A {fmt(rx)} {fmt(ry)} 0 0 1 {fmt(x+w)} {fmt(y+ry)} "
        f"V {fmt(y+h-ry)} A {fmt(rx)} {fmt(ry)} 0 0 1 {fmt(x+w-rx)} {fmt(y+h)} "
        f"H {fmt(x+rx)} A {fmt(rx)} {fmt(ry)} 0 0 1 {fmt(x)} {fmt(y+h-ry)} "
        f"V {fmt(y+ry)} A {fmt(rx)} {fmt(ry)} 0 0 1 {fmt(x+rx)} {fmt(y)} Z"
    )


def circle_to_path(el: ET.Element) -> str:
    cx = float(el.attrib.get("cx", 0))
    cy = float(el.attrib.get("cy", 0))
    r = float(el.attrib.get("r", 0))
    return f"M {fmt(cx-r)} {fmt(cy)} a {fmt(r)} {fmt(r)} 0 1 0 {fmt(2*r)} 0 a {fmt(r)} {fmt(r)} 0 1 0 {fmt(-2*r)} 0"


def ellipse_to_path(el: ET.Element) -> str:
    cx = float(el.attrib.get("cx", 0))
    cy = float(el.attrib.get("cy", 0))
    rx = float(el.attrib.get("rx", 0))
    ry = float(el.attrib.get("ry", 0))
    return f"M {fmt(cx-rx)} {fmt(cy)} a {fmt(rx)} {fmt(ry)} 0 1 0 {fmt(2*rx)} 0 a {fmt(rx)} {fmt(ry)} 0 1 0 {fmt(-2*rx)} 0"


def poly_to_path(el: ET.Element, close: bool) -> str:
    pts = re.findall(r"-?\d*\.?\d+(?:e[-+]?\d+)?", el.attrib.get("points", ""), re.I)
    if len(pts) < 4:
        return ""
    coords = [(float(pts[i]), float(pts[i + 1])) for i in range(0, len(pts) - 1, 2)]
    d = f"M {fmt(coords[0][0])} {fmt(coords[0][1])}" + "".join(
        f" L {fmt(x)} {fmt(y)}" for x, y in coords[1:]
    )
    return d + (" Z" if close else "")


def collect_gradients(root: ET.Element) -> dict[str, dict]:
    grads: dict[str, dict] = {}
    for el in root.iter():
        tag = strip_ns(el.tag)
        if tag in ("linearGradient", "radialGradient") and "id" in el.attrib:
            gid = el.attrib["id"]
            stops: list[tuple[float, str]] = []
            for child in el:
                if strip_ns(child.tag) == "stop":
                    st = parse_style(child.attrib.get("style"))
                    raw_off = child.attrib.get("offset", "0").strip()
                    off = float(raw_off[:-1]) / 100.0 if raw_off.endswith("%") else float(raw_off)
                    color_str = child.attrib.get("stop-color") or st.get("stop-color") or "#000000"
                    color = parse_color(color_str) or "#FF000000"
                    opacity = float(child.attrib.get("stop-opacity") or st.get("stop-opacity") or 1.0)
                    if opacity < 1.0:
                        a = int(round(opacity * 255))
                        color = f"#{a:02X}{color[3:]}"
                    stops.append((max(0.0, min(1.0, off)), color))
            grads[gid] = {
                "type": "linear" if tag == "linearGradient" else "radial",
                "attrib": dict(el.attrib),
                "stops": stops,
            }
    return grads


def gradient_xml(grad: dict, vw: float, vh: float, attr_name: str) -> str:
    a = grad["attrib"]
    stops = grad["stops"]
    if not stops:
        return ""

    def coord(key: str, default: float, scale: float) -> float:
        raw = a.get(key)
        if not raw:
            return default
        raw = raw.strip()
        if raw.endswith("%"):
            return float(raw[:-1]) / 100.0 * scale
        return float(raw)

    if grad["type"] == "linear":
        is_user = a.get("gradientUnits") == "userSpaceOnUse"
        x1 = coord("x1", 0.0, vw) if is_user else float(a.get("x1", "0").rstrip("%")) / (100.0 if "%" in a.get("x1", "0") else 1.0) * vw
        y1 = coord("y1", 0.0, vh) if is_user else float(a.get("y1", "0").rstrip("%")) / (100.0 if "%" in a.get("y1", "0") else 1.0) * vh
        x2 = coord("x2", vw, vw) if is_user else float(a.get("x2", "1").rstrip("%")) / (100.0 if "%" in a.get("x2", "1") else 1.0) * vw
        y2 = coord("y2", 0.0, vh) if is_user else float(a.get("y2", "0").rstrip("%")) / (100.0 if "%" in a.get("y2", "0") else 1.0) * vh
        inner = (
            f'            <gradient android:type="linear" android:startX="{fmt(x1)}" android:startY="{fmt(y1)}" '
            f'android:endX="{fmt(x2)}" android:endY="{fmt(y2)}">\n'
        )
    else:
        is_user = a.get("gradientUnits") == "userSpaceOnUse"
        cx = coord("cx", vw / 2, vw) if is_user else float(a.get("cx", "0.5").rstrip("%")) / (100.0 if "%" in a.get("cx", "0.5") else 1.0) * vw
        cy = coord("cy", vh / 2, vh) if is_user else float(a.get("cy", "0.5").rstrip("%")) / (100.0 if "%" in a.get("cy", "0.5") else 1.0) * vh
        r_default = max(vw, vh) / 2
        r = coord("r", r_default, max(vw, vh)) if is_user else float(a.get("r", "0.5").rstrip("%")) / (100.0 if "%" in a.get("r", "0.5") else 1.0) * max(vw, vh)
        r = max(r, 0.01)
        inner = (
            f'            <gradient android:type="radial" android:centerX="{fmt(cx)}" android:centerY="{fmt(cy)}" '
            f'android:gradientRadius="{fmt(r)}">\n'
        )
    for off, color in stops:
        inner += f'                <item android:offset="{fmt(off)}" android:color="{color}" />\n'
    inner += "            </gradient>"
    return f'        <aapt:attr name="{attr_name}">\n{inner}\n        </aapt:attr>\n'


def svg_to_vector_drawable(svg_text: str) -> str:
    root = ET.fromstring(svg_text)
    vb = root.attrib.get("viewBox")
    if vb:
        parts = [float(p) for p in re.split(r"[\s,]+", vb.strip())]
        min_x, min_y, vw, vh = parts[0], parts[1], parts[2], parts[3]
    else:
        min_x, min_y = 0.0, 0.0
        vw = float(re.sub(r"[^0-9.]", "", root.attrib.get("width", "24")) or 24)
        vh = float(re.sub(r"[^0-9.]", "", root.attrib.get("height", "24")) or 24)

    grads = collect_gradients(root)
    paths_xml: list[str] = []
    uses_aapt = False

    def walk(el: ET.Element, inherited: dict[str, str]):
        nonlocal uses_aapt
        tag = strip_ns(el.tag)
        if tag in ("defs", "title", "desc", "metadata", "clipPath", "mask", "style"):
            return

        st = parse_style(el.attrib.get("style"))
        attrs = dict(inherited)
        for k in ("fill", "fill-opacity", "fill-rule", "clip-rule", "stroke", "stroke-width", "stroke-opacity", "stroke-linecap", "stroke-linejoin", "opacity"):
            if k in el.attrib:
                attrs[k] = el.attrib[k]
            if k in st:
                attrs[k] = st[k]

        path_data = None
        if tag == "path":
            raw_d = el.attrib.get("d")
            path_data = normalize_path_data(raw_d) if raw_d else None
        elif tag == "rect":
            path_data = rect_to_path(el)
        elif tag == "circle":
            path_data = circle_to_path(el)
        elif tag == "ellipse":
            path_data = ellipse_to_path(el)
        elif tag == "polygon":
            path_data = poly_to_path(el, close=True)
        elif tag == "polyline":
            path_data = poly_to_path(el, close=False)

        if path_data:
            raw_fill = attrs.get("fill", "#000000").strip()
            raw_stroke = attrs.get("stroke", "none").strip()
            aapt_blocks: list[str] = []
            xml_attrs: list[str] = [f'android:pathData="{path_data.strip()}"']

            op = float(attrs.get("opacity", 1.0) or 1.0)

            fill_url = re.match(r"url\(#([^)]+)\)", raw_fill)
            if fill_url and fill_url.group(1) in grads:
                uses_aapt = True
                aapt_blocks.append(gradient_xml(grads[fill_url.group(1)], vw, vh, "android:fillColor"))
            else:
                fc = parse_color(raw_fill)
                if fc:
                    xml_attrs.append(f'android:fillColor="{fc}"')

            fo = float(attrs.get("fill-opacity", 1.0) or 1.0) * op
            if fo < 0.999:
                xml_attrs.append(f'android:fillAlpha="{fmt(fo)}"')

            rule = attrs.get("fill-rule", attrs.get("clip-rule", "")).lower()
            if rule == "evenodd":
                xml_attrs.append('android:fillType="evenOdd"')

            stroke_url = re.match(r"url\(#([^)]+)\)", raw_stroke)
            if stroke_url and stroke_url.group(1) in grads:
                uses_aapt = True
                aapt_blocks.append(gradient_xml(grads[stroke_url.group(1)], vw, vh, "android:strokeColor"))
            else:
                sc = parse_color(raw_stroke)
                if sc:
                    xml_attrs.append(f'android:strokeColor="{sc}"')

            if raw_stroke not in ("none", "transparent", ""):
                sw = attrs.get("stroke-width", "1").replace("px", "").strip()
                xml_attrs.append(f'android:strokeWidth="{sw}"')
                so = float(attrs.get("stroke-opacity", 1.0) or 1.0) * op
                if so < 0.999:
                    xml_attrs.append(f'android:strokeAlpha="{fmt(so)}"')
                if "stroke-linecap" in attrs:
                    xml_attrs.append(f'android:strokeLineCap="{attrs["stroke-linecap"]}"')
                if "stroke-linejoin" in attrs:
                    xml_attrs.append(f'android:strokeLineJoin="{attrs["stroke-linejoin"]}"')

            attr_str = "\n        ".join(xml_attrs)
            if aapt_blocks:
                paths_xml.append(f"    <path\n        {attr_str}>\n{''.join(aapt_blocks)}    </path>")
            else:
                paths_xml.append(f"    <path\n        {attr_str} />")

        for child in el:
            walk(child, attrs)

    walk(root, {})

    header_aapt = '\n    xmlns:aapt="http://schemas.android.com/aapt"' if uses_aapt else ""
    body = "\n".join(paths_xml)
    if min_x != 0.0 or min_y != 0.0:
        body = f'    <group android:translateX="{fmt(-min_x)}" android:translateY="{fmt(-min_y)}">\n{body}\n    </group>'

    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"'
        f'{header_aapt}\n'
        '    android:width="24dp"\n'
        '    android:height="24dp"\n'
        f'    android:viewportWidth="{fmt(vw)}"\n'
        f'    android:viewportHeight="{fmt(vh)}">\n'
        f"{body}\n"
        "</vector>\n"
    )


def main() -> int:
    repo_root = Path(__file__).resolve().parent.parent
    out_dir = repo_root / "app" / "src" / "main" / "res" / "drawable"
    out_dir.mkdir(parents=True, exist_ok=True)
    skip_existing = "--if-missing" in sys.argv

    ok = 0
    for name, remote in ICONS.items():
        target = out_dir / f"ic_brand_{name}.xml"
        if skip_existing and target.exists():
            ok += 1
            continue
        url = f"{CDN_BASE}/{remote}.svg"
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=20) as resp:
                svg_text = resp.read().decode("utf-8")
            xml_text = svg_to_vector_drawable(svg_text)
            target.write_text(xml_text, encoding="utf-8")
            print(f"[ok] {name} <- {remote}.svg")
            ok += 1
        except Exception as exc:
            print(f"[warn] {name} failed ({url}): {exc}", file=sys.stderr)
    return 0 if ok > 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
