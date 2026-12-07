#!/usr/bin/env python3
"""Generate Turnzen MVP screen mockups as SVG (390x844 phone frame)."""
import colorsys
import math
import os

W, H = 390, 844
# Write the SVGs next to this script — that is where they live in the repo.
OUT = os.path.dirname(os.path.abspath(__file__))
os.makedirs(OUT, exist_ok=True)

# ---- tokens ---------------------------------------------------------------
BG = "#F2F3F0"        # cool neutral surface
INK = "#1F2A26"       # primary text
INK2 = "#6B7470"      # secondary text
LINE = "#D6DAD5"      # hairlines
ACCENT = "#2E4A7D"    # indigo: server-changing actions, trial mode
ACCENT_SOFT = "#E4E9F2"
URGENT = "#B8483E"
BOARD = "#D9B778"     # muted kaya
BOARD_LINE = "#5A4A2E"
WHITE = "#F7F5F0"
BLACK = "#15171A"
FONT = "'IBM Plex Sans', 'Segoe UI', Roboto, sans-serif"

# Server marks: each server's colour, from its own web presence (OGS light blue, DGS sand).
# Only ever a 4dp bar or a small dot, never a fill — see DESIGN.md, "Telling servers apart".
OGS = "#5E9FD6"
DGS = "#C2A66E"

LIGHT = dict(BG=BG, INK=INK, INK2=INK2, LINE=LINE, ACCENT="#2E54C0", ACCENT_SOFT=ACCENT_SOFT,
             URGENT=URGENT, OGS=OGS, DGS=DGS, ON_ACCENT="#FFFFFF")
DARK = dict(BG="#1C2124", INK="#E9ECE8", INK2="#97A09C", LINE="#333A38", ACCENT="#93A9D6",
            ACCENT_SOFT="#243049", URGENT="#DB7B70", OGS="#6F9FC8", DGS="#A99368", ON_ACCENT="#14181A")
ON_ACCENT = "#FFFFFF"


def use_palette(palette):
    """Swap the colour tokens the drawing functions read (they are module globals)."""
    globals().update(palette)

STATUS_H = 44


def esc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def text(x, y, s, size=15, weight=400, fill=None, anchor="start", extra=""):
    fill = fill or INK  # read at call time, so the dark palette applies
    return (f'<text x="{x}" y="{y}" font-family="{FONT}" font-size="{size}" '
            f'font-weight="{weight}" fill="{fill}" text-anchor="{anchor}" {extra}>{esc(s)}</text>')


def frame_open():
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" '
            f'viewBox="0 0 {W} {H}">'
            f'<rect width="{W}" height="{H}" fill="{BG}"/>')


def status_bar():
    return (text(20, 29, "9:41", 14, 600) +
            f'<rect x="{W-42}" y="18" width="22" height="11" rx="2.5" fill="none" stroke="{INK}" stroke-width="1.2"/>'
            f'<rect x="{W-40}" y="20" width="14" height="7" rx="1" fill="{INK}"/>')


def hairline(y, x1=20, x2=W - 20):
    return f'<line x1="{x1}" y1="{y}" x2="{x2}" y2="{y}" stroke="{LINE}" stroke-width="1"/>'


def stone_icon(cx, cy, r, color):
    return f'<circle cx="{cx}" cy="{cy}" r="{r}" fill="{color}" stroke="{INK}" stroke-width="1"/>'


def enso(cx, cy, r, color=None):
    """The ensō over "No games waiting for you": one brush stroke, left open, running dry at
    the end. Same shape as Enso.kt in the app."""
    color = color or INK
    W_ = r * 0.26
    start, sweep = math.radians(115), math.radians(325)

    def pt(t, off):
        a = start + sweep * t
        rr = r * (1 + 0.03 * math.sin(2 * math.pi * t * 1.4 + 0.6) - 0.02 * t) + off
        return cx + rr * math.cos(a), cy + rr * math.sin(a)

    def width(t):
        head = 0.75 + 0.25 * min(1, t / 0.06) ** 0.5
        body = 0.8 + 0.2 * math.cos(2 * math.pi * (t - 0.08) * 1.2)
        return W_ * head * body

    def strand(lo, hi, end, n=120):
        outer, inner = [], []
        mid = (lo + hi) / 2
        for i in range(n + 1):
            t = end * i / n
            w = width(t)
            taper = max(0.0, (end - t) / 0.22) ** 0.8 if t > end - 0.22 else 1.0
            half = (hi - lo) / 2 * taper
            outer.append(pt(t, w * (mid + half - 0.5)))
            inner.append(pt(t, w * (mid - half - 0.5)))
        d = "M" + " L".join(f"{x:.1f},{y:.1f}" for x, y in outer + inner[::-1]) + "Z"
        return f'<path d="{d}" fill="{color}"/>'

    s = strand(0, 1, 0.86)
    for lo, hi, end in [(0, 0.22, 0.97), (0.28, 0.45, 0.93), (0.52, 0.66, 1.0), (0.72, 0.86, 0.95), (0.9, 1.0, 0.9)]:
        s += strand(lo, hi, end)
    x, y = pt(0, 0)
    return s + f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{width(0) / 2:.1f}" fill="{color}"/>'


def settings_title():
    """Settings is a detail of the games list: a back arrow before its title, no bottom bar."""
    y = 80
    s = (f'<path d="M24 {y} H40 M24 {y} L31 {y - 7} M24 {y} L31 {y + 7}" fill="none" '
         f'stroke="{INK}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>')
    return s + text(56, y + 9, "Settings", 26, 600)


