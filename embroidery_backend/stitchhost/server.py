"""FastAPI-Dashboard: Muster hochladen (oder aus PNG erzeugen), Rahmen
referenzieren, Groesse anpassen, sticken."""
from __future__ import annotations

import asyncio
import json
import math
import tempfile
import threading
import time
from contextlib import asynccontextmanager, contextmanager
from io import BytesIO
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, File, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from PIL import Image

from . import config
from . import erase as erase_mod
from . import jumps as jumps_mod
from . import optimize as optimize_mod
from . import routing as routing_mod
from . import pattern as pattern_mod
from . import png_import
from . import storage
from . import testsquare
from . import transform
from .feeder import FeederStatus, State, StitchFeeder
from .pattern import COLOR_CHANGE as _CC, END as _END, TRIM as _TRIM
from .machine import MachineError, MachineLink, NoHomeRunning


def _apply_persisted_settings() -> None:
    """Persistierte Kalibrierung (falls vorhanden) auf das config-Modul
    anwenden, BEVOR irgendeine Anfrage bedient wird. transform.py/testsquare.py
    loesen config.STEPS_PER_MM erst zur Laufzeit auf (kein Default-Argument-
    Einfrieren mehr), daher wirkt das auch spaeter per /api/settings sofort."""
    settings = storage.load_settings()
    if "steps_per_mm" in settings:
        config.STEPS_PER_MM = float(settings["steps_per_mm"])
    if "max_buffer_ahead" in settings:
        config.MAX_BUFFER_AHEAD = max(1, min(31, int(settings["max_buffer_ahead"])))
    if "tie_stitches" in settings:
        config.TIE_STITCHES = int(settings["tie_stitches"])
    # Zuletzt gemessene Rahmenmaasse: gelten NUR fuer Vorschau und Presets.
    # Sie sagen nichts darueber, wo der Schlitten gerade steht - deshalb
    # bleibt _limits (= "referenziert") bewusst leer, bis HOME gelaufen ist.
    global _known_limits
    if "limit_x_steps" in settings and "limit_y_steps" in settings:
        _known_limits = (int(settings["limit_x_steps"]), int(settings["limit_y_steps"]))


_apply_persisted_settings()

machine = MachineLink()
feeder = StitchFeeder(machine)

_current_pattern: Optional[pattern_mod.Pattern] = None
_png_cache: Optional[bytes] = None
_limits: Optional[tuple[int, int]] = None  # (limitX, limitY) in Steps, aus HOME dieser Sitzung
# Zuletzt gemessene Maasse aus den Einstellungen. Nur fuer Vorschau/Presets -
# sie ersetzen KEIN Homing, denn die Position des Schlittens ist nach einem
# Neustart der Firmware unbekannt.
_known_limits: Optional[tuple[int, int]] = None

# Wo die Mustermitte in Maschinenkoordinaten liegt (Schritte). Normalerweise
# (0,0) = die beim Homing gefundene mechanische Mitte. Wer den Rahmen von Hand
# verschiebt und "Mustermitte hier setzen" drueckt, legt sie woanders hin -
# der eingespannte Stoff sitzt schliesslich selten mittig.
_center_offset: tuple[int, int] = (0, 0)
# Mustermitte, mit der die Stichliste im Feeder gebaut wurde. Der Feeder meldet
# Maschinenkoordinaten (inklusive dieses Versatzes), die Vorschau zeichnet in
# Musterkoordinaten (0,0 = Mustermitte). Fuer den roten Positionspunkt muss der
# Versatz wieder abgezogen werden - und zwar der des LAUFENDEN Auftrags, nicht
# ein spaeter neu gesetzter.
_job_offset: tuple[int, int] = (0, 0)
_subscribers: list[asyncio.Queue] = []
_main_loop: Optional[asyncio.AbstractEventLoop] = None

# Radierer: Verlauf der Stichlisten vor jeder Loeschung, damit "Rueckgaengig"
# und "Alles zuruecknehmen" funktionieren. Index 0 ist immer der Urzustand
# direkt nach dem Laden/Konvertieren.
_erase_history: list[list[pattern_mod.Stitch]] = []
ERASE_HISTORY_MAX = 30
# Parallel dazu: laesst sich dieser Schritt in eine NEUE Umwandlung
# mitnehmen? Gezeichnete Linien und Bereichsfuellungen ja (keep_manual),
# Radieren, Sprunge entfernen, Teilstueck abtrennen usw. nicht. Solange ein
# nicht uebertragbarer Schritt im Verlauf steht, darf eine Parameteraenderung
# nicht stillschweigend neu umwandeln (die Arbeit waere weg).
_history_uebertragbar: list[bool] = [True]

# Von Hand gezeichnete Linien und Bereichsfuellungen. Sie gehoeren nicht zum
# konvertierten Bild und duerfen deshalb eine Neukonvertierung (andere
# Stichart/Breite) ueberleben. Je Eintrag: "step" = Index im Verlauf
# (_erase_history), der sie eingefuegt hat - "Rueckgaengig" nimmt sie damit
# auch hier zurueck (frueher kamen rueckgaengig gemachte Linien bei der
# naechsten Umwandlung wieder); "pts" = Punkte in Musterkoordinaten;
# "bounds" = Bezugsflaeche des Motivs beim Zeichnen (zum Mitskalieren).
_manual_items: list[dict] = []

# Bezugsflaeche eines geladenen TEILSTUECKS: die Bounding-Box des ganzen
# Musters, aus dem es herausgeloest wurde. Damit sitzt der zweite Stickgang
# an genau derselben Stelle wie der erste (siehe _base_bounds).
_forced_base: Optional[tuple[float, float, float, float]] = None

# Original-Import: die geladene Stickdatei wird 1:1 uebernommen - kein
# Massstab, keine Zentrierung auf die Bounding-Box, keine Rahmenverkleinerung.
# Bei fertig digitalisierten Dateien sind Satinbreiten, Fuelldichten und
# Unterlagen fuer genau eine Groesse gerechnet; jede Skalierung zerstoert sie.
# Siehe docs/dst-original-import.md.

# Bezugsflaeche fuer die Platzierung, einmal beim Laden bestimmt.
_anchor_bounds: Optional[tuple[float, float, float, float]] = None

# Woher das aktuelle Muster stammt. Entscheidet, ob Vernaehstiche ergaenzt
# werden: eine Stickdatei bringt ihre eigenen mit, ein selbst erzeugtes
# Muster nicht. Werte: "file", "saved", "saved-gen" (gespeichertes, selbst
# erzeugtes PNG/SVG-Muster), "png", "svg", "test".
_pattern_source: str = "file"

# Rohdaten einer geladenen SVG. Eine andere Groesse heisst bei SVG: die
# Umrisse NEU abtasten - nicht die fertigen Stiche strecken (das wuerde die
# Stichlaenge mit verzerren).
_svg_cache: Optional[bytes] = None

# Fortschritt lang laufender Rechnungen (Bildumwandlung, Sprungvermeidung).
# FastAPI fuehrt normale def-Endpunkte in einem Threadpool aus - deshalb kann
# /api/progress waehrend einer laufenden Umwandlung antworten. Ohne diese
# Rueckmeldung ist von aussen nicht unterscheidbar, ob noch gerechnet wird
# oder etwas haengt; bei verzweigten Motiven dauerte One-Line-Art frueher
# Minuten.
_progress_lock = threading.Lock()
_progress: dict = {"active": False, "phase": "", "started": 0.0,
                   "step": 0, "total": 0, "task": ""}


def _progress_begin(task: str) -> None:
    with _progress_lock:
        _progress.update(active=True, task=task, phase="wird vorbereitet",
                         started=time.time(), step=0, total=0)


def _progress_set(phase: str, step: int = 0, total: int = 0) -> None:
    with _progress_lock:
        if _progress["active"]:
            _progress.update(phase=phase, step=int(step), total=int(total))


def _progress_end() -> None:
    with _progress_lock:
        _progress.update(active=False, phase="", step=0, total=0, task="")


# Job-Persistenz: Metadaten des aktuell laufenden Auftrags (fuer Wiederaufnahme
# nach Absturz/Neustart). _job_meta ist None, solange kein "richtiger" Auftrag
# (kein Testquadrat) laeuft.
_job_meta: Optional[dict] = None
_last_job_save = 0.0
JOB_SAVE_INTERVAL_S = 2.0

# Zaehlt jeden Auftrag (Start, Fortsetzen, Testquadrat). Eine Bearbeitung
# merkt sich beim Beginn, zu welchem Auftrag sie gehoert - lief inzwischen
# ein anderer an (oder keiner mehr), wird ihr Ergebnis verworfen.
_job_seq = 0
# Zaehlt jede Aenderung von _current_pattern (Laden, Bearbeiten, Rueckgaengig).
_pattern_gen = 0

# Nur EINE Rahmenfahrt zur Zeit (Trockenlauf, Anfahren, Ecken, Jog, HOME,
# Start ...). Vorher liefen z.B. Start oder Jog mitten in einen Trockenlauf
# hinein, Nadel- und Trockenlauf-Fahrten mischten sich.
_frame_lock = threading.Lock()
# Stop/"Motoren aus" bricht laufende Rahmenfahrten ab. _motion_tx_lock macht
# "Abbruch pruefen + Befehl senden" und "Abbruch setzen + STOP/DISABLE senden"
# gegeneinander atomar: frueher liefen nach Stop oder "Motoren aus" weitere
# JOG-Stuecke mit abgeschalteten Treibern - der Zaehler der Firmware zaehlte
# mit, der Rahmen stand (bis 70 mm Versatz, unbemerkt bis zum naechsten HOME).
_motion_abort = threading.Event()
_motion_tx_lock = threading.Lock()
# Uebernahme einer Bearbeitung in Muster und laufenden Auftrag, Start und
# "Weiter" laufen nacheinander - nie verschraenkt (siehe _commit_edit).
_edit_lock = threading.RLock()


def _status_payload(status: FeederStatus) -> dict:
    return {
        "state": status.state.name,
        "total": status.total,
        "sent": status.sent,
        "done": status.done,
        "color_index": status.color_index,
        "color_changes_total": status.color_changes_total,
        "period_ms": status.period_ms,
        "last_warning": status.last_warning,
        "warning_seq": status.warning_seq,
        "message": status.message,
        "x_mm": status.x_mm,
        "y_mm": status.y_mm,
        # Dieselbe Position in Musterkoordinaten - dort zeichnet die Vorschau.
        # Nach "Mustermitte hier setzen" lag der rote Punkt sonst um genau
        # diesen Versatz neben der gruen genaehten Stelle.
        "pattern_x_mm": status.x_mm - _job_offset[0] / config.STEPS_PER_MM,
        "pattern_y_mm": status.y_mm - _job_offset[1] / config.STEPS_PER_MM,
        "resume_blocked": status.resume_blocked,
        # Der Verbindungsstatus kam bisher nur aus dem Klick auf "Verbinden" -
        # nach einem Neuladen stand dort "getrennt", obwohl verbunden war.
        "connected": machine.connected,
        "homed": _homed(),
    }


def _homed() -> bool:
    """Ist die Position verlaesslich? Nur nach einem erfolgreichen HOME dieser
    Sitzung - und nur, solange die Firmware seitdem nicht neu gestartet hat
    und kein Endsensor-Abbruch/gescheitertes HOME dazwischenkam."""
    return (_limits is not None and not getattr(machine, "reset_detected", False)
            and not getattr(machine, "faulted", False))


def _require_homed(msg: str = "Erst HOME ausfuehren") -> None:
    if _limits is None:
        raise HTTPException(400, msg)
    if getattr(machine, "reset_detected", False):
        raise HTTPException(400, "Die Firmware hat neu gestartet (Reset/Stromeinbruch) - die Position ist "
                                 "verloren. " + msg + ".")
    if getattr(machine, "faulted", False):
        raise HTTPException(400, "Position unbekannt (Endsensor-Abbruch oder fehlgeschlagenes HOME). "
                                 + msg + ".")


@contextmanager
def _frame_exclusive():
    """Rahmenfahrt anmelden (409, wenn schon eine laeuft). Setzt einen
    frueheren Abbruch zurueck - die neue Fahrt ist eine neue Absicht."""
    if not _frame_lock.acquire(blocking=False):
        raise HTTPException(409, "Der Rahmen faehrt gerade (Trockenlauf, Anfahren, HOME ...) - "
                                 "erst abwarten oder Stop druecken.")
    try:
        _motion_abort.clear()
        yield
    finally:
        _frame_lock.release()


def _abbrechbar(fn, *args):
    """Einen Fahrbefehl nur senden, wenn kein Stop/"Motoren aus" dazwischenkam."""
    with _motion_tx_lock:
        if _motion_abort.is_set():
            raise MachineError("Fahrt abgebrochen (Stop oder 'Motoren aus')")
        return fn(*args)


def _broadcast(status: FeederStatus) -> None:
    _persist_job_progress(status)
    if _main_loop is None:
        return
    payload = _status_payload(status)
    for q in list(_subscribers):
        _main_loop.call_soon_threadsafe(q.put_nowait, payload)


def _persist_job_progress(status: FeederStatus) -> None:
    global _last_job_save, _job_meta
    if _job_meta is None:
        return
    if status.state in (State.DONE, State.STOPPED):
        storage.clear_job()
        _job_meta = None
        return
    if status.state == State.ERROR:
        # Ein Fehler (USB weg, Endsensor, Firmware-Neustart) ist genau der Fall,
        # fuer den die Wiederaufnahme da ist: Stand sichern, nicht loeschen.
        storage.save_job(_job_save_state(status))
        _job_meta = None
        return
    now = time.time()
    if status.state == State.RUNNING and now - _last_job_save < JOB_SAVE_INTERVAL_S:
        return
    _last_job_save = now
    storage.save_job(_job_save_state(status))


def _job_save_state(status: FeederStatus) -> dict:
    return {
        "pattern_name": _job_meta["pattern_name"],
        "total": status.total,
        "done": status.done,
        "idx": feeder.resume_index,
        "steps": _job_meta["steps"],
        "fit_body": _job_meta.get("fit_body"),
        # Wie die Stichliste aus dem Muster entstand (Bezugsflaeche, Spiegelung,
        # Kalibrierung, Vernaehstiche, Mustermitte) - damit sich ein nach
        # Absturz fortgesetzter Auftrag als identisch erkennen laesst.
        "recipe": _job_meta.get("recipe"),
    }


feeder.on_status = _broadcast


@asynccontextmanager
async def lifespan(app: FastAPI):
    global _main_loop
    _main_loop = asyncio.get_event_loop()
    yield


app = FastAPI(title="Stickmaschinen-Backend", lifespan=lifespan)

# Fremde Webseiten duerfen die Maschine nicht steuern. Ohne diese Pruefung
# konnte jede Seite im Browser per einfachem POST (ohne CORS-Vorabfrage)
# pause/stop/resume/home/center/job/resume ausloesen, und per DNS-Rebinding
# (fremder Hostname, der auf 127.0.0.1 zeigt) sogar alles lesen und steuern.
_LOKALE_HOSTS = {"localhost", "127.0.0.1", "::1", "[::1]"}


def _hostname(host: str) -> str:
    host = (host or "").strip().lower()
    if host.startswith("["):
        return host.split("]", 1)[0] + "]"
    return host.rsplit(":", 1)[0] if host.count(":") == 1 else host


def _host_erlaubt(host_header: str, server_addr) -> bool:
    name = _hostname(host_header)
    if name in _LOKALE_HOSTS or name.endswith(".local"):
        return True
    # Laeuft der Server mit --host 0.0.0.0 (Zugriff aus dem Heimnetz), ist die
    # eigene Adresse der Verbindung erlaubt - ein Rebinding-Name nie.
    eigene = (server_addr[0] if server_addr else "") or ""
    return bool(eigene) and name.strip("[]") == eigene.strip("[]").lower()


def _fremder_ursprung(headers, host_header: str) -> Optional[str]:
    """Grund, warum die Anfrage von einer fremden Seite kommt - sonst None."""
    origin = headers.get("origin")
    if origin and origin != "null":
        teil = origin.split("://", 1)[-1].rstrip("/").lower()
        if teil != (host_header or "").strip().lower():
            return f"fremder Ursprung {origin}"
    elif origin == "null":
        return "Ursprung null"
    site = headers.get("sec-fetch-site")
    if site and site not in ("same-origin", "none"):
        return f"Sec-Fetch-Site {site}"
    return None


@app.middleware("http")
async def _nur_eigene_seite(request: Request, call_next):
    host = request.headers.get("host", "")
    if not _host_erlaubt(host, request.scope.get("server")):
        return JSONResponse(status_code=403, content={"detail": f"Unbekannter Host '{host}'"})
    if request.method not in ("GET", "HEAD", "OPTIONS") and request.url.path.startswith("/api/"):
        grund = _fremder_ursprung(request.headers, host)
        if grund:
            return JSONResponse(status_code=403, content={"detail": f"Abgelehnt: {grund}"})
    return await call_next(request)


@app.exception_handler(MachineError)
async def machine_error_handler(request, exc: MachineError):
    # Absicherung fuer Endpunkte, die MachineError nicht selbst abfangen -
    # ohne das wuerde daraus ein nichtssagender 500 "Internal Server Error".
    return JSONResponse(status_code=400, content={"detail": str(exc)})


@app.exception_handler(Exception)
async def unhandled_exception_handler(request, exc: Exception):
    # Nie eine leere/nichtssagende 500-Antwort: fuer dieses lokale Ein-Nutzer-
    # Tool ist die konkrete Fehlermeldung hilfreicher als sie zu verstecken.
    return JSONResponse(status_code=500, content={"detail": f"{type(exc).__name__}: {exc}"})


static_dir = Path(__file__).parent / "static"
app.mount("/static", StaticFiles(directory=static_dir), name="static")


@app.get("/")
def index() -> FileResponse:
    """Das Dashboard ausliefern - ausdruecklich ohne Zwischenspeicherung.

    Die gesamte Oberflaeche steckt in dieser einen Datei. Ohne diese Kopfzeilen
    liefert der Browser nach einem Update weiter die alte Fassung aus, und man
    sucht den Fehler in einem Code, der laengst behoben ist.
    """
    return FileResponse(
        static_dir / "index.html",
        headers={"Cache-Control": "no-store, must-revalidate", "Pragma": "no-cache"},
    )


@app.get("/api/progress")
def get_progress() -> dict:
    """Was rechnet gerade, seit wann, und wie weit.

    Wird waehrend einer laufenden Umwandlung abgefragt. Das funktioniert,
    weil FastAPI normale def-Endpunkte in einem Threadpool ausfuehrt - die
    Umwandlung blockiert also nicht die ganze Anwendung.
    """
    with _progress_lock:
        p = dict(_progress)
    return {
        "active": p["active"],
        "task": p["task"],
        "phase": p["phase"],
        "step": p["step"],
        "total": p["total"],
        "elapsed_s": round(time.time() - p["started"], 1) if p["active"] else 0.0,
    }


@app.get("/api/ports")
def list_ports() -> dict:
    return {"ports": MachineLink.list_ports()}


@app.post("/api/connect")
def connect(body: dict) -> dict:
    port = body.get("port")
    if not port:
        raise HTTPException(400, "port fehlt")
    global _limits
    # Der Uno startet beim Oeffnen des Ports neu (DTR): sein Positionszaehler
    # steht wieder auf 0, wo auch immer der Rahmen gerade ist. Ein altes HOME
    # gilt damit nicht mehr - auch wenn das Verbinden scheitert, der Reset
    # ist dann womoeglich schon passiert. (Die gesetzte Mustermitte bleibt -
    # sie bezieht sich auf die mechanische Mitte, die HOME wieder findet.)
    _motion_abort.set()
    _limits = None
    # Ein pausierter Auftrag ueberlebte frueher das Neu-Verbinden, und
    # "Weiter" naehte im neuen Koordinatensystem weiter (erster Nadelstich
    # 23-59 mm). Jetzt endet er mit Fehler - der Stand bleibt gesichert.
    feeder.fail("Neu verbunden: der Arduino startet dabei neu, die Position ist verloren. "
                "Stand gesichert - HOME, dann 'Auftrag fortsetzen'.", wait=1.0)
    try:
        machine.connect(port)
    except MachineError as exc:
        raise HTTPException(400, str(exc)) from exc
    return {"ok": True}


@app.post("/api/disconnect")
def disconnect() -> dict:
    global _limits
    _motion_abort.set()
    feeder.fail("Verbindung getrennt - Stand gesichert. Neu verbinden, HOME, dann 'Auftrag fortsetzen'.",
                wait=1.0)
    machine.disconnect()
    # Beim naechsten Verbinden startet der Uno neu - das HOME gilt dann nicht mehr.
    _limits = None
    return {"ok": True}


