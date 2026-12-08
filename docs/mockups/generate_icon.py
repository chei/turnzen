#!/usr/bin/env python3
"""Generate the Turnzen launcher icon: four ensō stones in a crosscut on a wooden board.

Writes the adaptive icon's layers into app-android's res: the board (wood, grain, grid) as
vector drawables, and the stones and the monochrome (themed-icon) layer as WebP images at every
density, because the stones' hundreds of bristles would make a vector drawable of some 300 KB.
Also writes a preview, icon.png, next to this script. Needs Pillow (pip install pillow). Run it
again after changing anything here; the output is deterministic (every random choice comes from
a fixed seed).

Each stone is one brush stroke made of many bristles. A bristle is a thin filled shape that
follows the stroke at its own place across the brush, thins as the brush dries and tapers to a
point where its ink runs out, so the end of the stroke turns dry and stringy ("flying white").
Two painters drew the stones, each in their own hand: black firm and clockwise, white lighter,
counter-clockwise and drier. See DESIGN.md, "Launcher icon".
"""
import math
import os
import random

from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "..", "app-android", "src", "main", "res")

WOOD_A, WOOD_B, GRAIN, LINE = "#E2BF7E", "#CFA562", "#A97F3F", "#5A4A2E"
DEMO_GROUND = "#8DB6E0"
SHADOW = "#3B2C14"

ARTISTS = {
    # Black: firm, clockwise from lower left, a heavy pooled start, a short dry tail.
    "black": dict(dir=1, start=205, start_j=25, sweep=(376, 392), w=(1.0, 0.06), press_dip=0.10,
                  dry_from=0.80, dry_edge=0.25, ellipse=0.035, bristles=54, color="#15171A",
                  wobble=0.03),
    # White: lighter, counter-clockwise from lower left, swells midway, a longer dry tail.
    "white": dict(dir=-1, start=130, start_j=25, sweep=(378, 392), w=(0.92, 0.10), press_dip=-0.06,
                  dry_from=0.68, dry_edge=0.2, ellipse=0.05, bristles=48, color="#F6F3EC",
                  wobble=0.045),
}

# The crosscut: two lines each way, black on one diagonal and white on the other.
LINES = [40, 68]
RADIUS, WIDTH = 8.0, 10.4
# (column, row, painter, seed, extra sweep, turn; both in degrees). The upper-left stone's stroke
# is drawn on 25° further: at launcher size its gap read as unfinished. It is also turned 150°:
# its head, flat on the outer side, sat on the upper-left diagonal, parallel to the launcher's
# round mask, and read as a light rim cutting into the stone (December 2026).
STONES = [(0, 0, "black", 111, 25, 150), (1, 1, "black", 112, 0, 0), (1, 0, "white", 121, 0, 0), (0, 1, "white", 122, 0, 0)]


class Noise:
    """A smooth wobble: a few sines with random amplitudes and phases."""

    def __init__(self, rnd, k=4):
        self.terms = [(rnd.uniform(0.5, 1) / (j + 1), j + 1, rnd.uniform(0, 6.283)) for j in range(k)]

    def __call__(self, x):
        return sum(a * math.sin(f * x + p) for a, f, p in self.terms)