def button(x, y, w, h, label, primary=False, disabled=False):
    if primary:
        fill = ACCENT if not disabled else LINE
        col = ON_ACCENT if not disabled else INK2
        return (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{h/2}" fill="{fill}"/>' +
                text(x + w / 2, y + h / 2 + 5, label, 15, 500, col, "middle"))
    col = INK if not disabled else INK2
    return (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{h/2}" fill="none" stroke="{LINE}" stroke-width="1"/>' +
            text(x + w / 2, y + h / 2 + 5, label, 15, 400, col, "middle"))


# ---- board ---------------------------------------------------------------
LETTERS = "ABCDEFGHJKLMNOPQRST"


def coord(n, s):
    col = LETTERS.index(s[0])
    row = int(s[1:])
    return col, n - row  # x index, y index from top


def board(n, y0, stones, last=None, trial=(), trial_mode=False, coords=True):
    """stones: list of (coord, 'B'|'W'); trial: list of coords, alternating starting with player color."""
    cell = W / n
    off = cell / 2
    r = cell * 0.46
    s = f'<rect x="0" y="{y0}" width="{W}" height="{W}" fill="{BOARD}"/>'
    for i in range(n):
        p = off + i * cell
        s += (f'<line x1="{off}" y1="{y0+p}" x2="{W-off}" y2="{y0+p}" stroke="{BOARD_LINE}" stroke-width="0.8"/>'
              f'<line x1="{p}" y1="{y0+off}" x2="{p}" y2="{y0+W-off}" stroke="{BOARD_LINE}" stroke-width="0.8"/>')
    hoshi = {19: [3, 9, 15], 13: [3, 6, 9], 9: [2, 4, 6]}[n]
    for a in hoshi:
        for b in hoshi:
            s += f'<circle cx="{off+a*cell}" cy="{y0+off+b*cell}" r="{cell*0.1}" fill="{BOARD_LINE}"/>'
    if coords:
        for i in range(n):
            s += text(off + i * cell, y0 + W - 3, LETTERS[i], max(8, cell * 0.32), 400, BOARD_LINE, "middle")
            s += text(3, y0 + off + i * cell + cell * 0.12, str(n - i), max(8, cell * 0.32), 400, BOARD_LINE, "start")
    for c, color in stones:
        x, y = coord(n, c)
        s += (f'<circle cx="{off+x*cell}" cy="{y0+off+y*cell}" r="{r}" '
              f'fill="{BLACK if color=="B" else WHITE}" stroke="{BLACK}" stroke-width="{0.6 if color=="W" else 0}"/>')
    if last:
        x, y = coord(n, last[0])
        dot = WHITE if last[1] == "B" else BLACK
        s += f'<circle cx="{off+x*cell}" cy="{y0+off+y*cell}" r="{r*0.28}" fill="{dot}"/>'
    for i, (c, color) in enumerate(trial):
        x, y = coord(n, c)
        cx, cy = off + x * cell, y0 + off + y * cell
        fillc = BLACK if color == "B" else WHITE
        numc = WHITE if color == "B" else BLACK
        s += (f'<circle cx="{cx}" cy="{cy}" r="{r}" fill="{fillc}" opacity="0.9"/>'
              f'<circle cx="{cx}" cy="{cy}" r="{r+1.2}" fill="none" stroke="{ACCENT}" stroke-width="1.6"/>' +
              text(cx, cy + r * 0.4, str(i + 1), r * 1.15, 600, numc, "middle"))
    if trial_mode:
        s += (f'<rect x="0" y="{y0}" width="{W}" height="3" fill="{ACCENT}"/>'
              f'<rect x="0" y="{y0+W-3}" width="{W}" height="3" fill="{ACCENT}"/>')
    return s, y0 + W


# a plausible mid-game 19x19 position
STONES_19 = [
    ("Q16", "B"), ("D4", "W"), ("Q4", "B"), ("D16", "W"), ("R14", "B"), ("C14", "W"),
    ("F17", "B"), ("F3", "W"), ("D3", "B"), ("E3", "W"), ("C3", "B"), ("C4", "W"),
    ("D2", "B"), ("B4", "W"), ("O17", "B"), ("Q10", "W"), ("R10", "B"), ("Q9", "W"),
    ("R9", "B"), ("Q8", "W"), ("R7", "B"), ("P12", "W"), ("O3", "B"), ("K16", "W"),
    ("K17", "B"), ("J16", "W"), ("H17", "B"), ("L16", "W"), ("K4", "B"), ("K3", "W"),
    ("J3", "B"), ("L3", "W"), ("L4", "B"), ("M4", "W"), ("L5", "B"), ("M3", "W"),
    ("R12", "B"), ("Q12", "W"), ("Q13", "B"), ("P13", "W"), ("P14", "B"), ("O14", "W"),
]
LAST_19 = ("O14", "W")
TRIAL_19 = [("O15", "B"), ("N15", "W"), ("N16", "B"), ("M15", "W")]

STONES_9 = [("C7", "B"), ("G3", "W"), ("G7", "B"), ("C3", "W"), ("E7", "B"), ("E3", "W"),
            ("F4", "B"), ("F5", "W"), ("G5", "B"), ("E5", "W"), ("D5", "B"), ("D4", "W")]
LAST_9 = ("D4", "W")


# The header is three lines (name, colour, move); the board starts under them.
BOARD_TOP = 122


def header_game(opp, rank, you, mv, time_left, urgent=False):
    s = f'<rect x="20" y="52" width="24" height="1" fill="none"/>'
    s += text(20, 66, f"{opp} ({rank})", 16, 600)
    s += text(20, 86, f"You play {you}", 13, 400, INK2)
    s += text(20, 104, f"Move {mv}", 13, 400, INK2)
    s += text(W - 20, 66, time_left, 15, 600, URGENT if urgent else INK, "end")
    s += text(W - 20, 86, "to move", 13, 400, INK2, "end")
    return s


