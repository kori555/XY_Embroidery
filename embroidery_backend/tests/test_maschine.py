"""Tests fuer Feeder und serielle Kommunikation - gegen eine nachgebildete
Firmware (tests/fakefw.py: 64-Byte-Empfangspuffer des Uno, blockierendes
doMove, STOP/JOG/W FAST/Endsensor wie in embroidery_firmware.ino).

Aufruf:  .venv/bin/python tests/test_maschine.py
Braucht keine Hardware; laeuft in Echtzeit (etwa eine halbe Minute).
"""
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parent))

from fakefw import FakeFirmware, attach  # noqa: E402

from stitchhost.feeder import State, StitchFeeder  # noqa: E402
from stitchhost.machine import MachineError, MachineLink  # noqa: E402
from stitchhost.pattern import STITCH, TRIM  # noqa: E402

FAILS = []


def check(name, cond, extra=""):
    print(("  ok   " if cond else "  FAIL ") + name + ("" if cond else "  " + str(extra)))
    if not cond:
        FAILS.append(name)


def warte(bedingung, sekunden):
    t0 = time.time()
    while time.time() - t0 < sekunden:
        if bedingung():
            return True
        time.sleep(0.005)
    return bedingung()


print("== Pause, waehrend vor einem TRIM noch Punkte ausstehen ==")
# Frueher: STOP leerte den Firmware-Puffer, die ausstehenden Punkte kamen nie
# an, und der Feeder wartete ewig - Weiter wirkungslos, nur Stop half.
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
fw.needle_running = True
steps = [(i * 80, 0, STITCH) for i in range(40)] + [(0, 0, TRIM)] + [(i * 80, 800, STITCH) for i in range(20)]
f = StitchFeeder(link)
f.load(steps)
f.start()
warte(lambda: f._idx == 40 and f._pending, 10)
f.pause()
check("Pause wird bestaetigt, ausstehende Punkte zurueckgenommen",
      warte(lambda: f._paused_ack.is_set() and not f._pending, 2.0),
      (f.status.state.name, f._paused_ack.is_set(), len(f._pending)))
f.resume()
check("nach Weiter geht es bis zur TRIM-Pause weiter",
      warte(lambda: f.status.state == State.PAUSED_COLOR, 6.0), f.status.state.name)
ziele = [(x, y) for kind, x, y, _en, _d in fw.log if kind == "needle"]
check("kein Punkt doppelt oder ausgelassen", ziele == [(i * 80, 0) for i in range(40)], ziele[-5:])
f.stop(wait=1.0)
fw.running = False

print("\n== Befehle gleichzeitig (CENTER waehrend der Sensorabfrage) ==")
# Frueher schnappte die 300-ms-Sensorabfrage die Antwort "OK CENTER" weg.
fw = FakeFirmware()
link = attach(MachineLink(), fw)
fw.x = 6400
ergebnis = {}


def _center():
    try:
        link.center()
        ergebnis["center"] = "ok"
    except MachineError as e:
        ergebnis["center"] = str(e)


def _poll():
    fehler = 0
    for _ in range(4):
        try:
            link.sensors()
        except MachineError:
            fehler += 1
        time.sleep(0.3)
    ergebnis["poll_fehler"] = fehler


a = threading.Thread(target=_center)
b = threading.Thread(target=_poll)
a.start(); time.sleep(0.3); b.start(); a.join(); b.join()
check("CENTER bekommt seine Antwort", ergebnis.get("center") == "ok", ergebnis)
check("Sensorabfragen scheitern nicht", ergebnis.get("poll_fehler") == 0, ergebnis)
fw.running = False

print("\n== 'Neu starten' waehrend eines Auftrags ==")
# Frueher: start() kehrte still zurueck, solange der alte Thread lebte - der
# setzte den neuen Auftrag dann auf STOPPED.
zustand = []
for _ in range(4):
    fw = FakeFirmware(period_ms=100)
    link = attach(MachineLink(), fw)
    f = StitchFeeder(link)
    f.load([(i * 40, 0, STITCH) for i in range(500)])
    f.start()
    fw.needle_running = True; time.sleep(0.3); fw.needle_running = False
    time.sleep(0.25)
    f.stop(wait=1.0)
    f.load([(400, 0, STITCH)] * 20)
    f.start()
    time.sleep(0.6)
    zustand.append(f.status.state.name)
    f.stop(wait=1.0)
    fw.running = False
