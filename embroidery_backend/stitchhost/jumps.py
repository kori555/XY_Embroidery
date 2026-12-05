"""Erkennt Sprungstellen, die die Maschine mechanisch nicht schafft.

Hintergrund
-----------
Die Naehmaschine laeuft mit KONSTANTER Geschwindigkeit und laesst sich von
hier aus nicht bremsen (siehe feeder.py). Zwischen zwei Nadeleinstichen hat
der Rahmen also ein festes Zeitfenster, um die naechste Position zu
erreichen - schafft er das nicht, sticht die Nadel in den noch fahrenden
Stoff: verbogene Nadel, Fadenriss oder verlorene Schritte.

Das Zeitmodell ist keine Schaetzung, sondern bildet die Firmware exakt ab:
doMove() in embroidery_firmware.ino benutzt MultiStepper, und MultiStepper
faehrt mit KONSTANTER Geschwindigkeit ohne Rampe. Es setzt die Achsgeschwin-
digkeiten so, dass beide gleichzeitig ankommen; die Dauer bestimmt damit die
Achse mit dem laengsten Weg:

    t = max(|dx|, |dy|) / MOVE_SPEED          (Schritte / Schritte pro s)

Das ist die Tschebyschew-Distanz, nicht die euklidische - eine reine
Diagonalbewegung dauert genauso lang wie die entsprechende Einzelachsfahrt.

Als Grenze gilt dieselbe Schwelle, die auch die Firmware live ueberwacht
(dort als Warnung "W FAST"): die Bewegung darf hoechstens die halbe
Nadelperiode dauern, denn nur waehrend die Nadel oben ist, darf sich der
Rahmen bewegen.
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Optional, Sequence

import numpy as np

from .pattern import COLOR_CHANGE, END, JUMP, STITCH, TRIM, Pattern, Stitch

# Muss mit embroidery_firmware.ino uebereinstimmen (const float MOVE_SPEED).
MOVE_SPEED_STEPS_S = 6000.0

# Anteil der Nadelperiode, der fuer die Rahmenfahrt zur Verfuegung steht.
# 0.5 entspricht der Warnschwelle der Firmware ("dur * 2 > needlePeriodMs").
DEFAULT_DUTY = 0.5

# Vorgabe, falls noch nie eine echte Nadelperiode gemessen wurde.
DEFAULT_STITCHES_PER_MIN = 600.0

_NO_MOVE = (COLOR_CHANGE, TRIM, END)


@dataclass
class CriticalJump:
    index: int            # Position in der Stichliste
    from_mm: tuple[float, float]
    to_mm: tuple[float, float]
    distance_mm: float    # Tschebyschew-Distanz (die zaehlt fuer die Dauer)
    needed_ms: float
    available_ms: float

    @property
    def overshoot(self) -> float:
        return self.needed_ms / self.available_ms if self.available_ms else math.inf


def max_move_steps(stitches_per_min: float, duty: float = DEFAULT_DUTY,
                   move_speed: float = MOVE_SPEED_STEPS_S) -> float:
    """Groesste Strecke (in Schritten, je Achse), die zwischen zwei
    Nadeleinstichen sicher gefahren werden kann."""
    if stitches_per_min <= 0:
        return math.inf
    period_s = 60.0 / stitches_per_min
    return move_speed * period_s * duty


def safe_move_steps(stitches_per_min: float, duty: float = DEFAULT_DUTY,
                    move_speed: float = MOVE_SPEED_STEPS_S) -> float:
    """Grenze zum ZERLEGEN von Wegen (Ausbessern, Optimieren): ein ganzer
    Motorschritt Abstand zur echten Grenze. Jeder Punkt wird spaeter fuer sich
    auf ganze Schritte gerundet (transform.fit_pattern) - ein Stueck von genau
    max_move_steps konnte so um einen Schritt darueber landen. Bei krummen
    Grenzen (550/min -> 327,27 Schritte) wurde daraus 328, die Stelle blieb
    kritisch, und erneutes Ausbessern aenderte nichts mehr."""
    grenze = max_move_steps(stitches_per_min, duty, move_speed)
    if math.isinf(grenze):
        return grenze
    return max(1.0, math.floor(grenze + 1e-9) - 1.0)


def max_satin_width_mm(stitches_per_min: float, steps_per_mm: float,
                       duty: float = DEFAULT_DUTY,
                       move_speed: float = MOVE_SPEED_STEPS_S) -> float:
    """Breiteste Satinnaht, die bei dieser Geschwindigkeit noch ausfuehrbar ist.

    Beim Satinstich pendelt die Nadel quer zur Linie - jede Bewegung ist also
    etwa so gross wie die Breite. Damit begrenzt die Naehgeschwindigkeit die
    Breite unmittelbar."""
    return max_move_steps(stitches_per_min, duty, move_speed) / steps_per_mm


def max_spm_for_width(width_mm: float, steps_per_mm: float,
                      duty: float = DEFAULT_DUTY,
                      move_speed: float = MOVE_SPEED_STEPS_S) -> float:
    """Umkehrung: wie schnell darf die Maschine bei dieser Breite hoechstens
    laufen? Zum Vorausplanen, bevor ueberhaupt genaeht wird."""
    if width_mm <= 0:
        return math.inf
    period_s = width_mm * steps_per_mm / move_speed / duty
    return 60.0 / period_s


def analyze(
    steps: Sequence[tuple[int, int, str]],
    steps_per_mm: float,
    stitches_per_min: float,
    duty: float = DEFAULT_DUTY,
    move_speed: float = MOVE_SPEED_STEPS_S,
    start: tuple[int, int] = (0, 0),
) -> list[CriticalJump]:
    """Findet alle Bewegungen, die im verfuegbaren Zeitfenster nicht schaffbar sind.

    start ist bewusst (0,0): jeder Auftrag faehrt zuerst auf das vermessene
    Zentrum (machine.center() in /api/start), der Weg von dort zum ersten
    Stich ist eine echte Bewegung und wird oft uebersehen - sie kann quer
    durch den ganzen Rahmen gehen.
    """
    if stitches_per_min <= 0:
        return []
    period_ms = 60000.0 / stitches_per_min
    available_ms = period_ms * duty
    limit = max_move_steps(stitches_per_min, duty, move_speed)

    out: list[CriticalJump] = []
    cur = start
    for i, (x, y, cmd) in enumerate(steps):
        if cmd in _NO_MOVE:
            continue
        reach = max(abs(x - cur[0]), abs(y - cur[1]))
        if reach > limit:
            out.append(CriticalJump(
                index=i,
                from_mm=(cur[0] / steps_per_mm, cur[1] / steps_per_mm),
                to_mm=(x / steps_per_mm, y / steps_per_mm),
                distance_mm=reach / steps_per_mm,
                needed_ms=reach / move_speed * 1000.0,
                available_ms=available_ms,
            ))
        cur = (x, y)
    return out


# Ab dieser Nahtlaenge gilt ein Stueck nicht mehr als "Pickel" (mm, Vorschau).
PICKEL_MM = 3.0
# Bis hierhin faellt eine ausgebesserte Verbindung optisch nicht auf (mm).
UNAUFFAELLIG_MM = 8.0
# Ab hier zieht Ausbessern einen deutlich sichtbaren Faden (mm).
AUFFAELLIG_MM = 20.0


def diagnose(
    pattern: Pattern,
    steps: Sequence[tuple[int, int, str]],
    critical: Sequence[CriticalJump],
    scale: float,
) -> list[dict]:
    """Erklaert JEDE kritische Stelle einzeln.

    Der Sinn: die Optimierer holen heraus, was automatisch geht - was danach
    uebrig bleibt, liegt zwischen wirklich getrennten Motivteilen und laesst
    sich nicht mehr wegrechnen. Dann muss der Mensch entscheiden, und dafuer
    braucht er den Grund. "Warum ist hier ein Sprung" ist aus der Vorschau
    allein nicht zu beantworten.

    scale rechnet Musterkoordinaten in Vorschau-mm um - nur so sind die
    Laengen mit dem vergleichbar, was am Bildschirm zu sehen ist.
    """
    # Nahtstuecke mit Index in der VOLLEN Liste (c.index zaehlt TRIM und
    # COLOR_CHANGE mit). Frueher wurde in der gefilterten Liste gezaehlt - nach
    # dem ersten Kommando lagen alle Diagnosen um eins daneben.
    # Eine Sprungkette (DST zerlegt weite Spruenge in mehrere Datensaetze)
    # ist EINE Bewegung: ein Nahtstueck beginnt erst am letzten Datensatz der
    # Kette, die Datensaetze davor gehoeren zu keinem Stueck. Frueher wurde
    # jeder Datensatz zu einem "Nahtstueck von 0.0 mm", die Diagnose riet zum
    # Loeschen - und das Loeschen verdoppelte nur die Bewegung.
    runs: list[list[Stitch]] = []
    lauf_von_index: dict[int, int] = {}
    pos = [i for i, s in enumerate(pattern.stitches) if s.cmd not in _NO_MOVE]
    for k, i in enumerate(pos):
        s = pattern.stitches[i]
        if s.cmd == JUMP and k + 1 < len(pos) and pattern.stitches[pos[k + 1]].cmd == JUMP:
            continue   # Zwischen-Datensatz einer Sprungkette
        if not runs or s.cmd == JUMP:
            runs.append([s])
        else:
            runs[-1].append(s)
        lauf_von_index[i] = len(runs) - 1
    laengen = [sum(math.hypot(b.x_mm - a.x_mm, b.y_mm - a.y_mm) for a, b in zip(r, r[1:])) * scale
               for r in runs]

    out: list[dict] = []
    for c in critical:
        p = c.index - 1
        # Kommandos und Zwischen-Datensaetze einer Sprungkette ueberspringen
        while p >= 0 and (pattern.stitches[p].cmd in _NO_MOVE or p not in lauf_von_index):
            p -= 1
        vor = lauf_von_index.get(p)
        nach = lauf_von_index.get(c.index)
        pause = _nach_pause(pattern.stitches, c.index)
        l_vor = laengen[vor] if vor is not None else None
        l_nach = laengen[nach] if nach is not None else None
        # Nur echte Nahtstuecke (mindestens ein Stich) kommen als Ueberrest
        # in Frage - ein einzelner Punkt ist kein Stueck, das man loeschen kann.
        echt = [l for r, l in ((vor, l_vor), (nach, l_nach))
                if r is not None and len(runs[r]) >= 2]
        winzig = min(echt, default=None)

        if pause:
            ursache = (f"Bewusste Pause (Fadenschnitt oder Farbwechsel) vor einem Weg von "
                       f"{c.distance_mm:.1f} mm - er wird nicht genaeht, sondern von Hand gekurbelt.")
            rat, aktion = ("Maschine anhalten (Nadel oben), nach 'Weiter' diesen Stich langsam "
                           "von Hand kurbeln, Faden danach abschneiden."), "slow_down"
        elif winzig is not None and winzig < PICKEL_MM:
            welches = ("davor" if (vor is not None and len(runs[vor]) >= 2 and l_vor < PICKEL_MM)
                       else "danach")
            ursache = (f"Ein winziges Nahtstueck von nur {winzig:.1f} mm ({welches}) - "
                       f"vermutlich ein Ueberrest der Bilderkennung. Es kostet zwei "
                       f"Fahrten und traegt fast nichts zum Motiv bei.")
            rat, aktion = "Dieses Stueck loeschen.", "delete_run"
        elif c.distance_mm <= UNAUFFAELLIG_MM:
            ursache = (f"Die Naht setzt {c.distance_mm:.1f} mm weiter fort - kein echter "
                       f"Sprung durchs Motiv, nur etwas zu weit fuer das Zeitfenster.")
            rat, aktion = ("Ausbessern: die Strecke wird in kleine Stiche zerlegt. "
                           "Bei dieser Weite sieht man das nicht."), "repair_one"
        elif c.distance_mm <= AUFFAELLIG_MM:
            ursache = (f"Uebergang zwischen zwei getrennten Nahtstuecken "
                       f"({l_vor:.0f} mm und {l_nach:.0f} mm lang)."
                       if l_vor and l_nach else "Uebergang zwischen zwei Nahtstuecken.")
            rat, aktion = ("Ausbessern geht, hinterlaesst aber eine schwach sichtbare "
                           "Verbindung. Alternativ hier langsamer naehen."), "repair_one"
        else:
            ursache = (f"Echter Sprung von {c.distance_mm:.1f} mm zwischen getrennten "
                       f"Teilen des Motivs. Die Teile beruehren sich nicht - keine "
                       f"Reihenfolge der Welt kann diesen Weg vermeiden.")
            rat, aktion = (f"Hier auf hoechstens {60000.0 / (c.needed_ms * 2):.0f} Stiche/min "
                           f"heruntergehen. Ausbessern wuerde einen sichtbaren Faden ziehen."), "slow_down"

        out.append({
            "run_before_mm": round(l_vor, 1) if l_vor is not None else None,
            "run_after_mm": round(l_nach, 1) if l_nach is not None else None,
            "cause": ursache,
            "advice": rat,
            "action": aktion,
        })
    return out


def _nach_pause(stitches: list[Stitch], idx: int) -> bool:
    """Ist stitches[idx] Teil der Sprungkette direkt nach einem TRIM? Das ist
    eine bewusste Pause (von Hand kurbeln, Faden abschneiden) - kein Fehler,
    den man zunaehen sollte."""
    if idx >= len(stitches) or stitches[idx].cmd != JUMP:
        return False
    k = idx - 1
    while k >= 0 and stitches[k].cmd == JUMP:
        k -= 1
    # Nach einem Farbwechsel genauso: der Faden ist neu eingefaedelt, der Weg
    # zum ersten Stich der neuen Farbe wird von Hand gekurbelt - ihn zuzunaehen
    # hiesse, eine Linie in der NEUEN Farbe quer ueber das Motiv zu ziehen.
    return k >= 0 and stitches[k].cmd in (TRIM, COLOR_CHANGE)


def _split_runs(stitches: list[Stitch]) -> list[list[Stitch]]:
    """Zerlegt in zusammenhaengende Nahtstuecke. Ein JUMP beginnt ein neues."""
    runs: list[list[Stitch]] = []
    for s in stitches:
        if not runs or s.cmd == JUMP:
            runs.append([s])
        else:
            runs[-1].append(s)
    return runs


# Zuschlag fuer einen Sprung, der die Zeitgrenze reisst. Gross genug, dass
# die Optimierung IMMER lieber eine laengere Gesamtstrecke in Kauf nimmt, als
# eine kritische Stelle stehen zu lassen.
_CRITICAL_PENALTY = 1e6


def _cheb(a: tuple[float, float], b: tuple[float, float]) -> float:
    """Tschebyschew-Distanz - sie bestimmt die Fahrzeit, nicht die Luftlinie."""
    return max(abs(a[0] - b[0]), abs(a[1] - b[1]))


def _ends(runs: list[list[Stitch]], item: tuple[int, bool]) -> tuple[tuple[float, float], tuple[float, float]]:
    """Anfangs- und Endpunkt eines Stuecks in der gewaehlten Laufrichtung."""
    ri, rev = item
    run = runs[ri]
    a, b = run[0], run[-1]
    if rev:
        a, b = b, a
    return (a.x_mm, a.y_mm), (b.x_mm, b.y_mm)


def _hop(d: float, limit: Optional[float]) -> float:
    if limit and d > limit:
        return d + _CRITICAL_PENALTY
    return d


def _tour_cost(runs, tour, start, limit) -> float:
    cost = 0.0
    cur = start
    for item in tour:
        a, b = _ends(runs, item)
        cost += _hop(_cheb(cur, a), limit)
        cur = b
    return cost


def _greedy(runs, start, limit, fest=None, vor=None) -> list[tuple[int, bool]]:
    """fest[ri]: Stueck darf nicht umgedreht werden. vor[ri]: Stuecke, die vor
    ri genaeht sein muessen (Lagen). Das kleinste offene Stueck hat nie einen
    offenen Vorgaenger (Vorgaenger liegen in der Datei immer davor) - es gibt
    also stets einen Kandidaten."""
    remaining = set(range(len(runs)))
    tour: list[tuple[int, bool]] = []
    cur = start
    while remaining:
        best, best_c = None, math.inf
        for ri in remaining:
            if vor is not None and any(a in remaining for a in vor[ri]):
                continue
            for rev in ((False,) if fest is not None and fest[ri] else (False, True)):
                a, _b = _ends(runs, (ri, rev))
                c = _hop(_cheb(cur, a), limit)
                if c < best_c:
                    best_c, best = c, (ri, rev)
        remaining.discard(best[0])
        tour.append(best)
        _a, cur = _ends(runs, best)
    return tour


def _reorder_runs(
    runs: list[list[Stitch]],
    start: tuple[float, float],
    limit_mm: Optional[float] = None,
    rounds: int = 4,
) -> list[list[Stitch]]:
    """Bringt die Nahtstuecke in die Reihenfolge mit den kuerzesten Wegen.

    Drei Stufen, weil jede fuer sich nicht reicht:

    1. **Greedy-Naechster-Nachbar** ab der aktuellen Position, beide
       Laufrichtungen. Schnell und meistens schon nah dran - aber Greedy
       laesst systematisch einzelne Stuecke liegen und muss am Ende quer
       durchs Motiv zurueck. Genau daher kam der eine sehr lange Restsprung.
    2. **2-opt** ueber den Weg: ein Teilstueck der Reihenfolge umdrehen (dabei
       auch die Laufrichtung jedes Stuecks darin). Das repariert die
       Ueberkreuzungen, die Greedy hinterlaesst.
    3. **Or-opt**: ein einzelnes Stueck herausnehmen und woanders einsetzen.
       Fasst genau die Ausreisser ein, die 2-opt nicht erwischt.

    limit_mm ist die Strecke, ab der eine Bewegung fuer die Nadelzeit zu weit
    ist. Sie geht nicht als harte Schranke ein, sondern als hoher Zuschlag:
    dadurch optimiert das Verfahren zuerst die ANZAHL kritischer Stellen und
    erst danach die Gesamtstrecke. Ohne das minimiert es nur die Summe - und
    tauscht gern viele kurze gegen einen sehr weiten Sprung.
    """
    n = len(runs)
    if n <= 1:
        return [list(r) for r in runs]

    # Lagen respektieren, wie "Spruenge entfernen" (routing.py) es tut:
    # Stuecke mit eigener Unterlage (Fuellung/Satin mit Unterlage in einem Zug)
    # werden nie umgedreht - sonst laege die Unterlage OBEN -, und wo sich zwei
    # Stuecke sichtbar kreuzen, bleibt das untere vorne. Frueher drehte
    # "Automatisch ausbessern" solche Stuecke um und tauschte kreuzende Teile.
    from . import routing as _routing   # spaeter Import: routing ist schwer

    fest = [_routing._self_layered(r) for r in runs]
    prec = _routing._precedence(runs)
    vor: Optional[list[list[int]]] = None
    if prec is not None:
        vor = [[int(a) for a in np.nonzero(prec[:, ri])[0]] for ri in range(n)]
        nach = [[int(b) for b in np.nonzero(prec[ri, :])[0]] for ri in range(n)]

    def zwei_opt_erlaubt(teil: list[tuple[int, bool]]) -> bool:
        idx = [ri for ri, _rev in teil]
        if any(fest[ri] for ri in idx):
            return False
        return prec is None or not prec[np.ix_(idx, idx)].any()

    # Ausgangsreihenfolge als Messlatte. Stickdateien aus richtigen
    # Digitalisierprogrammen sind oft schon gut sortiert - dann darf das
    # Umsortieren das Ergebnis auf keinen Fall verschlechtern.
    original = [(i, False) for i in range(n)]
    original_cost = _tour_cost(runs, original, start, limit_mm)

    tour = _greedy(runs, start, limit_mm, fest, vor)

    def anfang(k: int) -> tuple[float, float]:
        return _ends(runs, tour[k])[0]

    def ende(k: int) -> tuple[float, float]:
        return _ends(runs, tour[k])[1]

    def davor(k: int) -> tuple[float, float]:
        return start if k == 0 else ende(k - 1)

    for _ in range(rounds):
        verbessert = False

        # 2-opt: Reihenfolge [i..j] umkehren und dabei jede Laufrichtung
        # mitdrehen. Die Kosten INNERHALB des Stuecks aendern sich dadurch
        # nicht (die Distanz ist symmetrisch) - nur die beiden Nahtstellen.
        # Deshalb genuegt ein Differenzvergleich statt einer Neuberechnung.
        for i in range(n):
            for j in range(i + 1, n):
                p = davor(i)
                alt = _hop(_cheb(p, anfang(i)), limit_mm)
                neu = _hop(_cheb(p, ende(j)), limit_mm)
                if j + 1 < n:
                    alt += _hop(_cheb(ende(j), anfang(j + 1)), limit_mm)
                    neu += _hop(_cheb(anfang(i), anfang(j + 1)), limit_mm)
                if neu < alt - 1e-9 and zwei_opt_erlaubt(tour[i:j + 1]):
                    tour[i:j + 1] = [(ri, not rev) for ri, rev in reversed(tour[i:j + 1])]
                    verbessert = True

        # Or-opt: einzelnes Stueck herausnehmen und woanders (in beiden
        # Richtungen) wieder einsetzen. Hier lohnt die Neuberechnung nicht -
        # sie bleibt auf ueberschaubare Musterzahlen begrenzt.
        if n <= 200:
            for i in range(n):
                rest = tour[:i] + tour[i + 1:]
                ri = tour[i][0]
                aktuell = _tour_cost(runs, tour, start, limit_mm)
                bester, best_c = None, aktuell
                # Nur zwischen dem letzten Vorgaenger und dem ersten
                # Nachfolger (Lagen) einsetzen.
                lo, hi = 0, len(rest)
                if vor is not None:
                    stelle = {r: k for k, (r, _rev) in enumerate(rest)}
                    lo = max([stelle[a] + 1 for a in vor[ri] if a in stelle], default=0)
                    hi = min([stelle[b] for b in nach[ri] if b in stelle], default=len(rest))
                for j in range(lo, hi + 1):
                    for rev in ((False,) if fest[ri] else (False, True)):
                        kandidat = rest[:j] + [(ri, rev)] + rest[j:]
                        c = _tour_cost(runs, kandidat, start, limit_mm)
                        if c < best_c - 1e-9:
                            best_c, bester = c, kandidat
                if bester is not None:
                    tour, verbessert = bester, True
        if not verbessert:
            break

    if _tour_cost(runs, tour, start, limit_mm) > original_cost:
        tour = original

    return [list(reversed(runs[ri])) if rev else list(runs[ri]) for ri, rev in tour]


def reorder_for_short_moves(
    pattern: Pattern,
    protect_before: int = 0,
    start_mm: Optional[tuple[float, float]] = None,
    limit_mm: Optional[float] = None,
) -> Pattern:
    """Ordnet die Nahtstuecke des Musters auf kuerzeste Wege um.

    Farbwechsel bleiben feste Grenzen - innerhalb eines Farbblocks darf
    umsortiert werden, ueber einen Farbwechsel hinweg niemals (sonst waere
    das Muster in der falschen Garnfarbe genaeht).
    """
    if start_mm is None:
        min_x, min_y, max_x, max_y = pattern.bounds_mm
        start_mm = ((min_x + max_x) / 2.0, (min_y + max_y) / 2.0)

    head = pattern.stitches[:protect_before]
    tail = pattern.stitches[protect_before:]
    # Pause MITTEN in einem Nahtstueck: dessen Rest gehoert an genau diese
    # Stelle und in dieser Richtung - sonst fehlte der Stich vom letzten
    # genaehten Punkt zum ersten ungenaehten (er kam in keiner Reihenfolge
    # mehr vor). Erst danach wird umsortiert.
    k = 0
    if head:
        while k < len(tail) and tail[k].cmd == STITCH:
            k += 1
    head = head + tail[:k]
    tail = tail[k:]
    cur = (head[-1].x_mm, head[-1].y_mm) if head else start_mm

    out: list[Stitch] = list(head)
    block: list[Stitch] = []

    def flush(cur_pos):
        nonlocal block
        if not block:
            return cur_pos
        for run in _reorder_runs(_split_runs(block), cur_pos, limit_mm):
            # Anfang eines Stuecks ist ein Sprung - ausser das vorige Stueck
            # endet genau dort. Dann sind die beiden in Wahrheit eine
            # durchgehende Naht, und ein Sprung ueber 0 mm haette sie nur
            # kuenstlich zerschnitten (und die Sprungzaehlung aufgeblaeht).
            anschluss = _cheb(cur_pos, (run[0].x_mm, run[0].y_mm)) <= 1e-6
            out.append(Stitch(run[0].x_mm, run[0].y_mm, STITCH if anschluss and out else JUMP, run[0].kind))
            # Der Rest ist durchgehende Naht. Das explizit zu setzen ist
            # noetig, weil ein umgedrehtes Stueck sonst seine JUMP-Markierung
            # mitnimmt - die sass am urspruenglichen Anfang und laege jetzt
            # mitten in der Naht. Genau daraus entstanden die vielen
            # zusaetzlichen "Spruenge" nach dem Umsortieren.
            out.extend(Stitch(s.x_mm, s.y_mm, STITCH, s.kind) for s in run[1:])
            cur_pos = (run[-1].x_mm, run[-1].y_mm)
        block = []
        return cur_pos

    for s in tail:
        if s.cmd in _NO_MOVE:
            cur = flush(cur)
            out.append(s)
        else:
            block.append(s)
    flush(cur)
    return Pattern(name=pattern.name, stitches=out)


def repair_pattern(
    pattern: Pattern,
    max_move_mm: float,
    protect_before: int = 0,
    start_mm: Optional[tuple[float, float]] = None,
) -> tuple[Pattern, int]:
    """Zerlegt zu weite Bewegungen in mehrere kleine, genaehte Schritte.

    Ergebnis ist eine durchgehende Naht ohne Spruenge: statt einmal weit zu
    springen, naeht die Maschine die Verbindungsstrecke in Teilstuecken ab,
    die jeweils ins Zeitfenster passen. Der Faden liegt danach sichtbar auf
    dieser Strecke - das ist der bewusste Preis dafuer, dass die Bewegung
    ueberhaupt ausfuehrbar wird (ein loser Sprungfaden waere bei konstanter
    Maschinengeschwindigkeit gar nicht erst sauber entstanden).

    max_move_mm ist die Tschebyschew-Grenze IN MUSTERKOORDINATEN; der
    Aufrufer rechnet die Skalierung heraus (siehe server.py).

    protect_before schuetzt bereits gestickte Eintraege: waehrend einer Pause
    darf nur der noch nicht genaehte Teil veraendert werden.

    start_mm ist der Punkt, an dem der Rahmen steht, BEVOR der erste Stich
    kommt - in Musterkoordinaten. Standard ist die Mitte der Bounding-Box,
    denn genau darauf zentriert transform.fit_pattern(), und jeder Auftrag
    faehrt zuerst dorthin (machine.center()). Ein fester Nullpunkt waere
    hier falsch: die Musterkoordinaten haben ihren Ursprung irgendwo.
    """
    if max_move_mm <= 0:
        return pattern, 0

    if start_mm is None:
        min_x, min_y, max_x, max_y = pattern.bounds_mm
        start_mm = ((min_x + max_x) / 2.0, (min_y + max_y) / 2.0)

    out: list[Stitch] = []
    cur = start_mm
    added = 0
    nach_pause = False
    for i, s in enumerate(pattern.stitches):
        if s.cmd in _NO_MOVE:
            out.append(s)
            nach_pause = s.cmd in (TRIM, COLOR_CHANGE)
            continue
        # Ein Sprung direkt nach einer Pause (TRIM) ist gewollt: dort wird
        # angehalten, von Hand gekurbelt und der Faden spaeter abgeschnitten.
        # Ihn zuzunaehen hiesse, genau die Bruecke quer ueber den Stoff zu
        # ziehen, die die Wegfuehrung bewusst vermieden hat.
        pause_sprung = nach_pause and s.cmd == JUMP
        # Die ganze Sprungkette nach dem TRIM gehoert zur Pause (DST zerlegt
        # lange Spruenge in bis zu 12,1 mm lange Datensaetze).
        nach_pause = pause_sprung
        if i >= protect_before and not pause_sprung:
            reach = max(abs(s.x_mm - cur[0]), abs(s.y_mm - cur[1]))
            if reach > max_move_mm:
                n = int(math.ceil(reach / max_move_mm))
                for k in range(1, n):
                    t = k / n
                    out.append(Stitch(
                        cur[0] + (s.x_mm - cur[0]) * t,
                        cur[1] + (s.y_mm - cur[1]) * t,
                        STITCH, "connector",
                    ))
                    added += 1
            # Der Zielpunkt selbst ist jetzt Teil einer durchgehenden Naht.
            out.append(Stitch(s.x_mm, s.y_mm, STITCH, s.kind) if s.cmd == JUMP else s)
        else:
            out.append(s)
        cur = (s.x_mm, s.y_mm)

    return Pattern(name=pattern.name, stitches=out), added