def nav_triangle(cx, cy, forward, bar, tint):
    """A media-transport glyph: a triangle, optionally with an end bar."""
    w, h = 9, 11
    if forward:
        tri = f"{cx-w/2},{cy-h/2} {cx+w/2},{cy} {cx-w/2},{cy+h/2}"
    else:
        tri = f"{cx+w/2},{cy-h/2} {cx-w/2},{cy} {cx+w/2},{cy+h/2}"
    s = f'<polygon points="{tri}" fill="{tint}"/>'
    if bar:
        bx = cx + w / 2 + 2 if forward else cx - w / 2 - 4
        s += f'<rect x="{bx}" y="{cy-h/2}" width="2.5" height="{h}" rx="1.2" fill="{tint}"/>'
    return s


def move_nav(y, mv, live=True, back_enabled=True, forward_enabled=False):
    """Five outlined pills: start, back, the cursor's move number, forward, end.

    The counter pill is highlighted (accent on accent_soft) when the board shows exactly
    the server position, which is the state the screen is about — see DESIGN.md.
    """
    h, gap = 44, 8
    w = (W - 40 - 4 * gap) / 5
    s = ""
    cells = [
        ("skip_back", back_enabled),
        ("step_back", back_enabled),
        ("counter", True),
        ("step_fwd", forward_enabled),
        ("skip_fwd", forward_enabled),
    ]
    for i, (kind, enabled) in enumerate(cells):
        x = 20 + i * (w + gap)
        cx, cy = x + w / 2, y + h / 2
        highlighted = kind == "counter" and live
        stroke = ACCENT if highlighted else LINE
        fill = ACCENT_SOFT if highlighted else "none"
        s += (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{h/2}" '
              f'fill="{fill}" stroke="{stroke}" stroke-width="1"/>')
        tint = INK if enabled else LINE
        if kind == "counter":
            s += text(cx, cy + 6, f"{mv}", 18, 600 if highlighted else 500,
                      ACCENT if highlighted else INK, "middle")
        else:
            s += nav_triangle(cx, cy, "fwd" in kind, "skip" in kind, tint)
    return s


# ---- screens -------------------------------------------------------------
def screen_signin():
    s = frame_open() + status_bar()
    s += stone_icon(W / 2 - 12, 190, 16, BLACK) + stone_icon(W / 2 + 12, 190, 16, WHITE)
    s += text(W / 2, 250, "Turnzen", 30, 600, INK, "middle")
    for i, (label, val) in enumerate([("DGS username", "csaba"), ("DGS password", "••••••••••")]):
        y = 340 + i * 76
        s += text(20, y, label, 13, 400, INK2)
        s += text(20, y + 30, val, 17, 400, INK)
        s += hairline(y + 42)
    s += button(20, 520, W - 40, 50, "Sign in", primary=True)
    s += text(W / 2, 606, "Turnzen signs you in with your Dragon Go Server account.", 12, 400, INK2, "middle")
    s += text(W / 2, 680, "Register a Dragon Go Server account on the web", 14, 500, ACCENT, "middle")
    return s + "</svg>"


def screen_games(empty=False, offline=False):
    s = frame_open() + status_bar()
    s += text(20, 88, "Your move", 26, 600)
    if empty:
        s += enso(W / 2, 350, 48)
        s += text(W / 2, 430, "No games waiting for you", 17, 500, INK, "middle")
        return s + "</svg>"
    if offline:
        # Built like the empty state, not like an error: nothing is red, and the action
        # that resolves it is on screen. No icon — see DESIGN.md.
        s += text(W / 2, 400, "Can't reach Dragon Go Server", 17, 500, INK, "middle")
        s += text(W / 2, 424, "Check your connection and try again.", 14, 400, INK2, "middle")
        s += button(W / 2 - 90, 460, 180, 48, "Try again")
        return s + "</svg>"
    s += text(W - 20, 88, "3", 16, 500, INK2, "end")
    rows = [
        ("mkvtl", "7k", "19x19", "black", 87, "3 d 4 h", False, "18 min ago"),
        ("hana_go", "9k", "13x13, H2", "white", 34, "6 h", True, "2 h ago"),
        ("BerndW", "6k", "19x19", "black", 142, "5 d", False, "yesterday"),
    ]
    y = 120
    for opp, rank, size, you, mv, left, urgent, when in rows:
        s += text(20, y + 25, f"{opp} ({rank})", 16, 600)
        s += text(20, y + 46, f"{size}, move {mv}, last move {when}", 13, 400, INK2)
        s += text(W - 20, y + 25, left, 15, 600, URGENT if urgent else INK, "end")
        s += text(W - 20, y + 46, "left", 13, 400, INK2, "end")
        y += 72
        s += hairline(y)
    return s + "</svg>"


def action_row_y(above=0):
    """The Skip / Send row sits at the bottom edge of the board screen, 16 above it (and above
    whatever line sits at that edge, [above] tall). An open game has no bottom bar."""
    return H - above - 16 - 48


