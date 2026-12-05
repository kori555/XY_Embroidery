"""PNG/JPG -> Stickmuster, direkt im Speicher.

Bietet drei Konvertierungsverfahren, waehlbar je nach Motiv:

  fill        Flaechenfuellung (Scanline/Boustrophedon). Gut fuer Logos/
              Silhouetten mit geschlossenen Farbflaechen.
  outline     Konturlinie (eine Naht entlang des Umrisses jeder Form, via
              Marching-Squares-Konturerkennung). Gut fuer Umriss-Motive.
  centerline  Mittellinie (Skelettierung + Pfadverfolgung). Gut fuer duenne
              Linien: Rave-/Tribal-Ornamente, Schriftzuege/Lettering - Dinge,
              die als Flaeche gefuellt entweder verschwinden oder wie ein
              Klumpen aussehen.

Wichtiger Unterschied zur alten Implementierung: die Bilddetail-Aufloesung
(DETAIL_PX) ist von der Stichdichte entkoppelt. Vorher wurde das Bild direkt
auf die (grobe) Stickraster-Aufloesung geschrumpft, wodurch duenne Linien
(Tribal-Schwuenge, Schriftzuege) beim Verkleinern quasi verschwanden, bevor
ueberhaupt etwas erkannt wurde. Jetzt wird bei hoher Aufloesung erkannt
(Schwelle/Kontur/Skelett) und erst der fertige Pfad auf Stichlaenge
abgetastet - die Bilddetails bleiben erhalten.

outline/centerline zerlegen ein Motiv in mehrere getrennte Konturen/Aeste
(z.B. jeder Buchstabe, jede Verzierung einzeln). Diese Maschine hat keinen
Fadenabschneider (siehe pattern.py) - jeder Sprung zwischen zwei Pfaden
bleibt als sichtbarer Faden auf dem Stoff liegen. _order_paths() ordnet
diese Pfade daher per Greedy-Naechster-Nachbar neu an (statt in zufaelliger
Bild-Scan-Reihenfolge), damit keine langen, quer durchs Motiv kreuzenden
Sprungfaeden entstehen. _despeckle() entfernt zusaetzlich winzige
Rauschflecken (z.B. Stoffstruktur bei abfotografierten Motiven), die sonst
jeweils eine eigene, unnoetige Mini-Kontur mit eigenem Sprung erzeugen.

Bildgetreue Linien (PngConvertParams.faithful_lines, Standard an): die drei
Linienverfahren nehmen die Lage der Linien aus dem Graubild statt aus der
Pixeltreppe der Maske - gerade Linien werden gerade, Kurven bleiben rund,
belegte Ecken bekommen einen Einstich. Die Geometrie steckt in linegeom.py,
hier nur die Einbindung (_outline_bildgetreu & Co.).
"""
from __future__ import annotations

import math
from collections import Counter, defaultdict
from dataclasses import dataclass
from io import BytesIO
from typing import Callable, Optional

import numpy as np
from PIL import Image, ImageOps
from skimage.filters import threshold_otsu
from skimage.measure import find_contours
from skimage.morphology import remove_small_holes, remove_small_objects, skeletonize

from . import linegeom
from .pattern import COLOR_CHANGE, JUMP, STITCH, Pattern, Stitch

# Rueckmeldung waehrend der Umwandlung: (Phase, Schritt, Gesamtschritte).
# Schritt/Gesamt duerfen 0 sein - dann laeuft die Anzeige unbestimmt weiter.
Progress = Callable[..., None]

MIN_STITCH_MM = 0.3  # kuerzere Stiche erzeugt die Fuellung nicht (Fadenknoten)
DETAIL_PX = 800  # lange Kante des internen Arbeitsbilds (Erkennung), unabhaengig von der Stichdichte
METHODS = ("fill", "outline", "centerline", "oneline", "spiral")
LINE_METHODS = ("outline", "centerline", "oneline")  # nur diese kennen "Bildgetreue Linien"


@dataclass
class PngConvertParams:
    width_mm: float = 80.0
    density_mm: float = 0.45  # Zeilenabstand, nur Methode "fill"
    stitch_mm: float = 1.6  # Punktabstand entlang Zeile/Kontur/Skelett
    colors: int = 1
    skip_background: bool = True
    method: str = "fill"
    threshold: Optional[int] = None  # 0-255, None = automatisch (Otsu)
    despeckle_mm: float = 0.6  # Bildfehler/Rauschflecken kleiner als das werden vor der Erkennung entfernt
    optimize_order: bool = True  # Sprung-Reihenfolge zwischen getrennten Konturen/Aesten optimieren (nur outline/centerline)
    style: str = "single"  # "single" | "triple" | "satin", siehe apply_stitch_style
    line_width_mm: float = 0.0  # Breite der Satin-Naht (nur style="satin")
    satin_density_mm: float = 0.4  # Vorschub je Pendelschlag (wie dicht die Satinnaht sitzt)
    satin_underlay: bool = True  # Unterlage unter die Satinnaht (hebt sie an, wirkt dadurch dicker)
    # Groesste Bewegung zwischen zwei Nadeleinstichen (mm, Musterkoordinaten).
    # Nur "oneline" nutzt sie: der dort eingebaute Eulerweg darf damit keine
    # Verbindung erzeugen, die die Maschine zeitlich nicht schafft.
    max_move_mm: Optional[float] = None
    fill_angle_deg: float = 0.0  # Richtung der Fuellzeilen (nur Methode "fill")
    # Versatz der Stichpunkte von Zeile zu Zeile, als Anteil der Stichlaenge.
    # 0 = alle Einstiche liegen uebereinander (sichtbare Rille im Stoff),
    # 0.5 = jede zweite Zeile auf Lueckenmitte.
    fill_offset_factor: float = 0.5
    # Bildgetreue Linien (nur outline/centerline/oneline): Linien folgen dem
    # Graubild statt der Pixeltreppe - gerade Linien gerade, Kurven rund,
    # echte Ecken spitz. False = bisheriges Verhalten, bitgenau. Siehe linegeom.py.
    faithful_lines: bool = True


def convert(data: bytes, params: PngConvertParams, name: str = "png",
            progress: Optional[Progress] = None) -> Pattern:
    """progress bekommt (Klartext-Phase, Schritt, Gesamtschritte) gemeldet.

    Die Umwandlung kann je nach Motiv Sekunden bis Minuten dauern; ohne
    Rueckmeldung ist von aussen nicht unterscheidbar, ob noch gerechnet wird
    oder etwas haengt.
    """
    if params.method not in METHODS:
        raise ValueError(f"Unbekannte Methode: {params.method} (erwartet: {', '.join(METHODS)})")
    melde = progress or (lambda *_a, **_k: None)

    melde("Bild wird gelesen")
    img = _load_rgb(data)
    work_img, mm_per_px = _working_image(img, params.width_mm)
    rgb = np.asarray(work_img, dtype=np.uint8)
    gray = np.asarray(work_img.convert("L"), dtype=np.uint8)

    if params.colors <= 1:
        mask, _t, _dunkel = _binary_mask(gray, params.threshold, params.skip_background)
        masks = [mask] if mask.any() else []
    else:
        melde("Farben werden getrennt")
        masks = _foreground_color_masks(work_img, rgb, params.colors, params.skip_background)
    melde("Bildrauschen wird entfernt")
    masks = [_despeckle(m, mm_per_px, params.despeckle_mm) for m in masks]

    # Bildgetreue Linien: Die Geometrie kommt aus dem Graubild (bei mehreren
    # Farben aus der weichgezeichneten Farbmaske). Kleine Vorlagen werden fuer
    # die Erkennung hochskaliert (f_up) - sind sie dazu noch hartkantig, sind
    # ihre Treppenstufen mehrere Arbeitspixel hoch.
    bildgetreu = params.faithful_lines and params.method in LINE_METHODS
    grau, schwelle, dunkel, f_up, hart = None, 128, True, 1.0, False
    if bildgetreu:
        f_up = max(1.0, DETAIL_PX / max(img.size))
        hart = f_up >= 1.5 and linegeom.is_hard_edged(np.asarray(img.convert("L")))
        if params.colors <= 1:
            grau, schwelle, dunkel = gray, _t, _dunkel

    stitches: list[Stitch] = []
    first = True
    for nr, mask in enumerate(masks, start=1):
        if not mask.any():
            continue
        if len(masks) > 1:
            melde(f"Farbe {nr} von {len(masks)}", nr - 1, len(masks))
        geom = linegeom.build_geom(mask, grau, schwelle, dunkel, f_up, hart) if bildgetreu else None
        if geom is not None:
            geom.stitch_px = params.stitch_mm / mm_per_px
        if params.method == "fill":
            # Flaechenfuellung ist bereits flaechig - eine Strichbreite ergibt
            # dort keinen Sinn, dafuer gibt es den Zeilenabstand.
            pts = _fill_stitches(mask, mm_per_px, params.density_mm, params.stitch_mm,
                                 params.fill_angle_deg, params.fill_offset_factor,
                                 params.optimize_order, melde)
        elif params.method == "spiral":
            pts = _spiral_stitches(mask, mm_per_px, params.density_mm, params.stitch_mm,
                                   params.optimize_order, melde)
        elif params.method == "outline":
            pts = _outline_stitches(mask, mm_per_px, params.stitch_mm, params.optimize_order,
                                    params.style, params.line_width_mm, params.satin_density_mm,
                                    params.satin_underlay, melde, geom=geom)
        elif params.method == "oneline":
            pts = _oneline_stitches(mask, mm_per_px, params.stitch_mm,
                                    params.style, params.line_width_mm, params.satin_density_mm,
                                    params.satin_underlay, params.max_move_mm, melde, geom=geom)
        else:
            pts = _centerline_stitches(mask, mm_per_px, params.stitch_mm, params.optimize_order,
                                       params.style, params.line_width_mm, params.satin_density_mm,
                                       params.satin_underlay, melde, geom=geom)
        if not pts:
            continue
        if not first:
            # Farbwechsel dort, wo die Nadel steht - (0,0) wuerde die
            # Bounding-Box (Anker, Motivbreite) bis zur Bildecke aufblaehen.
            letzte = stitches[-1]
            stitches.append(Stitch(letzte.x_mm, letzte.y_mm, COLOR_CHANGE))
        first = False
        stitches.extend(Stitch(x, y, cmd) for x, y, cmd in pts)

    return Pattern(name=name, stitches=stitches)