def _require_connected() -> None:
    if not machine.connected:
        raise HTTPException(400, "Nicht mit der Firmware verbunden")


# Kuerzester Verfahrweg (je halbe Achse), den ein HOME plausibel melden kann.
# Ein dauerhaft aktiver Endsensor ergab "HOMED 20 4320" - ein 0,5-mm-Rahmen,
# der dann sogar in den Einstellungen gespeichert wurde.
MIN_HOME_HALF_MM = 10.0


@app.post("/api/home")
def home() -> dict:
    global _limits, _center_offset
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        # Erst die alte Referenz verwerfen: scheitert HOME, hat die Firmware
        # womoeglich schon einzelne Achsen genullt. Frueher galt das alte HOME
        # weiter, und Start/Fortsetzen liefen in einem halb verschobenen System.
        _limits = None
        try:
            # Ein Rest im Ringpuffer der Firmware (nach einem Fehler) fuehre
            # sonst nach dem HOME bei jedem Handraddreh los - HOME leert ihn nicht.
            machine.stop()
            lx, ly = machine.home()
        except MachineError as exc:
            raise HTTPException(400, str(exc)) from exc
        if min(lx, ly) < MIN_HOME_HALF_MM * config.STEPS_PER_MM:
            machine.faulted = True
            raise HTTPException(
                400, f"HOME meldet einen unplausiblen Verfahrweg (X {2 * lx / config.STEPS_PER_MM:.1f} mm, "
                     f"Y {2 * ly / config.STEPS_PER_MM:.1f} mm) - ist ein Endsensor dauerhaft aktiv? "
                     "Sensor-Test pruefen, dann HOME wiederholen.")
        _limits = (lx, ly)
    # Die gesetzte Mustermitte bleibt: sie bezieht sich auf die mechanische
    # Mitte, und die findet HOME jedes Mal wieder (wie beim Neu-Verbinden).
    # Frueher wurde sie hier still auf 0 gesetzt, waehrend die Oberflaeche
    # weiter "Mustermitte versetzt" anzeigte. Passt sie nicht mehr in den
    # gemessenen Rahmen, gilt wieder die mechanische Mitte.
    if abs(_center_offset[0]) > lx or abs(_center_offset[1]) > ly:
        _center_offset = (0, 0)
    # Die mechanischen Maasse aendern sich nie - dauerhaft merken, damit
    # Vorschau und Presets nach einem Neustart sofort wieder stimmen (die
    # POSITION des Schlittens ist damit natuerlich nicht bekannt, dafuer
    # bleibt ein Referenzlauf noetig).
    settings = storage.load_settings()
    settings["limit_x_steps"], settings["limit_y_steps"] = lx, ly
    storage.save_settings(settings)
    return {
        "limit_x_steps": lx,
        "limit_y_steps": ly,
        "limit_x_mm": lx / config.STEPS_PER_MM,
        "limit_y_mm": ly / config.STEPS_PER_MM,
        **_center_info(),
    }


@app.post("/api/home/abort")
def home_abort() -> dict:
    """Ein laufendes HOME abbrechen (Knopf "HOME abbrechen").

    Bewusst OHNE _frame_exclusive(): die Sperre haelt gerade der HOME-Aufruf
    selbst. machine.abort_home() startet den Arduino neu (die Firmware liest
    waehrend HOME keine Befehle); der HOME-Aufruf endet danach mit
    "HOME abgebrochen", die Referenz gilt nicht mehr."""
    global _limits
    _require_connected()
    try:
        art = machine.abort_home()
    except NoHomeRunning as exc:
        # HOME war schon fertig (oder lief nie) - dessen Ergebnis bleibt gueltig.
        raise HTTPException(409, str(exc)) from exc
    except MachineError as exc:
        _limits = None
        raise HTTPException(400, str(exc)) from exc
    _limits = None
    return {"ok": True, "reset": art}


def _center_info() -> dict:
    return {
        "offset_x_mm": round(_center_offset[0] / config.STEPS_PER_MM, 2),
        "offset_y_mm": round(_center_offset[1] / config.STEPS_PER_MM, 2),
        "usable_x_mm": round(2 * (_limit(0) or 0) / config.STEPS_PER_MM, 1),
        "usable_y_mm": round(2 * (_limit(1) or 0) / config.STEPS_PER_MM, 1),
    }


@app.post("/api/center")
def center() -> dict:
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        # Immer zuerst enable(): sonst bewegt sich physisch nichts, falls die
        # Treiber gerade aus einem frueheren Pause/Stop/Disable noch deaktiviert
        # sind - die Firmware fuehrt die Bewegung softwareseitig trotzdem "korrekt"
        # aus (Positionszaehler laeuft mit), nur der Motor dreht sich nicht.
        _abbrechbar(machine.enable)
        _abbrechbar(machine.center)
    return {"ok": True}


@app.get("/api/feeder-status")
def feeder_status() -> dict:
    """Momentaufnahme des Feeder-Zustands (Diagnose) - der WebSocket schickt
    nur kuenftige AENDERUNGEN, keinen Schnappschuss beim Verbinden."""
    s = feeder.status
    return {
        "state": s.state.name,
        "total": s.total,
        "sent": s.sent,
        "done": s.done,
        "color_index": s.color_index,
        "color_changes_total": s.color_changes_total,
        "period_ms": s.period_ms,
        "message": s.message,
        "x_mm": s.x_mm,
        "y_mm": s.y_mm,
        "resume_blocked": s.resume_blocked,
        "thread_alive": bool(feeder._thread and feeder._thread.is_alive()),
        "connected": machine.connected,
        "homed": _homed(),
    }


@app.post("/api/jog")
def jog(body: dict) -> dict:
    _require_connected()
    dx_mm, dy_mm = float(body.get("dx_mm", 0)), float(body.get("dy_mm", 0))
    with _frame_exclusive():
        _require_frame_free()
        _abbrechbar(machine.enable)
        _abbrechbar(machine.jog, round(dx_mm * config.STEPS_PER_MM), round(dy_mm * config.STEPS_PER_MM))
    return {"ok": True}


@app.post("/api/enable")
def enable() -> dict:
    _require_connected()
    machine.enable()
    return {"ok": True}


@app.post("/api/disable")
def disable() -> dict:
    _require_connected()
    if feeder.status.state == State.RUNNING:
        # Die Firmware fuehrt gepufferte Punkte auch mit abgeschalteten
        # Treibern aus und zaehlt mit - der Rest des Musters saesse danach
        # versetzt. Anhalten geht ueber Pause/Stop.
        raise HTTPException(400, "Waehrend des Stickens nicht - erst Pause oder Stop druecken.")
    # Bricht eine laufende Rahmenfahrt (Trockenlauf, Anfahren, Ecken) ab,
    # bevor DISABLE gesendet wird - danach geht kein JOG mehr blind raus.
    with _motion_tx_lock:
        _motion_abort.set()
        machine.disable()
    return {"ok": True}


@app.get("/api/sensors")
def sensors() -> dict:
    _require_connected()
    return machine.sensors()


# --------------------------------------------------------------------------
# Konfiguration / Kalibrierung
# --------------------------------------------------------------------------

@app.get("/api/settings")
def get_settings() -> dict:
    return {
        "steps_per_mm": config.STEPS_PER_MM,
        "max_buffer_ahead": config.MAX_BUFFER_AHEAD,
        "tie_stitches": config.TIE_STITCHES,
        "homed": _homed(),
        "connected": machine.connected,
        # Fuer die Anzeige reichen die zuletzt GEMESSENEN Maasse (sie
        # ueberleben jetzt einen Neustart). "homed" bleibt davon unberuehrt:
        # ob der Schlitten referenziert ist, ist eine andere Frage.
        "limit_x_mm": (_effective_known()[0] / config.STEPS_PER_MM) if _effective_known() else None,
        "limit_y_mm": (_effective_known()[1] / config.STEPS_PER_MM) if _effective_known() else None,
        "measured": _effective_known() is not None,
        **_center_info(),
    }


def _effective_known() -> Optional[tuple[int, int]]:
    return _limits or _known_limits


@app.post("/api/settings")
def update_settings(body: dict) -> dict:
    global _limits
    settings = storage.load_settings()
    needs_rehome = False
    im_auftrag = feeder.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR)

    # Erst ALLES pruefen, dann uebernehmen - frueher war bei einem Fehler im
    # zweiten Feld das erste schon geaendert.
    try:
        neu_spm = float(body["steps_per_mm"]) if "steps_per_mm" in body else None
        neu_buf = int(body["max_buffer_ahead"]) if "max_buffer_ahead" in body else None
        neu_tie = int(body["tie_stitches"]) if "tie_stitches" in body else None
    except (TypeError, ValueError) as exc:
        raise HTTPException(400, f"Ungueltiger Wert: {exc}") from exc
    if neu_spm is not None:
        if neu_spm <= 0:
            raise HTTPException(400, "steps_per_mm muss positiv sein")
        if neu_spm != config.STEPS_PER_MM and im_auftrag:
            # Die naechste Bearbeitung in der Pause haette den Rest des
            # Auftrags mit dem neuen Wert umgerechnet (versetzter Anschluss).
            raise HTTPException(400, "Die Kalibrierung (Steps/mm) laesst sich nicht mitten in einem "
                                     "Auftrag aendern - erst stoppen.")
    if neu_buf is not None and not 1 <= neu_buf <= 31:
        raise HTTPException(400, "max_buffer_ahead muss zwischen 1 und 31 liegen "
                                 "(Firmware-Ringpuffer 32 Plaetze, einer bleibt frei)")
    if neu_tie is not None:
        if neu_tie != config.TIE_STITCHES and im_auftrag:
            raise HTTPException(400, "Die Zahl der Vernaehstiche laesst sich nicht mitten "
                                     "in einem Auftrag aendern.")
        if not 0 <= neu_tie <= 20:
            raise HTTPException(400, "tie_stitches muss zwischen 0 und 20 liegen")

    if neu_spm is not None:
        if config.STEPS_PER_MM != neu_spm:
            needs_rehome = True
        config.STEPS_PER_MM = neu_spm
        settings["steps_per_mm"] = neu_spm
    if neu_buf is not None:
        config.MAX_BUFFER_AHEAD = neu_buf
        settings["max_buffer_ahead"] = neu_buf
    if neu_tie is not None:
        config.TIE_STITCHES = neu_tie
        settings["tie_stitches"] = neu_tie

    storage.save_settings(settings)

    if needs_rehome:
        # Bisher gemessene Steps-Limits beziehen sich auf die ALTE Kalibrierung
        # und wuerden mit dem neuen Wert einen falschen mm-Rahmen ergeben -
        # lieber einmal neu referenzieren als still falsch weiterrechnen.
        _limits = None

    return {"ok": True, "needs_rehome": needs_rehome, **get_settings()}


# --------------------------------------------------------------------------
# Rahmengroessen-Presets
# --------------------------------------------------------------------------

@app.get("/api/hoops")
def list_hoops() -> dict:
    return {"hoops": storage.load_hoops()}


@app.post("/api/hoops")
def add_hoop(body: dict) -> dict:
    name = (body.get("name") or "").strip()
    if not name:
        raise HTTPException(400, "Name fehlt")
    try:
        width_cm, height_cm = float(body["width_cm"]), float(body["height_cm"])
    except (KeyError, TypeError, ValueError) as exc:
        raise HTTPException(400, "width_cm/height_cm fehlen oder ungueltig") from exc
    try:
        corner_cm = max(0.0, float(body.get("corner_radius_cm") or 0.0))
    except (TypeError, ValueError):
        corner_cm = 0.0
    # Der Radius kann nie groesser sein als die halbe kuerzere Seite.
    corner_cm = min(corner_cm, width_cm / 2, height_cm / 2)
    hoops = [h for h in storage.load_hoops() if h["name"] != name]
    hoops.append({"name": name, "width_cm": width_cm, "height_cm": height_cm,
                  "corner_radius_cm": round(corner_cm, 2)})
    hoops.sort(key=lambda h: h["name"].lower())
    storage.save_hoops(hoops)
    return {"hoops": hoops}


@app.delete("/api/hoops/{name}")
def delete_hoop(name: str) -> dict:
    hoops = [h for h in storage.load_hoops() if h["name"] != name]
    storage.save_hoops(hoops)
    return {"hoops": hoops}


# --------------------------------------------------------------------------
# Muster: laden, Groesse/Ausrichtung anpassen, Vorschau
# --------------------------------------------------------------------------

def _limit(i: int) -> Optional[int]:
    """Nutzbarer Halbweg ab der MUSTERMITTE.

    Liegt die Mustermitte nicht in der mechanischen Mitte, steht auf der einen
    Seite weniger Weg zur Verfuegung als auf der anderen. Damit das Muster in
    beide Richtungen sicher passt, zaehlt der kleinere Rest - also das Limit
    abzueglich des Betrags der Verschiebung."""
    if not _limits:
        return None
    return max(0, _limits[i] - abs(_center_offset[i]))


def _effective_limits(body: dict) -> tuple[Optional[int], Optional[int]]:
    """Mechanisch gemessenes Limit UND (falls gewaehlt) Rahmen-Preset -
    es gilt immer das jeweils kleinere, das mechanische Limit kann nie
    ueberschritten werden, unabhaengig vom Preset."""
    lx, ly = _limit(0), _limit(1)
    w_cm, h_cm = body.get("hoop_width_cm"), body.get("hoop_height_cm")
    if w_cm and h_cm:
        preset_lx = round(float(w_cm) * 10.0 / 2 * config.STEPS_PER_MM)
        preset_ly = round(float(h_cm) * 10.0 / 2 * config.STEPS_PER_MM)
        lx = preset_lx if lx is None else min(lx, preset_lx)
        ly = preset_ly if ly is None else min(ly, preset_ly)
    return lx, ly


def _fit_params(body: dict) -> tuple[Optional[float], Optional[float], bool, bool]:
    width_cm, height_cm = body.get("width_cm"), body.get("height_cm")
    width_mm = float(width_cm) * 10.0 if width_cm else None
    height_mm = float(height_cm) * 10.0 if height_cm else None
    return width_mm, height_mm, bool(body.get("mirror_x", False)), bool(body.get("mirror_y", False))


def _rotation(body: dict) -> int:
    """Drehung des Motivs aus der Anfrage: 0/90/180/270 Grad (siehe transform).
    Fehlt sie (alte Oberflaeche, alter gespeicherter Auftrag), ist es 0."""
    return transform.normalize_rotation(body.get("rotation", 0))


_CMD_CODE = {pattern_mod.STITCH: "S", pattern_mod.JUMP: "J", pattern_mod.TRIM: "T",
             pattern_mod.COLOR_CHANGE: "C", pattern_mod.END: "E"}


def _encode_steps(steps: list[tuple[int, int, str]], pattern: pattern_mod.Pattern) -> dict:
    """Stichliste EXAKT an die Vorschau: ganze Schritte, keine Rundung.

    Frueher gingen hier Millimeter mit zwei Nachkommastellen raus. Ein Schritt
    ist 0.0125 mm - die Vorschau hat also schon beim Uebertragen nicht mehr
    exakt das gezeigt, was die Maschine faehrt. Jetzt kommen dieselben ganzen
    Zahlen an, die auch an die Firmware gehen; umgerechnet wird erst beim
    Zeichnen.

    Spalten statt Liste von Listen: bei 27.000 Stichen etwa halb so gross,
    und der Browser muss nicht 27.000 kleine Arrays anlegen.
    """
    kinds = pattern.stitches if len(pattern.stitches) == len(steps) else None
    return {
        "spm": config.STEPS_PER_MM,
        "x": [x for x, _y, _c in steps],
        "y": [y for _x, y, _c in steps],
        "c": "".join(_CMD_CODE.get(c, "S") for _x, _y, c in steps),
        # "." = aus der Datei, "v" = Verbinder der Sprungbeseitigung. Auch der
        # Originalstich, in den ein Verbinder muendet ("entry"), bekommt "v":
        # gefaerbt wird das Stueck, das in einem Stich ENDET.
        "k": "".join("v" if s.kind in ("connector", "entry") else "." for s in kinds) if kinds else "",
    }


# Bis hierhin wird die Stichliste unveraendert an die Vorschau gegeben.
# Canvas zeichnet das als EINEN Pfad und kommt damit muehelos zurecht.
PREVIEW_MAX_POINTS = 120_000


def _preview_points(steps: list[tuple[int, int, str]]) -> list[list]:
    """Stichliste fuer die Vorschau - ohne die Geometrie zu verfaelschen.

    Frueher wurde hier stur jeder n-te Punkt genommen (`steps[::stride]`).
    Bei einer dicht digitalisierten Stickdatei ist das fatal: von bullit.dst
    fielen 66.7 % der Stiche weg, und die laengste GEZEICHNETE Naht sprang
    von echten 4.10 mm auf 25.72 mm - die Vorschau erfand Linien, die es im
    Muster gar nicht gibt. Eine Satinsaeule, die alle 0.4 mm die Seite
    wechselt, wurde dadurch zu einem Liniengewirr.

    Jetzt wird bis zu einer hohen Grenze gar nichts weggelassen. Muss doch
    reduziert werden, geschieht das nach ABSTAND zur echten Linie
    (Douglas-Peucker je Nahtstueck) statt nach Position in der Liste: dabei
    verschwinden nur Punkte, die ohnehin auf der Verbindungslinie ihrer
    Nachbarn liegen. Eine Satin-Zickzacklinie bleibt deshalb vollstaendig -
    dort weicht jeder Punkt maximal ab.
    """
    if len(steps) <= PREVIEW_MAX_POINTS:
        return [
            [round(x / config.STEPS_PER_MM, 2), round(y / config.STEPS_PER_MM, 2), cmd]
            for x, y, cmd in steps
        ]

    # Toleranz so waehlen, dass die Vereinfachung unter der Sichtbarkeits-
    # grenze bleibt: ein Zehntel Millimeter ist am Bildschirm nicht zu sehen.
    toleranz = 0.1 * config.STEPS_PER_MM
    out: list[list] = []
    lauf: list[tuple[int, int, str]] = []

    def spuele():
        if not lauf:
            return
        for x, y, cmd in _vereinfache(lauf, toleranz):
            out.append([round(x / config.STEPS_PER_MM, 2),
                        round(y / config.STEPS_PER_MM, 2), cmd])

    for eintrag in steps:
        # An Sprung- und Kommandogrenzen trennen: ueber sie hinweg darf nie
        # vereinfacht werden, sonst entstuenden erneut Phantomlinien.
        if eintrag[2] != pattern_mod.STITCH:
            spuele()
            lauf = []
            out.append([round(eintrag[0] / config.STEPS_PER_MM, 2),
                        round(eintrag[1] / config.STEPS_PER_MM, 2), eintrag[2]])
        else:
            lauf.append(eintrag)
    spuele()
    return out


def _vereinfache(punkte: list[tuple[int, int, str]], toleranz: float) -> list[tuple[int, int, str]]:
    """Punkte weglassen, die ohnehin auf der Verbindungslinie ihrer Nachbarn
    liegen - in EINEM Durchlauf.

    Bewusst kein Douglas-Peucker: der entartet ausgerechnet bei einer
    Satin-Zickzacklinie zu quadratischer Laufzeit, weil dort jeder Punkt weit
    von der Sehne abweicht und deshalb behalten wird - maximaler Aufwand fuer
    null Ersparnis. Dieser Durchlauf ist linear und liefert fuer den Zweck
    dasselbe: gerade Strecken werden ausgeduennt, jedes Pendeln bleibt.
    """
    if len(punkte) < 3:
        return punkte
    out = [punkte[0]]
    for i in range(1, len(punkte) - 1):
        ax, ay = out[-1][0], out[-1][1]
        bx, by = punkte[i + 1][0], punkte[i + 1][1]
        px, py = punkte[i][0], punkte[i][1]
        dx, dy = bx - ax, by - ay
        laenge = math.hypot(dx, dy)
        if laenge == 0:
            abstand = math.hypot(px - ax, py - ay)
        else:
            abstand = abs(dy * px - dx * py + bx * ay - by * ax) / laenge
        if abstand > toleranz:
            out.append(punkte[i])
    out.append(punkte[-1])
    return out


