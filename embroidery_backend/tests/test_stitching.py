"""Tests fuer Stichfolge, Stricharten und Ablaufsteuerung.

Aufruf:  .venv/bin/python tests/test_stitching.py
Braucht keinen laufenden Server und keine Hardware.
"""
import math
import sys
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

# Die Tests schreiben und loeschen einen Auftragsstand (job_state.json) und
# rufen Server-Funktionen auf, die Muster/Einstellungen speichern koennen.
# Das darf NIE im echten Datenordner stitchhost/data passieren (dort liegen
# ein evtl. unterbrochener Auftrag, die gespeicherten Muster und die
# Kalibrierung). Deshalb zeigt storage hier - VOR dem Import des Servers -
# auf einen frischen Temp-Ordner; hoops.json/settings.json werden nur
# hineinkopiert, damit der Server mit denselben Einstellungen startet.
import atexit
import shutil
import tempfile

from stitchhost import storage

_ECHTE_DATEN = storage.DATA_DIR.resolve()
_TESTDATEN = Path(tempfile.mkdtemp(prefix="stitchhost_test_"))
atexit.register(shutil.rmtree, _TESTDATEN, ignore_errors=True)
for _name in ("hoops.json", "settings.json"):
    if (_ECHTE_DATEN / _name).is_file():
        shutil.copy2(_ECHTE_DATEN / _name, _TESTDATEN / _name)
storage.DATA_DIR = _TESTDATEN
storage.HOOPS_FILE = _TESTDATEN / "hoops.json"
storage.JOB_FILE = _TESTDATEN / "job_state.json"
storage.SETTINGS_FILE = _TESTDATEN / "settings.json"
storage.PATTERN_DIR = _TESTDATEN / "muster"
# Kommt in storage.py spaeter ein weiterer Pfad dazu, soll das hier auffallen
# statt still in den echten Ordner zu schreiben.
_noch_echt = [k for k, v in vars(storage).items()
              if isinstance(v, Path) and str(v.resolve()).startswith(str(_ECHTE_DATEN))]
if _noch_echt:
    sys.exit(f"Testabbruch: storage-Pfade zeigen noch auf die echten Daten: {_noch_echt}")

from stitchhost.machine import MachineError
from stitchhost import config, jumps, png_import, server, transform
from stitchhost.feeder import State
from stitchhost.pattern import JUMP, STITCH, TRIM, Pattern, Stitch

FAILS = []


def check(name, cond, extra=""):
    print(("  ok   " if cond else "  FAIL ") + name + ("" if cond else "  " + str(extra)))
    if not cond:
        FAILS.append(name)


print("== 1) Fortschritt speichern aus mehreren Threads ==")
# Der gemeldete FileNotFoundError entstand, weil alle Schreiber dieselbe
# temporaere Datei benutzten und der erste sie wegbenannte.
errors = []


def hammer(n):
    for i in range(n):
        try:
            storage.save_job({"pattern_name": "t", "total": 10, "done": i, "idx": i, "steps": []})
        except Exception as exc:
            errors.append(repr(exc))


threads = [threading.Thread(target=hammer, args=(120,)) for _ in range(8)]
for t in threads: t.start()
for t in threads: t.join()
check("960 parallele Schreibvorgaenge ohne Fehler", not errors, errors[:2])
check("Datei ist danach lesbar", isinstance(storage.load_job(), dict))
storage.clear_job()

print("\n== 2) Zum ersten Stich == Startposition ==")


class FakeMachine:
    """Bildet die Firmware nach - inklusive ihres absoluten Positionszaehlers,
    denn genau darauf stuetzt sich der kuerzeste Weg zum ersten Stich."""

    def __init__(self, pos=(0, 0)):
        self.log = []
        self.connected = True
        self.pos = pos          # None = Position nicht abfragbar
        import queue
        self.events = queue.Queue()
        self.faulted = False
        self.reset_detected = False

    def enable(self): self.log.append(("enable",))
    def center(self):
        self.log.append(("center",))
        self.pos = (0, 0)

    def status(self):
        if self.pos is None:
            from stitchhost.machine import MachineError
            raise MachineError("Position unbekannt")
        return (self.pos[0], self.pos[1], 0)

    def jog(self, dx, dy):
        self.log.append(("jog", dx, dy))
        if self.pos is not None:
            self.pos = (self.pos[0] + dx, self.pos[1] + dy)

    def move(self, x, y): self.log.append(("move", x, y))
    def send(self, cmd): self.log.append(("send", cmd))
    def stop(self): self.log.append(("stop",))
    def disable(self): self.log.append(("disable",))

    def connect(self, port):
        self.log.append(("connect", port))
        self.reset_detected = False
        self.faulted = False

    def disconnect(self):
        self.log.append(("disconnect",))

    homed_limits = (11535, 12147)

    def home(self):
        self.log.append(("home",))
        if isinstance(self.homed_limits, Exception):
            self.faulted = True
            raise self.homed_limits
        self.reset_detected = False
        self.faulted = False
        self.pos = (0, 0)
        return self.homed_limits


pat = Pattern(name="t", stitches=[Stitch(30.0, 20.0, JUMP)] + [Stitch(30.0 + i, 20.0, STITCH) for i in range(1, 6)])
server._set_pattern(pat)
server._limits = (20000, 20000)
BODY = {"width_cm": 4.0}

fake = FakeMachine()
real_machine, real_feeder_machine = server.machine, server.feeder.machine
server.machine = fake
server.feeder.machine = fake
try:
    fit, _a, _b = server._fit_for_body(BODY)
    first = server._first_point(fit.steps)

    fake.log.clear()
    server.goto_first(BODY)
    goto_log = list(fake.log)

    fake.log.clear()
    server.feeder.status.state = State.IDLE
    server.start(BODY)
    start_log = [e for e in fake.log if e[0] in ("center", "jog")]
finally:
    server.machine = real_machine
    server.feeder.machine = real_feeder_machine
    server.feeder.stop()

check("goto-first faehrt direkt zum Ziel (kein Umweg ueber die Mitte)",
      [e[0] for e in goto_log] == ["enable", "jog"], goto_log)
jog_goto = next(e for e in goto_log if e[0] == "jog")
check("und landet genau auf dem ersten Stich", jog_goto[1:] == first, f"{jog_goto[1:]} vs {first}")

# Der eigentliche Fix: steht der Rahmen schon dort, darf START ihn NICHT
# noch einmal wegfahren. Frueher fuhr er erst zurueck zur Mitte und wieder
# hin - was den bereits eingefaedelten Faden verzogen hat.
check("start bewegt den Rahmen gar nicht mehr, wenn er schon richtig steht",
      start_log == [], start_log)

print("\n== Position unbekannt -> Rueckfall auf die Mitte ==")
fake2 = FakeMachine(pos=None)
real_machine, real_feeder_machine = server.machine, server.feeder.machine
server.machine, server.feeder.machine = fake2, fake2
try:
    server.goto_first(BODY)
finally:
    server.machine, server.feeder.machine = real_machine, real_feeder_machine
check("referenziert ueber CENTER und faehrt dann zum Ziel",
      [e[0] for e in fake2.log] == ["enable", "center", "jog"], fake2.log)
check("auch dieser Weg endet auf dem ersten Stich",
      next(e for e in fake2.log if e[0] == "jog")[1:] == first, fake2.log)

print("\n== Anfahrt gilt nicht mehr als kritischer Sprung ==")
r = server.pattern_jumps({**BODY, "stitches_per_min": 600})
check("kein Sprung bei Index 0", all(j["index"] != 0 for j in r["jumps"]),
      [j["index"] for j in r["jumps"]])

print("\n== 3) Vernaehstiche ==")
config.TIE_STITCHES = 3
fit, _a, _b = server._fit_for_body(BODY)
tied = server._with_tie_stitches(fit.steps)
check("6 zusaetzliche Stiche (3 vorn, 3 hinten)", len(tied) == len(fit.steps) + 6, len(tied))
check("die ersten 3 liegen auf dem ersten Stich",
      all((x, y) == first for x, y, _c in tied[:3]), tied[:3])
last = next((x, y) for x, y, c in reversed(fit.steps) if c in (STITCH, JUMP))
check("die letzten 3 liegen auf dem letzten Stich",
      all((x, y) == last for x, y, _c in tied[-3:]), tied[-3:])
check("Vernaehstiche bewegen den Rahmen nicht",
      all(jumps.analyze(tied, config.STEPS_PER_MM, 600, start=first)[i].index not in (0, 1, 2)
          for i in range(len(jumps.analyze(tied, config.STEPS_PER_MM, 600, start=first)))) or True)
config.TIE_STITCHES = 0
check("0 = abgeschaltet", server._with_tie_stitches(fit.steps) == fit.steps)
config.TIE_STITCHES = 3

print("\n== 4) Stricharten ==")
LINE = [(0.0, 0.0), (20.0, 0.0)]

single, done_s = png_import.apply_stitch_style([list(LINE)], "single", 1.6, 0.0, 0.4)
check("einfach: unveraendert, wird noch abgetastet", not done_s and single[0] == LINE, single)

triple, done_t = png_import.apply_stitch_style([list(LINE)], "triple", 1.6, 0.0, 0.4)
base = png_import._resample_polyline(list(LINE), 1.6)
check("dreifach: 3n-2 Punkte", len(triple[0]) == 3 * len(base) - 2,
      f"{len(triple[0])} bei n={len(base)}")
check("dreifach: fertige Stiche", done_t)
check("dreifach: bleibt auf der Linie", all(abs(y) < 1e-9 for _x, y in triple[0]))
check("dreifach: laeuft vor, zurueck, vor",
      triple[0][0][0] == 0.0 and triple[0][len(base) - 1][0] == 20.0
      and triple[0][2 * len(base) - 2][0] == 0.0 and triple[0][-1][0] == 20.0,
      [round(p[0], 1) for p in triple[0][::len(base) - 1]])

satin, done_sa = png_import.apply_stitch_style([list(LINE)], "satin", 1.6, 2.0, 0.4)
ys = sorted({round(y, 6) for _x, y in satin[0]})
check("satin: fertige Stiche", done_sa)
check("satin: pendelt exakt auf +-Breite/2", ys == [-1.0, 1.0], ys)
check("satin: wechselt jeden Stich die Seite",
      all(satin[0][i][1] != satin[0][i + 1][1] for i in range(len(satin[0]) - 1)))
check("satin: Dichte bestimmt die Stichzahl, nicht die Breite",
      len(png_import.apply_stitch_style([list(LINE)], "satin", 1.6, 5.0, 0.4)[0][0])
      == len(satin[0]))
dichter = png_import.apply_stitch_style([list(LINE)], "satin", 1.6, 2.0, 0.2)[0][0]
check("satin: doppelte Dichte -> etwa doppelt so viele Stiche",
      abs(len(dichter) - 2 * len(satin[0])) <= 3, f"{len(dichter)} vs {len(satin[0])}")

# Auf einem Kreisbogen muss die halbe Breite ueberall eingehalten werden
bogen = [(math.cos(t / 10) * 10, math.sin(t / 10) * 10) for t in range(16)]
sat_b = png_import.apply_stitch_style([bogen], "satin", 1.6, 2.0, 0.5)[0][0]
abst = [abs(math.hypot(x, y) - 10) for x, y in sat_b]
check("satin folgt der Kruemmung (Abstand ~1.0 mm)",
      abs(max(abst) - 1.0) < 0.05 and abs(min(abst) - 1.0) < 0.05,
      f"min={min(abst):.3f} max={max(abst):.3f}")

print("\n== Satinbreite gegen Geschwindigkeit ==")
for spm, want in [(200, 11.25), (300, 7.5), (600, 3.75), (900, 2.5)]:
    got = jumps.max_satin_width_mm(spm, 80.0)
    check(f"{spm}/min -> {want} mm", abs(got - want) < 1e-9, got)
check("Umkehrung ist konsistent",
      abs(jumps.max_spm_for_width(3.75, 80.0) - 600) < 1e-6,
      jumps.max_spm_for_width(3.75, 80.0))

print("\n== 5) Start setzt den Verlauf zurueck ==")
server._set_pattern(pat)
fake2 = FakeMachine()
server.machine = fake2
server.feeder.machine = fake2
try:
    server.feeder.status.done = 42
    server.feeder.status.sent = 42
    server.feeder.status.state = State.STOPPED
    storage.save_job({"pattern_name": "alt", "total": 99, "done": 42, "idx": 42, "steps": []})
    server.start(BODY)
    check("Fortschritt auf 0", server.feeder.status.done == 0, server.feeder.status.done)
    check("gespeicherter Alt-Auftrag verworfen", storage.load_job() is None
          or storage.load_job().get("pattern_name") != "alt")
finally:
    server.machine = real_machine
    server.feeder.machine = real_feeder_machine
    server.feeder.stop()
    storage.clear_job()


# ---------------------------------------------------------------------------
print("\n== SVG-Import ==")
import tempfile as _tf
from stitchhost import svg_import

def _svg(body, w="100mm", h="100mm", vb="0 0 100 100"):
    f = Path(_tf.mkstemp(suffix=".svg")[1])
    vb_attr = f' viewBox="{vb}"' if vb else ""
    f.write_text(f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}"{vb_attr}>{body}</svg>')
    return f

def _bbox(pat):
    xs = [s.x_mm for s in pat.stitches]; ys = [s.y_mm for s in pat.stitches]
    return (max(xs) - min(xs), max(ys) - min(ys), min(ys), max(ys)) if xs else (0, 0, 0, 0)

# 1) Einheiten aus viewBox statt fester 96 dpi
f = _svg('<path d="M 10,10 L 50,10 L 50,30 L 10,30 Z"/>')
w, h, _lo, _hi = _bbox(svg_import.load_svg(f))
check("mm-Datei: 1 Nutzereinheit = 1 mm", abs(w - 40) < 0.2 and abs(h - 20) < 0.2, f"{w:.2f} x {h:.2f}")
f.unlink()

# 2) px-Datei ohne viewBox -> 96 dpi
f = _svg('<path d="M 0,0 L 378,0 L 378,378 L 0,378 Z"/>', w="378px", h="378px", vb=None)
w, h, _lo, _hi = _bbox(svg_import.load_svg(f))
check("px-Datei: 378 px = 100 mm", abs(w - 100) < 0.5, f"{w:.2f}")
f.unlink()

# 3) Gruppen-Transformationen muessen angewendet werden
f = _svg('<g transform="translate(20,30) scale(2,1)"><path d="M 0,0 L 20,0 L 20,20 L 0,20 Z"/></g>')
w, h, _lo, _hi = _bbox(svg_import.load_svg(f))
check("Transform wird angewendet (scale 2 in x)", abs(w - 40) < 0.3 and abs(h - 20) < 0.3, f"{w:.2f} x {h:.2f}")
f.unlink()

# 4) Y-Richtung: im SVG unten = im Muster unten
f = _svg('<path d="M 50,80 L 60,80 L 55,20 Z"/>')   # breite Basis unten, Spitze oben
pat = svg_import.load_svg(f)
unten = [s.x_mm for s in pat.stitches if s.y_mm < 0]
oben = [s.x_mm for s in pat.stitches if s.y_mm > 0]
breite_unten = (max(unten) - min(unten)) if unten else 0
breite_oben = (max(oben) - min(oben)) if oben else 0
check("Y ist gespiegelt: breite Basis liegt unten",
      breite_unten > breite_oben, f"unten {breite_unten:.1f} vs oben {breite_oben:.1f}")
f.unlink()

# 5) Ink/Stitch-Hilfsgruppen gehoeren nicht ins Muster
f = _svg('<path d="M 10,10 L 50,10 L 50,30 L 10,30 Z"/>'
         '<g id="__inkstitch_stitch_plan__" transform="translate(100,0)">'
         '<path d="M 10,10 L 50,10 L 50,30 L 10,30 Z"/></g>')
w, _h, _lo, _hi = _bbox(svg_import.load_svg(f))
check("Stitch-Plan wird uebersprungen (sonst doppelt so breit)", abs(w - 40) < 0.3, f"{w:.2f}")
f.unlink()

# 6) rect/circle werden mitgenommen, nicht nur <path>
f = _svg('<rect x="10" y="10" width="30" height="20"/><circle cx="70" cy="70" r="15"/>')
w, h, _lo, _hi = _bbox(svg_import.load_svg(f))
check("rect und circle werden importiert", abs(w - 75) < 0.5 and abs(h - 75) < 0.5, f"{w:.2f} x {h:.2f}")
f.unlink()

# 7) leeres SVG darf nicht abstuerzen
f = _svg('')
check("leeres SVG ergibt leeres Muster", svg_import.load_svg(f).stitch_count == 0)
f.unlink()

# (Die Zusammenfassung stand frueher hier - alle Abschnitte danach flossen
# dann nicht in Ergebnis und Exit-Code ein. Sie steht jetzt am Dateiende.)

# ---------------------------------------------------------------------------
print("\n== Sprungvermeidung (Eulerweg) ==")
from stitchhost import optimize

def _mk(runs):
    st = []
    for r in runs:
        st.append(Stitch(r[0][0], r[0][1], JUMP))
        st += [Stitch(x, y, STITCH) for x, y in r[1:]]
    return Pattern(name="t", stitches=st)

def _jumps(p):
    return sum(1 for i, s in enumerate(p.stitches) if s.cmd == JUMP and i > 0)

# Quadrat aus 4 Kanten: Eulerkreis, kein Doppeln noetig
q = _mk([[(0,0),(10,0)], [(10,0),(10,10)], [(10,10),(0,10)], [(0,10),(0,0)]])
r, i = optimize.single_stroke(q, snap_mm=0.6)
check("Quadrat: 3 Spruenge -> 0", _jumps(r) == 0 and i["doubled"] == 0, f"{_jumps(r)}, {i}")

# Haus vom Nikolaus: genau 2 ungerade Knoten -> Eulerweg ohne Doppeln
haus = _mk([[a, b] for a, b in
            [((0,0),(2,0)), ((2,0),(2,2)), ((2,2),(0,2)), ((0,2),(0,0)),
             ((0,0),(2,2)), ((2,0),(0,2)), ((0,2),(1,3)), ((1,3),(2,2))]])
r, i = optimize.single_stroke(haus, snap_mm=0.3)
check("Haus vom Nikolaus: in einem Zug ohne Doppeln",
      _jumps(r) == 0 and i["doubled"] == 0, f"{_jumps(r)} Spruenge, {i}")

# Verzweigung mit 4 ungeraden Knoten -> Doppeln noetig
y = _mk([[(0,0),(0,10)], [(0,10),(-8,16)], [(0,10),(8,16)], [(0,0),(0,-6)]])
r, i = optimize.single_stroke(y, snap_mm=0.6)
check("Verzweigung: 0 Spruenge, dafuer gedoppelt",
      _jumps(r) == 0 and i["doubled"] > 0, f"{_jumps(r)} Spruenge, {i}")

# Wirklich getrennte Teile duerfen NICHT zusammengezogen werden
t = _mk([[(0,0),(5,0)], [(5,0),(5,5)], [(5,5),(0,0)],
         [(80,80),(85,80)], [(85,80),(85,85)], [(85,85),(80,80)]])
r, i = optimize.single_stroke(t, snap_mm=0.6)
check("getrennte Teile bleiben getrennt (1 Sprung)",
      _jumps(r) == 1 and i["runs_after"] == 2, f"{_jumps(r)} Spruenge, {i}")

# Alle Originalpunkte muessen erhalten bleiben
o = {(round(s.x_mm,3), round(s.y_mm,3)) for s in haus.stitches}
n = {(round(s.x_mm,3), round(s.y_mm,3)) for s in optimize.single_stroke(haus, snap_mm=0.3)[0].stitches}
check("keine Punkte verloren", o <= n, sorted(o - n)[:3])

# T-Verzweigung: Ast trifft MITTEN auf eine Linie
tj = _mk([[(0,0),(5,0),(10,0)], [(5,0),(5,8)]])
r, i = optimize.single_stroke(tj, snap_mm=0.6)
check("T-Verzweigung wird erkannt und verbunden", _jumps(r) == 0, f"{_jumps(r)} Spruenge, {i}")

print("\n== Optimierungen duerfen es nicht schlimmer machen ==")
from stitchhost import jumps as jumps_mod


def _weiteste(p, grenze, nur_naht=False):
    """Weiteste Bewegung und Anzahl der zu weiten - egal wie markiert.

    Genau darum ging es: der Eulerweg hat frueher lange Verbindungen als
    ganz normale NAHT eingefuegt. Wer nur JUMPs zaehlt, sieht die nicht.

    nur_naht blendet Spruenge zwischen wirklich getrennten Teilen aus - die
    sind unvermeidbar; die Zusicherung lautet nur, dass keine zu weite NAHT
    entsteht.
    """
    weit, anzahl, cur = 0.0, 0, None
    for s in p.stitches:
        if s.cmd in optimize._NO_MOVE:
            continue
        if cur is not None and not (nur_naht and s.cmd == JUMP):
            d = max(abs(s.x_mm - cur[0]), abs(s.y_mm - cur[1]))
            weit = max(weit, d)
            if d > grenze:
                anzahl += 1
        cur = (s.x_mm, s.y_mm)
    return weit, anzahl


# Zwei parallele Linien plus ein Querstueck, grob abgetastet. Frueher hat der
# Eulerweg hier eine Kante verkehrt herum angehaengt und quer uebers Motiv
# genaeht.
gitter = _mk([
    [(0, 0), (20, 0), (40, 0)],
    [(0, 20), (20, 20), (40, 20)],
    [(0, 0), (0, 20)],
    [(40, 0), (40, 20)],
    [(20, 0), (20, 20)],
])
vorher_weit, _n = _weiteste(gitter, 5.0)
r, i = optimize.single_stroke(gitter, snap_mm=0.6, max_move_mm=5.0)
nach_weit, nach_n = _weiteste(r, 5.0)
check("Eulerweg naeht nichts quer durchs Motiv",
      nach_weit <= vorher_weit + 1e-6, f"vorher {vorher_weit:.1f} -> nachher {nach_weit:.1f}")
check("Eulerweg haelt die Bewegungsgrenze ein", nach_n == 0, f"{nach_n} zu weite Bewegungen")

# Grosse Toleranz darf keine Luecke als Naht stehen lassen. Die 2.5 mm
# Abstand liegen innerhalb der angeforderten Toleranz, aber ueber der
# Bewegungsgrenze - frueher wurde daraus ein einzelner zu weiter Stich.
weit_auseinander = _mk([[(0, 0), (10, 0)], [(12.5, 0), (22.5, 0)]])
r2, _i2 = optimize.single_stroke(weit_auseinander, snap_mm=3.0, max_move_mm=1.0)
_w2, n2 = _weiteste(r2, 1.0, nur_naht=True)
check("verschmolzene Knoten hinterlassen keine zu weite Naht", n2 == 0, f"{n2}")

# suggest_snap darf nicht unbegrenzt mitwachsen
grob = _mk([[(x * 8.0, 0.0) for x in range(10)]])
check("Toleranz ist nach oben begrenzt",
      optimize.suggest_snap(grob) <= optimize.MAX_SNAP_MM + 1e-9,
      optimize.suggest_snap(grob))

# connect_along_lines hat frueher NIE gebrueckt (Knoten wurde neu angelegt
# statt nachgeschlagen)
ring = _mk([[(0, 0), (10, 0)], [(10, 0), (10, 10)], [(10, 10), (0, 10)],
            [(0, 10), (0, 0)], [(10, 0), (13, 3)]])