# --------------------------------------------------------------------------
# Vorverarbeitung
# --------------------------------------------------------------------------

def open_upright(data: bytes) -> Image.Image:
    """Bild oeffnen und nach der EXIF-Ausrichtung drehen. Handyfotos liegen
    oft quer in der Datei und tragen nur die Drehung als Kennung - ohne das
    kam ein Hochformatfoto um 90 Grad gedreht (oder gespiegelt) an."""
    img = Image.open(BytesIO(data))
    try:
        img = ImageOps.exif_transpose(img)
    except Exception:  # kaputte EXIF-Daten: dann eben ungedreht
        pass
    return img


def _load_rgb(data: bytes) -> Image.Image:
    img = open_upright(data)
    # Palettenbilder (PNG-8) tragen ihre Transparenz als tRNS-Eintrag statt
    # als Alphakanal. convert("RGB") warf sie weg - der transparente Grund
    # wurde schwarz und als Motiv genaeht. Erst nach RGBA, dann wie jedes
    # Bild mit Alphakanal auf Weiss legen.
    if img.mode in ("P", "PA", "RGBa", "La") or "transparency" in img.info:
        try:
            img = img.convert("RGBA")
        except (ValueError, OSError):
            pass  # exotischer Modus ohne RGBA-Weg: wie bisher nach RGB
    if img.mode in ("RGBA", "LA"):
        bg = Image.new("RGB", img.size, (255, 255, 255))
        bg.paste(img, mask=img.split()[-1])
        return bg
    return img.convert("RGB")


def _working_image(img: Image.Image, width_mm: float) -> tuple[Image.Image, float]:
    """Skaliert auf eine feste, von der Stichdichte unabhaengige Erkennungs-
    aufloesung und gibt (Arbeitsbild, mm pro Pixel) zurueck."""
    w, h = img.size
    scale = DETAIL_PX / max(w, h)
    new_w, new_h = max(2, round(w * scale)), max(2, round(h * scale))
    work = img.resize((new_w, new_h), Image.LANCZOS)
    mm_per_px = width_mm / new_w
    return work, mm_per_px


