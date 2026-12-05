#!/usr/bin/env python3
"""evaldst.py - Bewertung von Stickdateien fuer die DIY-Maschine (JS17S + X/Y-Rahmen).

Maschinenmodell (wichtig fuer alle Kennzahlen):
  * Nadel kann NICHT angehoben werden, kein Fadenschneider.
    -> Jeder JUMP-Datensatz ist ein echter Nadelstich; eine Sprungkette wird als
       gerader Faden quer ueber den Stoff genaeht ("jump thread").
  * Pro Nadelzyklus darf der Rahmen hoechstens ~3.75 mm (Chebyshev, max(|dx|,|dy|))
    fahren (600 Stiche/min), sonst trifft die Nadel bewegten Stoff -> "critical".
  * COLOR_CHANGE / STOP / TRIM = manuelle Pause.

Lesen erfolgt mit pyembroidery (wie das Backend, stitchhost/pattern.py:_load_embroidery_file):
  * "raw": settings trim_at=1e9, clipping=False -> exakt die Datensaetze der Datei.
  * "backend": pyembroidery.read(path) mit Standardwerten. Der DST-Leser fuegt dabei
    vor jeder Sprungkette mit >=3 Datensaetzen (nach einem Stich) ein TRIM ein
    (EmbPattern.interpolate_trims, trim_at=3) -> im Backend eine Handpause.

Aufruf (Backend-venv als Interpreter):
  python evaldst.py a.dst b.dst ... [--json out.json|-] [--extra] [--islands] [--visible]
                    [--list-jumps N] [--render DIR --pxmm 8] [--crit 3.75]

Begriffe:
  Bewegung   = Fahrt zwischen zwei aufeinanderfolgenden Nadelpositionen (STITCH/JUMP).
  Zone       = lead (Anfahrt vom Ursprung bis vor den 1. STITCH), trail (nur wenn die
               Datei nach dem letzten STITCH zum Ursprung zurueckfaehrt), sonst in.
  Kette      = zusammenhaengende JUMP-Bewegungen im Motiv = ein logischer Sprung;
               eine Pause (CC/STOP/TRIM) trennt Ketten. "nach Pause" = Kette direkt
               nach CC/TRIM (Backend: Handbetrieb); "np" = no pause = bleibt als Faden.
  crit       = Bewegungen im Motiv mit Chebyshev > crit (Nadel trifft bewegten Stoff).
  TRIM(be)   = TRIMs, die pyembroidery.read() mit Standardwerten einfuegt (-> Backend-Pause).
  --islands  : Naht je Farbe gerastert (1 mm breit, 5 px/mm), Zusammenhangskomponenten;
               same-island = vermeidbarer Sprung, cross-island = zwischen Inseln.
  --visible  : Sprungfaden, der NICHT spaeter ueberstickt wird (bare = ueber nie
               bestickten Stoff, on top = auf frueher genaehter Flaeche).
"""
from __future__ import annotations

import argparse
import json
import math
import os
import sys
from dataclasses import dataclass, field, asdict

import pyembroidery

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

STITCH, JUMP, TRIM, STOP, END, COLOR_CHANGE = (pyembroidery.STITCH, pyembroidery.JUMP,
                                               pyembroidery.TRIM, pyembroidery.STOP,
                                               pyembroidery.END, pyembroidery.COLOR_CHANGE)
PAUSES = (TRIM, STOP, COLOR_CHANGE)
CMD_NAME = {STITCH: "STITCH", JUMP: "JUMP", TRIM: "TRIM", STOP: "STOP", END: "END",
            COLOR_CHANGE: "COLOR_CHANGE"}

CRIT_MM = 3.75       # Chebyshev-Grenze pro Nadelzyklus
JUMP_LONG_MM = 3.0   # "lange" Spruenge (wie StitchResult.LONG_JUMP_MM)
SHORT_MM = 0.3       # zu kurze Stiche


# --------------------------------------------------------------------------- Laden
@dataclass
class Rec:
    x: float      # mm
    y: float      # mm (y nach unten, pyembroidery-Konvention)
    cmd: int


