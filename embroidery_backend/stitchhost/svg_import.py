"""SVG-Zeichnungen (z.B. aus Inkscape) in Stiche umwandeln.

Drei Dinge, die eine naive Umsetzung falsch macht und die hier bewusst
behandelt werden:

1. **Transformationen.** Inkscape verschachtelt Ebenen und Gruppen mit
   `transform="translate(...) scale(...)"`. Liest man nur die `d`-Attribute
   der `<path>`-Elemente, landet alles an der falschen Stelle. Deshalb
   `svgpathtools.Document`, das den Baum abflacht und die Transformationen
   anwendet.

2. **Einheiten.** Ein SVG-Nutzerkoordinatensystem ist NICHT automatisch
   96 dpi. Inkscape-Dateien in mm haben typischerweise `width="210mm"` bei
   `viewBox="0 0 210 297"` - dort ist eine Nutzereinheit exakt ein
   Millimeter. Der Massstab wird deshalb aus width/height und viewBox
   berechnet statt fest angenommen.

3. **Y-Richtung.** SVG zaehlt y nach UNTEN, Vorschau und Maschine nach OBEN
   (siehe toPx() im Dashboard und _to_mm() in png_import.py). Ohne Spiegelung
   steht jedes importierte Motiv auf dem Kopf.

Zusaetzlich werden Ink/Stitch-Hilfsobjekte uebersprungen: der "Stitch Plan"
ist eine daneben gelegte Vorschau der fertigen Stickerei und wuerde das
Motiv sonst ein zweites Mal (um die Seitenbreite versetzt) importieren.

svgpathtools sieht nur <g> und die Grundformen. Vorher wird der Baum deshalb
aufbereitet (_aufbereiten): ausgeblendete Ebenen/Objekte (display:none,
visibility:hidden) fliegen raus, <use>-Klone (auch von <symbol>) werden durch
eine Kopie des Originals ersetzt, <a>/<switch> und verschachtelte <svg>
werden zu Gruppen. <text> und <image> lassen sich nicht sticken - sie werden
gezaehlt und als Hinweis gemeldet (Pattern.notes).
"""
from __future__ import annotations

import copy
import math
import re
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Optional

from svgpathtools import Document

from .pattern import JUMP, STITCH, Pattern, Stitch

STITCH_LENGTH_MM = 2.5

_SVG_NS = "http://www.w3.org/2000/svg"
_INK_NS = "http://www.inkscape.org/namespaces/inkscape"
_XLINK_NS = "http://www.w3.org/1999/xlink"

# Grundformen, die svgpathtools einsammelt
_FORMEN = {"path", "rect", "circle", "ellipse", "line", "polyline", "polygon"}
# Behaelter, deren Inhalt nie direkt gezeichnet wird
_NICHT_GEZEICHNET = {"defs", "symbol", "clipPath", "mask", "marker", "pattern", "metadata",
                     "title", "desc", "linearGradient", "radialGradient", "filter", "style"}

# Millimeter je CSS-Einheit
_UNIT_MM = {
    "mm": 1.0,
    "cm": 10.0,
    "q": 0.25,
    "in": 25.4,
    "pt": 25.4 / 72.0,
    "pc": 25.4 / 6.0,
    "px": 25.4 / 96.0,
    "": 25.4 / 96.0,  # ohne Einheit = px
}

# Elemente, die Ink/Stitch nur zur Anzeige einfuegt und die nicht zum
# Motiv gehoeren.
_SKIP_IDS = {"__inkstitch_stitch_plan__"}
_SKIP_LABELS = {"stitch plan"}


def _length_mm(value: Optional[str]) -> Optional[float]:
    """'210mm' -> 210.0 ; '793.7px' -> 210.0 ; None -> None"""
    if not value:
        return None
    m = re.fullmatch(r"\s*([-+]?[\d.]+(?:[eE][-+]?\d+)?)\s*([a-zA-Z%]*)\s*", value)
    if not m:
        return None
    try:
        number = float(m.group(1))
    except ValueError:
        return None
    unit = m.group(2).lower()
    if unit == "%":
        return None
    factor = _UNIT_MM.get(unit)
    return number * factor if factor is not None else None


def units_per_mm(root: ET.Element) -> float:
    """Wie viele SVG-Nutzereinheiten ein Millimeter sind.

    Ergibt sich aus dem Verhaeltnis viewBox-Breite zu physischer Breite. Ohne
    viewBox bleibt nur die CSS-Annahme 96 dpi.
    """
    vb = root.get("viewBox")
    if vb:
        parts = re.split(r"[\s,]+", vb.strip())
        if len(parts) == 4:
            try:
                vb_w, vb_h = float(parts[2]), float(parts[3])
            except ValueError:
                vb_w = vb_h = 0.0
            for attr, vb_len in (("width", vb_w), ("height", vb_h)):
                phys_mm = _length_mm(root.get(attr))
                if phys_mm and phys_mm > 0 and vb_len > 0:
                    return vb_len / phys_mm
    return 96.0 / 25.4


