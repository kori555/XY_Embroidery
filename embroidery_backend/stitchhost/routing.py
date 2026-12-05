"""Sprungfreie Wegführung.

Ziel: kein Sprung mehr - und das Bild wird dabei nicht schlechter.

Warum das für DIESE Maschine so wichtig ist
-------------------------------------------
Die Nadel lässt sich nicht heben. Ein Sprung wird nicht übersprungen, sondern
als gerade Linie quer über den Stoff GENÄHT. Ist er länger als die
Rahmenbewegung zwischen zwei Nadelstichen, sticht die Nadel zusätzlich in den
noch fahrenden Stoff. Jeder Übergang zwischen zwei Nahtstücken muss also
genäht werden - die Frage ist nur, WO der Faden dabei liegt.

Das Verfahren
-------------
1. **Fadengraph ohne Verschmelzen.** Jeder Stichpunkt ist ein Knoten, jeder
   Stich eine Kante. Lange Stiche bekommen Zwischenpunkte. Punkte
   verschiedener Nahtstücke, die näher als `touch_mm` liegen, werden als
   kurze "Berührung" verbunden. (Verschmelzen naher Punkte zieht bei 0,4-mm-
   Stichen ganze Abschnitte zu Klumpen zusammen - siehe Stickprogramm2
   docs/07-wegfuehrung.md.)
2. **Inseln über ihre nächsten Punkte verbinden.** Was sich nicht berührt,
   wird über einen minimalen Spannbaum verbunden, dessen Kanten ("Brücken")
   genau zwischen den nächstgelegenen Punkten zweier Inseln liegen. Das
   nächste Punktpaar zweier Punktmengen ist immer eine Kante der
   Delaunay-Triangulation, darum reicht diese als Kandidatenmenge. Der
   sichtbare Weg über blanken Stoff ist damit so kurz, wie es überhaupt geht
   (die Summe des Spannbaums ist eine untere Schranke). Früher wurde an der
   Stelle gesprungen, an der die vorige Insel zufällig endete - bis 105 mm
   statt 5 mm.
3. **Lagen bleiben erhalten.** Kreuzen sich zwei Nahtstücke flächig (Umriss
   auf Füllung, Kreuzschraffur), bleibt ihre Reihenfolge aus der Datei
   (Präzedenz im Rundreiseproblem). Ein Stück, das sich selbst kreuzt
   (Satin mit Unterlage im selben Stück), wird nie umgedreht. Deckungsgleiche
   Überlagerung (Dreifachnaht) ist dagegen egal und schränkt nicht ein.
4. **Rundreise** über die Nahtstücke nach Graphabständen: gierig und in
   Dateireihenfolge vorwärts, außerdem RÜCKWÄRTS geplant; jeweils 2-opt und
   Or-opt. Geschlossene Schleifen dürfen an jedem Punkt beginnen.
5. **Zeitbewusste Verbinder.** Jeder Übergang wird gewichtet danach, ob der
   Faden dort SPÄTER noch überdeckt wird (billig, unsichtbar), schon fertig
   ist (teurer, läge obenauf) oder über Stoff läuft (teuer). Zwei Wege
   werden gerechnet, der günstigere gewinnt: entlang vorhandener Fäden
   (Fadengraph) und quer durch ein Abdeckungsraster (0,2 mm) - dort darf ein
   Verbinder auch schräg durch eine Fläche laufen, die später noch gefüllt
   wird (Ink/Stitch "underpath", Brother-Patent US8335584B2). Ein Rasterweg
   darf aber nie ein längeres Stück über blanken Stoff ziehen als 3 mm bzw.
   als ohnehin nötig. Von den Kandidaten aus 4 gewinnt der mit dem
   geringsten sichtbaren Aufwand. Das Rückwärtsplanen ist dabei der
   entscheidende Trick (aus Ink/Stitch): gierige Reihenfolgen müssen am Ende
   quer zurück - rückwärts geplant liegen diese Wege am ANFANG, wo die
   spätere Naht sie zudeckt.
6. **Stichlänge.** Verbinder werden vereinfacht (höchstens 0,15 mm neben dem
   Faden) und in gleich lange Stiche zerlegt, nie länger als die Maschine
   zwischen zwei Nadelstichen fährt. Optional werden auch zu lange
   ORIGINALstiche auf der eigenen Linie geteilt, mit versetzten
   Teilungspunkten, damit keine Einstichlinie entsteht.
7. **Weite Brücken** (länger als `max_bridge_mm`) werden nicht genäht:
   Vernähen, Pause zum Fadenabschneiden (TRIM), Sprung, Vernähen.

Eingefügte Stiche tragen `kind`: "connector" (Verbinder/Brücke), "tie"
(Vernähstich), "split" (Teilungspunkt eines zu langen Originalstichs). Ein
Originalstich, in den ein Verbinder mündet, heißt "entry" (nur damit die
Vorschau das letzte Verbinderstück mitfärbt). Ein erneuter Lauf entfernt
zuerst alles Eingefügte und rechnet neu.
"""
from __future__ import annotations

import math
import time
from dataclasses import dataclass, field
from typing import Callable, Optional

import numpy as np
from scipy.sparse import csr_matrix
from scipy import ndimage
from scipy.sparse.csgraph import connected_components, dijkstra, minimum_spanning_tree
from scipy.spatial import Delaunay, QhullError, cKDTree
from skimage.graph import MCP_Geometric

from .pattern import COLOR_CHANGE, END, JUMP, STITCH, TRIM, Pattern, Stitch

Point = tuple[float, float]

TOUCH_MM = 1.5            # ab hier gelten zwei Fäden als verbunden
DENSIFY_MM = 0.8          # Zwischenpunkte auf Stichen, die länger sind
CONNECTOR_STEP_MM = 2.0   # längster Stich eines Verbinders
MAX_BRIDGE_MM = 10.0      # längere Brücken über Stoff werden zur Pause
SIMPLIFY_MM = 0.15        # so weit darf ein Verbinder neben dem Faden liegen

# Gewichte der Wegsuche (Faden, der später noch überdeckt wird = 1)
ON_TOP_PENALTY = 4.0      # Faden, der schon genäht ist: der Verbinder läge obenauf
TOUCH_PENALTY = 3.0       # kurzer Hüpfer über Stoff zwischen sich berührenden Nähten
BRIDGE_PENALTY = 20.0     # Brücke zwischen Inseln über blanken Stoff

# Lagen
OVERLAP_MM = 0.2          # näher: die Fäden liegen aufeinander
OVERLAP_MIN_MM = 1.0      # so lang muss eine Überlagerung mindestens sein
CROSS_DEG = 25.0          # erst ab diesem Winkel ist sichtbar, welcher oben liegt
SELF_LAYER_SHARE = 0.10   # Anteil sich selbst kreuzender Naht: Stück hat innere Lagen
SELF_LAYER_MM = 3.0       # so viel innere Lage ist auch bei langen Stücken zu viel zum Umdrehen
COINCIDENT_MM = 0.1       # parallel UND so nah an der Linie: deckungsgleich (Doppelnaht; DST rastert 0,1 mm)

# Abdeckungsraster: Verbinder dürfen auch QUER durch Flächen laufen, die
# später noch gefüllt werden (nicht nur entlang vorhandener Fäden).
RASTER_MM = 0.2           # Zellgröße
RASTER_MAX_CELLS = 4_000_000  # darüber wird die Zelle größer (Speicher)
THREAD_R_MM = 0.2         # halbe Fadenbreite
GAP_MM = 0.6              # Lücken bis zu dieser Breite zwischen Reihen gelten als bedeckt
RASTER_MARGIN_MM = 4.0    # Suchfenster um Start und Ziel
RASTER_SIMPLIFY_MM = 0.25 # so weit darf der vereinfachte Rasterweg abweichen
BARE_OK_MM = 3.0          # so kurze Stücke über Stoff fallen nicht auf (Wilcom/Hatch: unter 3 mm)
SHORT_BRIDGE_MM = 3.0     # so nahe Inseln dürfen überall verbunden werden, nicht nur am Spannbaum
USE_RASTER = True

CLOSE_MM = 1.0            # Anfang und Ende näher: Schleife, Einstieg frei wählbar
TIE_MM = 1.0              # Länge eines Vernähstichs (üblich 1-1,5 mm)
SAFETY = 0.95             # Abstand zur Bewegungsgrenze (Rundung auf Motorschritte)
MIN_LIMIT_MM = 0.5        # kleinere Grenze = Eingabefehler (0,5 mm entspr. etwa 4500 Stiche/min)
TOUR_SECONDS = 20.0       # Zeitgrenze für die Rundreise-Verbesserung je Farbe
START_MM_COST = 1.0       # Aufschlag je mm für den (von Hand gekurbelten) Weg zum Start nach Pause/Farbwechsel
MAX_REALIZE = 2           # so viele Kandidaten werden bei großen Mustern zeitbewusst verlegt
REALIZE_ALL_UP_TO = 250   # bis zu so vielen Nahtstücken: alle Kandidaten verlegen
THIN_FOR_MATRIX = True    # Abstandsmatrix auf ausgedünntem Graph (schneller)

_BIG = 1e12