def _otsu_schwelle(gray: np.ndarray) -> int:
    """Schwelle bestimmen - auch fuer Bilder mit nur zwei Graustufen.

    threshold_otsu() gibt bei einem zweiwertigen Bild die UNTERE der beiden
    Stufen zurueck. Damit ist `gray < t` leer, und die Umwandlung lieferte
    ein leeres Muster ohne jede Fehlermeldung. Das trifft genau die saubersten
    Vorlagen: hartes Schwarz/Weiss ohne Kantenglaettung, aus Vektorprogrammen
    exportierte oder vorher schon binarisierte Bilder.
    """
    stufen = np.unique(gray)
    if stufen.size >= 3:
        return int(threshold_otsu(gray))
    if stufen.size == 2:
        # Mitte zwischen den beiden Stufen - trennt sie garantiert.
        return int((int(stufen[0]) + int(stufen[1])) // 2) + 1
    # Ein einziger Grauwert: es gibt nichts zu trennen.
    return int(stufen[0]) if stufen.size else 128


def _binary_mask(gray: np.ndarray, threshold: Optional[int],
                 skip_background: bool) -> tuple[np.ndarray, int, bool]:
    """Maske, Schwelle und ob die Tinte die DUNKLE Seite ist.

    Automatische Schwelle bei drei und mehr Stufen: threshold_otsu() zaehlt
    den Wert t selbst zur UNTEREN Klasse. Mit `gray < t` fiel eine Farbe, die
    genau auf t lag, komplett weg (z.B. Rot = Grau 76 neben Schwarz auf
    Weiss, hartkantig bei 800 px) - ohne jede Meldung. Fuer dunkle Tinte
    deshalb t+1 (`gray < t+1` == `gray <= t`), fuer helle bleibt `gray > t`.
    Die Seite wird EINMAL bestimmt und zurueckgegeben, damit linegeom mit
    derselben Entscheidung rechnet."""
    if threshold is not None:
        t = threshold
        dunkel = _tinte_dunkel(gray, t, skip_background)
    elif np.unique(gray).size >= 3:
        t_o = int(threshold_otsu(gray))
        dunkel = _tinte_dunkel(gray, t_o, skip_background)
        t = t_o + 1 if dunkel else t_o
    else:
        t = _otsu_schwelle(gray)
        dunkel = _tinte_dunkel(gray, t, skip_background)
    mask = (gray < t) if dunkel else (gray > t)
    return mask, t, dunkel


def _tinte_dunkel(gray: np.ndarray, t: int, skip_background: bool) -> bool:
    """Ist der Vordergrund die DUNKLE Seite der Schwelle?"""
    if not skip_background:
        return True
    border = np.concatenate([gray[0, :], gray[-1, :], gray[:, 0], gray[:, -1]])
    # Ist der Rand im Mittel hell oder dunkel? Der Vordergrund ist die jeweils
    # andere Seite der Schwelle - so funktioniert es fuer helle Motive auf
    # dunklem Grund genauso wie fuer dunkle Motive auf hellem Grund.
    return bool(border.mean() >= t)


def _despeckle(mask: np.ndarray, mm_per_px: float, despeckle_mm: float) -> np.ndarray:
    """Entfernt Rauschflecken und fuellt winzige Loecher unterhalb der
    angegebenen Kantenlaenge (mm). Fotos (z.B. abfotografierte Stickmotive
    mit Stoffstruktur im Hintergrund) erzeugen sonst viele kleine isolierte
    Blobs - jeder davon wird bei outline/centerline zu einer eigenen Kontur
    mit eigenem Sprung dorthin und zurueck (diese Maschine hat keinen
    Fadenabschneider, siehe pattern.py), was unnoetige Fadenwege erzeugt."""
    if despeckle_mm <= 0 or not mask.any():
        return mask
    # remove_small_objects/-holes entfernen alles <= max_size, wir wollen also
    # alles unterhalb der Flaeche behalten, ergo max_size = Flaeche - 1.
    max_area_px = max(0, int(round((despeckle_mm / mm_per_px) ** 2)) - 1)
    # Objekte 8-zusammenhaengend zaehlen (wie die Skelettverfolgung danach):
    # eine 1 px duenne SCHRAEGE Linie zerfiel 4-zusammenhaengend in lauter
    # kurze Stuecke unter der Flaechengrenze und verschwand komplett. Loecher
    # bleiben 4-zusammenhaengend - das ist das passende Gegenstueck.
    cleaned = remove_small_objects(mask, max_size=max_area_px, connectivity=2)
    cleaned = remove_small_holes(cleaned, max_size=max_area_px)
    return cleaned


def _foreground_color_masks(img: Image.Image, rgb: np.ndarray, n_colors: int, skip_background: bool) -> list[np.ndarray]:
    h, w, _ = rgb.shape
    border = np.concatenate([rgb[0, :], rgb[-1, :], rgb[:, 0], rgb[:, -1]]).reshape(-1, 3)
    colors, counts = np.unique(border, axis=0, return_counts=True)
    bg_color = colors[np.argmax(counts)]

    bg_mask = np.zeros((h, w), dtype=bool)
    if skip_background:
        dist = np.linalg.norm(rgb.astype(np.float32) - bg_color.astype(np.float32), axis=2)
        candidate = dist < 30
        # Nur als Hintergrund werten, wenn er auch spuerbar Flaeche einnimmt -
        # sonst wuerde eine randbeschneidende Vordergrundfarbe faelschlich
        # als Hintergrund entfernt (siehe Modul-Docstring).
        if candidate.mean() >= 0.05:
            bg_mask = candidate

    work_arr = np.array(img)
    q_colors = max(1, n_colors + (1 if bg_mask.any() else 0))
    q = Image.fromarray(work_arr).quantize(colors=q_colors, method=Image.Quantize.MEDIANCUT)
    labels = np.array(q, dtype=np.int32)

    if bg_mask.any():
        bg_label = Counter(labels[bg_mask].tolist()).most_common(1)[0][0]
    else:
        bg_label = -1

    counts_all = Counter(labels.flatten().tolist())
    color_labels = [c for c, _ in counts_all.most_common() if c != bg_label]
    if not color_labels and bg_label == -1:
        color_labels = [c for c, _ in counts_all.most_common()]
    # Wurde ein Hintergrund erkannt und bleibt sonst nichts, ist das Bild
    # leer - NICHT den Hintergrund selbst als Motiv nehmen (das fuellte
    # frueher das ganze Bildrechteck). Die Umwandlung meldet dann "kein
    # Vordergrund", wie bei einer Farbe.
    return [labels == c for c in color_labels]


# --------------------------------------------------------------------------
# Methode 1: Flaechenfuellung
# --------------------------------------------------------------------------

def _row_runs(row: np.ndarray) -> list[tuple[int, int]]:
    idx = np.flatnonzero(row)
    if len(idx) == 0:
        return []
    breaks = np.flatnonzero(np.diff(idx) > 1)
    starts = np.concatenate(([0], breaks + 1))
    ends = np.concatenate((breaks, [len(idx) - 1]))
    return [(int(idx[s]), int(idx[e])) for s, e in zip(starts, ends)]


def _scanline_runs(mask: np.ndarray, angle_deg: float, spacing_px: float,
                   probe_px: float) -> list[list[tuple[float, float, float]]]:
    """Abtastlinien unter beliebigem Winkel gegen die Maske schneiden.

    Die Maske wird NICHT gedreht - das wuerde duenne Stellen durch die
    Neuabtastung verschlucken. Stattdessen werden die Abtastlinien gedreht
    und die Maske an den Punkten nachgeschlagen.

    Rueckgabe: je Linie eine Liste von (Zeilenversatz, Anfang, Ende) - alles
    als Laufparameter entlang bzw. quer zur Linienrichtung. Die eigentlichen
    Bildkoordinaten rechnet der Aufrufer daraus aus.
    """
    h, w = mask.shape
    ang = math.radians(angle_deg)
    dx, dy = math.cos(ang), math.sin(ang)        # entlang der Linie
    nx, ny = -dy, dx                             # quer dazu (Zeilenabstand)

    cx, cy = w / 2.0, h / 2.0
    reichweite = math.hypot(w, h) / 2.0 + 2.0
    n_linien = int(math.ceil(2 * reichweite / spacing_px))
    n_proben = int(math.ceil(2 * reichweite / probe_px)) + 1
    t = np.linspace(-reichweite, reichweite, n_proben)

    segmente: list[list[tuple[float, float]]] = []
    for i in range(n_linien + 1):
        off = -reichweite + i * spacing_px
        xs = cx + nx * off + dx * t
        ys = cy + ny * off + dy * t
        ci = np.rint(xs).astype(int)
        ri = np.rint(ys).astype(int)
        gueltig = (ci >= 0) & (ci < w) & (ri >= 0) & (ri < h)
        drin = np.zeros(len(t), dtype=bool)
        drin[gueltig] = mask[ri[gueltig], ci[gueltig]]
        if not drin.any():
            continue
        zeile: list[tuple[float, float]] = []
        for a, b in _row_runs(drin):
            zeile.append((float(t[a]), float(t[b])))
        # Alles, was die Linie an Innenabschnitten trifft, zusammen mit ihrer
        # Lage merken - die Punkte selbst rechnet der Aufrufer aus.
        segmente.append([(off, a, b) for a, b in zeile])
    return segmente


def _fill_paths(mask: np.ndarray, mm_per_px: float, density_mm: float, stitch_mm: float,
                angle_deg: float = 0.0, offset_factor: float = 0.5) -> list[list[tuple[float, float]]]:
    """Zeilenweise Fuellung als PFADE (nicht als fertige Stiche).

    Zwei Dinge, die die frueher direkt erzeugte Stichliste nicht konnte:

    * **Winkel.** Vorher wurden stur die Bildzeilen abgetastet, die Fuellung
      lief also immer waagerecht. Bei einem waagerechten Balken laufen die
      Stiche dann laengs der Form statt quer - genau falsch herum.
    * **Stichversatz.** Vorher begannen alle Zeilen bei derselben Phase, so
      dass die Einstiche exakt uebereinander lagen (an einem Rechteck 45
      Punkte auf einer Linie). Das gibt eine sichtbare Rille und perforiert
      den Stoff entlang einer einzigen Faserlinie. Jede Zeile wird deshalb um
      offset_factor * Stichlaenge versetzt.

    Pfade statt Stiche, weil erst dadurch die Reihenfolge optimiert werden
    kann (_order_paths) und die Sprungmarkierung zentral in _emit_paths
    entsteht - vorher wurde sie hier mit einer Manhattan-Faustformel geraten
    und lag an echten Bruchstellen falsch.
    """
    h, w = mask.shape
    spacing_px = max(1.0, density_mm / mm_per_px)
    step_px = max(1.0, stitch_mm / mm_per_px)
    # Hoechstens ein Arbeitspixel zwischen zwei Proben: mit dem frueheren
    # Raster von halber Stichlaenge (4.5 px) traf eine duenne Querlinie
    # entweder JEDE Zeile oder KEINE (alles oder nichts je nach Pixellage),
    # und Flaechenkanten rueckten bis zu einen Probenschritt nach innen.
    # Die Einstiche selbst setzt weiter step_px.
    probe_px = max(0.5, min(1.0, step_px / 2.0, spacing_px))
    min_px = min(step_px / 2.0, MIN_STITCH_MM / mm_per_px)

    ang = math.radians(angle_deg)
    dx, dy = math.cos(ang), math.sin(ang)
    nx, ny = -dy, dx
    cx, cy = w / 2.0, h / 2.0

    paths: list[list[tuple[float, float]]] = []
    for i, zeile in enumerate(_scanline_runs(mask, angle_deg, spacing_px, probe_px)):
        phase = (i * offset_factor * step_px) % step_px
        # Pendelnaht: jede zweite Zeile rueckwaerts. Bei einer konvexen Form
        # entsteht so von vornherein eine sprungfreie Reihenfolge, an die
        # eine allgemeine Wegoptimierung nicht herankommt.
        if i % 2 == 1:
            zeile = list(reversed(zeile))
        for off, a, b in zeile:
            laenge = b - a
            if laenge <= 0:
                # Ein einzelner Probenpunkt: als kurzer Stich QUER durch die
                # schmale Stelle mitnehmen (je eine halbe Probe nach beiden
                # Seiten). Ein einzelner Punkt fiele unten bei len(pfad) >= 2
                # heraus - duenne Linien verschwanden dadurch ganz.
                ts = [a - probe_px / 2.0, a + probe_px / 2.0]
            else:
                erste = a + phase
                if erste > b:
                    erste = a
                ts = list(np.arange(erste, b, step_px))
                if not ts or abs(ts[0] - a) > 1e-9:
                    ts.insert(0, a)
                if abs(ts[-1] - b) > 1e-9:
                    ts.append(b)
                # Keine Winzstiche an den Zeilenenden (Versatz/Probenraster):
                # den Nachbarpunkt auf Mindestabstand schieben statt ihn zu
                # streichen - so wird auch kein Stich laenger als step_px.
                if b - a < 2.0 * min_px:
                    ts = [a, b]
                else:
                    if len(ts) > 2 and ts[1] - a < min_px:
                        ts[1] = a + min_px
                    if len(ts) > 2 and b - ts[-2] < min_px:
                        ts[-2] = b - min_px
                    ts = [tt for k, tt in enumerate(ts) if k == 0 or tt - ts[k - 1] > 1e-9]
            pfad = []
            for tt in ts:
                col = cx + nx * off + dx * tt
                row = cy + ny * off + dy * tt
                pfad.append(_to_mm(col, row, mask.shape, mm_per_px))
            if len(pfad) >= 2:
                paths.append(pfad[::-1] if i % 2 == 1 else pfad)
    return paths


def _fill_stitches(mask: np.ndarray, mm_per_px: float, density_mm: float, stitch_mm: float,
                   angle_deg: float = 0.0, offset_factor: float = 0.5,
                   optimize_order: bool = True,
                   melde: Optional[Progress] = None) -> list[tuple[float, float, str]]:
    melde = melde or (lambda *_a, **_k: None)
    melde("Flaeche wird zeilenweise gefuellt")
    paths = _fill_paths(mask, mm_per_px, density_mm, stitch_mm, angle_deg, offset_factor)
    if not paths:
        return []
    if optimize_order:
        melde(f"Reihenfolge wird optimiert ({len(paths)} Abschnitte)")
        paths = _besser_von_beiden(paths, _order_paths(paths))
    return _emit_paths(paths, stitch_mm, resample=False)


def _besser_von_beiden(vorher: list[list[tuple[float, float]]],
                       nachher: list[list[tuple[float, float]]]) -> list[list[tuple[float, float]]]:
    """Die allgemeine Wegoptimierung nur uebernehmen, wenn sie wirklich hilft.

    Die Pendelnaht ist bei einer konvexen Form bereits optimal - da gibt es
    gar keinen Sprung. Eine allgemeine Nachbarschaftssuche startet dagegen in
    der Motivmitte und muss danach einmal zurueck; sie machte das Rechteck
    von 0 auf 1 kritische Stelle schlechter. Bei zerkluefteten Formen ist es
    umgekehrt. Also beides ausrechnen und das bessere nehmen.
    """
    if not vorher or not nachher:
        return vorher or nachher
    start = paths_center(vorher)
    return nachher if jump_length(nachher, start) < jump_length(vorher, start) else vorher


# --------------------------------------------------------------------------
# Methode 5: Spirale (konzentrische Ringe, zu einem Zug verkettet)
# --------------------------------------------------------------------------

def _ring_levels(mask: np.ndarray, spacing_px: float) -> list[list[tuple[float, float]]]:
    """Konzentrische Ringe im Abstand spacing_px, von aussen nach innen.

    Ueber die Distanztransformation: sie gibt fuer jeden Punkt den Abstand
    zum Rand. Die Hoehenlinien dieses Feldes SIND die nach innen versetzten
    Umrisse - inklusive korrekt behandelter Loecher, ohne dass man Polygone
    versetzen und ihre Selbstueberschneidungen aufloesen muesste.
    """
    from scipy.ndimage import distance_transform_edt

    # Ein Pixel Rand: sonst sind Hoehenlinien einer Form, die den Bildrand
    # beruehrt, OFFEN - und _dreh_auf schloss sie mit einer langen Geraden.
    d = distance_transform_edt(np.pad(mask, 1))
    dmax = float(d.max())
    if dmax <= 0:
        return []
    ringe: list[list[tuple[float, float]]] = []
    # Schmaler als der Zeilenabstand: trotzdem EIN Ring um die Mitte, statt
    # die Form stillschweigend wegzulassen.
    lvl = min(spacing_px / 2.0, dmax - 0.5)
    while lvl < dmax:
        for kontur in find_contours(d, lvl):
            if len(kontur) >= 3:
                ringe.append([(float(c) - 1.0, float(r) - 1.0) for r, c in kontur])
        lvl += spacing_px
    return ringe


def _dreh_auf(ring: list[tuple[float, float]], ziel: tuple[float, float]) -> list[tuple[float, float]]:
    """Geschlossenen Ring so umsortieren, dass er beim Punkt naechst ziel beginnt."""
    if len(ring) < 2:
        return ring
    i = min(range(len(ring)), key=lambda k: _dist(ring[k], ziel))
    gedreht = ring[i:] + ring[:i]
    gedreht.append(gedreht[0])          # Ring schliessen
    return gedreht


def _spiral_paths(mask: np.ndarray, mm_per_px: float, density_mm: float,
                  stitch_mm: float,
                  melde: Optional[Progress] = None) -> list[list[tuple[float, float]]]:
    """Fuellt jede zusammenhaengende Form in EINEM Zug.

    Der Sinn liegt hier nicht in der Optik, sondern in der Mechanik: diese
    Maschine laeuft mit konstanter Drehzahl und kann nicht anhalten. Bei 600
    Stichen/min ist jede Bewegung ueber 3.75 mm kritisch - und eine
    zeilenweise Fuellung zerfaellt an jedem Loch in zwei Haelften, zwischen
    denen gesprungen werden muss (ein Ring: 53 Spruenge). Konzentrische
    Ringe, hintereinander weggenaeht, kommen ohne diese Spruenge aus: der
    Uebergang von einem Ring zum naechsten ist genau einen Zeilenabstand
    lang, also unterhalb der Grenze.

    Jede zusammenhaengende Form wird getrennt behandelt - sonst wuerde die
    Verkettung zwischen weit auseinanderliegenden Teilen hin- und herlaufen.
    """
    from skimage.measure import label as label_components

    melde = melde or (lambda *_a, **_k: None)
    spacing_px = max(1.0, density_mm / mm_per_px)
    teile, anzahl = label_components(mask, return_num=True)

    paths: list[list[tuple[float, float]]] = []
    for t in range(1, anzahl + 1):
        if anzahl > 1:
            melde(f"Form {t} von {anzahl} wird eingerollt", t - 1, anzahl)
        ringe_px = _ring_levels(teile == t, spacing_px)
        if not ringe_px:
            continue
        # Ab hier in Millimetern rechnen. Die Konturen kommen in Pixeln aus
        # der Distanztransformation; wer das vergisst, tastet spaeter mit
        # "2 Pixel" statt "2 mm" ab und bekommt die zehnfache Stichzahl.
        ringe = [[_to_mm(c, r, mask.shape, mm_per_px) for c, r in ring]
                 for ring in ringe_px]
        # Ringe verketten: immer der naechstgelegene noch unbenutzte, und
        # zwar so gedreht, dass er direkt neben dem Ende des vorigen anfaengt.
        offen = list(range(len(ringe)))
        aktuell = offen.pop(0)                       # aeusserster Ring zuerst
        zug = list(ringe[aktuell])
        zug.append(zug[0])
        while offen:
            ende = zug[-1]
            best = min(offen, key=lambda k: min(_dist(p, ende) for p in ringe[k]))
            offen.remove(best)
            ring = _dreh_auf(ringe[best], ende)
            if _dist(ring[0], ende) > stitch_mm:
                if (_ausdehnung(ringe[best]) < 2.0 * density_mm
                        and _schon_bedeckt(ringe[best], zug, paths, 2.0 * density_mm)):
                    continue    # Kruemel auf dem Mittelgrat, ringsum schon Faden
                # Kein Nachbarring: NICHT als Naht quer durchs Motiv (oder
                # ueber blanken Stoff) verbinden, sondern einen neuen Pfad
                # beginnen - _emit_paths markiert den Uebergang als Sprung.
                paths.append(_ring_abtasten(zug, stitch_mm))
                zug = ring
            else:
                zug.extend(ring)
        paths.append(_ring_abtasten(zug, stitch_mm))
    return paths


def _schon_bedeckt(ring: list[tuple[float, float]], zug: list[tuple[float, float]],
                   paths: list[list[tuple[float, float]]], radius: float) -> bool:
    """Liegt schon Faden in der Naehe dieses kleinen Rings? Nur dann darf er
    wegfallen - sonst ginge Inhalt verloren."""
    cx = sum(x for x, _ in ring) / len(ring)
    cy = sum(y for _, y in ring) / len(ring)
    for pts in [zug] + paths[-3:]:
        if pts:
            a = np.asarray(pts, dtype=float)
            if float(np.min(np.hypot(a[:, 0] - cx, a[:, 1] - cy))) <= radius:
                return True
    return False


def _ausdehnung(ring: list[tuple[float, float]]) -> float:
    xs = [x for x, _ in ring]
    ys = [y for _, y in ring]
    return math.hypot(max(xs) - min(xs), max(ys) - min(ys))


def _ring_abtasten(zug: list[tuple[float, float]], stitch_mm: float) -> list[tuple[float, float]]:
    """Wie _resample_polyline, aber ein Ring kuerzer als ein Stich wird
    nicht zu einem einzelnen Punkt (= gar keine Naht)."""
    pts = _resample_polyline(zug, stitch_mm)
    if len(pts) >= 3:
        return pts
    umfang = sum(_dist(a, b) for a, b in zip(zug, zug[1:]))
    return _resample_polyline(zug, max(MIN_STITCH_MM, umfang / 4.0)) if umfang > 0 else pts


def _spiral_stitches(mask: np.ndarray, mm_per_px: float, density_mm: float, stitch_mm: float,
                     optimize_order: bool = True,
                     melde: Optional[Progress] = None) -> list[tuple[float, float, str]]:
    melde = melde or (lambda *_a, **_k: None)
    melde("Ringe werden gelegt")
    paths = _spiral_paths(mask, mm_per_px, density_mm, stitch_mm, melde)
    if not paths:
        return []
    if optimize_order:
        melde(f"Reihenfolge wird optimiert ({len(paths)} Abschnitte)")
        paths = _besser_von_beiden(paths, _order_paths(paths))
    return _emit_paths(paths, stitch_mm, resample=False)


# --------------------------------------------------------------------------
# Methode 2: Kontur (Marching Squares)
# --------------------------------------------------------------------------

def _emit_paths(paths: list[list[tuple[float, float]]], stitch_mm: float,
                resample: bool = True) -> list[tuple[float, float, str]]:
    """Tastet die Pfade auf Stichlaenge ab und markiert die Uebergaenge.

    Liegt der naechste Pfad naeher als eine Stichlaenge am Ende des
    vorherigen, wird der Uebergang als normaler Stich ausgefuehrt statt als
    Sprung: diese Maschine hat keinen Fadenabschneider, der Faden bleibt
    ohnehin haengen - dann lieber sauber vernaeht als ein loser Faden.
    Das reduziert die Zahl der als Sprung gezeichneten Strecken deutlich,
    ohne dass sich physikalisch etwas aendert."""
    stitches: list[tuple[float, float, str]] = []
    prev_end: Optional[tuple[float, float]] = None
    for path in paths:
        # Bei Satin/Dreifachstich sind die Punkte bereits die fertigen Stiche -
        # ein erneutes Abtasten wuerde das Pendeln wieder herausmitteln.
        pts = _resample_polyline(path, stitch_mm) if resample else list(path)
        if not pts:
            continue
        bridged = prev_end is not None and _dist(prev_end, pts[0]) <= stitch_mm
        for i, (x, y) in enumerate(pts):
            cmd = STITCH if (i > 0 or bridged) else JUMP
            stitches.append((x, y, cmd))
        prev_end = pts[-1]
    return stitches


def _outline_stitches(mask: np.ndarray, mm_per_px: float, stitch_mm: float, optimize_order: bool = True,
                      style: str = "single", line_width_mm: float = 0.0,
                      density_mm: float = 0.4, underlay: bool = False,
                      melde: Optional[Progress] = None,
                      geom: Optional[linegeom.LineGeom] = None) -> list[tuple[float, float, str]]:
    melde = melde or (lambda *_a, **_k: None)
    melde("Umrisse werden gesucht")
    contours = find_contours(np.pad(mask, 1).astype(np.uint8), level=0.5)
    paths = [[_to_mm(c - 1.0, r - 1.0, mask.shape, mm_per_px) for r, c in contour] for contour in contours]
    if geom is not None:
        return _outline_bildgetreu(mask, mm_per_px, stitch_mm, paths, optimize_order, style,
                                   line_width_mm, density_mm, underlay, melde, geom)
    # Konturen, die kuerzer als zwei Stiche sind, tragen keine sichtbare Naht
    # bei, kosten aber einen Sprung hin und einen zurueck.
    paths = drop_tiny_paths(paths, 2.0 * stitch_mm)
    if optimize_order:
        melde(f"Reihenfolge wird optimiert ({len(paths)} Umrisse)")
        paths = _order_paths(paths)
    melde("Stichart wird angewendet")
    # Stichart erst NACH dem Sortieren anwenden: die Pendelbewegung gehoert
    # zur einzelnen Linie und darf nicht umsortiert werden.
    paths, done = apply_stitch_style(paths, style, stitch_mm, line_width_mm, density_mm, underlay)
    return _emit_paths(paths, stitch_mm, resample=not done)


# --------------------------------------------------------------------------
# Methode 3: Mittellinie (Skelett + Pfadverfolgung)
# --------------------------------------------------------------------------

def _trace_skeleton(skel: np.ndarray) -> list[list[tuple[int, int]]]:
    pts = {(int(r), int(c)) for r, c in np.argwhere(skel)}
    neighbors_of: dict[tuple[int, int], list[tuple[int, int]]] = {}
    for (r, c) in pts:
        neighbors_of[(r, c)] = [
            (r + dr, c + dc)
            for dr in (-1, 0, 1)
            for dc in (-1, 0, 1)
            if (dr or dc) and (r + dr, c + dc) in pts
        ]

    visited: set[tuple[int, int]] = set()

    def walk(start: tuple[int, int], first: tuple[int, int]) -> list[tuple[int, int]]:
        path = [start, first]
        visited.add(start)
        visited.add(first)
        prev, cur = start, first
        while True:
            candidates = [n for n in neighbors_of[cur] if n != prev and n not in visited]
            if not candidates:
                break
            nxt = candidates[0]
            path.append(nxt)
            visited.add(nxt)
            prev, cur = cur, nxt
        return path

    paths: list[list[tuple[int, int]]] = []
    endpoints = [p for p in pts if len(neighbors_of[p]) == 1]
    for ep in endpoints:
        if ep in visited:
            continue
        candidates = [n for n in neighbors_of[ep] if n not in visited]
        if candidates:
            paths.append(walk(ep, candidates[0]))
        else:
            visited.add(ep)

    def aeste_ab(quelle: list[tuple[int, int]]) -> None:
        """Aeste, die an schon verfolgten Pixeln haengen, VON DORT aus
        verfolgen. Frueher begann Phase 2 an einem beliebigen Pixel mitten in
        einem Ast zwischen zwei Kreuzungen, lief nur in eine Richtung und
        liess den Rest fuer weitere Zufallsstarts liegen - die Bruchstuecke
        fielen dann als "Splitter" weg (Luecken in Querbalken und Sprossen).
        Jetzt wird ein solcher Ast in einem Stueck verfolgt und beginnt am
        Kreuzungspixel, schliesst also an."""
        stapel = list(quelle)
        while stapel:
            p = stapel.pop()
            for n in neighbors_of[p]:
                if n not in visited:
                    neu = walk(p, n)
                    paths.append(neu)
                    stapel.extend(neu)

    aeste_ab([p for path in paths for p in path])

    # Was jetzt noch uebrig ist, sind Schleifen ohne Endpunkt (z.B. ein Ring).
    # `rest` wird nicht bei jeder Runde neu als pts - visited gebildet (das
    # war quadratisch), schon verfolgte Pixel werden beim Herausnehmen
    # uebersprungen.
    rest = pts - visited
    while rest:
        start = rest.pop()
        if start in visited:
            continue
        nbrs = [n for n in neighbors_of[start] if n not in visited]
        if not nbrs:
            visited.add(start)
            continue
        neu = walk(start, nbrs[0])
        paths.append(neu)
        aeste_ab(neu)

    return paths


def _centerline_stitches(mask: np.ndarray, mm_per_px: float, stitch_mm: float, optimize_order: bool = True,
                         style: str = "single", line_width_mm: float = 0.0,
                         density_mm: float = 0.4, underlay: bool = False,
                         melde: Optional[Progress] = None,
                         geom: Optional[linegeom.LineGeom] = None) -> list[tuple[float, float, str]]:
    melde = melde or (lambda *_a, **_k: None)
    melde("Mittellinie wird gebildet")
    skel = skeletonize(mask)
    if not skel.any():
        return []
    if geom is not None:
        return _centerline_bildgetreu(skel, mask, mm_per_px, stitch_mm, optimize_order, style,
                                      line_width_mm, density_mm, underlay, melde, geom)
    paths = []
    for path in _trace_skeleton(skel):
        if len(path) < 2:
            continue
        paths.append([_to_mm(c, r, mask.shape, mm_per_px) for r, c in path])
    # Skelett-Stummel (typisch an Verzweigungen) kosten je zwei Spruenge und
    # bringen kaum Naht - dieselbe Abwaegung wie bei den Konturen.
    paths = drop_tiny_paths(paths, 2.0 * stitch_mm)
    if optimize_order:
        melde(f"Reihenfolge wird optimiert ({len(paths)} Aeste)")
        paths = _order_paths(paths)
    melde("Stichart wird angewendet")
    paths, done = apply_stitch_style(paths, style, stitch_mm, line_width_mm, density_mm, underlay)
    return _emit_paths(paths, stitch_mm, resample=not done)


# --------------------------------------------------------------------------
# Methode 4: One-Line-Art (eine durchgehende Linie, Kreuzungen bleiben Kreuzungen)
# --------------------------------------------------------------------------

def _skeleton_graph(skel: np.ndarray) -> tuple[list[list[tuple[int, int]]], dict]:
    """Zerlegt ein Skelett sauber in Aeste ZWISCHEN Verzweigungen.

    Anders als _trace_skeleton, das an einer Verzweigung einfach
    weiterlaeuft und dabei zufaellig einen der Zweige waehlt. Fuer
    One-Line-Art ist genau diese Stelle entscheidend: dort kreuzt sich die
    gezeichnete Linie selbst, und welche zwei Zweige zusammengehoeren,
    entscheidet sich erst danach ueber die Richtung.

    Rueckgabe: (Aeste als Pixelfolgen, Knoten-Zuordnung Pixel -> Knoten-ID).
    """
    pts = {(int(r), int(c)) for r, c in np.argwhere(skel)}
    nbrs: dict[tuple[int, int], list[tuple[int, int]]] = {}
    for (r, c) in pts:
        nbrs[(r, c)] = [(r + dr, c + dc)
                        for dr in (-1, 0, 1) for dc in (-1, 0, 1)
                        if (dr or dc) and (r + dr, c + dc) in pts]

    besondere = {p for p in pts if len(nbrs[p]) != 2}

    # Benachbarte Verzweigungspixel gehoeren zu EINER Kreuzung - sonst
    # entstuenden dort mehrere Mini-Aeste von je einem Pixel Laenge.
    knoten_id: dict[tuple[int, int], int] = {}
    naechste = 0
    for p in besondere:
        if p in knoten_id:
            continue
        stapel, gruppe = [p], []
        knoten_id[p] = naechste
        while stapel:
            q = stapel.pop()
            gruppe.append(q)
            for n in nbrs[q]:
                if n in besondere and n not in knoten_id:
                    knoten_id[n] = naechste
                    stapel.append(n)
        naechste += 1

    aeste: list[list[tuple[int, int]]] = []
    benutzt: set[frozenset] = set()
    for start in sorted(knoten_id, key=lambda p: (p[0], p[1])):
        for erst in nbrs[start]:
            if erst in knoten_id:
                continue
            if frozenset((start, erst)) in benutzt:
                continue
            weg = [start, erst]
            benutzt.add(frozenset((start, erst)))
            prev, cur = start, erst
            while cur not in knoten_id:
                weiter = [n for n in nbrs[cur] if n != prev]
                if not weiter:
                    break
                nxt = weiter[0]
                benutzt.add(frozenset((cur, nxt)))
                weg.append(nxt)
                prev, cur = cur, nxt
            aeste.append(weg)

    # Reine Schleifen ohne jede Verzweigung (z.B. ein freistehender Kreis)
    erledigt = {p for weg in aeste for p in weg}
    rest = pts - erledigt
    while rest:
        start = next(iter(rest))
        weg = [start]
        prev, cur = None, start
        while True:
            weiter = [n for n in nbrs[cur] if n != prev and n in rest and n not in weg]
            if not weiter:
                break
            cur, prev = weiter[0], cur
            weg.append(cur)
        if len(weg) > 1:
            weg.append(weg[0])          # Schleife schliessen
            aeste.append(weg)
        rest -= set(weg)

    return aeste, knoten_id


def _richtung(weg: list[tuple[int, int]], am_anfang: bool, fenster: int = 6) -> tuple[float, float]:
    """Richtung, in der ein Ast von seinem Ende weglaeuft (normiert)."""
    if am_anfang:
        a, b = weg[0], weg[min(len(weg) - 1, fenster)]
    else:
        a, b = weg[-1], weg[max(0, len(weg) - 1 - fenster)]
    dr, dc = b[0] - a[0], b[1] - a[1]
    laenge = math.hypot(dr, dc) or 1.0
    return (dr / laenge, dc / laenge)


def _paare_an_kreuzungen(aeste, knoten_id) -> list[list[tuple[int, int]]]:
    """Fuehrt an jeder Kreuzung die Aeste zusammen, die GERADEAUS weitergehen.

    Das ist der eigentliche Kern des Verfahrens. Eine One-Line-Zeichnung
    kreuzt sich selbst; im Skelett sieht so eine Stelle aus wie eine
    Verzweigung mit vier Armen. Verbindet man dort die falschen zwei Arme,
    wird aus einer sauber durchgezogenen Linie ein Knick - der Rahmen muss
    abrupt umkehren, und bei dicker Naht sieht man es sofort.

    Richtig ist der Arm mit der aehnlichsten Richtung: die gezeichnete Linie
    laeuft durch die Kreuzung hindurch, nicht um die Ecke.
    """
    enden: dict[int, list[tuple[int, bool]]] = defaultdict(list)
    for i, weg in enumerate(aeste):
        if weg[0] in knoten_id:
            enden[knoten_id[weg[0]]].append((i, True))
        if weg[-1] in knoten_id:
            enden[knoten_id[weg[-1]]].append((i, False))

    partner: dict[tuple[int, bool], tuple[int, bool]] = {}
    for _kid, liste in enden.items():
        if len(liste) < 2:
            continue
        richtungen = {e: _richtung(aeste[e[0]], e[1]) for e in liste}
        offen = list(liste)
        while len(offen) >= 2:
            bestes, bester_wert = None, -2.0
            for a in range(len(offen)):
                for b in range(a + 1, len(offen)):
                    ra, rb = richtungen[offen[a]], richtungen[offen[b]]
                    # Beide zeigen VOM Knoten weg: geradeaus heisst, sie
                    # zeigen einander entgegen -> Skalarprodukt nahe -1.
                    wert = -(ra[0] * rb[0] + ra[1] * rb[1])
                    if wert > bester_wert:
                        bester_wert, bestes = wert, (offen[a], offen[b])
            if bestes is None or bester_wert < 0.3:
                break                   # eher eine echte Ecke als eine Kreuzung
            partner[bestes[0]] = bestes[1]
            partner[bestes[1]] = bestes[0]
            offen.remove(bestes[0])
            offen.remove(bestes[1])

    # Aeste entlang der Paarungen zu langen Zuegen verketten
    verbraucht: set[int] = set()
    zuege: list[list[tuple[int, int]]] = []
    for i in range(len(aeste)):
        if i in verbraucht:
            continue
        verbraucht.add(i)
        zug = list(aeste[i])
        # nach vorne
        ende = (i, False)
        while ende in partner:
            j, am_anfang = partner[ende]
            if j in verbraucht:
                break
            verbraucht.add(j)
            teil = list(aeste[j]) if am_anfang else list(reversed(aeste[j]))
            zug.extend(teil[1:] if teil and teil[0] == zug[-1] else teil)
            ende = (j, not am_anfang)
        # nach hinten
        anfang = (i, True)
        while anfang in partner:
            j, am_anfang = partner[anfang]
            if j in verbraucht:
                break
            verbraucht.add(j)
            teil = list(reversed(aeste[j])) if am_anfang else list(aeste[j])
            zug = (teil[:-1] if teil and teil[-1] == zug[0] else teil) + zug
            anfang = (j, not am_anfang)
        zuege.append(zug)
    return zuege


def _oneline_stitches(mask: np.ndarray, mm_per_px: float, stitch_mm: float,
                      style: str = "single", line_width_mm: float = 0.0,
                      density_mm: float = 0.4, underlay: bool = False,
                      max_move_mm: Optional[float] = None,
                      melde: Optional[Progress] = None,
                      geom: Optional[linegeom.LineGeom] = None) -> list[tuple[float, float, str]]:
    """Fuer Zeichnungen, die aus EINER durchgehenden Linie bestehen.

    Drei Schritte, die "Mittellinie" so nicht macht:

    1. Das Skelett wird sauber an den Verzweigungen zerlegt.
    2. An jeder Kreuzung werden die Arme wieder zusammengefuehrt, die
       geradeaus weitergehen - damit ist die urspruenglich gezeichnete Linie
       wiederhergestellt statt in vier Stummel zerfallen.
    3. Was danach noch getrennt ist, wird ueber einen Eulerweg zu einem Zug
       verbunden: lieber eine Strecke ein zweites Mal naehen als einen
       Sprungfaden quer durchs Motiv.
    """
    from . import optimize as _opt          # spaet, um Ringimporte zu vermeiden

    melde = melde or (lambda *_a, **_k: None)
    melde("Skelett wird gebildet")
    skel = skeletonize(mask)
    if not skel.any():
        return []
    melde("Aeste werden verfolgt")
    aeste, knoten = _skeleton_graph(skel)
    melde(f"Kreuzungen werden verbunden ({len(aeste)} Aeste)")
    zuege = _paare_an_kreuzungen(aeste, knoten)
    if geom is not None:
        return _oneline_bildgetreu(mask, zuege, knoten, mm_per_px, stitch_mm, style, line_width_mm,
                                   density_mm, underlay, max_move_mm, melde, geom)

    paths = [[_to_mm(c, r, mask.shape, mm_per_px) for r, c in z]
             for z in zuege if len(z) >= 2]
    paths = drop_tiny_paths(paths, 2.0 * stitch_mm)
    if not paths:
        return []

    # Eulerweg ueber die Zuege. Die Toleranz orientiert sich an der
    # Stichlaenge: Skelettaeste treffen sich pixelgenau, nach dem Umrechnen
    # in Millimeter bleibt ein kleiner Rest.
    roh = Pattern(name="oneline", stitches=[
        s for p in paths
        for s in ([Stitch(p[0][0], p[0][1], JUMP)] + [Stitch(x, y, STITCH) for x, y in p[1:]])
    ])
    melde(f"Eulerweg wird gesucht ({len(paths)} Zuege)")
    verbunden, _info = _opt.single_stroke(
        roh, snap_mm=max(1.5 * mm_per_px, 0.5), max_move_mm=max_move_mm,
        progress=melde)

    zusammen: list[list[tuple[float, float]]] = []
    for s in verbunden.stitches:
        if s.cmd == JUMP or not zusammen:
            zusammen.append([(s.x_mm, s.y_mm)])
        else:
            zusammen[-1].append((s.x_mm, s.y_mm))

    melde("Stichart wird angewendet")
    zusammen, done = apply_stitch_style(zusammen, style, stitch_mm, line_width_mm,
                                        density_mm, underlay)
    return _emit_paths(zusammen, stitch_mm, resample=not done)


# --------------------------------------------------------------------------
# Bildgetreue Linien (Geometrie in linegeom.py)
# --------------------------------------------------------------------------
# Die drei Linienverfahren behalten ihre Pfadauswahl (welche Konturen, welche
# Skelettaeste, welcher Eulerweg) exakt bei - nur die Lage der Linien kommt
# aus dem Graubild und die Einstiche werden auf Ecken verankert.

def _outline_bildgetreu(mask, mm_per_px, stitch_mm, bin_paths, optimize_order, style,
                        line_width_mm, density_mm, underlay, melde, geom):
    contours = find_contours(geom.field, level=0.0)
    # Gleiches Vorzeichenmuster wie die Maske -> dieselben Konturen in derselben
    # Reihenfolge. Welche wegfallen (kuerzer als zwei Stiche), entscheiden die
    # bisherigen Treppen-Laengen: genau dieselbe Auswahl wie ohne Haken.
    gleich = len(contours) == len(bin_paths)
    dense, anker = [], set()
    for i, c in enumerate(contours):
        if gleich and not _lang_genug(bin_paths[i], 2.0 * stitch_mm):
            continue
        xy = np.column_stack([c[:, 1] - geom.pad, c[:, 0] - geom.pad])
        closed = len(xy) > 3 and np.allclose(xy[0], xy[-1])
        D, anc, closed = linegeom.straighten(xy, closed, geom, extra_round=geom.sigma)
        if len(D) < 2:
            continue
        Dm = linegeom.px_to_mm(D, mask.shape, mm_per_px)
        if closed:
            Dm[-1] = Dm[0]
        pfad = [tuple(p) for p in Dm.tolist()]
        if not gleich and not _lang_genug(pfad, 2.0 * stitch_mm):
            continue
        dense.append(pfad)
        anker.update(pfad[i] for i in anc)
    return _linien_ausgeben(dense, anker, stitch_mm, optimize_order, style, line_width_mm,
                            density_mm, underlay, melde, geom.prm, "Umrisse")


def _centerline_bildgetreu(skel, mask, mm_per_px, stitch_mm, optimize_order, style,
                           line_width_mm, density_mm, underlay, melde, geom):
    from scipy.ndimage import distance_transform_edt

    edt = distance_transform_edt(mask)
    dense, anker = [], set()
    for kette in _trace_skeleton(skel):
        if len(kette) < 2:
            continue
        # dieselbe Laengenpruefung wie ohne Haken (auf der Pixelkette)
        if not _lang_genug([_to_mm(c, r, mask.shape, mm_per_px) for r, c in kette], 2.0 * stitch_mm):
            continue
        D, anc, closed = linegeom.chain_to_dense(kette, geom, edt)
        if len(D) < 2:
            continue
        Dm = linegeom.px_to_mm(D, mask.shape, mm_per_px)
        if closed:
            Dm[-1] = Dm[0]
        pfad = [tuple(p) for p in Dm.tolist()]
        dense.append(pfad)
        anker.update(pfad[i] for i in anc)
    return _linien_ausgeben(dense, anker, stitch_mm, optimize_order, style, line_width_mm,
                            density_mm, underlay, melde, geom.prm, "Aeste")


def _oneline_bildgetreu(mask, zuege, knoten, mm_per_px, stitch_mm, style, line_width_mm,
                        density_mm, underlay, max_move_mm, melde, geom):
    """Der Eulerweg wird wie bisher auf den ROHEN Pixelketten gesucht (gleicher
    Graph, gleiche doppelt genaehten Strecken, gleiche Spruenge) und erst danach
    Schritt fuer Schritt auf die geglaetteten Linien uebertragen."""
    from scipy.ndimage import distance_transform_edt

    from . import optimize as _opt

    roh_pfade, ketten = [], []
    for z in zuege:
        if len(z) < 2:
            continue
        p = [_to_mm(c, r, mask.shape, mm_per_px) for r, c in z]
        if _lang_genug(p, 2.0 * stitch_mm):     # == drop_tiny_paths
            roh_pfade.append(p)
            ketten.append(z)
    if not roh_pfade:
        return []
    roh = Pattern(name="oneline", stitches=[
        s for p in roh_pfade
        for s in ([Stitch(p[0][0], p[0][1], JUMP)] + [Stitch(x, y, STITCH) for x, y in p[1:]])
    ])
    melde(f"Eulerweg wird gesucht ({len(roh_pfade)} Zuege)")
    verbunden, _info = _opt.single_stroke(
        roh, snap_mm=max(1.5 * mm_per_px, 0.5), max_move_mm=max_move_mm, progress=melde)

    melde("Linien werden an das Bild angepasst")
    edt = distance_transform_edt(mask)
    dense, geschlossen = [], []
    for z in ketten:
        D, _anc, closed = linegeom.chain_to_dense(z, geom, edt, allow_close=False)
        D = np.asarray(D, float).reshape(-1, 2)
        if len(D) < 2:                         # entartet: Pixelkette behalten
            D, closed = np.array([(c, r) for r, c in z], float), False
        if closed and len(D) > 3:
            # Schleife: dort beginnen, wo die Pixelkette beginnt, gleiche Richtung
            x0 = np.array([z[0][1], z[0][0]], float)
            x1 = np.array([z[min(3, len(z) - 1)][1], z[min(3, len(z) - 1)][0]], float)
            B = np.roll(D[:-1], -int(np.argmin(np.hypot(*(D[:-1] - x0).T))), axis=0)
            k3 = min(len(B) - 1, 6)
            if np.hypot(*(B[-k3] - x1)) < np.hypot(*(B[k3] - x1)):
                B = np.vstack([B[:1], B[1:][::-1]])
            D = np.vstack([B, B[:1]])
        dense.append(D)
        geschlossen.append(closed)
    linegeom.snap_junction_ends(list(zip(ketten, geschlossen)), dense, knoten, geom.prm)

    zuege_mm: list[list[tuple[float, float]]] = []
    for s in verbunden.stitches:
        if s.cmd == JUMP or not zuege_mm:
            zuege_mm.append([(s.x_mm, s.y_mm)])
        else:
            zuege_mm[-1].append((s.x_mm, s.y_mm))
    zusammen = linegeom.map_walk_to_smooth(
        zuege_mm, roh_pfade, [linegeom.px_to_mm(D, mask.shape, mm_per_px) for D in dense])

    melde("Stichart wird angewendet")
    if style == "satin" and line_width_mm > 0:
        zz, done = apply_stitch_style(zusammen, style, stitch_mm, line_width_mm, density_mm, underlay)
        return _emit_paths(zz, stitch_mm, resample=not done)
    verbunden_pfade: list[list[tuple[float, float]]] = []
    for p in zusammen:
        if verbunden_pfade and math.dist(verbunden_pfade[-1][-1], p[0]) < 1e-6:
            verbunden_pfade[-1].extend(p[1:])  # derselbe Punkt: ein durchgehender Zug
        else:
            verbunden_pfade.append(list(p))
    nadeln = []
    for p in verbunden_pfade:
        if len(p) < 2:
            nadeln.append(p)
            continue
        Dm = np.asarray(p, float)
        closed = len(Dm) > 3 and bool(np.allclose(Dm[0], Dm[-1]))
        nd = linegeom.place_needles(Dm, [], closed, stitch_mm, geom.prm)
        if len(nd) >= 2:
            if closed and nd[0] != nd[-1]:
                nd[-1] = nd[0]
            nadeln.append(nd)
    return _nadeln_ausgeben(nadeln, style, stitch_mm)


def _linien_ausgeben(dense, anker, stitch_mm, optimize_order, style, line_width_mm,
                     density_mm, underlay, melde, prm, was):
    """Dichte, geglaettete Linien (mm) sortieren und in Einstiche verwandeln.
    anker: Punkte der dichten Linien, die ein Einstich treffen MUSS (Ecken)."""
    paths = dense
    if optimize_order:
        # wie bisher: der Einstieg geschlossener Konturen darf ueberall liegen,
        # die Einstiche werden erst danach gesetzt (Einstieg = Pflichtpunkt)
        melde(f"Reihenfolge wird optimiert ({len(paths)} {was})")
        paths = _order_paths(paths)
    melde("Stichart wird angewendet")
    if style == "satin" and line_width_mm > 0:
        # Satin pendelt um die geglaettete Linie (eigenes Abtasten)
        paths, done = apply_stitch_style(paths, style, stitch_mm, line_width_mm, density_mm, underlay)
        return _emit_paths(paths, stitch_mm, resample=not done)
    # Aufeinanderfolgende Pfade, deren Enden sich fast beruehren (Skelettaeste
    # enden ein Pixel auseinander), in einem Zug naehen - sonst wird die
    # Bruecke ein 0,1-0,3-mm-Winzstich.
    zuege: list[list[tuple[float, float]]] = []
    for p in paths:
        if zuege and len(p) >= 2 and math.dist(zuege[-1][-1], p[0]) <= prm.join_gap_mm:
            zuege[-1] = list(zuege[-1]) + list(p)
        else:
            zuege.append(list(p))
    nadeln = []
    for p in zuege:
        if len(p) < 2:
            continue
        closed = len(p) > 2 and p[0] == p[-1]
        nd = linegeom.place_needles(np.asarray(p, float), [i for i, q in enumerate(p) if q in anker],
                                    closed, stitch_mm, prm)
        if len(nd) < 2:
            continue
        if closed and nd[0] != nd[-1]:
            nd[-1] = nd[0]
        nadeln.append(nd)
    return _nadeln_ausgeben(nadeln, style, stitch_mm)


def _nadeln_ausgeben(nadeln, style, stitch_mm):
    """Fertige Einstiche ausgeben. Dreifachstich aus denselben Einstichen
    (vor, zurueck, vor) - so trifft jeder Durchgang die Ecken."""
    if style == "triple":
        nadeln = [p + p[-2::-1] + p[1:] for p in nadeln if len(p) >= 2]
    return _emit_paths(nadeln, stitch_mm, resample=False)


# --------------------------------------------------------------------------
# Hilfsfunktionen
# --------------------------------------------------------------------------

_MAX_ROTATION_CANDIDATES = 60  # begrenzt die Suche bei sehr detailreichen geschlossenen Konturen
_TWO_OPT_MAX_PASSES = 12
_TWO_OPT_MAX_PATHS = 900  # darueber wird der Verbesserungslauf zu langsam


def _dist(a: tuple[float, float], b: tuple[float, float]) -> float:
    return math.hypot(a[0] - b[0], a[1] - b[1])


def jump_length(ordered: list[list[tuple[float, float]]], start: tuple[float, float] = (0.0, 0.0)) -> float:
    """Gesamte Sprungstrecke einer fertigen Reihenfolge (fuer Tests/Messung)."""
    total = 0.0
    cur = start
    for path in ordered:
        total += _dist(cur, path[0])
        cur = path[-1]
    return total


def _two_opt(seq: list[list[tuple[float, float]]], start: tuple[float, float]) -> list[list[tuple[float, float]]]:
    """Klassische 2-opt-Verbesserung auf der Pfadreihenfolge.

    Greedy-Naechster-Nachbar hat eine bekannte Schwaeche: es bedient alles
    in der Naehe und muss am Ende ein paar sehr weite Spruenge machen, um
    vergessene Bereiche nachzuholen - genau die langen Faeden, die quer
    durchs Motiv laufen. 2-opt dreht ein Teilstueck der Reihenfolge um und
    behaelt die Aenderung, wenn die Sprungstrecke dadurch kuerzer wird.

    Der Trick, der das schnell macht: dreht man das Teilstueck i..j um UND
    jeden Pfad darin, bleiben alle Uebergaenge INNERHALB des Teilstuecks
    gleich lang (aus "Ende k -> Anfang k+1" wird "Ende k+1 -> Anfang k",
    dieselbe Strecke). Es aendern sich nur die beiden Nahtstellen aussen,
    die Bewertung eines Zuges kostet also nur zwei Abstandsberechnungen.
    """
    n = len(seq)
    if n < 3 or n > _TWO_OPT_MAX_PATHS:
        return seq

    for _ in range(_TWO_OPT_MAX_PASSES):
        improved = False
        for i in range(n):
            prev_end = start if i == 0 else seq[i - 1][-1]
            for j in range(i + 1, n):
                nxt = seq[j + 1][0] if j + 1 < n else None
                cur_cost = _dist(prev_end, seq[i][0])
                if nxt is not None:
                    cur_cost += _dist(seq[j][-1], nxt)
                new_cost = _dist(prev_end, seq[j][-1])
                if nxt is not None:
                    new_cost += _dist(seq[i][0], nxt)
                if new_cost + 1e-9 < cur_cost:
                    seq[i:j + 1] = [p[::-1] for p in reversed(seq[i:j + 1])]
                    improved = True
        if not improved:
            break
    return seq


def _refine_closed_entries(
    seq: list[list[tuple[float, float]]], start: tuple[float, float]
) -> list[list[tuple[float, float]]]:
    """Waehlt bei geschlossenen Konturen den Einstiegspunkt neu.

    Nach dem Umsortieren stimmt die im Greedy-Lauf gewaehlte Drehung nicht
    mehr: der Einstieg soll jetzt sowohl nah am Vorgaenger als auch nah am
    Nachfolger liegen (bei einer Schleife ist Einstieg = Ausstieg, ein
    schlecht gewaehlter Punkt kostet also zweimal)."""
    for k, path in enumerate(seq):
        if len(path) < 4 or path[0] != path[-1]:
            continue  # offener Pfad: Ein-/Ausstieg sind die festen Enden
        prev_pt = start if k == 0 else seq[k - 1][-1]
        next_pt = seq[k + 1][0] if k + 1 < len(seq) else None
        body = path[:-1]
        m = len(body)
        stride = max(1, m // _MAX_ROTATION_CANDIDATES)
        best_cost, best_j = math.inf, 0
        for j in range(0, m, stride):
            cost = _dist(body[j], prev_pt)
            if next_pt is not None:
                cost += _dist(body[j], next_pt)
            if cost < best_cost:
                best_cost, best_j = cost, j
        rotated = body[best_j:] + body[:best_j]
        rotated.append(rotated[0])
        seq[k] = rotated
    return seq


STITCH_STYLES = ("single", "triple", "satin")


def apply_stitch_style(
    paths: list[list[tuple[float, float]]],
    style: str,
    stitch_mm: float,
    width_mm: float,
    density_mm: float,
    underlay: bool = False,
) -> tuple[list[list[tuple[float, float]]], bool]:
    """Macht aus den Mittellinien die tatsaechlich zu naehende Punktfolge.

    single  Eine Naht entlang der Linie - so duenn wie der Faden.
    triple  Dieselbe Bahn dreimal (vor, zurueck, vor). Die Linie wird
            kraeftiger und deckender, aber nicht wirklich breiter. Alle
            Bewegungen bleiben klein, das ist mechanisch das Schonendste.
    satin   Die Nadel pendelt quer zur Linie und rueckt dabei jeweils ein
            kleines Stueck vor - das Standardverfahren fuer dicke Schrift
            und Konturen. Ergibt eine wirklich geschlossene, breite Naht,
            OHNE das Motiv mehrfach zu umlaufen.

    Rueckgabe: (Pfade, ob sie bereits die endgueltigen Stiche sind).
    Bei triple/satin liegen die Punkte schon exakt so, wie genaeht werden
    soll - sie duerfen danach NICHT noch einmal abgetastet werden, sonst
    wuerde genau das Pendeln wieder herausgerechnet.
    """
    if style == "triple":
        out = []
        for path in paths:
            p = _resample_polyline(path, stitch_mm)
            if len(p) < 2:
                continue
            # vor, zurueck, vor - ohne den Wendepunkt doppelt zu setzen
            out.append(p + p[-2::-1] + p[1:])
        return out, True

    if style == "satin" and width_mm > 0:
        half = width_mm / 2.0
        step = max(0.05, density_mm)
        out = []
        for path in paths:
            spine = _resample_polyline(path, step)
            if len(spine) < 2:
                continue
            normals = _path_normals(spine)
            zig: list[tuple[float, float]] = []

            # Unterlage: erst eine Mittellinie hin, dann ein lockerer
            # Zickzack zurueck. Ohne sie sinkt die Decknaht in den Stoff und
            # wirkt duenn, egal wie breit sie gerechnet ist - deshalb naeht
            # jede kommerzielle Maschine sie mit. Sie laeuft VOR der
            # Decknaht und endet wieder am Anfang, erzeugt also keinen
            # zusaetzlichen Sprung.
            if underlay:
                grob = _resample_polyline(path, max(step * 3, 1.0))
                zig.extend(grob)
                gn = _path_normals(grob)
                inner = half * 0.55   # schmaler als die Decknaht, bleibt verdeckt
                for i in range(len(grob) - 1, -1, -1):
                    (x, y), (nx, ny) = grob[i], gn[i]
                    s = inner if i % 2 == 0 else -inner
                    zig.append((x + nx * s, y + ny * s))

            for i, ((x, y), (nx, ny)) in enumerate(zip(spine, normals)):
                s = half if i % 2 == 0 else -half
                zig.append((x + nx * s, y + ny * s))
            out.append(zig)
        return out, True

    return paths, False


def _path_normals(path: list[tuple[float, float]]) -> list[tuple[float, float]]:
    """Einheitsnormale je Punkt, aus der Richtung der angrenzenden Segmente.

    Bei deckungsgleichen Nachbarpunkten (entsteht durch Rundung am Pfadende)
    ist die Richtung unbestimmt - dann gilt die letzte gueltige Normale
    weiter. Sonst haette dort ein Satinstich die Breite null und saesse
    mitten auf der Linie statt am Rand.
    """
    n = len(path)
    normals: list[tuple[float, float]] = []
    last = (0.0, 0.0)
    for i in range(n):
        ax, ay = path[max(0, i - 1)]
        bx, by = path[min(n - 1, i + 1)]
        dx, dy = bx - ax, by - ay
        length = math.hypot(dx, dy)
        if length >= 1e-9:
            last = (-dy / length, dx / length)
        normals.append(last)
    # Falls der Pfadanfang selbst entartet war, ist die erste Normale noch
    # (0,0) - dann von hinten her die erste gueltige uebernehmen.
    if normals and normals[0] == (0.0, 0.0):
        first_valid = next((v for v in normals if v != (0.0, 0.0)), (0.0, 1.0))
        for i, v in enumerate(normals):
            if v != (0.0, 0.0):
                break
            normals[i] = first_valid
    return normals


def drop_tiny_paths(
    paths: list[list[tuple[float, float]]], min_length_mm: float
) -> list[list[tuple[float, float]]]:
    """Wirft Pfade weg, die kuerzer als min_length_mm sind.

    Solche Splitter kosten je einen Sprung hin und einen zurueck, tragen
    aber kaum Naht bei - sie sind der schlechteste Tausch, den es gibt."""
    if min_length_mm <= 0:
        return paths
    return [path for path in paths if _lang_genug(path, min_length_mm)]


def _lang_genug(path: list[tuple[float, float]], min_length_mm: float) -> bool:
    return sum(_dist(a, b) for a, b in zip(path, path[1:])) >= min_length_mm


def paths_center(paths: list[list[tuple[float, float]]]) -> tuple[float, float]:
    """Mitte der Bounding-Box aller Pfade.

    Das ist der Punkt, an dem der Rahmen steht, wenn der erste Stich kommt:
    transform.fit_pattern() zentriert das Muster auf seine Bounding-Box, und
    jeder Auftrag faehrt zuerst auf das vermessene Zentrum (machine.center()).
    """
    xs = [x for p in paths for x, _ in p]
    ys = [y for p in paths for _, y in p]
    if not xs:
        return (0.0, 0.0)
    return ((min(xs) + max(xs)) / 2.0, (min(ys) + max(ys)) / 2.0)


def _order_paths(
    paths: list[list[tuple[float, float]]], start: Optional[tuple[float, float]] = None
) -> list[list[tuple[float, float]]]:
    """Bringt Konturen/Skelett-Aeste in eine Reihenfolge mit kurzen Spruengen.

    Drei Stufen: erst Greedy-Naechster-Nachbar als Startloesung, dann ein
    2-opt-Verbesserungslauf gegen dessen typische Schwaeche (wenige, dafuer
    sehr lange Spruenge am Ende), zuletzt ein Feinschliff der Einstiegs-
    punkte auf geschlossenen Konturen.

    Diese Naehmaschine hat keinen Fadenabschneider (siehe pattern.py) - jeder
    Sprung bleibt als sichtbarer Faden auf dem Stoff liegen und muss von Hand
    geschnitten werden. Urspruenglich wurden die Konturen einfach in
    Bild-Scan-Reihenfolge genaeht, was lange kreuzende Faeden erzeugte.

    start ist der Punkt, an dem der Rahmen VOR dem ersten Stich steht.
    Standard ist die Mitte des Motivs - nicht (0,0): die Bildkoordinaten aus
    _to_mm() beginnen in der linken unteren Bildecke, ein fester Nullpunkt
    haette die Suche also dort starten lassen und als ersten Weg regelmaessig
    eine lange Diagonale quer durchs Motiv erzeugt."""
    if start is None:
        start = paths_center(paths)
    closed = [len(p) > 2 and p[0] == p[-1] for p in paths]
    remaining = list(range(len(paths)))
    ordered: list[list[tuple[float, float]]] = []
    cur = start

    while remaining:
        best_idx = -1
        best_variant: tuple[str, int | bool] = ("open", False)
        best_d = math.inf
        for ri in remaining:
            path = paths[ri]
            if closed[ri]:
                body = path[:-1]
                n = len(body)
                stride = max(1, n // _MAX_ROTATION_CANDIDATES)
                for j in range(0, n, stride):
                    d = math.hypot(body[j][0] - cur[0], body[j][1] - cur[1])
                    if d < best_d:
                        best_d, best_idx, best_variant = d, ri, ("closed", j)
            else:
                d0 = math.hypot(path[0][0] - cur[0], path[0][1] - cur[1])
                if d0 < best_d:
                    best_d, best_idx, best_variant = d0, ri, ("open", False)
                d1 = math.hypot(path[-1][0] - cur[0], path[-1][1] - cur[1])
                if d1 < best_d:
                    best_d, best_idx, best_variant = d1, ri, ("open", True)

        remaining.remove(best_idx)
        path = paths[best_idx]
        kind, val = best_variant
        if kind == "closed":
            body = path[:-1]
            j = int(val)
            rotated = body[j:] + body[:j]
            rotated.append(rotated[0])
            ordered.append(rotated)
            cur = rotated[0]
        else:
            if val:
                path = list(reversed(path))
            ordered.append(path)
            cur = path[-1]

    ordered = _two_opt(ordered, start)
    return _refine_closed_entries(ordered, start)


def _to_mm(col: float, row: float, shape: tuple[int, int], mm_per_px: float) -> tuple[float, float]:
    h, _w = shape
    # Bildzeile 0 (oben) -> groesstes y_mm, damit die Vorschau/das Muster so
    # "herum" liegt wie das Ausgangsbild und nicht auf dem Kopf.
    return col * mm_per_px, (h - 1 - row) * mm_per_px


def _resample_polyline(points: list[tuple[float, float]], spacing: float) -> list[tuple[float, float]]:
    if len(points) < 2:
        return points
    out = [points[0]]
    acc = 0.0
    for (x0, y0), (x1, y1) in zip(points, points[1:]):
        seg_len = math.hypot(x1 - x0, y1 - y0)
        if seg_len == 0:
            continue
        pos = 0.0
        while acc + (seg_len - pos) >= spacing:
            pos += spacing - acc
            t = pos / seg_len
            out.append((x0 + (x1 - x0) * t, y0 + (y1 - y0) * t))
            acc = 0.0
        acc += seg_len - pos
    if out[-1] != points[-1]:
        out.append(points[-1])
    return out
