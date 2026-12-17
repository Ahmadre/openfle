#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Builds the OpenFLE logo: a honeycomb of fields, the centre one encrypted.

Usage: python3 logo.py <out-dir>
Writes the mark as SVG (light and dark), the mark with the wordmark as PNG (light and dark) and a favicon PNG.
Needs rsvg-convert and the font Inter for the wordmark.
"""
import math
import os
import subprocess
import sys

COLORS = {  # black or white for the fields and "Open", hinata honey for the encrypted field and "FLE"; no blue
    "light": dict(field="#000000", sealed="#D9A032", word="#000000", accent="#B9831F"),
    "dark": dict(field="#FFFFFF", sealed="#D9A032", word="#FFFFFF", accent="#D9A032"),
}


def hexagon(cx, cy, r):
    """A flat-topped hexagon with rounded corners, as a path."""
    pts = [(cx + r * math.cos(math.radians(60 * k)), cy + r * math.sin(math.radians(60 * k))) for k in range(6)]
    return "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in pts) + " Z"


def mark(c, cx=128, cy=128, r=34, stroke=3.5):
    """Seven fields: six plaintext fields as outlines around one encrypted field with a keyhole.

    The outlines are thin like the approved draft; the favicon passes a heavier stroke so they survive 64 pixels.
    """
    gap = 8
    d = math.sqrt(3) * r + gap
    parts = []
    for k in range(6):
        a = math.radians(30 + 60 * k)
        parts.append(f'<path d="{hexagon(cx + d * math.cos(a), cy + d * math.sin(a), r - stroke / 2)}" '
                     f'fill="none" stroke="{c["field"]}" stroke-width="{stroke}" stroke-linejoin="round"/>')
    # the keyhole, a round head and a tapering stem, is cut out of the encrypted field: the background shows through
    parts.append(f'<mask id="keyhole" maskUnits="userSpaceOnUse" x="0" y="0" width="256" height="256">'
                 f'<rect width="256" height="256" fill="#FFFFFF"/>'
                 f'<circle cx="{cx}" cy="{cy - 7}" r="9" fill="#000000"/>'
                 f'<path d="M{cx - 4.5},{cy - 3} L{cx + 4.5},{cy - 3} L{cx + 7.5},{cy + 17} Q{cx + 8},{cy + 20} '
                 f'{cx + 5},{cy + 20} L{cx - 5},{cy + 20} Q{cx - 8},{cy + 20} {cx - 7.5},{cy + 17} Z" '
                 f'fill="#000000"/></mask>')
    # the encrypted field ends exactly where the outlines of the others end, so every gap is the same
    parts.append(f'<path d="{hexagon(cx, cy, r - stroke / 2)}" fill="{c["sealed"]}" stroke="{c["sealed"]}" '
                 f'stroke-width="{stroke}" stroke-linejoin="round" mask="url(#keyhole)"/>')
    return "".join(parts)


def mark_svg(theme, stroke=3.5):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256" viewBox="0 0 256 256">'
            f'<title>OpenFLE</title>{mark(COLORS[theme], stroke=stroke)}</svg>')


def favicon_svg():
    """The dark mark on a dark tile, so the tab icon shows on light and dark browser chrome alike."""
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256" viewBox="0 0 256 256">'
            f'<title>OpenFLE</title><rect width="256" height="256" rx="56" fill="#131119"/>'
            f'<g transform="translate(128 128) scale(1.12) translate(-128 -128)">{mark(COLORS["dark"], stroke=8)}</g></svg>')


def lockup_svg(theme):
    c = COLORS[theme]
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="760" height="256" viewBox="0 0 760 256">'
            f'<title>OpenFLE</title>{mark(c)}'
            f'<text x="262" y="160" font-family="Inter" font-size="104" font-weight="700" letter-spacing="-2" '
            f'fill="{c["word"]}">Open<tspan fill="{c["accent"]}">FLE</tspan></text></svg>')


def render(svg, path, width):
    src = path + ".tmp.svg"
    with open(src, "w") as f:
        f.write(svg)
    env = dict(os.environ, PANGOCAIRO_BACKEND="fc")
    subprocess.run(["rsvg-convert", "-w", str(width), "-o", path, src], check=True, env=env)
    os.remove(src)


def main():
    out = os.path.abspath(sys.argv[1])
    os.makedirs(out, exist_ok=True)
    for theme in COLORS:
        with open(os.path.join(out, f"openfle-mark-{theme}.svg"), "w") as f:
            f.write(mark_svg(theme))
        render(mark_svg(theme), os.path.join(out, f"openfle-mark-{theme}.png"), 512)
        render(lockup_svg(theme), os.path.join(out, f"openfle-logo-{theme}.png"), 1520)
    render(favicon_svg(), os.path.join(out, "favicon.png"), 64)


if __name__ == "__main__":
    main()