check("der neue Auftrag laeuft", all(z == "RUNNING" for z in zustand), zustand)

print("\n== Schwall von MOVE-Zeilen nach 'Weiter' mit laufender Nadel ==")
# Der Uno liest waehrend einer Bewegung nicht; 16 MOVE-Zeilen auf einmal
# konnten den 64-Byte-Puffer ueberlaufen lassen (verstuemmelte Ziele).
verloren, haenger = 0, 0
for versuch in range(4):
    fw = FakeFirmware(period_ms=100)
    link = attach(MachineLink(), fw)
    f = StitchFeeder(link)
    punkte = [(i * 200, (i % 2) * 200, STITCH) for i in range(120)]
    f.load(punkte)
    fw.needle_running = True
    time.sleep(0.03 * versuch)
    f.start()
    if not warte(lambda: f.status.state == State.DONE, 25):
        haenger += 1
    verloren += fw.dropped
    f.stop(wait=1.0)
    fw.running = False
check("keine verlorenen Bytes, jeder Auftrag wird fertig", verloren == 0 and haenger == 0,
      (verloren, haenger))

print("\n== Firmware startet neu (Stromeinbruch) ==")
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
f = StitchFeeder(link)
f.load([(i * 40, 0, STITCH) for i in range(300)])
f.start()
fw.needle_running = True
warte(lambda: f.status.done > 20, 5)
with fw.lock:                      # Neustart: Puffer weg, Zaehler wieder bei 0
    fw.buf.clear()
    fw.executed = 0
check("wird erkannt und gemeldet statt still weiterzulaufen",
      warte(lambda: f.status.state == State.ERROR, 5) and "HOME" in f.status.message,
      (f.status.state.name, f.status.message))
fw.running = False

print("\n== Endsensor waehrend einer Fahrt ==")
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
f = StitchFeeder(link)
f.load([(i * 40, 0, STITCH) for i in range(100)])
fw.trip_at_move = 10
f.start()
fw.needle_running = True
check("Auftrag bricht mit Fehler ab", warte(lambda: f.status.state == State.ERROR, 5), f.status.state.name)
time.sleep(0.3)
check("Rest-Puffer der Firmware verworfen (STOP gesendet)", len(fw.buf) == 0, len(fw.buf))
try:
    link.jog(80, 0)
    abgelehnt = False
except MachineError:
    abgelehnt = True
check("Jog wird bis zum naechsten HOME abgelehnt", abgelehnt)
fw.trip_at_move = None
link.home()
try:
    link.jog(80, 0)
    nach_home = True
except MachineError:
    nach_home = False
check("nach HOME wieder frei", nach_home)
fw.running = False

print("\n== Alte Warnung einer Einrichtfahrt ==")
# JOG/CENTER melden W FAST mit einer alten Nadelperiode - frueher erschien
# das beim naechsten Start als Warnung des neuen Auftrags.
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
fw.needlePeriodMs = 100
link.jog(2400, 0)
f = StitchFeeder(link)
f.load([(2400, 0, STITCH)] * 5)
f.start()
time.sleep(0.3)
check("keine falsche FAST-Warnung beim Start", f.status.warning_seq == 0, f.status.last_warning)
f.stop(wait=1.0)
fw.running = False

print("\n== Fadenriss: weiter ab einer bestimmten Stichnummer ==")
# Stich 1-40, Farbwechsel, Stich 41-80. Nach dem Farbwechsel pausieren,
# zurueck auf Stich 30 - der naechste Nadelstich muss GENAU dort landen, und
# der Farbzaehler muss wieder auf der ersten Farbe stehen (frueher blieb er
# beim Zurueckspulen stehen und zeigte eine Farbe zu viel).
fw = FakeFirmware(period_ms=30)
link = attach(MachineLink(), fw)
fw.needle_running = True
from stitchhost.pattern import COLOR_CHANGE  # noqa: E402
steps = ([(i * 40, 0, STITCH) for i in range(40)] + [(1560, 0, COLOR_CHANGE)]
         + [(1560 + i * 40, 400, STITCH) for i in range(1, 41)])