def screen_board(n, stones, last, trial=(), trial_mode=False):
    s = frame_open() + status_bar()
    s += header_game("mkvtl", "7k", "black", 87 if n == 19 else 12, "3 d 4 h" if n == 19 else "22 h")
    b, yend = board(n, BOARD_TOP, stones, last, trial, trial_mode)
    s += b
    # below the board: move navigation, then the action row at the bottom edge. No trial
    # caption or hint line — the numbered stones and the counter already say where the board
    # stands.
    y = yend + 20
    played = 87 if n == 19 else 12
    # On a trial the cursor has walked past the server position, so the counter is a
    # plain pill; on the server position itself it is the highlighted one.
    s += move_nav(y, played + len(trial) if trial_mode else played,
                  live=not trial_mode, forward_enabled=trial_mode)
    y = action_row_y()
    bw = (W - 40 - 12) / 2
    s += button(20, y, bw, 48, "Skip")
    if trial_mode:
        s += button(20 + bw + 12, y, bw, 48, f"Send {trial[0][0]}", primary=True)
    else:
        s += button(20 + bw + 12, y, bw, 48, "Send", primary=True, disabled=True)
    return s + "</svg>"


def switch(right, cy, on=True):
    """A Material switch (52x32), its right edge at [right]: accent track and white thumb when on."""
    x = right - 52
    if on:
        return (f'<rect x="{x}" y="{cy - 16}" width="52" height="32" rx="16" fill="{ACCENT}"/>'
                f'<circle cx="{x + 36}" cy="{cy}" r="12" fill="{ON_ACCENT}"/>')
    return (f'<rect x="{x + 1}" y="{cy - 15}" width="50" height="30" rx="15" fill="none" stroke="{INK2}" stroke-width="2"/>'
            f'<circle cx="{x + 16}" cy="{cy}" r="8" fill="{INK2}"/>')


def screen_settings():
    s = frame_open() + status_bar()
    s += settings_title()
    groups = [
        ("Account", [("Dragon Go Server", "csaba"), ("Server", "dragongoserver.net"), ("Sign out", None)]),
        ("Board", [("Coordinates", "On"), ("Mark last move", "On"), ("Number trial stones", "On")]),
        ("About", [("Version", "0.1.0"), ("License", "MIT"), ("Source code", None), ("Report a problem", None)]),
    ]
    y = 120
    for title, rows in groups:
        s += text(20, y, title, 13, 500, INK2)
        y += 14
        for label, val in rows:
            y += 40
            col = ACCENT if val is None and label in ("Sign out", "Source code", "Report a problem") else INK
            s += text(20, y, label, 16, 400, col)
            if val == "On":
                s += switch(W - 20, y - 5)
            elif val:
                s += text(W - 20, y, val, 15, 400, INK2, "end")
            s += hairline(y + 14)
        y += 48
    return s + "</svg>"


# ---- two servers (OGS support, designed September 2026) -------------------
def server_bar(x, y, h, color):
    """The server mark on a list row: a 4dp rounded bar at the row's leading edge."""
    return f'<rect x="{x}" y="{y}" width="4" height="{h}" rx="2" fill="{color}"/>'


def server_dot(cx, cy, color, r=4):
    return f'<circle cx="{cx}" cy="{cy}" r="{r}" fill="{color}"/>'


def account_button(cx, cy, attention=False):
    """The way to Settings: the user's own icon, one only — OGS's picture whenever OGS is
    signed in (DGS has no pictures), and an urgent dot when a server signed the user out."""
    s = f'<rect x="{cx - 15}" y="{cy - 15}" width="30" height="30" rx="4" fill="{LINE}"/>'
    for dx, dy in ((-9, -9), (1, -9), (-9, 1), (1, 1), (-4, -4)):
        s += f'<rect x="{cx + dx}" y="{cy + dy}" width="8" height="8" fill="{INK2}"/>'
    if attention:
        s += f'<circle cx="{cx + 14}" cy="{cy - 14}" r="6" fill="{BG}"/>'
        s += f'<circle cx="{cx + 14}" cy="{cy - 14}" r="4" fill="{URGENT}"/>'
    return s


def messages_button(cx, cy, unread=2):
    """The way to Messages, before the account button: an envelope in ink2, and the unread
    messages from players as an accent pill at its top end."""
    s = (f'<rect x="{cx - 9}" y="{cy - 6}" width="18" height="12" rx="2" fill="none" '
         f'stroke="{INK2}" stroke-width="1.6"/>'
         f'<path d="M{cx - 9} {cy - 6} L{cx} {cy + 1} L{cx + 9} {cy - 6}" fill="none" '
         f'stroke="{INK2}" stroke-width="1.6" stroke-linejoin="round"/>')
    if unread:
        s += f'<circle cx="{cx + 10}" cy="{cy - 9}" r="9" fill="{BG}"/>'
        s += f'<circle cx="{cx + 10}" cy="{cy - 9}" r="7" fill="{ACCENT}"/>'
        s += text(cx + 10, cy - 5.5, str(unread), 10, 600, ON_ACCENT, "middle")
    return s


def games_tabs(y, counts=("3", "7")):
    s = ""
    tabs = [("Your turn", counts[0]), ("All games", counts[1]), ("Finished", None)]
    # The tabs have the whole width; the buttons are in the row above (screen_games_two_servers).
    tw = (W - 40) / 3
    for i, (label, count) in enumerate(tabs):
        cx = 20 + tw * i + tw / 2
        col = ACCENT if i == 0 else INK2
        s += text(cx - (6 if count else 0), y, label, 14, 500 if i == 0 else 400, col, "middle")
        if count:
            s += text(cx + 38, y, count, 13, 400, col, "middle")
    s += f'<rect x="20" y="{y + 12}" width="{W - 40}" height="2" fill="{LINE}"/>'
    s += f'<rect x="20" y="{y + 12}" width="{tw}" height="2" fill="{ACCENT}"/>'
    return s