@dataclass
class Design:
    path: str
    records: list            # list[Rec], ohne END
    threads: list            # list[(r,g,b)] oder []
    backend_trims: int       # TRIMs, die pyembroidery.read() (Standard) erzeugt
    backend_records: list = field(default_factory=list)  # list[Rec] Backend-Sicht


def _to_recs(pattern) -> list:
    out = []
    for x, y, c in pattern.stitches:
        c &= pyembroidery.COMMAND_MASK
        if c == END:
            break
        out.append(Rec(x / 10.0, y / 10.0, c))
    return out


def load(path: str) -> Design:
    raw = pyembroidery.read(path, {"trim_at": 10 ** 9, "clipping": False})
    if raw is None:
        raise ValueError(f"pyembroidery kann {path} nicht lesen")
    be = pyembroidery.read(path)
    threads = []
    for t in raw.threadlist:
        c = t.color if hasattr(t, "color") else int(t)
        threads.append(((c >> 16) & 255, (c >> 8) & 255, c & 255))
    be_recs = _to_recs(be)
    return Design(path=path, records=_to_recs(raw), threads=threads,
                  backend_trims=sum(1 for r in be_recs if r.cmd == TRIM),
                  backend_records=be_recs)


# --------------------------------------------------------------------------- Bewegungen
@dataclass
class Move:
    i_from: int
    i_to: int          # Index in records
    x0: float
    y0: float
    x1: float
    y1: float
    cmd: int           # Kommando des Zieldatensatzes (STITCH oder JUMP)
    after_pause: bool  # zwischen den beiden Nadelpositionen lag eine Pause
    zone: str          # "lead" | "in" | "trail"

    @property
    def dx(self):
        return self.x1 - self.x0

    @property
    def dy(self):
        return self.y1 - self.y0

    @property
    def euclid(self):
        return math.hypot(self.dx, self.dy)

    @property
    def cheb(self):
        return max(abs(self.dx), abs(self.dy))


def moves(records: list) -> list:
    """Bewegungen zwischen aufeinanderfolgenden Nadelpositionen (STITCH/JUMP).
    Startpunkt ist der Ursprung (0,0) der Datei."""
    first = next((i for i, r in enumerate(records) if r.cmd == STITCH), None)
    last = max((i for i, r in enumerate(records) if r.cmd == STITCH), default=None)
    out = []
    px, py, pi = 0.0, 0.0, -1
    pause = False
    for i, r in enumerate(records):
        if r.cmd in PAUSES:
            pause = True
            continue
        if r.cmd not in (STITCH, JUMP):
            continue
        if first is None or i < first:
            zone = "lead" if r.cmd == JUMP else "in"
        elif i > last:
            zone = "trail"
        else:
            zone = "in"
        if first is not None and i == first and pi == -1:
            zone = "lead"   # erster Stich direkt vom Ursprung aus = Anfahrt
        out.append(Move(pi, i, px, py, r.x, r.y, r.cmd, pause, zone))
        px, py, pi = r.x, r.y, i
        pause = False
    # Nachlauf nur dann als Rueckfahrt zum Ursprung werten, wenn er dort endet;
    # sonst sind es Motivpunkte (z.B. Linienzuege mit nur einem Punkt -> nur JUMP).
    if out and out[-1].zone == "trail" and math.hypot(out[-1].x1, out[-1].y1) > 1.0:
        for m in out:
            if m.zone == "trail":
                m.zone = "in"
    return out