f = StitchFeeder(link)
f.load(steps)
f.start()
check("erster Farbwechsel erreicht", warte(lambda: f.status.state == State.PAUSED_COLOR, 10), f.status.state.name)
f.resume()
warte(lambda: f.status.done >= 55, 10)
f.pause()
warte(lambda: f._paused_ack.is_set(), 3)
# Pause mit laufender Nadel (Handrad drehen, einfaedeln): die Firmware meldet
# dabei laufend "I". Frueher wurden diese Meldungen erst nach "Weiter" gelesen
# und galten als "Firmware hat Punkte verloren" - Abbruch mit Fehler.
time.sleep(1.0)
try:
    f.seek(81)
    zu_weit = False
except ValueError:
    zu_weit = True
check("Stich hinter dem Ende wird abgelehnt", zu_weit)
f.seek(30)
check("Anzeige: 29 erledigt, naechster ist Stich 30",
      f.status.done == 29 and f.next_stitch == 30, (f.status.done, f.next_stitch))
check("Farbzaehler wieder auf der ersten Farbe", f.status.color_index == 0, f.status.color_index)
# Bis der Server die Fahrt dorthin bestaetigt, bleibt "Weiter" gesperrt
try:
    f.resume()
    gesperrt = False
except RuntimeError:
    gesperrt = True
check("'Weiter' gesperrt, solange der Rahmen nicht am Ziel ist", gesperrt and not f._run_event.is_set())
f.frame_arrived()
check("Positionsanzeige steht auf Stich 30",
      (round(f.status.x_mm * 80), round(f.status.y_mm * 80)) == steps[29][:2], (f.status.x_mm, f.status.y_mm))
marke = len([e for e in fw.log if e[0] == "needle"])
f.resume()
check("nach langer Pause mit laufender Nadel geht es ohne Fehler weiter, der Farbwechsel kommt erneut",
      warte(lambda: f.status.state == State.PAUSED_COLOR, 10), (f.status.state.name, f.status.message))
nadel = [e for e in fw.log if e[0] == "needle"][marke:]
check("naechster Nadelstich trifft genau Stich 30, danach lueckenlos bis 40",
      [(x, y) for _k, x, y, _en, _d in nadel] == [s[:2] for s in steps[29:40]],
      [(x, y) for _k, x, y, _en, _d in nadel][:3])
check("Farbzaehler zaehlt den Farbwechsel nur einmal", f.status.color_index == 1, f.status.color_index)
# Vorwaerts ueber nichts hinweg: aus der Farbpause auf Stich 60 springen
f.seek(60)
f.frame_arrived()
marke = len([e for e in fw.log if e[0] == "needle"])
f.resume()
warte(lambda: f.status.done >= 62, 5)
nadel = [e for e in fw.log if e[0] == "needle"][marke:]
check("vorwaerts: naechster Nadelstich ist Stich 60",
      nadel and (nadel[0][1], nadel[0][2]) == steps[60][:2], nadel[:1])
try:
    f.seek(10)
    im_lauf = False
except RuntimeError:
    im_lauf = True
check("waehrend des Laufs abgelehnt", im_lauf)
f.stop(wait=1.0)
fw.running = False

print("\n== Fehlerpruefung 04.10.2026: USB weg, Neustart, Pausenreste, Fehlerpfad ==")
from stitchhost.machine import StitchEvent  # noqa: E402

# USB-Kabel gezogen, waehrend der Puffer voll ist: frueher sendete der Feeder
# dann nichts mehr, nur move() haette den Fehler bemerkt - der Auftrag "lief"
# endlos weiter, und Stop loeschte danach den gesicherten Stand.
fw = FakeFirmware(period_ms=100)
link = attach(MachineLink(), fw)
f = StitchFeeder(link)
f.load([(i * 40, 0, STITCH) for i in range(400)])
f.start()
warte(lambda: len(f._pending) >= 3, 5)
link._read_error = "Device not configured"      # so meldet der Lesethread ein gezogenes Kabel
check("USB weg mitten im Auftrag: ERROR mit Hinweis statt endlos RUNNING",
      warte(lambda: f.status.state == State.ERROR, 2.0) and "Verbindung" in f.status.message,
      (f.status.state.name, f.status.message))
link._read_error = None
f.stop(wait=1.0)
fw.running = False