def _pattern_response(
    pattern: pattern_mod.Pattern,
    fit: transform.FitResult,
    limit_x_steps: Optional[int],
    limit_y_steps: Optional[int],
    unclamped: Optional[transform.FitResult] = None,
    corner_radius_mm: float = 0.0,
) -> dict:
    return {
        "name": pattern.name,
        "stitch_count": pattern.stitch_count,
        "color_changes": pattern.color_change_count,
        "width_mm": round(fit.width_mm, 1),
        "height_mm": round(fit.height_mm, 1),
        "width_exact_mm": fit.width_mm,
        "height_exact_mm": fit.height_mm,
        "scale": 1.0,
        "hoop_clamped": False,
        "original": True,
        "source": _pattern_source,
        "resizable": _pattern_source in ("png", "svg"),
        "overflow_x_mm": fit.overflow_x_mm,
        "overflow_y_mm": fit.overflow_y_mm,
        "corner_overflow": fit.corner_overflow,
        "stitches": _encode_steps(fit.steps, pattern),
        "edited": len(_erase_history) > 1,
        "connectors": sum(1 for s in pattern.stitches if s.kind == "connector"),
        "limit_x_mm": (limit_x_steps / config.STEPS_PER_MM) if limit_x_steps is not None else None,
        "limit_y_mm": (limit_y_steps / config.STEPS_PER_MM) if limit_y_steps is not None else None,
        "corner_radius_mm": round(corner_radius_mm, 2),
        # Die Stichanzeige zaehlt die Vernaehstiche vor dem Muster mit, die
        # Vorschau nicht - damit Zeitachse und "Weiter ab Stich" dieselbe
        # Nummer zeigen wie die Anzeige, muss die Oberflaeche sie kennen.
        "head_ties": _head_ties(),
    }


def _set_pattern(pattern: pattern_mod.Pattern,
                 base_bounds: Optional[tuple[float, float, float, float]] = None,
                 source: str = "file") -> None:
    """Neues Muster uebernehmen und den Radierer-Verlauf darauf zuruecksetzen -
    ein "Rueckgaengig" darf nie Stiche eines vorherigen Musters zurueckholen.

    base_bounds setzt eine abweichende Bezugsflaeche (siehe _base_bounds)."""
    global _current_pattern, _erase_history, _forced_base
    global _anchor_bounds, _pattern_source, _pattern_gen
    _pattern_source = source
    _anchor_bounds = pattern.bounds_mm
    # Ein neues Muster hat mit dem Fortschritt des vorherigen nichts zu tun.
    # Ohne das Zuruecksetzen meldet der Feeder weiter den alten Stand, die
    # Statusmeldung ueberschreibt damit sofort die Anzeige - und das frisch
    # geladene Muster erschien zur Haelfte "schon genaeht".
    # Waehrend eines LAUFENDEN Auftrags wird nichts angefasst; dass dann kein
    # Muster getauscht werden darf, stellt _require_editable() sicher.
    if feeder.status.state not in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR):
        feeder.join(1.0)   # ein gerade gestoppter Feeder-Thread laeuft noch kurz aus
        try:
            feeder.load([], 0)
        except RuntimeError:
            pass
        # Der gespeicherte Auftrag (job_state.json) wird BEWUSST nicht
        # geloescht: der gehoert zur Absturz-Wiederherstellung und ist etwas
        # anderes als die Anzeige. Wer nach einem Absturz erst ein Muster
        # ansieht, soll den unterbrochenen Auftrag nicht dadurch verlieren.
    _current_pattern = pattern
    _pattern_gen += 1
    _erase_history = [list(pattern.stitches)]
    _history_uebertragbar[:] = [True]
    _manual_items.clear()
    _forced_base = tuple(base_bounds) if base_bounds else None


def _load_new_pattern(pattern: pattern_mod.Pattern,
                      base_bounds: Optional[tuple[float, float, float, float]] = None,
                      source: str = "file") -> None:
    """Ein ANDERES Muster uebernehmen (Laden, PNG/SVG umwandeln). Die Sperre
    "kein Auftrag" wird unmittelbar vor der Uebernahme erneut geprueft - unter
    derselben Sperre wie Start. Eine lange Umwandlung, waehrend der jemand
    "Sticken starten" drueckte, legte ihr Ergebnis sonst unter den laufenden
    Auftrag (die naechste Pausen-Bearbeitung naehte dann das neue Motiv)."""
    with _edit_lock:
        _require_no_job()
        _set_pattern(pattern, base_bounds=base_bounds, source=source)


@app.post("/api/pattern")
async def upload_pattern(file: UploadFile = File(...), original: bool = False) -> dict:
    """Stickdatei oder SVG laden.

    original=True uebernimmt eine fertig digitalisierte Datei unveraendert:
    Massstab 1:1, Position aus der Datei, keine Rahmenanpassung. Siehe
    docs/dst-original-import.md - kurz: bei digitalisierten Dateien sind
    Satinbreiten und Fuelldichten fuer genau eine Groesse gerechnet.
    """
    global _current_pattern
    _require_no_job()
    suffix = Path(file.filename or "").suffix
    data = await file.read()
    with tempfile.NamedTemporaryFile(suffix=suffix, delete=False) as tmp:
        tmp.write(data)
        tmp_path = Path(tmp.name)
    try:
        loaded = pattern_mod.load_pattern(tmp_path)
    except Exception as exc:
        raise HTTPException(400, f"Muster konnte nicht gelesen werden: {exc}") from exc
    finally:
        tmp_path.unlink(missing_ok=True)
    loaded.name = Path(file.filename or loaded.name).stem
    ist_svg = suffix.lower() == ".svg"
    _load_new_pattern(loaded, source="svg" if ist_svg else "file")
    global _svg_cache
    _svg_cache = data if ist_svg else None

    fit = transform.fit_pattern(_current_pattern, limit_x_steps=_limit(0),
                                limit_y_steps=_limit(1), bounds_mm=_base_bounds())
    antwort = _pattern_response(_current_pattern, fit, _limit(0), _limit(1))
    if loaded.notes:
        # Uebersprungene SVG-Teile (Text, Bilder) nicht stillschweigend
        # weglassen - die Oberflaeche zeigt empty_hint ueber den Musterdaten.
        antwort["empty_hint"] = " ".join(loaded.notes)
    return antwort


def _base_bounds() -> Optional[tuple[float, float, float, float]]:
    """Bounding-Box des Musters VOR allen Loeschungen.

    Ohne das wuerde jede Loeschung die Bezugsflaeche verkleinern: der Rest
    wuerde auf dieselbe Zielbreite hochskaliert und neu zentriert, waere
    also ploetzlich groesser und verschoben. Der Radierer soll aber nur
    wegnehmen, nicht umrechnen.

    _forced_base hat Vorrang: ein gespeichertes TEILSTUECK bringt die
    Bezugsflaeche des ganzen Musters mit. Nur so landet der zweite Stickgang
    genau dort, wo der erste aufgehoert hat."""
    if _forced_base is not None:
        return _forced_base
    # Seit dem Umbau IMMER die Flaeche vom Laden - nicht erst nach der ersten
    # Loeschung. Vorher wurde bei jeder Anfrage neu aus dem aktuellen Muster
    # zentriert; jede Bearbeitung, die die Bounding-Box aendert (Linie
    # zeichnen, Teilstueck abtrennen, Verbinder anlegen), hat das Motiv
    # dadurch auf dem Stoff verschoben.
    return _anchor_bounds


def _fit_for_body(body: dict) -> tuple[transform.FitResult, Optional[int], Optional[int]]:
    """Genau die Transformation, die auch die angezeigte Vorschau erzeugt -
    der Radierer braucht sie, um in denselben Koordinaten zu testen, in denen
    der Nutzer seine Auswahl aufgezogen hat (siehe erase.py)."""
    _w, _h, mirror_x, mirror_y = _fit_params(body)   # Groesse wird NICHT angewendet
    lx, ly = _effective_limits(body)
    fit = transform.fit_pattern(
        _current_pattern,
        limit_x_steps=lx, limit_y_steps=ly,
        mirror_x=mirror_x, mirror_y=mirror_y,
        bounds_mm=_base_bounds(),
        corner_radius_mm=_corner_radius_mm(body),
        rotation=_rotation(body),
    )
    fit.steps = _collapse_travel(fit.steps)
    return fit, lx, ly


def _tie_color_changes(p: pattern_mod.Pattern) -> pattern_mod.Pattern:
    """Vor und nach jedem Farbwechsel vernaehen.

    Beim Farbwechsel wird der Faden abgeschnitten und neu eingefaedelt - jede
    Farbe beginnt und endet also mit einem losen Faden. Der Host vernaeht nur
    am Anfang und Ende des ganzen Auftrags. Hier im Muster (nicht erst in
    _machine_steps), damit Musterindex und Maschinenindex gleich bleiben."""
    from .routing import _tie_in, _tie_off
    pos = (pattern_mod.STITCH, pattern_mod.JUMP)
    out: list[pattern_mod.Stitch] = []
    neu = False
    for i, s in enumerate(p.stitches):
        if s.cmd == pattern_mod.COLOR_CHANGE and any(t.cmd in pos for t in out[-6:]):
            _tie_off(out)
            neu = True
        out.append(s)
        if neu and s.cmd in pos:
            _tie_in(out, p.stitches[i:])
            neu = False
    return pattern_mod.Pattern(name=p.name, stitches=out)


def _collapse_travel(steps: list[tuple[int, int, str]]) -> list[tuple[int, int, str]]:
    """Die Sprungkette am Anfang auf ihr Ziel legen.

    DST zerlegt einen langen Sprung in Datensaetze von hoechstens 12,1 mm, und
    jede Datei beginnt mit 4-9 davon vom Ursprung aus. Hier wird jeder
    Datensatz ein Nadelstich: der Rahmen fuhr zum ERSTEN Datensatz und naehte
    den Rest als 3-8 kritische Einzelbewegungen (eine sichtbare Gerade zum
    Anfang). Jetzt liegen alle Datensaetze dieser Kette auf dem echten Anfang -
    "Zum ersten Stich" und der Start fahren direkt dorthin, die zusaetzlichen
    Einstiche wirken wie Vernaehstiche. Die Indizes bleiben erhalten (1:1 zur
    Stichliste).

    Bewusst NUR die Kette vor dem ersten Stich: ihr Ziel haengt von keinem
    spaeteren Eintrag ab, eine Bearbeitung verschiebt sie also nie. Ketten nach
    einer Pause bleiben, wie sie sind - die Pausenmeldung sagt, wie viele Stiche
    dort von Hand zu kurbeln sind (und "Spruenge entfernen" beseitigt sie).
    """
    k = 0
    while k < len(steps) and steps[k][2] == pattern_mod.JUMP:
        k += 1
    if k <= 1 or k >= len(steps):
        return steps
    out = list(steps)
    ziel = (out[k - 1][0], out[k - 1][1])
    out[:k] = [(ziel[0], ziel[1], pattern_mod.JUMP)] * k
    return out


def _corner_radius_mm(body: dict) -> float:
    """Eckradius des gewaehlten Rahmens. Nur wenn ein Preset aktiv ist -
    das mechanische Maximum ist ein Rechteck."""
    try:
        return max(0.0, float(body.get("hoop_corner_radius_cm") or 0.0)) * 10.0
    except (TypeError, ValueError):
        return 0.0


def _preview_payload(body: dict) -> dict:
    fit, lx, ly = _fit_for_body(body)
    unclamped = None
    if fit.hoop_clamped:
        width_mm, height_mm, mirror_x, mirror_y = _fit_params(body)
        unclamped = transform.fit_pattern(
            _current_pattern, width_mm, height_mm,
            mirror_x=mirror_x, mirror_y=mirror_y,
            bounds_mm=_base_bounds(), rotation=_rotation(body),
        )
    return _pattern_response(_current_pattern, fit, lx, ly, unclamped,
                             corner_radius_mm=_corner_radius_mm(body))


def _erase_state() -> dict:
    return {
        "can_undo": len(_erase_history) > 1,
        "erased_any": not all(_history_uebertragbar[1:len(_erase_history)]),
        "erase_steps": len(_erase_history) - 1,
        "protect_before": _protect_before(),
        "editable": feeder.editable,
    }


def _flag(body: dict, key: str, default: bool) -> bool:
    """Ja/Nein-Schalter aus dem Anfragekoerper. bool("false") waere True -
    Skripte, die Zeichenketten schicken, schalteten so das Gegenteil ein."""
    v = body.get(key, default)
    if isinstance(v, bool):
        return v
    return str(v).strip().lower() not in ("0", "false", "no", "off", "nein", "", "none", "null")


def _protect_before() -> int:
    """Ab welchem Listenindex darf das Muster veraendert werden?

    Waehrend einer Pause ist alles bis zum Fortschritt bereits im Stoff -
    daran zu drehen wuerde nur die Buchhaltung gegenueber der Realitaet
    verschieben. Im Leerlauf ist nichts geschuetzt."""
    if feeder.status.state in (State.PAUSED_MANUAL, State.PAUSED_COLOR) and _job_meta is not None:
        # resume_index zaehlt die Vernaehstiche vor dem Muster mit - und zwar
        # die des AUFTRAGS (nicht die der aktuellen Einstellung).
        r = max(0, feeder.resume_index)
        return 0 if r == 0 else max(1, r - _job_head_ties())
    return 0


def _job_head_ties() -> int:
    rezept = (_job_meta or {}).get("recipe")
    return int(rezept["ties"]) if rezept else _head_ties()


def _head_ties() -> int:
    """So viele Vernaehstiche setzt _machine_steps VOR das Muster. Feeder-
    Indizes (resume_index, done) zaehlen sie mit, Musterindizes nicht."""
    return 0 if _pattern_source in ("file", "saved") else max(0, int(config.TIE_STITCHES))


def _require_frame_free() -> None:
    """Den Rahmen von Hand bewegen (Jog, Center, HOME, Zum ersten Stich, Ecken
    abfahren, Testquadrat ...) nur, wenn kein Auftrag laeuft oder pausiert. Sonst
    faehrt der naechste Nadelstich vom verschobenen Punkt aus zum gepufferten
    Ziel - ein weiter Weg mit der Nadel im Stoff."""
    if feeder.busy():
        raise HTTPException(400, "Waehrend eines Auftrags laesst sich der Rahmen nicht von Hand "
                                 "bewegen - erst stoppen.")


def _require_sewn_prefix_kept(ziel: list) -> None:
    """Rueckgaengig in einer Pause darf nichts veraendern, was schon genaeht
    ist - sonst setzt der Feeder an einem verschobenen Index fort (weiter
    Nadelweg, doppelt genaehte Teile)."""
    p = _protect_before()
    if p and ziel[:p] != _current_pattern.stitches[:p]:
        raise HTTPException(400, "Das wuerde bereits genaehte Stiche veraendern - "
                                 "Rueckgaengig geht dafuer erst nach dem Auftrag.")


def _require_no_job() -> None:
    """Ein ANDERES Muster darf nur geladen werden, solange kein Auftrag laeuft
    oder pausiert. Sonst wuerde die naechste Bearbeitung in der Pause das neue
    Muster ab dem Fortschritt des alten Auftrags in den Feeder legen - die
    Maschine stickte mitten in einem anderen Motiv weiter."""
    if feeder.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR):
        raise HTTPException(400, "Waehrend eines Auftrags laesst sich kein anderes Muster laden - "
                                 "erst stoppen.")


def _require_editable() -> None:
    if feeder.status.state == State.RUNNING:
        raise HTTPException(
            400,
            "Waehrend des Stickens laesst sich das Muster nicht aendern. "
            "Pausiere zuerst - danach kannst du alles bearbeiten, was noch "
            "nicht genaeht ist.",
        )
    if not feeder.editable:
        raise HTTPException(400, "Der Auftrag haelt gerade noch an - bitte kurz erneut versuchen.")


def _recipe_for(body: dict) -> dict:
    """Wie aus dem aktuellen Muster die Stichliste eines Auftrags entsteht.

    Wird beim Start festgehalten. Bearbeitungen in der Pause bauen die
    Ersatzliste damit nach DIESEM Rezept - nicht nach dem, was die Anfrage
    gerade schickt (Spiegelung), was gerade eingestellt ist (Steps/mm,
    Vernaehstiche) oder wo die Mustermitte inzwischen liegt. Frueher wurde der
    Rest des Auftrags so gespiegelt oder umgerechnet (erster Nadelstich nach
    "Weiter" bis 130 mm)."""
    _w, _h, mirror_x, mirror_y = _fit_params(body)
    bezug = _base_bounds() or _current_pattern.bounds_mm
    return {"bounds": [float(v) for v in bezug], "mirror_x": mirror_x, "mirror_y": mirror_y,
            "rotation": _rotation(body),
            "spm": config.STEPS_PER_MM, "ties": _head_ties(),
            "offset": [int(_center_offset[0]), int(_center_offset[1])]}


def _steps_for_recipe(pattern: pattern_mod.Pattern, rezept: dict) -> list[tuple[int, int, str]]:
    """Fertige Maschinen-Stichliste nach einem Auftragsrezept - exakt dieselbe
    Aufbereitung wie _machine_steps(_fit_for_body(...)) beim Start.
    Rezepte aus der Zeit vor der Drehung haben keinen Eintrag "rotation" = 0."""
    fit = transform.fit_pattern(pattern, mirror_x=bool(rezept["mirror_x"]),
                                mirror_y=bool(rezept["mirror_y"]), steps_per_mm=float(rezept["spm"]),
                                bounds_mm=tuple(rezept["bounds"]),
                                rotation=transform.normalize_rotation(rezept.get("rotation", 0)))
    steps = _with_tie_stitches(_collapse_travel(fit.steps), int(rezept["ties"]))
    ox, oy = rezept["offset"]
    return [(x + ox, y + oy, c) for x, y, c in steps]


def _require_job_editable(body: dict) -> None:
    """In der Pause nur bearbeiten, was nachweislich zum Auftrag gehoert."""
    meta = _job_meta
    if meta is None:
        return   # Testquadrat: das Muster wird gar nicht genaeht
    if not meta.get("recipe") or meta.get("pattern_gen") != _pattern_gen:
        raise HTTPException(400, "Das geladene Muster ist nicht das des laufenden Auftrags (z.B. nach "
                                 "einem Neustart fortgesetzt oder inzwischen ein anderes geladen) - "
                                 "Bearbeiten erst nach dem Auftrag.")
    _w, _h, mirror_x, mirror_y = _fit_params(body)
    r = meta["recipe"]
    if bool(r["mirror_x"]) != mirror_x or bool(r["mirror_y"]) != mirror_y:
        ja = lambda v: "ja" if v else "nein"   # noqa: E731
        raise HTTPException(400, "Die Spiegelung weicht vom laufenden Auftrag ab (gestartet mit "
                                 f"Spiegeln X: {ja(r['mirror_x'])}, Y: {ja(r['mirror_y'])}). "
                                 "Erst wieder so einstellen, dann bearbeiten.")
    auftrag_rot = transform.normalize_rotation(r.get("rotation", 0))
    if auftrag_rot != _rotation(body):
        raise HTTPException(400, f"Die Drehung weicht vom laufenden Auftrag ab (gestartet mit {auftrag_rot} Grad). "
                                 "Erst wieder so einstellen, dann bearbeiten.")


def _edit_begin(body: dict) -> dict:
    """Beginn einer Bearbeitung: pruefen und festhalten, worauf sie aufbaut."""
    _require_editable()
    belegt = feeder.busy()
    if belegt:
        _require_job_editable(body)
    return {"gen": _pattern_gen, "job": _job_seq if belegt else None}


