#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Builds the documentation pictures of OpenFLE: a static PNG per theme and an animated GIF.

Usage: python3 diagrams.py <out-dir> [--static] [--only=<name>,<name>] [--video-dir=<dir>] [--no-gif]
The GIF is light (README and docs on GitHub). --video-dir also writes <name>-<theme>.mp4 (H.264) for both
themes, which the documentation site in site/ plays.
Needs rsvg-convert (librsvg), ffmpeg and gifsicle on the PATH, and the fonts Inter and JetBrains Mono.
Every picture is a function of time; the static PNG shows the whole picture at once.
"""
import math
import os
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from xml.sax.saxutils import escape

W, H = 1600, 900
FRAME = 0.03     # seconds per frame: 3/100 s, about 33 frames per second
SANS = "Inter"
MONO = "JetBrains Mono"

THEMES = {  # the hinata palette (hinata-app/lib/core/theme), adopted as OpenFLE's colours on 2026-12-13
    "light": dict(bg="#F4F3EF", dot="#E4E2DA", ink="#23223F", muted="#4F4E62", line="#DCDAD2", card="#FFFFFF",
                  shadow="#1E1C3A", plain="#2D2B55", plain_soft="#ECEAF6", cipher="#7A5410", cipher_soft="#F3E9D2",
                  key="#22704E", key_soft="#E4F2EC", header="#4F4E62", nonce="#7046A8", tag="#B23A32", ok="#22704E",
                  boundary="#9F9DB3", nonce_soft="#F1EBFA", tag_soft="#FBE7E4"),
    "dark": dict(bg="#131119", dot="#1F1D29", ink="#ECEBF3", muted="#A8A6C2", line="#2E2D3B", card="#1C1B25",
                 shadow="#000000", plain="#B8B4EE", plain_soft="#272138", cipher="#D9A032", cipher_soft="#2E2716",
                 key="#4CC28E", key_soft="#16291F", header="#C9C6DC", nonce="#C7A6EE", tag="#EC7F77", ok="#4CC28E",
                 boundary="#4A4858", nonce_soft="#2A2140", tag_soft="#3A1C1A"),
}

# The stored value of "ada@example.com", as docs/format-1.md lays it out.
SEGMENTS = [("header", "header", 5), ("key", "data key id", 16), ("nonce", "nonce", 24),
            ("cipher", "ciphertext", 15), ("tag", "tag", 16)]
VALUE = "ada@example.com"
GLYPHS = "9f3ac07be15d42a8"


# ---------------------------------------------------------------- helpers

def ease(p):
    p = max(0.0, min(1.0, p))
    return 4 * p ** 3 if p < 0.5 else 1 - (-2 * p + 2) ** 3 / 2


def span(t, start, end):
    """Progress 0..1 of t within [start, end]."""
    return max(0.0, min(1.0, (t - start) / (end - start)))


def lerp(a, b, p):
    return a + (b - a) * p


def scrambled(text, p):
    """The text with its first p share of characters turned into hex glyphs."""
    n = int(round(len(text) * p))
    return "".join(GLYPHS[(i * 7 + 3) % len(GLYPHS)] for i in range(n)) + text[n:]


class Svg:
    def __init__(self, theme):
        self.t = THEMES[theme]
        self.parts = []

    def c(self, key):
        return self.t.get(key, key)

    def add(self, s):
        self.parts.append(s)

    def text(self, x, y, s, size=22, weight=400, fill="ink", anchor="start", font=SANS, op=1.0):
        if op <= 0:
            return
        self.add(f'<text x="{x:.1f}" y="{y:.1f}" font-family="{font}" font-size="{size}" font-weight="{weight}" '
                 f'fill="{self.c(fill)}" text-anchor="{anchor}" xml:space="preserve" opacity="{op:.3f}">{escape(s)}</text>')

    def rect(self, x, y, w, h, fill="card", stroke=None, r=18, sw=2, op=1.0, shadow=False, dash=None):
        if op <= 0:
            return
        st = f' stroke="{self.c(stroke)}" stroke-width="{sw}"' if stroke else ""
        da = f' stroke-dasharray="{dash}"' if dash else ""
        fl = ' filter="url(#shadow)"' if shadow else ""
        self.add(f'<rect x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}" rx="{r}" fill="{self.c(fill)}"'
                 f'{st}{da}{fl} opacity="{op:.3f}"/>')

    def key_icon(self, x, y, color="key", op=1.0, scale=1.0):
        if op <= 0:
            return
        c = self.c(color)
        self.add(f'<g transform="translate({x:.1f},{y:.1f}) scale({scale})" opacity="{op:.3f}">'
                 f'<circle cx="0" cy="0" r="9" fill="none" stroke="{c}" stroke-width="3.5"/>'
                 f'<path d="M9,0 h20 M23,0 v7 M29,0 v9" stroke="{c}" stroke-width="3.5" stroke-linecap="round" '
                 f'fill="none"/></g>')

    def lock(self, x, y, color="cipher", open_=0.0, op=1.0):
        """A padlock; open_ lifts the shackle from 0 (closed) to 1 (open)."""
        if op <= 0:
            return
        c = self.c(color)
        lift = 7 * open_
        # the left leg stays in the body; opening lifts the shackle and frees the right leg
        self.add(f'<g opacity="{op:.3f}"><path d="M{x - 7:.1f},{y - 1:.1f} v{-8 - lift:.1f} a7,7 0 0 1 14,0 '
                 f'v{8 + lift - (lift + 3) * open_:.1f}" fill="none" stroke="{c}" stroke-width="3" '
                 f'stroke-linecap="round"/>'
                 f'<rect x="{x - 10:.1f}" y="{y - 3:.1f}" width="20" height="16" rx="4" fill="{c}"/></g>')

    def circle(self, x, y, r, fill="card", stroke=None, sw=2, op=1.0):
        if op <= 0:
            return
        st = f' stroke="{self.c(stroke)}" stroke-width="{sw}"' if stroke else ""
        self.add(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r}" fill="{self.c(fill)}"{st} opacity="{op:.3f}"/>')

    def cross(self, x, y, color="tag", op=1.0, size=7):
        if op <= 0:
            return
        self.add(f'<path d="M{x - size},{y - size} L{x + size},{y + size} M{x + size},{y - size} L{x - size},{y + size}" '
                 f'stroke="{self.c(color)}" stroke-width="3.5" stroke-linecap="round" opacity="{op:.3f}"/>')

    def bracket(self, x1, x2, y, color, op=1.0):
        """A bracket under a byte range: ticks up at both ends."""
        if op <= 0:
            return
        self.add(f'<path d="M{x1:.1f},{y - 14} v14 H{x2:.1f} v-14" fill="none" stroke="{self.c(color)}" '
                 f'stroke-width="3" stroke-linejoin="round" stroke-linecap="round" opacity="{op:.3f}"/>')

    def check(self, x, y, color="ok", op=1.0):
        if op <= 0:
            return
        self.add(f'<path d="M{x - 9},{y} l6,7 l12,-14" fill="none" stroke="{self.c(color)}" stroke-width="4" '
                 f'stroke-linecap="round" stroke-linejoin="round" opacity="{op:.3f}"/>')

    def chip(self, x, y, label, fill, soft, w=None, op=1.0, size=20):
        """A rounded value chip centred on (x, y)."""
        if op <= 0:
            return
        w = w or (len(label) * size * 0.62 + 36)
        self.rect(x - w / 2, y - 22, w, 44, fill=soft, stroke=fill, r=22, sw=2, op=op, shadow=True)
        self.text(x, y + 7, label, size=size, weight=600, fill=fill, anchor="middle", font=MONO, op=op)

    def svg(self):
        t = self.t
        dots = (f'<pattern id="dots" width="32" height="32" patternUnits="userSpaceOnUse">'
                f'<circle cx="2" cy="2" r="1.6" fill="{t["dot"]}"/></pattern>')
        shadow = (f'<filter id="shadow" x="-20%" y="-20%" width="140%" height="160%">'
                  f'<feDropShadow dx="0" dy="6" stdDeviation="9" flood-color="{t["shadow"]}" '
                  f'flood-opacity="0.10"/></filter>')
        return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">'
                f'<defs>{dots}{shadow}</defs><rect width="{W}" height="{H}" fill="{t["bg"]}"/>'
                f'<rect width="{W}" height="{H}" fill="url(#dots)"/>' + "".join(self.parts) + "</svg>")


# ---------------------------------------------------------------- picture 1: writing and reading

APP = (100, 290, 450, 260)
LENS = (800, 425)
MASTER = (650, 180, 300, 62)
DB = (1080, 150, 460, 440)
KEYS = (1110, 205, 400, 92)
DOC = (1110, 330, 400, 230)
STRIP = (100, 700, 1400, 46)
EMAIL_ROW_Y = 515

PHASES = [  # start, end, caption
    (0.6, 3.0, "Spring Data hands the value of an annotated field to OpenFLE."),
    (3.0, 6.4, "The data key comes from openfle_keys, wrapped. The master key unwraps it in memory."),
    (6.4, 9.6, "XAES-256-GCM encrypts the value with a fresh nonce; header and field name are authenticated."),
    (9.6, 11.8, "MongoDB stores 76 bytes of subtype 0x80. The plaintext never leaves the application."),
    (11.8, 14.0, "On reading, OpenFLE checks the tag first: a changed byte or a copied value fails."),
    (14.0, 16.4, "Then it decrypts, and the application gets the plaintext back."),
    (16.4, 20.0, "One document, two views: plaintext in the application, ciphertext in the database."),
]
DURATION = 20.0


def write_and_read(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = 20.0
    fade_in = 1.0 if static else ease(span(t, 0.0, 0.6))

    s.text(72, 92, "Writing and reading an encrypted field", size=36, weight=700, op=fade_in)
    s.text(72, 126, "OpenFLE inside a Spring Data MongoDB application", size=21, fill="muted", op=fade_in)

    # the application process
    s.rect(60, 160, 960, 480, fill="bg", stroke="boundary", r=26, sw=2, dash="10 8", op=fade_in)
    s.text(88, 196, "Your application · one process", size=19, weight=600, fill="muted", op=fade_in)
    x, y, w, h = APP
    s.rect(x, y, w, h, shadow=True, op=fade_in)
    code = ['@Document("customers")', "record Customer(", "  String id, String name,",
            '  @EncryptedField("customer.email")', "  String email) {}"]
    for i, line in enumerate(code):
        s.text(x + 28, y + 48 + 33 * i, line, size=19, font=MONO,
               fill="plain" if "Encrypted" in line else "ink", weight=600 if "Encrypted" in line else 400, op=fade_in)

    mx, my, mw, mh = MASTER
    s.rect(mx, my, mw, mh, fill="key_soft", stroke="key", r=31, op=fade_in, shadow=True)
    s.key_icon(mx + 36, my + 31, op=fade_in)
    s.text(mx + 82, my + 28, "Master key", size=20, weight=700, fill="key", op=fade_in)
    s.text(mx + 82, my + 50, "from configuration", size=16, fill="muted", op=fade_in)

    lx, ly = LENS
    pulse = 0.5 + 0.5 * math.sin(t * 2 * math.pi / 1.6) if 6.4 <= t <= 9.6 or 11.8 <= t <= 16.4 else 0.0
    s.add(f'<circle cx="{lx}" cy="{ly}" r="{96 + 6 * pulse:.1f}" fill="{s.c("plain_soft")}" '
          f'opacity="{0.55 * fade_in:.3f}"/>')
    s.add(f'<circle cx="{lx}" cy="{ly}" r="84" fill="{s.c("card")}" stroke="{s.c("plain")}" stroke-width="3" '
          f'filter="url(#shadow)" opacity="{fade_in:.3f}"/>')
    s.text(lx, ly - 8, "OpenFLE", size=26, weight=800, anchor="middle", op=fade_in)
    s.text(lx, ly + 22, "XAES-256-GCM", size=16, weight=600, fill="muted", anchor="middle", font=MONO, op=fade_in)

    # MongoDB
    dx, dy, dw, dh = DB
    s.rect(dx, dy, dw, dh, fill="card", stroke="line", r=26, op=fade_in, shadow=True)
    s.text(dx + 28, dy + 36, "MongoDB", size=19, weight=600, fill="muted", op=fade_in)
    kx, ky, kw, kh = KEYS
    s.rect(kx, ky, kw, kh, fill="bg", stroke="line", r=16, op=fade_in)
    s.text(kx + 24, ky + 38, "openfle_keys", size=20, weight=700, font=MONO, op=fade_in)
    s.text(kx + 24, ky + 68, "data keys, each wrapped", size=17, fill="muted", op=fade_in)
    ox, oy, ow, oh = DOC
    s.rect(ox, oy, ow, oh, fill="bg", stroke="line", r=16, op=fade_in)
    s.text(ox + 24, oy + 40, "customers", size=20, weight=700, font=MONO, op=fade_in)
    for i, (k, v) in enumerate([("_id", '"c-1"'), ("name", '"Ada"')]):
        s.text(ox + 24, oy + 90 + 46 * i, f"{k}:", size=19, font=MONO, fill="muted", op=fade_in)
        s.text(ox + 150, oy + 90 + 46 * i, v, size=19, font=MONO, op=fade_in)
    if t >= 11.2:
        s.rect(ox + 14, EMAIL_ROW_Y - 22, ow - 28, 44, fill="cipher_soft", r=10)
        s.lock(ox + 34, EMAIL_ROW_Y - 2)
        s.text(ox + 150, EMAIL_ROW_Y + 8, "Binary(0x80, 76 B)", size=19, weight=700, font=MONO, fill="cipher")
    s.text(ox + 54 if t >= 11.2 else ox + 24, EMAIL_ROW_Y + 8, "email:", size=19, font=MONO, fill="muted",
           op=fade_in)
    if static:
        flows(s)

    # 1: the value leaves the record
    start = (x + 200, y + h - 34)
    p1 = ease(span(t, 0.9, 2.8))
    p_scr = ease(span(t, 6.6, 8.4))          # 3: scrambling
    p_out = ease(span(t, 9.8, 11.2))         # 4: to MongoDB
    p_back = ease(span(t, 12.0, 13.2))       # 5: back to the lens
    p_tag = span(t, 13.2, 14.0)
    p_unscr = ease(span(t, 14.2, 15.2))      # 6: plaintext again
    p_home = ease(span(t, 15.2, 16.2))
    stored_x, stored_y = ox + 255, EMAIL_ROW_Y
    if static or t < 0.9:
        s.chip(*start, f'"{VALUE}"', "plain", "plain_soft", op=fade_in)
    elif t < 9.8:
        cx, cy = lerp(start[0], lx, p1), lerp(start[1], ly + 120, p1) - 60 * math.sin(math.pi * p1)
        if p_scr < 1:
            label = scrambled(f'"{VALUE}"', p_scr)
            fill, soft = ("plain", "plain_soft") if p_scr < 0.5 else ("cipher", "cipher_soft")
            s.chip(cx, cy, label, fill, soft)
        else:
            s.chip(cx, cy, "   Binary 0x80 · 76 B", "cipher", "cipher_soft", w=300)
            s.lock(cx - 112, cy - 2, op=1)
    elif t < 12.0:
        cx, cy = lerp(lx, stored_x, p_out), lerp(ly + 120, stored_y, p_out) - 70 * math.sin(math.pi * p_out)
        s.chip(cx, cy, "   Binary 0x80 · 76 B", "cipher", "cipher_soft", w=300)
        s.lock(cx - 112, cy - 2)
    elif t < 15.2:
        cx, cy = lerp(stored_x, lx, p_back), lerp(stored_y, ly + 120, p_back) + 50 * math.sin(math.pi * p_back)
        if p_unscr <= 0:
            s.chip(cx, cy, "   Binary 0x80 · 76 B", "cipher", "cipher_soft", w=300)
            s.lock(cx - 112, cy - 2, open_=p_tag)
        else:
            label = scrambled(f'"{VALUE}"', 1 - p_unscr)
            fill, soft = ("cipher", "cipher_soft") if p_unscr < 0.5 else ("plain", "plain_soft")
            s.chip(cx, cy, label, fill, soft)
    else:
        cx, cy = lerp(lx, start[0], p_home), lerp(ly + 120, start[1], p_home) - 60 * math.sin(math.pi * p_home)
        s.chip(cx, cy, f'"{VALUE}"', "plain", "plain_soft")


    # 2: the wrapped data key travels from openfle_keys to the master key, opens, and enters the lens
    p_k1 = ease(span(t, 3.2, 4.6))
    p_open = ease(span(t, 4.6, 5.3))
    p_k2 = ease(span(t, 5.4, 6.3))
    key_home = (kx + 330, ky + 46)
    at_master = (mx + mw - 30, my + mh + 40)
    if t >= 3.0:
        if t < 5.4 and not static:
            kxp = lerp(key_home[0], at_master[0], p_k1)
            kyp = lerp(key_home[1], at_master[1], p_k1) - 80 * math.sin(math.pi * p_k1)
        else:
            p_k2 = 1.0 if static else p_k2
            kxp = lerp(at_master[0], lx + 60, p_k2)
            kyp = lerp(at_master[1], ly - 52, p_k2)
        held = static or t < 16.4
        if held:
            s.rect(kxp - 46, kyp - 20, 92, 40, fill="key_soft", stroke="key", r=20, shadow=True)
            s.key_icon(kxp - 22, kyp, scale=0.8)
            s.lock(kxp + 20, kyp + 2, color="key", open_=1.0 if static else p_open)
    # the wrapped copy never leaves openfle_keys
    s.rect(key_home[0] - 46, key_home[1] - 20, 92, 40, fill="card", stroke="line", r=20, op=fade_in)
    s.key_icon(key_home[0] - 22, key_home[1], scale=0.8, color="muted", op=fade_in)
    s.lock(key_home[0] + 20, key_home[1] + 2, color="muted", op=fade_in)

    # 3: the bytes of the stored value
    strip(s, t, static)
    if static:
        return s.svg()

    # caption
    for start_t, end_t, caption in PHASES:
        if start_t <= t < end_t:
            op = min(ease(span(t, start_t, start_t + 0.35)), ease(span(t, end_t, end_t - 0.35)))
            s.text(W / 2, 868, caption, size=24, weight=500, anchor="middle", op=op)
    return s.svg()


def strip(s, t, static=False):
    x, y, w, h = STRIP
    total = sum(n for _, _, n in SEGMENTS)
    grow = 1.0 if static else ease(span(t, 7.0, 9.2))
    if grow <= 0:
        return
    s.text(x, y - 14, "The stored value, byte by byte", size=18, weight=600, fill="muted", op=grow)
    cx = x
    for i, (color, label, n) in enumerate(SEGMENTS):
        sw = w * n / total
        local = 1.0 if static else ease(span(t, 7.0 + 0.4 * i, 7.6 + 0.4 * i))
        if local > 0:
            s.rect(cx + 2, y, (sw - 4) * local, h, fill=color, r=10, op=0.92)
            if label == "tag" and not static:
                ok = span(t, 13.2, 14.0) if t < 16.4 else 0
                s.check(cx + sw - 30, y + h / 2, color="card", op=ok)
            s.text(cx + 14, y + h + 26, f"{label}", size=18, weight=600, fill=color, op=local)
            s.text(cx + 14, y + h + 47, f"{n} bytes", size=16, fill="muted", op=local)
        cx += sw


def flows(s):
    """Dashed paths for the static picture: value to the lens and on to MongoDB, data key via the master key."""
    x, y, w, h = APP
    lx, ly = LENS
    mx, my, mw, mh = MASTER
    kx, ky, kw, kh = KEYS
    ox, oy, ow, oh = DOC
    paths = [
        (f"M{x + w + 6},{y + h - 34} C{x + w + 70},{y + h - 34} {lx - 150},{ly + 40} {lx - 92},{ly + 20}", "plain"),
        (f"M{lx + 92},{ly + 20} C{lx + 200},{ly + 60} {ox - 90},{EMAIL_ROW_Y} {ox + 8},{EMAIL_ROW_Y}", "cipher"),
        (f"M{kx - 6},{ky + 46} C{kx - 60},{ky + 46} {mx + mw + 60},{my + 31} {mx + mw + 6},{my + 31}", "key"),
        (f"M{mx + mw - 40},{my + mh + 4} C{mx + mw - 40},{my + mh + 40} {lx + 60},{ly - 110} {lx + 60},{ly - 76}", "key"),
    ]
    for d, color in paths:
        s.add(f'<path d="{d}" fill="none" stroke="{s.c(color)}" stroke-width="2.5" stroke-dasharray="7 7" '
              f'stroke-linecap="round" opacity="0.8"/>')


def write_and_read_static(theme):
    """The finished picture: value in the application, key in the lens, stored row, byte layout, paths."""
    return write_and_read(theme, 0.0, static=True)


# ---------------------------------------------------------------- shared pieces of pictures 2 to 7

def ez(t, a, b):
    """Eased progress of t within [a, b]."""
    return ease(span(t, a, b))


def header(s, title, sub, op):
    s.text(72, 92, title, size=36, weight=700, op=op)
    s.text(72, 126, sub, size=21, fill="muted", op=op)


def caption(s, t, phases):
    for start_t, end_t, text in phases:
        if start_t <= t < end_t:
            op = min(ez(t, start_t, start_t + 0.35), 1 - ez(t, end_t - 0.35, end_t))
            s.text(W / 2, 868, text, size=24, weight=500, anchor="middle", op=op)


def curve(a, b):
    mx = (a[0] + b[0]) / 2
    return a, (mx, a[1]), (mx, b[1]), b


def bez(pts, u):
    (x0, y0), (x1, y1), (x2, y2), (x3, y3) = pts
    v = 1 - u
    return (v ** 3 * x0 + 3 * v * v * u * x1 + 3 * v * u * u * x2 + u ** 3 * x3,
            v ** 3 * y0 + 3 * v * v * u * y1 + 3 * v * u * u * y2 + u ** 3 * y3)


def flow(s, a, b, color, op=1.0, travel=None):
    """A dashed path from a to b; while travel is between 0 and 1, a dot moves along it."""
    pts = curve(a, b)
    if op > 0:
        (x0, y0), (x1, y1), (x2, y2), (x3, y3) = pts
        s.add(f'<path d="M{x0:.1f},{y0:.1f} C{x1:.1f},{y1:.1f} {x2:.1f},{y2:.1f} {x3:.1f},{y3:.1f}" fill="none" '
              f'stroke="{s.c(color)}" stroke-width="2.5" stroke-dasharray="7 7" stroke-linecap="round" '
              f'opacity="{0.8 * op:.3f}"/>')
    if travel is not None and 0 < travel < 1:
        x, y = bez(pts, ease(travel))
        s.circle(x, y, 14, fill=color, op=0.18)
        s.circle(x, y, 7, fill=color)


def data_key_chip(s, x, y, color="key", open_=0.0, op=1.0):
    s.rect(x - 46, y - 20, 92, 40, fill=f"{color}_soft", stroke=color, r=20, shadow=True, op=op)
    s.key_icon(x - 22, y, scale=0.8, color=color, op=op)
    s.lock(x + 20, y + 2, color=color, open_=open_, op=op)


def panel(s, x, y, w, h, title, sub, op, mono_title=True):
    s.rect(x, y, w, h, fill="bg", stroke="line", r=16, op=op)
    s.text(x + 24, y + 38, title, size=20, weight=700, font=MONO if mono_title else SANS, op=op)
    s.text(x + 24, y + 64, sub, size=16, fill="muted", op=op)


def mongodb(s, x, y, w, h, op):
    s.rect(x, y, w, h, stroke="line", r=26, shadow=True, op=op)
    s.text(x + 28, y + 36, "MongoDB", size=19, weight=600, fill="muted", op=op)


# ---------------------------------------------------------------- picture 2: two key levels

KL_DURATION = 16.0
KL_PHASES = [
    (0.6, 4.0, "Master keys stay outside the database: in configuration, a secret store or a key management service."),
    (4.0, 8.0, "A master key only wraps data keys. openfle_keys stores each data key wrapped, never in the clear."),
    (8.0, 12.0, "Data keys encrypt the field values, with one active data key per key scope."),
    (12.0, 16.0, "Every value names its data key, and every data key names the master key that wrapped it."),
]
KL_KEYS = [(318, "7c1e…", "default"), (530, "a94b…", "payments")]


def key_levels(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = KL_DURATION
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "Two key levels", "Master keys wrap data keys; data keys encrypt the field values", fi)

    s.rect(60, 170, 380, 600, fill="bg", stroke="boundary", r=26, sw=2, dash="10 8", op=fi)
    s.text(88, 206, "Outside the database", size=19, weight=600, fill="muted", op=fi)
    pm = 1.0 if static else ez(t, 0.6, 1.4)
    s.rect(90, 384, 320, 72, fill="key_soft", stroke="key", r=36, shadow=True, op=pm)
    s.key_icon(132, 420, op=pm)
    s.text(176, 414, "Master key", size=21, weight=700, fill="key", op=pm)
    s.text(176, 440, "id 2026-12", size=16, fill="muted", font=MONO, op=pm)
    s.text(90, 528, "Kept in", size=17, weight=600, fill="muted", op=pm)
    for i, place in enumerate(("an environment variable", "a secret store", "a key management service")):
        o = 1.0 if static else ez(t, 1.4 + 0.4 * i, 2.0 + 0.4 * i)
        s.circle(100, 558 + 34 * i, 4, fill="key", op=o)
        s.text(116, 564 + 34 * i, place, size=18, op=o)

    mongodb(s, 480, 170, 1060, 600, fi)
    panel(s, 508, 230, 480, 516, "openfle_keys", "one document per data key", fi)
    panel(s, 1012, 230, 504, 516, "customers", "one document, two encrypted fields", fi)

    hl_mk = 0.0 if static else ez(t, 13.0, 13.6)
    for i, (y0, kid, scope) in enumerate(KL_KEYS):
        appear = 1.0 if static else ez(t, 4.0 + 0.3 * i, 4.6 + 0.3 * i)
        wrapped = 1.0 if static else ez(t, 5.3 + 0.8 * i, 5.8 + 0.8 * i)
        flow(s, (410, 420), (532, y0 + 40), "key", op=1.0 if static else ez(t, 4.4 + 0.8 * i, 4.9 + 0.8 * i),
             travel=None if static else span(t, 4.4 + 0.8 * i, 5.4 + 0.8 * i))
        s.rect(532, y0, 432, 196, stroke="line", r=14, op=appear)
        data_key_chip(s, 590, y0 + 40, open_=1 - wrapped, op=appear)
        s.text(652, y0 + 47, f"data key {kid}", size=18, weight=700, font=MONO, fill="key", op=appear)
        rows = (("scope", scope, 1.0), ("state", "ACTIVE", 1.0), ("masterKeyId", "2026-12", wrapped),
                ("wrapped", "72 bytes", wrapped))
        for j, (k, v, o) in enumerate(rows):
            yy = y0 + 96 + 28 * j
            if k == "masterKeyId":
                s.rect(546, yy - 21, 404, 30, fill="key_soft", r=8, op=hl_mk * appear)
            s.text(556, yy, f"{k}:", size=16, font=MONO, fill="muted", op=appear * o)
            s.text(700, yy, v, size=16, font=MONO, op=appear * o)

    s.rect(1036, 318, 456, 300, stroke="line", r=14, op=fi)
    for k, v, y in (("_id:", '"c-1"', 366), ("name:", '"Ada"', 406)):
        s.text(1058, y, k, size=18, font=MONO, fill="muted", op=fi)
        s.text(1150, y, v, size=18, font=MONO, op=fi)
    fields = (("email:", '"ada@example.com"', "Binary(0x80, 76 B)", 470),
              ("iban:", '"DE89370400440532013000"', "Binary(0x80, 83 B)", 556))
    kl = 1.0 if static else ez(t, 12.2, 12.8)
    for i, (label, plain, binary, y) in enumerate(fields):
        y0, kid, _ = KL_KEYS[i]
        flow(s, (964, y0 + 40), (1046, y - 6), "cipher", op=1.0 if static else ez(t, 8.2 + 0.8 * i, 8.7 + 0.8 * i),
             travel=None if static else span(t, 8.2 + 0.8 * i, 9.2 + 0.8 * i))
        p = 1.0 if static else ez(t, 9.0 + 0.8 * i, 9.9 + 0.8 * i)
        if p >= 1:
            s.rect(1048, y - 27, 432, 38, fill="cipher_soft", r=10)
        s.text(1058, y, label, size=18, font=MONO, fill="muted", op=fi)
        if p >= 1:
            s.lock(1166, y - 10)
            s.text(1186, y, binary, size=18, weight=700, font=MONO, fill="cipher")
        else:
            s.text(1150, y, scrambled(plain, p), size=18, font=MONO, fill="plain" if p < 0.5 else "cipher", op=fi)
        s.rect(1144, y + 9, 170, 26, fill="key_soft", r=8, op=0.0 if static else kl)
        s.text(1150, y + 28, f"data key {kid}", size=15, font=MONO, fill="key", op=kl)
    s.text(1036, 666, 'email → key scope "default"', size=16, font=MONO, fill="muted", op=fi)
    s.text(1036, 696, 'iban  → key scope "payments"', size=16, font=MONO, fill="muted", op=fi)

    if not static:
        caption(s, t, KL_PHASES)
    return s.svg()


# ---------------------------------------------------------------- picture 3: rotating the master key

RM_DURATION = 18.0
RM_PHASES = [
    (0.6, 4.0, "Step 1: add the new master key next to the old one and make it active."),
    (4.0, 10.0, "At startup, every data key wrapped under 2026-12 is wrapped again under 2027-01."),
    (10.0, 13.0, "The field values stay as they are: rotating the master key writes nothing to customers."),
    (13.0, 18.0, "Step 2: once dataKeysByMasterKey no longer lists 2026-12, remove the old key."),
]
RM_KEYS = [(316, "7c1e…", "default"), (460, "a94b…", "payments"), (604, "3d07…", "health")]
RM_SIZES = (76, 78, 77)


def rm_start(i):
    return 4.3 + 1.85 * i


def rotate_master(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = 12.9
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "Rotating the master key", "The data keys are wrapped again; the field values stay as they are", fi)

    # configuration
    s.rect(60, 170, 460, 170, stroke="line", r=18, shadow=True, op=fi)
    s.text(84, 204, "application.properties", size=16, weight=600, fill="muted", op=fi)
    gone = 0.0 if static else ez(t, 13.8, 14.4)
    final = 0.0 if static else ez(t, 14.4, 15.0)
    l1 = 1.0 if static else ez(t, 1.0, 1.6)
    l2 = 1.0 if static else ez(t, 1.4, 2.0)
    lines = (("openfle.master-keys[0].id=2026-12", 1.0, "ink"), ("openfle.master-keys[1].id=2027-01", l1, "plain"),
             ("openfle.active-master-key=2027-01", l2, "plain"))
    for i, (line, o, color) in enumerate(lines):
        s.text(84, 244 + 30 * i, line, size=15, font=MONO, fill=color, op=fi * o * (1 - gone))
    s.text(84, 244, "openfle.master-keys[0].id=2027-01", size=15, font=MONO, fill="plain", op=final)

    # master keys
    def pill(yc, mid, op):
        s.rect(60, yc - 32, 460, 64, fill="key_soft", stroke="key", r=32, shadow=True, op=op)
        s.key_icon(100, yc, op=op)
        s.text(140, yc + 7, "Master key", size=19, weight=700, fill="key", op=op)
        s.text(262, yc + 7, mid, size=18, font=MONO, op=op)

    removed = 0.0 if static else ez(t, 14.6, 15.4)
    pill(402, "2026-12", fi * (1 - removed))
    s.rect(60, 370, 460, 64, fill="bg", stroke="boundary", r=32, dash="8 7", op=removed)
    s.text(290, 409, "2026-12 removed", size=17, fill="muted", anchor="middle", op=removed)
    pill(484, "2027-01", 1.0 if static else ez(t, 1.8, 2.6))
    by = lerp(402, 484, 1.0 if static else ez(t, 2.8, 3.6))
    s.rect(420, by - 15, 84, 30, fill="key", r=15, op=fi)
    s.text(462, by + 6, "active", size=15, weight=700, fill="card", anchor="middle", op=fi)

    # health
    s.rect(60, 546, 460, 234, stroke="line", r=18, shadow=True, op=fi)
    s.text(84, 580, "Health component openfle", size=16, weight=600, fill="muted", op=fi)
    s.text(84, 612, "dataKeysByMasterKey", size=16, font=MONO, op=fi)
    done = [1.0 if static else ez(t, rm_start(i) + 1.4, rm_start(i) + 1.8) for i in range(3)]
    new_n = sum(done)
    row_gone = 0.0 if static else ez(t, 15.0, 15.6)
    s.rect(72, 634, 436, 42, fill="key_soft", r=10, op=(0.0 if static else ez(t, 13.0, 13.4)) * (1 - row_gone))
    for j, (mid, n, o) in enumerate((("2026-12", 3 - new_n, 1 - row_gone), ("2027-01", new_n, 1.0))):
        y = 664 + 52 * j
        s.text(84, y, mid, size=18, font=MONO, op=fi * o)
        s.rect(190, y - 18, 220, 22, fill="line", r=11, op=fi * o)
        if n > 0.01:
            s.rect(190, y - 18, max(22.0, 220 * n / 3), 22, fill="key", r=11, op=fi * o)
        s.text(492, y, str(int(round(n))), size=20, weight=700, font=MONO, anchor="end", op=fi * o)

    # MongoDB
    mongodb(s, 560, 170, 980, 610, fi)
    panel(s, 584, 230, 452, 526, "openfle_keys", "three data keys", fi)
    panel(s, 1060, 230, 456, 526, "customers", "encrypted values", fi)
    for i, (y0, kid, scope) in enumerate(RM_KEYS):
        t0 = rm_start(i)
        hl = 0.0 if static else min(ez(t, t0, t0 + 0.3), 1 - ez(t, t0 + 1.6, t0 + 1.85))
        s.rect(600, y0 - 6, 420, 144, fill="key_soft", r=18, op=hl)
        s.rect(606, y0, 408, 132, stroke="line", r=14, op=fi)
        flow(s, (520, 402), (606, y0 + 66), "key", op=0.0 if static else fi * (1 - ez(t, t0 + 0.8, t0 + 1.1)),
             travel=None if static else span(t, t0, t0 + 0.7))
        flow(s, (520, 484), (606, y0 + 66), "key", op=1.0 if static else ez(t, t0 + 0.8, t0 + 1.0),
             travel=None if static else span(t, t0 + 0.8, t0 + 1.5))
        open_ = 0.0 if static else min(ez(t, t0 + 0.5, t0 + 0.8), 1 - ez(t, t0 + 1.4, t0 + 1.7))
        data_key_chip(s, 662, y0 + 38, open_=open_, op=fi)
        s.text(722, y0 + 45, f"data key {kid}", size=17, weight=700, font=MONO, fill="key", op=fi)
        s.text(630, y0 + 84, "scope:", size=15, font=MONO, fill="muted", op=fi)
        s.text(770, y0 + 84, scope, size=15, font=MONO, op=fi)
        s.text(630, y0 + 114, "masterKeyId:", size=15, font=MONO, fill="muted", op=fi)
        sw_ = 1.0 if static else ez(t, t0 + 1.3, t0 + 1.6)
        s.text(770, y0 + 114, "2026-12", size=15, font=MONO, op=fi * (1 - sw_))
        s.text(770, y0 + 114, "2027-01", size=15, weight=700, font=MONO, fill="key", op=sw_)

        # the documents of customers
        s.rect(1084, y0, 408, 132, stroke="line", r=14, op=fi)
        s.text(1108, y0 + 38, f'_id: "c-{i + 1}"', size=16, font=MONO, fill="muted", op=fi)
        for j, (label, val) in enumerate((("email:", f"Binary(0x80, {RM_SIZES[i]} B)"),
                                          ("iban:", "Binary(0x80, 83 B)"))):
            y = y0 + 78 + 36 * j
            s.text(1108, y, label, size=15, font=MONO, fill="muted", op=fi)
            s.lock(1186, y - 10, op=fi)
            s.text(1206, y, val, size=15, weight=700, font=MONO, fill="cipher", op=fi)
        ck = 1.0 if static else ez(t, 10.3 + 0.4 * i, 10.7 + 0.4 * i)
        s.text(1476, y0 + 38, "unchanged", size=15, weight=600, fill="ok", anchor="end", op=ck)
        s.check(1458, y0 + 92, op=ck)

    if not static:
        caption(s, t, RM_PHASES)
    return s.svg()


# ---------------------------------------------------------------- picture 4: rotating a data key

RD_DURATION = 20.0
RD_PHASES = [
    (0.6, 3.6, 'Every value of the key scope "default" is encrypted under data key A.'),
    (3.6, 7.6, "Step 1: rotateDataKey makes A decrypt-only and B the new active key. New writes use B."),
    (7.6, 13.6, "Step 2: the migration encrypts each value under A again with B. It can stop and resume."),
    (13.6, 17.0, "Step 3: retireDataKey counts the values under A in every collection and deletes A at zero."),
    (17.0, 20.0, "Every value now uses B, and data key A is gone."),
]
RD_ROWS = 6
RD_SIZES = (76, 78, 77, 79, 80, 76, 81)
RD_STEPS = (('rotateDataKey("default")', "A becomes DECRYPT_ONLY, B is active", 3.6, 7.6),
            ("FieldMigrator.run()", "encrypts the values under A again", 7.6, 13.6),
            ("retireDataKey(old)", "deletes A once no value uses it", 13.6, 17.0))


def steps_card(s, t, static, x, y, w, title, steps, fi):
    """Numbered steps: the active one in colour, finished ones ticked, later ones muted."""
    s.rect(x, y, w, 70 + 92 * len(steps), stroke="line", r=18, shadow=True, op=fi)
    s.text(x + 24, y + 36, title, size=16, weight=600, fill="muted", op=fi)
    for i, (code, desc, a, b) in enumerate(steps):
        yy = y + 90 + 92 * i
        act = 0.0 if static else min(ez(t, a, a + 0.3), 1 - ez(t, b, b + 0.3))
        dn = 1.0 if static else ez(t, b, b + 0.3)
        s.rect(x + 12, yy - 32, w - 24, 78, fill="plain_soft", r=12, op=act)
        s.circle(x + 44, yy, 20, fill="card", stroke="line", op=fi)
        s.text(x + 44, yy + 7, str(i + 1), size=18, weight=700, fill="muted", anchor="middle", op=fi * (1 - max(act, dn)))
        s.circle(x + 44, yy, 20, fill="plain", op=act)
        s.text(x + 44, yy + 7, str(i + 1), size=18, weight=700, fill="card", anchor="middle", op=act)
        s.circle(x + 44, yy, 20, fill="ok", op=dn)
        s.check(x + 44, yy + 1, color="card", op=dn)
        s.text(x + 80, yy + 2, code, size=17, weight=600, font=MONO, fill="muted", op=fi * (1 - max(act, dn)))
        s.text(x + 80, yy + 2, code, size=17, weight=700, font=MONO, fill="plain", op=act)
        s.text(x + 80, yy + 2, code, size=17, weight=600, font=MONO, fill="ink", op=dn * (1 - act))
        s.text(x + 80, yy + 30, desc, size=15, fill="muted", op=fi)


def rd_row_y(i):
    return 332 + 60 * i


def rotate_data_key(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = RD_DURATION
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "Rotating a data key", "A new active key, every value encrypted again, the old key deleted", fi)
    steps_card(s, t, static, 60, 170, 440, 'Three calls for the key scope "default"', RD_STEPS, fi)

    migrated = [1.0 if static else ez(t, 8.0 + 0.9 * i, 8.6 + 0.9 * i) for i in range(RD_ROWS)]
    new_row = 1.0 if static else ez(t, 6.4, 7.0)
    done_n = sum(1 for m in migrated if m >= 0.5)
    a_n, b_n = RD_ROWS - done_n, done_n + (1 if new_row >= 0.5 else 0)
    s.rect(60, 560, 440, 220, stroke="line", r=18, shadow=True, op=fi)
    s.text(84, 598, "under key A", size=16, weight=600, fill="muted", op=fi)
    s.text(290, 598, "under key B", size=16, weight=600, fill="muted", op=fi)
    s.text(84, 682, str(a_n), size=64, weight=800, fill="nonce", op=fi)
    s.text(290, 682, str(b_n), size=64, weight=800, fill="key", op=fi)
    s.check(150, 660, op=1.0 if static else ez(t, 15.2, 15.6))
    s.text(84, 742, "values in customers", size=16, fill="muted", op=fi)

    mongodb(s, 540, 170, 1000, 610, fi)
    panel(s, 564, 230, 400, 526, "openfle_keys", 'key scope "default"', fi)
    panel(s, 988, 230, 528, 526, "customers", "one encrypted field per document", fi)

    deleted = 1.0 if static else ez(t, 15.6, 16.6)
    b_in = 1.0 if static else ez(t, 4.8, 5.6)
    for name, kid, color, y0, op, old_state, new_state, sw_, gone in (
            ("A", "7c1e…", "nonce", 316, fi, "ACTIVE", "DECRYPT_ONLY", 1.0 if static else ez(t, 4.2, 4.8), deleted),
            ("B", "e5f2…", "key", 516 + 20 * (1 - b_in), b_in, "ACTIVE", "ACTIVE", 0.0, 0.0)):
        live = op * (1 - gone)
        s.rect(588, y0, 352, 150, stroke="line", r=14, op=live)
        s.rect(588, y0, 352, 150, fill="bg", stroke="boundary", r=14, dash="8 7", op=gone)
        data_key_chip(s, 646, y0 + 40, color=color, op=live)
        s.text(706, y0 + 47, f"data key {name}", size=18, weight=700, font=MONO, fill=color, op=op * (1 - 0.6 * gone))
        s.text(916, y0 + 47, "deleted", size=15, weight=700, fill="tag", anchor="end", op=gone)
        s.text(612, y0 + 92, "id:", size=16, font=MONO, fill="muted", op=live + 0.6 * gone)
        s.text(700, y0 + 92, kid, size=16, font=MONO, fill="muted" if gone else "ink", op=live + 0.6 * gone)
        s.text(612, y0 + 124, "state:", size=16, font=MONO, fill="muted", op=live + 0.6 * gone)
        s.text(700, y0 + 124, "removed from openfle_keys", size=15, fill="muted", op=0.8 * gone)
        s.text(700, y0 + 124, old_state, size=16, font=MONO, op=live * (1 - sw_))
        s.text(700, y0 + 124, new_state, size=16, weight=700, font=MONO, fill=color, op=live * sw_)

    if not static:
        flow(s, (940, 556), (1010, rd_row_y(RD_ROWS)), "key", op=min(ez(t, 5.8, 6.0), 1 - ez(t, 6.8, 7.2)),
             travel=span(t, 5.8, 6.6))
    for i in range(RD_ROWS + 1):
        y = rd_row_y(i)
        if i < RD_ROWS:
            op = fi if static else ez(t, 0.8 + 0.15 * i, 1.3 + 0.15 * i)
            m = migrated[i]
            hl = 0.0 if static else min(ez(t, 8.0 + 0.9 * i, 8.3 + 0.9 * i), 1 - ez(t, 8.6 + 0.9 * i, 8.9 + 0.9 * i))
        else:
            op, m, hl = new_row, 1.0, 0.0
        s.rect(1010, y - 24, 484, 48, stroke="line", r=12, op=op)
        s.rect(1010, y - 24, 484, 48, fill="key_soft", r=12, op=hl)
        s.text(1030, y + 6, f"c-{i + 1}", size=16, font=MONO, fill="muted", op=op)
        s.lock(1112, y - 4, op=op)
        s.text(1134, y + 6, f"Binary(0x80, {RD_SIZES[i]} B)", size=16, weight=700, font=MONO, fill="cipher", op=op)
        s.circle(1462, y, 15, fill="nonce", op=op * (1 - m))
        s.text(1462, y + 6, "A", size=16, weight=700, fill="card", anchor="middle", op=op * (1 - m))
        s.circle(1462, y, 15, fill="key", op=op * m)
        s.text(1462, y + 6, "B", size=16, weight=700, fill="card", anchor="middle", op=op * m)

    if not static:
        so = min(ez(t, 13.8, 14.0), 1 - ez(t, 15.2, 15.5))
        s.rect(1000, lerp(306, 740, ez(t, 13.8, 15.2)) - 2, 504, 4, fill="plain", r=2, op=so)
        caption(s, t, RD_PHASES)
    return s.svg()


# ---------------------------------------------------------------- picture 5: migration

MG_DURATION = 20.0
MG_PHASES = [
    (0.6, 3.6, "Before: the old instances store customer.email in plaintext."),
    (3.6, 8.0, "Step 1: roll out with plaintext-read=accept. New instances read plaintext and encrypt what they save."),
    (8.0, 13.6, "Step 2: once the old instances are gone, the migration encrypts the rest and reports its counts."),
    (13.6, 17.6, "Step 3: back to reject. A plaintext value in an encrypted field now fails on reading."),
    (17.6, 20.0, "Nobody can slip a value of their choice into the database as plaintext."),
]
MG_ROWS = (("c-1", "ada@example.com"), ("c-2", "grace@example.com"), ("c-3", "alan@example.com"),
           ("c-4", "edsger@example.com"), ("c-5", "barbara@example.com"), ("c-6", "ken@example.com"),
           ("c-7", "eve@example.org"))
MG_ORDER = (0, 2, 3, 4, 5)      # the rows the migration encrypts, in _id order
MG_STATIONS = ((330, "plaintext-read=accept", MONO, 3.6, 8.0), (800, "migration", SANS, 8.0, 13.6),
               (1270, "plaintext-read=reject", MONO, 13.6, 17.6))


def mg_row_y(i):
    return 434 + 46 * i


def migration(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = MG_DURATION
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "Adding OpenFLE to an application with data", "Accept plaintext while rolling out, migrate, then reject it",
           fi)

    # the three steps
    s.rect(330, 210, 940, 4, fill="line", r=2, op=fi)
    fill_w = 470 * (1.0 if static else ez(t, 7.8, 8.4)) + 470 * (1.0 if static else ez(t, 13.4, 14.0))
    if fill_w > 0:
        s.rect(330, 210, fill_w, 4, fill="plain", r=2)
    for i, (x, label, font, a, b) in enumerate(MG_STATIONS):
        act = 1.0 if static else ez(t, a, a + 0.4)
        dn = 1.0 if static else ez(t, b, b + 0.4)
        s.circle(x, 212, 20, fill="card", stroke="line", op=fi)
        s.text(x, 219, str(i + 1), size=18, weight=700, fill="muted", anchor="middle", op=fi * (1 - act))
        s.circle(x, 212, 20, fill="plain", op=act * (1 - dn))
        s.text(x, 219, str(i + 1), size=18, weight=700, fill="card", anchor="middle", op=act * (1 - dn))
        s.circle(x, 212, 20, fill="ok", op=dn)
        s.check(x, 213, color="card", op=dn)
        s.text(x, 262, label, size=17, weight=600, font=font, anchor="middle", op=fi)

    # instances
    old_gone = 1.0 if static else ez(t, 8.0, 8.6)
    s.rect(60, 300, 420, 110, stroke="line", r=18, shadow=True, op=fi * (1 - old_gone))
    s.text(84, 342, "Old instance", size=20, weight=700, op=fi * (1 - old_gone))
    s.text(84, 372, "without OpenFLE, writes plaintext", size=16, fill="muted", op=fi * (1 - old_gone))
    s.rect(60, 300, 420, 110, fill="bg", stroke="boundary", r=18, dash="8 7", op=old_gone)
    s.text(270, 362, "old instances gone", size=17, fill="muted", anchor="middle", op=old_gone)
    new_in = 1.0 if static else ez(t, 3.8, 4.5)
    rj = 1.0 if static else ez(t, 13.8, 14.4)
    s.rect(60, 430, 420, 110, stroke="line", r=18, shadow=True, op=new_in)
    s.text(84, 472, "New instance with OpenFLE", size=20, weight=700, op=new_in)
    s.text(84, 502, "plaintext-read=accept", size=16, font=MONO, fill="plain", op=new_in * (1 - rj))
    s.text(84, 502, "plaintext-read=reject", size=16, weight=700, font=MONO, fill="plain", op=rj)

    # what each row looks like
    enc = [0.0] * len(MG_ROWS)
    enc[1] = 1.0 if static else ez(t, 7.0, 7.6)
    for k, i in enumerate(MG_ORDER):
        enc[i] = 1.0 if static else ez(t, 9.0 + 0.85 * k, 9.6 + 0.85 * k)
    enc_n = sum(1 for i in MG_ORDER if enc[i] >= 0.5)

    rep = 1.0 if static else ez(t, 8.4, 9.0)
    s.rect(60, 560, 420, 220, stroke="line", r=18, shadow=True, op=rep)
    s.text(84, 598, "MigrationReport", size=18, weight=700, font=MONO, op=rep)
    s.text(84, 624, "field customer.email", size=15, fill="muted", op=rep)
    for j, (k, v) in enumerate((("encrypted", enc_n), ("skipped", 0), ("failed", 0))):
        y = 668 + 36 * j
        s.text(84, y, k, size=17, op=rep)
        s.text(456, y, str(v), size=20, weight=700, font=MONO, anchor="end", op=rep)

    mongodb(s, 520, 300, 1020, 480, fi)
    s.rect(544, 356, 972, 404, fill="bg", stroke="line", r=16, op=fi)
    s.text(568, 392, "customers", size=19, weight=700, font=MONO, op=fi)
    direct = 1.0 if static else ez(t, 14.2, 14.6)
    s.text(1492, 392, "a direct write to the database", size=16, weight=600, fill="tag", anchor="end", op=direct)
    fail = 1.0 if static else ez(t, 16.2, 16.6)
    for i, (cid, email) in enumerate(MG_ROWS):
        y = mg_row_y(i)
        if i < 5:
            op = fi if static else ez(t, 0.8 + 0.2 * i, 1.3 + 0.2 * i)
        elif i == 5:
            op = 1.0 if static else ez(t, 5.4, 5.9)
        else:
            op = 1.0 if static else ez(t, 15.0, 15.5)
        p = enc[i]
        s.rect(568, y - 20, 924, 40, stroke="line", r=10, op=op)
        if p >= 1:
            s.rect(568, y - 20, 924, 40, fill="cipher_soft", r=10, op=op)
        if i == 6:
            s.rect(568, y - 20, 924, 40, fill="tag_soft", r=10, op=fail)
        s.text(588, y + 6, f'_id: "{cid}"', size=16, font=MONO, fill="muted", op=op)
        s.text(740, y + 6, "email:", size=16, font=MONO, fill="muted", op=op)
        if p >= 1:
            s.lock(834, y - 4, op=op)
            s.text(854, y + 6, f"Binary(0x80, {len(email) + 61} B)", size=16, weight=700, font=MONO, fill="cipher",
                   op=op)
        else:
            s.text(820, y + 6, scrambled(f'"{email}"', p), size=16, font=MONO,
                   fill="plain" if p < 0.5 else "cipher", op=op)
        if i == 6:
            s.cross(1468, y, op=fail)
            s.text(1446, y + 6, "read fails: plaintext", size=16, weight=600, fill="tag", anchor="end", op=fail)

    flow(s, (1504, 402), (1500, mg_row_y(6) - 22), "tag", op=direct if static else min(direct, 1 - ez(t, 15.4, 15.8)),
         travel=None if static else span(t, 14.6, 15.2))
    if not static:
        flow(s, (480, 355), (568, mg_row_y(5)), "plain", op=min(ez(t, 4.8, 5.0), 1 - ez(t, 5.8, 6.2)),
             travel=span(t, 4.8, 5.6))
        flow(s, (480, 485), (568, mg_row_y(1)), "cipher", op=min(ez(t, 6.3, 6.5), 1 - ez(t, 7.4, 7.8)),
             travel=span(t, 6.3, 7.1))
        flow(s, (480, 485), (568, mg_row_y(6)), "plain", op=min(ez(t, 15.6, 15.8), 1 - ez(t, 16.6, 17.0)),
             travel=span(t, 15.6, 16.2))
        caption(s, t, MG_PHASES)
    return s.svg()


# ---------------------------------------------------------------- picture 6: format 1

F1_DURATION = 18.0
F1_PHASES = [
    (0.6, 3.6, "Five bytes of header: the marker FL, the format version, the algorithm and the value type."),
    (3.6, 6.0, "Then the id of the data key, so a reader knows which key to fetch."),
    (6.0, 8.4, "A fresh random nonce of 24 bytes for every value."),
    (8.4, 10.8, "The ciphertext is exactly as long as the plaintext: 15 bytes for ada@example.com."),
    (10.8, 13.2, "The 16-byte tag authenticates the ciphertext and the associated data."),
    (13.2, 16.0, "Associated data: header, key id and field name. Change one or move the value, and reading fails."),
    (16.0, 18.0, "76 bytes in all: always 61 bytes more than the plaintext."),
]
BX, BY, BW, BH = 100, 470, 1400, 72
UNIT = BW / 76
F1_SEGS = (("marker", 2, "header", 1.0, 1.6), ("version", 1, "header", 1.3, 1.9), ("algorithm", 1, "header", 1.6, 2.2),
           ("value type", 1, "header", 1.9, 2.5), ("data key id", 16, "key", 3.8, 4.8), ("nonce", 24, "nonce", 6.2, 7.4),
           ("ciphertext", 15, "cipher", 9.9, 10.5), ("tag", 16, "tag", 11.0, 11.8))
F1_INSIDE = {"data key id": "7c1e4b02…", "nonce": "e2a91f0743c6…", "ciphertext": "a3f0c97d…", "tag": "5b8e21c4…"}
F1_CELLS = (("46 4C", 2, "marker FL", ""), ("01", 1, "version", "format 1"), ("01", 1, "algorithm", "XAES-256-GCM"),
            ("01", 1, "value type", "UTF-8 text"))


def format_1(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = F1_DURATION
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "Inside a stored value: format 1", 'The field customer.email holding "ada@example.com"', fi)

    # the header, enlarged
    zb = 1.0 if static else ez(t, 0.8, 1.4)
    s.rect(100, 190, 620, 180, stroke="line", r=18, shadow=True, op=zb)
    s.text(124, 222, "header · 5 bytes", size=16, weight=600, fill="muted", op=zb)
    cx = 124
    for i, (hexs, n, l1, l2) in enumerate(F1_CELLS):
        cw = 110 * n + 8 * (n - 1)
        co = 1.0 if static else ez(t, 1.2 + 0.35 * i, 1.7 + 0.35 * i)
        s.rect(cx, 240, cw, 64, fill="header", r=10, op=co)
        s.text(cx + cw / 2, 281, hexs, size=22, weight=700, font=MONO, fill="card", anchor="middle", op=co)
        s.text(cx + cw / 2, 330, l1, size=15, weight=600, anchor="middle", op=co)
        s.text(cx + cw / 2, 352, l2, size=14, fill="muted", anchor="middle", op=co)
        cx += cw + 8
    zc = 1.0 if static else ez(t, 2.0, 2.6)
    for x1, x2 in ((100, BX), (720, BX + 5 * UNIT)):
        s.add(f'<path d="M{x1},{372} L{x2:.1f},{BY - 26}" stroke="{s.c("boundary")}" stroke-width="2" '
              f'stroke-dasharray="6 6" opacity="{zc:.3f}"/>')

    # the bar
    off = 0
    ticks = {0: 0.0}
    for label, n, color, a, b in F1_SEGS:
        x, w = BX + off * UNIT, n * UNIT
        g = 1.0 if static else ez(t, a, b)
        if g > 0:
            s.rect(x + 1.5, BY, (w - 3) * g, BH, fill=color, r=8 if n > 1 else 4, op=0.95)
        inside = F1_INSIDE.get(label)
        if inside:
            s.text(x + 14, BY + 44, inside, size=17, weight=600, font=MONO, fill="card",
                   op=1.0 if static else ez(t, b - 0.2, b + 0.4))
            s.text(x + 4, BY + BH + 30, label, size=18, weight=600, fill=color, op=g)
            s.text(x + 4, BY + BH + 52, f"{n} bytes", size=16, fill="muted", op=g)
        off += n
        ticks[off] = g
        ticks[0] = max(ticks[0], g if off <= 2 else ticks[0])
    hg = 1.0 if static else ez(t, 1.9, 2.5)
    s.text(BX + 4, BY + BH + 30, "header", size=18, weight=600, fill="header", op=hg)
    s.text(BX + 4, BY + BH + 52, "5 bytes", size=16, fill="muted", op=hg)
    for o in (0, 5, 21, 45, 60, 76):
        anchor = "start" if o == 0 else "end" if o == 76 else "middle"
        s.text(BX + o * UNIT, BY - 12, str(o), size=15, font=MONO, fill="muted", anchor=anchor,
               op=ticks.get(o, 0.0) if o else hg)

    # the plaintext becomes the ciphertext
    if not static:
        a, ps, drop = ez(t, 8.5, 8.9), ez(t, 8.9, 9.7), ez(t, 9.7, 10.3)
        if a * (1 - drop) > 0:
            fill, soft = ("plain", "plain_soft") if ps < 0.5 else ("cipher", "cipher_soft")
            s.chip(BX + 52.5 * UNIT, lerp(410, BY + 36, drop), scrambled('"ada@example.com"', ps), fill, soft,
                   op=a * (1 - drop))

    # what the tag covers
    x21, x45 = BX + 21 * UNIT, BX + 45 * UNIT
    tb = 1.0 if static else ez(t, 12.0, 12.6)
    s.bracket(x45, BX + BW, 646, "tag", op=tb)
    s.text((x45 + BX + BW) / 2, 680, "the tag covers ciphertext and associated data", size=16, weight=600,
           fill="tag", anchor="middle", op=tb)
    ab = 1.0 if static else ez(t, 13.4, 14.0)
    s.rect(BX - 6, BY - 6, x21 - BX + 12, BH + 12, fill="none", stroke="plain", r=12, sw=3, op=ab)
    s.bracket(BX, x21, 646, "plain", op=ab)
    s.text((BX + x21) / 2, 682, "associated data: bytes 0 to 20", size=17, weight=600, font=MONO, fill="plain", anchor="middle", op=ab)
    fc = 1.0 if static else ez(t, 14.0, 14.6)
    s.text(526, 684, "+", size=28, weight=700, fill="plain", anchor="middle", op=fc)
    s.chip(670, 676, '"customer.email"', "plain", "plain_soft", op=fc)
    s.text(BX, 750, "Associated data is authenticated by the tag but not stored: "
                    "the field name comes from @EncryptedField.", size=18, fill="muted",
           op=1.0 if static else ez(t, 14.6, 15.2))

    ic = 1.0 if static else ez(t, 16.2, 16.8)
    s.rect(780, 190, 720, 180, stroke="line", r=18, shadow=True, op=ic)
    s.text(804, 258, "76 bytes = 15 + 61", size=40, weight=800, op=ic)
    s.text(804, 300, "Every value is 61 bytes longer than its plaintext.", size=18, fill="muted", op=ic)
    s.text(804, 330, "The shortest valid value has 61 bytes.", size=18, fill="muted", op=ic)

    if not static:
        caption(s, t, F1_PHASES)
    return s.svg()


# ---------------------------------------------------------------- picture 7: what the database sees

DV_DURATION = 14.0
DV_PHASES = [
    (0.6, 3.4, "One customer document, saved once without and once with OpenFLE."),
    (3.4, 6.8, "Without OpenFLE, anyone with the database, a backup or its logs reads every value."),
    (6.8, 10.4, "With OpenFLE, the annotated fields are binary subtype 0x80. The other fields stay readable."),
    (10.4, 14.0, "What stays visible: whether a field is set, and roughly how long its value is."),
]


def b64_start(key_id_hex):
    """The first characters mongosh shows for a format 1 value: header and the start of the key id."""
    import base64
    return base64.b64encode(bytes.fromhex("464c010101" + key_id_hex)).decode() + "…"


DV_LINES = ("{", "  _id: 'c-1',", "  name: 'Ada',", "  email: 'ada@example.com',", "  iban: 'DE89370400440532013000',",
            "  createdAt: ISODate('2026-12-13T09:30:00.000Z')", "}")
DV_ENCRYPTED = {3: f"  email: Binary.createFromBase64('{b64_start('7c1e4b02')}', 128),",
                4: f"  iban: Binary.createFromBase64('{b64_start('a94b6d11')}', 128),"}


def database_view(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = DV_DURATION
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "What the database sees", "The same customer document in mongosh, stored without and with OpenFLE", fi)

    for side, (x, title) in enumerate(((60, "Without OpenFLE"), (840, "With OpenFLE"))):
        op = 1.0 if static else ez(t, 0.6 + 0.4 * side, 1.2 + 0.4 * side)
        s.rect(x, 170, 700, 440, stroke="line", r=22, shadow=True, op=op)
        s.text(x + 28, 214, title, size=24, weight=700, op=op)
        s.text(x + 28, 242, "every value readable" if side == 0 else "annotated fields as binary subtype 0x80",
               size=16, fill="muted", op=op)
        for i, line in enumerate(DV_LINES):
            y = 296 + 40 * i
            lo = op if static else min(op, ez(t, 0.9 + 0.4 * side + 0.08 * i, 1.4 + 0.4 * side + 0.08 * i))
            if side == 0:
                if i in DV_ENCRYPTED:
                    hl = 1.0 if static else ez(t, 3.6 + 0.3 * (i - 3), 4.2 + 0.3 * (i - 3))
                    s.rect(x + 12, y - 27, 676, 38, fill="tag_soft", r=8, op=hl)
                    s.text(x + 672, y, "readable", size=15, weight=700, fill="tag", anchor="end", op=hl)
                s.text(x + 28, y, line, size=19, font=MONO, fill="plain" if i in DV_ENCRYPTED else "ink", op=lo)
            elif i in DV_ENCRYPTED:
                p = 1.0 if static else ez(t, 7.0 + 0.6 * (i - 3), 8.0 + 0.6 * (i - 3))
                if p >= 1:
                    s.rect(x + 12, y - 27, 676, 38, fill="cipher_soft", r=8)
                    s.lock(x + 26, y - 10)
                    s.text(x + 28, y, DV_ENCRYPTED[i], size=19, font=MONO, fill="cipher", weight=600)
                else:
                    key, value = line.split(": ", 1)
                    s.text(x + 28, y, f"{key}: ", size=19, font=MONO, op=lo)
                    s.text(x + 28 + 11.4 * (len(key) + 2), y, scrambled(value, p), size=19, font=MONO,
                           fill="plain" if p < 0.5 else "cipher", op=lo)
            else:
                s.text(x + 28, y, line, size=19, font=MONO, op=lo)

    lb = 1.0 if static else ez(t, 4.4, 5.0)
    s.circle(76, 650, 14, fill="tag", op=lb)
    s.cross(76, 650, color="card", op=lb, size=5)
    s.text(102, 657, "Readable by anyone with the database, a backup or its logs.", size=18, op=lb)
    rb = 1.0 if static else ez(t, 9.0, 9.6)
    s.lock(856, 645, color="cipher", op=rb)
    s.text(882, 657, "Ciphertext for them. Plaintext only inside the application.", size=18, op=rb)
    nb = 1.0 if static else ez(t, 10.6, 11.2)
    s.text(60, 728, "Still visible with OpenFLE: whether a field is set, and roughly how long its value is "
                    "(76 and 83 bytes here).", size=18, fill="muted", op=nb)
    s.text(60, 758, "Encrypted fields can only be queried with $exists, $type and null.", size=18, fill="muted", op=nb)

    if not static:
        caption(s, t, DV_PHASES)
    return s.svg()


# ---------------------------------------------------------------- picture 8: queryable fields

QE_DURATION = 22.0
QE_PHASES = [
    (0.6, 5.0, "Saving a queryable field: OpenFLE derives the nonce from the value with HMAC-SHA-256."),
    (5.0, 8.6, "XAES-256-GCM encrypts with that nonce. Algorithm 02 marks the value as queryable."),
    (8.6, 12.0, "The same address gives the same bytes again; another address gives other bytes."),
    (12.0, 16.4, "Searching: OpenFLE encrypts the operand the same way, and MongoDB finds it through its index."),
    (16.4, 19.6, "The matches come back and are decrypted. The plaintext never reaches MongoDB."),
    (19.6, 22.0, "The price: equal values show as equal bytes. Use it for fields with many distinct values."),
]
QE_STEPS = [
    ("synthetic nonce", "HMAC-SHA-256 over header, field name and value", 0.6, 5.0),
    ("XAES-256-GCM, algorithm 02", "same value, same field, same key: same bytes", 5.0, 8.6),
    ("search value", "the operand is encrypted the same way", 12.0, 16.4),
]
QE_ANN, QE_GRACE = "ann@example.org", "grace@example.com"
QE_ROWS = (("a-1", QE_ANN, "9f3a c07b…", 6.9), ("a-2", QE_GRACE, "e15d 42a8…", 9.4),
           ("a-3", QE_ANN, "9f3a c07b…", 10.8))


def qe_row_y(i):
    return 340 + 76 * i


def queryable(theme, t, static=False):
    s = Svg(theme)
    if static:
        t = QE_DURATION
    fi = 1.0 if static else ez(t, 0.0, 0.6)
    header(s, "Queryable fields", "The nonce comes from the value, so equal values give equal bytes and can be "
                                  "searched for", fi)

    # the application
    s.rect(60, 170, 440, 610, stroke="line", r=18, shadow=True, op=fi)
    s.text(84, 206, "application", size=16, weight=600, fill="muted", op=fi)
    s.text(84, 258, "accounts.save(account)", size=17, weight=600, font=MONO, op=fi)
    saving = QE_GRACE if 8.6 <= t < 10.0 and not static else QE_ANN
    s.chip(280, 306, saving, "plain", "plain_soft", w=300, op=fi)
    fo = 1.0 if static else ez(t, 12.0, 12.5)
    s.text(84, 418, 'accounts.findByEmail(email)', size=17, weight=600, font=MONO, op=fo)
    s.chip(280, 466, QE_ANN, "plain", "plain_soft", w=300, op=fo)
    ro = 1.0 if static else ez(t, 17.4, 18.0)
    s.text(84, 578, "2 accounts found", size=17, weight=700, fill="ok", op=ro)
    for i, rid in enumerate(("a-1", "a-3")):
        y = 630 + 58 * i
        s.rect(84, y - 24, 392, 48, stroke="line", r=12, op=ro)
        s.text(104, y + 6, rid, size=16, font=MONO, fill="muted", op=ro)
        s.lock(170, y - 4, color="plain", open_=1.0, op=ro)
        s.text(194, y + 6, QE_ANN, size=17, weight=600, font=MONO, fill="plain", op=ro)

    # OpenFLE
    steps_card(s, t, static, 540, 170, 520, "OpenFLE · account.email, queryable = true", QE_STEPS, fi)
    s.rect(540, 540, 520, 240, stroke="line", r=18, shadow=True, op=fi)
    s.text(564, 576, "same input, same output", size=16, weight=600, fill="muted", op=fi)
    vo = 1.0 if static else ez(t, 1.6, 2.1)
    no = 1.0 if static else ez(t, 3.0, 3.5)
    co = 1.0 if static else ez(t, 6.0, 6.5)
    grace = not static and 8.6 <= t < 10.0
    s.text(564, 626, "value", size=16, fill="muted", op=vo)
    s.chip(830, 620, QE_GRACE if grace else QE_ANN, "plain", "plain_soft", w=300, op=vo)
    s.text(564, 684, "nonce", size=16, fill="muted", op=no)
    s.chip(830, 678, "c41d 08e2 …" if grace else "3b07 5e91 …", "nonce", "nonce_soft", w=300, op=no)
    s.text(564, 742, "stored", size=16, fill="muted", op=co)
    s.chip(830, 736, "02 · e15d 42a8 …" if grace else "02 · 9f3a c07b …", "cipher", "cipher_soft", w=300, op=co)
    eq = 1.0 if static else ez(t, 14.0, 14.5)
    s.check(1012, 736, op=eq)

    # MongoDB
    mongodb(s, 1100, 170, 440, 610, fi)
    panel(s, 1124, 230, 392, 526, "accounts", "unique index on email", fi)
    hit = 1.0 if static else ez(t, 14.8, 15.4)
    for i, (rid, _, bytes_, at) in enumerate(QE_ROWS):
        y = qe_row_y(i)
        op = 1.0 if static else ez(t, at, at + 0.5)
        match = hit if rid != "a-2" else 0.0
        s.rect(1144, y - 28, 352, 56, stroke="line", r=12, op=op)
        s.rect(1144, y - 28, 352, 56, fill="key_soft", stroke="key", r=12, op=op * match)
        s.text(1164, y + 6, rid, size=16, font=MONO, fill="muted", op=op)
        s.lock(1226, y - 4, op=op)
        s.text(1250, y + 6, "02 · " + bytes_, size=17, weight=700, font=MONO, fill="cipher", op=op)
        s.check(1470, y, op=op * match)
    same = 1.0 if static else ez(t, 11.2, 11.8)
    s.add(f'<path d="M1504,{qe_row_y(0)} h14 V{qe_row_y(2)} h-14" fill="none" stroke="{s.c("nonce")}" '
          f'stroke-width="3" stroke-linejoin="round" stroke-linecap="round" opacity="{same:.3f}"/>')
    s.text(1320, qe_row_y(3) + 4, "a-1 and a-3: the same bytes", size=16, weight=600, fill="nonce",
           anchor="middle", op=same)
    s.text(1320, qe_row_y(3) + 30, "a-2: other bytes", size=16, fill="muted", anchor="middle", op=same)

    if not static:
        flow(s, (500, 306), (564, 300), "plain", op=min(ez(t, 0.8, 1.0), 1 - ez(t, 2.0, 2.4)),
             travel=span(t, 0.9, 1.9))
        flow(s, (1060, 736), (1144, qe_row_y(0)), "cipher", op=min(ez(t, 6.2, 6.4), 1 - ez(t, 7.4, 7.8)),
             travel=span(t, 6.3, 7.1))
        for i, start in ((1, 8.7), (2, 10.1)):
            flow(s, (500, 306), (564, 300), "plain", op=min(ez(t, start, start + 0.2), 1 - ez(t, start + 0.6, start + 0.8)),
                 travel=span(t, start + 0.05, start + 0.5))
            flow(s, (1060, 736), (1144, qe_row_y(i)), "cipher",
                 op=min(ez(t, start + 0.5, start + 0.7), 1 - ez(t, start + 1.1, start + 1.3)),
                 travel=span(t, start + 0.55, start + 1.05))
        flow(s, (500, 466), (564, 484), "plain", op=min(ez(t, 12.3, 12.5), 1 - ez(t, 13.4, 13.8)),
             travel=span(t, 12.4, 13.3))
        flow(s, (1060, 736), (1124, 288), "cipher", op=min(ez(t, 13.8, 14.0), 1 - ez(t, 15.0, 15.4)),
             travel=span(t, 13.9, 14.8))
        flow(s, (1144, qe_row_y(0)), (1060, 736), "cipher", op=min(ez(t, 16.4, 16.6), 1 - ez(t, 17.2, 17.5)),
             travel=span(t, 16.5, 17.0))
        flow(s, (540, 620), (476, 630), "plain", op=min(ez(t, 16.9, 17.1), 1 - ez(t, 17.8, 18.1)),
             travel=span(t, 17.0, 17.4))
        caption(s, t, QE_PHASES)
    return s.svg()


# ---------------------------------------------------------------- rendering

SCENES = {
    "queryable": (queryable, QE_DURATION),
    "write-and-read": (write_and_read, DURATION),
    "key-levels": (key_levels, KL_DURATION),
    "rotate-master-key": (rotate_master, RM_DURATION),
    "rotate-data-key": (rotate_data_key, RD_DURATION),
    "migration": (migration, MG_DURATION),
    "format-1": (format_1, F1_DURATION),
    "database-view": (database_view, DV_DURATION),
}


def png(svg_text, path, tmp):
    src = os.path.join(tmp, os.path.basename(path) + ".svg")
    with open(src, "w") as f:
        f.write(svg_text)
    # pango's CoreText backend misses fonts installed by the user; fontconfig finds them
    env = dict(os.environ, PANGOCAIRO_BACKEND="fc")
    subprocess.run(["rsvg-convert", "-w", str(W), "-h", str(H), "-o", path, src], check=True, env=env)


def render_frames(scene, duration, theme, tmp):
    """Renders every frame of one theme into tmp as f0000.png, f0001.png and so on."""
    frames = int(round(duration / FRAME))
    with ThreadPoolExecutor(max_workers=os.cpu_count() or 4) as pool:
        list(pool.map(lambda i: png(scene(theme, i * FRAME), os.path.join(tmp, f"f{i:04d}.png"), tmp),
                      range(frames)))
    return os.path.join(tmp, "f%04d.png")


def gif(name, pattern, out, tmp):
    """One palette for the whole GIF and no dithering, so flat areas do not shimmer. A frame lasts exactly
    3/100 s, the finest step a GIF keeps steady across browsers."""
    palette = os.path.join(tmp, "palette.png")
    raw = os.path.join(tmp, "raw.gif")
    rate = f"{round(1 / FRAME, 4)}"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", rate, "-i", pattern,
                    "-vf", "palettegen=max_colors=128:stats_mode=full", palette], check=True)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", rate, "-i", pattern, "-i", palette,
                    "-lavfi", "paletteuse=dither=none:diff_mode=rectangle", "-loop", "0", raw], check=True)
    subprocess.run(["gifsicle", "-O3", "--lossy=20", raw, "-o", os.path.join(out, f"{name}.gif")], check=True)


def videos(name, theme, pattern, out):
    """The same frames as H.264 in MP4, which every browser plays: a quarter of the GIF, with the full colour
    range. VP9 in WebM came out larger for these flat pictures, so there is no second format."""
    rate = f"{round(1 / FRAME, 4)}"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", rate, "-i", pattern,
                    "-c:v", "libx264", "-preset", "veryslow", "-tune", "animation", "-crf", "24",
                    "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-an",
                    os.path.join(out, f"{name}-{theme}.mp4")], check=True)


def main():
    out = os.path.abspath(sys.argv[1])
    os.makedirs(out, exist_ok=True)
    only = next((a.split("=", 1)[1].split(",") for a in sys.argv if a.startswith("--only=")), list(SCENES))
    video_dir = next((os.path.abspath(a.split("=", 1)[1]) for a in sys.argv if a.startswith("--video-dir=")), None)
    if video_dir:
        os.makedirs(video_dir, exist_ok=True)
    for name in only:
        scene, duration = SCENES[name]
        with tempfile.TemporaryDirectory() as tmp:
            for theme in THEMES:
                static = scene(theme, 0.0, static=True)
                with open(os.path.join(out, f"{name}-{theme}.svg"), "w") as f:
                    f.write(static)
                png(static, os.path.join(out, f"{name}-{theme}.png"), tmp)
            if "--static" in sys.argv:
                continue
            for theme in THEMES:
                if theme != "light" and not video_dir:
                    continue
                with tempfile.TemporaryDirectory() as frames:
                    pattern = render_frames(scene, duration, theme, frames)
                    if theme == "light" and "--no-gif" not in sys.argv:
                        gif(name, pattern, out, frames)
                    if video_dir:
                        videos(name, theme, pattern, video_dir)


if __name__ == "__main__":
    for tool in ("rsvg-convert", "ffmpeg", "gifsicle"):
        if not shutil.which(tool):
            sys.exit(f"{tool} is needed")
    main()
