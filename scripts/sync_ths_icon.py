#!/usr/bin/env python3
"""Bundle the official Tonghuashun brand symbol; never download assets at runtime."""
from io import BytesIO
from pathlib import Path
from urllib.request import urlopen

from PIL import Image

SOURCE = "https://s.thsi.cn/cd/news-p-fe-app-news-flow-home/home/_next/static/media/organization-logo.69441cfc.png"
TARGET = Path(__file__).resolve().parents[1] / "app/src/main/res/drawable-nodpi/ic_connector_tonghuashun.png"


def main():
    with urlopen(SOURCE, timeout=20) as response:
        logo = Image.open(BytesIO(response.read())).convert("RGBA")
    # Keep the official red playing-card symbol; remove the adjacent wordmark and white canvas.
    symbol = logo.crop((27, 90, 106, 157))
    pixels = []
    for red, green, blue, alpha in symbol.getdata():
        coverage = 255 - min(red, green, blue)
        if coverage == 0:
            pixels.append((0, 0, 0, 0))
        else:
            pixels.append(tuple(round((channel - 255 + coverage) * 255 / coverage) for channel in (red, green, blue)) + (min(alpha, coverage),))
    symbol.putdata(pixels)
    canvas = Image.new("RGBA", (83, 83))
    canvas.paste(symbol, (2, 8))
    TARGET.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(TARGET)
    print(TARGET)


if __name__ == "__main__":
    main()