def _commit_edit(tok: dict, new_pattern: Optional[pattern_mod.Pattern] = None,
                 uebertragbar: bool = False, history: str = "push",
                 manual: Optional[list[list[tuple[float, float]]]] = None) -> None:
    """Ergebnis einer Bearbeitung uebernehmen - atomar und nur, wenn sich seit
    _edit_begin nichts geaendert hat.

    Frueher wurde erst der Verlauf (und damit Muster und Vorschau) geschrieben
    und danach die Stichliste des Auftrags getauscht. Kam dazwischen "Weiter",
    scheiterte der Tausch (oder wurde still uebersprungen): die Vorschau zeigte
    die Aenderung, genaeht wurde die alte Liste, und die naechste Bearbeitung
    tauschte eine Liste mit anderem genaehtem Anfang ein (11-39 mm Nadelweg).
    Jetzt: erst pruefen und tauschen, dann den Verlauf schreiben - "Weiter"
    wartet derweil (gleiche Sperre).

    history: "push" (neuer Schritt), "undo" (letzten Schritt zuruecknehmen),
    "reset" (zurueck zum Urzustand)."""
    global _job_meta
    with _edit_lock:
        if _pattern_gen != tok["gen"]:
            raise HTTPException(409, "Das Muster wurde inzwischen veraendert - diese Aenderung wurde "
                                     "verworfen. Bitte erneut ausfuehren.")
        jetzt = _job_seq if feeder.busy() else None
        if jetzt != tok["job"]:
            raise HTTPException(409, "Der Auftrag wurde inzwischen gestartet, fortgesetzt oder beendet - "
                                     "die Aenderung wurde verworfen (Muster unveraendert).")
        if history == "undo":
            ziel = pattern_mod.Pattern(name=_current_pattern.name, stitches=list(_erase_history[-2]))
        elif history == "reset":
            ziel = pattern_mod.Pattern(name=_current_pattern.name, stitches=list(_erase_history[0]))
        else:
            ziel = new_pattern
        if jetzt is not None and _job_meta is not None:
            if not feeder.editable:
                raise HTTPException(409, "Der Auftrag laeuft wieder - die Aenderung wurde verworfen "
                                         "(Muster unveraendert).")
            steps = _steps_for_recipe(ziel, _job_meta["recipe"])
            try:
                feeder.replace_steps(steps)
            except ValueError as exc:
                raise HTTPException(400, "Das wuerde bereits genaehte Stiche veraendern - diese Aenderung "
                                         "geht erst nach dem Auftrag.") from exc
            except RuntimeError as exc:
                raise HTTPException(409, f"{exc} - Aenderung verworfen.") from exc
            _job_meta["steps"] = steps
        if history == "undo":
            _history_pop()
        elif history == "reset":
            _history_reset()
        else:
            _push_history(new_pattern, uebertragbar, manual)
        if jetzt is not None and _job_meta is not None:
            _job_meta["pattern_gen"] = _pattern_gen


def _set_current(p: pattern_mod.Pattern) -> None:
    global _current_pattern, _pattern_gen
    _current_pattern = p
    _pattern_gen += 1


def _history_pop() -> None:
    global _erase_history
    _erase_history.pop()
    del _history_uebertragbar[len(_erase_history):]
    _manual_items[:] = [m for m in _manual_items if m["step"] < len(_erase_history)]
    _set_current(pattern_mod.Pattern(name=_current_pattern.name, stitches=list(_erase_history[-1])))


def _history_reset() -> None:
    global _erase_history
    _erase_history = [_erase_history[0]]
    _history_uebertragbar[:] = [True]
    _manual_items[:] = [m for m in _manual_items if m["step"] < 1]
    _set_current(pattern_mod.Pattern(name=_current_pattern.name, stitches=list(_erase_history[0])))


@app.post("/api/pattern/preview")
def pattern_preview(body: dict) -> dict:
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    return {**_preview_payload(body), **_erase_state()}


@app.post("/api/pattern/erase")
def pattern_erase(body: dict) -> dict:
    """Loescht alle Stiche innerhalb der aufgezogenen Auswahl (Rechteck, Kreis
    oder frei gezogener Bereich). Koordinaten kommen in mm aus der Vorschau."""
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    try:
        inside = erase_mod.make_region_test(body.get("shape", ""), body.get("points") or [])
    except (ValueError, TypeError, IndexError) as exc:
        raise HTTPException(400, f"Ungueltige Auswahl: {exc}") from exc

    fit, _lx, _ly = _fit_for_body(body)
    new_pattern, removed = erase_mod.erase_region(
        _current_pattern, fit.steps, config.STEPS_PER_MM, inside,
        protect_before=_protect_before(),
    )
    if removed:
        _commit_edit(tok, new_pattern)
    return {**_preview_payload(body), **_erase_state(), "removed": removed}


def _push_history(new_pattern: pattern_mod.Pattern, uebertragbar: bool = False,
                  manual: Optional[list[list[tuple[float, float]]]] = None) -> None:
    """manual: von Hand gezeichnete Linien dieses Schritts (siehe _manual_items)."""
    _erase_history.append(list(new_pattern.stitches))
    _history_uebertragbar.append(uebertragbar)
    for pts in manual or []:
        _manual_items.append({"step": len(_erase_history) - 1, "pts": list(pts),
                              "bounds": _base_bounds() or new_pattern.bounds_mm})
    # Index 0 ist der Urzustand und muss fuer "Alles zuruecknehmen"
    # erhalten bleiben - gekuerzt wird deshalb ab Index 1. Ein weggekuerzter
    # nicht uebertragbarer Schritt wirkt im naechsten weiter.
    if len(_erase_history) > ERASE_HISTORY_MAX:
        del _erase_history[1]
        weg = _history_uebertragbar.pop(1)
        _history_uebertragbar[1] = _history_uebertragbar[1] and weg
        for m in _manual_items:
            m["step"] = max(1, m["step"] - 1) if m["step"] >= 1 else 0
    _set_current(new_pattern)


@app.post("/api/pattern/add-line")
def pattern_add_line(body: dict) -> dict:
    """Fuegt eine in der Vorschau gezeichnete Linie ins Muster ein."""
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    raw = body.get("points") or []
    if len(raw) < 2:
        raise HTTPException(400, "Eine Linie braucht mindestens zwei Punkte")

    fit, _lx, _ly = _fit_for_body(body)
    if fit.scale <= 0:
        raise HTTPException(400, "Muster hat keine Ausdehnung")

    # Vorschau-mm -> Musterkoordinaten. fit_pattern() rechnet
    #   x_vorschau = spiegeln(drehen(x_muster - cx)) * scale
    # also zurueck: x_muster = zurueckdrehen(entspiegeln(x_vorschau / scale)) + cx.
    _wm, _hm, mirror_x, mirror_y = _fit_params(body)
    rot = _rotation(body)
    min_x, min_y, max_x, max_y = _base_bounds() or _current_pattern.bounds_mm
    cx, cy = (min_x + max_x) / 2.0, (min_y + max_y) / 2.0

    # Erst in Vorschau-mm auf Stichlaenge abtasten, dann umrechnen: so stimmt
    # der Stichabstand im Ergebnis unabhaengig von der Skalierung.
    stitch_mm = max(0.3, float(body.get("stitch_mm", 1.6)))
    sampled = _resample([(float(p[0]), float(p[1])) for p in raw], stitch_mm)
    pattern_pts = []
    for x, y in sampled:
        ux, uy = transform.from_frame(x / fit.scale, y / fit.scale, mirror_x, mirror_y, rot)
        pattern_pts.append((ux + cx, uy + cy))

    try:
        new_pattern, at, added = _linie_einfuegen(_current_pattern, pattern_pts, _insert_protect())
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc

    # Merken, damit die Linie eine spaetere Neukonvertierung uebersteht
    _commit_edit(tok, new_pattern, uebertragbar=True, manual=[pattern_pts])
    return {**_preview_payload(body), **_erase_state(), "added": added, "at": at}


def _linie_einfuegen(pattern: pattern_mod.Pattern, pts, protect: int):
    """Wie erase.insert_polyline - aber der Rueckweg vom Linienende zum
    naechsten Stich des Musters wird ein Sprung, wenn er weit ist. Frueher
    blieb er ein normaler Stich: eine Linie neben dem Motiv wurde mit einem
    langen GENAEHTEN Faden zurueckverbunden (bis 60 mm), den weder Vorschau
    noch Sprungpruefung als Sprung zeigten."""
    neu, at, n = erase_mod.insert_polyline(pattern, pts, protect_before=protect)
    st = neu.stitches
    j = at + n
    if 0 < j < len(st) and st[j].cmd == pattern_mod.STITCH:
        a = st[j - 1]
        if max(abs(st[j].x_mm - a.x_mm), abs(st[j].y_mm - a.y_mm)) > 2.0:
            st = list(st)
            st[j] = pattern_mod.Stitch(st[j].x_mm, st[j].y_mm, pattern_mod.JUMP, st[j].kind)
            neu = pattern_mod.Pattern(name=neu.name, stitches=st)
    return neu, at, n


def _insert_protect() -> int:
    """Ab wo eine neue Linie/Fuellung eingefuegt werden darf.

    Nie innerhalb der Sprungkette am Anfang (siehe _collapse_travel): dort
    kostet der Weg zwischen zwei Datensaetzen nichts, weil die ganze Kette auf
    den echten Anfang gelegt wird. Eine Linie mitten in der Kette machte die
    restlichen Datensaetze zu 9-12 mm weiten Nadelwegen."""
    k = 0
    st = _current_pattern.stitches
    while k < len(st) and st[k].cmd == pattern_mod.JUMP:
        k += 1
    kette = k if 2 <= k < len(st) else 0
    return max(_protect_before(), kette)


def _resample(points: list[tuple[float, float]], spacing: float) -> list[tuple[float, float]]:
    """Punkte gleichmaessig auf spacing abtasten (wie png_import._resample_polyline)."""
    if len(points) < 2:
        return points
    out = [points[0]]
    acc = 0.0
    for (x0, y0), (x1, y1) in zip(points, points[1:]):
        seg = ((x1 - x0) ** 2 + (y1 - y0) ** 2) ** 0.5
        if seg == 0:
            continue
        pos = 0.0
        while acc + (seg - pos) >= spacing:
            pos += spacing - acc
            t = pos / seg
            out.append((x0 + (x1 - x0) * t, y0 + (y1 - y0) * t))
            acc = 0.0
        acc += seg - pos
    if out[-1] != points[-1]:
        out.append(points[-1])
    return out


def _speed_spm(body: dict) -> float:
    """Naehgeschwindigkeit fuer die Sprungpruefung.

    Waehrend ein Auftrag laeuft oder pausiert, gilt die WIRKLICH gemessene
    Nadelperiode - genauer geht es nicht. Sonst gilt die Angabe aus der
    Oberflaeche: ein alter Messwert wuerde sonst dauerhaft die Eingabe
    ueberstimmen und man koennte nicht mehr durchspielen, was bei einer
    anderen Pedalstellung passiert.
    """
    active = feeder.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR)
    if active and feeder.status.period_ms > 0:
        return 60000.0 / feeder.status.period_ms
    try:
        v = float(body.get("stitches_per_min") or 0)
    except (TypeError, ValueError):
        v = 0.0
    return v if v > 0 else jumps_mod.DEFAULT_STITCHES_PER_MIN


@app.post("/api/goto-first")
def goto_first(body: dict) -> dict:
    """Faehrt den Rahmen auf die Position des ersten Stichs.

    Zuerst CENTER (der einzige Punkt, den die Firmware sicher kennt), dann
    eine Relativfahrt dorthin - so ist die Position eindeutig, egal wo der
    Rahmen vorher stand. Praktisch, um vor dem Start zu sehen, wo das Muster
    wirklich anfaengt."""
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        if _current_pattern is None:
            raise HTTPException(400, "Kein Muster geladen")
        _require_homed()
        fit, _lx, _ly = _fit_for_body(body)
        if _first_point(fit.steps) is None:
            raise HTTPException(400, "Muster enthaelt keine Stiche")
        # Exakt derselbe Weg wie beim Sticken-Start, damit beides garantiert
        # an derselben Stelle endet.
        first = _goto_first_position(fit)
    return {
        "ok": True,
        "x_mm": round(first[0] / config.STEPS_PER_MM, 2),
        "y_mm": round(first[1] / config.STEPS_PER_MM, 2),
        "distance_mm": round(max(abs(first[0]), abs(first[1])) / config.STEPS_PER_MM, 2),
    }


def _stitch_row(s: pattern_mod.Stitch) -> list:
    """Stich für die Musterdatei. Die Herkunft (z.B. Verbinder) wird nur
    mitgeschrieben, wenn es eine gibt - alte Dateien bleiben lesbar."""
    return [s.x_mm, s.y_mm, s.cmd, s.kind] if s.kind else [s.x_mm, s.y_mm, s.cmd]


def _stitch_from_row(r: list) -> pattern_mod.Stitch:
    return pattern_mod.Stitch(float(r[0]), float(r[1]), r[2], r[3] if len(r) > 3 else "")


@app.get("/api/patterns")
def list_saved_patterns() -> dict:
    return {"patterns": storage.list_patterns()}


@app.post("/api/patterns/save")
def save_current_pattern(body: dict) -> dict:
    """Legt das aktuelle Muster - inklusive aller Bearbeitungen - als Datei ab."""
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    name = (body.get("name") or _current_pattern.name or "muster").strip()
    try:
        stem = storage.save_pattern(
            name, [_stitch_row(s) for s in _current_pattern.stitches],
            base_bounds=_base_bounds(),
            generated=_pattern_source not in ("file", "saved"),
        )
    except (ValueError, OSError) as exc:
        raise HTTPException(400, f"Speichern fehlgeschlagen: {exc}") from exc
    return {"ok": True, "name": stem, "patterns": storage.list_patterns()}


# Dateiendungen, die das Stickprogramm in die Musterablage schicken darf.
_IMPORT_EXTS = {".dst", ".pes", ".jef", ".exp", ".vp3", ".xxx", ".pec", ".u01", ".svg"}


@app.post("/api/patterns/import")
async def import_pattern_file(request: Request, name: str, ext: str = "dst",
                              overwrite: bool = False) -> dict:
    """Legt eine Stickdatei direkt als gespeichertes Muster ab.

    Fuer den Export im Stickprogramm ("im Stickbackend als Muster speichern"):
    das Ergebnis ist dasselbe wie Datei laden + "Speichern" - gleicher
    Lader, gleiche Bezugsflaeche -, nur ohne den Umweg. Das gerade geladene
    Muster und ein laufender Auftrag bleiben unberuehrt; hier wird nur die
    Ablage beschrieben.

    Body: die Datei als rohe Bytes. Gibt es den Namen schon und ist
    overwrite nicht gesetzt, entsteht "Name (2)" usw. - eine im Backend
    bearbeitete Fassung wird so nie still ersetzt.
    """
    suffix = "." + ext.lower().lstrip(".")
    if suffix not in _IMPORT_EXTS:
        raise HTTPException(400, f"Dateiformat '{ext}' wird nicht unterstuetzt")
    data = await request.body()
    if not data:
        raise HTTPException(400, "Leere Datei")
    name = (name or "").strip()
    with tempfile.NamedTemporaryFile(suffix=suffix, delete=False) as tmp:
        tmp.write(data)
        tmp_path = Path(tmp.name)
    try:
        loaded = pattern_mod.load_pattern(tmp_path)
    except Exception as exc:
        raise HTTPException(400, f"Muster konnte nicht gelesen werden: {exc}") from exc
    finally:
        tmp_path.unlink(missing_ok=True)
    if not loaded.stitches:
        raise HTTPException(400, "Die Datei enthaelt keine Stiche")
    try:
        ziel = name
        if not overwrite:
            k = 2
            while storage.pattern_exists(ziel):
                ziel = f"{name} ({k})"
                k += 1
        stem = storage.save_pattern(
            ziel, [_stitch_row(s) for s in loaded.stitches],
            base_bounds=loaded.bounds_mm,
            generated=suffix == ".svg",
        )
    except (ValueError, OSError) as exc:
        raise HTTPException(400, f"Speichern fehlgeschlagen: {exc}") from exc
    return {"ok": True, "name": ziel, "id": stem, "stitches": loaded.stitch_count}


@app.post("/api/patterns/load")
def load_saved_pattern(body: dict) -> dict:
    _require_no_job()
    name = (body.get("name") or "").strip()
    try:
        data = storage.load_pattern_file(name)
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc
    if data is None:
        raise HTTPException(404, f"Muster '{name}' nicht gefunden")
    bb = data.get("base_bounds")
    _load_new_pattern(pattern_mod.Pattern(
        name=data.get("name", name),
        stitches=[_stitch_from_row(r) for r in data.get("stitches", [])],
    ), base_bounds=tuple(bb) if bb and len(bb) == 4 else None,
        # Selbst erzeugt (PNG/SVG)? Dann braucht es weiter die Vernaehstiche
        # des Hosts - eine Stickdatei bringt eigene mit, ein PNG-Muster nicht.
        source="saved-gen" if data.get("generated") else "saved")
    fit = transform.fit_pattern(
        _current_pattern, limit_x_steps=_limit(0), limit_y_steps=_limit(1),
        bounds_mm=_base_bounds())
    return {
        **_pattern_response(_current_pattern, fit, _limit(0), _limit(1)), **_erase_state(),
        "part_of": data.get("part_of"),
    }


# {name:path}: ein gespeicherter Name mit "/" ("Herz 1/2") liess sich sonst
# nie loeschen - der Router sieht den dekodierten Schraegstrich als Pfadgrenze.
@app.delete("/api/patterns/{name:path}")
def delete_saved_pattern(name: str) -> dict:
    try:
        ok = storage.delete_pattern(name)
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc
    if not ok:
        raise HTTPException(404, f"Muster '{name}' nicht gefunden")
    return {"ok": True, "patterns": storage.list_patterns()}


@app.post("/api/set-center")
def set_center(body: dict) -> dict:
    """Erklaert die AKTUELLE Rahmenposition zur neuen Mustermitte.

    Der eingespannte Stoff sitzt selten genau mittig im X/Y-Schlitten. Statt
    ihn umzuspannen, faehrt man mit den Pfeiltasten dorthin, wo die
    Mustermitte liegen soll, und setzt sie hier. Ab dann wird alles auf
    diesen Punkt bezogen.

    Der nutzbare Weg schrumpft dabei um den Betrag der Verschiebung (siehe
    _limit) - so kann das Muster auch bei versetzter Mitte nie gegen den
    Anschlag fahren.
    """
    global _center_offset
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        _require_homed()
        if body.get("reset"):
            _center_offset = (0, 0)
        else:
            try:
                x, y, _p = machine.status()
            except MachineError as exc:
                raise HTTPException(400, f"Position nicht abfragbar: {exc}") from exc
            for i, v in enumerate((x, y)):
                if abs(v) > _limits[i]:
                    raise HTTPException(
                        400,
                        "Diese Position liegt ausserhalb des vermessenen Rahmens - "
                        "als Mustermitte waere kein Weg mehr zum Sticken uebrig.",
                    )
            _center_offset = (int(x), int(y))
    return {"ok": True, **_center_info()}


@app.post("/api/trace")
def trace(body: dict) -> dict:
    """Faehrt Bezugspunkte des Musters an, damit man den eingespannten Stoff
    danach ausrichten kann.

    Der X/Y-Schlitten ist vermessen, der eingespannte STOFFRAHMEN aber nicht -
    er sitzt dort, wo man ihn festgeklemmt hat. Diese Fahrt macht sichtbar,
    wo das Muster tatsaechlich landet, sodass man den Stoff nachjustieren
    kann. Nichts wird gespeichert; es geht rein ums Ausrichten.

    mode="center"  Mustermitte
    mode="corner"  EINE Ecke, Nummer in "index" (0..3, gegen den Uhrzeigersinn
                   ab links unten). Einzeln, damit man in Ruhe schauen kann.
    """
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        _require_homed()
        return _trace(body)


def _trace(body: dict) -> dict:
    mode = body.get("mode", "center")
    # Vorgabe: langsam und beobachtbar. 0 = volle Geschwindigkeit.
    step_mm = float(body.get("step_mm", 3.0))

    if mode == "center":
        target = (0, 0)
        label = "Mustermitte"
    else:
        if _current_pattern is None:
            raise HTTPException(400, "Kein Muster geladen")
        fit, _lx, _ly = _fit_for_body(body)
        pts = [(x, y) for x, y, c in fit.steps if c in (pattern_mod.STITCH, pattern_mod.JUMP)]
        if not pts:
            raise HTTPException(400, "Muster enthaelt keine Stiche")
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        ecken = [(min(xs), min(ys)), (max(xs), min(ys)), (max(xs), max(ys)), (min(xs), max(ys))]
        namen = ["links unten", "rechts unten", "rechts oben", "links oben"]
        idx = max(0, min(3, int(body.get("index", 0))))
        target, label = ecken[idx], namen[idx]

    _goto_machine(_to_machine(target), step_mm=step_mm)
    return {
        "ok": True,
        "mode": mode,
        "label": label,
        "point_mm": [round(target[0] / config.STEPS_PER_MM, 2),
                     round(target[1] / config.STEPS_PER_MM, 2)],
    }