@dataclass
class RoutingReport:
    jumps_before: int = 0
    jumps_after: int = 0          # verbleibende Sprünge = bewusste Pausen (TRIM)
    islands: int = 0
    runs: int = 0
    bridges: int = 0              # genähte Stücke über blanken Stoff ab 1 mm (Brücken)
    bridge_mm: float = 0.0        # deren Länge
    bridge_max_mm: float = 0.0
    pauses: int = 0               # Brücken, die zu weit waren -> Pause + Sprung
    connector_mm: float = 0.0
    connector_stitches: int = 0
    hidden_mm: float = 0.0        # Verbinder auf Faden, der später noch genäht wird
    on_top_mm: float = 0.0        # Verbinder auf fertiger Naht
    bare_mm: float = 0.0          # Verbinder über Stoff (Brücken + kurze Hüpfer)
    trims_removed: int = 0
    fixed_runs: int = 0           # Stücke mit innerer Lage (nie umgedreht)
    layer_pairs: int = 0          # geschützte Lagen-Paare
    long_split: int = 0           # geteilte Originalstiche
    split_stitches: int = 0       # dafür eingefügte Einstiche
    max_move_mm: float = 0.0      # längste Bewegung danach (Tschebyschew)
    limit_mm: float = 0.0         # Grenze, mit der gerechnet wurde (0 = keine)
    sewn_mm: float = 0.0
    seconds: float = 0.0
    blocks: list[dict] = field(default_factory=list)

    def as_dict(self) -> dict:
        return {
            "jumps_before": self.jumps_before,
            "jumps_after": self.jumps_after,
            "islands": self.islands,
            "runs": self.runs,
            "bridges": self.bridges,
            "bridge_mm": round(self.bridge_mm, 1),
            "bridge_max_mm": round(self.bridge_max_mm, 1),
            "pauses": self.pauses,
            "connector_m": round(self.connector_mm / 1000.0, 3),
            "connector_stitches": self.connector_stitches,
            "hidden_m": round(self.hidden_mm / 1000.0, 3),
            "on_top_m": round(self.on_top_mm / 1000.0, 3),
            "bare_mm": round(self.bare_mm, 1),
            "trims_removed": self.trims_removed,
            "fixed_runs": self.fixed_runs,
            "layer_pairs": self.layer_pairs,
            "long_split": self.long_split,
            "split_stitches": self.split_stitches,
            "max_move_mm": round(self.max_move_mm, 2),
            "limit_mm": round(self.limit_mm, 2),
            "sewn_m": round(self.sewn_mm / 1000.0, 3),
            "extra_percent": round(100.0 * self.connector_mm / self.sewn_mm, 1) if self.sewn_mm else 0.0,
            "seconds": round(self.seconds, 2),
        }


# --------------------------------------------------------------------------
# Zerlegen
# --------------------------------------------------------------------------

def _blocks(stitches: list[Stitch]) -> list[tuple[list[Stitch], Optional[Stitch]]]:
    """Nach Farbwechseln trennen. Rückgabe: (Stiche des Blocks, Farbwechsel danach)."""
    out, cur = [], []
    for s in stitches:
        if s.cmd == END:
            break
        if s.cmd == COLOR_CHANGE:
            out.append((cur, s))
            cur = []
        else:
            cur.append(s)
    out.append((cur, None))
    return out


def _runs(block: list[Stitch]) -> tuple[list[list[Stitch]], int, int]:
    """Nahtstücke eines Blocks. Ein Stück braucht mindestens einen echten Stich.

    Aufeinanderfolgende Sprung-Datensätze zählen als EIN Sprung - das
    DST-Format zerlegt lange Sprünge in 12,1-mm-Stücke, das sind keine
    eigenen Nahtstücke. Auch die Sprungkette vom Ursprung, mit der jede DST
    beginnt, fällt dabei weg. Rückgabe: (Stücke, logische Sprünge, TRIMs).
    """
    runs: list[list[Stitch]] = []
    cur: list[Stitch] = []
    trims = 0
    for s in block:
        if s.cmd == STITCH:
            cur.append(s)
            continue
        if s.cmd == TRIM:
            trims += 1
        if len(cur) >= 2:
            runs.append(cur)
        # Der Punkt eines Sprungs ist der Ausgangspunkt des nächsten Stücks.
        cur = [s] if s.cmd == JUMP else ([cur[-1]] if cur else [])
    if len(cur) >= 2:
        runs.append(cur)
    return runs, max(0, len(runs) - 1), trims


INSERTED = ("connector", "tie", "split")   # vom Router eingefügt
ENTRY = "entry"   # Originalstich, in den ein Verbinder mündet (nur für die Vorschau)


def _strip_inserted(stitches: list[Stitch]) -> list[Stitch]:
    """Stiche entfernen, die ein früherer Lauf eingefügt hat.

    Sonst würde ein zweiter Druck auf "Sprünge entfernen" (etwa mit anderer
    Brückengrenze) die alten Verbinder als Naht behandeln und an jeder Pause
    weitere Vernähstiche anhäufen. Wo ein Verbinder entfällt, ist die Naht
    wieder unterbrochen - der nächste Originalstich wird zum Sprung.
    Teilungspunkte fallen einfach weg (der Stich ist wieder ganz)."""
    out: list[Stitch] = []
    getrennt = False
    for s in stitches:
        if s.kind == "connector":
            getrennt = True
            continue
        if s.kind in ("tie", "split"):
            # Vernähstiche gehen vor und zurück, Teilungspunkte liegen auf dem
            # Stich - beide unterbrechen die Naht nicht. Außer der Punkt ist
            # ein JUMP (vom Radieren hochgestuft): dann bleibt die Lücke.
            if s.cmd == JUMP:
                getrennt = True
            continue
        if s.kind == ENTRY:
            # Der Stich DORTHIN war eingefügt (Verbinder ohne Zwischenpunkt,
            # Schleifenschluss) - auch hier ist die Originalnaht unterbrochen.
            getrennt = True
        kind = "" if s.kind == ENTRY else s.kind
        cmd = JUMP if (getrennt and s.cmd == STITCH) else s.cmd
        if s.cmd in (STITCH, JUMP):
            getrennt = False
        out.append(s if (cmd == s.cmd and kind == s.kind) else Stitch(s.x_mm, s.y_mm, cmd, kind))
    return out


def _block_ties(stitches: list[Stitch]) -> list[tuple[bool, bool]]:
    """Je Farbblock: beginnt/endet er mit Vernähstichen eines früheren Laufs?
    Dann ist dieser Fadenanfang/-ende vom Router verschoben worden und braucht
    sie wieder - auch wenn der neue Lauf dieselbe Stelle wählt."""
    out = []
    for block, _cc in _blocks(stitches):
        pos = [x for x in block if x.cmd in (STITCH, JUMP)]
        anfang = len(pos) > 1 and pos[1].kind == "tie"
        ende = len(pos) > 1 and pos[-1].kind == "tie"
        out.append((anfang, ende))
    return out


def _logical_jumps(stitches: list[Stitch]) -> tuple[int, int]:
    """(Sprünge, echte Fadenschnitte) wie in der Eingabe - für den Bericht.
    Pausen eines früheren Laufs (TRIM zwischen Vernähstichen) zählen nicht als
    Fadenschnitt, der wegfällt."""
    spruenge, trims = 0, 0
    for block, _cc in _blocks(stitches):
        _r, sp, _t = _runs(block)
        spruenge += sp
    for i, s in enumerate(stitches):
        if s.cmd == TRIM and not (i > 0 and stitches[i - 1].kind == "tie"):
            trims += 1
    return spruenge, trims


def _length(pts) -> float:
    return sum(math.dist(a, b) for a, b in zip(pts, pts[1:]))


def _xy(s: Stitch) -> Point:
    return (s.x_mm, s.y_mm)


def _cheb(a: Point, b: Point) -> float:
    return max(abs(a[0] - b[0]), abs(a[1] - b[1]))


# --------------------------------------------------------------------------
# Lagen
# --------------------------------------------------------------------------

def _samples(run: list[Stitch], step: float):
    """Punkte entlang der Naht, mit Bogenlänge und Richtung (mod 180°)."""
    pts, arc, ang = [], [], []
    s0 = 0.0
    for a, b in zip(run, run[1:]):
        dx, dy = b.x_mm - a.x_mm, b.y_mm - a.y_mm
        L = math.hypot(dx, dy)
        if L < 1e-9:
            continue
        n = max(1, int(L / step))
        t = np.arange(n) / n
        pts.append(np.stack([a.x_mm + dx * t, a.y_mm + dy * t], 1))
        arc.append(s0 + L * t)
        ang.append(np.full(n, math.atan2(dy, dx) % math.pi))
        s0 += L
    if not pts:
        return np.zeros((0, 2)), np.zeros(0), np.zeros(0)
    return np.concatenate(pts), np.concatenate(arc), np.concatenate(ang)


def _crossing(A: np.ndarray, pairs: np.ndarray) -> np.ndarray:
    d = np.abs(A[pairs[:, 0]] - A[pairs[:, 1]])
    d = np.minimum(d, math.pi - d)
    return d >= math.radians(CROSS_DEG)


def _self_layered(run: list[Stitch]) -> bool:
    """Hat das Stück eine innere Lage? (Satin mit Unterlage, Kreuzschraffur
    in einem Zug.) Dann darf es weder umgedreht noch rotiert werden - sonst
    läge die Unterlage oben. Erkennung: Stellen, die entlang der Naht weit
    auseinander, im Raum aber übereinander liegen und sich kreuzen - und zwar
    auf einem nennenswerten Anteil der Naht. Die Ecken einer Mehrfachkontur
    kreuzen sich auch kurz, das ist aber nur ein kleiner Anteil."""
    step = OVERLAP_MM * 0.75
    P, S, A = _samples(run, step)
    if len(P) < 4:
        return False
    pairs = cKDTree(P).query_pairs(OVERLAP_MM, output_type="ndarray")
    if not len(pairs):
        return False
    abstand = np.abs(S[pairs[:, 0]] - S[pairs[:, 1]])
    far = abstand > 3.0
    kreuz = _crossing(A, pairs)
    cross = far & kreuz
    if int(cross.sum()) < max(2, int(OVERLAP_MIN_MM / step)):
        return False
    if len(np.unique(pairs[cross].ravel())) >= SELF_LAYER_SHARE * len(P):
        return True
    # Lange Stücke: ein kleiner ANTEIL kann trotzdem viele mm Lage sein
    # (Laufstich unter späterem Satin im selben Zug). Nur die Ecken einer
    # deckungsgleich zurückgelegten Bahn (Dreifachnaht) zählen nicht.
    zurueck = np.zeros(len(P), dtype=bool)
    zurueck[pairs[far & ~kreuz].ravel()] = True
    # Nur WEIT auseinanderliegende Stellen (sonst fixierten schon die Eckfalten
    # eines Zickzacks oder einer Satinsäule das ganze Stück).
    echt = pairs[cross & (abstand > 30.0)]
    echt = echt[~(zurueck[echt[:, 0]] & zurueck[echt[:, 1]])]
    return len(np.unique(echt.ravel())) * step >= SELF_LAYER_MM


