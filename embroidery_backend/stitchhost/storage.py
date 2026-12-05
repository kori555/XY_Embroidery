"""Einfache JSON-Persistenz fuer Rahmen-Presets und einen laufenden Auftrag.

Kein Datenbankserver noetig - die Datenmengen sind winzig (ein paar KB bis
niedrige MB fuer die Stichliste eines Auftrags).
"""
from __future__ import annotations

import json
import os
import threading
from pathlib import Path
from typing import Any, Optional

DATA_DIR = Path(__file__).parent / "data"
HOOPS_FILE = DATA_DIR / "hoops.json"
JOB_FILE = DATA_DIR / "job_state.json"
SETTINGS_FILE = DATA_DIR / "settings.json"

# Der Auftragsfortschritt wird aus MEHREREN Threads geschrieben: der
# Feeder-Thread meldet laufend Fortschritt, gleichzeitig kann ein
# HTTP-Request (Start/Pause/Bearbeiten) ueber feeder._emit() denselben Weg
# ausloesen. Ohne Sperre schrieben beide in DIESELBE temporaere Datei, der
# erste benannte sie um - und der zweite lief in ein FileNotFoundError.
_job_lock = threading.Lock()


def _ensure_dir() -> None:
    DATA_DIR.mkdir(exist_ok=True)


def load_hoops() -> list[dict[str, Any]]:
    if not HOOPS_FILE.exists():
        return []
    try:
        return json.loads(HOOPS_FILE.read_text())
    except (json.JSONDecodeError, OSError):
        return []


def save_hoops(hoops: list[dict[str, Any]]) -> None:
    _ensure_dir()
    HOOPS_FILE.write_text(json.dumps(hoops, indent=2))


def load_job() -> Optional[dict[str, Any]]:
    if not JOB_FILE.exists():
        return None
    try:
        return json.loads(JOB_FILE.read_text())
    except (json.JSONDecodeError, OSError):
        return None


def save_job(state: dict[str, Any]) -> None:
    with _job_lock:
        _ensure_dir()
        # Eigener Dateiname je Schreibvorgang: selbst wenn doch einmal zwei
        # Schreiber zusammentreffen, raeumt keiner dem anderen die Datei weg.
        tmp = DATA_DIR / f"job_state.{os.getpid()}.{threading.get_ident()}.tmp"
        try:
            tmp.write_text(json.dumps(state))
            tmp.replace(JOB_FILE)  # atomar: ein Absturz mitten im Schreiben zerstoert die Datei nicht
        except OSError:
            tmp.unlink(missing_ok=True)
            raise


def clear_job() -> None:
    with _job_lock:
        JOB_FILE.unlink(missing_ok=True)


PATTERN_DIR = DATA_DIR / "muster"


def _pattern_path(name: str) -> Path:
    """Dateiname aus einem Anzeigenamen - bewusst streng gefiltert, damit
    ein Name wie '../settings' nicht aus dem Ordner ausbricht."""
    safe = "".join(c for c in name if c.isalnum() or c in " _-").strip()
    if not safe:
        raise ValueError("Ungueltiger Name")
    return PATTERN_DIR / f"{safe}.json"


def list_patterns() -> list[dict[str, Any]]:
    if not PATTERN_DIR.exists():
        return []
    out = []
    for f in sorted(PATTERN_DIR.glob("*.json")):
        try:
            data = json.loads(f.read_text())
            out.append({
                "name": data.get("name", f.stem),
                # Eindeutiger Schluessel fuer Laden/Loeschen (= Dateiname).
                "id": f.stem,
                "stitches": len(data.get("stitches", [])),
                "saved_at": data.get("saved_at", ""),
                "part_of": data.get("part_of"),
            })
        except (json.JSONDecodeError, OSError):
            continue
    return out