def jump_chains(mv: list) -> list:
    """Logische Spruenge: aufeinanderfolgende JUMP-Bewegungen im Motiv (zone 'in')
    werden zusammengefasst. Rueckgabe: list of dict(n, disp, path, cheb_max, after_pause,
    x0,y0,x1,y1)."""
    chains = []
    cur = None
    for k, m in enumerate(mv):
        if m.zone == "in" and m.cmd == JUMP:
            if cur is not None and m.after_pause:   # Pause trennt Ketten
                cur["disp"] = math.hypot(cur["x1"] - cur["x0"], cur["y1"] - cur["y0"])
                chains.append(cur)
                cur = None
            if cur is None:
                cur = dict(n=0, path=0.0, x0=m.x0, y0=m.y0, cheb_max=0.0,
                           after_pause=m.after_pause, moves=[])
            if cur["moves"]:
                p = mv[cur["moves"][-1]]
                if abs(p.dx - m.dx) > 0.25 or abs(p.dy - m.dy) > 0.25:
                    cur["vertices"] += 1   # Richtungswechsel = eigener Punkt, kein Split
            else:
                cur["vertices"] = 0
            cur["moves"].append(k)
            cur["n"] += 1
            cur["path"] += m.euclid
            cur["cheb_max"] = max(cur["cheb_max"], m.cheb)
            cur["x1"], cur["y1"] = m.x1, m.y1
            cur["after_pause"] = cur["after_pause"] or m.after_pause
        else:
            if cur is not None:
                cur["disp"] = math.hypot(cur["x1"] - cur["x0"], cur["y1"] - cur["y0"])
                chains.append(cur)
                cur = None
    if cur is not None:
        cur["disp"] = math.hypot(cur["x1"] - cur["x0"], cur["y1"] - cur["y0"])
        chains.append(cur)
    return chains


def _pct(vals, q):
    if not vals:
        return 0.0
    s = sorted(vals)
    k = min(len(s) - 1, max(0, int(round(q * (len(s) - 1)))))
    return s[k]


