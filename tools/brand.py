"""FlaK brand assets from one master geometry (the user's approved references of 2026-10-23).

Every FlaK logo file is generated here: the docs' SVG set, the app's vector drawables (the mark and the wordmark
for the UI, the adaptive launcher foreground, the themed-icon monochrome layer, the notification icon and the
splash icon) and the legacy launcher PNGs. Change the geometry here and run it again; never edit the outputs.

    python3 -I tools/brand.py            # vectors, SVGs and the legacy launcher PNGs
    python3 -I tools/brand.py --preview DIR   # also PNG previews of every lockup and icon into DIR

PNGs are drawn by the small rasteriser below (scanlines, non-zero rule, 4 × 4 samples a pixel): no outside tool.

The mark was measured on the 1254 px reference icon (black mark on white): two polygons, in its pixels, with the
origin at the mark's top-left. The wordmark was measured on the reference «тільки текст» at a cap height of 48:
geometric capitals with an «Λ» for the A (no crossbar) and a K whose leg springs from its arm.
"""

import math
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
DOCS = os.path.join(ROOT, "docs", "brand")

# The rune monogram: a spike-topped left bar joined to the main stem by a diagonal band («A»), a crossbar that stops
# short of the stem, and a K whose arm and leg end in vertical cuts.
MARK = [
    [(0, 0), (234, 205), (234, 871), (171, 931), (171, 236), (61, 139), (61, 300), (159, 386), (159, 459),
     (61, 373), (61, 532), (0, 588)],
    [(202, 513), (457, 282), (457, 371), (271, 540), (457, 711), (457, 822), (202, 563)],
]
MARK_W, MARK_H = 457, 931

# FLAK at a cap height of 48 with a stroke of 8.
WORD = [
    [(0, 0), (50, 0), (50, 8), (8, 8), (8, 19), (34, 19), (34, 27), (8, 27), (8, 48), (0, 48)],
    [(74, 0), (82, 0), (82, 40), (121, 40), (121, 48), (74, 48)],
    [(144, 48), (173, 0), (202, 48), (192.5, 48), (173, 15.7), (153.5, 48)],
    [(226, 0), (234, 0), (234, 48), (226, 48)],
    [(265, 0), (277.5, 0), (228, 39), (228, 29.1)],
    [(265.3, 48), (278.4, 48), (243.96, 22.3), (237.6, 27.3)],
]
WORD_W, WORD_H = 278.4, 48

# Lockups, as measured on the references: horizontal — the wordmark's cap height 0.20 of the mark, 0.16 apart,
# centred on the mark; vertical — 0.19 of the mark, 0.15 below it, centred under it.
H_TEXT, H_GAP = 0.20, 0.16
V_TEXT, V_GAP = 0.19, 0.15

INK = "#0A0A0A"
PAPER = "#FFFFFF"


def area(poly):
    return sum(x0 * y1 - x1 * y0 for (x0, y0), (x1, y1) in zip(poly, poly[1:] + poly[:1])) / 2


def oriented(polys):
    """One winding for every polygon: under the non-zero rule two overlapping shapes of opposite winding cut a hole."""
    return [p if area(p) > 0 else list(reversed(p)) for p in polys]


def place(polys, scale, dx, dy):
    return [[(x * scale + dx, y * scale + dy) for x, y in p] for p in polys]


def mark(height, x=0.0, y=0.0):
    return place(MARK, height / MARK_H, x, y)


def word(cap, x=0.0, y=0.0):
    return place(WORD, cap / WORD_H, x, y)


def horizontal(height):
    cap = height * H_TEXT
    return mark(height) + word(cap, MARK_W * height / MARK_H + height * H_GAP, (height - cap) / 2)


def horizontal_size(height):
    return MARK_W * height / MARK_H + height * H_GAP + WORD_W * height * H_TEXT / WORD_H, height