def _strip_helpers(root: ET.Element) -> None:
    """Ink/Stitch-Hilfsgruppen aus dem Baum entfernen."""
    for parent in list(root.iter()):
        for child in list(parent):
            label = (child.get(f"{{{_INK_NS}}}label") or "").strip().lower()
            if child.get("id") in _SKIP_IDS or label in _SKIP_LABELS:
                parent.remove(child)


def _lokal(tag) -> str:
    return tag.rsplit("}", 1)[-1] if isinstance(tag, str) else ""


def _stil(el: ET.Element, name: str) -> Optional[str]:
    """Wert einer Darstellungseigenschaft - style="..." schlaegt das Attribut."""
    for decl in (el.get("style") or "").split(";"):
        k, _, v = decl.partition(":")
        if k.strip().lower() == name:
            return v.replace("!important", "").strip().lower()
    v = el.get(name)
    return v.strip().lower() if v is not None else None


def _zahl(v: Optional[str], vorgabe: float = 0.0) -> float:
    m = re.match(r"\s*([-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?)\s*(px)?\s*$", v or "")
    return float(m.group(1)) if m else vorgabe


def _als_gruppe(el: ET.Element, transform: str = "") -> None:
    el.tag = f"{{{_SVG_NS}}}g"
    if transform.strip():
        el.set("transform", transform.strip())


def _klone_aufloesen(root: ET.Element) -> None:
    """<use> durch eine Kopie des Originals ersetzen (verschachtelt bis zu
    einer festen Tiefe - ein Klon, der sich selbst enthaelt, haengt nicht)."""
    ids = {el.get("id"): el for el in root.iter() if el.get("id")}
    for _runde in range(8):
        eltern = {c: par for par in root.iter() for c in par}
        uses = [el for el in root.iter() if _lokal(el.tag) == "use"]
        if not uses:
            return
        for use in uses:
            href = use.get(f"{{{_XLINK_NS}}}href") or use.get("href") or ""
            ziel = ids.get(href[1:]) if href.startswith("#") else None
            tr = (use.get("transform") or "") + f" translate({_zahl(use.get('x'))},{_zahl(use.get('y'))})"
            for k in ("x", "y", "width", "height", "href", f"{{{_XLINK_NS}}}href", "transform"):
                use.attrib.pop(k, None)
            _als_gruppe(use, tr)
            # Ein Klon, der (indirekt) sich selbst enthaelt, bleibt leer.
            vorfahr, zyklisch = use, False
            while vorfahr is not None:
                if vorfahr is ziel:
                    zyklisch = True
                    break
                vorfahr = eltern.get(vorfahr)
            if ziel is None or zyklisch:
                continue
            teile = list(ziel) if _lokal(ziel.tag) == "symbol" else [ziel]
            for t in teile:
                kopie = copy.deepcopy(t)
                for e in kopie.iter():
                    e.attrib.pop("id", None)
                use.append(kopie)
    # Nach der Tiefengrenze uebrige <use> (Zyklen) leer lassen
    for el in root.iter():
        if _lokal(el.tag) == "use":
            _als_gruppe(el)
            for c in list(el):
                el.remove(c)


def _verschachtelte_svg(el: ET.Element) -> str:
    """Transformation, die ein inneres <svg x y width height viewBox> auf
    eine Gruppe abbildet (preserveAspectRatio: Standard xMidYMid meet)."""
    x, y = _zahl(el.get("x")), _zahl(el.get("y"))
    tr = f"translate({x},{y})"
    vb = re.split(r"[\s,]+", (el.get("viewBox") or "").strip())
    if len(vb) == 4:
        try:
            vx, vy, vw, vh = (float(v) for v in vb)
        except ValueError:
            return tr
        w, h = _zahl(el.get("width"), -1.0), _zahl(el.get("height"), -1.0)
        if vw > 0 and vh > 0 and w > 0 and h > 0:
            sk = min(w / vw, h / vh)
            tr += f" translate({(w - vw * sk) / 2.0},{(h - vh * sk) / 2.0}) scale({sk})"
        tr += f" translate({-vx},{-vy})"
    return tr


def _aufbereiten(root: ET.Element) -> dict[str, int]:
    """Baum so umbauen, dass svgpathtools genau das sieht, was ein Betrachter
    sieht. Rueckgabe: Zahl der nicht stickbaren Elemente (Text, Bilder)."""
    _klone_aufloesen(root)
    zaehler = {"text": 0, "image": 0}

    def gang(el: ET.Element, sichtbar: bool) -> None:
        for kind in list(el):
            name = _lokal(kind.tag)
            # display ist nicht vererbt, wirkt aber auf den ganzen Teilbaum
            if _stil(kind, "display") == "none":
                el.remove(kind)
                continue
            if name in _NICHT_GEZEICHNET:
                continue
            vis = _stil(kind, "visibility")
            kind_sichtbar = sichtbar if vis in (None, "inherit") else vis == "visible"
            if name in ("a", "switch"):
                if name == "switch":
                    # <switch> zeichnet nur das erste passende Kind
                    erste = next((c for c in kind if _lokal(c.tag) != "foreignObject"), None)
                    for c in list(kind):
                        if c is not erste:
                            kind.remove(c)
                _als_gruppe(kind, kind.get("transform") or "")
            elif name == "svg":
                tr = (kind.get("transform") or "") + " " + _verschachtelte_svg(kind)
                for k in ("x", "y", "width", "height", "viewBox", "preserveAspectRatio"):
                    kind.attrib.pop(k, None)
                _als_gruppe(kind, tr)
            elif name in _FORMEN and not kind_sichtbar:
                el.remove(kind)
                continue
            elif name in ("text", "image") and kind_sichtbar:
                zaehler[name] += 1
            gang(kind, kind_sichtbar)

    gang(root, _stil(root, "visibility") not in ("hidden", "collapse"))
    return zaehler