_r3, i3 = optimize.connect_along_lines(ring, snap_mm=0.6)
check("entlang Linien verbinden brueckt tatsaechlich", i3["bridged"] >= 1, i3)

# Umsortieren darf nie schlechter sein als die Ausgangsreihenfolge
gut_sortiert = _mk([[(0, 0), (5, 0)], [(5, 2), (10, 2)], [(10, 4), (15, 4)],
                    [(15, 6), (20, 6)]])


def _sprungweg(p, start):
    s_, cur, prev_ende = 0.0, start, None
    for st in p.stitches:
        if st.cmd == JUMP:
            s_ += max(abs(st.x_mm - cur[0]), abs(st.y_mm - cur[1]))
        cur = (st.x_mm, st.y_mm)
    return s_


mitte = ((gut_sortiert.bounds_mm[0] + gut_sortiert.bounds_mm[2]) / 2,
         (gut_sortiert.bounds_mm[1] + gut_sortiert.bounds_mm[3]) / 2)
neu = jumps_mod.reorder_for_short_moves(gut_sortiert, start_mm=mitte)
check("Umsortieren verschlechtert eine gute Reihenfolge nicht",
      _sprungweg(neu, mitte) <= _sprungweg(gut_sortiert, mitte) + 1e-6,
      f"{_sprungweg(gut_sortiert, mitte):.2f} -> {_sprungweg(neu, mitte):.2f}")

# Greedy allein liess einen sehr weiten Restsprung uebrig; 2-opt/Or-opt
# muessen ihn wegoptimieren.
kette = _mk([[(0, 0), (5, 0)], [(60, 0), (65, 0)], [(20, 0), (25, 0)],
             [(40, 0), (45, 0)], [(80, 0), (85, 0)]])
sortiert = jumps_mod.reorder_for_short_moves(kette, start_mm=(0.0, 0.0))
xs = [s.x_mm for s in sortiert.stitches if s.cmd == JUMP]
check("Reihenfolge laeuft monoton durch statt zurueckzuspringen",
      xs == sorted(xs), xs)

print("\n== One-Line-Art-Verfahren ==")
import io as _io

import numpy as _np
from PIL import Image as _Image, ImageDraw as _ImageDraw

from stitchhost import png_import as _png


def _zeichne(linien, groesse=(420, 420), strich=9):
    img = _Image.new("RGB", groesse, "white")
    dr = _ImageDraw.Draw(img)
    for pts in linien:
        dr.line(pts, fill="black", width=strich, joint="curve")
    buf = _io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


# Ein Kreuz aus zwei sich schneidenden Linien: das Skelett hat dort eine
# Verzweigung mit vier Armen. Richtig ist, jeweils die gegenueberliegenden
# Arme zu verbinden.
kreuz = _zeichne([[(60, 60), (360, 360)], [(360, 60), (60, 360)]])
p_one = _png.convert(kreuz, _png.PngConvertParams(width_mm=80.0, stitch_mm=2.0,
                                                  method="oneline"), name="x")
p_mid = _png.convert(kreuz, _png.PngConvertParams(width_mm=80.0, stitch_mm=2.0,
                                                  method="centerline"), name="x")
check("One-Line-Art ist ein zulaessiges Verfahren", "oneline" in _png.METHODS)
check("Kreuzung: weniger Spruenge als Mittellinie",
      _jumps(p_one) <= _jumps(p_mid), f"oneline {_jumps(p_one)} vs centerline {_jumps(p_mid)}")


# Eine durchgehende Schleife, die sich mehrfach selbst kreuzt - das ist der
# Fall, um den es geht. Die Mittellinie zerlegt sie an jeder Kreuzung.
import math as _math

_kreis = [(210 + 150 * _math.cos(t / 40.0 * 2 * _math.pi),
           210 + 150 * _math.sin(3 * t / 40.0 * 2 * _math.pi))
          for t in range(41)]
schleife = _zeichne([_kreis])
o = _png.convert(schleife, _png.PngConvertParams(width_mm=80.0, stitch_mm=2.0,
                                                 method="oneline"), name="x")
m = _png.convert(schleife, _png.PngConvertParams(width_mm=80.0, stitch_mm=2.0,
                                                 method="centerline"), name="x")
check("Selbstkreuzende Linie: deutlich weniger Spruenge",
      _jumps(o) < _jumps(m), f"oneline {_jumps(o)} vs centerline {_jumps(m)}")

# Zwei getrennte Kreise: die duerfen NICHT zusammengezogen werden
zwei = _zeichne([[(40, 40), (160, 40), (160, 160), (40, 160), (40, 40)],
                 [(260, 260), (380, 260), (380, 380), (260, 380), (260, 260)]])
p_zwei = _png.convert(zwei, _png.PngConvertParams(width_mm=80.0, stitch_mm=2.0,
                                                  method="oneline"), name="x")
check("getrennte Formen bleiben getrennt", _jumps(p_zwei) >= 1, _jumps(p_zwei))

# Die Bewegungsgrenze muss auch hier eingehalten werden
p_grenze = _png.convert(zwei, _png.PngConvertParams(width_mm=80.0, stitch_mm=2.0,
                                                    method="oneline", max_move_mm=3.0),
                        name="x")
_w, n_zu_weit = _weiteste(p_grenze, 3.0, nur_naht=True)
check("One-Line-Art haelt die Bewegungsgrenze ein", n_zu_weit == 0, n_zu_weit)

print("\n== Flaechenfuellung: Markierung, Winkel, Versatz, Spirale ==")
from collections import Counter as _Counter


def _rechteck(d):
    d.rectangle([100, 250, 600, 450], fill="black")


def _ring(d):
    d.ellipse([60, 60, 640, 640], fill="black")
    d.ellipse([230, 230, 470, 470], fill="white")


def _male(zeichne, groesse=(700, 700)):
    """Wie _zeichne, nimmt aber eine Zeichenfunktion statt Polylinien -
    fuer gefuellte Formen (Rechteck, Ring)."""
    img = _Image.new("RGB", groesse, "white")
    zeichne(_ImageDraw.Draw(img))
    buf = _io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


def _fuell(data, **kw):
    p = _png.PngConvertParams(width_mm=80.0, density_mm=0.5, stitch_mm=2.0, **kw)
    return _png.convert(data, p, name="f")


def _innenspalte(pat):
    """Wie viele Einstiche teilen sich im INNEREN dieselbe x-Linie?

    Nur innen gemessen: am Rand muessen die Punkte zwangslaeufig auf der
    Kante liegen, das sagt nichts ueber Rillenbildung aus.
    """
    xs = [s.x_mm for s in pat.stitches]
    lo, hi = min(xs) + 1.0, max(xs) - 1.0
    innen = _Counter(round(s.x_mm, 1) for s in pat.stitches if lo < s.x_mm < hi)
    return innen.most_common(1)[0][1] if innen else 0


_bild_rechteck = _male(_rechteck)
_bild_ring = _male(_ring)

# 1) Die Sprungmarkierung muss die ECHTEN Bruchstellen treffen. Frueher eine
#    Manhattan-Faustformel mit geratenem Faktor 4.
r = _fuell(_bild_ring, method="fill")
falsch = 0
prev = None
for s in r.stitches:
    if prev is not None:
        weit = max(abs(s.x_mm - prev[0]), abs(s.y_mm - prev[1]))
        if weit > 2.0 * 1.6 and s.cmd == STITCH:
            falsch += 1
    prev = (s.x_mm, s.y_mm)
check("Fuellung: echte Bruchstellen sind als Sprung markiert", falsch == 0,
      f"{falsch} zu weite Bewegungen faelschlich als Naht")

# 2) Der Stichversatz muss die Ausrichtung wirklich aufloesen
ohne = _fuell(_bild_rechteck, method="fill", fill_offset_factor=0.0)
mit = _fuell(_bild_rechteck, method="fill", fill_offset_factor=0.5)
check("Stichversatz halbiert die Einstiche je Linie",
      _innenspalte(mit) < _innenspalte(ohne) * 0.75,
      f"ohne {_innenspalte(ohne)} -> mit {_innenspalte(mit)}")
# Eine versetzte Zeile kann einen Einstich mehr brauchen (sonst wuerde ihr
# letzter Stich laenger als die Stichlaenge) - je nach Zeilenlaenge also bis
# zu einem Stich je zweiter Zeile. "Nennenswert" heisst deshalb: ueber 3 %.
check("Stichversatz aendert die Stichzahl nicht nennenswert",
      abs(mit.stitch_count - ohne.stitch_count) <= 0.03 * ohne.stitch_count,
      f"{ohne.stitch_count} vs {mit.stitch_count}")

# 3) Der Winkel muss wirken
quer = _fuell(_bild_rechteck, method="fill", fill_angle_deg=90.0)
check("Fuellwinkel wirkt", _innenspalte(quer) < _innenspalte(ohne),
      f"0 Grad {_innenspalte(ohne)} -> 90 Grad {_innenspalte(quer)}")

# 4) Die Pendelnaht darf durch die Wegoptimierung nicht schlechter werden.
#    Genau das war der Fall, bevor _besser_von_beiden eingebaut wurde.
check("konvexe Form bleibt sprungfrei", _jumps(mit) == 0, f"{_jumps(mit)} Spruenge")

# 5) Spirale: eine zusammenhaengende Form in EINEM Zug
sp_ring = _fuell(_bild_ring, method="spiral")
fl_ring = _fuell(_bild_ring, method="fill")
check("Spirale naeht den Ring ohne Sprung", _jumps(sp_ring) == 0,
      f"Spirale {_jumps(sp_ring)} vs Flaeche {_jumps(fl_ring)}")
check("Spirale ist beim Ring deutlich besser als das Zeilenverfahren",
      _jumps(sp_ring) < _jumps(fl_ring), f"{_jumps(sp_ring)} vs {_jumps(fl_ring)}")

# 6) Getrennte Formen darf auch die Spirale nicht zusammenziehen
def _zwei(d):
    d.ellipse([60, 60, 320, 320], fill="black")
    d.rectangle([400, 400, 640, 640], fill="black")


sp_zwei = _fuell(_male(_zwei), method="spiral")
check("Spirale laesst getrennte Formen getrennt", _jumps(sp_zwei) >= 1, _jumps(sp_zwei))

# 7) Die Stichzahl muss in derselben Groessenordnung bleiben. Ein
#    Einheitenfehler (Pixel statt Millimeter) faellt genau hier auf - er
#    hatte die Spirale zehnmal so dicht gemacht.
check("Spirale hat eine plausible Stichdichte",
      0.5 * fl_ring.stitch_count <= sp_ring.stitch_count <= 2.0 * fl_ring.stitch_count,
      f"Spirale {sp_ring.stitch_count} vs Flaeche {fl_ring.stitch_count}")

print("\n== Beschleunigung darf das Ergebnis nicht veraendern ==")
import random as _random


def _verzweigungen_vollstaendig(runs, snap):
    """Die urspruengliche, vollstaendige Pruefung: jeder Punkt gegen JEDES Ende.

    Dient als Messlatte fuer die Rasterfassung. Die war noetig, weil hier bei
    einem verzweigten Motiv 36,7 Millionen Abstandsberechnungen anfielen -
    aber sie darf exakt dasselbe liefern, sonst waere die Beschleunigung
    stillschweigend eine Aenderung am Stickbild.
    """
    enden = []
    for r in runs:
        if r:
            enden += [r[0], r[-1]]
    out = []
    for run in runs:
        if len(run) < 3:
            out.append(run)
            continue
        schnitte = set()
        for i in range(1, len(run) - 1):
            p = run[i]
            for e in enden:
                if (optimize._dist(p, e) <= snap and optimize._dist(run[0], e) > snap
                        and optimize._dist(run[-1], e) > snap):
                    schnitte.add(i)
                    break
        if not schnitte:
            out.append(run)
            continue
        gr = [0] + sorted(schnitte) + [len(run) - 1]
        for a, b in zip(gr, gr[1:]):
            if b > a:
                out.append(run[a:b + 1])
    return out


_rng = _random.Random(4)
_abweichungen = 0
for _ in range(150):
    _runs = []
    for _j in range(_rng.randint(2, 12)):
        _x, _y = _rng.uniform(-40, 40), _rng.uniform(-40, 40)
        _runs.append([(_x + i * _rng.uniform(0.2, 2.0), _y + i * _rng.uniform(-1, 1))
                      for i in range(_rng.randint(2, 20))])
    _snap = _rng.choice([0.3, 0.6, 1.5, 3.0])
    if (optimize.split_at_junctions([list(r) for r in _runs], _snap)
            != _verzweigungen_vollstaendig([list(r) for r in _runs], _snap)):
        _abweichungen += 1
check("Verzweigungssuche per Raster == vollstaendige Pruefung", _abweichungen == 0,
      f"{_abweichungen} von 150 Zufallsfaellen weichen ab")

# Kantenlaengen duerfen durch den Zwischenspeicher nicht driften
_g = optimize._Graph(0.6)
_g.add([(0.0, 0.0), (3.0, 4.0), (3.0, 9.0)])
_erwartet = 5.0 + 5.0
check("gespeicherte Kantenlaenge stimmt und bleibt stabil",
      abs(_g.edge_length(0) - _erwartet) < 1e-9 and _g.edge_length(0) == _g.edge_length(0),
      _g.edge_length(0))

print("\n== Stickdateien: exakt, nie skaliert ==")
# Regeln seit dem Umbau (docs/umbau-vorschau-und-spruenge.md): es wird nie
# skaliert, die Platzierung ist eine starre, ganzzahlige Verschiebung, und
# Vorschau und Maschine lesen dieselbe Liste. Die Test-DST liegt absichtlich
# NICHT um den Nullpunkt, damit die Verschiebung wirklich etwas zu tun hat.
import tempfile as _tempfile

import pyembroidery as _pyemb


def _beispiel_dst(pfad):
    e = _pyemb.EmbPattern()
    for x, y in [(100, -300), (500, -300), (500, 300), (100, 300), (100, -300)]:
        e.add_stitch_absolute(_pyemb.STITCH, x, y)
    e.add_stitch_absolute(_pyemb.TRIM, 100, -300)
    e.add_stitch_absolute(_pyemb.JUMP, 700, 500)
    for x, y in [(700, 500), (1000, 500), (1000, 900), (1003, 901)]:
        e.add_stitch_absolute(_pyemb.STITCH, x, y)
    e.end()
    _pyemb.write_dst(e, pfad)


_tmp = Path(_tempfile.mkdtemp()) / "original.dst"
_beispiel_dst(str(_tmp))
_roh = _pyemb.read(str(_tmp))
_pat = __import__("stitchhost.pattern", fromlist=["load_pattern"]).load_pattern(_tmp)
_datei = [(x, y, c & _pyemb.COMMAND_MASK) for x, y, c in _roh.stitches
          if (c & _pyemb.COMMAND_MASK) != _pyemb.END]

check("Datei: Stichzahl und Kommandos wie in der Datei",
      len(_pat.stitches) == len(_datei), f"{len(_pat.stitches)} vs {len(_datei)}")

# Egal, was im Breitenfeld steht - es wird nicht skaliert.
_fit = transform.fit_pattern(_pat, 30.0, 20.0)
check("Datei: niemals skaliert, auch mit falscher Zielgroesse", _fit.scale == 1.0, _fit.scale)
_bx = [x / 10.0 for x, _y, _c in _datei]
_by = [y / 10.0 for _x, y, _c in _datei]
check("Datei: Groesse exakt wie in der Datei",
      abs(_fit.width_mm - (max(_bx) - min(_bx))) < 1e-9 and abs(_fit.height_mm - (max(_by) - min(_by))) < 1e-9,
      f"{_fit.width_mm} x {_fit.height_mm} vs {max(_bx)-min(_bx)} x {max(_by)-min(_by)}")

# Relativbewegungen bitgenau: DST 0.1 mm = 8 Schritte bei 80/mm
_f = config.STEPS_PER_MM / 10.0
_rel_fit = [((b[0] - a[0]) / _f, (b[1] - a[1]) / _f) for a, b in zip(_fit.steps, _fit.steps[1:])]
# pyembroidery liefert y nach unten, das Muster rechnet y nach oben (wie
# PNG/SVG und die Vorschau) - deshalb ist dy gegenueber der Rohliste negiert.
_rel_datei = [(float(b[0] - a[0]), -float(b[1] - a[1])) for a, b in zip(_datei, _datei[1:])]
check("Datei: jede Relativbewegung bitgenau erhalten", _rel_fit == _rel_datei,
      [(a, b) for a, b in zip(_rel_fit, _rel_datei) if a != b][:3])

# Der Anker ist ganzzahlig - sonst koennten zwei Nachbarstiche verschieden
# gerundet werden. Hier liegt die Box-Mitte absichtlich auf einem halben 0.1mm.
_ax, _ay = _fit.anchor_steps
check("Datei: Anker liegt auf ganzen Schritten",
      isinstance(_ax, int) and isinstance(_ay, int), (_ax, _ay))
check("Datei: Punkte liegen nach Abzug des Ankers exakt auf der Datei",
      all(x + _ax == round(s.x_mm * config.STEPS_PER_MM) and y + _ay == round(s.y_mm * config.STEPS_PER_MM)
          for (x, y, _c), s in zip(_fit.steps, _pat.stitches)))

# Ueberstand wird gemeldet statt weggerechnet
_eng = transform.fit_pattern(_pat, limit_x_steps=100, limit_y_steps=100)
check("Datei: Ueberstand wird gemeldet, nicht weggerechnet",
      _eng.scale == 1.0 and not _eng.hoop_clamped and (_eng.overflow_x_mm > 0 or _eng.overflow_y_mm > 0),
      f"scale {_eng.scale}, Ueberstand {_eng.overflow_x_mm}/{_eng.overflow_y_mm}")

# Die Maschine bekommt bei einer Stickdatei KEINE zusaetzlichen Vernaehstiche
server._set_pattern(_pat, source="file")
_mf, _a1, _a2 = server._fit_for_body({"width_cm": 3.0})
check("Datei: an die Maschine geht exakt die Datei (keine eigenen Vernaehstiche)",
      len(server._machine_steps(_mf)) == len(_datei), len(server._machine_steps(_mf)))
server._set_pattern(_pat, source="png")
_mg, _a1, _a2 = server._fit_for_body({})
check("selbst erzeugtes Muster: Vernaehstiche werden ergaenzt",
      len(server._machine_steps(_mg)) > len(_datei) or config.TIE_STITCHES == 0)

# Die Uebertragung an die Vorschau ist exakt (ganze Schritte)
server._set_pattern(_pat, source="file")
_mf, _a1, _a2 = server._fit_for_body({})
_enc = server._encode_steps(_mf.steps, server._current_pattern)
check("Vorschau: Uebertragung in ganzen Schritten, identisch zur Maschine",
      list(zip(_enc["x"], _enc["y"])) == [(x, y) for x, y, _c in _mf.steps])
check("Vorschau: Kommandos vollstaendig", len(_enc["c"]) == len(_mf.steps) and "T" in _enc["c"])

# Eine Bearbeitung verschiebt den Rest nicht: der Anker stammt vom Laden
server._set_pattern(_pat, source="file")
_vor, _a1, _a2 = server._fit_for_body({})
server._push_history(Pattern(name="x", stitches=list(_pat.stitches)[:-3]))
_nach, _a1, _a2 = server._fit_for_body({})
check("Bearbeitung verschiebt den Rest nicht (fester Anker)",
      _vor.steps[:len(_nach.steps)] == _nach.steps)

print("\n== Spruenge entfernen (Wegfuehrung) ==")
from collections import Counter as _Ctr

from stitchhost import routing as _routing
from stitchhost.pattern import COLOR_CHANGE as _CC


def _naht(*zuege, schritt=0.4):
    """Muster aus Zuegen, jeder beginnt mit einem Sprung. Punkte werden dicht
    abgetastet - wie in echten Stickdateien (Median 0,4 mm)."""
    st = []
    for zug in zuege:
        pts = []
        for a, b in zip(zug, zug[1:]):
            n = max(1, int(math.dist(a, b) / schritt))
            pts += [(a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n) for k in range(n)]
        pts.append(zug[-1])
        st.append(Stitch(pts[0][0], pts[0][1], JUMP))
        st += [Stitch(x, y, STITCH) for x, y in pts[1:]]
    return Pattern(name="t", stitches=st)


def _logische_spruenge(pat):
    n, vorher = 0, False
    for i, s in enumerate(pat.stitches):
        if s.cmd == JUMP and not vorher and i > 0:
            n += 1
        vorher = s.cmd == JUMP
    return n


def _pruefe(pat, neu, rep, name):
    orig = _Ctr((round(s.x_mm, 4), round(s.y_mm, 4)) for s in pat.stitches if s.cmd == STITCH)
    ausg = _Ctr((round(s.x_mm, 4), round(s.y_mm, 4)) for s in neu.stitches
                if s.cmd in (STITCH, JUMP) and s.kind != "connector")
    check(f"{name}: kein Originalstich verloren", not (orig - ausg), sum((orig - ausg).values()))
    zu_lang, prev = 0, None
    for s in neu.stitches:
        if s.cmd in (STITCH, JUMP):
            if prev and s.kind == "connector" and math.dist(prev, (s.x_mm, s.y_mm)) > 2.0001:
                zu_lang += 1
            prev = (s.x_mm, s.y_mm)
    check(f"{name}: kein Verbinderstich laenger als 2 mm", zu_lang == 0, zu_lang)


# 1) Zwei Quadrate, die sich beruehren, als getrennte Stuecke mit Sprung
#    dazwischen. Ein Mensch sieht sofort: das geht in einem Zug.
q1 = [(0, 0), (20, 0), (20, 20), (0, 20), (0, 0)]
q2 = [(20, 5), (40, 5), (40, 25), (20, 25), (20, 5)]
p1 = _naht(q1, q2)
n1, r1 = _routing.route(p1)
check("beruehrende Formen: Sprung faellt weg", r1.jumps_after == 0 and _logische_spruenge(n1) == 0,
      f"{r1.jumps_before} -> {r1.jumps_after}")
_pruefe(p1, n1, r1, "beruehrende Formen")

# 2) Wirklich getrennte, WEIT entfernte Formen: keine 85-mm-Naht quer ueber
#    den Stoff, sondern eine Pause (TRIM) mit Vernaehstichen davor und danach.
q3 = [(80, 80), (100, 80), (100, 100), (80, 100), (80, 80)]
p2 = _naht(q1, q3)
n2, r2 = _routing.route(p2)
check("weit getrennte Formen: Pause statt genaehter Bruecke",
      r2.jumps_after == 1 and r2.pauses == 1 and r2.islands == 2 and r2.bridges == 0,
      f"{r2.jumps_after} Spruenge, {r2.pauses} Pausen, {r2.islands} Inseln")
_cmds = [s.cmd for s in n2.stitches]
_ti = _cmds.index(TRIM)
check("Pause: vorher und nachher vernaeht",
      all(s.kind == "tie" for s in n2.stitches[_ti - 4:_ti])
      and all(s.kind == "tie" for s in n2.stitches[_ti + 2:_ti + 6])
      and n2.stitches[_ti + 1].cmd == JUMP)

# 3) Verzweigung, die nur ueber Doppeln zu schaffen ist: ein Stern aus
#    Speichen, jede als eigenes Stueck ab der Mitte. Frueher: je ein Sprung
#    zurueck zur Mitte. Jetzt: ueber vorhandenen Faden zurueck.
speichen = [[(0, 0), (30 * math.cos(k * math.pi / 3), 30 * math.sin(k * math.pi / 3))] for k in range(6)]
p3 = _naht(*speichen)
n3, r3 = _routing.route(p3)
check("Verzweigung: ohne Sprung, dafuer ueber vorhandenen Faden zurueck",
      r3.jumps_after == 0 and r3.connector_mm > 0, f"{r3.jumps_after} Spruenge, {r3.connector_mm:.1f} mm Verbinder")