def vertical(height):
    cap = height * V_TEXT
    width = max(MARK_W * height / MARK_H, WORD_W * cap / WORD_H)
    return mark(height, (width - MARK_W * height / MARK_H) / 2) + word(cap, (width - WORD_W * cap / WORD_H) / 2, height * (1 + V_GAP))


def vertical_size(height):
    cap = height * V_TEXT
    return max(MARK_W * height / MARK_H, WORD_W * cap / WORD_H), height * (1 + V_GAP + V_TEXT)


def enclosing(polys):
    """Centre and radius of the smallest circle around the shapes (a fine search is enough for a few dozen points)."""
    pts = [pt for p in polys for pt in p]
    xs, ys = [p[0] for p in pts], [p[1] for p in pts]
    cx, cy, step = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2, (max(xs) - min(xs) + max(ys) - min(ys)) / 8
    radius = lambda x, y: max(math.hypot(px - x, py - y) for px, py in pts)
    while step > 1e-4:
        best = min(((cx + i * step, cy + j * step) for i in (-1, 0, 1) for j in (-1, 0, 1)), key=lambda c: radius(*c))
        if best == (cx, cy): step /= 2
        cx, cy = best
    return cx, cy, radius(cx, cy)


def fit(polys, canvas, r, nudge=0.0):
    """[polys] centred in a square [canvas] by their bounds ([nudge] of the canvas to the right, as the reference icon
    sits), as large as they go with every point within radius [r] of the centre. Centring by the smallest enclosing
    circle instead pulled the mark 7 % to the right: the left bar's spike sets that circle."""
    xs = [x for p in polys for x, _ in p]
    ys = [y for p in polys for _, y in p]
    cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
    reach = max(math.hypot(x - cx, y - cy) for p in polys for x, y in p)
    s = r / reach
    for _ in range(40):  # the nudge moves the points against the circle: shrink until all are inside
        placed = place(polys, s, canvas / 2 + nudge * canvas - cx * s, canvas / 2 - cy * s)
        if max(math.hypot(x - canvas / 2, y - canvas / 2) for p in placed for x, y in p) <= r + 1e-6: return placed
        s *= 0.995
    return placed


def path_data(polys):
    f = lambda v: f"{v:.3f}".rstrip("0").rstrip(".")
    return " ".join("M" + " L".join(f"{f(x)},{f(y)}" for x, y in p) + " Z" for p in oriented(polys))


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as out:
        out.write(text)
    print("wrote", os.path.relpath(path, ROOT))


HEADER = "<!-- Generated by tools/brand.py from the FlaK master geometry; change the script, not this file. -->"


def vector(name, polys, view_w, view_h, width_dp, height_dp, fill):
    write(os.path.join(RES, "drawable", name + ".xml"),
          f'<?xml version="1.0" encoding="utf-8"?>\n{HEADER}\n'
          f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
          f'    android:width="{width_dp:g}dp" android:height="{height_dp:g}dp"\n'
          f'    android:viewportWidth="{view_w:g}" android:viewportHeight="{view_h:g}">\n'
          f'    <path android:fillColor="{fill}" android:pathData="{path_data(polys)}" />\n'
          f'</vector>\n')


def svg(name, polys, w, h, ink, background=None, radius=0.0):
    bg = f'<rect width="{w:g}" height="{h:g}" rx="{radius:g}" fill="{background}"/>' if background else ""
    write(os.path.join(DOCS, name + ".svg"),
          f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w:g} {h:g}" width="{w:g}" height="{h:g}">\n'
          f'{HEADER}\n{bg}<path fill="{ink}" d="{path_data(polys)}"/>\n</svg>\n')


def rounded_rect(w, h, r, steps=24):
    """A rounded rectangle (or a circle when r is half the side) as one polygon."""
    pts = []
    for cx, cy, a0 in ((w - r, r, -90), (w - r, h - r, 0), (r, h - r, 90), (r, r, 180)):
        for i in range(steps + 1):
            a = math.radians(a0 + 90 * i / steps)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return pts