def _precedence(runs: list[list[Stitch]]) -> np.ndarray | None:
    """prec[a, b]: Stück a muss vor Stück b genäht werden.

    Nur wo sich zwei Stücke flächig KREUZEN, ist sichtbar, welches oben liegt.
    Deckungsgleiches Übereinander (Doppelnaht, zurückgelegter Weg) ist egal.
    Die Reihenfolge der Datei ist widerspruchsfrei, also auch diese Ordnung.
    """
    m = len(runs)
    step = OVERLAP_MM * 0.75
    pts, lab, ang = [], [], []
    for ri, run in enumerate(runs):
        P, _S, A = _samples(run, step)
        if len(P):
            pts.append(P)
            lab.append(np.full(len(P), ri))
            ang.append(A)
    if not pts:
        return None
    P = np.concatenate(pts); L = np.concatenate(lab); A = np.concatenate(ang)
    pairs = cKDTree(P).query_pairs(OVERLAP_MM, output_type="ndarray")
    if not len(pairs):
        return None
    ra, rb = L[pairs[:, 0]], L[pairs[:, 1]]
    # Sichtbar ist die Lage auch bei parallelen, aber VERSETZTEN Fäden (Satin
    # quer über fast gleich laufende Füllreihen). Egal ist nur Deckungsgleiches.
    dv = P[pairs[:, 1]] - P[pairs[:, 0]]
    quer = np.abs(dv[:, 0] * np.sin(A[pairs[:, 0]]) - dv[:, 1] * np.cos(A[pairs[:, 0]]))
    keep = (ra != rb) & (_crossing(A, pairs) | (quer > COINCIDENT_MM))
    if not keep.any():
        return None
    ra, rb = np.minimum(ra[keep], rb[keep]), np.maximum(ra[keep], rb[keep])
    key, cnt = np.unique(ra * m + rb, return_counts=True)
    key = key[cnt >= max(2, int(OVERLAP_MIN_MM / step))]
    if not len(key):
        return None
    prec = np.zeros((m, m), dtype=bool)
    prec[key // m, key % m] = True
    return prec


# --------------------------------------------------------------------------
# Fadengraph
# --------------------------------------------------------------------------

class _ThreadGraph:
    """Knoten = Stichpunkte (+ Zwischenpunkte). Jede Kante hat eine Klasse:
        >= 0 : Stich des Nahtstücks mit dieser Nummer
          -1 : Berührung zweier Nahtstücke (kurzer Hüpfer über Stoff)
       <= -2 : Brücke zwischen Inseln (Nr. -2-cls)
    """

    def __init__(self, runs: list[list[Stitch]], touch_mm: float, densify_mm: float):
        pts: list[Point] = []
        run_of: list[int] = []
        ei: list[int] = []; ej: list[int] = []; el: list[float] = []; ec: list[int] = []
        self.run_ends: list[tuple[int, int]] = []
        self.orig_nodes: list[np.ndarray] = []   # Knoten der Originalpunkte je Stück
        for ri, run in enumerate(runs):
            erst = len(pts)
            orig = [erst]
            for i, st in enumerate(run):
                p = _xy(st)
                if i == 0:
                    pts.append(p); run_of.append(ri)
                    continue
                a = pts[-1]
                laenge = math.dist(a, p)
                n = int(laenge // densify_mm) if densify_mm > 0 else 0
                prev = len(pts) - 1
                teil = laenge / (n + 1)
                for k in range(1, n + 1):
                    t = k / (n + 1)
                    pts.append((a[0] + (p[0] - a[0]) * t, a[1] + (p[1] - a[1]) * t)); run_of.append(ri)
                    ei.append(prev); ej.append(len(pts) - 1); el.append(teil); ec.append(ri)
                    prev = len(pts) - 1
                pts.append(p); run_of.append(ri)
                ei.append(prev); ej.append(len(pts) - 1); el.append(teil); ec.append(ri)
                orig.append(len(pts) - 1)
            self.run_ends.append((erst, len(pts) - 1))
            self.orig_nodes.append(np.array(orig, dtype=np.int64))
        self.P = np.array(pts, dtype=float) if pts else np.zeros((0, 2))
        self.run_of = np.array(run_of, dtype=np.int64)
        self.n = len(pts)
        if self.n > 1:
            paare = cKDTree(self.P).query_pairs(touch_mm, output_type="ndarray")
            if len(paare):
                paare = paare[self.run_of[paare[:, 0]] != self.run_of[paare[:, 1]]]
            if len(paare):
                d = np.hypot(*(self.P[paare[:, 0]] - self.P[paare[:, 1]]).T)
                ei += paare[:, 0].tolist(); ej += paare[:, 1].tolist()
                el += d.tolist(); ec += [-1] * len(d)
        self.ei = np.array(ei, dtype=np.int64)
        self.ej = np.array(ej, dtype=np.int64)
        self.el = np.array(el, dtype=float)
        self.ec = np.array(ec, dtype=np.int64)
        self.bridges: list[tuple[int, int, float]] = []

    def _thin_touches(self, paare: np.ndarray) -> np.ndarray:
        """Je Punkt und Nachbarstück nur die nächste Berührung behalten.

        In einer Füllung liegt jeder Punkt innerhalb von 1,5 mm zu Dutzenden
        Punkten der Nachbarreihen. Für den kürzesten Weg reicht die nächste
        je Nachbarstück - die anderen sind entlang der Nachbarnaht erreichbar.
        Das macht den Graph um ein Vielfaches kleiner und die Wegsuche schneller."""
        a = np.concatenate([paare[:, 0], paare[:, 1]])
        b = np.concatenate([paare[:, 1], paare[:, 0]])
        d = np.hypot(*(self.P[a] - self.P[b]).T)
        rb = self.run_of[b]
        order = np.lexsort((d, rb, a))
        a, b, rb = a[order], b[order], rb[order]
        first = np.ones(len(a), dtype=bool)
        first[1:] = (a[1:] != a[:-1]) | (rb[1:] != rb[:-1])
        a, b = a[first], b[first]
        lo, hi = np.minimum(a, b), np.maximum(a, b)
        return np.unique(np.stack([lo, hi], 1), axis=0)

    # -- Inseln ------------------------------------------------------------
    def components(self, include_bridges: bool = False) -> np.ndarray:
        sel = np.ones(len(self.ei), dtype=bool) if include_bridges else self.ec >= -1
        G = csr_matrix((np.ones(int(sel.sum())), (self.ei[sel], self.ej[sel])), shape=(self.n, self.n))
        return connected_components(G, directed=False)[1]

    def add_bridges(self, lab: np.ndarray) -> None:
        """Inseln über ihre nächsten Punkte verbinden (minimaler Spannbaum)."""
        k = int(lab.max()) + 1 if len(lab) else 0
        if k <= 1:
            return
        key = np.round(self.P / 1e-4).astype(np.int64)
        _u, first = np.unique(key, axis=0, return_index=True)
        Q = self.P[first]
        e = np.zeros((0, 2), dtype=np.int64)
        if len(Q) >= 3:
            try:
                s = Delaunay(Q).simplices
                e = np.vstack([s[:, [0, 1]], s[:, [1, 2]], s[:, [0, 2]]])
            except (QhullError, ValueError):
                e = np.zeros((0, 2), dtype=np.int64)
        if not len(e) and len(Q) >= 2:
            # Alle Punkte auf einer Linie (Delaunay geht dann nicht): entlang
            # der Linie sortieren - die nächsten Paare sind dann Nachbarn.
            achse = Q[np.argmax(np.hypot(*(Q - Q[0]).T))] - Q[0]
            order = np.argsort((Q - Q[0]) @ achse)
            e = np.stack([order[:-1], order[1:]], 1)
        a = first[e[:, 0]]; b = first[e[:, 1]]
        la, lb = lab[a], lab[b]
        m = la != lb
        a, b, la, lb = a[m], b[m], la[m], lb[m]
        if not len(a):
            return
        d = np.hypot(*(self.P[a] - self.P[b]).T)
        # Alle kurzen Querverbindungen (vor dem Ausdünnen auf ein Paar je
        # Inselpaar) merken: liegen zwei Inseln auf langer Strecke nah
        # beieinander, darf man überall hinüber - nicht nur an der einen
        # Stelle, die der Spannbaum zufällig gewählt hat.
        kurz = d <= SHORT_BRIDGE_MM
        kurz_a, kurz_b, kurz_d = a[kurz], b[kurz], d[kurz]
        lo, hi = np.minimum(la, lb), np.maximum(la, lb)
        order = np.lexsort((d, hi, lo))
        lo, hi, a, b, d = lo[order], hi[order], a[order], b[order], d[order]
        keep = np.ones(len(lo), dtype=bool)
        keep[1:] = (lo[1:] != lo[:-1]) | (hi[1:] != hi[:-1])
        lo, hi, a, b, d = lo[keep], hi[keep], a[keep], b[keep], d[keep]
        T = minimum_spanning_tree(csr_matrix((d + 1e-9, (lo, hi)), shape=(k, k))).tocoo()
        pick = {(int(min(r, c)), int(max(r, c))) for r, c in zip(T.row, T.col)}
        neu_i, neu_j, neu_l, neu_c = [], [], [], []
        schon = set()
        for x, y, p, q, dd in zip(lo.tolist(), hi.tolist(), a.tolist(), b.tolist(), d.tolist()):
            if (x, y) in pick:
                neu_i.append(p); neu_j.append(q); neu_l.append(dd); neu_c.append(-2 - len(self.bridges))
                self.bridges.append((p, q, dd))
                schon.add((min(p, q), max(p, q)))
        # je Punkt nur die nächste kurze Querverbindung zur anderen Insel
        if len(kurz_a):
            pa = np.concatenate([kurz_a, kurz_b]); pb = np.concatenate([kurz_b, kurz_a])
            pd = np.concatenate([kurz_d, kurz_d])
            o = np.lexsort((pd, lab[pb], pa))
            pa, pb, pd = pa[o], pb[o], pd[o]
            f = np.ones(len(pa), dtype=bool)
            f[1:] = (pa[1:] != pa[:-1]) | (lab[pb][1:] != lab[pb][:-1])
            for p, q, dd in zip(pa[f].tolist(), pb[f].tolist(), pd[f].tolist()):
                key = (min(p, q), max(p, q))
                if key in schon:
                    continue
                schon.add(key)
                neu_i.append(p); neu_j.append(q); neu_l.append(dd); neu_c.append(-2 - len(self.bridges))
                self.bridges.append((p, q, dd))
        self.ei = np.concatenate([self.ei, neu_i]).astype(np.int64)
        self.ej = np.concatenate([self.ej, neu_j]).astype(np.int64)
        self.el = np.concatenate([self.el, neu_l])
        self.ec = np.concatenate([self.ec, neu_c]).astype(np.int64)

    def drop_bridges(self, which: set[int]) -> None:
        """Brücken entfernen, die nicht genäht werden sollen (zu weit)."""
        if not which:
            return
        keep = ~np.isin(self.ec, [-2 - b for b in which])
        self.ei, self.ej, self.el, self.ec = self.ei[keep], self.ej[keep], self.el[keep], self.ec[keep]

    # -- Gewichte ----------------------------------------------------------
    def build(self) -> None:
        """CSR-Matrix mit Zuordnung Eintrag -> Kante, damit sich die Gewichte
        während des Verlegens ändern lassen (genäht = teurer).
        Alle Matrizen speichern beide Richtungen mit gleichem Gewicht - daher
        dijkstra(directed=True): spart die Transponierung bei jedem Aufruf."""
        r = np.concatenate([self.ei, self.ej]); c = np.concatenate([self.ej, self.ei])
        edge = np.concatenate([np.arange(len(self.ei)), np.arange(len(self.ei))])
        order = np.lexsort((c, r))
        r, c, edge = r[order], c[order], edge[order]
        indptr = np.zeros(self.n + 1, dtype=np.int64)
        np.add.at(indptr, r + 1, 1)
        self.entry_edge = edge
        faktor = np.where(self.ec >= 0, 1.0, np.where(self.ec == -1, TOUCH_PENALTY, BRIDGE_PENALTY))
        self.base = self.el * faktor + 1e-6          # 0-Stiche nicht als "keine Kante"
        self.G = csr_matrix((self.base[edge].copy(), c, np.cumsum(indptr)), shape=(self.n, self.n))
        self.G_static = self.G.copy()
        # Für die Abstandsmatrix (hunderte Suchläufe) eine ausgedünnte Kopie:
        # je Punkt und Nachbarstück nur die nächste Berührung.
        t = self.ec == -1
        if t.any() and THIN_FOR_MATRIX:
            keep_t = self._thin_touches(np.stack([self.ei[t], self.ej[t]], 1))
            ii = np.concatenate([self.ei[~t], keep_t[:, 0]]); jj = np.concatenate([self.ej[~t], keep_t[:, 1]])
            dd = np.hypot(*(self.P[ii] - self.P[jj]).T)
            ww = np.concatenate([self.base[~t], dd[(~t).sum():] * TOUCH_PENALTY + 1e-6])
            self.G_matrix = csr_matrix((np.concatenate([ww, ww]), (np.concatenate([ii, jj]), np.concatenate([jj, ii]))),
                                       shape=(self.n, self.n))
        else:
            self.G_matrix = self.G_static
        cls = self.ec[edge]
        idx = np.argsort(cls, kind="stable")
        werte = cls[idx]
        self._entries: dict[int, np.ndarray] = {}
        for u in np.unique(werte).tolist():
            s0 = np.searchsorted(werte, u, side="left"); s1 = np.searchsorted(werte, u, side="right")
            self._entries[u] = idx[s0:s1]

    def reset(self) -> None:
        self.G.data[:] = self.G_static.data

    def set_sewn(self, cls: int) -> None:
        e = self._entries.get(cls)
        if e is None:
            return
        if cls >= 0 or cls <= -2:
            # Schon genäht: ein weiterer Weg darüber läge obenauf. Eine
            # einmal genähte Brücke ist ab jetzt Faden, kein Stoff mehr.
            self.G.data[e] = self.el[self.entry_edge[e]] * ON_TOP_PENALTY + 1e-6

    def edge_between(self, u: int, v: int) -> int:
        rs, re_ = self.G.indptr[u], self.G.indptr[u + 1]
        hit = np.nonzero(self.G.indices[rs:re_] == v)[0]
        return int(self.entry_edge[rs + hit[0]]) if len(hit) else -1


# --------------------------------------------------------------------------
# Rundreise
# --------------------------------------------------------------------------

def _distances(g: _ThreadGraph, members: list[int], closed: list[bool], melde) -> np.ndarray:
    """Abstände zwischen den Enden der Stücke (2k = Anfang, 2k+1 = Ende) als
    Graphabstände. Bei Schleifen zählt der Abstand zur ganzen Schleife."""
    m = len(members)
    col_nodes = []                  # je Spalte: Knoten, deren Minimum zählt
    for k, ri in enumerate(members):
        if closed[ri]:
            nodes = g.orig_nodes[ri]
            col_nodes += [nodes, nodes]
        else:
            a, b = g.run_ends[ri]
            col_nodes += [np.array([a]), np.array([b])]
    flat = np.concatenate(col_nodes)
    offs = np.cumsum([0] + [len(c) for c in col_nodes])[:-1]

    def reduce(rows: np.ndarray) -> np.ndarray:
        return np.minimum.reduceat(rows[:, flat], offs, axis=1)

    D = np.empty((2 * m, 2 * m))
    einzel = [(2 * k + e, int(col_nodes[2 * k + e][0])) for k, ri in enumerate(members)
              if not closed[ri] for e in (0, 1)]
    for s0 in range(0, len(einzel), 128):
        chunk = einzel[s0:s0 + 128]
        rows = dijkstra(g.G_matrix, directed=True, indices=[n for _, n in chunk])
        R = reduce(rows)
        for (zeile, _n), r in zip(chunk, R):
            D[zeile] = r
        if melde:
            melde(f"Wege zwischen Nahtstücken: {min(len(einzel), s0 + 128)} von {len(einzel)}",
                  min(len(einzel), s0 + 128), len(einzel))
    for k, ri in enumerate(members):
        if closed[ri]:
            row = dijkstra(g.G_matrix, directed=True, indices=g.orig_nodes[ri].tolist(), min_only=True)
            r = reduce(row[None, :])[0]
            D[2 * k] = r; D[2 * k + 1] = r
    return np.minimum(D, D.T)


def _tour(D: np.ndarray, m: int, prec: Optional[np.ndarray], forced: np.ndarray,
          start: Optional[tuple[int, bool]], init: str, seconds: float) -> list[tuple[int, bool]]:
    """Rundreise über m Stücke. (Stück, rückwärts?)

    forced[k]: 0 = frei, 1 = nur vorwärts, 2 = nur rückwärts.
    start: festes erstes Element oder None (frei).
    init: "greedy" (nächster Nachbar) oder "file" (Reihenfolge der Datei).
    """
    deadline = time.time() + seconds
    pinned = start is not None
    D = D.copy()
    fw = np.nonzero(forced == 1)[0]; bw = np.nonzero(forced == 2)[0]
    # vorwärts = am Anfang (2k) betreten, am Ende (2k+1) verlassen
    D[:, 2 * fw + 1] = _BIG; D[2 * fw, :] = _BIG
    D[:, 2 * bw] = _BIG; D[2 * bw + 1, :] = _BIG

    def exits(K, R):
        return np.where(R, 2 * K, 2 * K + 1), np.where(R, 2 * K + 1, 2 * K)

    def cost(K, R):
        A, E = exits(K, R)
        return float(D[A[:-1], E[1:]].sum())

    # -- Startlösung -------------------------------------------------------
    if init in ("file", "file_rev"):
        order = list(range(m)) if init == "file" else list(range(m - 1, -1, -1))
        if start is not None:
            order.remove(start[0]); order.insert(0, start[0])
        K = np.array(order, dtype=np.int64)
        R = forced[K] == 2
        if start is not None:
            R[0] = start[1]
    else:
        indeg = prec.sum(0).astype(np.int64) if prec is not None else np.zeros(m, dtype=np.int64)
        offen = np.ones(m, dtype=bool)
        if start is None:
            frei = np.nonzero(indeg == 0)[0]
            start = (int(frei[0]), bool(forced[frei[0]] == 2))
        tour = [start]; offen[start[0]] = False
        if prec is not None:
            indeg -= prec[start[0]]
        cur = 2 * start[0] if start[1] else 2 * start[0] + 1
        for _ in range(m - 1):
            ks = np.nonzero(offen & (indeg == 0))[0]
            vor, rue = D[cur, 2 * ks], D[cur, 2 * ks + 1]
            iv, ir = int(np.argmin(vor)), int(np.argmin(rue))
            k, rev = (int(ks[iv]), False) if vor[iv] <= rue[ir] else (int(ks[ir]), True)
            tour.append((k, rev)); offen[k] = False
            if prec is not None:
                indeg -= prec[k]
            cur = 2 * k if rev else 2 * k + 1
        K = np.array([t[0] for t in tour], dtype=np.int64)
        R = np.array([t[1] for t in tour], dtype=bool)
    if m <= 2:
        return [(int(k), bool(r)) for k, r in zip(K, R)]

    def jmax_table(K):
        """Größtes j, für das K[i..j] umkehrbar ist, ohne eine Lage zu vertauschen
        und ohne ein fixiertes Stück umzudrehen. (Die Umkehr dreht JEDES Stück im
        Abschnitt um - die Kostenrechnung sieht aber nur die beiden Nahtstellen,
        ein fixiertes Stück in der Mitte fiele ihr nicht auf.)"""
        if prec is None:
            nb = np.full(m, m)
        else:
            Qu = np.triu(prec[np.ix_(K, K)], 1)
            nb = np.where(Qu.any(1), np.argmax(Qu, 1), m)
        nb = np.where(forced[K] != 0, np.arange(m), nb)
        return np.minimum.accumulate(nb[::-1])[::-1] - 1

    lo = 1 if pinned else 0
    for _runde in range(60):
        if time.time() > deadline:
            break
        besser = False
        # 2-opt: K[i..j] umkehren, jede Laufrichtung darin mitdrehen. Nur die
        # beiden Nahtstellen ändern sich (D ist symmetrisch).
        A, E = exits(K, R)
        jm = jmax_table(K)
        for i in range(lo, m - 1):
            hi = min(m - 1, int(jm[i]))
            if hi <= i:
                continue
            j = np.arange(i + 1, hi + 1)
            nach = j + 1
            hat = nach < m
            nc = np.minimum(nach, m - 1)
            if i > 0:
                alt = D[A[i - 1], E[i]] + np.where(hat, D[A[j], E[nc]], 0.0)
                neu = D[A[i - 1], A[j]] + np.where(hat, D[E[i], E[nc]], 0.0)
            else:
                alt = np.where(hat, D[A[j], E[nc]], 0.0)
                neu = np.where(hat, D[E[i], E[nc]], 0.0)
            g = alt - neu
            b = int(np.argmax(g))
            if g[b] > 1e-9:
                jj = int(j[b])
                K[i:jj + 1] = K[i:jj + 1][::-1]
                R[i:jj + 1] = ~R[i:jj + 1][::-1]
                A, E = exits(K, R)
                jm = jmax_table(K)
                besser = True
        # Or-opt: Kette aus 1-3 Stücken woanders einsetzen, beide Richtungen.
        A, E = exits(K, R)
        for seg in (1, 2, 3):
            i = lo
            while i + seg <= m:
                if time.time() > deadline:
                    break
                s0, s1 = i, i + seg - 1
                vor_a = A[s0 - 1] if s0 > 0 else None
                nach_e = E[s1 + 1] if s1 + 1 < m else None
                weg = (D[vor_a, E[s0]] if vor_a is not None else 0.0) + \
                      (D[A[s1], nach_e] if nach_e is not None else 0.0)
                zu = D[vor_a, nach_e] if (vor_a is not None and nach_e is not None) else 0.0
                gewinn = weg - zu
                if gewinn <= 1e-9:
                    i += 1
                    continue
                rest = np.r_[0:s0, s1 + 1:m]            # Positionen ohne die Kette
                n_r = len(rest)
                rA, rE, rK = A[rest], E[rest], K[rest]
                sK = K[s0:s1 + 1]; sR = R[s0:s1 + 1]
                p = np.arange(-1, n_r)                   # einfügen NACH Rest-Position p
                hat_v = p >= 0; hat_n = p + 1 < n_r
                pv = np.maximum(p, 0); pn = np.minimum(p + 1, n_r - 1)
                erlaubt = np.ones(len(p), dtype=bool)
                if lo:                                   # vor das feste erste Element nie
                    erlaubt &= p >= 0
                if prec is not None:
                    vorg = prec[rK][:, sK].any(1)        # muss vor der Kette liegen
                    nachf = prec[sK][:, rK].any(0)       # muss nach der Kette liegen
                    last_pred = int(np.max(np.nonzero(vorg)[0])) if vorg.any() else -1
                    first_succ = int(np.min(np.nonzero(nachf)[0])) if nachf.any() else n_r
                    erlaubt &= (p >= last_pred) & (p + 1 <= first_succ)
                basis = np.where(hat_v & hat_n, D[rA[pv], rE[pn]], 0.0)
                best = None
                for rev in (False, True):
                    if rev and (forced[sK] != 0).any():          # fixierte Stücke nie umdrehen
                        continue
                    if rev and prec is not None and seg > 1 and prec[sK][:, sK].any():
                        continue
                    kK, kR = (sK[::-1], ~sR[::-1]) if rev else (sK, sR)
                    ein = 2 * kK[0] + (1 if kR[0] else 0)
                    aus = 2 * kK[-1] + (0 if kR[-1] else 1)
                    add = np.where(hat_v, D[rA[pv], ein], 0.0) + np.where(hat_n, D[aus, rE[pn]], 0.0) - basis
                    add = np.where(erlaubt, add, np.inf)
                    b = int(np.argmin(add))
                    if best is None or add[b] < best[0]:
                        best = (float(add[b]), int(p[b]), kK, kR)
                if best is not None and best[0] < gewinn - 1e-9:
                    q = best[1] + 1
                    rR = R[rest]
                    K = np.concatenate([rK[:q], best[2], rK[q:]])
                    R = np.concatenate([rR[:q], best[3], rR[q:]])
                    A, E = exits(K, R)
                    besser = True
                i += 1
        if not besser:
            break
    return [(int(k), bool(r)) for k, r in zip(K, R)]


# --------------------------------------------------------------------------
# Verbinder
# --------------------------------------------------------------------------

def _rdp(pts: list[Point], eps: float) -> list[Point]:
    """Douglas-Peucker: Punkte weglassen, solange die Sehne höchstens eps
    neben dem Weg liegt. Ein Verbinder folgt so dem Faden, sticht aber nicht
    jeden 0,4-mm-Punkt einzeln."""
    if len(pts) < 3:
        return list(pts)
    P = np.asarray(pts, dtype=float)
    keep = np.zeros(len(P), dtype=bool)
    keep[0] = keep[-1] = True
    stack = [(0, len(P) - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        seg = P[b] - P[a]
        L = math.hypot(*seg)
        Q = P[a + 1:b] - P[a]
        d = np.hypot(Q[:, 0], Q[:, 1]) if L < 1e-12 else np.abs(seg[0] * Q[:, 1] - seg[1] * Q[:, 0]) / L
        k = int(np.argmax(d))
        if d[k] > eps:
            mid = a + 1 + k
            keep[mid] = True
            stack += [(a, mid), (mid, b)]
    return [(float(x), float(y)) for x, y in P[keep]]


def _rdp_cov(pts: list[Point], eps: float, cov: "_Coverage", t: int) -> list[Point]:
    """Douglas-Peucker, das keine Ecke über blanken Stoff abschneidet: eine
    Sehne wird nur genommen, wenn sie nicht mehr Stoff überquert als der Weg
    selbst. (Ein Rasterweg schmiegt sich oft an den Rand einer bedeckten
    Fläche; die Sehne läge sonst bis 0,25 mm daneben - auf blankem Stoff.)"""
    if len(pts) < 3:
        return list(pts)
    P = np.asarray(pts, dtype=float)
    keep = np.zeros(len(P), dtype=bool)
    keep[0] = keep[-1] = True
    stack = [(0, len(P) - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        seg = P[b] - P[a]
        L = math.hypot(*seg)
        Q = P[a + 1:b] - P[a]
        d = np.hypot(Q[:, 0], Q[:, 1]) if L < 1e-12 else np.abs(seg[0] * Q[:, 1] - seg[1] * Q[:, 0]) / L
        k = int(np.argmax(d))
        teilen = d[k] > eps
        if not teilen:
            l1, k1 = cov.classify([pts[a], pts[b]], t)
            l0, k0 = cov.classify(pts[a:b + 1], t)
            teilen = float(l1[k1 == 2].sum()) > float(l0[k0 == 2].sum()) + 0.2
        if teilen:
            mid = a + 1 + k
            keep[mid] = True
            stack += [(a, mid), (mid, b)]
    return [(float(x), float(y)) for x, y in P[keep]]


def _resample(pts: list[Point], step: float) -> list[Point]:
    """Jede Teilstrecke in gleich lange Stiche von höchstens step zerlegen."""
    if len(pts) < 2:
        return list(pts)
    out = [pts[0]]
    for a, b in zip(pts, pts[1:]):
        d = math.dist(a, b)
        if d < 1e-9:
            continue
        n = max(1, int(math.ceil(d / step)))
        for k in range(1, n + 1):
            t = k / n
            out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
    return out


def _tie(at: Point, towards: Optional[Point]) -> list[Point]:
    """Vernähen: zwei winzige Stiche hin und zurück entlang der Naht."""
    if towards is None or math.dist(at, towards) < 1e-6:
        return []          # keine Richtung bekannt: lieber kein Vernähstich als einer neben der Naht
    d = math.dist(at, towards)
    u = ((towards[0] - at[0]) / d, (towards[1] - at[1]) / d)
    L = min(TIE_MM, d)
    q = (at[0] + u[0] * L, at[1] + u[1] * L)
    return [q, at, q, at]


def _tie_off(blk: list[Stitch]) -> None:
    """Vernähen am Fadenende: winzige Stiche zurück entlang der letzten Naht."""
    pos = [s for s in blk[-60:] if s.cmd in (STITCH, JUMP)]
    ende = _xy(pos[-1])
    vor = next((_xy(s) for s in reversed(pos[:-1]) if math.dist(_xy(s), ende) > 0.2), None)
    for p in _tie(ende, vor):
        blk.append(Stitch(p[0], p[1], STITCH, "tie"))


def _tie_in(blk: list[Stitch], folge: list[Stitch]) -> None:
    """Vernähen am Fadenanfang: winzige Stiche vor und zurück entlang der
    kommenden Naht. blk endet mit dem ersten Stich, folge beginnt damit."""
    anfang = _xy(folge[0])
    nach = next((_xy(s) for s in folge[1:60] if s.cmd in (STITCH, JUMP) and math.dist(_xy(s), anfang) > 0.2),
                None)
    for p in _tie(anfang, nach):
        blk.append(Stitch(p[0], p[1], STITCH, "tie"))


def _split_long(seq: list[Stitch], limit: float, zaehler: list[int]) -> list[Stitch]:
    """Zu lange Originalstiche auf ihrer eigenen Linie teilen.

    Die Teilungspunkte werden je Stich versetzt (goldener Schnitt), damit
    benachbarte Füllreihen ihre Einstiche nicht auf eine Linie legen - sonst
    entstünde eine sichtbare Rille. Kein Teilstück ist länger als limit
    (Tschebyschew - das zählt für die Fahrzeit)."""
    if limit <= 0 or len(seq) < 2:
        return seq
    out = [seq[0]]
    for a, b in zip(seq, seq[1:]):
        reach = _cheb(_xy(a), _xy(b))
        if reach > limit and b.cmd == STITCH:
            n = int(math.ceil(reach / limit))                 # so viele Teilstücke genügen
            zaehler[0] += 1
            spiel = min(0.5, n * limit / reach - 1.0)         # Versatz, den die Grenze zulässt
            if spiel < 0.15:                                    # kaum Spielraum: ein Stück mehr
                n += 1
                spiel = min(0.5, n * limit / reach - 1.0)
            versatz = (((zaehler[0] * 0.6180339887) % 1.0) * 2.0 - 1.0) * spiel
            ts = [(k + versatz) / n for k in range(1, n)]
            for t in ts:
                out.append(Stitch(a.x_mm + (b.x_mm - a.x_mm) * t, a.y_mm + (b.y_mm - a.y_mm) * t,
                                  STITCH, "split"))
                zaehler[1] += 1
        out.append(b)
    return out


# --------------------------------------------------------------------------
# Abdeckungsraster
# --------------------------------------------------------------------------

def _stretches(laengen: np.ndarray, blank: np.ndarray) -> list[float]:
    """Längen der zusammenhängenden Stücke über blankem Stoff."""
    out, cur = [], 0.0
    for L, b in zip(laengen.tolist(), blank.tolist()):
        if b:
            cur += L
        elif cur:
            out.append(cur); cur = 0.0
    if cur:
        out.append(cur)
    return out


class _Coverage:
    """Welche Rasterzelle wird von welchem Nahtstück bedeckt?

    Für eine gegebene Reihenfolge ergibt das je Zelle den frühesten und den
    spätesten Zeitpunkt, zu dem dort genäht wird. Ein Verbinder zur Zeit t ist
    in einer Zelle verdeckt, wenn dort später noch genäht wird, liegt obenauf,
    wenn dort nur früher genäht wurde, und sonst auf blankem Stoff. Schmale
    Lücken zwischen Füllreihen zählen als bedeckt (die Nachbarreihen legen
    sich darüber)."""

    def __init__(self, runs: list[list[Stitch]], spaeter: list[list[Stitch]] = ()):
        """spaeter: Nahtstücke späterer FARBEN. Was sie bedecken, deckt auch
        einen Verbinder dieser Farbe zu (Digitalisier-Praxis: Reisewege unter
        später genähte Objekte legen)."""
        xs = np.array([s.x_mm for r in runs for s in r]); ys = np.array([s.y_mm for r in runs for s in r])
        m = RASTER_MARGIN_MM + 1.0
        self.x0, self.y0 = float(xs.min()) - m, float(ys.min()) - m
        breite, hoehe = float(xs.max()) + m - self.x0, float(ys.max()) + m - self.y0
        # Bei sehr großen Mustern gröber rechnen, damit der Speicher begrenzt bleibt.
        self.cell = max(RASTER_MM, math.sqrt(breite * hoehe / RASTER_MAX_CELLS))
        self.W = int(math.ceil(breite / self.cell)) + 1
        self.H = int(math.ceil(hoehe / self.cell)) + 1
        rr = max(1, int(round(THREAD_R_MM / self.cell)))
        fuss = np.array([(dy, dx) for dy in range(-rr, rr + 1) for dx in range(-rr, rr + 1)
                         if dx * dx + dy * dy <= rr * rr + 0.25])
        self._fuss = fuss
        pix, lab = [], []
        for ri, run in enumerate(runs):
            flat = self._zellen(run)
            if flat is None:
                continue
            pix.append(flat); lab.append(np.full(len(flat), ri))
        self.pix = np.concatenate(pix) if pix else np.zeros(0, dtype=np.int64)
        self.run = np.concatenate(lab) if lab else np.zeros(0, dtype=np.int64)
        self.spaeter = np.zeros(self.H * self.W, dtype=bool)
        for run in spaeter:
            flat = self._zellen(run)
            if flat is not None:
                self.spaeter[flat] = True
        self._nach_zellen()

    def _zellen(self, run: list[Stitch]) -> Optional[np.ndarray]:
        """Rasterzellen, die der Faden eines Nahtstücks bedeckt."""
        P = np.array([_xy(s) for s in run])
        if len(P) < 2:
            return None
        seg = np.diff(P, axis=0)
        L = np.hypot(seg[:, 0], seg[:, 1])
        n = np.maximum(1, np.ceil(L / (self.cell * 0.5)).astype(int))
        t = np.concatenate([np.arange(k) / k for k in n])
        i0 = np.repeat(np.arange(len(seg)), n)
        Q = np.vstack([P[i0] + seg[i0] * t[:, None], P[-1:]])
        cx = ((Q[:, 0] - self.x0) / self.cell).astype(np.int64)
        cy = ((Q[:, 1] - self.y0) / self.cell).astype(np.int64)
        cx = (cx[:, None] + self._fuss[:, 1]).ravel()
        cy = (cy[:, None] + self._fuss[:, 0]).ravel()
        ok = (cx >= 0) & (cx < self.W) & (cy >= 0) & (cy < self.H)
        return np.unique(cy[ok] * self.W + cx[ok])

    def _nach_zellen(self) -> None:
        bedeckt = np.zeros(self.H * self.W, dtype=bool)
        bedeckt[self.pix] = True
        self.bedeckt = bedeckt.reshape(self.H, self.W)
        # Lücken zwischen eng liegenden Reihen schließen; die Zeiten dort
        # übernimmt die nächste bedeckte Zelle.
        k = max(1, int(round(GAP_MM / 2 / self.cell)))
        st = ndimage.generate_binary_structure(2, 1)
        zu = ndimage.binary_closing(self.bedeckt, structure=st, iterations=k)
        self.luecke = zu & ~self.bedeckt
        _d, idx = ndimage.distance_transform_edt(~self.bedeckt, return_indices=True)
        self.naechste = (idx[0] * self.W + idx[1]).ravel()

    def times(self, pos: np.ndarray) -> None:
        """Früheste/späteste Nähzeit je Zelle für die Reihenfolge pos[stück]."""
        n = self.H * self.W
        tf = np.full(n, np.iinfo(np.int64).max, dtype=np.int64)
        tl = np.full(n, -1, dtype=np.int64)
        p = pos[self.run]
        np.minimum.at(tf, self.pix, p)
        np.maximum.at(tl, self.pix, p)
        lu = self.luecke.ravel()
        quelle = self.naechste[lu]
        tf[lu] = tf[quelle]; tl[lu] = tl[quelle]
        tl[self.spaeter] = np.iinfo(np.int64).max        # eine spätere Farbe deckt zu
        self.t_first = tf.reshape(self.H, self.W)
        self.t_last = tl.reshape(self.H, self.W)
        self.verbinder = np.zeros((self.H, self.W), dtype=bool)   # schon genähte Verbinder

    def zelle(self, p: Point) -> tuple[int, int]:
        return (min(self.H - 1, max(0, int((p[1] - self.y0) / self.cell))),
                min(self.W - 1, max(0, int((p[0] - self.x0) / self.cell))))

    def route(self, a: Point, b: Point, t: int):
        """Günstigster Weg von a nach b zur Zeit t im Fenster um beide Punkte.
        Rückgabe: (Kosten, Punktfolge in mm, verdeckt/obenauf/blank in mm)."""
        (ra, ca), (rb, cb) = self.zelle(a), self.zelle(b)
        mg = int(RASTER_MARGIN_MM / self.cell + 0.25 * max(abs(ra - rb), abs(ca - cb)))
        r0, r1 = max(0, min(ra, rb) - mg), min(self.H, max(ra, rb) + mg + 1)
        c0, c1 = max(0, min(ca, cb) - mg), min(self.W, max(ca, cb) + mg + 1)
        tl = self.t_last[r0:r1, c0:c1]; tf = self.t_first[r0:r1, c0:c1]
        verdeckt = tl >= t
        frueher = (tf < t) | self.verbinder[r0:r1, c0:c1]
        klasse = np.where(verdeckt, 0, np.where(frueher, 1, 2))
        kosten = np.array([1.0, ON_TOP_PENALTY, BRIDGE_PENALTY])[klasse]
        mcp = MCP_Geometric(kosten, fully_connected=True)
        cum, _tb = mcp.find_costs([(ra - r0, ca - c0)], [(rb - r0, cb - c0)], find_all_ends=True)
        c = float(cum[rb - r0, cb - c0])
        if not np.isfinite(c):
            return math.inf, [], (0.0, 0.0, 0.0), []
        weg = mcp.traceback((rb - r0, cb - c0))
        zellen = np.array(weg)
        pts = [(self.x0 + (cc + c0 + 0.5) * self.cell, self.y0 + (rr_ + r0 + 0.5) * self.cell)
               for rr_, cc in zellen]
        pts[0] = a; pts[-1] = b
        # Klassen entlang des Wegs (für den Bericht)
        seglen = np.hypot(*np.diff(np.array(pts), axis=0).T) if len(pts) > 1 else np.zeros(0)
        kl = klasse[zellen[1:, 0], zellen[1:, 1]] if len(zellen) > 1 else np.zeros(0, dtype=int)
        anteile = tuple(float(seglen[kl == i].sum()) for i in range(3))
        # Kosten auf die Weglänge in mm umrechnen (MCP rechnet in Zellen)
        return c * self.cell, pts, anteile, _stretches(seglen, kl == 2)

    def classify(self, pts: list[Point], t: int) -> tuple[np.ndarray, np.ndarray]:
        """Klasse (0 verdeckt, 1 obenauf, 2 Stoff) und Länge je Teilstück eines Wegs."""
        if len(pts) < 2:
            return np.zeros(0), np.zeros(0, dtype=int)
        P = np.asarray(pts, dtype=float)
        seg = np.diff(P, axis=0)
        L = np.hypot(seg[:, 0], seg[:, 1])
        n = np.maximum(1, np.ceil(L / self.cell).astype(int))
        i0 = np.repeat(np.arange(len(seg)), n)
        t_ = (np.concatenate([np.arange(k) for k in n]) + 0.5) / np.repeat(n, n)
        Q = P[i0] + seg[i0] * t_[:, None]
        r = np.clip(((Q[:, 1] - self.y0) / self.cell).astype(int), 0, self.H - 1)
        c = np.clip(((Q[:, 0] - self.x0) / self.cell).astype(int), 0, self.W - 1)
        verdeckt = self.t_last[r, c] >= t
        frueher = (self.t_first[r, c] < t) | self.verbinder[r, c]
        kl = np.where(verdeckt, 0, np.where(frueher, 1, 2))
        return (L / n)[i0], kl

    def mark(self, pts: list[Point]) -> None:
        """Genähter Verbinder: dort liegt ab jetzt Faden."""
        for p in pts:
            r, c = self.zelle(p)
            self.verbinder[max(0, r - 1):r + 2, max(0, c - 1):c + 2] = True


# --------------------------------------------------------------------------
# Verlegen einer Rundreise (zeitbewusst)
# --------------------------------------------------------------------------

@dataclass
class _Plan:
    stitches: list[Stitch]
    cost: float
    connector_mm: float = 0.0
    connector_stitches: int = 0
    hidden_mm: float = 0.0
    on_top_mm: float = 0.0
    bare_mm: float = 0.0
    bridges_used: set = field(default_factory=set)
    blank_stuecke: list = field(default_factory=list)   # zusammenhängende Stücke über Stoff (mm)
    end: Point = (0.0, 0.0)


def _realize(g: _ThreadGraph, runs, tour, closed, D_idx, D, step, simplify, time_aware,
             cov: Optional[_Coverage] = None, bridge_limit: Optional[float] = None) -> _Plan:
    """Rundreise in Stiche umsetzen. Jeder Übergang: kürzester Weg im
    Fadengraph mit den Gewichten zum Zeitpunkt des Übergangs."""
    g.reset()
    out: list[Stitch] = []
    plan = _Plan(stitches=out, cost=0.0)
    cur_node = None
    genaeht = np.zeros(len(runs), dtype=bool)
    if cov is not None:
        reihe = np.full(len(runs), -1, dtype=np.int64)
        for i_, (r_, _rv) in enumerate(tour):
            reihe[r_] = i_
        # Stücke anderer Gruppen (durch eine Pause getrennt): wie schon genäht
        reihe[reihe < 0] = -10 ** 9
        cov.times(reihe)

    def idx_in(item):
        k, rev = item
        return 2 * D_idx[k] + (1 if rev else 0)

    def idx_out(item):
        k, rev = item
        return 2 * D_idx[k] + (0 if rev else 1)

    for pos, (ri, rev) in enumerate(tour):
        run = runs[ri]
        kinds: list[Optional[str]]
        if pos == 0:
            seq = list(reversed(run)) if rev else list(run)
            kinds = [None] * len(seq)
            kopf = seq[0]
            out.append(Stitch(kopf.x_mm, kopf.y_mm, JUMP, kopf.kind))
            exit_node = g.run_ends[ri][0] if rev else g.run_ends[ri][1]
        else:
            nxt = tour[pos + 1] if pos + 1 < len(tour) else None
            grenze = (D[idx_out(tour[pos - 1]), idx_in(tour[pos])]
                      + (D[idx_out(tour[pos]), idx_in(nxt)] if nxt else 0.0)) * ON_TOP_PENALTY * 2 + 5.0
            d_prev, pred = dijkstra(g.G, directed=True, indices=cur_node, return_predecessors=True,
                                    limit=grenze)
            if closed[ri]:
                cand = g.orig_nodes[ri][:-1]
                if nxt is not None:
                    nk, nrev = nxt
                    ziel = g.orig_nodes[nk] if closed[nk] else \
                        np.array([g.run_ends[nk][1] if nrev else g.run_ends[nk][0]])
                    d_next = dijkstra(g.G_static, directed=True, indices=ziel.tolist(), min_only=True,
                                      limit=grenze)
                    score = d_prev[cand] + d_next[cand]
                else:
                    score = d_prev[cand].copy()
                if not np.isfinite(score).any():
                    d_prev, pred = dijkstra(g.G, directed=True, indices=cur_node, return_predecessors=True)
                    score = d_prev[cand]
                j = int(np.argmin(score))
                entry = int(cand[j])
                if j == 0:
                    seq = list(run); kinds = [None] * len(seq)
                    exit_node = int(g.orig_nodes[ri][-1])
                else:
                    # Rotieren: ab Punkt j, über das Ende, zurück zum Anfang, bis j.
                    seq = list(run[j:]); kinds = [None] * len(seq)
                    if math.dist(_xy(run[-1]), _xy(run[0])) > 1e-6:
                        # Schleife schließen: der Punkt ist original, nur das
                        # kurze Stück dorthin ist eingefügt.
                        seq.append(run[0]); kinds.append(ENTRY)
                    seq += list(run[1:j + 1]); kinds += [None] * j
                    exit_node = entry
            else:
                seq = list(reversed(run)) if rev else list(run)
                kinds = [None] * len(seq)
                entry = int(g.run_ends[ri][1] if rev else g.run_ends[ri][0])
                exit_node = int(g.run_ends[ri][0] if rev else g.run_ends[ri][1])
                if not np.isfinite(d_prev[entry]):
                    d_prev, pred = dijkstra(g.G, directed=True, indices=cur_node, return_predecessors=True)
            graph_kosten = float(d_prev[entry]) if np.isfinite(d_prev[entry]) else _BIG
            # Weg rekonstruieren und einordnen
            w = [entry]
            while w[-1] != cur_node and pred[w[-1]] >= 0:
                w.append(int(pred[w[-1]]))
            w.reverse()
            # Stücke über blanken Stoff auf dem Fadengraph-Weg. Mit Raster wird
            # wie beim Rasterweg nach Zellen eingeordnet (ein Hüpfer zwischen
            # zwei Füllreihen liegt in der Lücke, nicht auf freiem Stoff).
            if cov is not None:
                g_pts = [tuple(g.P[x]) for x in w]
                g_laengen, g_kl = cov.classify(g_pts, pos)
                g_stuecke = _stretches(g_laengen, g_kl == 2)
            else:
                g_laengen, g_blank = [], []
                for u, v in zip(w, w[1:]):
                    e = g.edge_between(u, v)
                    g_laengen.append(float(g.el[e]) if e >= 0 else math.dist(g.P[u], g.P[v]))
                    g_blank.append(e < 0 or g.ec[e] < 0)
                g_stuecke = _stretches(np.array(g_laengen), np.array(g_blank, dtype=bool))
            raster = None
            if cov is not None:
                rk, rpts, ranteile, r_stuecke = cov.route(tuple(g.P[cur_node]), tuple(g.P[entry]), pos)
                # Der Rasterweg darf keine längere sichtbare Linie über Stoff
                # ziehen, als ohnehin nötig ist (dann lieber der versteckte
                # Umweg über Faden) - und nie über die eingestellte Grenze.
                erlaubt = max([BARE_OK_MM] + g_stuecke)
                if bridge_limit is not None:
                    erlaubt = min(erlaubt, max(bridge_limit, max(g_stuecke, default=0.0)))
                if rk < graph_kosten * 0.98 and max(r_stuecke, default=0.0) <= erlaubt + 1e-6:
                    raster = (rk, rpts, ranteile, r_stuecke)
            if raster is not None:
                plan.cost += raster[0]
                w = []
            else:
                plan.cost += graph_kosten
                plan.blank_stuecke += g_stuecke
                if cov is not None:
                    plan.hidden_mm += float(g_laengen[g_kl == 0].sum())
                    plan.on_top_mm += float(g_laengen[g_kl == 1].sum())
                    plan.bare_mm += float(g_laengen[g_kl == 2].sum())
            for u, v in zip(w, w[1:]):
                e = g.edge_between(u, v)
                L = float(g.el[e]) if e >= 0 else math.dist(g.P[u], g.P[v])
                c = int(g.ec[e]) if e >= 0 else -1
                zaehlen = cov is None
                if c >= 0:
                    if zaehlen:
                        if genaeht[c]:
                            plan.on_top_mm += L
                        else:
                            plan.hidden_mm += L
                elif c == -1:
                    if zaehlen:
                        plan.bare_mm += L
                else:
                    if (-2 - c) in plan.bridges_used:
                        if zaehlen:
                            plan.on_top_mm += L
                    else:
                        if zaehlen:
                            plan.bare_mm += L
                        plan.bridges_used.add(-2 - c)
                        if time_aware:
                            g.set_sewn(c)
            if raster is not None:
                pfad = _rdp_cov(raster[1], RASTER_SIMPLIFY_MM, cov, pos)
                # Bericht am tatsächlich genähten (vereinfachten) Weg messen
                r_l, r_k = cov.classify(pfad, pos)
                plan.hidden_mm += float(r_l[r_k == 0].sum())
                plan.on_top_mm += float(r_l[r_k == 1].sum())
                plan.bare_mm += float(r_l[r_k == 2].sum())
                plan.blank_stuecke += _stretches(r_l, r_k == 2)
                cov.mark(raster[1])
            else:
                weg = [(float(g.P[x][0]), float(g.P[x][1])) for x in w]
                pfad = _rdp(weg, SIMPLIFY_MM) if simplify else weg
                if cov is not None:
                    cov.mark(weg)
            pfad = _resample(pfad, step)
            for p in pfad[1:-1]:
                out.append(Stitch(p[0], p[1], STITCH, "connector"))
            plan.connector_mm += _length(pfad)
            plan.connector_stitches += max(0, len(pfad) - 2)
            kopf = seq[0]
            # Das letzte Stück des Verbinders endet im Kopf des Stücks - damit
            # die Vorschau auch dieses Stück als Verbinder zeichnet, bekommt der (sonst
            # unveränderte) Originalstich die Markierung "entry".
            out.append(Stitch(kopf.x_mm, kopf.y_mm, STITCH,
                              kopf.kind or (ENTRY if math.dist(_xy(out[-1]), _xy(kopf)) > 1e-6 else "")))
        for st, kd in zip(seq[1:], kinds[1:]):
            out.append(Stitch(st.x_mm, st.y_mm, STITCH, kd or st.kind))
        genaeht[ri] = True
        if time_aware:
            g.set_sewn(ri)
        cur_node = exit_node
    plan.end = _xy(out[-1]) if out else (0.0, 0.0)
    return plan


# --------------------------------------------------------------------------
# Hauptfunktion
# --------------------------------------------------------------------------

def route(pattern: Pattern, touch_mm: float = TOUCH_MM,
          connector_step_mm: float = CONNECTOR_STEP_MM,
          progress: Optional[Callable] = None,
          max_move_mm: Optional[float] = None,
          max_bridge_mm: Optional[float] = MAX_BRIDGE_MM,
          keep_layers: bool = True,
          split_long: bool = True,
          time_aware: bool = True,
          plan_backwards: bool = True,
          simplify: bool = True,
          hide_under_later_colours: bool = False) -> tuple[Pattern, RoutingReport]:
    """Ersetzt jeden Sprung durch einen genähten Weg - möglichst über Faden,
    der später noch überdeckt wird.

    max_move_mm: größte Bewegung zwischen zwei Nadelstichen (Musterkoordinaten,
        Tschebyschew). Verbinder bleiben darunter; mit split_long werden auch
        zu lange Originalstiche geteilt. None = unbekannt.
    max_bridge_mm: Brücken über Stoff, die länger sind, werden nicht genäht,
        sondern als Pause (TRIM) mit Vernähstichen ausgeführt. None = immer nähen.
    hide_under_later_colours: Flächen, die eine SPÄTERE Farbe bedeckt, zählen
        für Verbinder als verdeckt. Vorgabe aus: ein dunkler Faden unter einer
        hellen Füllung kann durchscheinen - dann lieber eine Pause.
    """
    t0 = time.time()
    melde = progress or (lambda *_a, **_k: None)
    rep = RoutingReport()
    limit = max_move_mm if (max_move_mm and max_move_mm > 0) else 0.0
    if limit and limit < MIN_LIMIT_MM:
        # Sonst würde jeder Stich in Zehntelmillimeter zerhackt - die Nadel
        # stäche dutzendfach ins selbe Loch.
        raise ValueError(f"Bewegungsgrenze {limit:.2f} mm ist unrealistisch klein "
                         f"(unter {MIN_LIMIT_MM} mm) - Nähgeschwindigkeit prüfen")
    rep.limit_mm = limit
    step = connector_step_mm
    if limit:
        step = min(step, limit * SAFETY)
    out: list[Stitch] = []
    zaehler = [0, 0]                       # geteilte Stiche, eingefügte Einstiche

    rep.jumps_before, rep.trims_removed = _logical_jumps(pattern.stitches)
    alte_ties = _block_ties(pattern.stitches)
    bloecke = _blocks(_strip_inserted(pattern.stitches))
    alle_runs = [_runs(b)[0] for b, _cc in bloecke]
    cur_pos: Optional[Point] = None
    for bi, (block, farbwechsel) in enumerate(bloecke):
        runs, spruenge, _trims = _runs(block)
        rep.runs += len(runs)
        rep.sewn_mm += sum(_length([_xy(s) for s in r]) for r in runs)
        if not runs:
            if farbwechsel is not None:
                out.append(farbwechsel)
            continue
        farbe = f"Farbe {bi + 1}: " if len(bloecke) > 1 else ""

        melde(f"{farbe}Fadengraph wird gebaut ({len(runs)} Nahtstücke)")
        g = _ThreadGraph(runs, touch_mm, DENSIFY_MM)
        lab = g.components()
        insel_von = [int(lab[g.run_ends[r][0]]) for r in range(len(runs))]
        n_inseln = len(set(insel_von))
        rep.islands += n_inseln
        g.add_bridges(lab)
        spaeter = [r for rs in alle_runs[bi + 1:] for r in rs] if hide_under_later_colours else []
        cov = _Coverage(runs, spaeter) if USE_RASTER else None

        def ueber_stoff(p: int, q: int, d: float) -> float:
            """Wie viel einer Brücke liegt wirklich auf blankem Stoff? Was diese
            Farbe (irgendwann) oder eine spätere Farbe bedeckt, zählt nicht."""
            if cov is None:
                return d
            cov.times(np.zeros(len(runs), dtype=np.int64))
            L_, k_ = cov.classify([tuple(g.P[p]), tuple(g.P[q])], 0)
            return float(L_[k_ == 2].sum())
        zu_weit = {b for b, (p_, q_, d) in enumerate(g.bridges)
                   if max_bridge_mm is not None and d > max_bridge_mm
                   and ueber_stoff(p_, q_, d) > max_bridge_mm}
        genaeht = [b for b in range(len(g.bridges)) if b not in zu_weit]
        g.drop_bridges(zu_weit)
        g.build()

        melde(f"{farbe}Lagen werden erkannt")
        fixed = [_self_layered(r) for r in runs]
        rep.fixed_runs += sum(fixed)
        closed = [not fx and len(r) >= 4 and math.dist(_xy(r[0]), _xy(r[-1])) <= CLOSE_MM
                  for r, fx in zip(runs, fixed)]
        prec_all = _precedence(runs) if keep_layers else None
        if prec_all is not None:
            rep.layer_pairs += int(prec_all.sum())

        # Gruppen = was ohne Pause zusammenhängt (Inseln + genähte Brücken)
        grp = g.components(include_bridges=True)
        gruppe_von = [int(grp[g.run_ends[r][0]]) for r in range(len(runs))]
        gruppen: dict[int, list[int]] = {}
        for ri, gi in enumerate(gruppe_von):
            gruppen.setdefault(gi, []).append(ri)
        rep.pauses += len(gruppen) - 1

        offen = dict(gruppen)
        blk: list[Stitch] = []
        while offen:
            # Nächste Gruppe: die, deren nächstgelegener Stückanfang am
            # nächsten liegt (bei der ersten Gruppe: die, mit der die Datei beginnt).
            if cur_pos is None:
                gi = gruppe_von[0]
            else:
                gi = min(offen, key=lambda x: min(
                    min(math.dist(cur_pos, _xy(runs[r][0])), math.dist(cur_pos, _xy(runs[r][-1])))
                    for r in offen[x]))
            members = offen.pop(gi)
            m = len(members)
            D_idx = {ri: k for k, ri in enumerate(members)}
            melde(f"{farbe}Wege werden berechnet ({m} Nahtstücke)")
            D = _distances(g, members, closed, lambda *a: melde(f"{farbe}" + a[0], *a[1:]))
            prec = prec_all[np.ix_(members, members)] if prec_all is not None else None
            if prec is not None and not prec.any():
                prec = None
            forced = np.array([1 if fixed[r] else 0 for r in members], dtype=np.int64)

            # Start: erste Gruppe der ersten Farbe frei (der Rahmen fährt vor
            # dem ersten Stich ohnehin ohne Nadel hin); sonst dort, wo man steht.
            if cur_pos is None:
                start = None
            else:
                frei = np.ones(m, dtype=bool) if prec is None else ~prec.any(0)
                best, bd = None, math.inf
                for k in np.nonzero(frei)[0].tolist():
                    ri = members[k]
                    for rev in ((False,) if fixed[ri] else (False, True)):
                        d = math.dist(cur_pos, _xy(runs[ri][-1] if rev else runs[ri][0]))
                        if d < bd:
                            bd, best = d, (k, rev)
                start = best

            # Kandidaten: frei beginnend (vorwärts gierig / Dateireihenfolge,
            # rückwärts geplant) - und nach einem Farbwechsel oder einer Pause
            # zusätzlich am nächstgelegenen Stück beginnend. Der Weg zum Start
            # ist dort ohnehin ein von Hand gekurbelter Stich ohne sichtbaren
            # Faden (neu eingefädelt bzw. abgeschnitten); er kostet nur einen
            # kleinen Aufschlag je mm.
            kandidaten = []
            rueckwaerts = plan_backwards and m > 1
            budget = TOUR_SECONDS / ((4 if rueckwaerts else 2) + (2 if start is not None else 0))
            for init in ("greedy", "file"):
                kandidaten.append(_tour(D, m, prec, forced, (0, False) if init == "file" else None, init, budget))
                if start is not None:
                    kandidaten.append(_tour(D, m, prec, forced, start, init, budget))
            if rueckwaerts:
                # Rückwärts geplant: dieselbe Aufgabe in umgekehrter Zeit.
                # Präzedenz kehrt sich um, fixierte Stücke laufen rückwärts.
                forced_r = np.where(forced == 1, 2, forced)
                for init in ("greedy", "file_rev"):
                    rt = _tour(D, m, prec.T.copy() if prec is not None else None, forced_r, None,
                               init, budget)
                    kandidaten.append([(k, not r) for k, r in reversed(rt)])
            # Doppelte entfernen; bei großen Mustern nur die besten nach
            # Graphabstand verlegen - der sagt den Sieger gut voraus, das
            # zeitbewusste Verlegen kostet aber je Kandidat Sekunden.
            eindeutig = []
            for t in kandidaten:
                if t not in eindeutig:
                    eindeutig.append(t)

            def _startkosten(erster: Point) -> float:
                return 0.0 if cur_pos is None else START_MM_COST * math.dist(cur_pos, erster)

            def _dcost(t):
                A_ = [2 * k + (0 if r else 1) for k, r in t]
                E_ = [2 * k + (1 if r else 0) for k, r in t]
                k0, r0 = t[0]
                erster = _xy(runs[members[k0]][-1] if r0 else runs[members[k0]][0])
                return float(sum(D[a, e] for a, e in zip(A_[:-1], E_[1:]))) + _startkosten(erster)
            eindeutig.sort(key=_dcost)
            eindeutig = eindeutig[:(len(eindeutig) if m <= REALIZE_ALL_UP_TO else MAX_REALIZE)]

            bester: Optional[_Plan] = None
            for ci, t in enumerate(eindeutig):
                melde(f"{farbe}Reihenfolge {ci + 1} von {len(eindeutig)} wird verlegt", ci, len(eindeutig))
                plan = _realize(g, runs, [(members[k], rev) for k, rev in t], closed, D_idx, D,
                                step, simplify, time_aware, cov, max_bridge_mm)
                plan.cost += _startkosten(_xy(plan.stitches[0]))
                if bester is None or plan.cost < bester.cost:
                    bester = plan

            if blk:
                # Weite Brücke: vernähen, Pause zum Abschneiden, springen, vernähen.
                _tie_off(blk)
                ende = _xy(blk[-1])
                blk.append(Stitch(ende[0], ende[1], TRIM))
                blk.append(bester.stitches[0])
                _tie_in(blk, bester.stitches)
                blk.extend(bester.stitches[1:])
                rep.jumps_after += 1
            else:
                blk.extend(bester.stitches)
            rep.connector_mm += bester.connector_mm
            rep.connector_stitches += bester.connector_stitches
            rep.hidden_mm += bester.hidden_mm
            rep.on_top_mm += bester.on_top_mm
            rep.bare_mm += bester.bare_mm
            cur_pos = bester.end
            for d in bester.blank_stuecke:
                if d >= 1.0:
                    rep.bridges += 1
                    rep.bridge_mm += d
                    rep.bridge_max_mm = max(rep.bridge_max_mm, d)

        # Fadenanfang/-ende verschoben? Dann dort vernähen - die Vernähstiche
        # der Datei liegen jetzt womöglich mitten in der Naht.
        vorher_in, vorher_aus = alte_ties[bi] if bi < len(alte_ties) else (False, False)
        if vorher_in or math.dist(_xy(blk[0]), _xy(runs[0][0])) > 1e-6:
            kopf = blk[0]
            rest = blk[1:]
            blk = [kopf]
            _tie_in(blk, [kopf] + rest)
            blk.extend(rest)
        if vorher_aus or math.dist(_xy(blk[-1]), _xy(runs[-1][-1])) > 1e-6:
            _tie_off(blk)
        out.extend(blk)
        rep.blocks.append({"runs": len(runs), "islands": n_inseln, "jumps_before": spruenge,
                           "bridges": len(genaeht), "pauses": len(gruppen) - 1})
        if farbwechsel is not None:
            out.append(Stitch(cur_pos[0], cur_pos[1], COLOR_CHANGE))

    if split_long and limit:
        melde("Zu lange Stiche werden geteilt")
        out = _split_long(out, limit * SAFETY, zaehler)
        rep.long_split, rep.split_stitches = zaehler

    prev = None
    for s in out:
        if s.cmd in (STITCH, JUMP):
            p = _xy(s)
            if prev is not None and s.cmd == STITCH:
                rep.max_move_mm = max(rep.max_move_mm, _cheb(prev, p))
            prev = p
    rep.seconds = time.time() - t0
    return Pattern(name=pattern.name, stitches=out), rep
