#!/usr/bin/env python3
"""Generate the ensō shown over "No games waiting for you".

The ensō is painted, not drawn: one stroke of a loaded brush, made of a few hundred bristles.
Each bristle carries its own amount of ink, follows the stroke at its own place across the
brush, wanders a little, and runs dry at its own point; a drying bristle no longer leaves a
continuous line but breaks up where it skips over the paper ("flying white"). The brush is
pressed down at the start, where the ink pools and bleeds a little into the paper, lifts
slightly over the top, and the stroke ends in a dry, split tail that passes the start.

The result is an alpha mask (white ink on transparency), which the app tints with the
`ink` token, so it follows light and dark themes. Written to app-android's
res/drawable-nodpi/enso.webp, plus a dark-ink preview, enso.png, next to this script (the
02b mockup uses it). Needs Pillow and NumPy. Deterministic: every random choice comes from a
fixed seed. See DESIGN.md, "Empty state".
"""
import math
import os
import random

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "..", "app-android", "src", "main", "res")

SIZE = 900  # px, final; the app shows it at 200dp, so this is xxxhdpi with a margin
SS = 2  # drawn this much larger, then scaled down
N = SIZE * SS
SEED = 20261207

# Proportions, as shares of the image width.
RADIUS = 0.36  # the stroke's centre line
BRUSH = 0.085  # the brush's full width at the start
START = 118  # degrees, clockwise from 3 o'clock: the brush comes down at the lower left
SWEEP = 346  # and runs clockwise, its dry tail just past the start
BRISTLES = 260


class Noise:
    """A smooth 1-D wobble: a few sines with random amplitudes and phases."""

    def __init__(self, rnd, k=5, base=1.0):
        self.terms = [(rnd.uniform(0.4, 1) / (j + 1), base * (j + 1) * rnd.uniform(0.8, 1.25),
                       rnd.uniform(0, 6.283)) for j in range(k)]

    def __call__(self, x):
        return sum(a * math.sin(f * x + p) for a, f, p in self.terms)


rnd = random.Random(SEED)
cx = cy = N / 2
R = RADIUS * N
W = BRUSH * N
n_radius, n_width, n_ink = Noise(rnd, 4), Noise(rnd, 4), Noise(rnd, 3)


def centre(t):
    """The stroke's centre line at t in [0, 1]: angle and point. Slightly egg-shaped, as a hand draws."""
    a = math.radians(START + SWEEP * t)
    r = R * (1 + 0.028 * n_radius(a * 1.0) + 0.03 * math.cos(2 * (a - 0.7)) - 0.035 * t)
    return a, cx + r * math.cos(a), cy + r * math.sin(a)


def width(t):
    """The brush's width: pressed at the start, lighter over the top, spreading as it dries."""
    press = 1 + 0.35 * math.exp(-t / 0.035)
    lift = 1 - 0.28 * math.sin(math.pi * min(1, t / 0.75)) ** 1.5
    spread = 1 + 0.25 * max(0, (t - 0.72) / 0.28) ** 1.4
    return W * press * lift * spread * (1 + 0.05 * n_width(t * 11))


def ink_left(t):
    """How much ink the brush still carries (1 full .. 0 dry)."""
    return max(0.0, 1 - max(0, (t - 0.42) / 0.58) ** 1.6 + 0.04 * n_ink(t * 7))


acc = np.ones((N, N), np.float32)  # "1 - coverage", multiplied down by each bristle

