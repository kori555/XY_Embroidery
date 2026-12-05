#!/usr/bin/env python3
"""renderdst.py - Stickdatei als PNG (PIL), Sicht der DIY-Maschine.

  * Naht (STITCH) in Garnfarbe; DST hat keine Farben -> dunkelgrau
    (mit palette=True bekommt jeder Farbblock eine eigene dunkle Farbe).
  * Spruenge im Motiv (JUMP) magenta: durchgezogen = ohne Pause davor
    (bleibt als Faden liegen), gestrichelt = Kette direkt nach Farbwechsel/TRIM.
  * Kritische Bewegungen (Chebyshev > crit, Standard 3.75 mm) rot, dick.
  * Anfahrt vom/zum Ursprung nur mit show_origin=True (hellrosa).
  * Massstab unten links, Legende mit Kennzahlen unten.

Aufruf:
  python renderdst.py datei.dst [out.png] [--pxmm 8] [--palette] [--crop x0,y0,x1,y1]
                      [--show-origin] [--crit 3.75]
Funktion:
  render(design_or_path, out_png, px_per_mm=8, crit=3.75, palette=False,
         crop=None, show_origin=False, title=None) -> PIL.Image
"""
from __future__ import annotations

import argparse
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
import evaldst as E  # noqa: E402

GREY = (60, 60, 60)
MAGENTA = (230, 0, 200)
RED = (235, 20, 20)
ORIGIN = (255, 170, 220)
BG = (255, 255, 255)
PALETTE = [(40, 40, 40), (31, 78, 160), (0, 130, 60), (200, 110, 0), (120, 40, 160),
           (0, 140, 150), (150, 90, 40), (90, 90, 150)]


def _font(size):
    for f in ("/System/Library/Fonts/Supplemental/Arial.ttf",
              "/System/Library/Fonts/Helvetica.ttc",
              "/Library/Fonts/Arial.ttf"):
        try:
            return ImageFont.truetype(f, size)
        except Exception:  # noqa: BLE001
            pass
    return ImageFont.load_default()


def _dashed(draw, p0, p1, fill, width, dash):
    x0, y0 = p0
    x1, y1 = p1
    L = math.hypot(x1 - x0, y1 - y0)
    if L < 1e-6:
        return
    n = max(1, int(L / dash))
    for k in range(0, n, 2):
        a = k / n
        b = min(1.0, (k + 1) / n)
        draw.line([(x0 + (x1 - x0) * a, y0 + (y1 - y0) * a),
                   (x0 + (x1 - x0) * b, y0 + (y1 - y0) * b)], fill=fill, width=width)