def _nach_bogenlaenge(sub, step: float) -> list[complex]:
    """Punkte in gleichen BOGENLAENGEN-Abstaenden (<= step) entlang eines
    zusammenhaengenden Teilpfads. path.point(t) ist nur innerhalb von Geraden
    laengentreu - bei Bezierkurven ballen sich gleichmaessige t-Schritte an
    einem Ende und werden am anderen viel zu lang."""
    dicht: list[complex] = []
    for seg in sub:
        try:
            laenge = seg.length()
        except (ValueError, ZeroDivisionError):
            continue
        k = max(8, int(math.ceil(8.0 * laenge / step)))
        start = 1 if dicht else 0
        dicht.extend(seg.point(j / k) for j in range(start, k + 1))
    if len(dicht) < 2:
        return []
    s = [0.0]
    for a, b in zip(dicht, dicht[1:]):
        s.append(s[-1] + abs(b - a))
    if s[-1] <= 0:
        return []
    n = max(2, int(math.ceil(s[-1] / step)))
    out, j = [], 0
    for i in range(n + 1):
        ziel = s[-1] * i / n
        while j < len(s) - 2 and s[j + 1] < ziel:
            j += 1
        seg_len = s[j + 1] - s[j]
        t = 0.0 if seg_len <= 0 else min(1.0, max(0.0, (ziel - s[j]) / seg_len))
        out.append(dicht[j] + (dicht[j + 1] - dicht[j]) * t)
    return out


def load_svg(
    path: Path,
    stitch_length_mm: float = STITCH_LENGTH_MM,
    units_per_mm_override: Optional[float] = None,
) -> Pattern:
    path = Path(path)
    tree = ET.parse(str(path))
    root = tree.getroot()

    scale = units_per_mm_override or units_per_mm(root)
    if not scale or scale <= 0:
        scale = 96.0 / 25.4

    _strip_helpers(root)
    nicht_stickbar = _aufbereiten(root)

    # Document liest aus einer Datei; der bereinigte Baum geht deshalb ueber
    # eine temporaere Kopie. Es wird nur gelesen, nichts ueberschrieben.
    with tempfile.NamedTemporaryFile("wb", suffix=".svg", delete=False) as tmp:
        ET.ElementTree(root).write(tmp, encoding="utf-8", xml_declaration=True)
        tmp_path = Path(tmp.name)
    try:
        doc = Document(str(tmp_path))
        paths = doc.paths()
    finally:
        tmp_path.unlink(missing_ok=True)

    step = stitch_length_mm * scale  # Stichlaenge in Nutzereinheiten
    stitches: list[Stitch] = []
    all_x: list[float] = []
    all_y: list[float] = []

    for path_obj in paths:
        # Jeder Teilpfad (M ... Z M ...) einzeln: sonst wird die Luecke
        # zwischen zwei Teilpfaden zu EINEM langen, als Naht markierten Stich.
        try:
            teile = path_obj.continuous_subpaths()
        except (ValueError, ZeroDivisionError):
            continue
        for sub in teile:
            pts = _nach_bogenlaenge(sub, step)
            for i, point in enumerate(pts):
                x_mm = point.real / scale
                # SVG zaehlt y nach unten - hier umdrehen, damit oben auch oben ist
                y_mm = -point.imag / scale
                stitches.append(Stitch(x_mm, y_mm, JUMP if i == 0 else STITCH))
                all_x.append(x_mm)
                all_y.append(y_mm)

    if all_x:
        # zentrieren: SVG-Ursprung ist oben-links, die Maschine erwartet Mitte=0,0
        cx = (min(all_x) + max(all_x)) / 2.0
        cy = (min(all_y) + max(all_y)) / 2.0
        for s in stitches:
            s.x_mm -= cx
            s.y_mm -= cy

    notes = []
    if nicht_stickbar["text"]:
        notes.append(f"{nicht_stickbar['text']} Text-Element(e) uebersprungen - Text bitte in Inkscape "
                     "mit 'Pfad > Objekt in Pfad umwandeln' in Pfade umwandeln.")
    if nicht_stickbar["image"]:
        notes.append(f"{nicht_stickbar['image']} eingebettete(s) Bild(er) uebersprungen - Bilder bitte "
                     "ueber 'PNG/JPG umwandeln' laden.")
    return Pattern(name=path.stem, stitches=stitches, notes=notes)