# --------------------------------------------------------------------------- Analyse
def analyze(d: Design, crit=CRIT_MM, long_jump=JUMP_LONG_MM, short=SHORT_MM) -> dict:
    recs = d.records
    mv = moves(recs)
    chains = jump_chains(mv)
    st = [r for r in recs if r.cmd == STITCH]

    n_stitch = len(st)
    n_jump = sum(1 for r in recs if r.cmd == JUMP)
    lead = [m for m in mv if m.zone == "lead"]
    trail = [m for m in mv if m.zone == "trail"]
    inside = [m for m in mv if m.zone == "in"]
    in_jumps = [m for m in inside if m.cmd == JUMP]
    in_st = [m for m in inside if m.cmd == STITCH]

    if st:
        xs = [r.x for r in st]
        ys = [r.y for r in st]
        w, h = max(xs) - min(xs), max(ys) - min(ys)
        bbox = (min(xs), min(ys), max(xs), max(ys))
    else:
        w = h = 0.0
        bbox = (0, 0, 0, 0)

    stitch_len = [m.euclid for m in in_st if not m.after_pause]
    stitch_thread = sum(m.euclid for m in in_st)
    jump_thread = sum(m.euclid for m in in_jumps)
    origin = sum(m.euclid for m in lead) + sum(m.euclid for m in trail)

    pause_moves = {k for c in chains if c["after_pause"] for k in c["moves"]}
    crit_all = [(k, m) for k, m in enumerate(mv) if m.zone == "in" and m.cheb > crit]
    crit_nopause = [m for k, m in crit_all if not m.after_pause and k not in pause_moves]
    crit_pause = len(crit_all) - len(crit_nopause)
    crit_st = sum(1 for m in crit_nopause if m.cmd == STITCH)
    crit_j = sum(1 for m in crit_nopause if m.cmd == JUMP)

    chains_np = [c for c in chains if not c["after_pause"]]
    chains_p = [c for c in chains if c["after_pause"]]

    def bucket(cs):
        b = {"<=1": 0, "1-3": 0, "3-10": 0, "10-30": 0, ">30": 0}
        for c in cs:
            v = c["disp"]
            k = "<=1" if v <= 1 else "1-3" if v <= 3 else "3-10" if v <= 10 else \
                "10-30" if v <= 30 else ">30"
            b[k] += 1
        return b

    n_cc = sum(1 for r in recs if r.cmd in (COLOR_CHANGE, STOP))
    n_trim = sum(1 for r in recs if r.cmd == TRIM)
    all_in = inside
    return {
        "file": os.path.basename(d.path),
        "path": d.path,
        "records": len(recs),
        "stitches": n_stitch,
        "jump_records": n_jump,
        "jump_rec_lead": sum(1 for m in lead if m.cmd == JUMP),
        "jump_rec_trail": sum(1 for m in trail if m.cmd == JUMP),
        "jump_rec_in": len(in_jumps),
        "jump_chains_in": len(chains),               # logische Spruenge im Motiv
        "jump_chains_in_nopause": len(chains_np),
        "jump_chains_after_pause": len(chains_p),
        "trims_file": n_trim,
        "trims_backend": d.backend_trims,
        "color_changes": n_cc,
        "colors_in_file": len(d.threads),
        "width_mm": round(w, 1),
        "height_mm": round(h, 1),
        "bbox_mm": [round(v, 1) for v in bbox],
        "stitch_thread_mm": round(stitch_thread, 1),
        "jump_thread_mm": round(jump_thread, 1),
        "jump_thread_nopause_mm": round(sum(c["path"] for c in chains_np), 1),
        "total_thread_mm": round(stitch_thread + jump_thread, 1),
        "origin_move_mm": round(origin, 1),
        "max_move_euclid_mm": round(max((m.euclid for m in all_in), default=0), 2),
        "max_move_cheb_mm": round(max((m.cheb for m in all_in), default=0), 2),
        "max_stitch_cheb_mm": round(max((m.cheb for m in in_st if not m.after_pause),
                                        default=0), 2),
        "critical": len(crit_all),                  # im Motiv, Cheb > crit, alle
        "critical_nopause": len(crit_nopause),      # ohne Ketten direkt nach Pause
        "critical_nopause_stitch": crit_st,
        "critical_nopause_jump": crit_j,
        "critical_after_pause": crit_pause,
        "critical_origin": sum(1 for m in lead + trail if m.cheb > crit),
        "jumps_gt3mm": sum(1 for c in chains if c["disp"] > long_jump),
        "jumps_gt3mm_nopause": sum(1 for c in chains_np if c["disp"] > long_jump),
        "jump_disp_sum_mm": round(sum(c["disp"] for c in chains), 1),
        "jump_disp_sum_nopause_mm": round(sum(c["disp"] for c in chains_np), 1),
        "jump_disp_max_mm": round(max((c["disp"] for c in chains), default=0), 1),
        "jump_chain_buckets_nopause": bucket(chains_np),
        # Punkte INNERHALB von Sprungketten (Richtungswechsel): Linienzuege ohne Stich
        # (1-Punkt-Polylinien) oder unterbrochene Ketten; ein reiner DST-Split ist kollinear.
        "jump_only_points": sum(c["vertices"] for c in chains),
        "chains_ge3_records_nopause": sum(1 for c in chains_np if c["n"] >= 3),
        # auf DIESER Maschine: Kette mit genau einem Datensatz und Cheb <= crit ist
        # physikalisch ein normaler Stich; nur Ketten mit kritischem Datensatz sind Probleme.
        "chains_np_stitchlike": sum(1 for c in chains_np if c["cheb_max"] <= crit),
        "chains_np_critical": sum(1 for c in chains_np if c["cheb_max"] > crit),
        "chains_np_critical_mm": round(sum(c["path"] for c in chains_np if c["cheb_max"] > crit), 1),
        "short_stitches": sum(1 for v in stitch_len if 0 < v < short),
        "zero_stitches": sum(1 for v in stitch_len if v == 0),
        "stitch_len_median_mm": round(_pct(stitch_len, 0.5), 2),
        "stitch_len_p95_mm": round(_pct(stitch_len, 0.95), 2),
        "stitch_len_max_mm": round(max(stitch_len, default=0), 2),
        "sew_minutes_600spm": round((n_stitch + n_jump) / 600.0, 1),
    }