def brush_ring(cx, cy, artist, seed, extra=0, turn=0):
    """One ensō stone as a list of bristle outlines (lists of points)."""
    A = ARTISTS[artist]
    rnd = random.Random(seed)
    start = A["start"] + rnd.uniform(-A["start_j"], A["start_j"]) + turn
    sweep = (rnd.uniform(*A["sweep"]) + extra) * A["dir"]
    tilt = rnd.uniform(0, math.pi)
    nr, nw = Noise(rnd), Noise(rnd)
    wscale = WIDTH * (A["w"][0] + rnd.uniform(-A["w"][1], A["w"][1]))
    n = 120

    def center(t):
        a = math.radians(start + sweep * t)
        e = 1 + A["ellipse"] * math.cos(2 * (a - tilt))
        r = RADIUS * e * (1 + A["wobble"] * nr(a) * 0.5)
        return a, cx + r * math.cos(a), cy + r * math.sin(a)

    def width(t):
        head = 1 + 0.14 * math.exp(-t / 0.05)  # the brush pressed down at the start
        mid = 1 - A["press_dip"] * math.sin(math.pi * t)
        tail = 1 if t < 0.85 else 1 - 0.45 * ((t - 0.85) / 0.15) ** 1.5
        return wscale * head * mid * tail * (1 + 0.06 * nw(t * 9))

    bristles = []
    nb = A["bristles"]
    for b in range(nb):
        u = -1 + 2 * (b + rnd.uniform(0.15, 0.85)) / nb  # place across the brush, -1 inner .. 1 outer
        edge = abs(u)
        # Touch-down: rounded on the outer side, so the head reads as a pressed brush.
        t0 = (0.075 * (1 - math.sqrt(max(0, 1 - u ** 2))) ** 0.8 if u > 0 else 0.012 * edge)
        t0 += rnd.uniform(0, 0.01)
        # Ink runs out: the edges first, a few bristles carry to the very end.
        if rnd.random() < 0.22:
            t1 = rnd.uniform(0.96, 1.0)
        else:
            t1 = rnd.uniform(A["dry_from"], 1.0) - A["dry_edge"] * 0.35 * edge ** 2
        bn = Noise(rnd, 3)
        sw = wscale / nb * rnd.uniform(2.6, 3.4) * (0.7 + 0.3 * (1 - edge))
        lat = 0.02 + 0.05 * edge ** 3  # edge bristles wander more: a ragged contour
        left, right = [], []
        steps = max(8, int(n * (t1 - t0)))
        for i in range(steps + 1):
            t = t0 + (t1 - t0) * i / steps
            a, x, y = center(t)
            dry = max(0.0, (t - A["dry_from"]) / (1 - A["dry_from"]))
            off = (u * (1 + 0.10 * dry) + lat * bn(t * 16)) * width(t) / 2
            px, py = x + off * math.cos(a), y + off * math.sin(a)
            k = sw * (1 - 0.55 * dry ** 0.8) * min(1, (t1 - t) / 0.07 + 0.05) * min(1, (t - t0) / 0.02 + 0.35)
            k = max(k, 0.04)
            left.append((px + k / 2 * math.cos(a), py + k / 2 * math.sin(a)))
            right.append((px - k / 2 * math.cos(a), py - k / 2 * math.sin(a)))
        bristles.append(simplify(left) + simplify(right)[::-1])
    return bristles


def simplify(pts, tol=0.02):
    """Ramer–Douglas–Peucker: drop points that lie within tol of the line (keeps the XML small)."""
    if len(pts) < 3:
        return pts
    (x0, y0), (x1, y1) = pts[0], pts[-1]
    dx, dy = x1 - x0, y1 - y0
    norm = math.hypot(dx, dy) or 1e-9
    far, idx = 0.0, 0
    for i in range(1, len(pts) - 1):
        d = abs(dy * (pts[i][0] - x0) - dx * (pts[i][1] - y0)) / norm
        if d > far:
            far, idx = d, i
    if far <= tol:
        return [pts[0], pts[-1]]
    return simplify(pts[: idx + 1], tol)[:-1] + simplify(pts[idx:], tol)


def path_data(shapes, dx=0.0, dy=0.0):
    out = []
    for pts in shapes:
        out.append("M" + "L".join(f"{x + dx:.2f},{y + dy:.2f}" for x, y in pts) + "Z")
    return "".join(out)


def grain_paths():
    rnd = random.Random(7)
    out = []
    for k in range(10):
        y = 4 + k * 11 + rnd.uniform(-3, 3)
        amp = rnd.uniform(1.5, 3.5)
        out.append((f"M0,{y:.1f} C30,{y - amp:.1f} 60,{y + amp:.1f} 108,{y - amp / 2:.1f}",
                    round(rnd.uniform(1.5, 4), 1)))
    return out


def grid_path():
    return "".join(f"M0,{v} L108,{v} M{v},0 L{v},108 " for v in LINES).strip()


STONE_SHAPES = [(LINES[c], LINES[r], artist, brush_ring(LINES[c], LINES[r], artist, seed, extra, turn))
                for c, r, artist, seed, extra, turn in STONES]

# ---- Android vector drawables ------------------------------------------------------------

HEAD = ('<?xml version="1.0" encoding="utf-8"?>\n'
        "<!-- Generated by docs/mockups/generate_icon.py; edit that, not this. -->\n")
VEC = ('<vector xmlns:android="http://schemas.android.com/apk/res/android"{aapt}\n'
       '    android:width="108dp"\n    android:height="108dp"\n'
       '    android:viewportWidth="108"\n    android:viewportHeight="108">\n')