# USB weg waehrend einer Pause: ebenfalls Fehler (Stand bleibt gesichert)
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
fw.needle_running = True
f = StitchFeeder(link)
f.load([(i * 40, 0, STITCH) for i in range(400)])
f.start()
warte(lambda: f.status.done > 10, 5)
f.pause()
warte(lambda: f._paused_ack.is_set(), 2)
link._read_error = "Device not configured"
check("USB weg in der Pause: ERROR",
      warte(lambda: f.status.state == State.ERROR, 2.0), f.status.state.name)
link._read_error = None
f.stop(wait=1.0)
fw.running = False

# Firmware hat seit dem letzten HOME neu gestartet (unaufgefordertes READY):
# ein neuer Auftrag darf nicht im verlorenen Koordinatensystem losfahren.
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
fw.println("READY")
warte(lambda: link.reset_detected, 2)
f = StitchFeeder(link)
f.load([(400, 0, STITCH)] * 5)
try:
    f.start()
    abgelehnt = False
except RuntimeError as e:
    abgelehnt = "HOME" in str(e)
check("Start nach Firmware-Neustart ohne HOME abgelehnt", abgelehnt and not fw.log)
f.stop(wait=1.0)
fw.running = False

# Pause-Anforderung des vorigen Auftrags (Pause + Stop kurz hintereinander)
# darf den neuen Auftrag nicht treffen - frueher nahm er dann einen Punkt ohne
# STOP zurueck und schickte ihn doppelt.
fw = FakeFirmware(period_ms=40)
link = attach(MachineLink(), fw)
f = StitchFeeder(link)
f._pause_pending.set()                 # liegengebliebenes Flag
f.load([(1000 + i * 160, 0, STITCH) for i in range(30)])
fw.needle_running = True
f.start()
warte(lambda: f.status.state == State.DONE, 8)
ziele = [x for kind, x, _y, _en, _d in fw.log if kind == "needle"]
check("altes Pausen-Flag: jeder Punkt genau einmal, Auftrag fertig",
      ziele == [1000 + i * 160 for i in range(30)] and f.status.state == State.DONE,
      (f.status.state.name, ziele[:4]))
f.stop(wait=1.0)
fw.running = False

# Fehler mitten im Auftrag (hier: Neustart erkannt): der Rest im Firmware-
# Puffer darf nicht weiterfahren - frueher sendete nur der Endsensor-Fall STOP.
fw = FakeFirmware(period_ms=100)
link = attach(MachineLink(), fw)
f = StitchFeeder(link)
f.load([(i * 40, 0, STITCH) for i in range(400)])
f.start()
fw.needle_running = True
warte(lambda: f.status.done > 5 and len(fw.buf) > 3, 5)
link.events.put(StitchEvent(kind="RESET"))
warte(lambda: f.status.state == State.ERROR, 2)
time.sleep(0.4)
check("nach ERROR ist der Firmware-Puffer leer (STOP gesendet)",
      f.status.state == State.ERROR and len(fw.buf) == 0 and "STOP" in fw.lines_handled,
      (f.status.state.name, len(fw.buf)))
fw.running = False

# fail(): Auftrag von aussen mit Fehler beenden (Neu verbinden/Trennen)
fw = FakeFirmware(period_ms=50)
link = attach(MachineLink(), fw)
fw.needle_running = True
f = StitchFeeder(link)
f.load([(i * 40, 0, STITCH) for i in range(400)])
f.start()
warte(lambda: f.status.done > 10, 5)
f.pause()
warte(lambda: f._paused_ack.is_set(), 2)
ri = f.resume_index
check("fail() in der Pause: ERROR mit Grund, Thread beendet, Stand unveraendert",
      f.fail("Neu verbunden", wait=1.0) and f.status.state == State.ERROR
      and f.status.message == "Neu verbunden" and not f._thread.is_alive() and f.resume_index == ri,
      (f.status.state.name, f.status.message))
fw.running = False

# Erste Nadelperiode nach langem Stillstand ("S 1 25222") ist kein Messwert
f = StitchFeeder(link)
f.status.period_ms = 100
f._apply_event(StitchEvent(kind="I", period_ms=25222))
check("unplausible Nadelperiode (25 s) wird nicht uebernommen", f.status.period_ms == 100, f.status.period_ms)
f._apply_event(StitchEvent(kind="I", period_ms=120))
check("plausible Periode schon", f.status.period_ms == 120, f.status.period_ms)

# Gescheitertes HOME: Firmware-Zaehler steht irgendwo (Ausreisserfahrt) - ein
# JOG baute daraus ein Ziel quer ueber den ganzen Rahmen.
fw = FakeFirmware()
link = attach(MachineLink(), fw)
link.home()
_orig_handle = fw.handle