# --------------------------------------------------------------------------- Inseln
def island_analysis(d: Design, pxmm: float = 5.0, line_mm: float = 1.0) -> dict:
    """Zerlegt die Naht jeder Farbe in zusammenhaengende Inseln (Naht mit line_mm
    Breite gerastert, 8er-Nachbarschaft) und ordnet jeden Sprung ohne Pause ein:
      same_island  - Start und Ziel liegen in derselben Insel -> vermeidbar
                     (haette durch/entlang der Flaeche genaeht werden koennen)
      cross_island - Sprung zwischen zwei Inseln derselben Farbe
    islands_total = Summe der Inseln ueber alle Farbbloecke; islands_total - blocks ist
    die Untergrenze der Spruenge, falls nie ueber Nicht-Naht gefahren werden darf."""
    import numpy as np
    from PIL import Image, ImageDraw
    from scipy import ndimage

    recs = d.records
    mv = moves(recs)
    chains = jump_chains(mv)
    block = []
    b = 0
    for r in recs:
        if r.cmd in (COLOR_CHANGE, STOP):
            b += 1
        block.append(b)
    ins = [m for m in mv if m.zone == "in"]
    if not ins:
        return {}
    xs = [v for m in ins for v in (m.x0, m.x1)]
    ys = [v for m in ins for v in (m.y0, m.y1)]
    x0, y0 = min(xs) - 2, min(ys) - 2
    W = int((max(xs) - x0 + 2) * pxmm) + 1
    H = int((max(ys) - y0 + 2) * pxmm) + 1
    lw = max(1, int(round(line_mm * pxmm)))
    labels = {}
    counts = {}
    for blk in sorted(set(block)):
        img = Image.new("L", (W, H), 0)
        dr = ImageDraw.Draw(img)
        for m in ins:
            if m.cmd == STITCH and block[m.i_to] == blk:
                dr.line([((m.x0 - x0) * pxmm, (m.y0 - y0) * pxmm),
                         ((m.x1 - x0) * pxmm, (m.y1 - y0) * pxmm)], fill=255, width=lw)
        lab, n = ndimage.label(np.array(img) > 0, structure=np.ones((3, 3)))
        labels[blk] = lab
        counts[blk] = n

    def lab_at(blk, x, y):
        lab = labels[blk]
        cx, cy = int((x - x0) * pxmm), int((y - y0) * pxmm)
        best = 0
        for dy in (0, -1, 1, -2, 2):
            for dx in (0, -1, 1, -2, 2):
                yy, xx = cy + dy, cx + dx
                if 0 <= yy < lab.shape[0] and 0 <= xx < lab.shape[1] and lab[yy, xx]:
                    return int(lab[yy, xx])
        return best

    same = cross = 0
    same_len = cross_len = 0.0
    for c in chains:
        if c["after_pause"]:
            continue
        blk = block[mv[c["moves"][0]].i_to]
        a = lab_at(blk, c["x0"], c["y0"])
        z = lab_at(blk, c["x1"], c["y1"])
        if a and a == z:
            same += 1
            same_len += c["disp"]
        else:
            cross += 1
            cross_len += c["disp"]
    return {"islands_per_block": [counts[k] for k in sorted(counts)],
            "islands_total": sum(counts.values()),
            "jumps_same_island": same, "jumps_same_island_mm": round(same_len, 1),
            "jumps_cross_island": cross, "jumps_cross_island_mm": round(cross_len, 1),
            "min_jumps_if_islands_disjoint": sum(max(0, n - 1) for n in counts.values())}