steps_total = 1400
for b in range(BRISTLES):
    u = -1 + 2 * (b + rnd.uniform(0.1, 0.9)) / BRISTLES  # place across the brush, -1 inner .. 1 outer
    edge = abs(u)
    load = rnd.uniform(0.5, 0.85) * (1 - 0.3 * edge ** 2)  # this bristle's own ink
    # The brush meets the paper rounded: edge bristles touch down a little later.
    t0 = 0.035 * (1 - math.sqrt(max(0.0, 1 - u * u))) ** 0.7 + rnd.uniform(0, 0.003)
    # And it dries from its edges in: most bristles lift off in the last third, a few go on.
    reach = rnd.random()
    if reach < 0.18:
        t1 = rnd.uniform(0.97, 1.0)
    else:
        t1 = 1.0 - (0.06 + 0.32 * edge ** 1.3) * rnd.uniform(0.4, 1.3)
    t1 = min(1.0, max(t0 + 0.3, t1))
    wander = Noise(rnd, 3, base=2.0)
    skip = Noise(rnd, 6, base=9.0)  # where a dry bristle skips over the paper
    skip_bias = rnd.uniform(-0.4, 0.4)
    thick = W / BRISTLES * rnd.uniform(1.6, 2.8)

    layer = Image.new("L", (N, N), 0)
    d = ImageDraw.Draw(layer)
    steps = max(20, int(steps_total * (t1 - t0)))
    left, right = [], []

    def flush():
        if len(left) > 1:
            d.polygon(left + right[::-1], fill=255)
        left.clear()
        right.clear()

    for i in range(steps + 1):
        t = t0 + (t1 - t0) * i / steps
        a, x, y = centre(t)
        ink = ink_left(t)
        dry = 1 - ink
        # Dry bristles fan out and wander; wet ones stay in their place.
        off = (u * (1 + 0.12 * dry) + (0.012 + 0.06 * dry) * wander(t * 14)) * width(t) / 2
        px, py = x + off * math.cos(a), y + off * math.sin(a)
        k = thick * (0.45 + 0.55 * ink)
        k *= min(1.0, (t1 - t) / 0.05 + 0.08)  # tapers where it lifts off
        k *= min(1.0, (t - t0) / 0.01 + 0.5)
        # Flying white: past the wet part a bristle skips, more often the drier it is.
        if dry > 0.15 and skip(t * 3) + skip_bias > 1.6 - 2.4 * dry:
            flush()
            continue
        if k < 0.35:
            flush()
            continue
        nx, ny = math.cos(a) * k / 2, math.sin(a) * k / 2
        left.append((px + nx, py + ny))
        right.append((px - nx, py - ny))
    flush()

    m = np.asarray(layer, np.float32) / 255
    acc *= 1 - m * load

# Ink pooled where the brush came down: a soft, denser blot with a slight bleed.
a0, x0, y0 = centre(0.03)
pool = Image.new("L", (N, N), 0)
ImageDraw.Draw(pool).ellipse([x0 - W * 0.66, y0 - W * 0.66, x0 + W * 0.66, y0 + W * 0.66], fill=255)
pool = np.asarray(pool.filter(ImageFilter.GaussianBlur(W * 0.18)), np.float32) / 255
stroke = 1 - acc
cover = np.clip(stroke + pool * 0.9 * (stroke > 0.02), 0, 1)

# A wet edge bleeds a hair into the paper; paper fibre makes the ink uneven.
img = Image.fromarray((cover * 255).astype(np.uint8))
bleed = np.asarray(img.filter(ImageFilter.GaussianBlur(SS * 1.1)), np.float32) / 255
cover = np.maximum(cover, bleed * 0.55)
nrnd = np.random.default_rng(SEED)
fibre = np.asarray(
    Image.fromarray((nrnd.random((N // 6, N // 6)) * 255).astype(np.uint8)).resize((N, N), Image.BICUBIC),
    np.float32) / 255
grain = np.asarray(Image.fromarray((nrnd.random((N, N)) * 255).astype(np.uint8)).filter(
    ImageFilter.GaussianBlur(SS * 0.6)), np.float32) / 255
# Fibre shows where the ink is thin; a full load of ink is deep and even.
cover = cover * (1 - (1 - cover) ** 0.5 * (0.3 * (1 - fibre) + 0.2 * (1 - grain)))
cover = np.clip(cover * 1.08, 0, 1)

alpha = Image.fromarray((cover * 255).astype(np.uint8)).resize((SIZE, SIZE), Image.LANCZOS)
white = Image.merge("RGBA", (*[Image.new("L", (SIZE, SIZE), 255)] * 3, alpha))
out = os.path.join(RES, "drawable-nodpi")
os.makedirs(out, exist_ok=True)
white.save(os.path.join(out, "enso.webp"), quality=90, alpha_quality=90, method=6)

# Preview in the light theme's ink, on transparency (the 02b mockup places it on its surface).
ink = Image.merge("RGBA", (Image.new("L", (SIZE, SIZE), 0x1F), Image.new("L", (SIZE, SIZE), 0x2A),
                           Image.new("L", (SIZE, SIZE), 0x26), alpha))
ink.resize((SIZE // 2, SIZE // 2), Image.LANCZOS).save(os.path.join(HERE, "enso.png"), optimize=True)