def _home_kaputt(line):
    if line == "HOME":
        fw.x = -29763
        fw.println("ERR HOMING X_HOME")
    else:
        _orig_handle(line)


fw.handle = _home_kaputt
try:
    link.home()
    home_fehler = False
except MachineError:
    home_fehler = True
try:
    link.jog(0, 80)
    jog_ok = True
except MachineError as e:
    jog_ok = False
    jog_text = str(e)
check("nach gescheitertem HOME: JOG abgelehnt, Rahmen bleibt stehen",
      home_fehler and not jog_ok and "HOME" in jog_text and not [e for e in fw.log if e[0] == "jog"])
fw.handle = _orig_handle
link.home()
try:
    link.jog(80, 0)
    nach_home = True
except MachineError:
    nach_home = False
check("nach erfolgreichem HOME wieder frei", nach_home)
fw.running = False

print("\n== HOME abbrechen (Knopf) ==")
# Die Firmware liest waehrend HOME nichts - abgebrochen wird ueber einen
# Neustart des Arduino (DTR), danach gilt die Position nicht mehr.
from stitchhost.machine import NoHomeRunning  # noqa: E402

fw = FakeFirmware()
fw.home_s = 20.0                       # ein HOME, das "ewig" faehrt
link = attach(MachineLink(), fw)
ergebnis = {}


def _home_im_hintergrund():
    t0 = time.time()
    try:
        link.home()
        ergebnis["home"] = "ok"
    except MachineError as e:
        ergebnis["home"] = str(e)
    ergebnis["dauer"] = time.time() - t0


th = threading.Thread(target=_home_im_hintergrund)
th.start()
warte(lambda: link.homing and "HOME" in fw.lines_handled, 2.0)
t0 = time.time()
art = link.abort_home()
abbruch_dauer = time.time() - t0
th.join(5.0)
check("HOME-Aufruf endet sofort mit 'HOME abgebrochen'",
      "abgebrochen" in ergebnis.get("home", "") and ergebnis.get("dauer", 99) < 2.0, ergebnis)
check("Arduino per DTR neu gestartet (READY abgewartet), Treiber aus",
      art == "dtr" and fw.resets == 1 and not fw.enabled and abbruch_dauer < 3.0, (art, fw.resets, abbruch_dauer))
check("danach: kein HOME mehr aktiv, Position ungueltig, kein 'unerwarteter Neustart'",
      not link.homing and link.faulted and not link.reset_detected and link.events.empty())
try:
    link.jog(80, 0)
    jog_nach_abbruch = True
except MachineError:
    jog_nach_abbruch = False
check("JOG nach Abbruch abgelehnt (erst HOME)", not jog_nach_abbruch)
try:
    link.abort_home()
    kein_home = False
except NoHomeRunning:
    kein_home = True
check("Abbrechen ohne laufendes HOME: eigene Meldung, kein Neustart", kein_home and fw.resets == 1)
fw.home_s = 0.05
lx_ly = link.home()
check("neues HOME danach klappt und gibt den Rahmen frei",
      lx_ly == (fw.limitX, fw.limitY) and not link.faulted and not link.homing)
fw.running = False

# Rueckfall: DTR-Wechsel wirkt nicht und kein Port bekannt -> klare Meldung, Position ungueltig
fw = FakeFirmware()
fw.home_s = 20.0
fw.dtr_works = False
link = attach(MachineLink(), fw)
ergebnis = {}
th = threading.Thread(target=_home_im_hintergrund)
th.start()
warte(lambda: link.homing and "HOME" in fw.lines_handled, 2.0)
try:
    link.abort_home(ready_timeout=0.5)
    meldung = ""
except MachineError as e:
    meldung = str(e)
th.join(5.0)
check("Neustart klappt nicht: klare Meldung (Reset-Taste/USB), HOME trotzdem beendet und ungueltig",
      "Reset-Taste" in meldung and "abgebrochen" in ergebnis.get("home", "") and link.faulted and not link.homing,
      (meldung, ergebnis))
fw.running = False

print()
if FAILS:
    print(f"{len(FAILS)} FEHLGESCHLAGEN: {FAILS}")
    sys.exit(1)
print("alle Tests bestanden")