def render(design, out_png=None, px_per_mm=8.0, crit=E.CRIT_MM, palette=False, crop=None,
           show_origin=False, title=None, ss=2, thread_mm=0.35, legend=True):
    d = E.load(design) if isinstance(design, str) else design
    recs = d.records
    mv = E.moves(recs)
    chains = E.jump_chains(mv)
    pause_moves = {k for c in chains if c["after_pause"] for k in c["moves"]}
    stats = E.analyze(d, crit)

    # Farbe je Datensatz (Farbblock-Zaehler)
    block = []
    b = 0
    for r in recs:
        if r.cmd in (E.COLOR_CHANGE, E.STOP):
            b += 1
        block.append(b)

    def color_of(i):
        blk = block[i]
        if d.threads and blk < len(d.threads):
            return d.threads[blk]
        if palette:
            return PALETTE[blk % len(PALETTE)]
        return GREY

    # Ausschnitt
    pts = [(m.x1, m.y1) for m in mv if m.zone == "in"]
    if show_origin:
        pts += [(m.x0, m.y0) for m in mv] + [(m.x1, m.y1) for m in mv]
    if not pts:
        pts = [(0, 0)]
    if crop:
        x0, y0, x1, y1 = crop
    else:
        x0 = min(p[0] for p in pts)
        y0 = min(p[1] for p in pts)
        x1 = max(p[0] for p in pts)
        y1 = max(p[1] for p in pts)
    margin = 4.0
    x0 -= margin
    y0 -= margin
    x1 += margin
    y1 += margin
    s = px_per_mm * ss
    W = int(math.ceil((x1 - x0) * s))
    H = int(math.ceil((y1 - y0) * s))
    img = Image.new("RGB", (W, H), BG)
    dr = ImageDraw.Draw(img)

    def P(x, y):
        return ((x - x0) * s, (y - y0) * s)

    tw = max(1, int(round(thread_mm * s)))
    jw = max(1, int(round(0.25 * s)))
    cw = max(2, int(round(0.45 * s)))

    # 1. Naht
    for k, m in enumerate(mv):
        if m.zone != "in" or m.cmd != E.STITCH:
            continue
        dr.line([P(m.x0, m.y0), P(m.x1, m.y1)], fill=color_of(m.i_to), width=tw)
    # 2. Anfahrt
    if show_origin:
        for m in mv:
            if m.zone in ("lead", "trail"):
                _dashed(dr, P(m.x0, m.y0), P(m.x1, m.y1), ORIGIN, jw, 1.0 * s)
    # 3. Spruenge
    for k, m in enumerate(mv):
        if m.zone != "in" or m.cmd != E.JUMP:
            continue
        if k in pause_moves or m.after_pause:
            _dashed(dr, P(m.x0, m.y0), P(m.x1, m.y1), MAGENTA, jw, 1.2 * s)
        else:
            dr.line([P(m.x0, m.y0), P(m.x1, m.y1)], fill=MAGENTA, width=jw)
    # 4. kritische Bewegungen
    for k, m in enumerate(mv):
        if m.zone == "in" and m.cheb > crit:
            if k in pause_moves or m.after_pause:
                _dashed(dr, P(m.x0, m.y0), P(m.x1, m.y1), RED, cw, 1.2 * s)
            else:
                dr.line([P(m.x0, m.y0), P(m.x1, m.y1)], fill=RED, width=cw)
    # Einstiche der Spruenge markieren (Nadel geht bei jedem JUMP-Datensatz runter)
    r = max(1.5, 0.3 * s)
    for k, m in enumerate(mv):
        if m.zone == "in" and m.cmd == E.JUMP:
            cx, cy = P(m.x1, m.y1)
            dr.ellipse([cx - r, cy - r, cx + r, cy + r], outline=MAGENTA, width=max(1, ss))

    if ss > 1:
        img = img.resize((max(1, W // ss), max(1, H // ss)), Image.LANCZOS)
    W, H = img.size

    # Legende + Massstab
    if legend:
        font = _font(max(11, int(px_per_mm * 1.6)))
        lines = [
            title or os.path.basename(d.path),
            f"{stats['width_mm']}x{stats['height_mm']} mm | {stats['stitches']} Stiche | "
            f"CC {stats['color_changes']} | TRIM(be) {stats['trims_backend']}",
            f"Spruenge im Motiv: {stats['jump_chains_in']} Ketten "
            f"({stats['jump_chains_after_pause']} nach Pause, gestrichelt), "
            f"{stats['jump_rec_in']} Datensaetze, {stats['jump_thread_mm']} mm Faden",
            f"kritisch (Cheb>{crit} mm, rot; gestrichelt = nach Pause): {stats['critical']} "
            f"(davon nach Pause {stats['critical_after_pause']}) | Spruenge>3mm: "
            f"{stats['jumps_gt3mm']}",
        ]
        lh = int(font.size * 1.35)
        bar_h = int(max(30, px_per_mm * 5))
        pad = 8
        H2 = H + bar_h + lh * len(lines) + 2 * pad
        W2 = max(W, 560)
        canvas = Image.new("RGB", (W2, H2), BG)
        canvas.paste(img, (0, 0))
        dc = ImageDraw.Draw(canvas)
        dc.line([(0, H), (W2, H)], fill=(200, 200, 200), width=1)
        # Massstab: 10 mm (oder 20/50 bei grossen Motiven)
        span = (x1 - x0)
        L = 10 if span < 150 else 20 if span < 300 else 50
        bx, by = pad, H + pad + 6
        blen = L * px_per_mm
        dc.rectangle([bx, by, bx + blen, by + 6], fill=(0, 0, 0))
        for t in range(0, L + 1, 1 if L <= 20 else 5):
            xx = bx + t * px_per_mm
            dc.line([(xx, by - 3 if t % 5 else by - 6), (xx, by)], fill=(0, 0, 0), width=1)
        dc.text((bx + blen + 8, by - 6), f"{L} mm  ({px_per_mm:g} px/mm)", fill=(0, 0, 0),
                font=font)
        ty = H + bar_h + pad
        for i, t in enumerate(lines):
            dc.text((pad, ty + i * lh), t, fill=(0, 0, 0), font=font)
        img = canvas

    if out_png:
        img.save(out_png, optimize=True)
    return img


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("file")
    ap.add_argument("out", nargs="?")
    ap.add_argument("--pxmm", type=float, default=8.0)
    ap.add_argument("--crit", type=float, default=E.CRIT_MM)
    ap.add_argument("--palette", action="store_true")
    ap.add_argument("--show-origin", action="store_true")
    ap.add_argument("--crop", help="x0,y0,x1,y1 in mm (Dateikoordinaten)")
    ap.add_argument("--title")
    a = ap.parse_args(argv)
    out = a.out or os.path.splitext(a.file)[0] + ".png"
    crop = tuple(float(v) for v in a.crop.split(",")) if a.crop else None
    render(a.file, out, a.pxmm, a.crit, a.palette, crop, a.show_origin, a.title)
    print(out)


if __name__ == "__main__":
    main()