# --------------------------------------------------------------------------- Sichtbarkeit
def visibility_analysis(d: Design, pxmm: float = 5.0, cover_mm: float = 0.8) -> dict:
    """Wie viel Sprungfaden bleibt sichtbar liegen?
    Rueckwaerts durch die Naehfolge: ein Sprung gilt an einer Stelle als verdeckt,
    wenn dort SPAETER genaeht wird (Naht als cover_mm breite Linie gerastert - bei
    0,4 mm Linienabstand deckt das eine Flaeche lueckenlos). Sichtbare Stellen werden
    weiter unterteilt in 'bare' (dort wird nie genaeht: Faden liegt auf blankem Stoff)
    und 'on top' (liegt auf frueher genaehter Flaeche)."""
    from PIL import Image, ImageDraw

    mv = moves(d.records)
    chains = jump_chains(mv)
    pause_moves = {k for c in chains if c["after_pause"] for k in c["moves"]}
    ins = [(k, m) for k, m in enumerate(mv) if m.zone == "in"]
    if not ins:
        return {}
    xs = [v for _, m in ins for v in (m.x0, m.x1)]
    ys = [v for _, m in ins for v in (m.y0, m.y1)]
    x0, y0 = min(xs) - 2, min(ys) - 2
    W = int((max(xs) - x0 + 2) * pxmm) + 1
    H = int((max(ys) - y0 + 2) * pxmm) + 1
    lw = max(1, int(round(cover_mm * pxmm)))

    def P(x, y):
        return ((x - x0) * pxmm, (y - y0) * pxmm)

    final = Image.new("L", (W, H), 0)
    fd = ImageDraw.Draw(final)
    for _, m in ins:
        if m.cmd == STITCH:
            fd.line([P(m.x0, m.y0), P(m.x1, m.y1)], fill=255, width=lw)
    fpx = final.load()
    later = Image.new("L", (W, H), 0)
    ld = ImageDraw.Draw(later)
    lpx = later.load()
    res = {"all": [0.0, 0.0, 0.0, 0.0], "np": [0.0, 0.0, 0.0, 0.0]}  # len, hidden, bare, ontop
    for k, m in reversed(ins):
        if m.cmd == STITCH:
            ld.line([P(m.x0, m.y0), P(m.x1, m.y1)], fill=255, width=lw)
            continue
        L = m.euclid
        if L <= 0:
            continue
        n = max(2, int(L * pxmm * 2))
        hid = bare = top = 0
        for t in range(n):
            f = (t + 0.5) / n
            px, py = P(m.x0 + (m.x1 - m.x0) * f, m.y0 + (m.y1 - m.y0) * f)
            ix, iy = min(W - 1, max(0, int(px))), min(H - 1, max(0, int(py)))
            if lpx[ix, iy]:
                hid += 1
            elif fpx[ix, iy]:
                top += 1
            else:
                bare += 1
        keys = ["all"] if (k in pause_moves or m.after_pause) else ["all", "np"]
        for key in keys:
            r = res[key]
            r[0] += L
            r[1] += L * hid / n
            r[2] += L * bare / n
            r[3] += L * top / n
    a, p = res["all"], res["np"]
    return {"jump_hidden_mm": round(a[1], 1), "jump_visible_mm": round(a[2] + a[3], 1),
            "jump_visible_bare_mm": round(a[2], 1), "jump_visible_ontop_mm": round(a[3], 1),
            "np_jump_mm": round(p[0], 1), "np_visible_mm": round(p[2] + p[3], 1),
            "np_visible_bare_mm": round(p[2], 1)}


# --------------------------------------------------------------------------- Ausgabe
COLS = [
    ("file", "file"),
    ("stitches", "stitch"),
    ("jump_records", "JUMPrec"),
    ("jump_rec_lead", "lead"),
    ("jump_rec_trail", "trail"),
    ("jump_rec_in", "in"),
    ("jump_chains_in", "chains"),
    ("jump_chains_after_pause", "ch@pause"),
    ("trims_file", "TRIM"),
    ("trims_backend", "TRIM(be)"),
    ("color_changes", "CC"),
    ("width_mm", "W mm"),
    ("height_mm", "H mm"),
    ("stitch_thread_mm", "stitch mm"),
    ("jump_thread_mm", "jump mm"),
    ("total_thread_mm", "total mm"),
    ("max_move_euclid_mm", "max E"),
    ("max_move_cheb_mm", "max C"),
    ("critical", "crit"),
    ("critical_nopause_stitch", "crit st"),
    ("critical_nopause_jump", "crit j"),
    ("critical_after_pause", "crit@pause"),
    ("jumps_gt3mm", "j>3"),
    ("jump_disp_sum_mm", "jΣ mm"),
    ("short_stitches", "<0.3"),
]