def player_tint(key):
    """The app's PlayerColors, ported: a light background and a dark letter from an FNV-1a hash."""
    h = 2166136261
    for byte in key.encode("utf-8"):
        h = ((h ^ byte) * 16777619) & 0xFFFFFFFF
    hue, bits = h % 360, h // 360
    sat = (0.6, 0.75, 0.9)[bits % 3]
    light = (0.74, 0.8, 0.86)[bits // 3 % 3]
    letter = (0.15, 0.2)[bits // 9 % 2]

    def hexed(l, s_):
        r, g, b = colorsys.hls_to_rgb(hue / 360, l, s_)
        return "#%02X%02X%02X" % (round(r * 255), round(g * 255), round(b * 255))
    return hexed(light, sat), hexed(letter, 0.6)


def player_icon(cx, cy, name, picture, server="dgs"):
    """The opponent's icon: a square with soft corners on OGS, a circle on DGS, so the shape
    tells the server. A picture where the server has one (a stand-in pattern here); otherwise
    the initial, in colours made from the player's name — the same in light and dark theme."""
    rx = 4 if server == "ogs" else 18
    if picture:
        s = f'<rect x="{cx - 18}" y="{cy - 18}" width="36" height="36" rx="{rx}" fill="{LINE}"/>'
        # A Gravatar-like block pattern.
        for dx, dy in ((-8, -8), (2, -8), (-8, 2), (2, 2), (-3, -3)):
            s += f'<rect x="{cx + dx}" y="{cy + dy}" width="6" height="6" fill="{INK2}"/>'
        return s
    bg, fg = player_tint(f"{server}:{name.lower()}")
    s = f'<rect x="{cx - 18}" y="{cy - 18}" width="36" height="36" rx="{rx}" fill="{bg}"/>'
    return s + text(cx, cy + 6, name.lstrip("_")[0].upper(), 18, 600, fg, "middle")


def screen_games_two_servers():
    s = frame_open() + status_bar()
    # Upright: the name, and the ways to Messages and Settings, in a row above the tabs.
    s += text(20, 80, "Turnzen", 22, 600)
    s += messages_button(W - 80, 74) + account_button(W - 32, 74)
    s += games_tabs(136)
    rows = [
        (OGS, "hana_go", "4k", "13x13, move 34, 18 min ago", "6 h", True),
        (DGS, "mkvtl", "7k", "19x19, move 87, 2 h ago", "3 d 4 h", False),
        (OGS, "kaya_r", "?", "9x9, move 12, yesterday", "2 d 20 h", True),
        (DGS, "BerndW", "6k", "19x19, move 141, 3 d ago", "5 d 2 h", False),
        (DGS, "nori_88", "8k", "13x13, move 58, 4 d ago", "6 d", False),
    ]
    y = 160
    for color, opp, rank, line, left, urgent in rows:
        s += server_bar(8, y + 16, 40, color)
        # OGS sends each player's picture; DGS has none, and neither has kaya_r, so those rows
        # show the initial in the player's own colours.
        s += player_icon(38, y + 36, opp, picture=color == OGS and opp != "kaya_r",
                         server="ogs" if color == OGS else "dgs")
        s += text(68, y + 30, f"{opp} ({rank})", 16, 600)
        s += text(68, y + 51, line, 13, 400, INK2)
        s += text(W - 20, y + 41, left, 15, 600, URGENT if urgent else INK, "end")
        y += 72
        s += hairline(y)
    # One server did not answer: one quiet line, the other server's games stay.
    s += text(20, y + 34, "Online Go Server didn't answer · Try again", 13, 400, INK2)
    return s + "</svg>"


def signin_panel(y, color, name, state, form=False, handle=None):
    """One server's half of the sign-in screen. state: out | in."""
    s = server_bar(20, y, 22, color)
    s += text(34, y + 17, name, 17, 600)
    if state == "in":
        s += text(20, y + 50, f"Signed in as {handle}", 15, 400, INK)
        s += text(W - 20, y + 50, "Sign out", 15, 500, ACCENT, "end")
        return s, y + 80
    if form:
        for i, (label, val) in enumerate([("Username", ""), ("Password", "")]):
            yy = y + 56 + i * 66
            s += text(20, yy, label, 13, 400, INK2)
            s += hairline(yy + 34)
        s += button(20, y + 196, W - 40, 48, "Sign in to DGS")
        s += text(20, y + 276, "Register a Dragon Go Server account", 13, 500, ACCENT)
        return s, y + 300
    s += text(20, y + 50, "Signs in on the server's own page; Turnzen never", 13, 400, INK2)
    s += text(20, y + 68, "sees your password.", 13, 400, INK2)
    s += button(20, y + 86, W - 40, 48, "Sign in with Online Go Server")
    s += text(20, y + 162, "Register an Online Go Server account", 13, 500, ACCENT)
    return s, y + 186


def screen_signin_two_servers(ogs_in=False, dgs_in=False):
    s = frame_open() + status_bar()
    s += stone_icon(W / 2 - 12, 92, 14, BLACK) + stone_icon(W / 2 + 12, 92, 14, WHITE)
    s += text(W / 2, 142, "Turnzen", 28, 600, INK, "middle")
    s += text(W / 2, 168, "Sign in to one server or both.", 14, 400, INK2, "middle")
    y = 206
    part, y = signin_panel(y, OGS, "Online Go Server", "in" if ogs_in else "out", handle="kiseido")
    s += part + hairline(y)
    part, y = signin_panel(y + 24, DGS, "Dragon Go Server", "in" if dgs_in else "out", form=True, handle="csaba")
    s += part
    s += button(20, H - 84, W - 40, 50, "Continue", primary=True, disabled=not (ogs_in or dgs_in))
    return s + "</svg>"


def screen_settings_two_servers():
    s = frame_open() + status_bar()
    s += settings_title()
    y = 120
    sections = [
        (OGS, "Online Go Server", [("Signed in as", "kiseido"), ("Open on the web", None), ("Sign out", None)]),
        (DGS, "Dragon Go Server", [("Signed in as", "csaba"), ("Server", "dragongoserver.net"), ("Sign out", None)]),
        (None, "Board", [("Coordinates", "On"), ("Mark last move", "On")]),
        (None, "Appearance", [("Theme", "System")]),
    ]
    for color, title, rows in sections:
        if color:
            s += server_dot(24, y - 4, color)
            s += text(36, y, title, 13, 500, INK2)
        else:
            s += text(20, y, title, 13, 500, INK2)
        y += 14
        for label, val in rows:
            y += 40
            col = ACCENT if val is None else INK
            s += text(20, y, label, 16, 400, col)
            if val == "On":
                s += switch(W - 20, y - 5)
            elif val:
                s += text(W - 20, y, val, 15, 400, INK2, "end")
            s += hairline(y + 14)
        y += 44
    return s + "</svg>"


def screen_board_header_two_servers():
    """Top of the board screen: the server dot beside the opponent's name."""
    s = frame_open() + status_bar()
    s += server_dot(24, 61, OGS)
    s += text(36, 66, "hana_go (4k)", 16, 600)
    s += text(20, 86, "You play white", 13, 400, INK2)
    s += text(20, 104, "Move 34", 13, 400, INK2)
    s += text(W - 20, 66, "6 h", 15, 600, URGENT, "end")
    s += text(W - 20, 86, "to move", 13, 400, INK2, "end")
    b, yend = board(13, BOARD_TOP, [("D4", "B"), ("K10", "W"), ("K4", "B"), ("D10", "W"), ("G7", "B")],
                    ("G7", "B"), coords=False)
    s += b
    s += text(20, yend + 40, "Game info · Online Go Server · game 7000001", 13, 400, INK2)
    return s + "</svg>"


def outbox_line(message, action, bottom=H):
    """The line about the move that has just left, at the bottom edge of whatever screen the
    user is on: flat, a hairline over it."""
    y = bottom - 44
    s = f'<rect x="0" y="{y}" width="{W}" height="44" fill="{BG}"/>' + hairline(y, 0, W)
    s += text(20, y + 27, message, 14)
    s += text(W - 20, y + 27, action, 14, 500, ACCENT, "end")
    return s


def screen_board_comment(writing=False):
    """The board with the opponent's message above the action row; writing, the comment field
    open in place above it, and Send, which goes in one tap, at the bottom edge."""
    s = frame_open() + status_bar()
    s += header_game("mkvtl", "7k", "black", 12, "22 h")
    trial = (("E6", "B"),) if writing else ()
    b, yend = board(9, BOARD_TOP, STONES_9, LAST_9, trial, trial_mode=writing)
    s += b
    y = yend + 20
    s += move_nav(y, 13 if writing else 12, live=not writing, forward_enabled=writing)
    y += 44
    # The comment for the next move: a text action, or the field it opens, between the move
    # navigation and the action row, so a slip off the forward buttons never lands on Send.
    if writing:
        s += text(36, y + 34, "Thanks, I think it holds", 16)
        s += f'<rect x="20" y="{y + 50}" width="{W - 40}" height="2" fill="{ACCENT}"/>'
        y += 60
    else:
        s += text(24, y + 30, "Add a comment", 14, 500, ACCENT)
        y += 46
    # Comments: below everything above them that is operated, with the free space under them
    # taking up the difference, so they never move a button.
    y += 4 + 18
    # The writer leads the text on its line; their next part goes without the name.
    s += (f'<text x="20" y="{y}" font-family="{FONT}" font-size="16" fill="{INK}">'
          f'<tspan font-weight="600">mkvtl: </tspan>{esc("Not sure about that one.")}</text>')
    s += text(20, y + 22, "We'll see. Your move!", 16)
    assert y + 22 + 16 <= action_row_y(), "comments run into the action row"
    y = action_row_y()
    bw = (W - 40 - 12) / 2
    s += button(20, y, bw, 48, "Skip")
    s += button(20 + bw + 12, y, bw, 48, "Send E6" if writing else "Send", primary=True, disabled=not writing)
    return s + "</svg>"


def screen_board_send_failed():
    """On the next game, after the move sent from the last one did not get through."""
    s = frame_open() + status_bar()
    s += header_game("hana_go", "9k", "white", 8, "6 h")
    b, yend = board(9, BOARD_TOP, STONES_9, LAST_9)
    s += b
    y = yend + 20
    s += move_nav(y, 8)
    y += 44
    s += text(24, y + 30, "Add a comment", 14, 500, ACCENT)
    y = action_row_y(above=44)
    bw = (W - 40 - 12) / 2
    s += button(20, y, bw, 48, "Skip")
    s += button(20 + bw + 12, y, bw, 48, "Send", primary=True, disabled=True)
    s += outbox_line("E6 to mkvtl wasn't sent", "Open")
    return s + "</svg>"


# ---- conditional moves (designed December 2026, see docs/conditional-moves.md) ----------
# The 19x19 game from 03: the user plays black; the opponent's last stone is O14.
# No server keeps conditional moves, so the phone does: it sends O15 now, and N16 by itself
# if the opponent answers N15.


def ghost(n, y0, c, color):
    """A stone that is not on the board yet but is expected or ready: a ghost of the stone
    (32% opacity, as dead stones are drawn) inside a dashed accent ring."""
    cell = W / n
    off = cell / 2
    r = cell * 0.46
    x, y = coord(n, c)
    cx, cy = off + x * cell, y0 + off + y * cell
    fillc = BLACK if color == "B" else WHITE
    return (f'<circle cx="{cx}" cy="{cy}" r="{r}" fill="{fillc}" opacity="0.32"/>'
            f'<circle cx="{cx}" cy="{cy}" r="{r + 1.2}" fill="none" stroke="{ACCENT}" '
            f'stroke-width="1.6" stroke-dasharray="3 2"/>')


def send_two_line(x, y, w, h, first, second):
    """The primary Send button with a second, smaller line naming the answer that goes later."""
    return (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{h/2}" fill="{ACCENT}"/>' +
            text(x + w / 2, y + 21, first, 15, 500, ON_ACCENT, "middle") +
            text(x + w / 2, y + 38, second, 12, 400, ON_ACCENT, "middle",
                 extra='opacity="0.85"'))


def screen_board_conditional(state):
    """state: send — a three-stone trial with the cursor on the third: Send names the move
                     and the answer that will follow;
              wait — O15 is sent, the opponent is to move: the expected reply and the ready
                     answer as ghosts, one line about them with Cancel."""
    s = frame_open() + status_bar()
    if state == "wait":
        s += text(20, 66, "mkvtl (7k)", 16, 600)
        s += text(20, 86, "You play black", 13, 400, INK2)
        s += text(20, 104, "Move 88", 13, 400, INK2)
        s += text(W - 20, 66, "4 d 1 h", 15, 400, INK2, "end")
        s += text(W - 20, 86, "their move", 13, 400, INK2, "end")
        b, yend = board(19, BOARD_TOP, STONES_19 + [("O15", "B")], ("O15", "B"))
        s += b + ghost(19, BOARD_TOP, "N15", "W") + ghost(19, BOARD_TOP, "N16", "B")
        mv, live = 88, True
    else:
        s += header_game("mkvtl", "7k", "black", 87, "3 d 4 h")
        trial = [("O15", "B"), ("N15", "W"), ("N16", "B")]
        b, yend = board(19, BOARD_TOP, STONES_19, LAST_19, trial, trial_mode=True)
        s += b
        mv, live = 90, False
    y = yend + 20
    s += move_nav(y, mv, live=live, forward_enabled=False, back_enabled=True)
    y += 44
    if state == "wait":
        s += text(24, y + 30, "If N15, your phone plays N16", 14, 400, INK)
        s += text(W - 24, y + 30, "Cancel", 14, 500, ACCENT, "end")
    else:
        s += text(24, y + 30, "Add a comment", 14, 500, ACCENT)
    y = action_row_y()
    bw = (W - 40 - 12) / 2
    s += button(20, y, bw, 48, "Skip")
    if state == "wait":
        s += text(20 + bw + 12 + bw / 2, y + 29, "Waiting for opponent", 15, 400, INK2, "middle")
    else:
        s += send_two_line(20 + bw + 12, y, bw, 48, "Send O15", "then N16 if N15")
    return s + "</svg>"


def screen_settings_conditional():
    """Settings: the switch in its own group, off by default, saying who plays the answer and
    how late it can be."""
    s = frame_open() + status_bar()
    s += settings_title()
    y = 120
    s += text(20, y, "Board", 13, 500, INK2)
    y += 14
    for label in ("Coordinates", "Mark last move", "Number trial stones"):
        y += 40
        s += text(20, y, label, 16)
        s += switch(W - 20, y - 5)
        s += hairline(y + 14)
    y += 58
    s += text(20, y, "Playing", 13, 500, INK2)
    y += 54
    s += text(20, y - 10, "Conditional moves", 16)
    for i, line in enumerate(("Send a move with your answer to the reply",
                              "you expect. Your phone plays the answer",
                              "when it next checks, within about 15 min",
                              "while it is on and online.")):
        s += text(20, y + 12 + 18 * i, line, 13, 400, INK2)
    s += switch(W - 20, y + 4)
    s += hairline(y + 82)
    return s + "</svg>"


def screen_messages():
    """The Messages screen: back arrow and title, two tabs, and the conversations with players,
    one row per player, an unread one in bold with an accent dot; "Load older" under the last."""
    s = frame_open() + status_bar()
    y = 80
    s += (f'<path d="M24 {y} H40 M24 {y} L31 {y - 7} M24 {y} L31 {y + 7}" fill="none" '
          f'stroke="{INK}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>')
    s += text(56, y + 9, "Messages", 26, 600)
    ty = 136
    tabs = [("Players", "2", ACCENT), ("Server", "1", INK2)]
    tw = (W - 40) / 2
    for i, (label, count, col) in enumerate(tabs):
        cx = 20 + tw * i + tw / 2
        s += text(cx - (6 if count else 0), ty, label, 14, 500 if i == 0 else 400, col, "middle")
        if count:
            s += text(cx + 30, ty, count, 13, 400, ACCENT if i == 0 else INK2, "middle")
    s += f'<rect x="20" y="{ty + 12}" width="{W - 40}" height="2" fill="{LINE}"/>'
    s += f'<rect x="20" y="{ty + 12}" width="{tw}" height="2" fill="{ACCENT}"/>'
    rows = [
        ("kito (7k)", "kito", "kito invites you to a game", "5 h", True),
        ("mkvtl (5k)", "mkvtl", "Thanks for the game! I'll be travelling…", "1 d", True),
        ("hana_go (4k)", "hana_go", "You: Sure, send me an invitation.", "20 d", False),
        ("tsuke_42 (6k)", "tsuke_42", "Good game, well played", "1 Nov", False),
    ]
    y = 160
    for title, name, line, when, unread in rows:
        s += server_bar(8, y + 16, 40, DGS)
        s += player_icon(38, y + 36, name, picture=False)
        s += text(68, y + 30, title, 16, 700 if unread else 400)
        if unread:
            s += f'<circle cx="{W - 20 - len(when) * 7 - 12}" cy="{y + 25}" r="4" fill="{ACCENT}"/>'
        s += text(W - 20, y + 30, when, 13, 400, INK2, "end")
        s += text(68, y + 51, line, 13, 400, INK2)
        y += 72
        s += hairline(y)
    s += button(W / 2 - 100, y + 24, 200, 44, "Load older")
    return s + "</svg>"


def bubble(y, lines, mine, time, subject=None):
    """A chat bubble: theirs on the left in LINE, the user's on the right in ACCENT_SOFT, the
    corner on the writer's side squared off; a changed subject as a small bold first line."""
    width = max([len(l) for l in lines] + [len(subject or "")]) * 7.6 + 24
    height = 18 * len(lines) + (18 if subject else 0) + 30
    x = W - 20 - width if mine else 20
    fill = ACCENT_SOFT if mine else LINE
    r = 16
    # Rounded on every corner but the bottom one on the writer's side.
    s = f'<rect x="{x}" y="{y}" width="{width}" height="{height}" rx="{r}" fill="{fill}"/>'
    sq = x + width - r if mine else x
    s += f'<rect x="{sq}" y="{y + height - r}" width="{r}" height="{r}" rx="4" fill="{fill}"/>'
    ty = y + 22
    if subject:
        s += text(x + 12, ty, subject, 13, 600, INK2)
        ty += 18
    for l in lines:
        s += text(x + 12, ty, l, 15)
        ty += 18
    s += text(x + width - 12, y + height - 9, time, 11, 400, INK2, "end")
    return s, height


def screen_chat():
    """A conversation as a chat: the player in the header, day dividers, their bubbles left
    and the user's right, a changed subject heading its bubble, the field at the foot."""
    s = frame_open() + status_bar()
    y = 80
    s += (f'<path d="M24 {y} H40 M24 {y} L31 {y - 7} M24 {y} L31 {y + 7}" fill="none" '
          f'stroke="{INK}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>')
    s += player_icon(72, y, "mkvtl", picture=False)
    s += text(98, y - 2, "mkvtl (5k)", 20, 600)
    s += f'<circle cx="102" cy="{y + 15}" r="4" fill="{DGS}"/>'
    s += text(112, y + 20, "Mika · DGS", 13, 400, INK2)
    s += text(W - 20, y + 5, "Mark as unread", 14, 500, ACCENT, "end")
    s += hairline(112, 0, W)
    y = 146
    s += text(W / 2, y, "Thu 3 Dec", 13, 400, INK2, "middle")
    y += 14
    for lines, mine, time, subject, gap in [
        (["Good luck in the league!"], False, "18:20", "About our game", 0),
        (["Thanks, you too!"], True, "19:02", None, 12),
    ]:
        y += gap
        b, h = bubble(y, lines, mine, time, subject)
        s += b
        y += h
    y += 32
    s += text(W / 2, y, "Yesterday", 13, 400, INK2, "middle")
    y += 14
    for lines, mine, time, subject, gap in [
        (["Thanks for the game! I'll be", "travelling next week, so my", "moves may be slow."], False, "09:14",
         "Our game", 0),
        (["See you on the board."], False, "09:15", None, 4),
        (["Safe travels!"], True, "21:40", None, 12),
    ]:
        y += gap
        b, h = bubble(y, lines, mine, time, subject)
        s += b
        y += h
    fy = H - 74
    s += hairline(fy, 0, W)
    s += text(20, fy + 38, "Message", 16, 400, INK2)
    s += f'<line x1="20" y1="{fy + 50}" x2="{W - 124}" y2="{fy + 50}" stroke="{LINE}" stroke-width="1"/>'
    s += button(W - 116, fy + 14, 96, 44, "Send", primary=True, disabled=True)
    return s + "</svg>"


screens = {
    "01-signin": screen_signin(),
    "02-games-your-move": screen_games(),
    "02b-games-empty": screen_games(empty=True),
    "02c-games-offline": screen_games(offline=True),
    "03-board-server-position-19": screen_board(19, STONES_19, LAST_19),
    "03b-board-trial-19": screen_board(19, STONES_19, LAST_19, TRIAL_19, trial_mode=True),
    "03c-board-server-position-9": screen_board(9, STONES_9, LAST_9),
    "04-settings": screen_settings(),
}
use_palette(LIGHT)
screens.update({
    "05-games-two-servers": screen_games_two_servers(),
    "06-signin-two-servers": screen_signin_two_servers(),
    "06b-signin-ogs-signed-in": screen_signin_two_servers(ogs_in=True),
    "06c-signin-both-signed-in": screen_signin_two_servers(ogs_in=True, dgs_in=True),
    "07-settings-two-servers": screen_settings_two_servers(),
    "08-board-server-dot": screen_board_header_two_servers(),
    "09-board-comment": screen_board_comment(),
    "09b-send-with-comment": screen_board_comment(writing=True),
    "09c-send-failed": screen_board_send_failed(),
    "10-conditional-send": screen_board_conditional("send"),
    "10b-conditional-waiting": screen_board_conditional("wait"),
    "10c-settings-conditional-moves": screen_settings_conditional(),
    "11-messages": screen_messages(),
    "11b-chat": screen_chat(),
})
use_palette(DARK)
screens.update({
    "05d-games-two-servers-dark": screen_games_two_servers(),
    "06d-signin-two-servers-dark": screen_signin_two_servers(ogs_in=True),
    "07d-settings-two-servers-dark": screen_settings_two_servers(),
})
for name, svg in screens.items():
    with open(os.path.join(OUT, f"{name}.svg"), "w") as f:
        f.write(svg)
    print("wrote", name)
