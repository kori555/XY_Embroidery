"""Ein Muster auf den Rahmen abbilden - OHNE es zu verändern.

Grundregel seit dem Umbau (siehe docs/umbau-vorschau-und-spruenge.md):
**hier wird nie skaliert.** Früher hat diese Funktion Muster auf eine
Zielgröße gebracht und bei Bedarf still verkleinert. Bei einer fertig
digitalisierten Stickdatei zerstört das genau das, worauf es ankommt:
Satinbreiten, Fülldichten und Unterlagen sind für eine einzige Größe
gerechnet. Zusätzlich hat das Breitenfeld der Oberfläche auf 0,1 cm gerundet
und so selbst ohne Zutun eine Skalierung ausgelöst (132,7 mm -> "13,3" ->
Faktor 1,00226).

Was bleibt, ist eine starre Verschiebung - der Anker (Mitte der Bezugsfläche)
wird zur Rahmenmitte - und auf Wunsch Drehen in 90°-Schritten und Spiegeln.
Nichts davon verändert einen Abstand zwischen zwei Stichen oder ihre
Reihenfolge. Eine 90°-Drehung vertauscht nur |dx| und |dy| jeder Bewegung -
die Tschebyschew-Länge, nach der Sprungprüfung und Stichgrenzen rechnen,
bleibt also für jeden Stich exakt gleich, und auf ganzen Schritten ist die
Drehung verlustfrei.

Reihenfolge: erst drehen (um den Anker), dann spiegeln. So spiegeln
"Spiegel X/Y" immer entlang der Rahmenachsen, egal wie das Motiv gedreht ist.
`rotation` zählt gegen den Uhrzeigersinn in Maschinenkoordinaten - weil die
Vorschau X gespiegelt zeigt (so, wie es auf dem Stoff landet), ist das in der
Vorschau und auf dem Stoff IM Uhrzeigersinn.

Exaktheit: DST speichert in 0,1 mm, bei 80 Schritten/mm sind das genau 8
Schritte. Der Anker wird EINMAL auf ganze Schritte gerundet und dann
abgezogen. Dadurch bleibt jede Relativbewegung der Datei bitgenau erhalten -
auch wenn die Box-Mitte auf einen halben Schritt fällt. (Würde man stattdessen
jeden Punkt einzeln mit `round((x - cx) * spm)` umrechnen, könnten zwei
benachbarte Stiche unterschiedlich gerundet werden.)

limit_x_steps/limit_y_steps kommen aus der "HOMED"-Antwort der Firmware: die
halbe gemessene Strecke zwischen den Endsensoren je Achse, abzüglich
Sicherheitsrand.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Optional

from . import config
from .pattern import COLOR_CHANGE, END, TRIM, Pattern

_OHNE_POSITION = (COLOR_CHANGE, TRIM, END)


@dataclass
class FitResult:
    steps: list[tuple[int, int, str]]  # (x, y, cmd) in Schritten, Rahmenmitte = 0,0
    scale: float                       # immer 1.0 - bleibt für alte Aufrufer bestehen
    width_mm: float
    height_mm: float
    hoop_clamped: bool                 # immer False - es wird nie verkleinert
    overflow_x_mm: float = 0.0         # Überstand über den Verfahrweg, 0 = passt
    overflow_y_mm: float = 0.0
    corner_overflow: bool = False      # ragt in eine abgerundete Rahmenecke
    original: bool = True              # immer True: das Muster wird nie verändert
    anchor_steps: tuple[int, int] = (0, 0)


def anchor_of(bounds_mm: tuple[float, float, float, float], steps_per_mm: float) -> tuple[int, int]:
    """Anker in ganzen Schritten: die Mitte der Bezugsfläche."""
    min_x, min_y, max_x, max_y = bounds_mm
    return (round((min_x + max_x) / 2.0 * steps_per_mm),
            round((min_y + max_y) / 2.0 * steps_per_mm))


def normalize_rotation(value) -> int:
    """Drehwinkel auf 0/90/180/270 bringen. Alles andere (auch Unsinn) = 0 -
    eine schiefe Drehung würde Stiche zwischen die Schritte legen."""
    try:
        v = float(value)
    except (TypeError, ValueError):
        return 0
    if v != v or v in (float("inf"), float("-inf")):
        return 0
    r = int(round(v / 90.0)) * 90 % 360
    return r if abs(v - round(v / 90.0) * 90) < 1e-6 else 0


def _drehen(x, y, rotation: int):
    """Um den Ursprung drehen, gegen den Uhrzeigersinn (Maschinenkoordinaten).
    Bei ganzen Zahlen exakt - es wird nur vertauscht und das Vorzeichen gewechselt."""
    if rotation == 90:
        return -y, x
    if rotation == 180:
        return -x, -y
    if rotation == 270:
        return y, -x
    return x, y


def to_frame(x, y, mirror_x: bool = False, mirror_y: bool = False, rotation: int = 0):
    """Lage relativ zum Anker -> Rahmen-/Vorschaukoordinaten: drehen, dann spiegeln."""
    x, y = _drehen(x, y, rotation)
    return (-x if mirror_x else x), (-y if mirror_y else y)


def from_frame(x, y, mirror_x: bool = False, mirror_y: bool = False, rotation: int = 0):
    """Umkehrung von to_frame: erst entspiegeln, dann zurückdrehen."""
    x = -x if mirror_x else x
    y = -y if mirror_y else y
    return _drehen(x, y, (360 - rotation) % 360)


def _in_rounded_hoop(x: float, y: float, half_w: float, half_h: float, r: float) -> bool:
    """Liegt ein Punkt (Rahmenmitte = 0,0) innerhalb eines Rahmens mit runden Ecken?"""
    x, y = abs(x), abs(y)
    if x > half_w or y > half_h:
        return False
    r = max(0.0, min(r, half_w, half_h))
    dx, dy = x - (half_w - r), y - (half_h - r)
    if dx <= 0 or dy <= 0:
        return True
    return dx * dx + dy * dy <= r * r


def fit_pattern(
    pattern: Pattern,
    target_width_mm: Optional[float] = None,    # wird ignoriert - siehe Modulkopf
    target_height_mm: Optional[float] = None,   # wird ignoriert
    limit_x_steps: Optional[int] = None,
    limit_y_steps: Optional[int] = None,
    mirror_x: bool = False,
    mirror_y: bool = False,
    steps_per_mm: Optional[float] = None,
    bounds_mm: Optional[tuple[float, float, float, float]] = None,
    corner_radius_mm: float = 0.0,
    original: bool = True,                      # ohne Wirkung, nur noch für alte Aufrufer
    rotation: int = 0,
) -> FitResult:
    """Starr auf den Rahmen legen: verschieben, optional drehen (90°-Schritte)
    und spiegeln, sonst nichts. Die Stichreihenfolge bleibt immer unverändert.

    bounds_mm ist die Bezugsfläche, deren Mitte zur Rahmenmitte wird. Der
    Aufrufer übergibt dafür die Fläche vom Zeitpunkt des LADENS - so bleibt
    die Platzierung durch jede spätere Bearbeitung unverändert (Radieren darf
    den Rest nicht verschieben).
    """
    spm = steps_per_mm if steps_per_mm is not None else config.STEPS_PER_MM
    bezug = bounds_mm if bounds_mm is not None else pattern.bounds_mm
    ax, ay = anchor_of(bezug, spm)
    rot = normalize_rotation(rotation)

    steps: list[tuple[int, int, str]] = [
        (*to_frame(round(s.x_mm * spm) - ax, round(s.y_mm * spm) - ay, mirror_x, mirror_y, rot), s.cmd)
        for s in pattern.stitches
    ]

    # Ausdehnung des TATSÄCHLICHEN Musters (nicht der Bezugsfläche) - das ist
    # die Größe, die auf dem Stoff landet. Bewusst die des UNGEDREHTEN Motivs:
    # die Felder Breite/Höhe der Oberfläche erzeugen PNG/SVG damit neu, und
    # dort ist die Breite immer die des Motivs selbst. (Ob es in den Rahmen
    # passt, prüft overflow_* unten an den gedrehten Punkten.)
    min_x, min_y, max_x, max_y = pattern.bounds_mm
    breite, hoehe = max_x - min_x, max_y - min_y

    ueber_x = ueber_y = 0.0
    ecke = False
    punkte = [(x, y) for x, y, c in steps if c not in _OHNE_POSITION]
    if limit_x_steps is not None and limit_y_steps is not None and punkte:
        weit_x = max(abs(x) for x, _y in punkte)
        weit_y = max(abs(y) for _x, y in punkte)
        ueber_x = max(0.0, (weit_x - limit_x_steps) / spm)
        ueber_y = max(0.0, (weit_y - limit_y_steps) / spm)
        if corner_radius_mm > 0 and not (ueber_x or ueber_y):
            hw, hh = limit_x_steps / spm, limit_y_steps / spm
            ecke = any(not _in_rounded_hoop(x / spm, y / spm, hw, hh, corner_radius_mm)
                       for x, y in punkte)

    return FitResult(
        steps=steps,
        scale=1.0,
        width_mm=breite,
        height_mm=hoehe,
        hoop_clamped=False,
        overflow_x_mm=round(ueber_x, 2),
        overflow_y_mm=round(ueber_y, 2),
        corner_overflow=ecke,
        original=True,
        anchor_steps=(ax, ay),
    )


def to_steps_absolute(pattern: Pattern, steps_per_mm: Optional[float] = None) -> list[tuple[int, int, str]]:
    """Wandelt mm-Koordinaten 1:1 in Schritte um, OHNE Anker. Für Muster, deren
    Koordinaten schon bewusst relativ zur Rahmenmitte liegen - z.B. das
    Testquadrat in einer Ecke."""
    spm = steps_per_mm if steps_per_mm is not None else config.STEPS_PER_MM
    return [(round(s.x_mm * spm), round(s.y_mm * spm), s.cmd) for s in pattern.stitches]