def save_pattern(name: str, stitches: list[tuple[float, float, str]],
                 base_bounds: Optional[tuple[float, float, float, float]] = None,
                 part_of: Optional[str] = None, generated: bool = False) -> str:
    """Muster ablegen.

    base_bounds ist die Bezugsflaeche, auf die skaliert und zentriert werden
    soll. Fuer ein Teilstueck ist das die Bounding-Box des GANZEN Musters,
    nicht die des Teils: sonst wuerde der zweite Stickgang den herausgeloesten
    Teil auf die volle Rahmenbreite aufziehen und mittig setzen - er laege
    dann voellig woanders als beim ersten Gang.
    """
    PATTERN_DIR.mkdir(parents=True, exist_ok=True)
    path = _pattern_path(name)
    # Anfuehrungszeichen und spitze Klammern im ANZEIGENAMEN brachen die
    # Auswahlliste der Oberflaeche (value="..." abgeschnitten -> ein anderes
    # Muster wurde geladen). Der Dateiname filtert sie ohnehin heraus.
    name = name.replace('"', "'").replace("<", "").replace(">", "")
    path.write_text(json.dumps({
        "name": name,
        "saved_at": __import__("time").strftime("%Y-%m-%d %H:%M"),
        "stitches": stitches,
        "base_bounds": list(base_bounds) if base_bounds else None,
        "part_of": part_of,
        # Selbst erzeugt (PNG/SVG): bekommt beim Sticken die Vernaehstiche des
        # Hosts, eine Stickdatei nicht (sie bringt eigene mit).
        "generated": bool(generated),
        # Koordinaten mit y nach OBEN. Fehlt das Feld (aeltere Dateien), kam
        # ein Stickdatei-Muster noch mit y nach unten an - siehe
        # load_pattern_file.
        "y_up": True,
    }))
    return path.stem


def pattern_exists(name: str) -> bool:
    """Gibt es schon ein gespeichertes Muster, das unter diesem Namen
    ueberschrieben wuerde? (ValueError bei ungueltigem Namen)"""
    return _pattern_path(name).exists()


def load_pattern_file(name: str) -> Optional[dict[str, Any]]:
    path = _pattern_path(name)
    if not path.exists():
        return None
    try:
        data = json.loads(path.read_text())
    except (json.JSONDecodeError, OSError):
        return None
    return _y_nach_oben(data)


def _y_nach_oben(data: dict[str, Any]) -> dict[str, Any]:
    """Aeltere Musterdateien aus Stickdateien (generated=False, ohne y_up)
    stammen aus der Zeit, als Stickdateien mit y nach UNTEN geladen wurden.
    Einmal beim Laden spiegeln, damit sie zu frisch geladenen Dateien und zu
    PNG/SVG-Mustern passen. Selbst erzeugte Muster waren schon y nach oben.

    Ganz alte Dateien kennen nicht einmal das Feld "generated". Dann
    entscheidet das Raster: Stickdateien liegen auf 0.1 mm genau (DST-
    Einheit), PNG/SVG-Muster praktisch nie."""
    if not isinstance(data, dict) or data.get("y_up") or data.get("generated"):
        return data
    try:
        if "generated" not in data and not _aus_stickdatei(data.get("stitches", [])):
            return data
        data["stitches"] = [[r[0], -float(r[1]), *r[2:]] for r in data.get("stitches", [])]
        bb = data.get("base_bounds")
        if bb and len(bb) == 4:
            data["base_bounds"] = [bb[0], -float(bb[3]), bb[2], -float(bb[1])]
    except (TypeError, ValueError, IndexError):
        return data
    data["y_up"] = True
    return data


def _aus_stickdatei(rows: list) -> bool:
    pos = [r for r in rows if len(r) >= 3 and r[2] in ("STITCH", "JUMP")]
    if not pos:
        return False
    auf_raster = sum(1 for r in pos
                     if abs(r[0] * 10 - round(r[0] * 10)) < 1e-6 and abs(r[1] * 10 - round(r[1] * 10)) < 1e-6)
    return auf_raster >= 0.9 * len(pos)


def delete_pattern(name: str) -> bool:
    path = _pattern_path(name)
    if path.exists():
        path.unlink()
        return True
    return False


def load_settings() -> dict[str, Any]:
    if not SETTINGS_FILE.exists():
        return {}
    try:
        return json.loads(SETTINGS_FILE.read_text())
    except (json.JSONDecodeError, OSError):
        return {}


def save_settings(settings: dict[str, Any]) -> None:
    _ensure_dir()
    SETTINGS_FILE.write_text(json.dumps(settings, indent=2))