@app.post("/api/pattern/jumps")
def pattern_jumps(body: dict) -> dict:
    """Meldet Bewegungen, die zwischen zwei Nadeleinstichen nicht schaffbar sind."""
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    fit, _lx, _ly = _fit_for_body(body)
    spm = _speed_spm(body)
    # Der Rahmen steht beim ersten Nadelstich bereits AUF dem ersten Stich
    # (siehe _goto_first_position) - die Anfahrt dorthin passiert vor dem
    # Naehen und ist deshalb keine kritische Bewegung.
    critical = jumps_mod.analyze(
        fit.steps, config.STEPS_PER_MM, spm, start=_first_point(fit.steps) or (0, 0)
    )
    limit_steps = jumps_mod.max_move_steps(spm)
    # Wie viele NADELEREIGNISSE liegen vor jedem Eintrag? Nur damit laesst
    # sich die Restzahl gegen den Fortschritt (feeder done) verrechnen -
    # Farbwechsel zaehlen dort naemlich nicht mit.
    stitch_no: list[int] = []
    n = 0
    for _x, _y, c in fit.steps:
        stitch_no.append(n)
        if c in (pattern_mod.STITCH, pattern_mod.JUMP):
            n += 1
    active = feeder.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR)
    return {
        "stitches_per_min": round(spm, 1),
        "measured": active and feeder.status.period_ms > 0,
        "max_move_mm": round(limit_steps / config.STEPS_PER_MM, 2),
        "count": len(critical),
        "worst_mm": round(max((c.distance_mm for c in critical), default=0.0), 2),
        "total_stitches": n,
        "jumps": [
            {
                **diag,
                "index": c.index,
                # Der Feeder zaehlt die Vernaehstiche vor dem Muster mit - ohne
                # sie verschwaende die Warnung 3 Stiche ZU FRUEH.
                "at_stitch": stitch_no[c.index] + _head_ties(),
                "from": [round(c.from_mm[0], 2), round(c.from_mm[1], 2)],
                "to": [round(c.to_mm[0], 2), round(c.to_mm[1], 2)],
                "distance_mm": round(c.distance_mm, 2),
                "needed_ms": round(c.needed_ms, 1),
                "available_ms": round(c.available_ms, 1),
                # Wie langsam muss die Maschine an DIESER Stelle hoechstens
                # laufen, damit der Rahmen die Strecke schafft?
                "max_spm": round(60000.0 / (c.needed_ms * 2), 0) if c.needed_ms > 0 else 0,
            }
            # Alle Stellen, nicht nur die ersten 400: die Live-Warnung sucht
            # darin die naechste kritische Stelle - fehlte sie, meldete die
            # Oberflaeche "keine kritische Stelle mehr", obwohl noch welche kamen.
            for c, diag in zip(critical,
                               jumps_mod.diagnose(_current_pattern, fit.steps,
                                                  critical, fit.scale))
        ],
    }


def _preview_to_pattern(body: dict, fit: transform.FitResult):
    """Umrechnung Vorschau-mm -> Musterkoordinaten (Umkehr von fit_pattern).

    Wird gebraucht, sobald etwas NEUES aus der Vorschau ins Muster soll -
    gezeichnete Linien, Fuellungen. Der Radierer geht den umgekehrten Weg
    (Stiche nach vorne rechnen), weil das dort ohne Umkehrung auskommt.
    """
    _wm, _hm, mirror_x, mirror_y = _fit_params(body)
    rot = _rotation(body)
    # Derselbe GANZZAHLIGE Anker wie in fit_pattern - mit der ungerundeten
    # Box-Mitte laegen neu gezeichnete Linien bis zu einem halben Schritt daneben.
    ax, ay = fit.anchor_steps
    spm = config.STEPS_PER_MM

    def zurueck(x, y):
        ux, uy = transform.from_frame(x, y, mirror_x, mirror_y, rot)
        return ux + ax / spm, uy + ay / spm
    return zurueck


def _region_from_body(body: dict):
    """Markierten Bereich aus der Anfrage lesen. None = ganzes Muster.

    Mehrere Bereiche sind erlaubt ("regions"): fuer ein Teilstueck markiert
    man selten eine einzige zusammenhaengende Flaeche - bei einem Schriftzug
    ist jeder Buchstabe eine eigene Insel.
    """
    regionen = body.get("regions")
    if regionen:
        tests = []
        for r in regionen:
            try:
                tests.append(erase_mod.make_region_test(r.get("shape"), r.get("points") or []))
            except (ValueError, TypeError, IndexError, AttributeError) as exc:
                raise HTTPException(400, f"Ungueltige Auswahl: {exc}") from exc
        if not tests:
            return None
        return lambda x, y: any(t(x, y) for t in tests)

    shape = body.get("shape")
    pts = body.get("points") or []
    if not shape or not pts:
        return None
    try:
        return erase_mod.make_region_test(shape, pts)
    except (ValueError, TypeError, IndexError) as exc:
        raise HTTPException(400, f"Ungueltige Auswahl: {exc}") from exc


def _region_bbox(body: dict) -> Optional[tuple[float, float, float, float]]:
    """Umschliessendes Rechteck aller markierten Bereiche (Vorschau-mm).

    Ein Kreis ist ueber Mittelpunkt und einen Randpunkt beschrieben - die
    beiden Punkte allein ergaeben also eine viel zu kleine Box."""
    formen = body.get("regions") or ([{"shape": body.get("shape"),
                                       "points": body.get("points")}]
                                     if body.get("shape") else [])
    kaesten = []
    for r in formen:
        pts = [(float(p[0]), float(p[1])) for p in (r.get("points") or [])]
        if not pts:
            continue
        if r.get("shape") == "circle" and len(pts) >= 2:
            rad = math.hypot(pts[1][0] - pts[0][0], pts[1][1] - pts[0][1])
            kaesten.append((pts[0][0] - rad, pts[0][1] - rad,
                            pts[0][0] + rad, pts[0][1] + rad))
        else:
            kaesten.append((min(p[0] for p in pts), min(p[1] for p in pts),
                            max(p[0] for p in pts), max(p[1] for p in pts)))
    if not kaesten:
        return None
    return (min(k[0] for k in kaesten), min(k[1] for k in kaesten),
            max(k[2] for k in kaesten), max(k[3] for k in kaesten))


def _befehle_aufraeumen(liste: list[pattern_mod.Stitch], ab: int = 0) -> list[pattern_mod.Stitch]:
    """Fadenschnitte/Farbwechsel nach dem Aufteilen bereinigen (ab Index ab):
    keine vor dem ersten und nach dem letzten Stich, keine doppelten
    hintereinander (ein Farbwechsel schlaegt einen Fadenschnitt). Sonst
    hielte die Maschine fuer nichts an."""
    pause = (pattern_mod.COLOR_CHANGE, pattern_mod.TRIM)
    pos = (pattern_mod.STITCH, pattern_mod.JUMP)
    out = list(liste[:ab])
    for s in liste[ab:]:
        if s.cmd in pause:
            if not any(t.cmd in pos for t in out):
                continue
            if out and out[-1].cmd in pause:
                if s.cmd == pattern_mod.COLOR_CHANGE:
                    out[-1] = s
                continue
        out.append(s)
    letzter = max((i for i, s in enumerate(out) if s.cmd in pos), default=-1)
    return out[:max(ab, letzter + 1)] + [s for s in out[max(ab, letzter + 1):] if s.cmd not in pause]


@app.post("/api/pattern/split-part")
def pattern_split_part(body: dict) -> dict:
    """Trennt den markierten Bereich als eigenes Teilstueck ab.

    Zweck: dicke Aussenlinien und feine Schrift lassen sich nicht in einem
    Durchgang sticken - sie brauchen unterschiedliche Stichbreiten. Also
    wird das Motiv in zwei Vorlagen zerlegt, die nacheinander gestickt
    werden.

    Der abgetrennte Teil wird als Vorlage abgelegt und bekommt dabei die
    Bezugsflaeche des GANZEN Musters mit. Ohne die wuerde er beim spaeteren
    Laden auf die volle Zielbreite aufgezogen und mittig gesetzt - er laege
    dann nicht mehr ueber dem ersten Stickgang.
    """
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)

    inside = _region_from_body(body)
    if inside is None:
        raise HTTPException(400, "Kein Bereich markiert")
    name = (body.get("name") or "").strip()
    if not name:
        raise HTTPException(400, "Bitte einen Namen fuer das Teilstueck angeben")
    try:
        schon_da = storage.pattern_exists(name)
    except ValueError as exc:
        raise HTTPException(400, f"Speichern fehlgeschlagen: {exc}") from exc
    if schon_da and not _flag(body, "overwrite", False):
        # Frueher still ueberschrieben: zweimal mit dem vorgeschlagenen Namen
        # abgetrennt, und das erste Teilstueck war weg.
        raise HTTPException(409, f"Ein gespeichertes Muster '{name}' gibt es schon - bitte einen anderen "
                                 "Namen waehlen.")

    fit, _lx, _ly = _fit_for_body(body)
    bezug = _base_bounds() or _current_pattern.bounds_mm
    protect = _protect_before()

    # Der Test gilt in VORSCHAU-Koordinaten - dort hat der Nutzer markiert.
    vorschau = {i: (x / config.STEPS_PER_MM, y / config.STEPS_PER_MM)
                for i, (x, y, _c) in enumerate(fit.steps)}

    drin: list[pattern_mod.Stitch] = []
    draussen: list[pattern_mod.Stitch] = []
    # Faellt mitten aus einer Naht ein Stueck weg, ist sie dort unterbrochen -
    # der naechste erhaltene Stich muss deshalb ein Sprung sein. Sonst wuerde
    # die Maschine die Luecke als einen einzelnen, viel zu weiten Stich fahren.
    luecke = {"drin": True, "draussen": True}

    def anhaengen(ziel: list, schluessel: str, s: pattern_mod.Stitch) -> None:
        if luecke[schluessel] and s.cmd == pattern_mod.STITCH:
            s = pattern_mod.Stitch(s.x_mm, s.y_mm, pattern_mod.JUMP, s.kind)
        luecke[schluessel] = False
        ziel.append(s)

    for i, s in enumerate(_current_pattern.stitches):
        px, py = vorschau.get(i, (0.0, 0.0))
        if s.cmd in (pattern_mod.COLOR_CHANGE, pattern_mod.TRIM):
            # In BEIDE Teile: frueher bekam das Teilstueck keinen einzigen
            # Fadenschnitt/Farbwechsel - die Spruenge zwischen den Buchstaben
            # eines Schriftzugs liefen dann ohne "langsam von Hand"-Pause.
            draussen.append(s)
            if i >= protect:
                drin.append(s)
        elif s.cmd == pattern_mod.END:
            draussen.append(s)
        elif i < protect:
            # Schon Genaehtes bleibt, wo es ist - es laesst sich nicht mehr
            # in einen zweiten Durchgang verschieben.
            anhaengen(draussen, "draussen", s)
        elif inside(px, py):
            anhaengen(drin, "drin", s)
            luecke["draussen"] = True
        else:
            anhaengen(draussen, "draussen", s)
            luecke["drin"] = True

    drin = _befehle_aufraeumen(drin)
    draussen = _befehle_aufraeumen(draussen, ab=protect)
    if not any(s.cmd in (pattern_mod.STITCH, pattern_mod.JUMP) for s in drin):
        raise HTTPException(400, "In dem markierten Bereich liegen keine Stiche")
    if not any(s.cmd in (pattern_mod.STITCH, pattern_mod.JUMP) for s in draussen):
        raise HTTPException(400, "Die Markierung umfasst das ganze Muster - dann bleibt nichts uebrig")

    try:
        stem = storage.save_pattern(
            name, [_stitch_row(s) for s in drin],
            base_bounds=bezug,
            part_of=_current_pattern.name,
            generated=_pattern_source not in ("file", "saved"),
        )
    except (ValueError, OSError) as exc:
        raise HTTPException(400, f"Speichern fehlgeschlagen: {exc}") from exc

    _commit_edit(tok, pattern_mod.Pattern(name=_current_pattern.name, stitches=draussen))
    return {
        **_preview_payload(body), **_erase_state(),
        "part_name": stem,
        "part_stitches": len(drin),
        "rest_stitches": len(draussen),
        "patterns": storage.list_patterns(),
    }


def _bloecke(stitches: list[pattern_mod.Stitch]):
    """Zerlegt an Farbwechsel/TRIM/END: ("seg", [Stiche...]) und ("cmd", Befehl)
    in Originalreihenfolge. Ueber diese Grenzen hinweg darf nichts umsortiert,
    verschmolzen oder neu abgetastet werden."""
    seg: list[pattern_mod.Stitch] = []
    for s in stitches:
        if s.cmd in (_CC, _TRIM, _END):
            if seg:
                yield "seg", seg
                seg = []
            yield "cmd", s
        else:
            seg.append(s)
    if seg:
        yield "seg", seg


def _je_block(pattern: pattern_mod.Pattern, protect: int, fn,
              angefangen_festhalten: bool = False) -> tuple[pattern_mod.Pattern, dict]:
    """Eine Optimierung (fn: Muster -> (Muster, Kennzahlen)) Block fuer Block
    anwenden - die Befehle dazwischen bleiben an ihrer Stelle. resample,
    single_stroke und connect_along_lines warfen sie sonst weg.

    angefangen_festhalten: fuer umsortierende Verfahren. Pausiert der Auftrag
    mitten in einem Nahtstueck, bleibt dessen Rest unveraendert an seiner
    Stelle - sonst fehlte der Stich vom letzten genaehten zum ersten
    ungenaehten Punkt."""
    k = protect
    if angefangen_festhalten and protect > 0:
        while k < len(pattern.stitches) and pattern.stitches[k].cmd == pattern_mod.STITCH:
            k += 1
    out = list(pattern.stitches[:k])
    info: dict = {}
    for art, inhalt in _bloecke(pattern.stitches[k:]):
        if art == "cmd":
            out.append(inhalt)
            continue
        neu, teil = fn(pattern_mod.Pattern(name=pattern.name, stitches=inhalt))
        out.extend(neu.stitches)
        for k, v in (teil or {}).items():
            if isinstance(v, bool) or not isinstance(v, (int, float)):
                info.setdefault(k, v)
            elif isinstance(v, int):
                info[k] = info.get(k, 0) + v
            else:
                info[k] = max(info.get(k, v), v)
    return pattern_mod.Pattern(name=pattern.name, stitches=out), info


@app.post("/api/pattern/restyle")
def pattern_restyle(body: dict) -> dict:
    """Aendert die Stichart eines bereits geladenen Musters.

    Damit lassen sich Strichbreite, Satin und Dreifachstich auch auf
    importierte Stick- und SVG-Dateien anwenden, nicht nur auf frisch
    konvertierte Bilder. Ist ein Bereich markiert, gilt die Aenderung NUR
    dort - der Rest bleibt an seiner Stelle und in seiner Reihenfolge.
    """
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)

    style = body.get("style", "single")
    if style not in png_import.STITCH_STYLES:
        raise HTTPException(400, f"Unbekannte Stichart: {style}")

    fit, _lx, _ly = _fit_for_body(body)
    scale = fit.scale or 1.0
    spm = _speed_spm(body)
    # Alle Laengen sind in VORSCHAU-mm gedacht (so sieht der Nutzer sie),
    # gearbeitet wird aber in Musterkoordinaten - deshalb durch die
    # Skalierung teilen.
    requested_width = max(0.0, float(body.get("line_width_mm") or 0.0))
    max_width = jumps_mod.max_satin_width_mm(spm, config.STEPS_PER_MM)
    width_mm = min(requested_width, max_width) if style == "satin" else requested_width
    stitch_mm = max(0.2, float(body.get("stitch_mm", 1.6)))
    density_mm = max(0.05, float(body.get("satin_density_mm") or config.THREAD_WIDTH_MM))
    # Die Oberflaeche schickt "underlay" - frueher wurde nur "satin_underlay"
    # gelesen, das Haekchen "Unterlage" war wirkungslos.
    underlay = _flag(body, "satin_underlay", _flag(body, "underlay", True))

    inside = _region_from_body(body)
    protect = _protect_before()
    head = _current_pattern.stitches[:protect]
    tail = _current_pattern.stitches[protect:]

    # Bereichstest arbeitet in Vorschau-mm -> Stiche dorthin rechnen
    _wm, _hm, mirror_x, mirror_y = _fit_params(body)
    rot = _rotation(body)
    min_x, min_y, max_x, max_y = _base_bounds() or _current_pattern.bounds_mm
    cx, cy = (min_x + max_x) / 2.0, (min_y + max_y) / 2.0
    to_preview = lambda s: transform.to_frame((s.x_mm - cx) * scale, (s.y_mm - cy) * scale,  # noqa: E731
                                              mirror_x, mirror_y, rot)

    out: list[pattern_mod.Stitch] = list(head)
    geaendert = 0
    # Block fuer Block zwischen Farbwechseln/Fadenschnitten: frueher fielen
    # hier ALLE Farbwechsel und TRIM-Pausen weg (auch die, die "Spruenge
    # entfernen" vor weiten Bruecken setzt) - die Bruecke fuhr dann in einem
    # Nadelstich, ein mehrfarbiges Muster wurde einfarbig.
    for art, inhalt in _bloecke(tail):
        if art == "cmd":
            out.append(inhalt)
            continue
        runs, _spec = optimize_mod.split_runs(inhalt)
        if inside is None:
            teile = [(r, True) for r in runs]
        else:
            teile = optimize_mod.split_runs_by_region(runs, inside, to_preview)
        for stuecke, betroffen in teile:
            if not betroffen or len(stuecke) < 2:
                if stuecke:
                    out.append(pattern_mod.Stitch(stuecke[0].x_mm, stuecke[0].y_mm, pattern_mod.JUMP,
                                                  stuecke[0].kind))
                    out.extend(stuecke[1:])
                continue
            pts = [(s.x_mm, s.y_mm) for s in stuecke]
            neu, _fertig = png_import.apply_stitch_style(
                [pts], style,
                stitch_mm / scale, width_mm / scale, density_mm / scale, underlay,
            )
            for bahn in neu:
                if not bahn:
                    continue
                out.append(pattern_mod.Stitch(bahn[0][0], bahn[0][1], pattern_mod.JUMP))
                out.extend(pattern_mod.Stitch(x, y, pattern_mod.STITCH) for x, y in bahn[1:])
                geaendert += 1

    _commit_edit(tok, pattern_mod.Pattern(name=_current_pattern.name, stitches=out))
    return {
        **_preview_payload(body), **_erase_state(),
        "style": style,
        "sections": geaendert,
        "line_width_mm": round(width_mm, 2),
        "line_width_limited": style == "satin" and requested_width > max_width + 1e-9,
        "max_line_width_mm": round(max_width, 2),
        "region": inside is not None,
    }


@app.post("/api/pattern/fill-region")
def pattern_fill_region(body: dict) -> dict:
    """Fuellt einen markierten Bereich flaechig aus.

    Fuer wirklich massive Teile ist das der richtige Weg - eine Satinnaht
    traegt nur bis etwa 8 mm, darueber wird der Faden zu lang und bleibt
    haengen."""
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    inside = _region_from_body(body)
    if inside is None:
        raise HTTPException(400, "Kein Bereich markiert")

    bbox = _region_bbox(body)
    if bbox is None:
        raise HTTPException(400, "Kein Bereich markiert")

    fit, _lx, _ly = _fit_for_body(body)
    density = max(0.1, float(body.get("density_mm", 0.45)))
    stitch_mm = max(0.2, float(body.get("stitch_mm", 1.6)))
    bahnen = optimize_mod.scanline_fill(inside, bbox, density, stitch_mm)
    if not bahnen:
        raise HTTPException(400, "Der markierte Bereich ist zu klein zum Fuellen")

    back = _preview_to_pattern(body, fit)
    # Je zusammenhaengender Flaeche ein eigener Zug. Frueher wurden alle
    # Zeilenstuecke zu EINER Naht verbunden - bei einem U-foermigen Lasso
    # oder mehreren markierten Bereichen lief jeder Zeilenwechsel als langer
    # Stich quer ueber die Luecke (bis 34 mm, mit der Nadel im Stoff).
    zuege = _fill_zuege(bahnen, density, stitch_mm)
    merged = _current_pattern
    at, added = None, 0
    linien: list[list[tuple[float, float]]] = []
    for zug in zuege:
        pts = [back(x, y) for x, y in zug]
        if len(pts) < 2:
            continue
        # An der guenstigsten Stelle einfuegen, damit kein langer Weg entsteht
        merged, stelle, n = _linie_einfuegen(merged, pts, _insert_protect())
        at = stelle if at is None else min(at, stelle)
        added += n
        linien.append(pts)
    if not linien:
        raise HTTPException(400, "Der markierte Bereich ist zu klein zum Fuellen")
    _commit_edit(tok, merged, uebertragbar=True, manual=linien)
    return {
        **_preview_payload(body), **_erase_state(),
        "added": added, "at": at, "rows": len(bahnen), "areas": len(linien),
    }


