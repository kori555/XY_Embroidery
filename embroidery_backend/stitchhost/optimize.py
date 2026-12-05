"""Sprungvermeidung: ein Motiv moeglichst in einem Zug naehen.

Warum das ueberhaupt geht
-------------------------
Eine One-Line-Zeichnung ist ein zusammenhaengender Graph. "Alles in einem Zug
zeichnen" heisst mathematisch: einen **Eulerweg** finden - einen Weg, der jede
Kante genau einmal benutzt. Der existiert genau dann, wenn der Graph
zusammenhaengend ist und hoechstens zwei Knoten einen ungeraden Grad haben.

Hat ein Motiv mehr ungerade Knoten (der Normalfall bei verzweigten Linien),
gibt es keinen Eulerweg. Dann bleiben zwei Moeglichkeiten: springen - oder
einzelne Strecken ein zweites Mal naehen. Kommerzielle Digitizer machen
Letzteres, und das ist auch hier die bessere Wahl: ein doppelt genaehter
Strich faellt kaum auf, ein Sprungfaden quer durchs Motiv sehr wohl. Welche
Strecken doppelt genaeht werden, ist das klassische Briefträgerproblem
(Chinese Postman); hier wird es mit einer guenstigen Paarung der ungeraden
Knoten geloest.

Der bisherige Ansatz hat jeden Ast als eigenen Pfad behandelt und die Aeste
nur nach Naehe sortiert - er hat sie nie verbunden. Genau dadurch blieben bei
einer durchgehend zeichenbaren Vorlage vermeidbare Spruenge uebrig.
"""
from __future__ import annotations

import heapq
import math
from collections import defaultdict
from typing import Optional

from .pattern import COLOR_CHANGE, END, JUMP, STITCH, TRIM, Pattern, Stitch

_NO_MOVE = (COLOR_CHANGE, TRIM, END)

# Wie nah zwei Enden liegen muessen, um als derselbe Punkt zu gelten.
# Skelettaeste treffen sich exakt, aber nach dem Abtasten auf Stichlaenge
# bleibt etwas Rest - deshalb eine Toleranz statt exakter Gleichheit.
DEFAULT_SNAP_MM = 0.6

# Obergrenze fuer dieselbe Toleranz. Bei grober Stichlaenge wuchs sie sonst
# mit (2.5 x Median) auf ueber 6 mm - dann werden getrennte Linien
# faelschlich verschmolzen und die Luecke dazwischen als Naht ueberbrueckt.
MAX_SNAP_MM = 3.0

Point = tuple[float, float]


def _dist(a: Point, b: Point) -> float:
    return math.hypot(a[0] - b[0], a[1] - b[1])


def split_runs(stitches: list[Stitch]) -> tuple[list[list[Stitch]], list[Stitch]]:
    """Zerlegt in zusammenhaengende Nahtstuecke. Ein JUMP beginnt ein neues.

    Farbwechsel und aehnliche Kommandos werden getrennt gesammelt - ueber sie
    hinweg darf nicht umsortiert werden.
    """
    runs: list[list[Stitch]] = []
    specials: list[Stitch] = []
    for s in stitches:
        if s.cmd in _NO_MOVE:
            specials.append(s)
            continue
        if not runs or s.cmd == JUMP:
            runs.append([s])
        else:
            runs[-1].append(s)
    return runs, specials


