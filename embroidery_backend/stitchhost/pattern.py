"""Laden und Normalisieren von Stickmustern (Embroidery-Dateien + SVG).

Alle Quellen (pyembroidery-Dateien, SVG) werden auf dieselbe einfache
Stitch-Liste in mm abgebildet, zentriert auf den Musterschwerpunkt der
Bounding-Box. Das ist dieselbe Konvention, die png_to_stitch.py schon beim
Schreiben von .dst-Dateien verwendet (Mitte = 0,0).
"""
from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path

import pyembroidery

# Kommandos, die die Firmware als Punkt im Ringpuffer sehen soll (ein
# Nadel-Ereignis bewegt den Rahmen genau einmal - "Jump" kann diese
# Naehmaschine mechanisch nicht, jeder Punkt wird also gleich behandelt).
STITCH = "STITCH"
JUMP = "JUMP"
# Kommandos ohne eigenen Punkt: die Maschine hat keinen Fadenabschneider und
# keinen automatischen Farbwechsler, das macht der Mensch von Hand.
COLOR_CHANGE = "COLOR_CHANGE"
TRIM = "TRIM"
END = "END"

_EMB_FORMATS = {".dst", ".pes", ".jef", ".exp", ".vp3", ".xxx", ".pec", ".u01", ".shv", ".csd"}

_CMD_MAP = {
    pyembroidery.STITCH: STITCH,
    pyembroidery.JUMP: JUMP,
    pyembroidery.TRIM: TRIM,
    pyembroidery.COLOR_CHANGE: COLOR_CHANGE,
    pyembroidery.STOP: COLOR_CHANGE,  # STOP-Kommando: wie Farbwechsel behandeln (Handeingriff noetig)
    pyembroidery.END: END,
}


@dataclass
class Stitch:
    x_mm: float
    y_mm: float
    cmd: str = STITCH
    # Herkunft des Stichs, falls er nicht aus der Datei stammt. "connector":
    # von der Sprungbeseitigung eingefuegt. Die Markierung wandert mit dem
    # Stich durch jede Listenoperation (Radieren, Einfuegen) und bleibt so
    # auch nach Bearbeitungen erkennbar.
    kind: str = ""


@dataclass
class Pattern:
    name: str
    stitches: list[Stitch] = field(default_factory=list)
    # Hinweise vom Import (z.B. "Text uebersprungen") fuer die Oberflaeche
    notes: list[str] = field(default_factory=list)

    @property
    def bounds_mm(self) -> tuple[float, float, float, float]:
        # Nur Eintraege mit echter Position: ein Farbwechsel bei (0,0) (so kam
        # er frueher aus der PNG-Umwandlung) blaehte sonst Anker und Motivbreite
        # bis zur Bildecke auf. transform.py rechnet genauso (_OHNE_POSITION).
        pos = [s for s in self.stitches if s.cmd in (STITCH, JUMP)]
        xs = [s.x_mm for s in pos]
        ys = [s.y_mm for s in pos]
        if not xs:
            return (0.0, 0.0, 0.0, 0.0)
        return (min(xs), min(ys), max(xs), max(ys))

    @property
    def stitch_count(self) -> int:
        return sum(1 for s in self.stitches if s.cmd in (STITCH, JUMP))

    @property
    def color_change_count(self) -> int:
        return sum(1 for s in self.stitches if s.cmd == COLOR_CHANGE)


def load_pattern(path: str | Path) -> Pattern:
    path = Path(path)
    if path.suffix.lower() == ".svg":
        from . import svg_import  # spaeter Import bricht den Zirkelbezug mit svg_import.py

        return svg_import.load_svg(path)
    if path.suffix.lower() in _EMB_FORMATS:
        return _load_embroidery_file(path)
    raise ValueError(f"Nicht unterstuetztes Musterformat: {path.suffix}")


# Ab dieser Entfernung (mm) ist der erste STICH nach einer Pause (TRIM,
# Farbwechsel) in Wahrheit die Fahrt zur naechsten Stelle (siehe unten).
_PAUSENFAHRT_MM = 1.0


def _load_embroidery_file(path: Path) -> Pattern:
    emb = pyembroidery.read(str(path))
    stitches: list[Stitch] = []
    nach_pause = False
    for x_units, y_units, raw_cmd in emb.stitches:
        roh = raw_cmd & pyembroidery.COMMAND_MASK
        if roh == pyembroidery.NEEDLE_SET:
            # U01 meldet einen Farbwechsel als Nadelwahl. Die ERSTE Nadelwahl
            # (vor jedem Stich) ist nur die Startfarbe und keine Pause - ohne
            # diese Zuordnung fiel aber jeder spaetere Farbwechsel weg.
            if not any(s.cmd in (STITCH, JUMP) for s in stitches):
                continue
            cmd = COLOR_CHANGE
        else:
            cmd = _CMD_MAP.get(roh)
        if cmd is None:
            continue  # z.B. SEQUIN/COLOR_BREAK - fuer diese Maschine irrelevant
        if cmd == END:
            break
        # pyembroidery zaehlt y nach UNTEN (DstReader dreht das Vorzeichen der
        # Datei um). PNG-/SVG-Import und Vorschau rechnen y nach OBEN - ohne
        # das Minus kam jede Stickdatei gespiegelt gegenueber denselben
        # Motiven aus PNG/SVG an.
        st = Stitch(x_units / 10.0, -y_units / 10.0, cmd)
        if cmd in (TRIM, COLOR_CHANGE):
            nach_pause = True
        elif nach_pause:
            nach_pause = False
            # VP3 (und andere) schreiben die Fahrt nach einem TRIM als
            # langen STICH statt als JUMP. Als Stich galt sie fuer
            # Sprungbeseitigung und Ausbessern als echte Naht - die Pause
            # wurde zugenaeht. Als Fahrt behandeln wie in DST/PES.
            vorher = next((s for s in reversed(stitches) if s.cmd in (STITCH, JUMP)), None)
            if (cmd == STITCH and vorher is not None
                    and max(abs(st.x_mm - vorher.x_mm), abs(st.y_mm - vorher.y_mm)) > _PAUSENFAHRT_MM):
                st.cmd = JUMP
        stitches.append(st)
    return Pattern(name=path.stem, stitches=stitches)