def _fill_zuege(bahnen: list[list[tuple[float, float]]], density_mm: float,
                stitch_mm: float) -> list[list[tuple[float, float]]]:
    """Zeilenstuecke einer Scanline-Fuellung zu Zuegen verbinden.

    Ein Zug folgt von Zeile zu Zeile einem Stueck, das sich mit dem vorigen
    ueberlappt (Pendelnaht). Ist der Uebergang trotzdem weit (Stufe im
    Umriss), beginnt ein neuer Zug - der wird mit einem Sprung angefahren,
    den die Sprungpruefung sieht, statt als langer Stich genaeht."""
    zeilen = max(0.1, density_mm)
    grenze = max(stitch_mm, 3 * zeilen)
    stuecke = []
    for b in bahnen:
        if len(b) < 1:
            continue
        pts = sorted(b)
        stuecke.append((pts[0][1], pts[0][0], pts[-1][0], pts))
    stuecke.sort(key=lambda t: (t[0], t[1]))
    ys = sorted({t[0] for t in stuecke})
    zeile_nr = {y: i for i, y in enumerate(ys)}
    nach_zeile: dict[int, list[int]] = {}
    for i, t in enumerate(stuecke):
        nach_zeile.setdefault(zeile_nr[t[0]], []).append(i)
    benutzt: set[int] = set()
    ketten: list[list[int]] = []
    for i in range(len(stuecke)):
        if i in benutzt:
            continue
        kette = [i]
        benutzt.add(i)
        cur = i
        while True:
            y, a, b, _p = stuecke[cur]
            zn = zeile_nr[y] + 1
            if zn >= len(ys) or ys[zn] - y > 1.5 * zeilen:
                break
            kandidaten = [j for j in nach_zeile.get(zn, []) if j not in benutzt
                          and min(b, stuecke[j][2]) - max(a, stuecke[j][1]) >= -1e-9]
            if not kandidaten:
                break
            nxt = max(kandidaten, key=lambda j: min(b, stuecke[j][2]) - max(a, stuecke[j][1]))
            kette.append(nxt)
            benutzt.add(nxt)
            cur = nxt
        ketten.append(kette)
    zuege: list[list[tuple[float, float]]] = []
    for kette in ketten:
        zug: list[tuple[float, float]] = []
        for j in kette:
            pts = stuecke[j][3]
            if zug:
                ende = zug[-1]
                if math.hypot(pts[-1][0] - ende[0], pts[-1][1] - ende[1]) < \
                        math.hypot(pts[0][0] - ende[0], pts[0][1] - ende[1]):
                    pts = pts[::-1]
                if max(abs(pts[0][0] - ende[0]), abs(pts[0][1] - ende[1])) > grenze:
                    zuege.append(zug)
                    zug = []
            zug.extend(pts)
        if zug:
            zuege.append(zug)
    return [z for z in zuege if len(z) >= 2]


@app.post("/api/svg/resize")
def svg_resize(body: dict) -> dict:
    """SVG in einer anderen Groesse NEU abtasten.

    Nicht die fertigen Stiche strecken: das wuerde die Stichlaenge mitziehen
    (bei 150 % wuerden aus 2 mm Stichen 3 mm). Stattdessen die Umrisse selbst
    in der neuen Groesse abtasten - die Stichlaenge bleibt, wie sie sein soll.
    """
    if _svg_cache is None:
        raise HTTPException(400, "Kein SVG geladen")
    _require_no_job()
    _require_editable()
    if len(_erase_history) > 1 and not _flag(body, "discard_edits", False):
        # Neu abtasten heisst neues Muster - Radieren, Linien, Wegfuehrung und
        # Stichart waren frueher ohne Rueckfrage und ohne Rueckgaengig weg.
        raise HTTPException(409, "Eine andere Breite tastet das SVG neu ab - alle Bearbeitungen "
                                 "(Radieren, Linien, Spruenge entfernen ...) gingen dabei verloren. "
                                 "Erst 'Alles zuruecknehmen' oder die Breite vor dem Bearbeiten waehlen.")
    ziel = float(body.get("width_mm") or 0.0)
    if ziel <= 1.0:
        raise HTTPException(400, "Ungueltige Breite")
    from . import svg_import
    import xml.etree.ElementTree as ET
    with tempfile.NamedTemporaryFile(suffix=".svg", delete=False) as tmp:
        tmp.write(_svg_cache)
        pfad = Path(tmp.name)
    try:
        natuerlich = svg_import.units_per_mm(ET.parse(str(pfad)).getroot()) or (96.0 / 25.4)
        probe = svg_import.load_svg(pfad)
        b = probe.bounds_mm
        breite = b[2] - b[0]
        if breite <= 0:
            raise HTTPException(400, "SVG hat keine Ausdehnung")
        neu = svg_import.load_svg(pfad, units_per_mm_override=natuerlich * breite / ziel)
    finally:
        pfad.unlink(missing_ok=True)
    neu.name = _current_pattern.name if _current_pattern else neu.name
    _load_new_pattern(neu, source="svg")
    return _preview_payload(body)


@app.post("/api/pattern/route")
def pattern_route(body: dict) -> dict:
    """Sprungfreie Wegführung (siehe routing.py).

    Ein eigener, bewusster Schritt - die Datei wird beim Laden NICHT verändert.
    Die eingefügten Verbinder sind markiert und in der Vorschau sichtbar;
    "Rückgängig" bzw. "Alles zurücknehmen" stellt die Datei exakt wieder her.

    Die Nähgeschwindigkeit (stitches_per_min) bestimmt, wie weit sich der
    Rahmen zwischen zwei Nadelstichen bewegen darf: kein Verbinder wird
    länger, und mit split_long werden auch zu lange Originalstiche geteilt.
    Brücken über blanken Stoff, die länger als max_bridge_mm sind, werden
    nicht genäht, sondern zur Pause mit Vernähstichen (0 = immer nähen).
    """
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    if _protect_before() > 0:
        # Die Reihenfolge der Nahtstücke ändert sich - mit einem halb
        # genähten Auftrag passt das nicht zusammen.
        raise HTTPException(400, "Sprünge lassen sich nur vor dem Sticken entfernen, "
                                 "nicht mitten in einem Auftrag.")
    touch = float(body.get("touch_mm") or routing_mod.TOUCH_MM)
    touch = max(0.3, min(5.0, touch))
    try:
        max_bridge = float(body.get("max_bridge_mm", routing_mod.MAX_BRIDGE_MM))
    except (TypeError, ValueError):
        max_bridge = routing_mod.MAX_BRIDGE_MM
    max_bridge = None if max_bridge <= 0 else min(200.0, max_bridge)

    # Die Zeitgrenze der Nadel gilt in MASCHINEN-mm, die Wegführung rechnet in
    # Musterkoordinaten - daher die Skalierung herausrechnen (heute immer 1).
    fit, _lx, _ly = _fit_for_body(body)
    spm = _speed_spm(body)
    limit_mm = (jumps_mod.max_move_steps(spm) / config.STEPS_PER_MM / fit.scale
                if fit.scale > 0 else None)

    _progress_begin("Sprünge werden entfernt")
    try:
        neu, rep = routing_mod.route(
            _current_pattern, touch_mm=touch, progress=_progress_set,
            max_move_mm=limit_mm, max_bridge_mm=max_bridge,
            keep_layers=bool(body.get("keep_layers", True)),
            split_long=bool(body.get("split_long", True)))
    except ValueError as e:
        raise HTTPException(400, str(e))
    finally:
        _progress_end()

    # Ein Lauf, der nichts ändert (zweiter Druck mit denselben Einstellungen),
    # soll keinen leeren Rückgängig-Schritt anlegen.
    if [(s.x_mm, s.y_mm, s.cmd, s.kind) for s in neu.stitches] != \
            [(s.x_mm, s.y_mm, s.cmd, s.kind) for s in _current_pattern.stitches]:
        _commit_edit(tok, neu)
    # Nachprüfen mit genau der Rechnung der Sprungprüfung (ganze Motorschritte).
    fit2, _a, _b = _fit_for_body(body)
    kritisch = jumps_mod.analyze(fit2.steps, config.STEPS_PER_MM, spm,
                                 start=_first_point(fit2.steps) or (0, 0))
    bericht = {**rep.as_dict(), "critical_after": len(kritisch),
               "stitches_per_min": round(spm)}
    return {**_preview_payload(body), **_erase_state(), "routing": bericht,
            "touch_mm": touch, "max_bridge_mm": max_bridge or 0}


@app.post("/api/pattern/original")
def pattern_original(body: dict) -> dict:
    """Die geladene Datei, wie sie war - für den Vorher/Nachher-Vergleich.

    Mit DERSELBEN Platzierung wie das aktuelle Muster, damit beide beim
    Umschalten deckungsgleich übereinanderliegen."""
    if _current_pattern is None or not _erase_history:
        raise HTTPException(400, "Kein Muster geladen")
    orig = pattern_mod.Pattern(name=_current_pattern.name, stitches=list(_erase_history[0]))
    _w, _h, mirror_x, mirror_y = _fit_params(body)
    fit = transform.fit_pattern(orig, mirror_x=mirror_x, mirror_y=mirror_y,
                                bounds_mm=_base_bounds(), rotation=_rotation(body))
    return {"stitches": _encode_steps(fit.steps, orig),
            "stitch_count": orig.stitch_count}


@app.post("/api/pattern/optimize")
def pattern_optimize(body: dict) -> dict:
    """Sprungvermeidung auf dem GELADENEN Muster - egal woher es stammt.

    Dadurch gelten dieselben Verfahren fuer PNG-Konvertierungen wie fuer
    importierte Stick- und SVG-Dateien; bei Letzteren kommt die Reihenfolge
    sonst unveraendert aus der Datei und enthaelt oft vermeidbare Spruenge.
    """
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    mode = body.get("mode", "single_stroke")
    protect = _protect_before()

    fit, _lx, _ly = _fit_for_body(body)
    spm = _speed_spm(body)
    vorher = len(jumps_mod.analyze(fit.steps, config.STEPS_PER_MM, spm,
                                   start=_first_point(fit.steps) or (0, 0)))
    sprünge_vorher = sum(1 for i, (_x, _y, c) in enumerate(fit.steps)
                         if c == pattern_mod.JUMP and i > 0)

    # Die Zeitgrenze der Nadel gilt in MASCHINEN-mm; die Optimierungen
    # rechnen in Musterkoordinaten. Deshalb die Skalierung herausrechnen -
    # sonst waere die Grenze nach jeder Groessenaenderung falsch.
    limit_pattern_mm = (jumps_mod.safe_move_steps(spm) / config.STEPS_PER_MM / fit.scale
                        if fit.scale > 0 else None)

    info: dict = {}
    _progress_begin("Sprungvermeidung laeuft")
    try:
        neu, info = _optimierung_ausfuehren(mode, body, protect, limit_pattern_mm)
    finally:
        _progress_end()

    changed = [(s.x_mm, s.y_mm, s.cmd) for s in neu.stitches] \
        != [(s.x_mm, s.y_mm, s.cmd) for s in _current_pattern.stitches]
    if changed:
        _commit_edit(tok, neu)

    fit2, _a, _b = _fit_for_body(body)
    return {
        **_preview_payload(body), **_erase_state(),
        "mode": mode,
        "info": info,
        "jumps_before": sprünge_vorher,
        "jumps_after": sum(1 for i, (_x, _y, c) in enumerate(fit2.steps)
                           if c == pattern_mod.JUMP and i > 0),
        "critical_before": vorher,
        "critical_after": len(jumps_mod.analyze(fit2.steps, config.STEPS_PER_MM, spm,
                                                start=_first_point(fit2.steps) or (0, 0))),
    }


def _optimierung_ausfuehren(mode: str, body: dict, protect: int,
                            limit_pattern_mm: Optional[float]) -> tuple[pattern_mod.Pattern, dict]:
    info: dict = {}
    if mode == "single_stroke":
        snap = body.get("snap_mm")
        # Toleranz einmal fuer das ganze Muster bestimmen, dann Block fuer Block.
        snap_mm = float(snap) if snap else optimize_mod.suggest_snap(_current_pattern, max_mm=limit_pattern_mm)
        neu, info = _je_block(_current_pattern, protect, lambda p: optimize_mod.single_stroke(
            p, snap_mm=snap_mm, max_move_mm=limit_pattern_mm, progress=_progress_set),
            angefangen_festhalten=True)
    elif mode == "connect":
        detour = float(body.get("max_detour_mm", 120.0))
        neu, info = _je_block(_current_pattern, protect, lambda p: optimize_mod.connect_along_lines(
            p, max_detour_mm=detour))
    elif mode == "order":
        bmin_x, bmin_y, bmax_x, bmax_y = _base_bounds() or _current_pattern.bounds_mm
        neu = jumps_mod.reorder_for_short_moves(
            _current_pattern, protect_before=protect,
            start_mm=((bmin_x + bmax_x) / 2.0, (bmin_y + bmax_y) / 2.0),
            limit_mm=limit_pattern_mm)
    elif mode == "resample":
        abstand = float(body.get("stitch_mm", 1.6))
        neu, info = _je_block(_current_pattern, protect,
                              lambda p: optimize_mod.resample(p, abstand))
        info["before"] = _current_pattern.stitch_count
        info["after"] = neu.stitch_count
    else:
        raise HTTPException(400, f"Unbekannte Optimierung: {mode}")
    return neu, info


_rewind_lock = threading.Lock()


@app.post("/api/rewind")
def rewind(body: dict) -> dict:
    """Nach einem Fadenriss gezielt an eine Stelle und von dort neu naehen.

    Die letzten Stiche wurden zwar gefahren, liegen aber ohne Faden im Stoff.
    Hier wird der Zaehler gesetzt UND der Rahmen an die entsprechende Stelle
    gefahren - sonst wuerde beim Fortsetzen von der falschen Position aus
    genaeht.

    Ziel wahlweise:
      to_stitch  "weiter ab Stich 7500" - dieselbe Zaehlung wie die
                 Stichanzeige (Nadelereignisse ab 1, Vernaehstiche mitgezaehlt)
      delta      relativ zum naechsten Stich, z.B. -1 / +1
      stitches   n Stiche zurueck (aeltere Oberflaechen)
    """
    _require_connected()
    # Zwei schnelle Klicks auf "1 Stich zurueck" duerfen sich nicht
    # ueberholen: Zaehler und Rahmen muessen zur selben Anfrage gehoeren.
    if not _rewind_lock.acquire(blocking=False):
        raise HTTPException(409, "Der Rahmen faehrt noch zur letzten Stelle - kurz warten.")
    try:
        if machine.reset_detected:
            # Nach einem Neustart zaehlt die Firmware ab 0 - ein "Anfahren"
            # meldete Erfolg im verlorenen Koordinatensystem.
            raise HTTPException(400, "Die Firmware hat neu gestartet (Reset/Stromeinbruch) - die Position "
                                     "ist verloren. Auftrag stoppen, HOME ausfuehren, dann fortsetzen.")
        if not _homed():
            # z.B. neu verbunden (der Uno startet dabei neu) oder Endsensor-Abbruch
            raise HTTPException(400, "Die Position ist nicht mehr verlaesslich (neu verbunden, Endsensor "
                                     "oder HOME gescheitert) - Auftrag stoppen, HOME, dann fortsetzen.")
        _motion_abort.clear()
        vorher_farbe = feeder.status.color_index
        naechster = feeder.next_stitch
        # Pausiert an einem Farbwechsel: ob schon umgefaedelt wurde, weiss
        # niemand - der Farbhinweis darf dann nichts behaupten.
        vorher_steps = feeder.steps_snapshot()
        ri = feeder.resume_index
        am_farbwechsel = (feeder.status.state == State.PAUSED_COLOR and 0 < ri <= len(vorher_steps)
                          and vorher_steps[ri - 1][2] == pattern_mod.COLOR_CHANGE)
        try:
            if body.get("to_stitch") not in (None, ""):
                ziel_stich = int(body["to_stitch"])
            elif body.get("delta") not in (None, ""):
                ziel_stich = naechster + int(body["delta"])
            else:
                ziel_stich = naechster - max(1, int(body.get("stitches", 10)))
        except (TypeError, ValueError) as exc:
            raise HTTPException(400, "Stichnummer ist keine ganze Zahl") from exc
        gesamt = feeder.status.total
        if not 1 <= ziel_stich <= gesamt:
            raise HTTPException(400, f"Stich {ziel_stich} gibt es nicht - erlaubt ist 1 bis {gesamt}.")
        try:
            ziel = feeder.seek(ziel_stich)
        except (RuntimeError, ValueError) as exc:
            raise HTTPException(400, str(exc)) from exc

        # Rahmen an die Stelle fahren, an der weitergenaeht wird: der naechste
        # Nadelstich faehrt dann 0 mm und trifft genau diesen Stich.
        # Bis die Fahrt bestaetigt ist, sperrt seek() das "Weiter" - sonst
        # naehte der naechste Nadelstich die ganze Reststrecke in einem Zug.
        steps = feeder.steps_snapshot()
        punkt = (steps[ziel][0], steps[ziel][1])
        try:
            try:
                step_mm = float(body.get("step_mm", 2.0))
            except (TypeError, ValueError):
                step_mm = 2.0
            _goto_machine(punkt, step_mm)
        except Exception as exc:
            grund = str(exc).rstrip(". ")
            if isinstance(exc, MachineError) and not machine.faulted and not machine.reset_detected:
                text = (f"Rahmen konnte nicht zu Stich {ziel_stich} fahren: {grund}. "
                        "'Weiter' bleibt gesperrt - noch einmal anfahren lassen.")
            else:
                text = (f"Rahmen konnte nicht zu Stich {ziel_stich} fahren: {grund}. "
                        "'Weiter' bleibt gesperrt - Auftrag stoppen.")
            feeder.frame_failed(text)
            if isinstance(exc, MachineError):
                raise HTTPException(400, text) from exc
            raise
        feeder.frame_arrived()

        # Ueber einen Farbwechsel hinweg gehoert das Ziel zu einer anderen
        # Garnfarbe - ohne Hinweis naehte man mit der falschen weiter.
        farbe = feeder.status.color_index
        hinweis = None
        if farbe != vorher_farbe:
            if am_farbwechsel:
                hinweis = (f"Stich {ziel_stich} gehoert zu Farbe {farbe + 1} von "
                           f"{feeder.status.color_changes_total + 1}. Vor dem Fortsetzen muss "
                           f"diese Farbe eingefaedelt sein.")
            else:
                hinweis = (f"Stich {ziel_stich} gehoert zu Farbe {farbe + 1} von "
                           f"{feeder.status.color_changes_total + 1} - eingefaedelt war bisher Farbe "
                           f"{vorher_farbe + 1}. Vor dem Fortsetzen das Garn wechseln.")
        return {"ok": True, "index": ziel, "stitch": ziel_stich, "done": feeder.status.done,
                "total": gesamt, "color_index": farbe, "color_hint": hinweis,
                "message": feeder.status.message, "moved_to": list(punkt)}
    finally:
        _rewind_lock.release()


@app.post("/api/dry-run")
def dry_run(body: dict) -> dict:
    """Faehrt das Muster ohne laufende Naehmaschine ab.

    Zweck: sehen, wo das Motiv wirklich landet und ob der Rahmen irgendwo
    anstoesst - bevor zum ersten Mal eine Nadel im Stoff war. Es wird nur
    eine Auswahl der Stichpunkte angefahren; jeden einzelnen abzufahren
    wuerde so lange dauern wie das Sticken selbst.
    """
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        if _current_pattern is None:
            raise HTTPException(400, "Kein Muster geladen")
        if feeder.status.state == State.RUNNING:
            raise HTTPException(400, "Erst pausieren - es laeuft gerade ein Auftrag")
        # Ohne HOME sind die Zielpunkte bedeutungslos (Rahmen faehrt "irgendwohin").
        _require_homed()
        return _dry_run(body)