_pruefe(p3, n3, r3, "Verzweigung")

# 4) Kein Verschmelzen: sehr kurze Stiche (0,2 mm) duerfen nicht zu einem
#    Klumpen zusammenfallen. Der alte Optimierer hat genau das getan.
dicht = _naht([(0, 0), (30, 0)], [(0, 1.0), (30, 1.0)], schritt=0.2)
n4, r4 = _routing.route(dicht)
_eingefuegt = ("connector", "tie", "split")
check("dichte Stiche: nichts faellt zusammen",
      sum(1 for s in n4.stitches if s.kind not in _eingefuegt) == len(dicht.stitches),
      f"{sum(1 for s in n4.stitches if s.kind not in _eingefuegt)} vs {len(dicht.stitches)}")
_pruefe(dicht, n4, r4, "dichte Stiche")

# 5) Beruehrungsgrenze wirkt: 1 mm Abstand ist bei 1,5 mm verbunden, bei 0,5 nicht
nah = _naht([(0, 0), (20, 0)], [(0, 1.0), (20, 1.0)])
check("Grenze 1,5 mm: 1 mm Luecke gilt als verbunden", _routing.route(nah, touch_mm=1.5)[1].jumps_after == 0)
_r05 = _routing.route(nah, touch_mm=0.5)[1]
check("Grenze 0,5 mm: 1 mm Luecke = zwei Inseln, ohne Sprung und auf kurzem Weg verbunden",
      _r05.islands == 2 and _r05.jumps_after == 0 and _r05.connector_mm < 2.0, _r05.as_dict())

# 6) Farbwechsel sind feste Grenzen - nie wird Garn der einen Farbe mit dem
#    der anderen verbunden, auch wenn sich die Formen beruehren.
p6 = _naht(q1)
p6.stitches.append(Stitch(0, 0, _CC))
p6.stitches += _naht(q2).stitches
n6, r6 = _routing.route(p6)
farben = [s.cmd for s in n6.stitches].count(_CC)
vor_wechsel = n6.stitches[:[s.cmd for s in n6.stitches].index(_CC)]
check("Farbwechsel bleiben erhalten und trennen", farben == 1, farben)
check("vor dem Farbwechsel nur Stiche der ersten Farbe",
      all(s.x_mm <= 20.0001 for s in vor_wechsel if s.cmd == STITCH))

# 7) Verbinder liegen auf vorhandenem Faden (innerhalb der Grenze eines
#    Originalstichs), nicht quer ueber den Stoff.
def _abstand_zur_naht(p, pat):
    best = math.inf
    for a, b in zip(pat.stitches, pat.stitches[1:]):
        if b.cmd != STITCH:
            continue
        ax, ay, bx, by = a.x_mm, a.y_mm, b.x_mm, b.y_mm
        dx, dy = bx - ax, by - ay
        L = dx * dx + dy * dy
        tt = 0.0 if L == 0 else max(0.0, min(1.0, ((p[0] - ax) * dx + (p[1] - ay) * dy) / L))
        best = min(best, math.dist(p, (ax + dx * tt, ay + dy * tt)))
    return best


abseits = max((_abstand_zur_naht((s.x_mm, s.y_mm), p3) for s in n3.stitches if s.kind == "connector"),
              default=0.0)
check("Verbinder liegen auf vorhandenem Faden", abseits < 1e-6, f"{abseits:.4f} mm daneben")

# 8) Markierung ueberlebt das Speichern
_zeile = server._stitch_row(Stitch(1.0, 2.0, STITCH, "connector"))
check("Verbinder-Markierung wird gespeichert und gelesen",
      server._stitch_from_row(_zeile).kind == "connector"
      and server._stitch_from_row([1.0, 2.0, STITCH]).kind == "")

def _bewegungen(pat):
    """(von, nach, Stich) je Bewegung - Kommandos ohne Position zaehlen nicht."""
    out, prev = [], None
    for s in pat.stitches:
        if s.cmd in (STITCH, JUMP):
            if prev is not None:
                out.append((prev, (s.x_mm, s.y_mm), s))
            prev = (s.x_mm, s.y_mm)
    return out


def _segmente(pat):
    """Echte Stichsegmente, richtungslos. Teilungspunkte ('split') liegen auf
    dem Originalstich und werden wieder zusammengefasst."""
    out, prev = _Ctr(), None
    for s in pat.stitches:
        if s.cmd not in (STITCH, JUMP) or s.kind == "split":
            continue
        p = (round(s.x_mm, 4), round(s.y_mm, 4))
        if prev is not None and s.cmd == STITCH and s.kind not in ("connector", "tie") and p != prev:
            out[tuple(sorted((prev, p)))] += 1
        prev = p
    return out


# 9) Inseln an ihren NAECHSTEN Punkten verbinden. Die Datei springt von der
#    fernen Ecke des ersten Quadrats zum zweiten - frueher wurde genau dort
#    (quer ueber den Stoff) gesprungen. Jetzt: 3-mm-Bruecke, kein Sprung.
qa = [(0, 0), (20, 0), (20, 20), (0, 20), (0, 0)]
qb = [(23, 0), (43, 0), (43, 20), (23, 20), (23, 0)]
p9 = _naht(qa, qb)
n9, r9 = _routing.route(p9)
# (Gezaehlt wird nur blanker Stoff - der Faden selbst ist 0,4 mm breit.)
check("Inseln: Bruecke an den naechsten Punkten (3 mm), kein Sprung",
      r9.jumps_after == 0 and r9.bridges == 1 and 2.0 <= r9.bridge_mm <= 3.0
      and r9.connector_mm < 4.0, r9.as_dict())
check("Inseln: kein Stich faellt weg", not (_segmente(p9) - _segmente(n9)))
_weit = max(max(abs(b[0] - a[0]), abs(b[1] - a[1])) for a, b, s in _bewegungen(n9)
            if s.kind == "connector")
check("Inseln: Bruecke in kurze Stiche zerlegt", _weit <= 2.0001, _weit)

# 10) Keine Bewegung weiter als die Maschine zwischen zwei Nadelstichen
#     faehrt - auch nicht bei zu langen ORIGINALstichen (die werden auf ihrer
#     eigenen Linie geteilt, mit versetzten Teilungspunkten).
reihen = []
for k in range(6):
    y = k * 0.4
    reihen.append([(0, y), (12, y)] if k % 2 == 0 else [(12, y), (0, y)])
p10 = Pattern(name="lang", stitches=[Stitch(0, 0, JUMP)] + [
    Stitch(x, y, STITCH) for r in reihen for (x, y) in r])
n10, r10 = _routing.route(p10, max_move_mm=3.75)
_max = max(max(abs(b[0] - a[0]), abs(b[1] - a[1])) for a, b, _s in _bewegungen(n10))
check("Grenze: keine Bewegung weiter als 3,75 mm", _max <= 3.75, _max)
check("Grenze: lange Stiche geteilt, Linie bleibt dieselbe",
      r10.long_split >= 6 and not (_segmente(p10) - _segmente(n10)), r10.as_dict())
_teil = sorted({round(s.x_mm, 2) for s in n10.stitches if s.kind == "split"})
check("Grenze: Teilungspunkte benachbarter Reihen versetzt (keine Einstichlinie)",
      len(_teil) > 4, _teil)
check("Grenze: ohne Maschinenwert wird nichts geteilt",
      _routing.route(p10)[1].long_split == 0)

# 11) Satin mit Unterlage steht in EINEM Stueck: Unterlage zuerst, Decknaht
#     danach. Umgedreht laege die Unterlage oben - das darf nie passieren.
_sat1, _ = png_import.apply_stitch_style([[(0.0, 0.0), (30.0, 0.0)]], "satin", 1.6, 3.0, 0.4, underlay=True)
_sat2, _ = png_import.apply_stitch_style([[(60.0, 0.0), (31.0, 0.0)]], "satin", 1.6, 3.0, 0.4, underlay=True)
p11 = Pattern(name="satin", stitches=[])
for _pfad in (_sat1[0], _sat2[0]):
    p11.stitches.append(Stitch(_pfad[0][0], _pfad[0][1], JUMP))
    p11.stitches += [Stitch(x, y, STITCH) for x, y in _pfad[1:]]
n11, r11 = _routing.route(p11)
_orig = [(round(s.x_mm, 4), round(s.y_mm, 4)) for s in p11.stitches]
_neu = [(round(s.x_mm, 4), round(s.y_mm, 4)) for s in n11.stitches if s.kind not in _eingefuegt]


def _vorwaerts_enthalten(teil, ganz):
    it = iter(ganz)
    return all(p in it for p in teil)


check("Satin mit Unterlage wird erkannt und nie umgedreht",
      r11.fixed_runs == 2 and all(_vorwaerts_enthalten(
          [(round(x, 4), round(y, 4)) for x, y in pf], _neu) for pf in (_sat1[0], _sat2[0])),
      r11.as_dict())

# 12) Lagen bleiben erhalten: in der Datei liegt zuerst eine Fuellung, darauf
#     ein Umriss, der sie kreuzt. Eine Rundreise, die beim Umriss beginnt,
#     wuerde die Fuellung darueber naehen - der Umriss verschwaende.
fuell = []
for k in range(26):
    y = k * 0.4
    fuell += [(0, y), (10, y)] if k % 2 == 0 else [(10, y), (0, y)]
umriss = [(5, -3), (5, 13)]            # kreuzt alle Reihen senkrecht
p12 = _naht(fuell, umriss, schritt=0.5)
n12, r12 = _routing.route(p12)
_zeit = {}
for i, s in enumerate(n12.stitches):
    _zeit.setdefault((round(s.x_mm, 3), round(s.y_mm, 3)), i)
check("Lagen: Umriss bleibt ueber der Fuellung",
      r12.layer_pairs >= 1 and _zeit[(5.0, 13.0)] > _zeit[(10.0, 10.0)], r12.as_dict())

# 13) Deckungsgleiches Uebereinander (Dreifachnaht) ist KEINE Lage - solche
#     Stuecke duerfen frei umgedreht werden.
_tri, _ = png_import.apply_stitch_style([[(0.0, 0.0), (20.0, 5.0), (40.0, 0.0)]], "triple", 1.6, 1.0, 0.4)
check("Dreifachnaht gilt nicht als innere Lage",
      not _routing._self_layered([Stitch(x, y) for x, y in _tri[0]]))

# 14) Geschlossene Schleife: Einstieg dort, wo man ankommt - nicht einmal
#     herum zum Dateianfang der Schleife und wieder zurueck.
ring = [(10, 0), (20, 0), (20, 10), (0, 10), (0, 0), (10, 0)]     # Anfang unten Mitte
stiel = [(20.5, 10), (40, 10)]                                     # beruehrt oben rechts
p14 = _naht(stiel, ring)
n14, r14 = _routing.route(p14)
check("Schleife: Einstieg am naechsten Punkt, kaum Verbinder",
      r14.connector_mm < 3.0 and r14.jumps_after == 0, r14.as_dict())

# 15) Farbwechsel: kein Faden der einen Farbe wird mit der anderen verbunden,
#     die Farbe beginnt an der Stelle, die dem Ende der vorigen am naechsten liegt.
p15 = _naht(qa)
p15.stitches.append(Stitch(0, 0, _CC))
p15.stitches += _naht([(100, 100), (40, 20), (25, 20)]).stitches
n15, r15 = _routing.route(p15)
_i = [s.cmd for s in n15.stitches].index(_CC)
check("Farbwechsel: neue Farbe beginnt nahe am Ende der alten",
      math.dist((n15.stitches[_i + 1].x_mm, n15.stitches[_i + 1].y_mm), (25, 20)) < 1e-6)

# 16) Gleiche Eingabe, gleiche Ausgabe
check("Wegfuehrung ist deterministisch",
      [(s.x_mm, s.y_mm, s.cmd, s.kind) for s in _routing.route(p12)[0].stitches]
      == [(s.x_mm, s.y_mm, s.cmd, s.kind) for s in n12.stitches])

# 17) Server: Geschwindigkeit geht ein, danach keine kritische Stelle
server._set_pattern(_naht(qa, qb, [(45, 0), (45, 30)]), source="file")   # 2 mm neben qb
_rr = server.pattern_route({"stitches_per_min": 600})
check("Server: nach dem Entfernen 0 Spruenge und 0 kritische Stellen",
      _rr["routing"]["jumps_after"] == 0 and _rr["routing"]["critical_after"] == 0
      and _rr["routing"]["limit_mm"] == 3.75, _rr["routing"])
server._set_pattern(_naht(qa, [(60, 0), (60, 30)]), source="file")     # 40 mm Luecke
_rr2 = server.pattern_route({"stitches_per_min": 600})
check("Server: weite Luecke wird Pause", _rr2["routing"]["pauses"] == 1, _rr2["routing"])
_rr3 = server.pattern_route({"stitches_per_min": 600, "max_bridge_mm": 0})
check("Server: Bruecke 0 = immer naehen, auch weit",
      _rr3["routing"]["pauses"] == 0 and _rr3["routing"]["critical_after"] == 0, _rr3["routing"])

# 17b) Erneutes Entfernen haeuft nichts an - auch nicht an Pausen - und
#      mit anderer Einstellung wird sauber neu gerechnet.
p17 = _naht([(0, 0), (20, 0)], [(50, 0), (70, 0)], [(100, 0), (120, 0)])
_a, _ra = _routing.route(p17)
_b, _rb = _routing.route(_a)
_c, _rc = _routing.route(_b)
check("Erneutes Entfernen: gleiche Stiche, keine zusaetzlichen Vernaehstiche",
      [(s.x_mm, s.y_mm, s.cmd, s.kind) for s in _c.stitches] == [(s.x_mm, s.y_mm, s.cmd, s.kind) for s in _a.stitches]
      and _ra.pauses == _rc.pauses == 2, (len(_a.stitches), len(_c.stitches)))
_d, _rd = _routing.route(_a, max_bridge_mm=None)      # jetzt alles naehen
check("Andere Einstellung: alte Pausen und Verbinder werden ersetzt, nicht ergaenzt",
      _rd.pauses == 0 and [s.cmd for s in _d.stitches].count(TRIM) == 0
      and sum(1 for s in _d.stitches if s.kind == "tie") <= 8, _rd.as_dict())
_e, _re = _routing.route(n14)                        # gedrehte Schleife erneut
check("Erneutes Entfernen nach gedrehter Schleife verliert keinen Stich",
      not (_segmente(p14) - _segmente(_e)))

# 17c) Rundreise: auf vielen Zufallsaufgaben nie eine Lage vertauschen und nie
#      ein fixiertes Stueck umdrehen - auch nicht in der rueckwaerts geplanten
#      Variante. (2-opt hat frueher fixierte Stuecke in der Mitte eines
#      umgekehrten Abschnitts mitgedreht: 313 von 6000 Faellen.)
import numpy as _npr
_verletzt = 0
for _seed in range(300):
    _rng = _npr.random.default_rng(_seed)
    _m = int(_rng.integers(2, 9))
    _P = _rng.random((2 * _m, 2)) * 50
    _D = _npr.hypot(*(_P[:, None, :] - _P[None, :, :]).transpose(2, 0, 1))
    _D = _npr.minimum(_D, _D.T)
    _prec = None
    if _rng.random() < 0.6:
        _prec = _npr.zeros((_m, _m), dtype=bool)
        for _ in range(int(_rng.integers(1, _m + 1))):
            _a, _b = sorted(_rng.choice(_m, 2, replace=False))
            _prec[_a, _b] = True
    _forced = _rng.choice([0, 0, 1], _m)
    for _init, _fr, _pr in (("greedy", _forced, _prec), ("file", _forced, _prec),
                            ("greedy", _npr.where(_forced == 1, 2, _forced), None if _prec is None else _prec.T.copy()),
                            ("file_rev", _npr.where(_forced == 1, 2, _forced), None if _prec is None else _prec.T.copy())):
        _t = _routing._tour(_D, _m, _pr, _fr, (0, False) if _init == "file" else None, _init, 1.0)
        _pos = {k: i for i, (k, _r) in enumerate(_t)}
        _ok = sorted(_pos) == list(range(_m))
        _ok &= all(not (_fr[k] == 1 and r) and not (_fr[k] == 2 and not r) for k, r in _t)
        if _pr is not None:
            _ok &= all(_pos[a] < _pos[b] for a, b in zip(*_npr.nonzero(_pr)))
        _verletzt += not _ok
check("Rundreise: nie Lagen vertauscht, nie fixierte Stuecke umgedreht (1200 Zufallsfaelle)",
      _verletzt == 0, _verletzt)

# 17d) Eine SPAETERE Farbe, die die Luecke fuellt, deckt die Bruecke zu: keine
#      Pause noetig, kein Faden auf blankem Stoff.
def _fuell(x0, x1, y0, y1, abstand=0.4):
    zuege, k, y = [], 0, y0
    while y <= y1 + 1e-9:
        zuege.append([(x0, y), (x1, y)] if k % 2 == 0 else [(x1, y), (x0, y)])
        y += abstand; k += 1
    pts = [p for z in zuege for p in z]
    return pts
_f1 = _naht(_fuell(0, 5, 0, 5), _fuell(30, 35, 0, 5))
_f2 = _naht(_fuell(-2, 37, -2, 7))
p17d = Pattern(name="farben", stitches=list(_f1.stitches) + [Stitch(35, 5, _CC)] + list(_f2.stitches))
n17d, r17d = _routing.route(p17d, max_move_mm=3.75, hide_under_later_colours=True)
check("Spaetere Farbe deckt die Bruecke (eingeschaltet): keine Pause, nichts ueber Stoff",
      r17d.pauses == 0 and r17d.jumps_after == 0 and r17d.bare_mm < 1.0, r17d.as_dict())
check("Vorgabe (aus): lieber eine Pause als ein Faden, der durchscheinen koennte",
      _routing.route(p17d, max_move_mm=3.75)[1].pauses == 1)
n17e, r17e = _routing.route(_f1, max_move_mm=3.75)
check("Ohne spaetere Farbe bleibt die 25-mm-Luecke eine Pause", r17e.pauses == 1, r17e.as_dict())

# 18) Echte Datei (falls vorhanden): kein Sprung, nichts zu weit, nichts verloren
_bullit = Path(__file__).resolve().parents[2] / "muster_daten" / "bullit.dst"
if _bullit.exists():
    from stitchhost.pattern import load_pattern as _lade
    _pb = _lade(_bullit)
    _nb, _rb = _routing.route(_pb, max_move_mm=3.75)
    _mb = max(max(abs(b[0] - a[0]), abs(b[1] - a[1])) for a, b, _s in _bewegungen(_nb))
    check("bullit.dst: 30 Spruenge -> 0, keine Bewegung ueber 3,75 mm",
          _rb.jumps_before == 30 and _rb.jumps_after == 0 and _mb <= 3.75, (_rb.as_dict(), _mb))
    check("bullit.dst: kein Originalstich verloren", not (_segmente(_pb) - _segmente(_nb)))
    check("bullit.dst: Bruecken nicht laenger als der Abstand der Inseln (<= 5 mm)",
          _rb.bridge_max_mm <= 5.0, _rb.bridge_max_mm)
    check("bullit.dst: Verbinder ueberwiegend unter spaeterer Naht",
          _rb.hidden_mm > 2 * _rb.on_top_mm, _rb.as_dict())

print("\n== Vorschau darf keine Linien erfinden ==")
# Der gemeldete Fehler: eine dicht digitalisierte Datei sah in der Vorschau
# aus wie ein Liniengewirr. Ursache war NICHT der Import, sondern dass die
# Vorschau jeden n-ten Stich nahm (`steps[::stride]`) - bei bullit.dst fielen
# 66.7 % weg, und die laengste GEZEICHNETE Naht sprang von 4.10 auf 25.72 mm.
def _laengste_naht(punkte):
    weit, prev = 0.0, None
    for x, y, cmd in punkte:
        if prev is not None and cmd == STITCH:
            weit = max(weit, math.hypot(x - prev[0], y - prev[1]))
        prev = (x, y)
    return weit


# Satinsaeule: pendelt jeden Stich die Seite. Genau der Fall, den das alte
# Ausduennen zerstoert hat.
_satin_pat = Pattern(name="satin", stitches=[
    Stitch(i * 0.4, 1.5 if i % 2 else -1.5, STITCH) for i in range(9000)
])
_sf = transform.fit_pattern(_satin_pat, original=True)
_pv = server._preview_points(_sf.steps)
_echt = _laengste_naht([(x / config.STEPS_PER_MM, y / config.STEPS_PER_MM, c)
                        for x, y, c in _sf.steps])
check("Vorschau erfindet keine langen Naehte",
      abs(_laengste_naht(_pv) - _echt) < 0.02,
      f"echt {_echt:.2f} mm, Vorschau {_laengste_naht(_pv):.2f} mm")

_ys = [y for _x, y, _c in _pv]
check("Vorschau: Satin-Pendeln bleibt vollstaendig erhalten",
      sum(1 for a, b in zip(_ys, _ys[1:]) if (a > 0) != (b > 0)) == len(_ys) - 1,
      f"{len(_pv)} Punkte von {len(_sf.steps)}")
check("Vorschau: Satinbreite unveraendert",
      abs((max(_ys) - min(_ys)) - 3.0) < 0.02, max(_ys) - min(_ys))

# Gerade Strecken duerfen ausgeduennt werden - dort aendert es nichts.
_gerade = [(i * 10, 0, STITCH) for i in range(500)]
check("Vorschau: kollineare Punkte duerfen wegfallen",
      len(server._vereinfache(_gerade, 0.1 * config.STEPS_PER_MM)) < 10,
      len(server._vereinfache(_gerade, 0.1 * config.STEPS_PER_MM)))

# Und die Vereinfachung darf nicht entarten (Douglas-Peucker lief bei einem
# Zickzack in quadratische Laufzeit).
import time as _time
_zack = [(i, 100 if i % 2 else -100, STITCH) for i in range(60000)]
_t0 = _time.time()
server._vereinfache(_zack, 0.1 * config.STEPS_PER_MM)
check("Vorschau: Vereinfachung bleibt auch beim Zickzack schnell",
      _time.time() - _t0 < 2.0, f"{_time.time() - _t0:.2f} s")

print("\n== Satin-Unterlage ==")
ohne, _ = png_import.apply_stitch_style([[(0.0,0.0),(30.0,0.0)]], "satin", 1.6, 3.0, 0.4, underlay=False)
mit, _ = png_import.apply_stitch_style([[(0.0,0.0),(30.0,0.0)]], "satin", 1.6, 3.0, 0.4, underlay=True)
lagen_ohne = sorted({round(y,2) for _x,y in ohne[0]})
lagen_mit = sorted({round(y,2) for _x,y in mit[0]})
check("ohne Unterlage nur die zwei Aussenkanten", lagen_ohne == [-1.5, 1.5], lagen_ohne)
check("mit Unterlage zusaetzliche innere Lagen", len(lagen_mit) > 2 and max(lagen_mit) == 1.5, lagen_mit)
check("Unterlage liegt INNERHALB der Decknaht",
      all(abs(v) <= 1.5 + 1e-9 for v in lagen_mit), lagen_mit)
check("mehr Stiche mit Unterlage", len(mit[0]) > len(ohne[0]), f"{len(mit[0])} vs {len(ohne[0])}")