def split_at_junctions(runs: list[list[Point]], snap_mm: float) -> list[list[Point]]:
    """Zerlegt Nahtstuecke dort, wo ein anderes Stueck sie beruehrt.

    Ohne das kennt der Graph nur die ENDEN der Stuecke als Knoten. Bei
    One-Line-Art trifft ein Ast aber meistens mitten auf eine andere Linie
    (T-Verzweigung) - solche Stellen waeren sonst kein Knoten, und der Ast
    bliebe abgehaengt. Hier wird das durchlaufende Stueck an der Beruehrung
    aufgeteilt, damit dort ein echter Knoten entsteht.
    """
    # Enden in ein Raster einsortieren. Ohne das wird jeder Punkt gegen JEDE
    # Endstelle geprueft - bei 557 Nahtstuecken waren das 36,7 Millionen
    # Abstandsberechnungen und damit der mit Abstand teuerste Schritt der
    # ganzen Umwandlung. Mit dem Raster sind nur die neun Nachbarzellen zu
    # pruefen; das Ergebnis ist identisch, weil ausserhalb davon ohnehin
    # kein Punkt innerhalb der Toleranz liegen kann.
    zelle = max(snap_mm, 1e-6)
    raster: dict[tuple[int, int], list[Point]] = defaultdict(list)
    for r in runs:
        if r:
            for e in (r[0], r[-1]):
                raster[(int(e[0] // zelle), int(e[1] // zelle))].append(e)

    def enden_nahebei(p: Point):
        cx, cy = int(p[0] // zelle), int(p[1] // zelle)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                yield from raster.get((cx + dx, cy + dy), ())

    out: list[list[Point]] = []
    for run in runs:
        if len(run) < 3:
            out.append(run)
            continue
        schnitte: set[int] = set()
        for i in range(1, len(run) - 1):
            p = run[i]
            for e in enden_nahebei(p):
                # eigene Enden nicht gegen sich selbst pruefen
                if _dist(p, e) <= snap_mm and _dist(run[0], e) > snap_mm and _dist(run[-1], e) > snap_mm:
                    schnitte.add(i)
                    break
        if not schnitte:
            out.append(run)
            continue
        grenzen = [0] + sorted(schnitte) + [len(run) - 1]
        for a, b in zip(grenzen, grenzen[1:]):
            if b > a:
                out.append(run[a:b + 1])
    return out


class _Graph:
    """Knoten sind zusammenfallende Endpunkte, Kanten sind die Nahtstuecke."""

    def __init__(self, snap_mm: float):
        self.snap = snap_mm
        self.nodes: list[Point] = []
        self.edges: list[tuple[int, int, list[Point]]] = []  # (a, b, Punktfolge)
        self._grid: dict[tuple[int, int], list[int]] = defaultdict(list)
        self._laengen: dict[int, float] = {}

    def edge_length(self, ei: int) -> float:
        """Laenge einer Kante entlang ihrer Punktfolge - einmal gerechnet.

        Die Wegsuche fragt dieselbe Kante millionenfach ab. Ohne diesen
        Zwischenspeicher wurde jedes Mal die komplette Punktfolge neu
        aufsummiert: an einem verzweigten Motiv 278 Millionen
        Distanzberechnungen, praktisch die gesamte Rechenzeit.
        """
        cached = self._laengen.get(ei)
        if cached is None:
            pts = self.edges[ei][2]
            cached = sum(_dist(p, q) for p, q in zip(pts, pts[1:])) or 1e-6
            self._laengen[ei] = cached
        return cached

    def find(self, p: Point) -> Optional[int]:
        """Bestehenden Knoten in Reichweite suchen - ohne einen anzulegen.

        Wichtig fuer Aufrufer, die nur nachschlagen wollen: ein neu angelegter
        Knoten haengt an keiner Kante, jede Wegsuche von dort scheitert
        stillschweigend."""
        cell = (int(p[0] // self.snap), int(p[1] // self.snap))
        best, best_d = None, math.inf
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for i in self._grid.get((cell[0] + dx, cell[1] + dy), ()):
                    d = _dist(self.nodes[i], p)
                    if d <= self.snap and d < best_d:
                        best, best_d = i, d
        return best

    def node_id(self, p: Point) -> int:
        """Bestehenden Knoten in Reichweite finden oder neuen anlegen."""
        found = self.find(p)
        if found is not None:
            return found
        cell = (int(p[0] // self.snap), int(p[1] // self.snap))
        self.nodes.append(p)
        idx = len(self.nodes) - 1
        self._grid[cell].append(idx)
        return idx

    def add(self, pts: list[Point]) -> None:
        if len(pts) < 2:
            return
        self.edges.append((self.node_id(pts[0]), self.node_id(pts[-1]), pts))

    def adjacency(self) -> dict[int, list[int]]:
        adj: dict[int, list[int]] = defaultdict(list)
        for ei, (a, b, _p) in enumerate(self.edges):
            adj[a].append(ei)
            if b != a:
                adj[b].append(ei)
        return adj


def _components(g: _Graph) -> list[list[int]]:
    """Kanten nach Zusammenhangskomponente gruppieren."""
    adj = g.adjacency()
    seen_edge: set[int] = set()
    out: list[list[int]] = []
    for start in range(len(g.edges)):
        if start in seen_edge:
            continue
        stack = [start]
        group: list[int] = []
        seen_edge.add(start)
        while stack:
            ei = stack.pop()
            group.append(ei)
            a, b, _p = g.edges[ei]
            for node in (a, b):
                for nxt in adj[node]:
                    if nxt not in seen_edge:
                        seen_edge.add(nxt)
                        stack.append(nxt)
        out.append(group)
    return out


def _adjazenz(g: _Graph, edges: list[int]) -> dict[int, list[int]]:
    adj: dict[int, list[int]] = defaultdict(list)
    for ei in edges:
        a, b, _p = g.edges[ei]
        adj[a].append(ei)
        if b != a:
            adj[b].append(ei)
    return adj


def _dijkstra(g: _Graph, edges: list[int], src: int,
              adj: Optional[dict[int, list[int]]] = None) -> tuple[dict[int, float], dict[int, tuple[int, int]]]:
    """Kuerzeste Wege von src zu ALLEN Knoten - in einem Lauf.

    Frueher wurde fuer jedes Knotenpaar einzeln gesucht. Bei n ungeraden
    Knoten sind das n^2 Suchlaeufe, obwohl ein einziger Lauf ab src bereits
    alle Ziele liefert. An einem verzweigten Motiv waren das 19.499 Laeufe -
    der Grund, warum One-Line-Art dort Minuten gebraucht hat.
    """
    if adj is None:
        adj = _adjazenz(g, edges)
    erlaubt = set(edges)
    dist: dict[int, float] = {src: 0.0}
    prev: dict[int, tuple[int, int]] = {}
    heap = [(0.0, src)]
    while heap:
        d, node = heapq.heappop(heap)
        if d > dist.get(node, math.inf):
            continue
        for ei in adj.get(node, ()):
            if ei not in erlaubt:
                continue
            a, b, _p = g.edges[ei]
            other = b if a == node else a
            nd = d + g.edge_length(ei)
            if nd < dist.get(other, math.inf):
                dist[other] = nd
                prev[other] = (node, ei)
                heapq.heappush(heap, (nd, other))
    return dist, prev


def _pfad_aus(prev: dict[int, tuple[int, int]], src: int, dst: int) -> list[int]:
    if dst == src:
        return []
    if dst not in prev:
        return []
    path: list[int] = []
    cur = dst
    while cur != src:
        node, ei = prev[cur]
        path.append(ei)
        cur = node
    path.reverse()
    return path


def _shortest_path(g: _Graph, edges: list[int], src: int, dst: int) -> list[int]:
    """Kuerzester Weg (Kantenfolge) zwischen zwei Knoten innerhalb einer
    Komponente - fuer die Strecken, die doppelt genaeht werden."""
    _dist_map, prev = _dijkstra(g, edges, src)
    return _pfad_aus(prev, src, dst)


def _eulerize(g: _Graph, edges: list[int], melde=None) -> list[int]:
    """Kantenliste so ergaenzen, dass ein Eulerweg existiert.

    Knoten mit ungeradem Grad paarweise verbinden und die Strecken dazwischen
    doppeln. Zwei ungerade Knoten duerfen bleiben - das sind Start und Ende
    des Zuges."""
    degree: dict[int, int] = defaultdict(int)
    for ei in edges:
        a, b, _p = g.edges[ei]
        degree[a] += 1
        degree[b] += 1
    odd = [n for n, d in degree.items() if d % 2 == 1]
    if len(odd) <= 2:
        return list(edges)

    adj = _adjazenz(g, edges)
    extra: list[int] = []
    remaining = list(odd)
    gesamt = len(remaining)
    # Zwei ungerade Knoten duerfen uebrig bleiben (Start/Ende).
    while len(remaining) > 2:
        if melde:
            melde(f"Eulerweg: {gesamt - len(remaining)} von {gesamt - 2} Verzweigungen verbunden",
                  gesamt - len(remaining), gesamt - 2)
        a = remaining.pop(0)
        # EIN Lauf ab a liefert die Entfernung zu allen uebrigen ungeraden
        # Knoten; daraus den naechstgelegenen waehlen.
        dist, prev = _dijkstra(g, edges, a, adj)
        best_i, best_len = None, math.inf
        for i, b in enumerate(remaining):
            d = dist.get(b, math.inf)
            if d < best_len:
                best_i, best_len = i, d
        if best_i is None or best_len == math.inf:
            continue
        b = remaining.pop(best_i)
        extra.extend(_pfad_aus(prev, a, b))
    return list(edges) + extra


def _hierholzer(g: _Graph, edges: list[int]) -> tuple[list[int], Optional[int]]:
    """Eulerweg als (Kantenfolge, Startknoten). edges darf Kanten mehrfach
    enthalten - jede Kopie wird einmal benutzt.

    Der Startknoten MUSS mitgeliefert werden: bei der ersten Kante (a, b) ist
    sonst nicht entscheidbar, ob sie vorwaerts oder rueckwaerts durchlaufen
    wird. Raet man falsch, steht der Weg anschliessend am falschen Ende und
    jede weitere Kante wird verkehrt herum angehaengt - genau daraus
    entstanden quer durchs Motiv genaehte Verbindungen."""
    if not edges:
        return [], None
    incident: dict[int, list[int]] = defaultdict(list)
    for slot, ei in enumerate(edges):
        a, b, _p = g.edges[ei]
        incident[a].append(slot)
        if b != a:
            incident[b].append(slot)

    degree: dict[int, int] = defaultdict(int)
    for ei in edges:
        a, b, _p = g.edges[ei]
        degree[a] += 1
        degree[b] += 1
    odd = [n for n, d in degree.items() if d % 2 == 1]
    start = odd[0] if odd else g.edges[edges[0]][0]

    used = [False] * len(edges)
    node_stack = [start]
    edge_stack: list[int] = []
    circuit: list[int] = []
    while node_stack:
        node = node_stack[-1]
        slot = None
        while incident[node]:
            cand = incident[node][-1]
            if used[cand]:
                incident[node].pop()
                continue
            slot = cand
            break
        if slot is None:
            node_stack.pop()
            if edge_stack:
                circuit.append(edge_stack.pop())
            continue
        used[slot] = True
        a, b, _p = g.edges[edges[slot]]
        node_stack.append(b if a == node else a)
        edge_stack.append(slot)
    circuit.reverse()
    return [edges[s] for s in circuit], start


def _walk(g: _Graph, edge_seq: list[int], start_node: Optional[int]) -> list[list[Point]]:
    """Kantenfolge in Punktfolgen aufloesen.

    Rueckgabe ist eine LISTE von Zuegen: reisst der Weg auf (weil zwei Knoten
    zwar innerhalb der Toleranz verschmolzen wurden, ihre echten Punkte aber
    auseinanderliegen), wird dort getrennt statt die Luecke als Naht quer
    durchs Motiv zu ziehen. Der Aufrufer behandelt so eine Trennstelle als
    ganz normalen Sprung.
    """
    zuege: list[list[Point]] = []
    pts: list[Point] = []
    cur = start_node
    for ei in edge_seq:
        a, b, epts = g.edges[ei]
        if cur is None:
            cur = a
        if a == b:
            seq = list(epts)          # Schleife: Richtung ist egal
        elif cur == a:
            seq = list(epts)
            cur = b
        elif cur == b:
            seq = list(epts)[::-1]
            cur = a
        else:
            # Sollte nach dem Hierholzer-Fix nicht mehr vorkommen; falls doch,
            # nach Naehe entscheiden statt blind vorwaerts zu haengen.
            if pts and _dist(pts[-1], epts[-1]) < _dist(pts[-1], epts[0]):
                seq = list(epts)[::-1]
                cur = a
            else:
                seq = list(epts)
                cur = b
        if pts:
            luecke = _dist(pts[-1], seq[0])
            if luecke <= 1e-9:
                seq = seq[1:]
            elif luecke > g.snap:
                zuege.append(pts)     # echter Bruch -> neuer Zug
                pts = []
        pts.extend(seq)
    if pts:
        zuege.append(pts)
    return zuege


def _pattern_center(zuege: list[list[Point]]) -> Point:
    xs = [p[0] for z in zuege for p in z]
    ys = [p[1] for z in zuege for p in z]
    if not xs:
        return (0.0, 0.0)
    return ((min(xs) + max(xs)) / 2.0, (min(ys) + max(ys)) / 2.0)


def _order_strokes(zuege: list[list[Point]], start: Point) -> list[list[Point]]:
    """Getrennte Zuege auf kurze Wege sortieren, beide Laufrichtungen pruefen.

    Startpunkt ist die Motivmitte - dorthin faehrt der Rahmen vor dem ersten
    Stich (siehe _goto_first_position in server.py)."""
    rest = list(range(len(zuege)))
    out: list[list[Point]] = []
    cur = start
    while rest:
        best_i, best_rev, best_d = rest[0], False, math.inf
        for i in rest:
            for rev, pt in ((False, zuege[i][0]), (True, zuege[i][-1])):
                d = _dist(cur, pt)
                if d < best_d:
                    best_d, best_i, best_rev = d, i, rev
        rest.remove(best_i)
        z = zuege[best_i][::-1] if best_rev else zuege[best_i]
        out.append(z)
        cur = z[-1]
    return out


def suggest_snap(pattern: Pattern, factor: float = 2.5,
                 max_mm: Optional[float] = None) -> float:
    """Sinnvolle Toleranz aus der tatsaechlichen Stichlaenge ableiten.

    Beim Skelettieren bleiben an Verzweigungen Luecken von einigen Pixeln -
    die sind ein Artefakt, keine echte Trennung. Ein Vielfaches der
    Stichlaenge trifft das gut: kleiner waeren echte Verbindungen nicht
    erkannt, viel groesser wuerden getrennte Motivteile faelschlich
    zusammengezogen.
    """
    d = []
    prev = None
    for s in pattern.stitches:
        if s.cmd == STITCH and prev is not None:
            d.append(_dist((s.x_mm, s.y_mm), prev))
        prev = (s.x_mm, s.y_mm) if s.cmd not in _NO_MOVE else prev
    if not d:
        return DEFAULT_SNAP_MM
    d.sort()
    median = d[len(d) // 2]
    snap = max(DEFAULT_SNAP_MM, median * factor)
    # Nach oben begrenzen: eine grosse Toleranz zieht Punkte zusammen, die gar
    # nicht zusammengehoeren, und hinterlaesst dazwischen eine Luecke von bis
    # zu snap_mm - bei grober Stichlaenge wurde daraus eine kritische Stelle.
    if max_mm and max_mm > 0:
        snap = min(snap, max_mm)
    return min(snap, MAX_SNAP_MM)


def _limit_steps(pts: list[Point], max_step: Optional[float]) -> list[Point]:
    """Zerlegt zu weite Teilstrecken in mehrere kleine.

    Beim Verschmelzen naheliegender Knoten bleibt zwischen den echten Punkten
    ein Rest von bis zu snap_mm. Als einzelner Stich waere der unter Umstaenden
    zu weit fuer das Zeitfenster der Nadel - hier wird er deshalb in
    ausfuehrbare Schritte unterteilt."""
    if not max_step or max_step <= 0 or len(pts) < 2:
        return pts
    out = [pts[0]]
    for a, b in zip(pts, pts[1:]):
        reach = max(abs(b[0] - a[0]), abs(b[1] - a[1]))
        if reach > max_step:
            n = int(math.ceil(reach / max_step))
            for k in range(1, n):
                t = k / n
                out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
        out.append(b)
    return out


def single_stroke(
    pattern: Pattern,
    snap_mm: Optional[float] = None,
    protect_before: int = 0,
    max_move_mm: Optional[float] = None,
    progress=None,
) -> tuple[Pattern, dict]:
    """Naeht jeden zusammenhaengenden Teil in einem Zug.

    Rueckgabe: (neues Muster, Kennzahlen). Zwischen getrennten Teilen bleibt
    ein Sprung - die sind schliesslich wirklich nicht verbunden.

    max_move_mm ist die groesste Bewegung, die die Maschine zwischen zwei
    Nadeleinstichen schafft (in Musterkoordinaten). Ist sie bekannt, wird die
    Verschmelzungstoleranz darauf begrenzt und jede verbleibende Luecke in
    ausfuehrbare Schritte zerlegt - der Eulerweg kann dann per Konstruktion
    keine neue kritische Stelle erzeugen.
    """
    if snap_mm is None:
        snap_mm = suggest_snap(pattern, max_mm=max_move_mm)
    elif max_move_mm and max_move_mm > 0:
        snap_mm = min(snap_mm, max_move_mm)
    head = pattern.stitches[:protect_before]
    tail = pattern.stitches[protect_before:]
    runs, _specials = split_runs(tail)
    if not runs:
        return pattern, {"runs_before": 0, "runs_after": 0, "doubled": 0, "snap_mm": snap_mm}

    punkte = [[(s.x_mm, s.y_mm) for s in r] for r in runs]
    if progress:
        progress(f"Verzweigungen werden gesucht ({len(punkte)} Nahtstuecke)")
    punkte = split_at_junctions(punkte, snap_mm)

    g = _Graph(snap_mm)
    for run in punkte:
        g.add(run)

    zuege: list[list[Point]] = []
    doubled = 0
    komponenten = _components(g)
    for nr, comp in enumerate(komponenten, start=1):
        if progress and len(komponenten) > 1:
            progress(f"Teil {nr} von {len(komponenten)} wird in einen Zug gebracht",
                     nr - 1, len(komponenten))
        eulerized = _eulerize(g, comp, progress)
        doubled += len(eulerized) - len(comp)
        seq, start_node = _hierholzer(g, eulerized)
        if not seq:
            seq, start_node = comp, None
        for pts in _walk(g, seq, start_node):
            if len(pts) >= 2:
                zuege.append(_limit_steps(pts, max_move_mm))
    teile = len(zuege)

    # Die verbliebenen (wirklich getrennten) Teile noch auf kurze Wege
    # sortieren - sonst wird zwar in einem Zug genaeht, aber die Reihenfolge
    # der Teile bleibt zufaellig und die Restspruenge werden unnoetig lang.
    zuege = _order_strokes(zuege, _pattern_center(zuege))

    out: list[Stitch] = list(head)
    for pts in zuege:
        out.append(Stitch(pts[0][0], pts[0][1], JUMP))
        out.extend(Stitch(x, y, STITCH) for x, y in pts[1:])

    return Pattern(name=pattern.name, stitches=out), {
        "runs_before": len(runs),
        "runs_after": teile,
        "doubled": doubled,
        "snap_mm": round(snap_mm, 2),
    }


def connect_along_lines(
    pattern: Pattern,
    snap_mm: float = DEFAULT_SNAP_MM,
    max_detour_mm: float = 120.0,
    protect_before: int = 0,
) -> tuple[Pattern, dict]:
    """Faehrt zwischen Nahtstuecken ENTLANG schon genaehter Linien zurueck,
    statt quer darueber zu springen.

    Das ist der zweite Baustein: der Eulerweg beseitigt Spruenge innerhalb
    eines zusammenhaengenden Teils, hier geht es um die Uebergaenge dorthin.
    Lohnt sich nur, solange der Umweg nicht unverhaeltnismaessig lang wird -
    sonst ist ein kurzer Sprung das kleinere Uebel.
    """
    head = pattern.stitches[:protect_before]
    tail = pattern.stitches[protect_before:]
    runs, _specials = split_runs(tail)
    if len(runs) < 2:
        return pattern, {"bridged": 0, "jumps_left": max(0, len(runs) - 1)}

    g = _Graph(snap_mm)
    for run in runs:
        g.add([(s.x_mm, s.y_mm) for s in run])
    # Kanten und Nahtstuecke sind NICHT deckungsgleich: _Graph.add ueberspringt
    # Stuecke mit weniger als zwei Punkten. Ohne diese Zuordnung verschieben
    # sich alle Indizes und es wurde in der falschen Komponente gesucht.
    comp_of_edge: dict[int, int] = {}
    for ci, comp in enumerate(_components(g)):
        for ei in comp:
            comp_of_edge[ei] = ci
    edges_of_comp: dict[int, list[int]] = defaultdict(list)
    comp_of_node: dict[int, int] = {}
    for ei, ci in comp_of_edge.items():
        edges_of_comp[ci].append(ei)
        a, b, _p = g.edges[ei]
        comp_of_node[a] = ci
        comp_of_node[b] = ci

    out: list[Stitch] = list(head)
    bridged = 0
    jumps_left = 0
    for i, run in enumerate(runs):
        if i == 0:
            out.append(Stitch(run[0].x_mm, run[0].y_mm, JUMP))
            out.extend(run[1:])
            continue
        prev_end = (out[-1].x_mm, out[-1].y_mm)
        start = (run[0].x_mm, run[0].y_mm)
        direct = _dist(prev_end, start)

        bridge: list[Point] = []
        if direct > snap_mm:
            # Nur NACHSCHLAGEN - node_id() haette hier einen freischwebenden
            # Knoten angelegt und jede Wegsuche waere leer zurueckgekommen.
            a = g.find(prev_end)
            b = g.find(start)
            if a is not None and b is not None:
                ci_a = comp_of_node.get(a)
                ci_b = comp_of_node.get(b)
                if ci_a is not None and ci_a == ci_b:
                    path = _shortest_path(g, edges_of_comp[ci_a], a, b)
                    if path:
                        teile = _walk(g, path, a)
                        pts = teile[0] if len(teile) == 1 else []
                        length = sum(_dist(p, q) for p, q in zip(pts, pts[1:]))
                        # Nur lohnend, wenn der Umweg begrenzt ist UND der
                        # Faden dabei wirklich auf schon genaehten Linien
                        # bleibt - sonst ist der kurze Sprung das kleinere Uebel.
                        if pts and length <= max_detour_mm:
                            bridge = _limit_steps(pts, snap_mm)

        if bridge:
            bridged += 1
            out.extend(Stitch(x, y, STITCH) for x, y in bridge[1:])
            out.extend(run[1:] if _dist(bridge[-1], start) <= snap_mm else run)
        else:
            if direct > snap_mm:
                jumps_left += 1
            out.append(Stitch(run[0].x_mm, run[0].y_mm, JUMP))
            out.extend(run[1:])

    return Pattern(name=pattern.name, stitches=out), {
        "bridged": bridged,
        "jumps_left": jumps_left,
    }


def split_runs_by_region(
    runs: list[list[Stitch]],
    inside,
    to_test,
) -> list[tuple[list[Stitch], bool]]:
    """Teilt Nahtstuecke an der Grenze eines markierten Bereichs auf.

    Ergebnis ist eine Folge von (Teilstueck, liegt_im_Bereich). So laesst sich
    genau der markierte Teil anders behandeln, waehrend der Rest unveraendert
    an seiner Stelle bleibt - wichtig, weil sonst die Reihenfolge und damit
    die Sprungwege durcheinandergeraten wuerden.

    to_test bildet einen Stich auf die Koordinaten ab, in denen der Bereich
    aufgezogen wurde (Vorschau-mm).
    """
    out: list[tuple[list[Stitch], bool]] = []
    for run in runs:
        cur: list[Stitch] = []
        cur_in: Optional[bool] = None
        for s in run:
            x, y = to_test(s)
            drin = bool(inside(x, y))
            if cur_in is None:
                cur_in = drin
            if drin != cur_in:
                if cur:
                    out.append((cur, cur_in))
                # Uebergangspunkt in beide Teile aufnehmen, damit keine
                # Luecke zwischen ihnen entsteht.
                cur = [cur[-1]] if cur else []
                cur_in = drin
            cur.append(s)
        if cur:
            out.append((cur, bool(cur_in)))
    return out


def scanline_fill(
    inside,
    bbox: tuple[float, float, float, float],
    density_mm: float,
    stitch_mm: float,
) -> list[list[Point]]:
    """Fuellt einen beliebigen markierten Bereich zeilenweise.

    Arbeitet nur ueber den Punkt-drin-Test, deshalb funktioniert es
    gleichermassen fuer Rechteck, Kreis und frei gezogenen Bereich. Die
    Zeilen werden abwechselnd vor- und rueckwaerts genaeht (Pendelnaht), so
    entsteht zwischen ihnen kein Sprung.
    """
    min_x, min_y, max_x, max_y = bbox
    row_step = max(0.1, density_mm)
    probe = max(0.05, min(stitch_mm / 2.0, row_step))

    bahnen: list[list[Point]] = []
    y = min_y
    zeile = 0
    while y <= max_y:
        # Innen-Intervalle dieser Zeile abtasten
        spans: list[tuple[float, float]] = []
        start: Optional[float] = None
        x = min_x
        while x <= max_x:
            if inside(x, y):
                if start is None:
                    start = x
            elif start is not None:
                spans.append((start, x - probe))
                start = None
            x += probe
        if start is not None:
            spans.append((start, max_x))

        for a, b in spans:
            if b - a < probe:
                continue
            pts = _resample_points([(a, y), (b, y)], stitch_mm)
            bahnen.append(pts[::-1] if zeile % 2 else pts)
        y += row_step
        zeile += 1
    return bahnen


# Eingefuegte Stiche, die das Neu-Abtasten unveraendert lassen muss: der Weg
# DORTHIN ist kein Originalstich (Verbinder, Vernaehstich, Einmuendung eines
# Verbinders). "split" liegt auf dem Originalstich und darf neu verteilt werden.
_UNVERAENDERT = ("connector", "tie", "entry")


def resample(pattern: Pattern, stitch_mm: float, protect_before: int = 0) -> tuple[Pattern, dict]:
    """Setzt die Stichabstaende auf einen sinnvollen Wert neu.

    Wird ein grosses Muster in einen kleinen Rahmen skaliert, schrumpfen die
    Stichabstaende mit - bei 0.2 mm reisst der Faden und die Nadel perforiert
    den Stoff. Hier wird die Linienfuehrung beibehalten und nur neu
    abgetastet.

    Die Stichliste wird der Reihe nach durchlaufen: Farbwechsel, TRIM und END
    bleiben an ihrer Stelle (frueher fielen sie weg - keine Farbwechselpause,
    eine weite Bruecke ohne TRIM-Pause), Spruenge bleiben Spruenge, und
    Vernaehstiche/Verbinder bleiben unveraendert mit ihrer Markierung. Vorher
    wurden die Vernaehstiche vor einer TRIM-Pause einfach "weggeglaettet" und
    Verbinder zu Originalnaht, die "Spruenge entfernen" nicht mehr erkannte.
    """
    if stitch_mm <= 0:
        return pattern, {"before": pattern.stitch_count, "after": pattern.stitch_count}
    head = pattern.stitches[:protect_before]
    tail = pattern.stitches[protect_before:]

    out: list[Stitch] = list(head)
    offen: list[Point] = []    # Anfangspunkt + noch nicht ausgegebene Originalpunkte

    def abschliessen() -> None:
        if len(offen) >= 2:
            red = _resample_points(offen, stitch_mm)
            out.extend(Stitch(x, y, STITCH) for x, y in red[1:])
        del offen[:]

    for s in tail:
        if s.cmd in _NO_MOVE:
            abschliessen()
            out.append(s)
            continue
        # Erster Punkt eines Blocks (nach Schutzbereich oder Befehl), jeder
        # Sprung und jeder eingefuegte Stich: unveraendert uebernehmen und
        # als neuen Anfang merken.
        if not offen or s.cmd == JUMP or s.kind in _UNVERAENDERT:
            abschliessen()
            out.append(s)
            offen.append((s.x_mm, s.y_mm))
            continue
        offen.append((s.x_mm, s.y_mm))
    abschliessen()

    new = Pattern(name=pattern.name, stitches=out)
    return new, {"before": pattern.stitch_count, "after": new.stitch_count}


def _resample_points(points: list[Point], spacing: float) -> list[Point]:
    if len(points) < 2:
        return list(points)
    out = [points[0]]
    acc = 0.0
    for a, b in zip(points, points[1:]):
        seg = _dist(a, b)
        if seg == 0:
            continue
        pos = 0.0
        while acc + (seg - pos) >= spacing:
            pos += spacing - acc
            t = pos / seg
            out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
            acc = 0.0
        acc += seg - pos
    if out[-1] != points[-1]:
        out.append(points[-1])
    return out