def _dry_run(body: dict) -> dict:
    fit, _lx, _ly = _fit_for_body(body)
    punkte = [(x, y) for x, y, c in _machine_steps(fit)
              if c in (pattern_mod.STITCH, pattern_mod.JUMP)]
    if not punkte:
        raise HTTPException(400, "Muster enthaelt keine Stiche")

    # Auf eine ueberschaubare Zahl Stuetzpunkte ausduennen - die Aussage
    # ("passt der Weg in den Rahmen") braucht nicht jeden Stich.
    hoechstens = max(20, min(400, int(body.get("max_points", 200))))
    schritt = max(1, len(punkte) // hoechstens)
    auswahl = punkte[::schritt] + [punkte[-1]]
    step_mm = float(body.get("step_mm", 4.0))

    _progress_begin("Trockenlauf laeuft")
    try:
        _abbrechbar(machine.enable)
        for i, p in enumerate(auswahl):
            _progress_set(f"Punkt {i + 1} von {len(auswahl)}", i, len(auswahl))
            _goto_machine(p, step_mm)
    except MachineError as exc:
        raise HTTPException(400, f"Trockenlauf abgebrochen: {exc}") from exc
    finally:
        _progress_end()
    return {"ok": True, "points": len(auswahl), "of_stitches": len(punkte)}


@app.post("/api/pattern/fix-one-jump")
def pattern_fix_one_jump(body: dict) -> dict:
    """Behandelt EINE kritische Stelle - nicht das ganze Muster.

    Warum einzeln: pauschales Ausbessern zerlegt auch die langen Spruenge in
    genaehte Teilstuecke und zieht damit einen sichtbaren Faden quer durchs
    Motiv. Kurze Stellen dagegen darf man bedenkenlos ausbessern. Diese
    Entscheidung haengt vom Motiv ab, nicht von einer Zahl - deshalb faellt
    sie hier pro Stelle.

    mode: "repair"     - Strecke in ausfuehrbare Stiche zerlegen
          "delete_run" - das winzige Nahtstueck entfernen, das sie verursacht
    """
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    idx = int(body.get("index", -1))
    if not 0 <= idx < len(_current_pattern.stitches):
        raise HTTPException(400, "Ungueltige Stelle")
    mode = body.get("mode", "repair")

    fit, _lx, _ly = _fit_for_body(body)
    if fit.scale <= 0:
        raise HTTPException(400, "Muster hat keine Ausdehnung")
    spm = _speed_spm(body)
    # Mit einem Schritt Abstand zur Grenze zerlegen (Rundung auf ganze Schritte)
    max_mm = jumps_mod.safe_move_steps(spm) / config.STEPS_PER_MM / fit.scale
    protect = _protect_before()
    if idx < protect:
        raise HTTPException(400, "Diese Stelle ist bereits genaeht")

    stitches = list(_current_pattern.stitches)

    if mode == "delete_run":
        # Die Diagnose meint das KUERZERE der beiden Stuecke an dieser Stelle
        # (davor oder danach). Grenzen sind JUMPs UND Kommandos - frueher lief
        # die Suche ueber TRIM/Farbwechsel hinweg und loeschte den Farbwechsel
        # samt Stichen der naechsten Farbe mit.
        ohne_pos = (pattern_mod.COLOR_CHANGE, pattern_mod.TRIM, pattern_mod.END)

        def lauf(i: int) -> tuple[int, int]:
            a = i
            while a > 0 and stitches[a].cmd != pattern_mod.JUMP and stitches[a - 1].cmd not in ohne_pos:
                a -= 1
            b = i + 1
            while b < len(stitches) and stitches[b].cmd not in (pattern_mod.JUMP, *ohne_pos):
                b += 1
            return a, b

        def laenge(ab: tuple[int, int]) -> float:
            teil = stitches[ab[0]:ab[1]]
            return sum(math.hypot(q.x_mm - p.x_mm, q.y_mm - p.y_mm) for p, q in zip(teil, teil[1:]))

        vor = next((k for k in range(idx - 1, -1, -1) if stitches[k].cmd not in ohne_pos), None)
        # Dieselbe Regel wie in jumps.diagnose: ist das Stueck DAVOR winzig,
        # ist es gemeint, sonst das danach. So loescht der Knopf immer genau
        # das Stueck, das der Text nennt.
        a, b = lauf(idx)
        if vor is not None:
            davor = lauf(vor)
            # Ein einzelner Datensatz (z.B. Teil einer DST-Sprungkette) ist
            # kein Nahtstueck - ihn zu loeschen verdoppelte nur die Bewegung.
            if davor[1] - davor[0] >= 2 and laenge(davor) * fit.scale < jumps_mod.PICKEL_MM:
                a, b = davor
        if b - a < 2:
            raise HTTPException(400, "An dieser Stelle liegt kein Nahtstueck, nur ein einzelner Sprung-"
                                     "Datensatz - nicht geloescht. Hier lieber ausbessern oder langsamer naehen.")
        if a < protect:
            raise HTTPException(400, "Das Stueck ist teilweise schon genaeht")
        stueck_mm = laenge((a, b)) * fit.scale
        if stueck_mm >= jumps_mod.PICKEL_MM:
            # Nur Ueberreste werden geloescht - eine veraltete Anzeige (Liste
            # inzwischen neu berechnet) loeschte sonst eine ganze Naht.
            raise HTTPException(400, f"Das Stueck an dieser Stelle ist kein Ueberrest ({stueck_mm:.1f} mm) "
                                     "- nicht geloescht. Sprungpruefung neu laufen lassen.")
        neu = stitches[:a] + stitches[b:]
        # Erster Stich danach muss ein Sprung sein - die Naht ist dort getrennt.
        if a < len(neu) and neu[a].cmd == pattern_mod.STITCH:
            neu[a] = pattern_mod.Stitch(neu[a].x_mm, neu[a].y_mm, pattern_mod.JUMP, neu[a].kind)
        entfernt = b - a
    else:
        if jumps_mod._nach_pause(stitches, idx):
            # Bewusste Pause vor einem weiten Sprung (Wegfuehrung): zunaehen
            # hiesse, die Bruecke quer ueber den Stoff doch noch zu ziehen.
            raise HTTPException(400, "Das ist eine bewusste Pause: dort anhalten, den Stich "
                                     "langsam von Hand kurbeln und den Faden spaeter abschneiden.")
        # Nur DIESE eine Bewegung unterteilen.
        vor = next((s for s in reversed(stitches[:idx])
                    if s.cmd not in (pattern_mod.COLOR_CHANGE, pattern_mod.TRIM, pattern_mod.END)), None)
        ziel = stitches[idx]
        if vor is None:
            raise HTTPException(400, "Vor dieser Stelle liegt kein Stich")
        reach = max(abs(ziel.x_mm - vor.x_mm), abs(ziel.y_mm - vor.y_mm))
        n = int(math.ceil(reach / max_mm)) if max_mm > 0 else 1
        zwischen = [
            pattern_mod.Stitch(vor.x_mm + (ziel.x_mm - vor.x_mm) * k / n,
                               vor.y_mm + (ziel.y_mm - vor.y_mm) * k / n,
                               pattern_mod.STITCH, "connector")
            for k in range(1, n)
        ]
        neu = stitches[:idx] + zwischen + [
            pattern_mod.Stitch(ziel.x_mm, ziel.y_mm, pattern_mod.STITCH, ziel.kind)
        ] + stitches[idx + 1:]
        entfernt = -len(zwischen)

    _commit_edit(tok, pattern_mod.Pattern(name=_current_pattern.name, stitches=neu))
    return {**_preview_payload(body), **_erase_state(),
            "mode": mode, "changed_stitches": entfernt}


@app.post("/api/pattern/repair-jumps")
def pattern_repair_jumps(body: dict) -> dict:
    """Ersetzt zu weite Bewegungen durch mehrere kleine, genaehte Teilstuecke."""
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    fit, _lx, _ly = _fit_for_body(body)
    if fit.scale <= 0:
        raise HTTPException(400, "Muster hat keine Ausdehnung")
    spm = _speed_spm(body)
    # Ein ganzer Schritt Abstand zur Grenze: jeder Punkt wird spaeter fuer sich
    # gerundet, ein Stueck von genau der Grenze landete sonst einen Schritt
    # darueber und blieb kritisch (siehe jumps.safe_move_steps).
    limit_steps = jumps_mod.safe_move_steps(spm)
    # Grenze in Musterkoordinaten: die Skalierung wird herausgerechnet, damit
    # die Reparatur auch nach einer Groessenaenderung noch stimmt.
    max_mm_pattern = limit_steps / config.STEPS_PER_MM / fit.scale

    # Fuer die REIHENFOLGE ist die Mitte der Bezugsflaeche der richtige
    # Startpunkt: so wird das mittigste Nahtstueck zuerst genaeht, und genau
    # dorthin faehrt der Rahmen vor dem ersten Stich.
    bmin_x, bmin_y, bmax_x, bmax_y = _base_bounds() or _current_pattern.bounds_mm
    center = ((bmin_x + bmax_x) / 2.0, (bmin_y + bmax_y) / 2.0)
    protect = _protect_before()

    before = len(jumps_mod.analyze(
        fit.steps, config.STEPS_PER_MM, spm, start=_first_point(fit.steps) or (0, 0)))

    # Erst umsortieren, dann erst unterteilen: als naechstes das
    # naechstgelegene Nahtstueck zu naehen laesst viele weite Bewegungen
    # gar nicht erst entstehen. Nur was danach immer noch zu weit ist,
    # wird in kleine Teilstuecke zerlegt.
    # Die Sprungkette am Anfang einer DST (Weg vom Ursprung, 4-9 Datensaetze)
    # kostet nichts - sie wird beim Sticken auf den echten Anfang gelegt
    # (_collapse_travel). Frueher wurde sie hier umsortiert und zugenaeht: eine
    # 26-78 mm lange sichtbare Naht vom Ursprung zum ersten Stich. Jetzt bleibt
    # sie aussen vor und landet danach vor dem (neuen) ersten Stich.
    alle = _current_pattern.stitches
    k = 0
    while k < len(alle) and alle[k].cmd == pattern_mod.JUMP:
        k += 1
    kette = list(alle[:k - 1]) if protect == 0 and 2 <= k < len(alle) else []
    basis = pattern_mod.Pattern(name=_current_pattern.name, stitches=list(alle[len(kette):]))
    reordered = jumps_mod.reorder_for_short_moves(
        basis, protect_before=max(0, protect - len(kette)), start_mm=center
    )
    # Fuers UNTERTEILEN zaehlt dagegen der echte Startpunkt der Maschine:
    # sie steht beim ersten Stich schon dort, dieser Weg muss also nicht
    # zerlegt werden.
    head = next((s for s in reordered.stitches if s.cmd in (pattern_mod.STITCH, pattern_mod.JUMP)), None)
    start_mm = (head.x_mm, head.y_mm) if head else center
    repariert, added = jumps_mod.repair_pattern(
        reordered, max_mm_pattern, protect_before=max(0, protect - len(kette)), start_mm=start_mm
    )
    rest = list(repariert.stitches)
    if kette and rest and rest[0].cmd == pattern_mod.STITCH:
        # Anfang bleibt ein Sprung - sonst endete die Kette am vorletzten
        # Datensatz, und von dort wuerde zum Anfang genaeht.
        rest[0] = pattern_mod.Stitch(rest[0].x_mm, rest[0].y_mm, pattern_mod.JUMP, rest[0].kind)
    new_pattern = pattern_mod.Pattern(name=_current_pattern.name, stitches=kette + rest)

    changed = added > 0 or [(s.x_mm, s.y_mm, s.cmd) for s in new_pattern.stitches] \
        != [(s.x_mm, s.y_mm, s.cmd) for s in _current_pattern.stitches]
    if changed:
        _commit_edit(tok, new_pattern)
    fit2, _l, _l2 = _fit_for_body(body)
    return {
        **_preview_payload(body), **_erase_state(),
        "added": added,
        "before": before,
        "after": len(jumps_mod.analyze(fit2.steps, config.STEPS_PER_MM, spm,
                                       start=_first_point(fit2.steps) or (0, 0))),
    }


@app.post("/api/pattern/erase/undo")
def pattern_erase_undo(body: dict) -> dict:
    global _current_pattern
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    if len(_erase_history) <= 1:
        raise HTTPException(400, "Nichts zum Rueckgaengigmachen")
    _require_sewn_prefix_kept(_erase_history[-2])
    _commit_edit(tok, history="undo")
    return {**_preview_payload(body), **_erase_state()}


@app.post("/api/pattern/erase/reset")
def pattern_erase_reset(body: dict) -> dict:
    global _current_pattern, _erase_history
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    tok = _edit_begin(body)
    if len(_erase_history) <= 1:
        raise HTTPException(400, "Es wurde nichts geaendert")
    _require_sewn_prefix_kept(_erase_history[0])
    _commit_edit(tok, history="reset")
    return {**_preview_payload(body), **_erase_state()}


@app.post("/api/png/upload")
async def png_upload(file: UploadFile = File(...)) -> dict:
    global _png_cache
    data = await file.read()
    try:
        # Masse so melden, wie die Umwandlung das Bild sieht (EXIF-gedreht).
        img = png_import.open_upright(data)
        img.load()
    except Exception as exc:
        raise HTTPException(400, f"Bild konnte nicht gelesen werden: {exc}") from exc
    _png_cache = data
    return {"width_px": img.width, "height_px": img.height, "name": Path(file.filename or "png").stem}


def _manual_auf_motiv(pts, alt, neu) -> list[tuple[float, float]]:
    """Punkte von der alten auf die neue Motiv-Bezugsflaeche umrechnen
    (Mitte auf Mitte, Massstab = Breitenverhaeltnis)."""
    ax0, ay0, ax1, ay1 = alt
    nx0, ny0, nx1, ny1 = neu
    f = (nx1 - nx0) / (ax1 - ax0) if ax1 - ax0 > 1e-9 else 1.0
    acx, acy = (ax0 + ax1) / 2.0, (ay0 + ay1) / 2.0
    ncx, ncy = (nx0 + nx1) / 2.0, (ny0 + ny1) / 2.0
    return [(ncx + (x - acx) * f, ncy + (y - acy) * f) for x, y in pts]


@app.post("/api/png/convert")
def png_convert(body: dict) -> dict:
    global _current_pattern
    _require_no_job()
    if _png_cache is None:
        raise HTTPException(400, "Kein Bild hochgeladen")
    width_cm = float(body.get("width_cm", 8.0))
    method = body.get("method", "fill")

    style = body.get("style", "single")
    if style not in png_import.STITCH_STYLES:
        style = "single"
    # Satinbreite auf das begrenzen, was die Maschine bei der eingestellten
    # Geschwindigkeit wirklich schafft. Ungebremst waere jede Pendelbewegung
    # zu weit - die Nadel traefe den noch fahrenden Stoff.
    requested_width = max(0.0, float(body.get("line_width_mm") or 0.0))
    spm = _speed_spm(body)
    max_width = jumps_mod.max_satin_width_mm(spm, config.STEPS_PER_MM)
    width_mm = min(requested_width, max_width) if style == "satin" else requested_width
    width_limited = style == "satin" and requested_width > max_width + 1e-9
    params = png_import.PngConvertParams(
        width_mm=width_cm * 10.0,
        density_mm=float(body.get("density_mm", 0.45)),
        stitch_mm=float(body.get("stitch_mm", 1.6)),
        colors=int(body.get("colors", 1)),
        skip_background=_flag(body, "skip_background", True),
        method=method,
        threshold=int(body["threshold"]) if body.get("threshold") not in (None, "") else None,
        despeckle_mm=float(body.get("despeckle_mm", 0.6)),
        optimize_order=_flag(body, "optimize_order", True),
        # Bildgetreue Linien (nur Umriss/Mittellinie/One-Line), siehe linegeom.py
        faithful_lines=_flag(body, "faithful_lines", True),
        style=style,
        line_width_mm=width_mm,
        satin_density_mm=float(body.get("satin_density_mm") or config.THREAD_WIDTH_MM),
        satin_underlay=_flag(body, "satin_underlay", True),
        # Das One-Line-Verfahren verbindet getrennte Stuecke selbst. Damit es
        # dabei keine Verbindung baut, die zeitlich nicht fahrbar ist, bekommt
        # es die Bewegungsgrenze mit.
        max_move_mm=jumps_mod.max_move_steps(spm) / config.STEPS_PER_MM,
        fill_angle_deg=float(body.get("fill_angle_deg") or 0.0),
        fill_offset_factor=max(0.0, min(1.0, float(body.get("fill_offset_factor", 0.5)))),
    )
    _progress_begin("Bild wird umgewandelt")
    try:
        converted = png_import.convert(_png_cache, params, name=body.get("name", "png"),
                                       progress=_progress_set)
        # Die eingetippte Breite ist die des MOTIVS - so zeigt das Feld sie
        # nach der Umwandlung auch an. Die Umwandlung selbst rechnet aber mit
        # der Breite des GANZEN Bildes, inklusive leerem Rand. Ohne Ausgleich
        # wurde aus "12 cm" ein 12 cm breites Bild mit kleinerem Motiv darin -
        # und beim naechsten Mal eine Umwandlung mit dem zurueckgeschriebenen,
        # kleineren Wert. Das Motiv skaliert linear mit der Bildbreite, also
        # genuegt eine zweite Umwandlung mit korrigierter Bildbreite.
        ziel = params.width_mm
        b = converted.bounds_mm
        motiv = b[2] - b[0]
        if converted.stitches and motiv > 0 and abs(motiv - ziel) / ziel > 0.005:
            _progress_set("Groesse wird auf das Motiv abgestimmt")
            params.width_mm = ziel * ziel / motiv
            converted = png_import.convert(_png_cache, params, name=body.get("name", "png"),
                                           progress=_progress_set)
    except Exception as exc:
        raise HTTPException(400, f"Konvertierung fehlgeschlagen: {exc}") from exc
    finally:
        _progress_end()

    # Kommt nichts heraus, ist die Ursache fast immer eine von zweien - und
    # ohne Hinweis steht man vor einer leeren Vorschau und raet.
    leer_hinweis = None
    if converted.stitch_count == 0:
        if method in ("centerline", "oneline"):
            leer_hinweis = ("Kein Stich entstanden. Diese beiden Verfahren folgen der "
                            "MITTELLINIE duenner Striche - bei einer ausgefuellten Flaeche "
                            "schrumpft die auf einen einzigen Punkt. Nimm 'Flaeche', "
                            "'Spirale' oder 'Kontur'.")
        else:
            leer_hinweis = ("Kein Stich entstanden. Wahrscheinlich wurde im Bild kein "
                            "Vordergrund erkannt: pruefe die Schwelle, oder schalte "
                            "'Hintergrund ueberspringen' um.")

    # Von Hand gezeichnete Linien ueberleben eine Neukonvertierung: sie
    # gehoeren nicht zum Bild, sondern sind eigene Arbeit. Nur die aus dem
    # Bild erzeugten Stiche werden ersetzt. Geloeschte Bereiche lassen sich
    # dagegen nicht uebertragen - die Stiche daraus gibt es nach der neuen
    # Umrechnung schlicht nicht mehr in derselben Form.
    keep_manual = bool(body.get("keep_manual")) and bool(_manual_items)
    # Bezugsflaeche = das MOTIV allein. Frueher zaehlten die uebernommenen
    # Linien mit, und das Motiv verrutschte bei jeder Parameteraenderung.
    motiv_bounds = converted.bounds_mm if converted.stitches else None
    keep: list[dict] = []
    if keep_manual and motiv_bounds:
        merged = converted
        for m in _manual_items:
            # Linien sitzen relativ zum Motiv: bei anderer Breite mitskalieren.
            pts = _manual_auf_motiv(m["pts"], m["bounds"], motiv_bounds)
            try:
                # Jede Linie einzeln an der guenstigsten Stelle einfuegen, mit
                # Sprung davor - frueher wurden alle hinten angehaengt und mit
                # langen GENAEHTEN Stichen verbunden (bis 60 mm).
                merged, _at, _n = _linie_einfuegen(merged, pts, 0)
            except ValueError:
                continue
            keep.append({"step": 0, "pts": pts, "bounds": motiv_bounds})
        converted = merged
    converted = _tie_color_changes(converted)
    _load_new_pattern(converted, base_bounds=motiv_bounds if keep else None, source="png")
    # Merkliste NUR weiterfuehren, wenn sie auch uebernommen wurde. Sonst
    # wuerde sie sich ueber mehrere Konvertierungen hinweg ansammeln und die
    # Linien mehrfach ins Muster bringen. Sie gehoeren jetzt zum Urzustand
    # (step 0) des neuen Musters.
    _manual_items[:] = keep

    fit = transform.fit_pattern(_current_pattern, params.width_mm, None, limit_x_steps=_limit(0),
                                limit_y_steps=_limit(1), bounds_mm=_base_bounds())
    return {
        **_pattern_response(_current_pattern, fit, _limit(0), _limit(1)),
        "style": style,
        "line_width_mm": round(width_mm, 2),
        "line_width_requested_mm": round(requested_width, 2),
        "line_width_limited": width_limited,
        "max_line_width_mm": round(max_width, 2),
        "max_spm_for_width": round(
            jumps_mod.max_spm_for_width(requested_width, config.STEPS_PER_MM), 0
        ) if requested_width > 0 else None,
        "stitches_per_min": round(spm, 1),
        "empty_hint": leer_hinweis,
    }


# --------------------------------------------------------------------------
# Sticken: Start/Testquadrat/Pause/Resume/Stop
# --------------------------------------------------------------------------

@app.post("/api/start")
def start(body: dict) -> dict:
    _require_connected()
    # Zwei Starts gleichzeitig (Doppelklick, zweiter Tab, Testquadrat) liessen
    # frueher einen Auftrag im Zustand IDLE weiterlaufen - Pause/Stop waren
    # dann gesperrt. Jetzt gilt: eine Rahmenaktion zur Zeit.
    with _frame_exclusive():
        return _start(body)


def _start(body: dict) -> dict:
    global _job_meta, _job_seq
    if _current_pattern is None:
        raise HTTPException(400, "Kein Muster geladen")
    _require_homed()
    gen = _pattern_gen
    # Muss exakt dieselbe Transformation sein wie in der Vorschau (inkl.
    # Bezugsflaeche des Radierers) - sonst naeht die Maschine etwas anderes,
    # als auf dem Bildschirm zu sehen war.
    fit, _lx, _ly = _fit_for_body(body)

    # Im Original-Modus wird bewusst NICHT auf den Rahmen verkleinert. Passt
    # das Muster dann nicht, klemmt die Firmware jeden Zielpunkt auf ihre
    # Grenze (sie meldet "W BOUNDS") - mechanisch harmlos, aber alles
    # ausserhalb wuerde flach auf den Rand genaeht. Das faellt waehrend des
    # Stickens nicht auf und ruiniert das Werkstueck, deshalb hier die Sperre.
    if (fit.overflow_x_mm or fit.overflow_y_mm or fit.corner_overflow) and not body.get("force_overflow"):
        raise HTTPException(400,
            (f"Das Muster ragt ueber den Verfahrweg hinaus (X {fit.overflow_x_mm} mm, "
             f"Y {fit.overflow_y_mm} mm). " if (fit.overflow_x_mm or fit.overflow_y_mm)
             else "Das Muster ragt in eine abgerundete Rahmenecke. ")
            + "Es wird nie verkleinert - das wuerde die Stichdichte zerstoeren. Moeglichkeiten: "
              "groesseren Rahmen einspannen, eine kleinere Datei in Stickprogramm2 erzeugen, "
              "oder das Motiv in Teilstuecke zerlegen.")

    # Sauberer Neustart: alles, was zum Verlauf des vorherigen Auftrags
    # gehoert, wird verworfen. Sonst zeigt die Oberflaeche noch alten
    # Fortschritt und die gespeicherte Wiederaufnahme passt nicht mehr zum
    # (womoeglich bearbeiteten) Muster. Auf das Ende des alten Feeder-Threads
    # warten - sonst setzt er den neuen Auftrag gleich wieder auf STOPPED.
    feeder.stop(wait=1.0)
    _require_feeder_ended()
    storage.clear_job()
    _job_meta = None

    # Vor dem ersten Nadelstich schon AUF dem ersten Stich stehen. Vorher
    # wurde nur zentriert - der erste Nadelstich zog den Rahmen dann quer
    # zum Startpunkt, waehrend die Nadel bereits naehte. Das war nicht nur
    # ein sichtbarer Fehlstich, sondern genau die Art Bewegung, die die
    # Nadel verbiegt.
    first = _goto_first_position(fit)

    with _edit_lock, _motion_tx_lock:
        if _motion_abort.is_set():
            raise HTTPException(409, "Start abgebrochen (Stop oder 'Motoren aus' waehrend der Anfahrt).")
        if _pattern_gen != gen:
            raise HTTPException(409, "Das Muster wurde waehrend der Anfahrt geaendert - bitte erneut starten.")
        rezept = _recipe_for(body)
        steps = _steps_for_recipe(_current_pattern, rezept)
        _job_seq += 1
        _job_meta = {"pattern_name": _current_pattern.name, "steps": steps,
                     "fit_body": {k: body[k] for k in _FIT_KEYS if k in body},
                     "recipe": rezept, "pattern_gen": _pattern_gen}
        _feeder_starten(steps, offset=tuple(rezept["offset"]))
    return {
        "ok": True,
        "hoop_clamped": fit.hoop_clamped,
        "original": getattr(fit, "original", False),
        "overflow_x_mm": getattr(fit, "overflow_x_mm", 0.0),
        "overflow_y_mm": getattr(fit, "overflow_y_mm", 0.0),
        "scale": round(fit.scale, 3),
        "width_mm": round(fit.width_mm, 1),
        "height_mm": round(fit.height_mm, 1),
        "start_x_mm": round(first[0] / config.STEPS_PER_MM, 2) if first else 0.0,
        "start_y_mm": round(first[1] / config.STEPS_PER_MM, 2) if first else 0.0,
        "tie_stitches": config.TIE_STITCHES,
    }


def _require_feeder_ended() -> None:
    if feeder._thread is not None and feeder._thread.is_alive():
        raise HTTPException(409, "Der vorige Auftrag haelt gerade noch an - bitte kurz erneut versuchen.")


def _feeder_starten(steps: list[tuple[int, int, str]], start_idx: int = 0,
                    offset: Optional[tuple[int, int]] = None) -> None:
    global _job_meta, _job_offset
    _job_offset = tuple(offset) if offset is not None else _center_offset
    try:
        feeder.load(steps, start_idx=start_idx)
        feeder.start()
    except RuntimeError as exc:
        _job_meta = None
        raise HTTPException(409, str(exc)) from exc


def _machine_steps(fit: transform.FitResult) -> list[tuple[int, int, str]]:
    """Fertige Stichliste fuer die Maschine: Vernaehstiche dran, dann auf die
    gesetzte Mustermitte verschoben.

    Bewusst erst hier - Vorschau, Radierer und Sprungpruefung rechnen weiter
    mit 0,0 = Mustermitte und bleiben dadurch unabhaengig davon, wo der Stoff
    gerade eingespannt ist."""
    ox, oy = _center_offset
    # Eine Stickdatei bringt ihre eigenen Vernaehstiche mit (Stickprogramm2
    # setzt sie selbst, Gruppe 6). Hier noch welche dazuzutun hiesse, die
    # Datei zu veraendern - genau das darf nicht passieren. Nur selbst
    # erzeugte Muster bekommen sie.
    steps = fit.steps if _pattern_source in ("file", "saved") else _with_tie_stitches(fit.steps)
    return [(x + ox, y + oy, c) for x, y, c in steps]


def _first_point(steps: list[tuple[int, int, str]]) -> Optional[tuple[int, int]]:
    return next(((x, y) for x, y, c in steps if c in (pattern_mod.STITCH, pattern_mod.JUMP)), None)


def _goto_first_position(fit: transform.FitResult) -> Optional[tuple[int, int]]:
    """Faehrt den Rahmen auf dem KUERZESTEN Weg auf den ersten Stich.

    Die Firmware kennt ihre absolute Position (STATUS -> "POS x y"), also
    wird direkt von dort aus gefahren. Frueher ging es immer erst zurueck
    zum Zentrum: stand der Rahmen schon auf dem ersten Stich (weil man
    "Zum ersten Stich fahren" gedrueckt hatte), fuhr er beim Start trotzdem
    erst mehrere Zentimeter weg und wieder zurueck - was den bereits
    eingefaedelten Faden verzogen hat.

    Nur wenn die Position nicht abfragbar ist, wird ueber CENTER
    referenziert - das ist dann der einzige sicher bekannte Punkt.
    """
    first = _first_point(fit.steps)
    if first is None:
        return None
    _goto_machine(_to_machine(first))
    return first


def _to_machine(point: tuple[int, int]) -> tuple[int, int]:
    """Musterkoordinate -> Maschinenkoordinate (beruecksichtigt die gesetzte
    Mustermitte)."""
    return (point[0] + _center_offset[0], point[1] + _center_offset[1])


def _goto_machine(target: tuple[int, int], step_mm: Optional[float] = None) -> None:
    """Faehrt auf dem kuerzesten Weg zu einer absoluten Maschinenposition.

    step_mm zerlegt die Fahrt in kurze Teilstuecke. Die Firmware kennt keine
    Geschwindigkeitsvorgabe (MOVE_SPEED ist fest), aber viele kurze Fahrten
    mit Quittung dazwischen laufen sichtbar langsamer und lassen sich
    beobachten - genau das braucht man beim Ausrichten des Stoffs.
    """
    # Jeder Befehl einzeln abbrechbar (Stop/"Motoren aus", siehe _abbrechbar):
    # nach STOP/DISABLE geht kein JOG und kein ENABLE mehr raus.
    _abbrechbar(machine.enable)
    try:
        cur_x, cur_y, _period = machine.status()
    except MachineError:
        # Position unbekannt: die mechanische Mitte ist der einzige sicher
        # bekannte Punkt.
        _abbrechbar(machine.center)
        cur_x, cur_y = 0, 0
    dx, dy = target[0] - cur_x, target[1] - cur_y
    if not dx and not dy:
        return
    if step_mm and step_mm > 0:
        chunk = max(1, int(step_mm * config.STEPS_PER_MM))
        steps = max(1, int(math.ceil(max(abs(dx), abs(dy)) / chunk)))
        done_x = done_y = 0
        for i in range(1, steps + 1):
            nx, ny = round(dx * i / steps), round(dy * i / steps)
            _abbrechbar(machine.jog, nx - done_x, ny - done_y)
            done_x, done_y = nx, ny
    else:
        _abbrechbar(machine.jog, dx, dy)


def _with_tie_stitches(steps: list[tuple[int, int, str]], n: Optional[int] = None) -> list[tuple[int, int, str]]:
    """Vernaehstiche an Anfang und Ende.

    Ohne sie zieht sich der Faden am Anfang wieder heraus und das Ende
    droeselt auf. Umgesetzt als zusaetzliche Nadelstiche AUF DERSELBEN
    Position - der Rahmen bewegt sich dabei nicht, die Naehmaschine sticht
    mehrfach ins selbe Loch und verknotet den Faden dort.

    Bewusst erst hier, nicht im Muster selbst: die Stichliste bleibt damit
    1:1 zum Muster, worauf sich Radierer und Pause-Bearbeitung verlassen.
    """
    n = max(0, int(config.TIE_STITCHES if n is None else n))
    if n == 0 or not steps:
        return steps
    first = _first_point(steps)
    last = next(((x, y) for x, y, c in reversed(steps) if c in (pattern_mod.STITCH, pattern_mod.JUMP)), None)
    if first is None or last is None:
        return steps
    head = [(first[0], first[1], pattern_mod.STITCH)] * n
    tail = [(last[0], last[1], pattern_mod.STITCH)] * n
    return head + list(steps) + tail


@app.post("/api/test-square")
def test_square(body: dict) -> dict:
    _require_connected()
    with _frame_exclusive():
        _require_frame_free()
        _require_homed()
        return _test_square(body)


def _test_square(body: dict) -> dict:
    global _job_meta, _job_seq
    lx, ly = _effective_limits(body)
    if lx is None or ly is None:
        lx, ly = _limits
    size_mm = float(body.get("size_mm", 10.0))
    try:
        pattern = testsquare.build(lx, ly, size_mm=size_mm)
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc
    # Die Ecke bezieht sich auf die gesetzte Mustermitte (wie das Muster):
    # frueher landete das Quadrat bei versetzt eingespanntem Stoff neben dem
    # Stickrahmen. Die Limits sind schon um den Versatz gekuerzt (_limit),
    # verschoben bleibt es also im mechanischen Verfahrweg.
    ox, oy = _center_offset
    steps = [(x + ox, y + oy, c) for x, y, c in transform.to_steps_absolute(pattern)]
    # Ohne Nadel direkt in die Ecke fahren (wie beim Start) - frueher ging es
    # zur Mitte, und der erste Nadelstich fuhr dann bis 146 mm in einem Zug.
    feeder.stop(wait=1.0)
    _require_feeder_ended()
    # Ein gespeicherter, unterbrochener Auftrag bleibt bewusst erhalten: das
    # Testquadrat ist oft genau die Kontrolle vor dem Fortsetzen.
    _job_meta = None
    ziel = _first_point(steps)
    if ziel is not None:
        _goto_machine(ziel)
    with _edit_lock, _motion_tx_lock:
        if _motion_abort.is_set():
            raise HTTPException(409, "Testquadrat abgebrochen (Stop oder 'Motoren aus').")
        _job_seq += 1
        _feeder_starten(steps)
    return {"ok": True, "size_mm": size_mm}


# Was die Vorschau braucht, um das Muster genau so zu zeigen, wie der Auftrag
# es naeht (Spiegelung, Groesse, Rahmen).
_FIT_KEYS = ("mirror_x", "mirror_y", "rotation", "width_cm", "height_cm",
             "hoop_width_cm", "hoop_height_cm", "hoop_corner_radius_cm")


@app.get("/api/job/current")
def job_current() -> dict:
    """Der laufende oder pausierte Auftrag - fuer eine neu geladene Seite.

    Nach einem Neuladen mitten im Auftrag kennt die Oberflaeche weder das
    Muster noch die Spiegelung, mit der es gestartet wurde. Ohne beides blieb
    die Zeitachse leer, und nach einem Fadenriss liess sich die Stelle nicht
    in der Vorschau suchen."""
    aktiv = feeder.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR)
    meta = _job_meta or {}
    # Nach einem Absturz kann ein anderes (oder gar kein) Muster geladen sein
    # als das des fortgesetzten Auftrags - dann lieber keine Vorschau als eine
    # falsche.
    # Der Name allein reicht nicht: nach einem Absturz kann dieselbe Datei
    # unbearbeitet geladen sein, waehrend der Auftrag Radierungen enthielt.
    passt = (_current_pattern is not None and _current_pattern.name == meta.get("pattern_name")
             and meta.get("pattern_gen") == _pattern_gen)
    return {"active": aktiv, "has_pattern": passt, "pattern_name": meta.get("pattern_name"),
            "fit_body": meta.get("fit_body")}