def board_xml(ground):
    if ground is None:
        aapt = '\n    xmlns:aapt="http://schemas.android.com/aapt"'
        body = ('    <path android:pathData="M0,0h108v108h-108z">\n'
                '        <aapt:attr name="android:fillColor">\n'
                '            <gradient android:type="linear" android:startX="0" android:startY="0"\n'
                f'                android:endX="108" android:endY="108" android:startColor="{WOOD_A}"\n'
                f'                android:endColor="{WOOD_B}" />\n'
                '        </aapt:attr>\n    </path>\n')
        body += "".join(f'    <path android:pathData="{d}" android:strokeColor="{GRAIN}"\n'
                        f'        android:strokeWidth="{w}" android:strokeAlpha="0.1" />\n'
                        for d, w in grain_paths())
    else:
        aapt = ""
        body = f'    <path android:pathData="M0,0h108v108h-108z" android:fillColor="{ground}" />\n'
    body += (f'    <path android:pathData="{grid_path()}" android:strokeColor="{LINE}"\n'
             '        android:strokeWidth="1.1" android:strokeAlpha="0.5" />\n')
    return HEAD + VEC.format(aapt=aapt) + body + "</vector>\n"


def write(name, text):
    with open(os.path.join(RES, "drawable", name), "w") as f:
        f.write(text)


write("ic_launcher_background.xml", board_xml(None))
write("ic_launcher_demo_background.xml", board_xml(DEMO_GROUND))

# ---- the stones as images ------------------------------------------------------------------

DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
SUPERSAMPLE = 4  # drawn this much larger, then scaled down: smooth bristle edges


def rgb(hex_):
    return tuple(int(hex_[i:i + 2], 16) for i in (1, 3, 5))


def mask(shapes, px, dx=0.0, dy=0.0):
    """The union of the shapes, drawn opaque on a px×px canvas (108 units across)."""
    m = Image.new("L", (px, px), 0)
    d = ImageDraw.Draw(m)
    k = px / 108
    for pts in shapes:
        d.polygon([((x + dx) * k, (y + dy) * k) for x, y in pts], fill=255)
    return m


def layer(px, mono):
    """The stones at px×px, transparent elsewhere."""
    big = px * SUPERSAMPLE
    img = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    for _, _, artist, shapes in STONE_SHAPES:
        if mono:
            color, alpha = (255, 255, 255), 0.45 if artist == "white" else 1.0
        else:
            color, alpha = rgb(ARTISTS[artist]["color"]), 1.0
            if artist == "white":  # a soft shadow, so white paint reads on the wood
                sh = mask(shapes, big, 0.6, 0.9).point(lambda v: int(v * 0.22))
                img.alpha_composite(Image.merge("RGBA", (*[Image.new("L", (big, big), c) for c in rgb(SHADOW)], sh)))
        m = mask(shapes, big).point(lambda v, a=alpha: int(v * a))
        img.alpha_composite(Image.merge("RGBA", (*[Image.new("L", (big, big), c) for c in color], m)))
    return img.resize((px, px), Image.LANCZOS)


for density, scale in DENSITIES.items():
    folder = os.path.join(RES, f"mipmap-{density}")
    os.makedirs(folder, exist_ok=True)
    px = round(108 * scale)
    layer(px, mono=False).save(os.path.join(folder, "ic_launcher_foreground.webp"), lossless=True)
    layer(px, mono=True).save(os.path.join(folder, "ic_launcher_monochrome.webp"), lossless=True)

# ---- preview: the full 108×108 canvas; launchers show the middle 72×72 under a mask ------

PREVIEW = 432
board = Image.new("RGBA", (PREVIEW, PREVIEW))
a, b = rgb(WOOD_A), rgb(WOOD_B)
px = board.load()
for y in range(PREVIEW):
    for x in range(PREVIEW):
        t = (x + y) / (2 * PREVIEW)
        px[x, y] = tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3)) + (255,)
over = Image.new("RGBA", (PREVIEW, PREVIEW), (0, 0, 0, 0))
d = ImageDraw.Draw(over)
k = PREVIEW / 108
for v in LINES:
    d.line([(0, v * k), (PREVIEW, v * k)], fill=rgb(LINE) + (128,), width=round(1.1 * k))
    d.line([(v * k, 0), (v * k, PREVIEW)], fill=rgb(LINE) + (128,), width=round(1.1 * k))
board.alpha_composite(over)
board.alpha_composite(layer(PREVIEW, mono=False))
board.convert("RGB").save(os.path.join(HERE, "icon.png"))
