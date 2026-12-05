"""Manuelle Musterbearbeitung: Bereiche wegradieren und Linien hinzufuegen.

Der Nutzer zieht die Auswahl in der Dashboard-Vorschau auf - also in den
Koordinaten, die er dort tatsaechlich sieht (mm, Rahmenmitte = 0,0, bereits
skaliert/gespiegelt). Das Muster selbst liegt aber in seinen eigenen
Original-mm vor und wird erst durch transform.fit_pattern() in die
Vorschau-Koordinaten gebracht.

Statt die Auswahl rueckwaerts ins Musterkoordinatensystem zu rechnen (fehler-
anfaellig: Skalierung, Spiegelung und Bounding-Box-Zentrierung muessten alle
exakt invertiert werden), gehen wir den umgekehrten Weg: die Stiche werden
mit genau derselben Transformation nach vorne gerechnet, die auch die
Vorschau erzeugt hat, und dort getestet. fit_pattern() liefert pro Stich
genau einen Eintrag in unveraenderter Reihenfolge, die Zuordnung ist also
1:1 - was der Nutzer umrandet sieht, ist exakt das, was verschwindet.
"""
from __future__ import annotations

import math
from typing import Callable, Sequence

from .pattern import COLOR_CHANGE, END, JUMP, STITCH, TRIM, Pattern, Stitch

# Kommandos ohne eigene Position im Muster (Farbwechsel/Trim/Ende tragen die
# Koordinate 0,0 und wuerden sonst faelschlich mitgeloescht, sobald jemand
# einen Bereich um die Rahmenmitte aufzieht.
_NON_GEOMETRIC = (COLOR_CHANGE, TRIM, END)

SHAPES = ("rect", "circle", "lasso")

Point = tuple[float, float]
RegionTest = Callable[[float, float], bool]


def make_region_test(shape: str, points: Sequence[Sequence[float]]) -> RegionTest:
    """Baut den Punkt-drin?-Test fuer eine der drei Auswahlformen.

    rect   zwei gegenueberliegende Ecken
    circle Mittelpunkt + ein Punkt auf dem Rand (so zieht man ihn auch auf)
    lasso  Polygonzug des frei gezogenen Bereichs
    """
    if shape not in SHAPES:
        raise ValueError(f"Unbekannte Auswahlform: {shape} (erwartet: {', '.join(SHAPES)})")

    pts = [(float(p[0]), float(p[1])) for p in points]

    if shape == "rect":
        if len(pts) < 2:
            raise ValueError("Rechteck braucht zwei Eckpunkte")
        (x0, y0), (x1, y1) = pts[0], pts[1]
        lo_x, hi_x = min(x0, x1), max(x0, x1)
        lo_y, hi_y = min(y0, y1), max(y0, y1)
        return lambda x, y: lo_x <= x <= hi_x and lo_y <= y <= hi_y

    if shape == "circle":
        if len(pts) < 2:
            raise ValueError("Kreis braucht Mittelpunkt und Randpunkt")
        (cx, cy), (ex, ey) = pts[0], pts[1]
        r2 = (ex - cx) ** 2 + (ey - cy) ** 2
        return lambda x, y: (x - cx) ** 2 + (y - cy) ** 2 <= r2

    if len(pts) < 3:
        raise ValueError("Freier Bereich braucht mindestens drei Punkte")
    return lambda x, y: _point_in_polygon(x, y, pts)


def _point_in_polygon(x: float, y: float, poly: Sequence[Point]) -> bool:
    """Strahlensatz-Test (ray casting), Standardverfahren fuer beliebige,
    auch konkave Polygone - genau das, was ein frei gezogener Bereich ist."""
    inside = False
    n = len(poly)
    j = n - 1
    for i in range(n):
        xi, yi = poly[i]
        xj, yj = poly[j]
        # Kante schneidet die waagerechte Strahlenlinie durch (x, y)?
        if (yi > y) != (yj > y):
            x_cross = (xj - xi) * (y - yi) / (yj - yi) + xi
            if x < x_cross:
                inside = not inside
        j = i
    return inside


def _seg_len(a: Point, b: Point) -> float:
    return math.hypot(a[0] - b[0], a[1] - b[1])