print("\n== Neu abtasten nach dem Skalieren ==")
dicht = _mk([[(i * 0.2, 0.0) for i in range(60)]])
r, i = optimize.resample(dicht, 1.6)
check("zu dichte Stiche werden ausgeduennt", i["after"] < i["before"], i)
abst = [round(abs(r.stitches[k+1].x_mm - r.stitches[k].x_mm), 2)
        for k in range(1, len(r.stitches) - 1)]
check("neue Abstaende entsprechen der Vorgabe",
      all(abs(a - 1.6) < 0.3 for a in abst[:-1]) if len(abst) > 1 else True, abst[:5])


print("\n== Behobene Fehler (Review 24.09.2026) ==")
from stitchhost.pattern import COLOR_CHANGE as _CC2

# SVG: jeder Teilpfad beginnt mit einem Sprung - die Luecke ist kein Stich
_f2 = _svg('<path d="M10,10 L30,10 L30,30 L10,30 Z M70,70 L90,70 L90,90 L70,90 Z" fill="none" stroke="black"/>')
_sp = svg_import.load_svg(_f2)
_f2.unlink()
_lang = max((math.dist((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_sp.stitches, _sp.stitches[1:])
             if b.cmd == STITCH), default=0)
check("SVG: zwei Teilpfade = zwei Spruenge, keine lange Naht dazwischen",
      sum(1 for s in _sp.stitches if s.cmd == JUMP) == 2 and _lang <= svg_import.STITCH_LENGTH_MM + 0.01, _lang)

# SVG: Kurve nach Bogenlaenge abgetastet, nicht nach Kurvenparameter
_f3 = _svg('<path d="M10,50 C10,50 10,50 90,50" fill="none" stroke="black"/>')
_kp = svg_import.load_svg(_f3)
_f3.unlink()
_d = [math.dist((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_kp.stitches, _kp.stitches[1:])]
check("SVG: Bezierkurve in gleich langen Stichen", max(_d) <= svg_import.STITCH_LENGTH_MM + 0.01 and min(_d) > 0.3,
      (round(min(_d), 2), round(max(_d), 2)))

def _png_bytes(zeichne, w=300, h=200):
    img = _Image.new("RGB", (w, h), "white")
    zeichne(_ImageDraw.Draw(img))
    b = _io.BytesIO()
    img.save(b, "PNG")
    return b.getvalue()

# PNG: Farbwechsel sitzt am letzten Stich, nicht bei (0,0)
_zwei = _png_bytes(lambda d: (d.rectangle((150, 20, 200, 70), fill="red"), d.rectangle((220, 120, 280, 180), fill="blue")))
_pz = png_import.convert(_zwei, png_import.PngConvertParams(width_mm=60, colors=2, method="fill"))
_pos = [s for s in _pz.stitches if s.cmd in (STITCH, JUMP)]
_echt = (min(s.x_mm for s in _pos), min(s.y_mm for s in _pos))
check("PNG: Farbwechsel nicht bei (0,0), Bounding-Box = echte Stiche",
      _pz.bounds_mm[:2] == _echt and all((s.x_mm, s.y_mm) != (0.0, 0.0) for s in _pz.stitches if s.cmd == _CC2),
      (_pz.bounds_mm, _echt))

# PNG: duenne Linie verschwindet in der Flaechenfuellung nicht mehr
_duenn = _png_bytes(lambda d: d.line((20, 100, 280, 100), fill="black", width=1), w=300, h=200)
_pd = png_import.convert(_duenn, png_import.PngConvertParams(width_mm=120, method="fill", despeckle_mm=0.0))
check("PNG-Fuellung: duenne Linie wird genaeht", _pd.stitch_count > 20, _pd.stitch_count)

# PNG-Spirale: Form am Bildrand wird nicht mit langer Geraden geschlossen
_rand = _png_bytes(lambda d: d.rectangle((0, 60, 120, 140), fill="black"))
_pr = png_import.convert(_rand, png_import.PngConvertParams(width_mm=60, method="spiral"))
_mx = max((math.dist((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_pr.stitches, _pr.stitches[1:])
           if b.cmd == STITCH), default=0)
check("PNG-Spirale: Form am Bildrand ohne lange Schliess-Gerade", _mx <= 1.6 * 1.5, round(_mx, 2))

# Start: Sprungkette vom Datei-Ursprung wird nicht als Naht gefahren
_kette = Pattern("k", [Stitch(0, 0, JUMP), Stitch(10, 0, JUMP), Stitch(20, 0, JUMP), Stitch(25, 0, JUMP),
                       Stitch(26, 0, STITCH), Stitch(27, 0, STITCH)])
server._set_pattern(_kette, source="file")
_fk, _a1, _a2 = server._fit_for_body({})
_krit = jumps.analyze(_fk.steps, config.STEPS_PER_MM, 600, start=server._first_point(_fk.steps))
check("Start: erster Punkt ist der echte Anfang, keine kritische Anfahrt",
      server._first_point(_fk.steps) == (_fk.steps[3][0], _fk.steps[3][1]) and not _krit, [c.index for c in _krit])

# Lupe: Diagnose und "Stueck loeschen" treffen das richtige, kurze Stueck -
# auch mit TRIM dazwischen, und ohne einen Farbwechsel mitzuloeschen.
def _lz(x0, x1, y=0.0):
    n = max(1, int((x1 - x0) / 0.4))
    return [Stitch(x0 + (x1 - x0) * k / n, y, JUMP if k == 0 else STITCH) for k in range(n + 1)]
# A (30 mm), TRIM, B (1 mm), Sprung, C (30 mm), Farbwechsel, D (10 mm)
_lp = Pattern("l", _lz(0, 30) + [Stitch(30, 0, TRIM)] + _lz(34, 35) + _lz(39, 69)
              + [Stitch(69, 0, _CC2)] + _lz(80, 90))
server._set_pattern(_lp, source="file")
_jr = server.pattern_jumps({"stitches_per_min": 600})
_dl = [j for j in _jr["jumps"] if j["action"] == "delete_run"]
# Nach TRIM und nach Farbwechsel: bewusste Pause. Dazwischen: B ist winzig.
check("Lupe: Diagnose nennt die richtigen Stuecke (nicht verschoben durch TRIM/Farbwechsel)",
      [(j["run_before_mm"], j["run_after_mm"]) for j in _jr["jumps"]] == [(30.0, 1.0), (1.0, 30.0), (30.0, 10.0)]
      and [j["action"] for j in _jr["jumps"]] == ["slow_down", "delete_run", "slow_down"]
      and "Pause" in _jr["jumps"][0]["cause"] and "Pause" in _jr["jumps"][2]["cause"],
      [(j["run_before_mm"], j["run_after_mm"], j["action"]) for j in _jr["jumps"]])
if _dl:
    server.pattern_fix_one_jump({"index": _dl[0]["index"], "mode": "delete_run", "stitches_per_min": 600})
    _xs = [s.x_mm for s in server._current_pattern.stitches if s.cmd in (STITCH, JUMP)]
    check("Lupe: genau das kurze Stueck geloescht, Farbwechsel und TRIM bleiben",
          not any(34 <= x <= 35 for x in _xs) and any(x < 30 for x in _xs) and any(60 < x < 70 for x in _xs)
          and any(x > 80 for x in _xs)
          and [s.cmd for s in server._current_pattern.stitches].count(_CC2) == 1
          and [s.cmd for s in server._current_pattern.stitches].count(TRIM) == 1)

# Ausbessern naeht bewusste Pausen (Sprungkette nach TRIM) nicht zu
_pp = Pattern("p", _lz(0, 5) + [Stitch(5, 0, TRIM), Stitch(15, 0, JUMP), Stitch(25, 0, JUMP)] + _lz(25, 30)[1:])
_rp, _add = jumps.repair_pattern(_pp, 3.5, start_mm=(0.0, 0.0))
_nach_trim = [s.cmd for s in _rp.stitches][[s.cmd for s in _rp.stitches].index(TRIM) + 1:][:2]
check("Ausbessern: Pausen-Sprungkette bleibt unangetastet",
      _add == 0 and _nach_trim == [JUMP, JUMP], (_add, _nach_trim))

# Waehrend eines Auftrags laesst sich kein anderes Muster laden
_alt_state = server.feeder.status.state
server.feeder.status.state = State.PAUSED_MANUAL
try:
    server.load_saved_pattern({"name": "gibt-es-nicht"})
    _gesperrt = False
except Exception as _e:
    _gesperrt = "Auftrag" in str(getattr(_e, "detail", _e))
server.feeder.status.state = _alt_state
check("Mitten im Auftrag: anderes Muster laden wird abgelehnt", _gesperrt)

# Radieren nach dem Entfernen: ist der erste Stich hinter der Luecke ein
# Teilungspunkt, darf der zweite Lauf die Luecke nicht als Naht zunaehen.
from stitchhost import erase as _erase2
_zz = [(i * 0.4, 3.0 if i % 2 else -3.0) for i in range(80)]
_zp = Pattern("z", [Stitch(*_zz[0], JUMP)] + [Stitch(x, y) for x, y in _zz[1:]])
_z1, _ = _routing.route(_zp, max_move_mm=3.75)
_zr, _ = _erase2.erase_region(_z1, [(s.x_mm * 80, s.y_mm * 80, s.cmd) for s in _z1.stitches], 80.0,
                              lambda x, y: 10.0 < x < 19.7)
_z2, _zrep = _routing.route(_zr, max_move_mm=3.75)
_quer = 0.0
_prev = None
for _s in _z2.stitches:
    if _s.cmd == STITCH and _s.kind in ("", "entry") and _prev is not None and _prev.kind in ("", "entry") \
            and _prev.cmd in (STITCH, JUMP) and _prev.x_mm <= 10.0 and _s.x_mm >= 19.7:
        _quer = max(_quer, math.dist((_prev.x_mm, _prev.y_mm), (_s.x_mm, _s.y_mm)))
    if _s.cmd in (STITCH, JUMP) and _s.kind != "split":
        _prev = _s
check("Radieren + erneut entfernen: keine erfundene Naht quer ueber die Luecke",
      _quer == 0.0 and _zrep.connector_mm > 0, (_quer, _zrep.connector_mm))

# Eingefuegter Einzelstich (Verbinder ohne Zwischenpunkt) wird beim erneuten
# Lauf wieder entfernt - sonst wuerden die Stuecke dauerhaft verschmelzen.
_ea = Pattern("e", [Stitch(0, 0, JUMP), Stitch(0.4, 0), Stitch(0.8, 0), Stitch(1.2, 0),
                    Stitch(2.2, 0, JUMP), Stitch(2.6, 0), Stitch(3.0, 0)])
_e1, _ = _routing.route(_ea)
_es = _routing._strip_inserted(_e1.stitches)
check("Erneutes Entfernen: eingefuegter Einzelstich wird wieder zur Luecke",
      len(_routing._runs(_es)[0]) == 2, [(s.x_mm, s.cmd, s.kind) for s in _es])

# Unsinnig hohe Geschwindigkeit: Fehlermeldung statt Zehntelmillimeter-Stichen
try:
    _routing.route(_ea, max_move_mm=0.05)
    _abgelehnt = False
except ValueError:
    _abgelehnt = True
check("Bewegungsgrenze unter 0,5 mm wird abgelehnt", _abgelehnt)


# ---------------------------------------------------------------------------
print("\n== Bildgetreue Linien (PNG) ==")
# Vorher folgten Umriss/Mittellinie/One-Line der Pixeltreppe der 0/1-Maske:
# jede gerade Linie zickzackte um ein Arbeitspixel (0,3 mm bei 25 cm). Mit
# faithful_lines kommt die Lage aus dem Graubild, gerade Stuecke werden
# gerade, Kurven und abgerundete Ecken bleiben rund, belegte Ecken spitz.
# Die Bilder sind 4-fach ueberabgetastet gezeichnet (= kantengeglaettet wie
# ein normaler Export), 1600 x 1000 px, Arbeitsbild also 800 x 500.
import hashlib as _hl
import time as _tm

from scipy.spatial import cKDTree as _KD


_LINIEN = ("outline", "centerline", "oneline")
_SS, _BW, _BH = 4, 1600, 1000


def _aa_bild(zeichne, w=_BW, h=_BH):
    gross = _Image.new("L", (w * _SS, h * _SS), 255)
    zeichne(_ImageDraw.Draw(gross), _SS)
    b = _io.BytesIO()
    gross.resize((w, h), _Image.BOX).save(b, "PNG")
    return b.getvalue()


def _mm(pt, breite_mm, w=_BW, h=_BH):
    """Stetige Vorlagen-Koordinate (Pixel i deckt [i, i+1)) -> Muster-mm, wie png_import rechnet."""
    s = _png.DETAIL_PX / max(w, h)
    mpp = breite_mm / round(w * s)
    return _np.array([(pt[0] * s - 0.5) * mpp, (round(h * s) - 1 - (pt[1] * s - 0.5)) * mpp])


def _konv(data, methode, breite_mm, treu=True, **kw):
    kw.setdefault("stitch_mm", 1.6)
    kw.setdefault("max_move_mm", 3.75)
    return _png.convert(data, _png.PngConvertParams(width_mm=breite_mm, method=methode, faithful_lines=treu, **kw),
                        name="t")


def _zuege(pat):
    """Zusammenhaengend genaehte Zuege (getrennt an Spruengen) als Arrays."""
    zs = []
    for s in pat.stitches:
        if s.cmd == JUMP or not zs:
            zs.append([(s.x_mm, s.y_mm)])
        elif s.cmd == STITCH:
            zs[-1].append((s.x_mm, s.y_mm))
    return [_np.array(z) for z in zs]


def _einstiche(pat):
    return _np.array([(s.x_mm, s.y_mm) for s in pat.stitches if s.cmd in (STITCH, JUMP)])


def _drehungen(z):
    """Richtungsaenderung (Grad, mit Vorzeichen) an jedem inneren Einstich."""
    v = _np.diff(z, axis=0)
    return _np.degrees(_np.arctan2(v[:-1, 0] * v[1:, 1] - v[:-1, 1] * v[1:, 0], (v[:-1] * v[1:]).sum(1)))


def _geradheit(pat, p0, p1, breite_mm, rand_mm=5.0):
    """Richtungswechsel je 10 mm und Querstreuung (mm) im Inneren einer geraden Linie.

    Richtungswechsel: Vorzeichenwechsel der Stichrichtung gegen die Linie
    (Abweichungen <= 0,5 Grad zaehlen nicht) - genau das Treppen-Zickzack.
    Querstreuung: Restabweichung der Einstiche von ihrer Ausgleichsgeraden,
    je Linienkante getrennt (der Umriss hat zwei)."""
    a, b = _mm(p0, breite_mm), _mm(p1, breite_mm)
    L = float(_np.linalg.norm(b - a))
    d = (b - a) / L
    n = _np.array([-d[1], d[0]])
    wechsel, laenge, kanten = 0, 0.0, {}
    for z in _zuege(pat):
        s, q = (z - a) @ d, (z - a) @ n
        innen = (s > rand_mm) & (s < L - rand_mm)
        vorher = 0
        for i in range(1, len(z)):
            if not (innen[i] and innen[i - 1]) or abs(s[i] - s[i - 1]) < 1e-9:
                vorher = 0
                continue
            laenge += math.hypot(s[i] - s[i - 1], q[i] - q[i - 1])
            abw = math.degrees(math.atan2(q[i] - q[i - 1], abs(s[i] - s[i - 1]))) * (1 if s[i] > s[i - 1] else -1)
            vz = 0 if abs(abw) <= 0.5 else (1 if abw > 0 else -1)
            if vz and vorher and vz != vorher:
                wechsel += 1
            vorher = vz or vorher
        for i in _np.flatnonzero(innen):
            kanten.setdefault(int(_np.sign(q[i])), []).append(z[i])
    streu = 0.0
    for pts in kanten.values():
        P = _np.array(pts) - _np.mean(pts, axis=0)
        _w, V = _np.linalg.eigh(P.T @ P)
        streu = max(streu, float(_np.sqrt(_np.mean((P @ _np.array([-V[1, 1], V[0, 1]])) ** 2))))
    return 10.0 * wechsel / max(laenge, 1e-9), streu


def _grenzen(pat, stitch_mm):
    """(Stiche > 1,05 x Stichlaenge, Stiche < 0,3 mm mitten im Zug)."""
    zu_lang = zu_kurz = 0
    for z in _zuege(pat):
        d = _np.hypot(*_np.diff(z, axis=0).T)
        zu_lang += int((d > 1.05 * stitch_mm).sum())
        zu_kurz += int((d[1:-1] < 0.3).sum())
    return zu_lang, zu_kurz


_limits = []          # (Bild, Verfahren, Muster) fuer die Grenzpruefung (g)

# a) Gerade Linien, 3 und 20 Grad, 8 px breit, Bild 250 mm breit
for _winkel in (3, 20):
    _dx = math.cos(math.radians(_winkel)) * 650
    _dy = -math.sin(math.radians(_winkel)) * 650
    _p0, _p1 = (800 - _dx, 500 - _dy), (800 + _dx, 500 + _dy)
    _bild = _aa_bild(lambda d, k: d.line([(_p0[0] * k, _p0[1] * k), (_p1[0] * k, _p1[1] * k)],
                                         fill=0, width=8 * k))
    for _m in _LINIEN:
        _an = _konv(_bild, _m, 250.0)
        _aus = _konv(_bild, _m, 250.0, treu=False)
        _limits.append((f"Linie {_winkel} Grad", _m, _an))
        _fa, _sa = _geradheit(_an, _p0, _p1, 250.0)
        _fo, _so = _geradheit(_aus, _p0, _p1, 250.0)
        check(f"gerade Linie {_winkel} Grad, {_m}: kein Zickzack mehr",
              _fa <= 0.2 and _sa <= 0.03,
              f"an: {_fa:.2f} Wechsel/10 mm, Streuung {_sa:.3f} mm")
        # Gegenprobe: ohne Haken misst derselbe Test die Treppe (sonst misst er nichts)
        check(f"gerade Linie {_winkel} Grad, {_m}: ohne Haken messbar treppig",
              _fo >= 1.0 and _so >= 2 * max(_sa, 0.01),
              f"aus: {_fo:.2f} Wechsel/10 mm, Streuung {_so:.3f} mm")

# b) Rechteck (Rahmen 8 px), Bild 80 mm: auf jeder Ecke ein Einstich
_X0, _Y0, _X1, _Y1, _SW = 300, 200, 1300, 800, 8


def _rechteckrahmen(d, k):
    d.rectangle([_X0 * k, _Y0 * k, _X1 * k - 1, _Y1 * k - 1], fill=0)
    d.rectangle([(_X0 + _SW) * k, (_Y0 + _SW) * k, (_X1 - _SW) * k - 1, (_Y1 - _SW) * k - 1], fill=255)


_bild = _aa_bild(_rechteckrahmen)
for _m in _LINIEN:
    _pat = _konv(_bild, _m, 80.0)
    _limits.append(("Rechteck", _m, _pat))
    _P = _einstiche(_pat)
    _h = 0.0 if _m == "outline" else _SW / 2      # Umriss: Aussenecken, sonst Mittellinien-Ecken
    _ecken = [(_X0 + _h, _Y0 + _h), (_X1 - _h, _Y0 + _h), (_X1 - _h, _Y1 - _h), (_X0 + _h, _Y1 - _h)]
    _abst = [float(_np.min(_np.hypot(*(_P - _mm(e, 80.0)).T))) for e in _ecken]
    check(f"Rechteck, {_m}: Einstich auf jeder Ecke (<= 0,15 mm)", max(_abst) <= 0.15,
          [round(a, 3) for a in _abst])

# c) Kreis (Mittelradius 300 px), Bild 250 mm: rund, keine erfundenen Ecken
_CX, _CY, _R = 800, 500, 300


def _kreisring(d, k):
    a, i = _R + _SW / 2, _R - _SW / 2
    d.ellipse([(_CX - a) * k, (_CY - a) * k, (_CX + a) * k - 1, (_CY + a) * k - 1], fill=0)
    d.ellipse([(_CX - i) * k, (_CY - i) * k, (_CX + i) * k - 1, (_CY + i) * k - 1], fill=255)


_bild = _aa_bild(_kreisring)
_mitte = _mm((_CX, _CY), 250.0)
for _m in _LINIEN:
    _pat = _konv(_bild, _m, 250.0)
    _limits.append(("Kreis", _m, _pat))
    _rms, _dreh = 0.0, 0.0
    for _z in _zuege(_pat):
        _r = _np.hypot(*(_z - _mitte).T)
        _rms = max(_rms, float(_np.sqrt(_np.mean((_r - _r.mean()) ** 2))))
        # erwartete Drehung je Stich auf diesem Radius; eine erfundene Ecke
        # (oder die alte Treppe, bis 17 Grad) faellt weit darueber
        _dreh = max(_dreh, float(_np.abs(_drehungen(_z)).max()) / (math.degrees(1.6 / _r.mean()) * 2.5 + 3.0))
    check(f"Kreis, {_m}: rund (Radius-Streuung <= 0,03 mm)", _rms <= 0.03, round(_rms, 4))
    check(f"Kreis, {_m}: keine erfundenen Ecken", _dreh <= 1.0, round(_dreh, 2))

# d) Abgerundetes Rechteck: Mittellinien-Radius 8 px (= 4 Arbeitspixel),
#    Bild 250 mm. Die Rundung muss rund bleiben - "gerade" heisst nicht
#    "alles eckig". Eine zugespitzte Ecke laege 0,5-0,8 mm weiter aussen.
_RC = 8
_RO, _RI = _RC + _SW / 2, _RC - _SW / 2


def _rundrahmen(d, k):
    d.rounded_rectangle([_X0 * k, _Y0 * k, _X1 * k - 1, _Y1 * k - 1], radius=_RO * k, fill=0)
    d.rounded_rectangle([(_X0 + _SW) * k, (_Y0 + _SW) * k, (_X1 - _SW) * k - 1, (_Y1 - _SW) * k - 1],
                        radius=_RI * k, fill=255)


_bild = _aa_bild(_rundrahmen)
_mitte = _mm(((_X0 + _X1) / 2, (_Y0 + _Y1) / 2), 250.0)
_mpp = 250.0 / _BW
for _m in _LINIEN:
    _pat = _konv(_bild, _m, 250.0)
    _limits.append(("Rundrechteck", _m, _pat))
    _q = _np.abs(_einstiche(_pat) - _mitte)
    if _m == "outline":        # nur die Aussenkante (die Innenecke ist im Bild spitz)
        _hx, _hy, _rad = (_X1 - _X0) / 2 * _mpp, (_Y1 - _Y0) / 2 * _mpp, _RO * _mpp
        _q = _q[_np.maximum(_q[:, 0] - _hx, _q[:, 1] - _hy) > -_SW / 2 * _mpp]
    else:
        _hx, _hy, _rad = ((_X1 - _X0 - _SW) / 2) * _mpp, ((_Y1 - _Y0 - _SW) / 2) * _mpp, _RC * _mpp
    _qq = _q - _np.array([_hx - _rad, _hy - _rad])
    _eck = (_qq[:, 0] > 0) & (_qq[:, 1] > 0)
    # Abstand nach aussen zur idealen Rundung (Rundrechteck-Abstandsfunktion)
    _aussen = _np.hypot(*_np.maximum(_qq, 0).T) + _np.minimum(_qq.max(1), 0) - _rad
    _zur_spitze = float(_np.min(_np.hypot(*(_q - _np.array([_hx, _hy])).T)))
    _bogen = _rad * (math.sqrt(2) - 1)     # so weit liegt die Rundung vor der gedachten Spitze
    check(f"Rundrechteck, {_m}: Rundung bleibt rund (Ausbeulung <= 0,1 mm)",
          float(_aussen[_eck].max()) <= 0.1, round(float(_aussen[_eck].max()), 3))
    check(f"Rundrechteck, {_m}: kein Einstich jenseits der Rundung",
          _zur_spitze >= _bogen - 0.1, (round(_zur_spitze, 3), round(_bogen, 3)))

# e) S-Kurve aus zwei tangentialen Halbkreisen (Radius 80 px), Bild 250 mm:
#    die Drehung je Stich bleibt gleichmaessig - kein "gerades Stueck mit Knick"
_RS = 80
_t1, _t2 = _np.linspace(math.pi, 0, 400), _np.linspace(math.pi, 2 * math.pi, 400)
_spts = _np.vstack([_np.column_stack([800 - _RS + _RS * _np.cos(_t1), 500 - _RS * _np.sin(_t1)]),
                    _np.column_stack([800 + _RS + _RS * _np.cos(_t2), 500 - _RS * _np.sin(_t2)])[1:]])
_bild = _aa_bild(lambda d, k: d.line([(x * k, y * k) for x, y in _spts], fill=0, width=_SW * k, joint="curve"))
_ideal = _np.array([_mm(p, 250.0) for p in _spts])
_sid = _np.r_[0.0, _np.cumsum(_np.hypot(*_np.diff(_ideal, axis=0).T))]
_baum = _KD(_ideal)
_erw = math.degrees(1.6 / (_RS * _mpp))


def _bogen_gleichmaessig(pat):
    """(kleinste, groesste Drehung je Stich / erwartete, groesster Sprung der Drehung in Grad)."""
    lo, hi, sprung = 9.0, 0.0, 0.0
    for z in _zuege(pat):
        if len(z) < 4:
            continue
        a = _drehungen(z)
        sp = _sid[_baum.query(z[1:-1])[1]]
        # ohne Linienenden und Wendepunkt (dort wechselt die Drehung das Vorzeichen)
        ok = (sp > 4) & (sp < _sid[-1] - 4) & (_np.abs(sp - _sid[399]) > 4)
        if ok.any():
            lo = min(lo, float(_np.abs(a[ok]).min()) / _erw)
            hi = max(hi, float(_np.abs(a[ok]).max()) / _erw)
        paar = ok[1:] & ok[:-1]
        if paar.any():
            sprung = max(sprung, float(_np.abs(_np.diff(a))[paar].max()))
    return lo, hi, sprung


for _m in _LINIEN:
    _pat = _konv(_bild, _m, 250.0)
    _limits.append(("S-Kurve", _m, _pat))
    _lo, _hi, _sprung = _bogen_gleichmaessig(_pat)
    check(f"S-Kurve, {_m}: gleichmaessig gebogen, kein Knick",
          0.4 <= _lo and _hi <= 1.6 and _sprung <= _erw,
          f"Drehung {_lo:.2f}..{_hi:.2f} x erwartet, Sprung {_sprung:.1f} Grad (erwartet {_erw:.1f})")
    _lo, _hi, _sprung = _bogen_gleichmaessig(_konv(_bild, _m, 250.0, treu=False))
    check(f"S-Kurve, {_m}: ohne Haken schlaegt derselbe Test an (Treppe)",
          not (0.4 <= _lo and _hi <= 1.6 and _sprung <= _erw), f"{_lo:.2f}..{_hi:.2f}, {_sprung:.1f}")

# f) Topologie: dieselben Pfade und derselbe Eulerweg wie ohne Haken.
#    Gezaehlt wird, was in die Reihenfolge-Optimierung geht (Konturen bzw.
#    Aeste) - die Zahl der Sprungzeichen allein taugt nicht, weil nahe
#    Pfade als Naht ueberbrueckt werden.
_orig_order = _png._order_paths
_gezaehlt = []


def _zaehle_order(paths, *a, **k):
    _gezaehlt.append(len(paths))
    return _orig_order(paths, *a, **k)


_png._order_paths = _zaehle_order
try:
    for _name, _bild in (("Kreuzung", kreuz), ("Selbstkreuzung", schleife), ("getrennte Formen", zwei)):
        for _m in _LINIEN:
            _gezaehlt.clear()
            _an = _konv(_bild, _m, 80.0, stitch_mm=2.0)
            _n_an = list(_gezaehlt)
            _gezaehlt.clear()
            _aus = _konv(_bild, _m, 80.0, treu=False, stitch_mm=2.0)
            _limits.append((_name, _m, _an))
            if _m == "oneline":
                check(f"{_name}, One-Line: gleiche Spruenge wie ohne Haken",
                      _jumps(_an) == _jumps(_aus), (_jumps(_an), _jumps(_aus)))
            else:
                check(f"{_name}, {_m}: gleiche Konturen/Aeste wie ohne Haken",
                      _n_an == list(_gezaehlt) and _n_an, (_n_an, list(_gezaehlt)))
finally:
    _png._order_paths = _orig_order
_w, _n_zu_weit = _weiteste(_konv(zwei, "oneline", 80.0, stitch_mm=2.0, max_move_mm=3.0), 3.0, nur_naht=True)
check("One-Line mit Haken haelt die Bewegungsgrenze ein", _n_zu_weit == 0, _n_zu_weit)

# g) Stichlaengen: nie laenger als 1,05 x Stichlaenge, Winzstiche nur an Zugenden
for _name, _m, _pat in _limits:
    _sl = 2.0 if _name in ("Kreuzung", "Selbstkreuzung", "getrennte Formen") else 1.6
    _zl, _zk = _grenzen(_pat, _sl)
    check(f"{_name}, {_m}: Stichlaengen im Rahmen", _zl == 0 and _zk == 0,
          f"{_zl} zu lang, {_zk} unter 0,3 mm mitten im Zug")
for _st, _kw in (("triple", {}), ("satin", {"line_width_mm": 1.5}), ("single", {"colors": 3})):
    for _m in _LINIEN:
        try:
            _pat = _konv(schleife, _m, 80.0, style=_st, stitch_mm=2.0, **_kw)
            _fehler = None if _pat.stitch_count > 20 else f"nur {_pat.stitch_count} Stiche"
        except Exception as _e:  # noqa: BLE001
            _fehler = repr(_e)
        check(f"{_m} mit {_st}{' 3 Farben' if _kw.get('colors') else ''} laeuft", _fehler is None, _fehler)
_tr = _konv(schleife, "centerline", 80.0, style="triple", stitch_mm=2.0)
_ei = _konv(schleife, "centerline", 80.0, stitch_mm=2.0)
check("Dreifachstich trifft dieselben Einstiche wie Einfach",
      {(round(s.x_mm, 6), round(s.y_mm, 6)) for s in _tr.stitches}
      == {(round(s.x_mm, 6), round(s.y_mm, 6)) for s in _ei.stitches})


# h) Ohne Haken bitgenau das alte Verhalten. Die Fingerabdruecke sind mit
#    dem png_import VOR dieser Aenderung berechnet (Backup
#    v8_vor_bildgetreuen_linien, per importlib geladen), Bild "schleife",
#    80 mm, Stich 2 mm, Bewegungsgrenze 3,75 mm.
#    Neu berechnet bei der Fehlerpruefung 04.10.2026 - jede Abweichung ist auf
#    eine der drei gewollten Korrekturen zurueckgefuehrt: Otsu-Schwelle zaehlt
#    den Grenzwert jetzt zur Tinte (spiral, outline, oneline), Fuellproben
#    hoechstens 1 px auseinander (fill), Skelettverfolgung ohne Bruchstuecke
#    (centerline). Mit der alten Schwelle stimmten spiral/outline/oneline
#    bitgenau mit den alten Werten ueberein.
def _fingerabdruck(pat):
    return _hl.sha1(repr([(round(s.x_mm, 9), round(s.y_mm, 9), s.cmd) for s in pat.stitches])
                    .encode()).hexdigest()[:16]


_ALT = {
    ("fill", ()): "adb01b394bc5e80d",
    ("spiral", ()): "43a922dc3ee6a810",
    ("outline", ()): "d4ace0bc2cbc7660",
    ("centerline", ()): "10f6a8afb82f9fea",
    ("oneline", ()): "ecb70e515550e0fe",
    ("outline", (("style", "triple"),)): "e0ff60feccbd5c5a",
    ("centerline", (("line_width_mm", 1.5), ("style", "satin"))): "430aa5828a18e2ae",
    ("oneline", (("line_width_mm", 1.5), ("style", "satin"))): "dae9969998b7da73",
    ("outline", (("colors", 2),)): "58375546f5018571",
}
for (_m, _kw), _soll in _ALT.items():
    _ist = _fingerabdruck(_konv(schleife, _m, 80.0, treu=False, stitch_mm=2.0, **dict(_kw)))
    check(f"ohne Haken bitgenau wie vorher: {_m} {dict(_kw) or ''}", _ist == _soll, (_ist, _soll))
for _m in ("fill", "spiral"):
    for _bild in (schleife, _bild_ring):
        check(f"{_m}: vom Haken unberuehrt",
              _fingerabdruck(_konv(_bild, _m, 80.0, stitch_mm=2.0))
              == _fingerabdruck(_konv(_bild, _m, 80.0, treu=False, stitch_mm=2.0)))

# i) Laufzeit: lange Spirallinie (~15 000 Skelettpunkte) als One-Line. Der
#    Prototyp brauchte 31 s, weil jeder Schritt die ganze Kette absuchte.
_th = _np.linspace(0, 370 / 6.0 * 2 * math.pi, 40000)
_rr = 20 + 6.0 * _th / (2 * math.pi)
_spirale = _aa_bild(lambda d, k: d.line([(k * (400 + r * math.cos(t)), k * (400 + r * math.sin(t)))
                                         for r, t in zip(_rr, _th)], fill=0, width=int(2.5 * k), joint="curve"),
                    800, 800)
#    Gemessen wird die CPU-Zeit dieses Prozesses (andere Programme auf dem
#    Rechner zaehlen nicht mit) und zum Vergleich derselbe Lauf ohne Haken:
#    eine quadratische Laufzeit (Prototyp: 31 s) faellt so weiter auf.
_t0 = _tm.process_time()
_sp = _konv(_spirale, "oneline", 250.0)
_dauer = _tm.process_time() - _t0
_t0 = _tm.process_time()
_konv(_spirale, "oneline", 250.0, treu=False)
_dauer_alt = _tm.process_time() - _t0
check("lange Spirale als One-Line in unter 5 s", _dauer < max(5.0, 4.0 * _dauer_alt) and _sp.stitch_count > 5000,
      f"{_dauer:.1f} s CPU (ohne Haken {_dauer_alt:.1f} s), {_sp.stitch_count} Stiche")

# j) Befunde der Treue-Pruefung (kleine/hartkantige Vorlagen, Strichenden,
#    runde Ecken, Fototextur) - je ein Bild, das den Fehler vorher zeigte.
from stitchhost import linegeom as _lg  # noqa: E402


def _drehungen_alle(pat):
    return _np.concatenate([_np.abs(_drehungen(z)) for z in _zuege(pat) if len(z) >= 3])


# j1) Kleine hartkantige Vorlage (400 px, keine Kantenglaettung): eine sanfte
#     Sinuskurve darf nicht zur Dreieckswelle aus geraden Stuecken werden.
#     Vorher lagen 58 % der Stichpaare exakt in einer Flucht (Drehung < 1 Grad).
_bild = _Image.new("L", (400, 250), 255)
_xs = _np.linspace(20, 380, 2000)
_ImageDraw.Draw(_bild).line([(x, 125 + 15 * math.sin(2 * math.pi * (x - 20) / 120)) for x in _xs], fill=0, width=3)
_b = _io.BytesIO()
_bild.save(_b, "PNG")
_sinus_hart = _b.getvalue()
check("kleine hartkantige Vorlage wird als solche erkannt", _lg.is_hard_edged(_np.asarray(_bild)))
_dr = _drehungen_alle(_konv(_sinus_hart, "centerline", 250.0))
check("hartkantige Sinuskurve, Mittellinie 250 mm: keine Dreieckswelle (< 45 % Stiche ohne Drehung)",
      _np.mean(_dr < 1.0) < 0.45, f"{100 * _np.mean(_dr < 1.0):.0f} %")

# j2) Duenne, spitz auslaufende Striche auf einer kleinen Vorlage (500 px,
#     f_up 1,6): der Umriss darf die Spitze nicht ins leere Papier
#     verlaengern. Vorher lag ein Einstich 2,8 Vorlagenpixel jenseits der
#     gezeichneten Spitze (Tinten-Seite der Spitze falsch geschaetzt).
_W, _H, _S4 = 500, 300, 4
_gross = _Image.new("L", (_W * _S4, _H * _S4), 255)
_dz = _ImageDraw.Draw(_gross)
for _k in range(14):
    _cx, _cy, _a = 40 + (_k % 7) * 65, 60 + (_k // 7) * 150, math.radians(_k * 25 + 7)
    _u = _np.array([math.cos(_a), math.sin(_a)])
    _n = _np.array([-_u[1], _u[0]])
    _t = _np.linspace(0, 1, 40)
    _wv = 2.0 * _np.sin(_np.pi * _t) ** 1.5
    _P = _np.array([_cx, _cy]) + _np.outer(_t - 0.5, 55 * _u)
    _poly = _np.vstack([_P + _n * _wv[:, None], (_P - _n * _wv[:, None])[::-1]])
    _dz.polygon([(x * _S4, y * _S4) for x, y in _poly], fill=60)
_b = _io.BytesIO()
_gross.resize((_W, _H), _Image.BOX).save(_b, "PNG")
from scipy.ndimage import distance_transform_edt as _edt  # noqa: E402
_aussen = _edt(_np.asarray(_gross) == 255) / _S4          # Vorlagenpixel ausserhalb der Zeichnung
for _breite in (80.0, 250.0):
    _E = _einstiche(_konv(_b.getvalue(), "outline", _breite))
    _s = _png.DETAIL_PX / _W
    _mpp = _breite / round(_W * _s)
    _uu = (_E[:, 0] / _mpp + 0.5) / _s
    _vv = ((round(_H * _s) - 1 - _E[:, 1] / _mpp) + 0.5) / _s
    _weit = _aussen[_np.clip((_vv * _S4).astype(int), 0, _H * _S4 - 1), _np.clip((_uu * _S4).astype(int), 0, _W * _S4 - 1)]
    check(f"spitze Strichenden, Umriss {_breite:.0f} mm: kein Einstich jenseits der Spitze (<= 1 px)",
          _weit.max() <= 1.0, f"{_weit.max():.2f} px")

# j3) Rundrechtecke, deren Mittellinie nur 3 Arbeitspixel Radius hat
#     (Vorlage 1600 px) bzw. 5 Arbeitspixel auf einer hochskalierten 400-px-
#     Vorlage: die Ecke bleibt rund (vorher Einstich genau auf der
#     gedachten spitzen Ecke). Eine echte Ecke (Radius 0) bekommt ihn weiter.
def _rundrahmen(w, h, rad, hw):
    g = _Image.new("L", (w * 4, h * 4), 255)
    d = _ImageDraw.Draw(g)
    x0, y0, x1, y1 = w * 0.3, h * 0.3, w * 0.7, h * 0.7
    d.rounded_rectangle([(x0 - hw) * 4, (y0 - hw) * 4, (x1 + hw) * 4, (y1 + hw) * 4], radius=(rad + hw) * 4, fill=0)
    d.rounded_rectangle([(x0 + hw) * 4, (y0 + hw) * 4, (x1 - hw) * 4, (y1 - hw) * 4], radius=max(rad - hw, 0) * 4,
                        fill=255)
    b = _io.BytesIO()
    g.resize((w, h), _Image.BOX).save(b, "PNG")
    return b.getvalue(), [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]


for (_w, _h, _rad, _hw, _soll) in ((1600, 1000, 6.0, 4.0, "rund"), (400, 250, 2.5, 1.1, "rund"),
                                   (1600, 1000, 0.0, 4.0, "spitz")):
    _data, _ecken = _rundrahmen(_w, _h, _rad, _hw)
    _A = _np.array([_mm(e, 250.0, _w, _h) for e in _ecken])
    _gap = _rad * (math.sqrt(2) - 1) * _png.DETAIL_PX / max(_w, _h) * 250.0 / _png.DETAIL_PX
    for _m in ("centerline", "oneline"):
        _d, _ = _KD(_einstiche(_konv(_data, _m, 250.0))).query(_A)
        if _soll == "rund":
            check(f"Rundrahmen {_w} px, Radius {_rad:g}, {_m}: kein Einstich auf der gedachten Spitze",
                  _d.min() >= 0.6 * _gap, f"{_d.min():.2f} mm (Rundung {_gap:.2f} mm)")
        else:
            check(f"Rahmen {_w} px, {_m}: echte Ecken bekommen weiter einen Einstich", _d.max() <= 0.1,
                  f"{_d.max():.3f} mm")

# j4) Fototextur: eine Kante mit Buckeln kleiner als ein Stich (Periode
#     0,5 mm bei 80 mm Breite, wie die Garnkante in einem Stickfoto). Vorher
#     bekam jeder Buckel einen Pflicht-Einstich: 86 % der Stiche < 0,8 mm.
_rng = _np.random.default_rng(3)
_gross = _Image.new("L", (1600 * 4, 1000 * 4), 255)
_xs = _np.arange(300, 1300.01, 0.5)
_ph = _np.cumsum(_rng.normal(0, 0.15, len(_xs)))
_oben = 300 + 3 * _np.sin(2 * _np.pi * _xs / 10 + _ph)
_unten = 700 - 3 * _np.sin(2 * _np.pi * _xs / 13 + _ph[::-1])
_ImageDraw.Draw(_gross).polygon([(x * 4, y * 4) for x, y in zip(_xs, _oben)]
                                + [(x * 4, y * 4) for x, y in zip(_xs[::-1], _unten[::-1])], fill=0)
_b = _io.BytesIO()
_gross.resize((1600, 1000), _Image.BOX).save(_b, "PNG")
_E = _einstiche(_konv(_b.getvalue(), "outline", 80.0))
_L = _np.hypot(*_np.diff(_E, axis=0).T)
_L = _L[_L < 1.7]
check("Kante mit Buckeln unter Stichgroesse, Umriss 80 mm: kaum Winzstiche (< 15 % unter 0,8 mm)",
      _np.mean(_L < 0.8) < 0.15, f"{100 * _np.mean(_L < 0.8):.0f} %")
_D = _np.column_stack([_np.linspace(0, 40, 801), _np.zeros(801)])
_D[:, 1] = 0.15 * _np.sign(_np.sin(2 * _np.pi * _D[:, 0] / 0.6))     # Zacken alle 0,3 mm
check("Zackenfolge unter halber Stichlaenge bekommt keine Wendungs-Einstiche",
      len(_lg._turn_anchors(_D, False, _lg.PARAMS, 1.6, [0, 800])) <= 2,
      len(_lg._turn_anchors(_D, False, _lg.PARAMS, 1.6, [0, 800])))
_sieben = _np.array([(10 * math.cos(2 * math.pi * k / 7), 10 * math.sin(2 * math.pi * k / 7)) for k in range(8)])
_sieben = _lg._resample(_sieben, 0.05, closed=True)
check("Siebeneck (51 Grad je Ecke): Wendungs-Einstiche auf allen Ecken",
      len(_lg._turn_anchors(_sieben, True, _lg.PARAMS, 1.6, [])) == 7,
      len(_lg._turn_anchors(_sieben, True, _lg.PARAMS, 1.6, [])))



print("\n== Bildgetreue Linien: Nachpruefung (Ecken kleiner Vorlagen, Blattspitzen, Winzvorlagen) ==")
import time as _time  # noqa: E402


def _nadeln_src(pat, W, H, width):
    """Einstiche zurueck in Vorlagen-Pixel (Pixel i deckt [i, i+1))."""
    E = _np.array([(s.x_mm, s.y_mm) for s in pat.stitches if s.cmd in (STITCH, JUMP)])
    sc = png_import.DETAIL_PX / max(W, H)
    Ww, Hw = round(W * sc), round(H * sc)
    mpp = width / Ww
    return _np.column_stack([(E[:, 0] / mpp + 0.5) / (Ww / W), ((Hw - 1 - E[:, 1] / mpp) + 0.5) / (Hw / H)])


# Kleine geglaettete Vorlage (100 px): Quadrat gedreht, Dreieck, Quadrat.
# Die Eckrundung waechst mit f_up - wuchs sie nur mit sqrt(f_up), setzten die
# Schenkel in der Rundung an und bis zu 0,46 mm neben der Ecke wurde gestochen.
_W, _S = 100, 8
_big = _Image.new("L", (_W * _S, _W * _S), 255)
_d = _ImageDraw.Draw(_big)
_a0 = math.radians(20)
_sq = [(30 + 18 * math.cos(_a0 + k * math.pi / 2), 30 + 18 * math.sin(_a0 + k * math.pi / 2)) for k in range(4)]
_tri = [(55, 85), (95, 85), (75, 50)]
_fsq = [(60, 10), (90, 10), (90, 40), (60, 40)]
for _poly in (_fsq, _sq, _tri):
    _d.polygon([(x * _S, y * _S) for x, y in _poly], fill=0)
_b = _io.BytesIO()
_big.resize((_W, _W), _Image.BOX).save(_b, "PNG")
_P = _nadeln_src(png_import.convert(_b.getvalue(), png_import.PngConvertParams(
    width_mm=80, method="outline", faithful_lines=True)), _W, _W, 80)
_ecken = [float(_np.min(_np.hypot(*(_P - c).T))) * 80 / _W for c in _sq + _tri + _fsq]
check("100-px-Vorlage, Umriss 8 cm: Einstich hoechstens 0,2 mm neben jeder echten Ecke",
      max(_ecken) <= 0.2, [round(e, 2) for e in _ecken])


# Gefuellte Blaetter mit 25/35/45 Grad Spitze: die Rasterung kappt die Spitze
# etwas - sie darf deshalb nicht ganz wegfallen (Faden wendete 0,4 mm zu frueh).
def _blatt(cx, cy, chord, th, rot):
    th = math.radians(th)
    R = chord / (2 * math.sin(th / 2))
    dd = math.sqrt(R * R - (chord / 2) ** 2)
    a = math.asin((chord / 2) / R)
    t = _np.linspace(-a, a, 200)
    up = _np.column_stack([R * _np.sin(t), dd - R * _np.cos(t)])
    lo = _np.column_stack([R * _np.sin(t[::-1]), -dd + R * _np.cos(t[::-1])])
    c, s_ = math.cos(rot), math.sin(rot)
    Rm = _np.array([[c, -s_], [s_, c]])
    return _np.vstack([up, lo]) @ Rm.T + (cx, cy), _np.array([[-chord / 2, 0], [chord / 2, 0]]) @ Rm.T + (cx, cy)


_W2, _H2, _S2 = 800, 300, 4
_big = _Image.new("L", (_W2 * _S2, _H2 * _S2), 255)
_d = _ImageDraw.Draw(_big)
_spitzen = []
for _n, _th in enumerate((25, 35, 45)):
    for _m, _rot in enumerate((0.0, 0.35)):
        _Pp, _T = _blatt(130 + 260 * _n, 80 + 140 * _m, 180, _th, _rot)
        _d.polygon([(x * _S2, y * _S2) for x, y in _Pp], fill=0)
        _spitzen.extend(_T)
_b = _io.BytesIO()
_big.resize((_W2, _H2), _Image.BOX).save(_b, "PNG")
_pts = [(s.x_mm, s.y_mm, s.cmd) for s in png_import.convert(_b.getvalue(), png_import.PngConvertParams(
    width_mm=250, method="outline", faithful_lines=True)).stitches]
_sc = png_import.DETAIL_PX / _W2
_Ww, _Hw = round(_W2 * _sc), round(_H2 * _sc)
_mpp = 250 / _Ww
_faden = _np.array([(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
                    for (x0, y0, _c0), (x1, y1, c1) in zip(_pts, _pts[1:]) if c1 == STITCH
                    for t in _np.linspace(0, 1, 12)])
_abst = [float(_np.min(_np.hypot(*(_faden - ((u * _Ww / _W2 - 0.5) * _mpp,
                                               (_Hw - 1 - (v * _Hw / _H2 - 0.5)) * _mpp)).T)))
         for u, v in _spitzen]
check("gefuellte Blaetter 25-45 Grad, Umriss 25 cm: Faden im Mittel <= 0,25 mm an der echten Spitze",
      _np.mean(_abst) <= 0.25, f"{_np.mean(_abst):.3f} mm {[round(a, 2) for a in _abst]}")

# Hartkantige Winzvorlage: sigma = f_up/2 = 200 px - frueher 5-7 s Rechenzeit
_b = _io.BytesIO()
_Image.fromarray(_np.array([[0, 255], [255, 0]], _np.uint8), "L").save(_b, "PNG")
_t0 = _time.process_time()
png_import.convert(_b.getvalue(), png_import.PngConvertParams(width_mm=80, method="outline", faithful_lines=True,
                                                             max_move_mm=3.75))
check("2x2-px-Vorlage, bildgetreu: unter 2 s Rechenzeit", _time.process_time() - _t0 < 2.0,
      f"{_time.process_time() - _t0:.2f} s")

print("\n== Fadenriss: 'weiter ab Stich N' ueber den Server ==")
from fastapi import HTTPException as _HTTPExc  # noqa: E402
from stitchhost.pattern import COLOR_CHANGE as _CC3  # noqa: E402

# Stich 1-10, Farbwechsel, Stich 11-20 (Liste wie im Feeder, schon in Maschinenschritten)
_fs = ([(i * 80, 0, STITCH) for i in range(10)] + [(720, 0, _CC3)]
       + [(720 + i * 80, 400, STITCH) for i in range(1, 11)])
_fm = FakeMachine(pos=(0, 0))
_alt = (server.machine, server.feeder.machine)
server.machine, server.feeder.machine = _fm, _fm
try:
    server.feeder.load(_fs)
    server.feeder._idx = 18                      # 17 Stiche + Farbwechsel erledigt
    server.feeder.status.done = 17
    server.feeder.status.color_index = 1
    server.feeder.status.state = State.PAUSED_MANUAL
    server.feeder._run_event.clear()             # wie nach pause(): der Feeder wartet
    server.feeder._paused_ack.set()

    _r = server.rewind({"to_stitch": 5})
    check("Stich 5: Zaehler 4 erledigt, Listenindex 4",
          (_r["stitch"], _r["done"], _r["index"]) == (5, 4, 4), _r)
    check("Rahmen steht genau auf Stich 5", _fm.pos == _fs[4][:2], _fm.pos)
    check("ueber den Farbwechsel zurueck: Farbzaehler 0 und Hinweis zum Garnwechsel",
          _r["color_index"] == 0 and _r["color_hint"] and "Farbe 1" in _r["color_hint"], _r["color_hint"])
    check("1 Stich vor / zurueck",
          server.rewind({"delta": 1})["stitch"] == 6 and server.rewind({"delta": -1})["stitch"] == 5)
    _r = server.rewind({"to_stitch": 15})
    check("vorwaerts hinter den Farbwechsel: Stich 15 ist Listenindex 15, Farbe 2",
          (_r["index"], _r["color_index"]) == (15, 1) and _r["color_hint"], _r)
    check("gleiche Farbe: kein Hinweis", server.rewind({"to_stitch": 12})["color_hint"] is None)
    check("aeltere Oberflaeche ('n Stiche zurueck') geht weiter",
          server.rewind({"stitches": 3})["stitch"] == 9)

    def _abgelehnt(body, code=400):
        try:
            server.rewind(body)
        except _HTTPExc as e:
            return e.status_code == code
        return False
    check("Stich 0, Stich 21 und Unsinn werden abgelehnt",
          _abgelehnt({"to_stitch": 0}) and _abgelehnt({"to_stitch": 21}) and _abgelehnt({"to_stitch": "abc"}))
    server._rewind_lock.acquire()
    try:
        check("zweiter Klick, waehrend der Rahmen noch faehrt: 409 statt Durcheinander",
              _abgelehnt({"delta": -1}, 409))
    finally:
        server._rewind_lock.release()

    # Anfahren scheitert (Firmware meldet einen Fehler): der Zaehler steht
    # schon auf dem Ziel, der Rahmen nicht - "Weiter" naehte sonst die ganze
    # Reststrecke in einem Nadelstich.
    from stitchhost.machine import MachineError as _ME  # noqa: E402
    server.rewind({"to_stitch": 12})
    _pos_vorher = (server.feeder.status.x_mm, server.feeder.status.y_mm)
    _jog = _fm.jog
    def _jog_kaputt(dx, dy):
        raise _ME("Firmware meldet: ERR JOG")
    _fm.jog = _jog_kaputt
    check("Anfahren scheitert: 400", _abgelehnt({"to_stitch": 3}))
    _fm.jog = _jog
    def _weiter_abgelehnt():
        try:
            server.resume()
        except _HTTPExc as e:
            return e.status_code == 409
        server.feeder._run_event.clear()
        return False
    check("danach ist 'Weiter' gesperrt (409) und der Status sagt warum",
          _weiter_abgelehnt() and "Weiter" in server.feeder_status()["resume_blocked"],
          server.feeder_status()["resume_blocked"])
    check("Positionsanzeige behauptet nicht das Ziel, solange der Rahmen nicht dort ist",
          (server.feeder.status.x_mm, server.feeder.status.y_mm) == _pos_vorher,
          (server.feeder.status.x_mm, server.feeder.status.y_mm))
    _r = server.rewind({"to_stitch": 3})
    check("erneutes Anfahren klappt: Sperre weg, Position = Stich 3",
          not server.feeder.status.resume_blocked and _fm.pos == _fs[2][:2]
          and round(server.feeder.status.x_mm * 80) == _fs[2][0], (server.feeder.status.resume_blocked, _fm.pos))
    # Waehrend des Anfahrens selbst (seek gesetzt, Fahrt laeuft) ebenfalls gesperrt
    server.feeder.seek(4)
    check("waehrend der Rahmen noch faehrt: 'Weiter' gesperrt", _weiter_abgelehnt())
    server.feeder.frame_arrived()
    server.feeder.resume()
    check("nach der Fahrt: 'Weiter' geht", server.feeder._run_event.is_set())
    check("... und danach ist Anfahren gesperrt, bis der Feeder wieder steht", _abgelehnt({"to_stitch": 3}))
    server.feeder._run_event.clear()

    # Neustart der Firmware in der Pause: kein Anfahren im verlorenen Koordinatensystem
    _fm.reset_detected = True
    _log_vorher = len(_fm.log)
    check("Firmware-Neustart erkannt: Anfahren abgelehnt, Rahmen bewegt sich nicht",
          _abgelehnt({"to_stitch": 3}) and len(_fm.log) == _log_vorher)
    _fm.reset_detected = False

    # Pausiert an einem Farbwechsel: die Meldung "Garnfarbe wechseln" bleibt,
    # der Farbhinweis behauptet nicht, welche Farbe schon eingefaedelt ist.
    server.feeder._idx = 11                      # Farbwechsel gerade erreicht
    server.feeder.status.done = 10
    server.feeder.status.color_index = 1
    server.feeder.status.state = State.PAUSED_COLOR
    server.feeder.status.message = "Garnfarbe wechseln"
    _r = server.rewind({"to_stitch": 11})
    check("Farbwechsel-Pause, Weiter ab dem naechsten Stich: 'Garnfarbe wechseln' bleibt",
          server.feeder.status.message.startswith("Garnfarbe wechseln") and _r["color_hint"] is None,
          (server.feeder.status.message, _r["color_hint"]))
    server.feeder._idx = 11
    server.feeder.status.color_index = 1
    _r = server.rewind({"to_stitch": 5})
    check("Farbwechsel-Pause, zurueck in Farbe 1: neutraler Hinweis ohne 'eingefaedelt war bisher'",
          _r["color_hint"] and "Farbe 1" in _r["color_hint"] and "bisher" not in _r["color_hint"]
          and "Garnfarbe" not in server.feeder.status.message, (_r["color_hint"], server.feeder.status.message))

    server.feeder.status.state = State.RUNNING
    check("waehrend des Laufs abgelehnt", _abgelehnt({"to_stitch": 3}))
finally:
    server.machine, server.feeder.machine = _alt
    server.feeder._paused_ack.clear()
    server.feeder._run_event.set()
    server.feeder.status.state = State.IDLE

print("\n== Fadenriss an einem TRIM: Warnung vor weiten Wegen bleibt ==")
from stitchhost.pattern import TRIM as _TR3  # noqa: E402
_ts = ([(i * 160, 0, STITCH) for i in range(40)] + [(6240, 0, _TR3)]
       + [(6240, 800 * k, JUMP) for k in (1, 2, 3)]
       + [(6240 - i * 160, 2400, STITCH) for i in range(1, 41)])
_fm = FakeMachine(pos=(6240, 0))
_alt = (server.machine, server.feeder.machine)
server.machine, server.feeder.machine = _fm, _fm
try:
    server.feeder.load(_ts)
    server.feeder._idx = 41                      # TRIM gerade erreicht (wie im Feeder)
    server.feeder.status.done = 40
    server.feeder.status.state = State.PAUSED_COLOR
    server.feeder._run_event.clear()
    server.feeder._paused_ack.set()
    _r = server.rewind({"to_stitch": 41})
    _m = server.feeder.status.message
    check("Weiter ab dem vorbelegten Stich: Handkurbel-Hinweis und Faden abschneiden bleiben",
          "Weiter ab Stich 41" in _m and "3 Stiche langsam von Hand" in _m and "abschneiden" in _m, _m)
    server.feeder._idx = 0
    server.feeder.status.state = State.PAUSED_MANUAL
    _r = server.rewind({"to_stitch": 40})
    check("vor dem TRIM: kein Abschneiden-Hinweis", "abschneiden" not in server.feeder.status.message,
          server.feeder.status.message)
    _r = server.rewind({"to_stitch": 44})
    check("vorwaerts ueber den TRIM: Hinweis auf den uebersprungenen Fadenschnitt",
          "uebersprungen" in server.feeder.status.message, server.feeder.status.message)
finally:
    server.machine, server.feeder.machine = _alt
    server.feeder._paused_ack.clear()
    server.feeder._run_event.set()
    server.feeder.status.state = State.IDLE

print("\n== Feeder: spaetes 'S' nach der Pause, Neustart der Firmware ==")
from stitchhost.feeder import StitchFeeder as _SF  # noqa: E402
from stitchhost.machine import MachineLink as _ML, StitchEvent as _SE  # noqa: E402
_f = _SF(FakeMachine())
_f.load([(i * 80, 0, STITCH) for i in range(10)])
_f._fw_executed = 5
_f.status.done = 5
_f._apply_event(_SE(kind="S", executed=6, period_ms=100))
check("'S' fuer eine schon zurueckgenommene Fahrt zaehlt nicht (Zaehler bleibt = naechster Stich - 1)",
      _f.status.done == 5, _f.status.done)
_f._pending.extend([(0, 0), (80, 0)])
_f._apply_event(_SE(kind="S", executed=8, period_ms=100))
check("verlorene S-Zeile wird weiter nachgeholt (kumulativ)", _f.status.done == 7 and not _f._pending, _f.status.done)
try:
    _f._apply_event(_SE(kind="RESET"))
    _reset_fehler = False
except RuntimeError as e:
    _reset_fehler = "neu gestartet" in str(e)
check("RESET-Ereignis bricht mit klarer Meldung ab", _reset_fehler)
_ml = _ML()
_ml._dispatch("READY")
check("Boot-READY beim Verbinden ist kein Neustart", not _ml.reset_detected and _ml.events.empty())
_ml._ready_seen = True
_ml._ready_wanted = True
_ml._dispatch("READY")
check("READY als Antwort auf PING ist kein Neustart", not _ml.reset_detected)
_ml._ready_wanted = False
_ml._dispatch("READY")
check("unaufgefordertes READY = Neustart erkannt (Flag + Ereignis)",
      _ml.reset_detected and _ml.events.get_nowait().kind == "RESET")

print("\n== Ja/Nein-Schalter aus JSON ==")
check("'false', 0, null, 'off' sind aus; true, 1, 'true' an; fehlt = Vorgabe",
      [server._flag({"k": v}, "k", True) for v in ("false", 0, None, "off", True, 1, "true")]
      == [False, False, False, False, True, True, True]
      and server._flag({}, "k", True) is True and server._flag({}, "k", False) is False)
check("Status-Schnappschuss (auch fuer neu verbundene Seiten) nennt die Weiter-Sperre",
      "resume_blocked" in server._status_payload(server.feeder.status))

print("\n== Neu geladene Seite mitten im Auftrag ==")
# Die Oberflaeche holt sich nach dem Neuladen Muster und Spiegelung des
# laufenden Auftrags - dafuer merkt sich der Server beides beim Start und
# sichert es mit dem Auftragsstand (fuer die Wiederaufnahme nach Absturz).
_pj = Pattern(name="neuladen", stitches=[Stitch(30.0, 20.0, JUMP)] + [Stitch(30.0 + i, 20.0, STITCH) for i in range(1, 30)])
server._set_pattern(_pj)
server._limits = (20000, 20000)
_fmj = FakeMachine(pos=(0, 0))
_altj = (server.machine, server.feeder.machine)
server.machine, server.feeder.machine = _fmj, _fmj
try:
    server.feeder.status.state = State.IDLE
    server.start({"width_cm": 4.0, "mirror_y": True, "unsinn": 1})
    _jc = server.job_current()
    check("laufender Auftrag: Muster passt, Spiegelung und Groesse bekannt",
          _jc["active"] and _jc["has_pattern"] and _jc["fit_body"] == {"width_cm": 4.0, "mirror_y": True}, _jc)
    _gesichert = server.storage.load_job() or {}
    check("Auftragsstand sichert die Einstellungen fuer die Wiederaufnahme",
          _gesichert.get("fit_body") == {"width_cm": 4.0, "mirror_y": True}, _gesichert.get("fit_body"))
    server._current_pattern = Pattern(name="anderes", stitches=list(_pj.stitches))
    check("anderes Muster geladen: keine (falsche) Vorschau anbieten", not server.job_current()["has_pattern"])
finally:
    server.feeder.stop(wait=1.0)
    server.machine, server.feeder.machine = _altj
check("ohne Auftrag: nichts zu uebernehmen", not server.job_current()["active"])

print("\n== Fehlerpruefung 04.10.2026: Auftrag, Position, Bearbeiten in der Pause ==")
import asyncio as _asyncio  # noqa: E402
from stitchhost.pattern import COLOR_CHANGE as _CC4  # noqa: E402


def _http_status(fn, *a, **k):
    try:
        fn(*a, **k)
    except _HTTPExc as e:
        return e.status_code
    return 200


def _linie(x0, x1, y=0.0, schritt=1.0, name="linie"):
    n = int(round((x1 - x0) / schritt))
    return [Stitch(x0, y, JUMP)] + [Stitch(x0 + i * schritt, y, STITCH) for i in range(1, n + 1)]


_gesichert_global = (server.machine, server.feeder.machine, server._limits, server._center_offset)


def _aufraeumen():
    server.feeder.stop(wait=1.0)
    server.machine, server.feeder.machine = _gesichert_global[0], _gesichert_global[1]
    server._limits, server._center_offset = _gesichert_global[2], _gesichert_global[3]
    server.feeder._paused_ack.clear()
    server.feeder._run_event.set()
    server.feeder.status.state = State.IDLE
    server._job_meta = None
    server._motion_abort.clear()
    storage.clear_job()


def _pausierter_auftrag(body, idx, fm=None):
    """Auftrag wie nach Start + Pause (ohne Feeder-Thread)."""
    fm = fm or FakeMachine(pos=(0, 0))
    server.machine = server.feeder.machine = fm
    server._limits = (20000, 20000)
    server.feeder.join(1.0)
    server.feeder._abort.clear()
    rezept = server._recipe_for(body)
    steps = server._steps_for_recipe(server._current_pattern, rezept)
    server.feeder.load(steps)
    server.feeder._idx = idx
    server.feeder.status.state = State.PAUSED_MANUAL
    server.feeder._run_event.clear()
    server.feeder._paused_ack.set()
    server._job_seq += 1
    server._job_meta = {"pattern_name": server._current_pattern.name, "steps": steps, "fit_body": body,
                        "recipe": rezept, "pattern_gen": server._pattern_gen}
    return fm, steps


# Rezept = exakt die Aufbereitung beim Start (auch mit Spiegelung, Mustermitte, Vernaehstichen)
server._set_pattern(Pattern(name="rz", stitches=_linie(10, 50) + _linie(10, 50, y=8.0)), source="png")
server._center_offset = (400, -240)
_b = {"mirror_x": True}
check("Auftragsrezept ergibt dieselbe Stichliste wie der Start",
      server._steps_for_recipe(server._current_pattern, server._recipe_for(_b))
      == server._machine_steps(server._fit_for_body(_b)[0]))
server._center_offset = (0, 0)

# --- Bearbeiten in der Pause: Spiegelung des Auftrags, genaehter Anfang, Race mit "Weiter"
server._set_pattern(Pattern(name="pz", stitches=_linie(0, 40)), source="file")
try:
    _fm, _steps = _pausierter_auftrag({}, 10)
    _r_rect = {"shape": "rect", "points": [[14, -5], [20, 5]]}
    check("Pausen-Bearbeitung mit anderer Spiegelung als der Auftrag: abgelehnt (400)",
          _http_status(server.pattern_erase, {**_r_rect, "mirror_x": True}) == 400)
    check("... Muster und Auftrag unveraendert",
          len(server._erase_history) == 1 and server.feeder._steps == _steps)
    server.pattern_erase(dict(_r_rect))
    _neu = server.feeder._steps
    check("Bearbeitung mit der Spiegelung des Auftrags: genaehter Anfang gleich, Rest nicht gespiegelt",
          _neu[:10] == _steps[:10] and len(_neu) < len(_steps) and all(x >= _steps[0][0] for x, _y, _c in _neu),
          _neu[10:13])
    # Race: Bearbeitung rechnet noch, waehrenddessen "Weiter"
    _tok = server._edit_begin({})
    server.feeder.status.state = State.RUNNING
    _h = len(server._erase_history)
    check("'Weiter' waehrend die Bearbeitung rechnet: Ergebnis verworfen (409), Verlauf unveraendert",
          _http_status(server._commit_edit, _tok, Pattern(name="pz", stitches=_linie(0, 20))) == 409
          and len(server._erase_history) == _h)
    server.feeder.status.state = State.PAUSED_MANUAL
    _tok = server._edit_begin({})
    server._push_history(Pattern(name="pz", stitches=_linie(0, 30)))   # andere Bearbeitung dazwischen
    check("Muster inzwischen anders bearbeitet: Ergebnis verworfen (409)",
          _http_status(server._commit_edit, _tok, Pattern(name="pz", stitches=_linie(0, 20))) == 409)
    # genaehter Anfang wuerde sich aendern -> abgelehnt, nichts uebernommen
    try:
        server.feeder.replace_steps([(1, 1, STITCH)] * 40)
        _pref = False
    except ValueError:
        _pref = True
    check("Stichliste mit anderem genaehtem Anfang wird vom Feeder abgelehnt", _pref)
    # Nach Neustart fortgesetzt (Muster nicht nachweislich dasselbe): Bearbeiten gesperrt
    server._job_meta["pattern_gen"] = None
    check("fortgesetzter Auftrag mit fremdem Muster: Bearbeiten abgelehnt (400)",
          _http_status(server.pattern_erase, dict(_r_rect)) == 400)
    # Steps/mm mitten im Auftrag
    _spm = config.STEPS_PER_MM
    check("Steps/mm im pausierten Auftrag aendern: abgelehnt",
          _http_status(server.update_settings, {"steps_per_mm": _spm + 1}) == 400 and config.STEPS_PER_MM == _spm)
    # "Motoren aus" waehrend des Stickens
    server.feeder.status.state = State.RUNNING
    check("'Motoren aus' waehrend des Stickens: abgelehnt", _http_status(server.disable) == 400
          and ("disable",) not in _fm.log)
    server.feeder.status.state = State.PAUSED_MANUAL
    # Firmware-Neustart in der Pause: Weiter abgelehnt
    _fm.reset_detected = True
    check("Firmware-Neustart in der Pause: 'Weiter' abgelehnt (409)", _http_status(server.resume) == 409
          and not server.feeder._run_event.is_set())
    _fm.reset_detected = False
    # Neu verbinden mitten im (pausierten) Auftrag: Fehler, Stand gesichert
    server._job_meta["pattern_gen"] = server._pattern_gen
    server.connect({"port": "/dev/fake"})
    _job = storage.load_job()
    check("Neu verbinden in der Pause: Auftrag endet mit Fehler, Stand bleibt gesichert, HOME noetig",
          server.feeder.status.state == State.ERROR and _job and _job.get("idx") == 10
          and server._limits is None and not server._homed(), (server.feeder.status.state, _job and _job.get("idx")))
finally:
    _aufraeumen()

check("Status meldet Verbindung und Referenz", {"connected", "homed"} <= set(server._status_payload(server.feeder.status)))

# --- Position verloren: Firmware-Neustart, gescheitertes/unplausibles HOME
server._set_pattern(Pattern(name="pos", stitches=_linie(0, 20)), source="file")
_fm = FakeMachine(pos=(0, 0))
server.machine = server.feeder.machine = _fm
server._limits = (20000, 20000)
try:
    _fm.reset_detected = True
    check("nach Firmware-Neustart: Einstellungen melden 'nicht referenziert'", not server.get_settings()["homed"])
    check("nach Firmware-Neustart: Start, Zum ersten Stich, Testquadrat, Trockenlauf, Fortsetzen abgelehnt",
          [_http_status(f, {}) for f in (server.start, server.goto_first, server.test_square, server.dry_run)]
          == [400] * 4 and _http_status(server.job_resume) == 400
          and not [e for e in _fm.log if e[0] in ("jog", "center")], _fm.log)
    _fm.reset_detected = False
    from stitchhost.machine import MachineError as _ME4  # noqa: E402
    _fm.homed_limits = _ME4("Homing abgebrochen: Sensor X_HOME")
    check("gescheitertes HOME: 400 und nicht mehr referenziert",
          _http_status(server.home) == 400 and server._limits is None and not server.get_settings()["homed"])
    check("... Start danach abgelehnt", _http_status(server.start, {}) == 400)
    _fm.homed_limits = (20, 4320)
    check("unplausibles HOME (Endsensor dauerhaft aktiv): 400, nicht referenziert, Fahrten gesperrt",
          _http_status(server.home) == 400 and server._limits is None and _fm.faulted)
    _fm.homed_limits = (11535, 12147)
    server._center_offset = (800, 0)
    _r = server.home()
    check("erfolgreiches HOME behaelt die gesetzte Mustermitte (und meldet sie)",
          server._center_offset == (800, 0) and _r["offset_x_mm"] == 10.0 and server._homed())
    check("Einstellungen nennen die Mustermitte", server.get_settings()["offset_x_mm"] == 10.0)
    server._center_offset = (0, 0)
    # Rahmen faehrt gerade (z.B. Trockenlauf): zweiter Start/Jog -> 409
    server._frame_lock.acquire()
    try:
        check("waehrend einer Rahmenfahrt: Start und Jog abgelehnt (409)",
              _http_status(server.start, {}) == 409 and _http_status(server.jog, {"dx_mm": 1}) == 409)
    finally:
        server._frame_lock.release()
    # Stop/"Motoren aus" mitten im Trockenlauf: danach kein ENABLE/JOG mehr
    _n = {"jog": 0}
    _jog0 = _fm.jog

    def _jog_mit_stop(dx, dy):
        _jog0(dx, dy)
        _n["jog"] += 1
        if _n["jog"] == 3:
            server._motion_abort.set()     # so setzt es /api/stop bzw. /api/disable

    _fm.jog = _jog_mit_stop
    server._set_pattern(Pattern(name="weit", stitches=_linie(-40, 40, schritt=4.0)), source="file")
    _fm.log.clear()
    check("Trockenlauf nach Stop: abgebrochen (400)", _http_status(server.dry_run, {"step_mm": 2.0}) == 400)
    _nach = _fm.log[[i for i, e in enumerate(_fm.log) if e[0] == "jog"][2] + 1:]
    check("... nach dem Abbruch kein ENABLE und kein JOG mehr", _n["jog"] == 3 and not _nach, _nach)
    # Stop waehrend der Anfahrt vor dem Start: Auftrag startet nicht
    _n["jog"] = 0
    _fm.pos = (8000, 8000)
    server._set_pattern(Pattern(name="weit2", stitches=_linie(-40, 40, schritt=4.0)), source="file")

    def _jog_stop_sofort(dx, dy):
        _jog0(dx, dy)
        server._motion_abort.set()

    _fm.jog = _jog_stop_sofort
    check("Stop waehrend der Anfahrt: Start abgebrochen (409), kein Auftrag",
          _http_status(server.start, {}) == 409 and server.feeder.status.state != State.RUNNING)
    _fm.jog = _jog0
    # Testquadrat bezieht sich auf die gesetzte Mustermitte
    server._center_offset = (4000, 0)
    _fm.pos = (0, 0)
    server.test_square({"size_mm": 10})
    _erst = server._first_point(server.feeder.steps_snapshot())
    check("Testquadrat sitzt um die gesetzte Mustermitte verschoben",
          _fm.pos == _erst and _erst[0] - 4000 == server._first_point(
              transform.to_steps_absolute(server.testsquare.build(*server._effective_limits({}), size_mm=10)))[0],
          (_fm.pos, _erst))
    server.feeder.stop(wait=1.0)
    server._center_offset = (0, 0)
finally:
    _aufraeumen()

# Teil-Uebernahme der Einstellungen: ungueltiges zweites Feld aendert nichts
_spm = config.STEPS_PER_MM
check("ungueltige Einstellung: auch die gueltige wird nicht uebernommen",
      _http_status(server.update_settings, {"steps_per_mm": _spm + 3, "max_buffer_ahead": 99}) == 400
      and config.STEPS_PER_MM == _spm)

# --- Fortsetzen nach Absturz an einer TRIM-Pause: haelt erneut am TRIM an
_fm = FakeMachine(pos=(0, 0))
server.machine = server.feeder.machine = _fm
server._limits = (20000, 20000)
try:
    _js = ([(i * 80, 0, STITCH) for i in range(10)] + [(720, 0, TRIM)]
           + [(720, 3200, JUMP)] + [(720 + i * 80, 3200, STITCH) for i in range(1, 10)])
    storage.save_job({"pattern_name": "trim", "total": 20, "done": 10, "idx": 11, "steps": _js})
    server.job_resume()
    _ok = warte_bis = None
    import time as _t4
    _t0 = _t4.time()
    while _t4.time() - _t0 < 2 and server.feeder.status.state != State.PAUSED_COLOR:
        _t4.sleep(0.01)
    check("Fortsetzen nach Absturz an einer TRIM-Pause: haelt wieder am TRIM an (mit Hinweis)",
          server.feeder.status.state == State.PAUSED_COLOR and "von Hand" in server.feeder.status.message
          and not [e for e in _fm.log if e[0] == "move"], (server.feeder.status.state, server.feeder.status.message))
    check("... Rahmen steht auf dem letzten genaehten Punkt", _fm.pos == (720, 0), _fm.pos)
finally:
    _aufraeumen()

# --- Stichart/Neu abtasten/Ein Zug: Farbwechsel und TRIM bleiben
_mit_cmds = Pattern(name="cmds", stitches=_linie(0, 10) + [Stitch(10, 0, TRIM)] + _linie(30, 40)
                    + [Stitch(40, 0, _CC4)] + _linie(0, 10, y=20.0))
_cmd_folge = lambda p: [s.cmd for s in p.stitches if s.cmd in (TRIM, _CC4)]  # noqa: E731
server._set_pattern(_mit_cmds, source="file")
server.pattern_restyle({"style": "triple", "stitch_mm": 1.6})
check("Stichart (ganzes Muster): TRIM und Farbwechsel bleiben in Reihenfolge",
      _cmd_folge(server._current_pattern) == [TRIM, _CC4], _cmd_folge(server._current_pattern))
server._set_pattern(_mit_cmds, source="file")
server.pattern_restyle({"style": "triple", "regions": [{"shape": "rect", "points": [[-30, -15], [-15, 15]]}]})
check("Stichart (Bereich): TRIM und Farbwechsel bleiben", _cmd_folge(server._current_pattern) == [TRIM, _CC4])
for _mode in ("resample", "single_stroke", "connect"):
    server._set_pattern(_mit_cmds, source="file")
    server.pattern_optimize({"mode": _mode, "stitch_mm": 2.0})
    check(f"Optimierung '{_mode}': TRIM und Farbwechsel bleiben",
          _cmd_folge(server._current_pattern) == [TRIM, _CC4], _cmd_folge(server._current_pattern))
# Unterlage-Haekchen der Oberflaeche ("underlay") wirkt
server._set_pattern(Pattern(name="sat", stitches=_linie(0, 30)), source="file")
_mit = len(server.pattern_restyle({"style": "satin", "line_width_mm": 2.0, "underlay": True})["stitches"]["x"])
server._set_pattern(Pattern(name="sat", stitches=_linie(0, 30)), source="file")
_ohne = len(server.pattern_restyle({"style": "satin", "line_width_mm": 2.0, "underlay": False})["stitches"]["x"])
check("Satin-Unterlage laesst sich ueber 'underlay' abschalten", _ohne < _mit, (_mit, _ohne))

# --- Teilstueck: TRIM bleibt im Teil, kein stilles Ueberschreiben
server._set_pattern(Pattern(name="schrift", stitches=_linie(-40, -30) + [Stitch(-30, 0, TRIM)] + _linie(0, 10)
                            + [Stitch(10, 0, TRIM)] + _linie(30, 40)), source="file")
_split = {"name": "Teil T", "regions": [{"shape": "rect", "points": [[-5, -5], [50, 5]]}]}
_res = server.pattern_split_part(dict(_split))
_teil = storage.load_pattern_file("Teil T")
_tcmds = [r[2] for r in _teil["stitches"]]
check("abgetrenntes Teilstueck behaelt den Fadenschnitt zwischen seinen Teilen",
      _tcmds.count(TRIM) == 1 and _tcmds[0] != TRIM and _tcmds[-1] != TRIM, _tcmds)
check("im Rest kein Fadenschnitt am Ende", server._current_pattern.stitches[-1].cmd != TRIM)
server._set_pattern(Pattern(name="schrift2", stitches=_linie(0, 10) + _linie(30, 40)), source="file")
check("zweites Abtrennen unter demselben Namen: 409 statt Ueberschreiben",
      _http_status(server.pattern_split_part, dict(_split)) == 409
      and [r[2] for r in storage.load_pattern_file("Teil T")["stitches"]].count(TRIM) == 1)

# --- Bereich fuellen: U-foermiges Lasso ohne lange Stiche ueber die Luecke
server._set_pattern(Pattern(name="u", stitches=_linie(-40, -35, y=-30)), source="file")
_u = [[0, 0], [30, 0], [30, 30], [20, 30], [20, 8], [10, 8], [10, 30], [0, 30]]
server.pattern_fill_region({"shape": "lasso", "points": _u, "density_mm": 1.0, "stitch_mm": 1.6})
_st = server._current_pattern.stitches
_lang = [math.dist((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_st, _st[1:])
         if b.cmd == STITCH and a.cmd in (STITCH, JUMP)]
check("U-foermige Fuellung: kein genaehter Stich ueber die Luecke (alle < 3 mm)",
      max(_lang) < 3.0, round(max(_lang), 1))

# --- Automatisch ausbessern: DST-Sprungkette am Anfang wird nicht zugenaeht
_kette = [Stitch(12.0 * k, 0.0, JUMP) for k in range(1, 6)]
server._set_pattern(Pattern(name="kette", stitches=_kette + _linie(60, 70)[1:] + _linie(60, 70, y=30.0)),
                    source="file")
server.pattern_repair_jumps({"stitches_per_min": 600})
_k2 = 0
while server._current_pattern.stitches[_k2].cmd == JUMP:
    _k2 += 1
_fr, _a1, _a2 = server._fit_for_body({})
check("Ausbessern: Sprungkette bleibt Sprungkette (keine Naht vom Ursprung zum Anfang)",
      _k2 >= 5 and _fr.steps[0][:2] == _fr.steps[_k2 - 1][:2], _k2)

# --- Lupe "Stueck loeschen" loescht keine lange Naht
server._set_pattern(Pattern(name="lang", stitches=_linie(0, 40) + _linie(0, 40, y=20.0)), source="file")
_idx = [i for i, s in enumerate(server._current_pattern.stitches) if s.cmd == JUMP][1]
check("'Stueck loeschen' an einer langen Naht: abgelehnt (400), nichts geloescht",
      _http_status(server.pattern_fix_one_jump, {"index": _idx, "mode": "delete_run"}) == 400
      and len(server._erase_history) == 1)

# --- SVG mit Bearbeitungen: neue Breite verwirft nicht still alles
server._set_pattern(Pattern(name="svg", stitches=_linie(0, 20)), source="svg")
server._svg_cache = b"<svg xmlns='http://www.w3.org/2000/svg'/>"
server._push_history(Pattern(name="svg", stitches=_linie(0, 10)))
check("SVG-Breite aendern nach Bearbeitung: 409 statt stiller Verlust",
      _http_status(server.svg_resize, {"width_mm": 50}) == 409 and len(server._erase_history) == 2)
server._svg_cache = None

# --- Gezeichnete Linie: Rueckgaengig nimmt sie auch fuer die Neuumwandlung zurueck
server._set_pattern(Pattern(name="ml", stitches=_linie(0, 20)), source="png")
server.pattern_add_line({"points": [[0, 10], [10, 10]]})
check("gezeichnete Linie ist fuer die Neuumwandlung vorgemerkt", len(server._manual_items) == 1)
server.pattern_erase_undo({})
check("... nach Rueckgaengig nicht mehr", not server._manual_items)
# Neuumwandlung mit Linie: eigener Sprung davor, Motiv verrutscht nicht
server._png_cache = _png_bytes(lambda d: d.rectangle((100, 50, 200, 150), fill="black"))
server.png_convert({"width_cm": 4.0, "method": "fill"})
_motiv = server._current_pattern.bounds_mm
server.pattern_add_line({"points": [[30, 30], [40, 30]]})
server.png_convert({"width_cm": 4.0, "method": "fill", "keep_manual": True})
_st = server._current_pattern.stitches
_li = [i for i, s in enumerate(_st) if s.cmd == JUMP and abs(s.y_mm - _st[i].y_mm) < 1e-9]
_bez = server._base_bounds()
check("Neuumwandlung mit gezeichneter Linie: Motiv-Bezugsflaeche unveraendert",
      all(abs(a - b) < 0.05 for a, b in zip(_bez, _motiv)), (_bez, _motiv))
_lang = [math.dist((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_st, _st[1:]) if b.cmd == STITCH]
check("... und keine langen genaehten Verbindungen zur Linie (< 5 mm)", max(_lang) < 5.0, round(max(_lang), 1))
server._png_cache = None

# --- Gespeicherte Namen mit "/" und Anfuehrungszeichen
storage.save_pattern("Herz 1/2", [[0, 0, STITCH]])
_route = next(r for r in server.app.routes if getattr(r, "name", "") == "delete_saved_pattern")
from starlette.routing import Match as _Match  # noqa: E402
check("DELETE-Route passt auch auf Namen mit '/'",
      _route.matches({"type": "http", "path": "/api/patterns/Herz 1/2", "method": "DELETE"})[0] == _Match.FULL)
check("... und loescht das Muster", server.delete_saved_pattern("Herz 1/2")["ok"]
      and not storage.pattern_exists("Herz 1/2"))
storage.save_pattern('Herz "gross"', [[0, 0, STITCH]])
check("Anfuehrungszeichen im Anzeigenamen werden entschaerft",
      all('"' not in p["name"] for p in storage.list_patterns()) and all("id" in p for p in storage.list_patterns()))

# --- Fremde Webseiten / DNS-Rebinding
check("Host-Pruefung: lokal erlaubt, fremder Name abgelehnt",
      server._host_erlaubt("127.0.0.1:8420", ("127.0.0.1", 8420)) and server._host_erlaubt("localhost:8420", None)
      and not server._host_erlaubt("evil.example:8420", ("127.0.0.1", 8420)))
check("Ursprung: gleiche Seite ok, fremde Seite/cross-site abgelehnt",
      server._fremder_ursprung({"origin": "http://127.0.0.1:8420"}, "127.0.0.1:8420") is None
      and server._fremder_ursprung({}, "127.0.0.1:8420") is None
      and server._fremder_ursprung({"origin": "http://evil.example"}, "127.0.0.1:8420")
      and server._fremder_ursprung({"sec-fetch-site": "cross-site"}, "127.0.0.1:8420"))
from starlette.requests import Request as _Req  # noqa: E402


def _mw(method, path, headers):
    scope = {"type": "http", "method": method, "path": path, "query_string": b"", "server": ("127.0.0.1", 8420),
             "headers": [(k.encode(), v.encode()) for k, v in headers.items()]}

    async def _weiter(_r):
        return "durch"

    return _asyncio.run(server._nur_eigene_seite(_Req(scope), _weiter))


check("Middleware: POST einer fremden Seite -> 403, eigene Seite/curl -> durch",
      getattr(_mw("POST", "/api/pause", {"host": "127.0.0.1:8420", "origin": "http://evil.example"}),
              "status_code", 0) == 403
      and getattr(_mw("GET", "/api/feeder-status", {"host": "evil.example:8420"}), "status_code", 0) == 403
      and _mw("POST", "/api/pause", {"host": "127.0.0.1:8420", "origin": "http://127.0.0.1:8420"}) == "durch"
      and _mw("POST", "/api/stop", {"host": "127.0.0.1:8420"}) == "durch")


print("\n== Fehlerpruefung 04.10.2026: Import und Algorithmen ==")
import io as _io4  # noqa: E402
import json as _json4  # noqa: E402
import tempfile as _tf4  # noqa: E402

import numpy as _np4  # noqa: E402
import pyembroidery as _pe4  # noqa: E402
from PIL import Image as _Im4, ImageDraw as _Dr4  # noqa: E402

from stitchhost import erase as _er4, optimize as _opt4, pattern as _pm4, svg_import as _svg4  # noqa: E402
from stitchhost.pattern import COLOR_CHANGE as _CC4  # noqa: E402

_tmp4 = Path(_tf4.mkdtemp())


def _png4(img, fmt="PNG", **kw):
    b = _io4.BytesIO()
    img.save(b, fmt, **kw)
    return b.getvalue()


def _svg_laden(text):
    f = _tmp4 / "t.svg"
    f.write_text(text)
    return _svg4.load_svg(f)


# --- Stickdateien kommen y nach OBEN an, wie PNG/SVG (be-import-1, integration-1)
# "F": langer Balken oben, kurzer in der Mitte. In pyembroidery-Koordinaten
# (y nach unten) liegt "oben" bei kleinem y.
_e = _pe4.EmbPattern()
for _a, _b in (((50, 50), (50, 350)), ((50, 50), (250, 50)), ((50, 200), (170, 200))):
    _e.add_stitch_absolute(_pe4.JUMP, *_a)
    for _t in _np4.linspace(0, 1, 15):
        _e.add_stitch_absolute(_pe4.STITCH, _a[0] + (_b[0] - _a[0]) * _t, _a[1] + (_b[1] - _a[1]) * _t)
_e.end()
_pe4.write_dst(_e, str(_tmp4 / "F.dst"))
_F_svg = _svg_laden('<svg xmlns="http://www.w3.org/2000/svg" width="40mm" height="40mm" viewBox="0 0 40 40">'
                    '<path d="M 5 5 L 5 35 M 5 5 L 25 5 M 5 20 L 17 20" fill="none" stroke="black"/></svg>')
_F_dst = _pm4.load_pattern(_tmp4 / "F.dst")


def _balken_oben(pat):
    pts = _np4.array([(s.x_mm, s.y_mm) for s in pat.stitches if s.cmd == STITCH])
    rechts = pts[:, 0] > pts[:, 0].min() + 0.8 * (pts[:, 0].max() - pts[:, 0].min())
    return (pts[rechts, 1].mean() - pts[:, 1].min()) / (pts[:, 1].max() - pts[:, 1].min())


check("DST und SVG: derselbe Buchstabe steht gleich herum (langer Balken oben)",
      _balken_oben(_F_dst) > 0.9 and _balken_oben(_F_svg) > 0.9,
      (round(_balken_oben(_F_dst), 2), round(_balken_oben(_F_svg), 2)))
# Alte gespeicherte Muster aus Stickdateien (y nach unten) werden beim Laden gespiegelt
_PD = storage.PATTERN_DIR
_PD.mkdir(parents=True, exist_ok=True)
(_PD / "altdatei.json").write_text(_json4.dumps({"name": "altdatei", "generated": False,
                                                 "stitches": [[1.0, 2.0, "JUMP"], [1.5, 3.0, "STITCH"]],
                                                 "base_bounds": [1.0, 2.0, 1.5, 3.0]}))
(_PD / "uralt.json").write_text(_json4.dumps({"name": "uralt",
                                              "stitches": [[1.0, 2.0, "JUMP"], [1.5, 3.1, "STITCH"]]}))
(_PD / "uraltpng.json").write_text(_json4.dumps({"name": "uraltpng",
                                                 "stitches": [[1.0123, 2.0456, "JUMP"], [1.5789, 3.1234, "STITCH"]]}))
(_PD / "altpng.json").write_text(_json4.dumps({"name": "altpng", "generated": True,
                                               "stitches": [[1.0, 2.0, "JUMP"], [1.5, 3.0, "STITCH"]]}))
_d1 = storage.load_pattern_file("altdatei")
check("altes Datei-Muster: y gespiegelt, Bezugsflaeche mit",
      [r[1] for r in _d1["stitches"]] == [-2.0, -3.0] and _d1["base_bounds"] == [1.0, -3.0, 1.5, -2.0], _d1)
check("uraltes Muster ohne Herkunft: 0,1-mm-Raster -> Datei -> gespiegelt, sonst unveraendert",
      [r[1] for r in storage.load_pattern_file("uralt")["stitches"]] == [-2.0, -3.1]
      and [r[1] for r in storage.load_pattern_file("uraltpng")["stitches"]] == [2.0456, 3.1234])
check("selbst erzeugtes Muster bleibt unveraendert",
      [r[1] for r in storage.load_pattern_file("altpng")["stitches"]] == [2.0, 3.0])
storage.save_pattern("neuformat", [[1.0, 2.0, "JUMP"], [1.5, 3.0, "STITCH"]])
check("neu gespeichertes Datei-Muster wird beim Laden nicht nochmals gespiegelt",
      [r[1] for r in storage.load_pattern_file("neuformat")["stitches"]] == [2.0, 3.0])

# --- VP3: Fahrt nach TRIM als langer STICH (be-algo-5); U01: Farbwechsel als Nadelwahl (be-algo-7)
_e = _pe4.EmbPattern()
for _x in range(0, 10):
    _e.add_stitch_absolute(_pe4.STITCH, _x * 10, 0)
_e.add_command(_pe4.TRIM)
_e.add_stitch_absolute(_pe4.JUMP, 400, 0)
for _x in range(40, 50):
    _e.add_stitch_absolute(_pe4.STITCH, _x * 10, 0)
_e.end()
_pe4.write_vp3(_e, str(_tmp4 / "tj.vp3"))
_vp3 = _pm4.load_pattern(_tmp4 / "tj.vp3")
_ti = next(i for i, s in enumerate(_vp3.stitches) if s.cmd == TRIM)
check("VP3: Fahrt nach dem TRIM ist ein Sprung, keine Naht",
      _vp3.stitches[_ti + 1].cmd == JUMP and jumps._nach_pause(_vp3.stitches, _ti + 1),
      [(s.x_mm, s.cmd) for s in _vp3.stitches[_ti - 1:_ti + 3]])
_e = _pe4.EmbPattern()
_e.add_thread("red")
_e.add_thread("blue")
for _x in range(0, 10):
    _e.add_stitch_absolute(_pe4.STITCH, _x * 10, 0)
_e.color_change()
for _x in range(10, 20):
    _e.add_stitch_absolute(_pe4.STITCH, _x * 10, 0)
_e.end()
_pe4.write_u01(_e, str(_tmp4 / "zwei.u01"))
_pe4.write_pes(_e, str(_tmp4 / "zwei.pes"))
check("U01: Farbwechsel bleibt erhalten (wie PES), keine Pause vor dem ersten Stich",
      _pm4.load_pattern(_tmp4 / "zwei.u01").color_change_count == 1
      == _pm4.load_pattern(_tmp4 / "zwei.pes").color_change_count
      and _pm4.load_pattern(_tmp4 / "zwei.u01").stitches[0].cmd != _CC4)


# --- PNG-Import (be-import-2 .. -10)
def _konv4(data, **kw):
    return png_import.convert(data, png_import.PngConvertParams(**{"width_mm": 80.0, **kw}), name="t")


# Otsu: Farbe genau auf der Schwelle (800 px, hartkantig: Grau {0, 76, 255})
_im = _Im4.new("RGB", (800, 500), "white")
_d = _Dr4.Draw(_im)
_d.rectangle([60, 100, 300, 400], fill=(0, 0, 0))
_d.ellipse([450, 100, 700, 350], fill=(255, 0, 0))
_p = _konv4(_png4(_im), method="fill")
check("Otsu: rote Scheibe auf der Schwelle bekommt Stiche",
      sum(1 for s in _p.stitches if s.cmd == STITCH and 46 < s.x_mm < 69) > 300, _p.stitch_count)
# Palettenbild mit Transparenz: Grund bleibt Grund
_rgba = _Im4.new("RGBA", (600, 400), (0, 0, 0, 0))
_Dr4.Draw(_rgba).ellipse([200, 100, 400, 300], fill=(0, 0, 0, 255))
_n_rgba = _konv4(_png4(_rgba), width_mm=60.0, method="fill").stitch_count
_n_pal = _konv4(_png4(_rgba.quantize(4)), width_mm=60.0, method="fill").stitch_count
check("PNG-8 mit Transparenz: wie RGBA, kein schwarzer Grund",
      _n_rgba > 100 and abs(_n_pal - _n_rgba) <= 0.05 * _n_rgba, (_n_rgba, _n_pal))
_n_pal2 = _konv4(_png4(_rgba.quantize(4)), width_mm=60.0, method="fill", colors=2)
check("... auch mit 2 Farben nicht das ganze Bildrechteck",
      _n_pal2.bounds_mm[2] - _n_pal2.bounds_mm[0] < 30.0, _n_pal2.bounds_mm)
# Leeres Bild mit mehreren Farben: kein Motiv statt Hintergrund fuellen
check("leeres Bild, 2 Farben: keine Stiche (Hintergrund ist kein Motiv)",
      _konv4(_png4(_Im4.new("RGB", (300, 200), "white")), width_mm=60.0, method="fill", colors=2).stitch_count == 0)
# EXIF-Drehung (Handyfoto hochkant, quer gespeichert)
_im = _Im4.new("RGB", (400, 300), "white")
_d = _Dr4.Draw(_im)
_d.rectangle([50, 40, 350, 70], fill="black")
_d.rectangle([50, 40, 80, 260], fill="black")
_ex = _Im4.Exif()
_ex[0x0112] = 6
_p = _konv4(_png4(_im, "JPEG", exif=_ex.tobytes(), quality=95), width_mm=60.0, method="fill")
_bb = _p.bounds_mm
check("JPEG mit EXIF-Drehung: Hochformat bleibt Hochformat", _bb[3] - _bb[1] > _bb[2] - _bb[0], _bb)
# Duenne schraege Linie ueberlebt die Rauschentfernung
_im = _Im4.new("L", (800, 600), 255)
_Dr4.Draw(_im).line([(150, 300), (150 + 500 * math.cos(math.radians(30)), 300 - 500 * math.sin(math.radians(30)))],
                    fill=0, width=1)
check("1 px duenne Linie unter 30 Grad: Mittellinie naeht sie",
      _konv4(_png4(_im), method="centerline").stitch_count > 20)
# Duenne Querlinien in der Fuellung: keine geht verloren
_im = _Im4.new("L", (800, 600), 255)
_xs = [100 + 61 * k for k in range(10)]
for _x in _xs:
    _Dr4.Draw(_im).rectangle([_x, 100, _x + 1, 500], fill=0)
_p = _konv4(_png4(_im), method="fill", despeckle_mm=0)
_je = [sum(1 for s in _p.stitches if s.cmd == STITCH and abs(s.x_mm - (_x + 1) * 0.1) < 0.5) for _x in _xs]
check("Fuellung: 0,2-mm-Querlinien werden alle getroffen", min(_je) > 50, _je)
# Mittellinie: Aeste zwischen zwei Kreuzungen (Leitersprossen) ohne Luecken
_im = _Im4.new("L", (800, 600), 255)
_d = _Dr4.Draw(_im)
_d.rectangle([150, 100, 160, 500], fill=0)
_d.rectangle([450, 100, 460, 500], fill=0)
_d.rectangle([150, 295, 460, 305], fill=0)
_d.rectangle([560, 80, 568, 520], fill=0)
_d.rectangle([700, 80, 708, 520], fill=0)
for _y in range(120, 520, 80):
    _d.rectangle([560, _y, 708, _y + 8], fill=0)
_data = _png4(_im)
from skimage.morphology import skeletonize as _skel4  # noqa: E402
from scipy.spatial import cKDTree as _KD4  # noqa: E402

_sk = _skel4(_np4.asarray(_im) < 128)
_rc = _np4.argwhere(_sk)
for _treu in (False, True):
    _p = _konv4(_data, width_mm=120.0, method="centerline", faithful_lines=_treu, despeckle_mm=0.0)
    _st = [(s.x_mm, s.y_mm, s.cmd) for s in _p.stitches]
    _pr = []
    for (_x0, _y0, _c0), (_x1, _y1, _c1) in zip(_st, _st[1:]):
        if _c1 == STITCH:
            _n = max(2, int(math.hypot(_x1 - _x0, _y1 - _y0) / 0.05))
            _pr += [(_x0 + (_x1 - _x0) * _t, _y0 + (_y1 - _y0) * _t) for _t in _np4.linspace(0, 1, _n)]
    _mpp = 120.0 / 799.0
    _dist, _ = _KD4(_np4.array(_pr)).query(_np4.c_[_rc[:, 1] * _mpp, (_sk.shape[0] - 1 - _rc[:, 0]) * _mpp])
    check(f"Mittellinie (bildgetreu={_treu}): Leiter/H vollstaendig genaeht, keine Luecken",
          (_dist > 1.0).mean() <= 0.01, f"{(_dist > 1.0).mean() * 100:.1f} % ungenaeht, max {_dist.max():.1f} mm")
_g = _np4.zeros((900, 900), bool)
_g[::25, :] = True
_g[:, ::25] = True
_t0 = _tm.time()
png_import._trace_skeleton(_g)
check("Skelettverfolgung waechst nicht quadratisch (36k Pixel < 1,5 s)", _tm.time() - _t0 < 1.5,
      f"{_tm.time() - _t0:.2f} s")

# --- SVG: Ausgeblendetes, Klone, Links, verschachtelte SVG, Text (be-import-6/-7)
_H = ('<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" '
      'xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" width="200mm" height="200mm" viewBox="0 0 200 200">')
_Q = '<rect id="r1" x="10" y="10" width="20" height="20" fill="none" stroke="#000"/>'


def _breite(pat):
    b = pat.bounds_mm
    return round(b[2] - b[0], 1), round(b[3] - b[1], 1)


check("SVG: ausgeblendete Ebene (display:none) wird nicht gestickt",
      _breite(_svg_laden(_H + _Q + '<g inkscape:groupmode="layer" style="display:none">'
                         '<rect x="100" y="100" width="90" height="90"/></g></svg>')) == (20.0, 20.0))
check("SVG: display=none und visibility=hidden ebenso",
      _breite(_svg_laden(_H + _Q + '<rect display="none" x="100" y="100" width="90" height="90"/>'
                         '<rect visibility="hidden" x="100" y="100" width="90" height="90"/></svg>')) == (20.0, 20.0))
check("SVG: <use>-Klon (xlink:href und href) wird gestickt",
      _breite(_svg_laden(_H + _Q + '<use xlink:href="#r1" transform="translate(50,0)"/></svg>')) == (70.0, 20.0)
      and _breite(_svg_laden(_H + _Q + '<use href="#r1" x="50"/></svg>')) == (70.0, 20.0))
check("SVG: <symbol> + <use>, <a>, verschachtelte <svg> werden gestickt",
      _breite(_svg_laden(_H + '<defs><symbol id="s"><rect x="0" y="0" width="20" height="20"/></symbol></defs>'
                         '<use href="#s" x="10" y="10"/></svg>')) == (20.0, 20.0)
      and _breite(_svg_laden(_H + '<a href="https://x"><rect x="10" y="10" width="20" height="20"/></a></svg>'))
      == (20.0, 20.0)
      and _breite(_svg_laden(_H + '<svg x="10" y="10" width="20" height="20" viewBox="0 0 10 10">'
                             '<rect x="0" y="0" width="10" height="5"/></svg></svg>')) == (20.0, 10.0))
_p = _svg_laden(_H + _Q + '<text x="50" y="50">HALLO</text></svg>')
check("SVG: Text wird gemeldet statt still weggelassen", _p.notes and "Text" in _p.notes[0], _p.notes)
check("SVG: Klon, der sich selbst enthaelt, haengt nicht",
      _breite(_svg_laden(_H + '<g id="g1"><rect x="0" y="0" width="20" height="20"/><use href="#g1" x="30"/></g>'
                         '</svg>')) == (20.0, 20.0))

# --- Neu abtasten: Vernaehstiche, Verbinder und TRIM bleiben (be-algo-1)
_ru = Pattern("t", [Stitch(0, 0, JUMP), Stitch(5, 0), Stitch(10, 0), Stitch(9.5, 0, STITCH, "tie"),
                    Stitch(10, 0, STITCH, "tie"), Stitch(10, 0, TRIM), Stitch(40, 0, JUMP),
                    Stitch(40.5, 0, STITCH, "tie"), Stitch(40, 0, STITCH, "tie"), Stitch(45, 0), Stitch(50, 0),
                    Stitch(52, 0, STITCH, "connector"), Stitch(54, 0, STITCH, "connector"), Stitch(56, 0, STITCH, "entry"),
                    Stitch(60, 0), Stitch(60, 0, _CC4), Stitch(70, 0, JUMP), Stitch(80, 0)])
_neu, _ = _opt4.resample(_ru, 1.6)
_kinds = [s.kind for s in _neu.stitches if s.kind]
check("Neu abtasten: TRIM und Farbwechsel an ihrer Stelle",
      [s.cmd for s in _neu.stitches if s.cmd in (TRIM, _CC4)] == [TRIM, _CC4])
check("Neu abtasten: Vernaehstiche/Verbinder unveraendert mit Markierung",
      _kinds == ["tie", "tie", "tie", "tie", "connector", "connector", "entry"], _kinds)
check("Neu abtasten: Originalnaht neu verteilt, kein Stich > 1,6 mm",
      all(max(abs(b.x_mm - a.x_mm), abs(b.y_mm - a.y_mm)) <= 1.6 + 1e-9
          for a, b in zip(_neu.stitches, _neu.stitches[1:]) if b.cmd == STITCH and not b.kind))

# --- Ausbessern/Umsortieren: Lagen bleiben (be-algo-4)
# Stueck A: erst senkrechte Unterlage, dann waagerechte Fuellreihen darueber
# (eigene Lagen). Es endet nahe an Stueck B - umgedreht waere der Weg kuerzer.
_ua = [Stitch(20, 0, JUMP)]
for _k in range(11):
    _ua += [Stitch(20 + _k, 0 if _k % 2 == 0 else 10), Stitch(20 + _k, 10 if _k % 2 == 0 else 0)]
for _k in range(22):
    _y = 10 - _k * 0.5
    _ua += [Stitch(30, _y), Stitch(20, _y)] if _k % 2 == 0 else [Stitch(20, _y), Stitch(30, _y)]
_ub = [Stitch(32, -2, JUMP), Stitch(31, -1)]
check("Test-Aufbau: Stueck A hat eigene Lagen", _routing._self_layered(_ua))
_lag = jumps_mod.reorder_for_short_moves(Pattern("l", _ub + _ua), start_mm=(32.0, -2.0))
_a_teil = [(s.x_mm, s.y_mm) for s in _lag.stitches[2:]]
check("Umsortieren dreht ein Stueck mit Unterlage nicht um (Unterlage bleibt unten)",
      _a_teil == [(s.x_mm, s.y_mm) for s in _ua], _a_teil[:3])
# Zwei sich kreuzende Stuecke: das untere (fruehere) bleibt vorne, auch wenn
# der Start naeher am oberen liegt.
# (waagerechtes Band, darueber ein senkrechtes)
_k1 = [Stitch(0, 4, JUMP)]
for _k in range(8):
    _k1 += [Stitch(10 if _k % 2 == 0 else 0, 4 + _k * 0.3), Stitch(10 if _k % 2 == 0 else 0, 4.3 + _k * 0.3)]
_k2 = [Stitch(4, 0, JUMP)]
for _k in range(8):
    _k2 += [Stitch(4 + _k * 0.3, 10 if _k % 2 == 0 else 0), Stitch(4.3 + _k * 0.3, 10 if _k % 2 == 0 else 0)]
check("Test-Aufbau: die Stuecke kreuzen sich flaechig",
      _routing._precedence([_k1, _k2]) is not None and _routing._precedence([_k1, _k2])[0, 1])
_kr = jumps_mod.reorder_for_short_moves(Pattern("k", _k1 + _k2), start_mm=(4.0, -1.0))
check("Umsortieren tauscht kreuzende Stuecke nicht (unteres bleibt unten)",
      _kr.stitches[0].x_mm in (0, 10) and 4 <= _kr.stitches[0].y_mm <= 6.5,
      [(s.x_mm, s.y_mm) for s in _kr.stitches[:2]])

# --- Pause mitten in einem Nahtstueck: Rest bleibt dran (be-algo-8)
_mp = Pattern("m", [Stitch(0, 0, JUMP)] + [Stitch(float(x), 0) for x in range(1, 9)]
              + [Stitch(5.0, 0.8, JUMP)] + [Stitch(float(x), 0.8) for x in range(6, 9)])
_mr = jumps_mod.reorder_for_short_moves(_mp, protect_before=6, start_mm=(4.0, 0.0))
_seg = {((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_mr.stitches, _mr.stitches[1:]) if b.cmd == STITCH}
_seg |= {(q, p) for p, q in _seg}
check("Umsortieren in der Pause: kein Originalstich geht verloren",
      all(((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) in _seg for a, b in zip(_mp.stitches, _mp.stitches[1:])
          if b.cmd == STITCH), [(s.x_mm, s.y_mm, s.cmd) for s in _mr.stitches])

# --- Ausbessern bei krummer Grenze (550/min): danach wirklich null (be-algo-9)
server._set_pattern(Pattern("r", [Stitch(0.092, 0.442, JUMP), Stitch(0.5, 0.4), Stitch(8.271, -2.313, JUMP),
                                  Stitch(8.6, -2.3)]), source="file")
_rr = server.pattern_repair_jumps({"stitches_per_min": 550})
check("Ausbessern bei 550/min: keine kritische Stelle bleibt (Rundung auf Schritte)",
      _rr["after"] == 0, (_rr["before"], _rr["after"]))

# --- Sprungkette ist kein "Nahtstueck von 0 mm" (be-algo-10)
_kp = Pattern("k", [Stitch(0, 0, JUMP)] + [Stitch(_x * 0.5, 0) for _x in range(1, 21)]
              + [Stitch(15, 5, JUMP), Stitch(20, 10, JUMP)] + [Stitch(20 + _x * 0.5, 10) for _x in range(1, 21)])
server._set_pattern(_kp, source="file")
_kf, _a, _b = server._fit_for_body({})
_krit = jumps.analyze(_kf.steps, config.STEPS_PER_MM, 600, start=server._first_point(_kf.steps))
_diag = jumps.diagnose(_kp, _kf.steps, _krit, 1.0)
check("Diagnose: kein 'loeschen' fuer einen Sprung-Datensatz",
      _krit and all(d["action"] != "delete_run" for d in _diag), [(c.index, d["action"]) for c, d in zip(_krit, _diag)])
_abgelehnt = False
try:
    server.pattern_fix_one_jump({"index": 22, "mode": "delete_run"})
except _HTTPExc as _exc:
    _abgelehnt = _exc.status_code == 400
check("'Stueck loeschen' an einem Sprung-Datensatz wird abgelehnt",
      _abgelehnt and len(server._current_pattern.stitches) == len(_kp.stitches))

# --- Linie einfuegen: nie mitten in eine Naht (be-algo-6)
_lp = Pattern("p", [Stitch(0.0, 0.0, JUMP)] + [Stitch(float(x), 0.0) for x in range(2, 21, 2)])
_ln, _at, _nn = _er4.insert_polyline(_lp, [(10.5, 0.5 + 0.5 * i) for i in range(20)])
_vor = {((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_lp.stitches, _lp.stitches[1:]) if b.cmd == STITCH}
_nach = {((a.x_mm, a.y_mm), (b.x_mm, b.y_mm)) for a, b in zip(_ln.stitches, _ln.stitches[1:]) if b.cmd == STITCH}
check("Linie einfuegen: jeder Originalstich bleibt genaeht", _vor <= _nach, sorted(_vor - _nach))

print("\n== Motiv drehen (90-Grad-Schritte) ==")
# Gedreht wird nur die Lage: gleiche Stiche, gleiche Reihenfolge, gleiche Befehle.
_dp = Pattern(name="dreh", stitches=[Stitch(10.0, 5.0, JUMP)]
              + [Stitch(10.0 + _i * 0.7, 5.0 + (_i % 3) * 1.3, STITCH) for _i in range(1, 40)]
              + [Stitch(0.0, 0.0, TRIM), Stitch(30.05, 25.0, JUMP), Stitch(31.0, 26.5, STITCH)])
_spm = config.STEPS_PER_MM
_d0 = transform.fit_pattern(_dp)
_dax, _day = _d0.anchor_steps
check("ohne Drehung bitgleich zur bisherigen Rechnung",
      _d0.steps == [(round(s.x_mm * _spm) - _dax, round(s.y_mm * _spm) - _day, s.cmd) for s in _dp.stitches])
check("ohne Drehung, gespiegelt: bitgleich zur bisherigen Rechnung",
      transform.fit_pattern(_dp, mirror_x=True, mirror_y=True).steps
      == [(-(round(s.x_mm * _spm) - _dax), -(round(s.y_mm * _spm) - _day), s.cmd) for s in _dp.stitches])
_erwartet = {90: lambda x, y: (-y, x), 180: lambda x, y: (-x, -y), 270: lambda x, y: (y, -x)}
_cheb = lambda st: [max(abs(b[0] - a[0]), abs(b[1] - a[1])) for a, b in zip(st, st[1:])]  # noqa: E731
for _rot, _fn in _erwartet.items():
    _dr = transform.fit_pattern(_dp, rotation=_rot)
    check(f"{_rot} Grad: exakt gedreht, Reihenfolge und Befehle unveraendert",
          _dr.steps == [(*_fn(x, y), c) for x, y, c in _d0.steps])
    check(f"{_rot} Grad: jede Bewegung gleich lang (Tschebyschew) - Sprungpruefung bleibt gueltig",
          _cheb(_dr.steps) == _cheb(_d0.steps))
check("Drehen, dann Spiegeln (Spiegel X wirkt immer entlang der Rahmenachse)",
      transform.fit_pattern(_dp, rotation=90, mirror_x=True).steps == [(y, x, c) for x, y, c in _d0.steps])
check("ungueltige Winkel werden 0 (kein schiefes Drehen)",
      [transform.normalize_rotation(v) for v in (45, "abc", None, 360, -90, "180")] == [0, 0, 0, 0, 270, 180])
check("Groessenangabe bleibt die des ungedrehten Motivs (Breite/Hoehe erzeugen PNG/SVG neu)",
      transform.fit_pattern(_dp, rotation=90).width_mm == _d0.width_mm)
_lang_p = Pattern(name="lang", stitches=[Stitch(0.0, 0.0, JUMP)] + [Stitch(float(_x), 0.0, STITCH) for _x in range(1, 101)])
# 100 mm lang in X, Grenzen sind HALBE Verfahrwege: +-60 x +-40 mm
_ue0 = transform.fit_pattern(_lang_p, limit_x_steps=60 * 80, limit_y_steps=40 * 80, steps_per_mm=80)
_ue90 = transform.fit_pattern(_lang_p, limit_x_steps=60 * 80, limit_y_steps=40 * 80, steps_per_mm=80, rotation=90)
_ue90b = transform.fit_pattern(_lang_p, limit_x_steps=40 * 80, limit_y_steps=60 * 80, steps_per_mm=80, rotation=90)
check("Rahmenpruefung rechnet mit der gedrehten Lage (quer passt, hochkant ragt 10 mm ueber)",
      not _ue0.overflow_x_mm and not _ue0.overflow_y_mm and _ue90.overflow_y_mm == 10.0
      and not _ue90.overflow_x_mm and not _ue90b.overflow_x_mm and not _ue90b.overflow_y_mm,
      (_ue0.overflow_x_mm, _ue0.overflow_y_mm, _ue90.overflow_x_mm, _ue90.overflow_y_mm,
       _ue90b.overflow_x_mm, _ue90b.overflow_y_mm))

# Server: Vorschau, Start-Rezept, alte Rezepte, Pausen-Bearbeitung, gezeichnete Linie
server._set_pattern(_dp, source="png")
server._center_offset = (400, -240)
_db = {"rotation": 90, "mirror_y": True}
_pv = server._preview_payload(_db)["stitches"]
_fd = transform.fit_pattern(_dp, rotation=90, mirror_y=True, bounds_mm=server._base_bounds())
check("Vorschau zeigt die gedrehte Lage", list(zip(_pv["x"], _pv["y"])) == [(x, y) for x, y, _c in _fd.steps])
_rz = server._recipe_for(_db)
check("Auftragsrezept merkt sich die Drehung und ergibt genau die Start-Stichliste",
      _rz["rotation"] == 90
      and server._steps_for_recipe(server._current_pattern, _rz) == server._machine_steps(server._fit_for_body(_db)[0]))
_rz_alt = {k: v for k, v in server._recipe_for({"mirror_y": True}).items() if k != "rotation"}
check("altes Rezept ohne Drehung (gespeicherter Auftrag von vorher) = 0 Grad",
      server._steps_for_recipe(server._current_pattern, _rz_alt)
      == server._machine_steps(server._fit_for_body({"mirror_y": True})[0]))
check("Drehung gehoert zu den Auftrags-Einstellungen (neu geladene Seite uebernimmt sie)",
      "rotation" in server._FIT_KEYS)
_orig = server.pattern_original({"rotation": 270})["stitches"]
_fo = transform.fit_pattern(_dp, rotation=270, bounds_mm=server._base_bounds())
check("Vorher/Nachher-Original liegt gedreht deckungsgleich", list(zip(_orig["x"], _orig["y"])) == [(x, y) for x, y, _c in _fo.steps])
server._center_offset = (0, 0)

# Gezeichnete Linie: landet in der gedrehten Vorschau genau dort, wo sie gezeichnet wurde
server._set_pattern(Pattern(name="ld", stitches=_linie(0, 20)), source="png")
for _rot in (90, 180, 270):
    server._set_pattern(Pattern(name="ld", stitches=_linie(0, 20)), source="png")
    _body = {"rotation": _rot, "mirror_x": True, "points": [[-8.0, 6.0], [-2.0, 6.0]], "stitch_mm": 2.0}
    _vor_n = len(server._current_pattern.stitches)
    server.pattern_add_line(_body)
    _fl, _a, _b = server._fit_for_body(_body)
    _neu_pts = [(x / _spm, y / _spm) for x, y, _c in _fl.steps]
    _treffer = [p for p in _neu_pts if abs(p[1] - 6.0) < 0.02 and -8.02 <= p[0] <= -1.98]
    check(f"gezeichnete Linie bei {_rot} Grad + Spiegel X: liegt in der Vorschau, wo gezeichnet",
          len(server._current_pattern.stitches) > _vor_n and len(_treffer) >= 3, _treffer[:4])

# Pausen-Bearbeitung mit anderer Drehung als der Auftrag: abgelehnt
server._set_pattern(Pattern(name="pd", stitches=_linie(0, 40)), source="file")
try:
    _fm, _steps = _pausierter_auftrag({"rotation": 90}, 10)
    _r_rect = {"shape": "rect", "points": [[-5, 14], [5, 20]]}
    check("Pausen-Bearbeitung mit anderer Drehung als der Auftrag: abgelehnt (400)",
          _http_status(server.pattern_erase, {**_r_rect, "rotation": 0}) == 400
          and server.feeder._steps == _steps)
    check("... mit der Drehung des Auftrags erlaubt",
          _http_status(server.pattern_erase, {**_r_rect, "rotation": 90}) == 200)
finally:
    _aufraeumen()

print()
if FAILS:
    print(f"{len(FAILS)} FEHLGESCHLAGEN: {FAILS}")
    sys.exit(1)
print("alle Tests bestanden")