def raster(w, h, layers, ss=4):
    """RGBA pixels of [layers] ((polys, (r, g, b)) drawn in order) on a transparent w × h canvas."""
    rgba = bytearray(w * h * 4)
    for polys, color in layers:
        edges = [(x0 * ss, y0 * ss, x1 * ss, y1 * ss) for p in oriented(polys) for (x0, y0), (x1, y1) in zip(p, p[1:] + p[:1]) if y0 != y1]
        cover = [0] * (w * h)
        for sy in range(h * ss):
            yc = sy + 0.5
            hits = []
            for x0, y0, x1, y1 in edges:
                if (y0 <= yc < y1) or (y1 <= yc < y0):
                    hits.append((x0 + (yc - y0) * (x1 - x0) / (y1 - y0), 1 if y1 > y0 else -1))
            if not hits: continue
            hits.sort()
            wind, row = 0, (sy // ss) * w
            for (xa, d), (xb, _) in zip(hits, hits[1:] + [(0, 0)]):
                wind += d
                if wind == 0 or xb <= xa: continue
                for sx in range(max(0, math.ceil(xa - 0.5)), min(w * ss, math.ceil(xb - 0.5))):
                    cover[row + sx // ss] += 1
        full = ss * ss
        for i, c in enumerate(cover):
            if not c: continue
            a = min(c, full) / full
            j = i * 4
            da = rgba[j + 3] / 255
            oa = a + da * (1 - a)
            for k in range(3):
                rgba[j + k] = round((color[k] * a + rgba[j + k] * da * (1 - a)) / oa) if oa else 0
            rgba[j + 3] = round(oa * 255)
    return rgba


def png(path, w, h, rgba):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    rows = b"".join(b"\x00" + bytes(rgba[y * w * 4:(y + 1) * w * 4]) for y in range(h))
    chunk = lambda tag, data: struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    with open(path, "wb") as out:
        out.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))
    print("wrote", os.path.relpath(path, ROOT) if path.startswith(ROOT) else path)


def rgb(hex_color):
    return tuple(int(hex_color[i:i + 2], 16) for i in (1, 3, 5))


def icon_png(path, px, background, ink, radius):
    """A launcher bitmap: the tile ([radius] of its side) and the mark placed as the adaptive icon places it."""
    s = px / 108
    tile = [rounded_rect(px, px, px * radius)]
    png(path, px, px, raster(px, px, [(tile, rgb(background)), (place(fit(MARK, 108, 33, nudge=1 / 108), s, 0, 0), rgb(ink))]))