def insert_polyline(
    pattern: Pattern,
    points: Sequence[Point],
    protect_before: int = 0,
) -> tuple[Pattern, int, int]:
    """Fuegt eine selbst gezeichnete Linie an der guenstigsten Stelle ein.

    "Guenstigste Stelle" heisst: dort, wo die Linie die geringste zusaetzliche
    Wegstrecke erzeugt. Wuerde man stur ans Ende anhaengen, muesste die
    Maschine nach dem letzten Stich quer durchs Motiv zum Anfang der neuen
    Linie fahren und danach wieder zurueck - man wuerde sich also genau die
    langen Sprungfaeden einhandeln, die der Rest des Programms muehsam
    vermeidet. Geprueft wird auch die umgekehrte Laufrichtung.

    protect_before schuetzt bereits gestickte Stiche: waehrend einer Pause
    darf nur hinter dem aktuellen Fortschritt eingefuegt werden.

    Rueckgabe: (neues Muster, Einfuegeposition, Anzahl neuer Stiche)
    """
    pts = [(float(x), float(y)) for x, y in points]
    if len(pts) < 2:
        raise ValueError("Eine Linie braucht mindestens zwei Punkte")

    stitches = pattern.stitches
    lo = max(0, min(protect_before, len(stitches)))

    best_at, best_cost, best_rev = len(stitches), math.inf, False
    for at in range(lo, len(stitches) + 1):
        prev = stitches[at - 1] if at > 0 else None
        nxt = stitches[at] if at < len(stitches) else None
        # Nur an Grenzen zwischen zwei Nahtstuecken einfuegen (vor einem
        # Sprung/Befehl, ganz am Anfang oder am Ende). Mitten in einer Naht
        # fiel sonst der Originalstich prev -> nxt weg (er wurde nie mehr
        # genaeht), und der Rueckweg zur Naht galt als Originalnaht.
        if nxt is not None and prev is not None and nxt.cmd == STITCH:
            continue
        for rev in (False, True):
            head = pts[-1] if rev else pts[0]
            tail = pts[0] if rev else pts[-1]
            cost = 0.0
            if prev is not None:
                cost += _seg_len((prev.x_mm, prev.y_mm), head)
            if nxt is not None:
                cost += _seg_len(tail, (nxt.x_mm, nxt.y_mm))
                if prev is not None and nxt.cmd == JUMP:
                    # Der bisherige Sprung prev -> nxt faellt weg
                    cost -= _seg_len((prev.x_mm, prev.y_mm), (nxt.x_mm, nxt.y_mm))
            if cost < best_cost:
                best_cost, best_at, best_rev = cost, at, rev

    line = list(reversed(pts)) if best_rev else pts
    # Erster Punkt als JUMP: die Anfahrt zur neuen Linie ist keine Naht.
    # Liegt sie nah genug am Vorgaenger, macht _emit-artiges Verhalten daraus
    # ohnehin faktisch eine durchgehende Naht (die Maschine faehrt jeden
    # Punkt gleich an, siehe pattern.py).
    new = [Stitch(line[0][0], line[0][1], JUMP)]
    new += [Stitch(x, y, STITCH) for x, y in line[1:]]

    merged = list(stitches[:best_at]) + new + list(stitches[best_at:])
    return Pattern(name=pattern.name, stitches=merged), best_at, len(new)


def erase_region(
    pattern: Pattern,
    fitted_steps: Sequence[tuple[int, int, str]],
    steps_per_mm: float,
    inside: RegionTest,
    protect_before: int = 0,
) -> tuple[Pattern, int]:
    """Entfernt alle Stiche, deren Vorschau-Position im Bereich liegt.

    fitted_steps ist das Ergebnis von transform.fit_pattern() mit denselben
    Parametern, die auch die angezeigte Vorschau erzeugt haben - Index i
    gehoert zu pattern.stitches[i].

    Faellt mitten aus einem Pfad ein Stueck weg, wird der erste erhaltene
    Stich danach zum JUMP hochgestuft: die Naht ist dort unterbrochen, und
    genau das markiert JUMP in der Vorschau (die Maschine selbst faehrt
    ohnehin jeden Punkt gleich an, siehe pattern.py).
    """
    if len(fitted_steps) != len(pattern.stitches):
        raise ValueError(
            "Vorschau passt nicht zum Muster "
            f"({len(fitted_steps)} Punkte vs. {len(pattern.stitches)} Stiche)"
        )

    kept: list[Stitch] = []
    removed = 0
    gap = False

    for i, (stitch, (sx, sy, _cmd)) in enumerate(zip(pattern.stitches, fitted_steps)):
        if stitch.cmd in _NON_GEOMETRIC:
            kept.append(stitch)
            continue
        # Bereits genaehte Stiche sind unantastbar: der Faden liegt schon im
        # Stoff, sie aus der Liste zu nehmen wuerde nur die Buchhaltung des
        # Feeders gegenueber der Realitaet verschieben.
        if i >= protect_before and inside(sx / steps_per_mm, sy / steps_per_mm):
            removed += 1
            gap = True
            continue
        if gap and stitch.cmd == STITCH:
            stitch = Stitch(stitch.x_mm, stitch.y_mm, JUMP, stitch.kind)
        gap = False
        kept.append(stitch)

    return Pattern(name=pattern.name, stitches=kept), removed