def markdown_table(rows: list, cols=COLS) -> str:
    head = "| " + " | ".join(c[1] for c in cols) + " |"
    sep = "|" + "|".join("---" for _ in cols) + "|"
    lines = [head, sep]
    for r in rows:
        lines.append("| " + " | ".join(str(r.get(k, "")) for k, _ in cols) + " |")
    return "\n".join(lines)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("files", nargs="+")
    ap.add_argument("--json", help="Ergebnis als JSON in diese Datei ('-' = stdout)")
    ap.add_argument("--crit", type=float, default=CRIT_MM)
    ap.add_argument("--long", type=float, default=JUMP_LONG_MM)
    ap.add_argument("--short", type=float, default=SHORT_MM)
    ap.add_argument("--render", metavar="DIR", help="PNG je Datei in DIR rendern")
    ap.add_argument("--pxmm", type=float, default=8.0)
    ap.add_argument("--extra", action="store_true", help="zweite Tabelle mit Zusatzwerten")
    ap.add_argument("--visible", action="store_true",
                    help="sichtbar liegenbleibenden Sprungfaden schaetzen (verdeckt/blank/obenauf)")
    ap.add_argument("--list-jumps", type=int, default=0, metavar="N",
                    help="je Datei die N laengsten Sprungketten (ohne Pause) auflisten")
    ap.add_argument("--islands", action="store_true",
                    help="Spruenge nach Inseln einordnen (vermeidbar / zwischen Inseln)")
    a = ap.parse_args(argv)

    rows = []
    for f in a.files:
        try:
            d = load(f)
        except Exception as ex:  # noqa: BLE001
            print(f"# FEHLER {f}: {ex}", file=sys.stderr)
            continue
        r = analyze(d, a.crit, a.long, a.short)
        if a.islands:
            r.update(island_analysis(d))
        if a.visible:
            r.update(visibility_analysis(d))
        rows.append(r)
        if a.list_jumps:
            mv = moves(d.records)
            ch = [c for c in jump_chains(mv) if not c["after_pause"]]
            ch.sort(key=lambda c: -c["disp"])
            print(f"# {os.path.basename(f)}: laengste Spruenge ohne Pause "
                  f"(rec = Datensatzindex des ersten JUMP)", file=sys.stderr)
            for c in ch[:a.list_jumps]:
                print(f"  rec {mv[c['moves'][0]].i_to:6d}  {c['disp']:6.1f} mm  n={c['n']}  "
                      f"({c['x0']:.1f},{c['y0']:.1f}) -> ({c['x1']:.1f},{c['y1']:.1f})  "
                      f"chebmax={c['cheb_max']:.1f}", file=sys.stderr)
        if a.render:
            import renderdst
            os.makedirs(a.render, exist_ok=True)
            out = os.path.join(a.render, os.path.splitext(os.path.basename(f))[0] + ".png")
            renderdst.render(d, out, px_per_mm=a.pxmm, crit=a.crit)
    if a.json == "-":
        print(json.dumps(rows, indent=1, ensure_ascii=False))
        return
    print(markdown_table(rows))
    if a.extra:
        extra = [("file", "file"), ("jump_chains_in_nopause", "chains np"),
                 ("jumps_gt3mm_nopause", "j>3 np"), ("jump_disp_sum_nopause_mm", "jΣ np"),
                 ("jump_disp_max_mm", "jmax"), ("jump_chain_buckets_nopause", "buckets np"),
                 ("chains_np_stitchlike", "np<=crit"),
                 ("chains_np_critical", "np crit chains"),
                 ("chains_np_critical_mm", "np crit mm"),
                 ("jump_only_points", "jump-only pts"),
                 ("chains_ge3_records_nopause", "chains>=3rec np"),
                 ("origin_move_mm", "origin mm"), ("critical_origin", "crit orig"),
                 ("max_stitch_cheb_mm", "maxC stitch"), ("stitch_len_median_mm", "med"),
                 ("stitch_len_p95_mm", "p95"), ("zero_stitches", "zero"),
                 ("sew_minutes_600spm", "min@600")]
        print()
        print(markdown_table(rows, extra))
    if a.islands:
        isl = [("file", "file"), ("islands_per_block", "islands/colour"),
               ("min_jumps_if_islands_disjoint", "min jumps"),
               ("jump_chains_in_nopause", "jumps np"),
               ("jumps_same_island", "same-island"), ("jumps_same_island_mm", "same mm"),
               ("jumps_cross_island", "cross-island"), ("jumps_cross_island_mm", "cross mm")]
        print()
        print(markdown_table(rows, isl))
    if a.visible:
        vis = [("file", "file"), ("jump_thread_mm", "jump mm"), ("jump_hidden_mm", "hidden"),
               ("jump_visible_mm", "visible"), ("jump_visible_bare_mm", "vis bare"),
               ("jump_visible_ontop_mm", "vis on top"), ("np_jump_mm", "np jump mm"),
               ("np_visible_mm", "np visible"), ("np_visible_bare_mm", "np vis bare")]
        print()
        print(markdown_table(rows, vis))
    if a.json:
        with open(a.json, "w") as fh:
            json.dump(rows, fh, indent=1, ensure_ascii=False)


if __name__ == "__main__":
    main()