@app.get("/api/job/pending")
def job_pending() -> dict:
    # Der gespeicherte Stand gehoert zum LAUFENDEN Auftrag, solange einer
    # laeuft oder pausiert - ihn "fortzusetzen" hiesse, doppelt zu starten.
    if feeder.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR):
        return {"pending": False}
    job = storage.load_job()
    if not job:
        return {"pending": False}
    return {
        "pending": True,
        "pattern_name": job.get("pattern_name"),
        "done": job.get("done"),
        "total": job.get("total"),
    }


@app.post("/api/job/resume")
def job_resume() -> dict:
    _require_connected()
    with _frame_exclusive():
        _require_homed("Erst HOME ausfuehren, dann fortsetzen")
        return _job_resume()


def _job_resume() -> dict:
    global _job_meta, _job_seq
    job = storage.load_job()
    if not job:
        raise HTTPException(400, "Kein unterbrochener Auftrag gefunden")
    _require_frame_free()
    steps = [tuple(s) for s in job["steps"]]
    idx = int(job.get("idx", 0))
    if 0 < idx <= len(steps) and steps[idx - 1][2] in (_TRIM, _CC):
        # Gesichert an einer Farbwechsel-/TRIM-Pause: der Zaehler steht schon
        # HINTER dem Befehl. Frueher lief der Auftrag dann ohne Pause weiter,
        # der erste Nadelstich fuhr die ganze Bruecke (40 mm), und Hinweis
        # "Garnfarbe wechseln"/"Faden abschneiden" fehlte. Jetzt kommt der
        # Feeder zuerst wieder an diesem Befehl vorbei und haelt dort an.
        idx -= 1
    # STOP verwirft einen Rest im Firmware-Puffer (etwa nach einem Endsensor-
    # Fehler) - sonst fuehre der vor dem neu gesendeten Stand los.
    feeder.stop(wait=1.0)
    _require_feeder_ended()
    _abbrechbar(machine.enable)
    # Wie beim Start: VOR dem ersten Nadelstich dort stehen, wo es weitergeht -
    # auf dem zuletzt genaehten Punkt. Frueher ging es zur Mitte, und der erste
    # Nadelstich fuhr dann bis zu 56 mm in einem Zug (Nadel im fahrenden Stoff).
    ziel = next(((x, y) for x, y, c in reversed(steps[:idx])
                 if c in (pattern_mod.STITCH, pattern_mod.JUMP)), None) \
        or next(((x, y) for x, y, c in steps[idx:]
                 if c in (pattern_mod.STITCH, pattern_mod.JUMP)), None)
    if ziel is not None:
        _goto_machine((int(ziel[0]), int(ziel[1])))   # gespeicherte Schritte sind schon Maschinenkoordinaten
    else:
        _abbrechbar(machine.center)
    with _edit_lock, _motion_tx_lock:
        if _motion_abort.is_set():
            raise HTTPException(409, "Fortsetzen abgebrochen (Stop oder 'Motoren aus').")
        rezept = job.get("recipe")
        # Bearbeiten in der Pause nur, wenn das geladene Muster nachweislich
        # genau diese Stichliste ergibt (gleiche Datei, gleiche Bearbeitungen,
        # gleiche Mustermitte). Sonst baute die erste Bearbeitung die Rest-
        # Stichliste aus einem ANDEREN Muster bzw. mit anderer Mitte (bis 83 mm).
        identisch = False
        if rezept and _current_pattern is not None:
            try:
                identisch = [list(t) for t in _steps_for_recipe(_current_pattern, rezept)] == \
                    [list(t) for t in steps]
            except (KeyError, TypeError, ValueError):
                identisch = False
        _job_seq += 1
        _job_meta = {"pattern_name": job.get("pattern_name", "wiederhergestellt"), "steps": job["steps"],
                     "fit_body": job.get("fit_body"), "recipe": rezept,
                     "pattern_gen": _pattern_gen if identisch else None}
        _feeder_starten(steps, start_idx=idx,
                        offset=tuple(rezept["offset"]) if rezept and "offset" in rezept else None)
    return {"ok": True, "done": job.get("done"), "total": job.get("total"), "editable": identisch}


@app.post("/api/job/discard")
def job_discard() -> dict:
    storage.clear_job()
    return {"ok": True}


@app.post("/api/pause")
def pause() -> dict:
    feeder.pause()
    return {"ok": True}


@app.post("/api/resume")
def resume() -> dict:
    # Gleiche Sperre wie die Uebernahme einer Bearbeitung: "Weiter" wartet,
    # bis eine gerade laufende Uebernahme fertig ist, statt zwischen Pruefung
    # und Austausch der Stichliste durchzurutschen.
    with _edit_lock:
        if feeder.status.state in (State.PAUSED_MANUAL, State.PAUSED_COLOR) and not _homed():
            raise HTTPException(409, "Die Position ist nicht mehr verlaesslich (Firmware-Neustart, neu "
                                     "verbunden oder Endsensor) - Auftrag stoppen, HOME, dann "
                                     "'Auftrag fortsetzen'.")
        # Waehrend "Anfahren" faehrt oder nachdem es gescheitert ist, steht der
        # Rahmen nicht am naechsten Stich - feeder.resume() lehnt dann ab.
        try:
            feeder.resume()
        except RuntimeError as exc:
            raise HTTPException(409, str(exc)) from exc
    return {"ok": True}


@app.post("/api/stop")
def stop() -> dict:
    # Bricht auch Rahmenfahrten ab (Trockenlauf, Anfahren, Ecken, Anfahrt vor
    # dem Start) - und zwar so, dass nach dem STOP kein JOG mehr folgt.
    with _motion_tx_lock:
        _motion_abort.set()
        feeder.stop()
    # Warten, bis der Feeder-Thread wirklich aus ist - danach darf sofort
    # wieder von Hand gefahren oder neu gestartet werden.
    feeder.join(1.0)
    return {"ok": True}


@app.websocket("/ws/status")
async def ws_status(ws: WebSocket) -> None:
    host = ws.headers.get("host", "")
    if not _host_erlaubt(host, ws.scope.get("server")) or _fremder_ursprung(ws.headers, host):
        await ws.close(code=1008)
        return
    await ws.accept()
    q: asyncio.Queue = asyncio.Queue()
    _subscribers.append(q)
    # Gleich den aktuellen Stand schicken: eine in der Pause neu geladene
    # Seite zeigte sonst "bereit" ohne Fadenriss-Leiste, bis sich zufaellig
    # etwas aenderte.
    q.put_nowait(_status_payload(feeder.status))
    try:
        while True:
            payload = await q.get()
            await ws.send_text(json.dumps(payload))
    except WebSocketDisconnect:
        pass
    finally:
        if q in _subscribers:
            _subscribers.remove(q)
