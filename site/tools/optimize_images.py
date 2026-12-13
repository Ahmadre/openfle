#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Turns the static diagram PNGs in docs/images into responsive AVIF and WebP for the site.

The PNGs are 1600 x 900 and up to a few hundred KB; a phone needs a 480-pixel AVIF of a few KB. This writes
site/assets/img/<name>-<width>.{avif,webp} and a manifest that lib/markdown.ts reads to emit a <picture> with the
intrinsic size, so nothing below a picture moves while it loads, and with a placeholder that is on screen in
the first paint.

The placeholder is the picture at 48 pixels as a WebP data URI inside the HTML: no request, no decoder in
JavaScript, the browser's own image decoder does the work. A BlurHash would need its decoder shipped and run
before anything appeared.

    python3 tools/optimize_images.py   # from site/, after docs/images/src/diagrams.py changed a picture

Output is committed. Variants are rewritten only when the source's content hash changed.
"""
from __future__ import annotations

import base64
import hashlib
import io
import json
import pathlib
import sys

from PIL import Image

SITE = pathlib.Path(__file__).resolve().parent.parent
SRC = SITE.parent / "docs" / "images"
OUT = SITE / "assets" / "img"
MANIFEST = OUT / "manifest.json"

# 480 for a phone at 1x, 960 for a phone at 2x or the content column at 1x, 1600 for the column at 2x.
WIDTHS = (480, 960, 1600)
AVIF_Q = 60   # below this the 15-pixel labels in the diagrams start to smear
WEBP_Q = 80
LQIP_WIDTH = 48


def placeholder(img: Image.Image) -> str:
    tiny = img.resize((LQIP_WIDTH, max(1, round(img.height * LQIP_WIDTH / img.width))), Image.LANCZOS)
    buf = io.BytesIO()
    tiny.save(buf, "WEBP", quality=60, method=6)
    return "data:image/webp;base64," + base64.b64encode(buf.getvalue()).decode()


def encode(img: Image.Image, path: pathlib.Path, width: int) -> None:
    scaled = img if width == img.width else img.resize((width, round(img.height * width / img.width)), Image.LANCZOS)
    if path.suffix == ".avif":
        scaled.save(path, "AVIF", quality=AVIF_Q)
    else:
        scaled.save(path, "WEBP", quality=WEBP_Q, method=6)


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    try:
        previous = json.loads(MANIFEST.read_text())
    except (OSError, ValueError):
        previous = {}
    manifest: dict[str, dict] = {}
    written = 0
    for src in sorted(SRC.glob("*-light.png")) + sorted(SRC.glob("*-dark.png")):
        img = Image.open(src).convert("RGB")
        sha = hashlib.sha256(src.read_bytes()).hexdigest()[:16]
        widths = sorted([w for w in WIDTHS if w <= img.width] or [img.width], reverse=True)
        manifest[src.name] = {"w": img.width, "h": img.height, "widths": widths, "lqip": placeholder(img), "sha": sha}
        for width in widths:
            for ext in (".avif", ".webp"):
                dst = OUT / f"{src.stem}-{width}{ext}"
                if dst.exists() and previous.get(src.name, {}).get("sha") == sha:
                    continue
                encode(img, dst, width)
                written += 1
    MANIFEST.write_text(json.dumps(manifest, indent=1, sort_keys=True) + "\n")
    print(f"{len(manifest)} pictures, {written} files written")
    return 0


if __name__ == "__main__":
    sys.exit(main())