def main():
    # The UI's own mark and wordmark: tinted in Compose with the colour of the text they stand with.
    vector("ic_flak_mark", MARK, MARK_W, MARK_H, round(24 * MARK_W / MARK_H, 2), 24, "#FF000000")
    vector("ic_flak_wordmark", WORD, WORD_W, WORD_H, round(12 * WORD_W / WORD_H, 2), 12, "#FF000000")

    # Adaptive launcher icon (108 dp canvas): the mark inside the 66 dp safe circle, so no launcher mask (circle,
    # squircle, rounded square) cuts it. Its colour and the background follow the system's light and dark mode.
    launcher = fit(MARK, 108, 33, nudge=1 / 108)
    vector("ic_launcher_foreground", launcher, 108, 108, 108, 108, "@color/ic_launcher_mark")
    # Android 13 themed icons: the system tints this layer; only its shape counts.
    vector("ic_launcher_monochrome", launcher, 108, 108, 108, 108, "#FF000000")
    # The status bar's small icon: a white silhouette filling its 24 dp box.
    vector("ic_notification", place(MARK, 22 / MARK_H, (24 - MARK_W * 22 / MARK_H) / 2, 1), 24, 24, 24, 24, "#FFFFFFFF")
    # Splash (Android 12+): the vertical lockup inside the icon's 72-of-108 circle, a little margin kept.
    vector("ic_splash", fit(vertical(MARK_H), 108, 33.5), 108, 108, 108, 108, "@color/splash_mark")

    # The documented set: mark, wordmark, both lockups and the icon, each in ink and in white.
    for suffix, ink in (("", INK), ("-white", PAPER)):
        svg("flak-mark" + suffix, MARK, MARK_W, MARK_H, ink)
        svg("flak-wordmark" + suffix, WORD, WORD_W, WORD_H, ink)
        hw, hh = horizontal_size(MARK_H)
        svg("flak-logo-horizontal" + suffix, horizontal(MARK_H), hw, hh, ink)
        vw, vh = vertical_size(MARK_H)
        svg("flak-logo-vertical" + suffix, vertical(MARK_H), vw, vh, ink)
    icon = fit(MARK, 1024, 1024 * 33 / 72, nudge=1 / 72)
    svg("flak-icon-dark", icon, 1024, 1024, PAPER, INK, 1024 * 0.22)
    svg("flak-icon-light", icon, 1024, 1024, INK, PAPER, 1024 * 0.22)

    # Legacy launcher bitmaps in the main dark variant. FlaK's minSdk 29 always takes the adaptive icon; these are a
    # fallback for tools and stores only. The adaptive canvas is 108 dp of which a launcher shows the middle 72: the
    # bitmap shows that middle part, so the mark keeps the size it has on the home screen.
    for folder, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        for name, radius in (("ic_launcher", 0.22), ("ic_launcher_round", 0.5)):
            visible = px * 108 / 72
            rgba = raster(px, px, [([rounded_rect(px, px, px * radius)], rgb(INK)),
                                   (place(fit(MARK, 108, 33, nudge=1 / 108), visible / 108, -(visible - px) / 2, -(visible - px) / 2), rgb(PAPER))])
            png(os.path.join(RES, "mipmap-" + folder, name + ".png"), px, px, rgba)
    if "--preview" in sys.argv:
        out = sys.argv[sys.argv.index("--preview") + 1]
        for name, polys, (w, h) in (("horizontal", horizontal(MARK_H), horizontal_size(MARK_H)), ("vertical", vertical(MARK_H), vertical_size(MARK_H))):
            k = 360 / h
            for theme, bg, ink in (("light", PAPER, INK), ("dark", INK, PAPER)):
                pad = 40
                W, H = round(w * k) + 2 * pad, round(h * k) + 2 * pad
                png(os.path.join(out, f"{name}-{theme}.png"), W, H, raster(W, H, [([rounded_rect(W, H, 0, 1)], rgb(bg)), (place(polys, k, pad, pad), rgb(ink))]))
        for theme, bg, ink in (("dark", INK, PAPER), ("light", PAPER, INK)):
            k = 432 / 108  # 108 dp canvas at 432 px, showing what the masks keep
            canvas = place(fit(MARK, 108, 33, nudge=1 / 108), k, 0, 0)
            for mask, r in (("squircle", 0.3), ("circle", 0.5)):
                tile = place([rounded_rect(72, 72, 72 * r)], k, 18 * k, 18 * k)
                png(os.path.join(out, f"icon-{theme}-{mask}.png"), 432, 432, raster(432, 432, [(tile, rgb(bg)), (canvas, rgb(ink))]))
            splash = place(fit(vertical(MARK_H), 108, 33.5), k, 0, 0)
            png(os.path.join(out, f"splash-{theme}.png"), 432, 432, raster(432, 432, [([rounded_rect(432, 432, 0, 1)], rgb(bg)), (splash, rgb(ink))]))
    print(f"launcher mark: {launcher_bounds(launcher)}, farthest point {max(math.hypot(x - 54, y - 54) for p in launcher for x, y in p):.2f} dp from the centre (safe zone 33)")


def launcher_bounds(polys):
    xs = [x for p in polys for x, _ in p]
    ys = [y for p in polys for _, y in p]
    return f"x {min(xs):.1f}..{max(xs):.1f}, y {min(ys):.1f}..{max(ys):.1f}"


if __name__ == "__main__":
    main()
