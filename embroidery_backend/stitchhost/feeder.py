"""Nadel-getaktetes Ausliefern der Stiche an die Firmware.

Die Firmware nimmt selbst keine Zeitsteuerung vor - sie bewegt den Rahmen
genau einmal pro Nadel-oben-Ereignis (Hall-Sensor am Nadelrad der
Naehmaschine) und meldet danach "S <n> <periodMs>" bzw. bei leerem Puffer
"I <periodMs>". Dieser Feeder haelt nur den Firmware-Ringpuffer
(BUF_SIZE=32) gefuellt und reagiert auf diese Ereignisse. Er laeuft in
einem eigenen Thread, damit die Serverroutinen (Pause/Resume/Stop)
jederzeit reagieren koennen.

Wichtig: Es gibt KEINE elektrische Kopplung zur Naehmaschine selbst - die
Nadel dreht sich weiter, egal was die Firmware tut. "Pause" kann daher nur
den Rahmen anhalten (per STOP-Kommando den Firmware-Puffer sofort leeren),
nicht die Naehmaschine selbst - das muss der Bediener am Pedal tun.
"""
from __future__ import annotations

import queue
import threading
import time
from collections import deque
from dataclasses import dataclass, field
from enum import Enum, auto
from typing import Callable, Optional

from . import config
from .machine import MachineError, MachineLink, StitchEvent
from .pattern import COLOR_CHANGE, JUMP, STITCH, TRIM

MOVE_CREDIT = 3   # MOVE-Zeilen je Nadeltakt (~50 Byte < 64-Byte-Empfangspuffer des Uno)

# Laengste Nadelperiode, die als Messwert gilt (= 20 Stiche/min). Der erste
# Nadelstich nach einer Stillstandsphase meldet als "Periode" die ganze
# Stillstandszeit (z.B. 25 s) - die Sprungpruefung haette dann fast jede
# Bewegung fuer schaffbar gehalten.
MAX_PLAUSIBLE_PERIOD_MS = 3000

VERBINDUNG_WEG = ("Verbindung zur Firmware verloren (USB) - Stand gesichert. Naehmaschine anhalten, "
                  "neu verbinden, HOME, dann 'Auftrag fortsetzen'.")


class State(Enum):
    IDLE = auto()
    RUNNING = auto()
    PAUSED_MANUAL = auto()  # Nutzer hat pausiert
    PAUSED_COLOR = auto()  # Farbwechsel/Fadenschnitt noetig (Handeingriff)
    STOPPED = auto()
    DONE = auto()
    ERROR = auto()


@dataclass
class FeederStatus:
    state: State = State.IDLE
    total: int = 0
    sent: int = 0
    done: int = 0
    color_index: int = 0
    color_changes_total: int = 0
    period_ms: int = 0
    last_warning: str = ""
    warning_seq: int = 0
    message: str = ""
    x_mm: float = 0.0  # Position des zuletzt bestaetigt ausgefuehrten Stichs (0,0 = Center)
    y_mm: float = 0.0
    # Nicht leer = "Weiter" ist gesperrt, mit Begruendung: der Rahmen faehrt
    # gerade zur gewaehlten Stelle ("Anfahren") oder ist dort nicht angekommen.
    # Fortsetzen wuerde sonst den ganzen Reststrecke in EINEM Nadelstich fahren.
    resume_blocked: str = ""


class StitchFeeder:
    def __init__(self, machine: MachineLink, on_status: Optional[Callable[[FeederStatus], None]] = None):
        self.machine = machine
        self.on_status = on_status
        self.status = FeederStatus()
        self._steps: list[tuple[int, int, str]] = []
        self._idx = 0  # naechster noch nicht gesendeter Punkt
        # gesendet, aber noch nicht per "S" bestaetigt - als Deque (nicht nur
        # Zaehler), damit wir bei Pause/"F" exakt wissen, WELCHE Punkte erneut
        # gesendet werden muessen, und bei "S" die genaue Position kennen.
        self._pending: deque[tuple[int, int]] = deque()
        # SET = darf laufen, CLEAR = an dieser Stelle pausiert. Ein einzelnes
        # Event fuer Pause/Resume statt clear-dann-wait vermeidet die
        # Race-Condition, bei der ein resume() zwischen "state pruefen" und
        # "event clearen" verloren gehen koennte.
        self._run_event = threading.Event()
        self._run_event.set()
        # pause() sendet STOP sofort vom aufrufenden (Server-)Thread aus, um
        # den Rahmen ohne Verzoegerung anzuhalten. Das Zuruecksetzen von
        # _idx/_pending (Buchhaltung, welche Punkte die Firmware NICHT mehr
        # ausgefuehrt hat) darf aber nur der Feeder-Thread selbst machen
        # (single writer). _pause_pending signalisiert das als eigenes,
        # kantengetriggertes Event - unabhaengig von _run_event, damit ein
        # sehr schnelles resume() (noch bevor der Feeder-Thread reagiert
        # hat) das Rollback nicht verschluckt.
        self._pause_pending = threading.Event()
        self._abort = threading.Event()
        self._thread: Optional[threading.Thread] = None
        # Gesetzt, solange der Feeder-Thread wirklich in der Pause-Warteschleife
        # steht und die Stichliste garantiert nicht anfasst. Nur dann darf sie
        # von aussen ausgetauscht werden (siehe replace_steps).
        self._paused_ack = threading.Event()
        # Der Uno hat 64 Byte Empfangspuffer und liest waehrend einer Bewegung
        # (doMove) nichts - ein Schwall von 16 MOVE-Zeilen (~250 Byte) nach
        # Start/Weiter konnte ueberlaufen: verlorene oder verstuemmelte Ziele.
        # Deshalb hoechstens MOVE_CREDIT Zeilen je Nadeltakt (nach S/I wieder).
        self._credit = MOVE_CREDIT
        # Stichzaehler der Firmware ("S <n>") zaehlt seit dem Einschalten nur
        # hoch: faellt er, hat der Arduino neu gestartet; springt er um mehr
        # als 1, ist eine S-Zeile verloren gegangen.
        self._fw_executed: Optional[int] = None
        self._leer_trotz_pending = 0
        # Macht "Stelle festlegen" (seek) und "Weiter" (resume) gegeneinander
        # atomar: sonst koennte ein "Weiter" genau zwischen Pruefung und
        # Sperre eines Anfahrens durchrutschen.
        self._seek_lock = threading.Lock()
        # Macht "MOVE senden + Buchhaltung" (Feeder-Thread) und "STOP senden +
        # Pause/Abbruch vormerken" (pause/stop aus dem Server-Thread) gegen-
        # einander atomar. Sonst konnte ein schon beschlossenes MOVE NACH dem
        # STOP der Pause ankommen: die Firmware puffert es, der Host nimmt es
        # trotzdem zurueck - beim Fortsetzen doppelt bzw. vom falschen Ort aus.
        self._tx_lock = threading.Lock()
        # Gesetzt von fail(): der Auftrag endet mit genau diesem Fehler (und
        # bleibt damit fuer die Wiederaufnahme gesichert).
        self._fail_reason: Optional[str] = None

    def load(self, steps: list[tuple[int, int, str]], start_idx: int = 0) -> None:
        """Laedt eine Stichliste. start_idx > 0 setzt einen bereits erledigten
        Auftrag fort (siehe Job-Persistenz in server.py) - alles davor gilt
        als ausgefuehrt, ohne erneut an die Firmware gesendet zu werden."""
        if self._thread and self._thread.is_alive():
            # Der alte Thread liefe sonst mit der neuen Liste weiter (und
            # setzte den frischen Status beim Beenden auf STOPPED).
            raise RuntimeError("Vorheriger Auftrag laeuft noch - erst stoppen")
        self._steps = steps
        self._idx = start_idx
        self._pending.clear()
        head = steps[:start_idx]
        self.status = FeederStatus(
            state=State.IDLE,
            total=sum(1 for _, _, c in steps if c in (STITCH, JUMP)),
            done=sum(1 for _, _, c in head if c in (STITCH, JUMP)),
            sent=sum(1 for _, _, c in head if c in (STITCH, JUMP)),
            color_index=sum(1 for _, _, c in head if c == COLOR_CHANGE),
            color_changes_total=sum(1 for _, _, c in steps if c == COLOR_CHANGE),
        )
        self._emit()

    @property
    def editable(self) -> bool:
        """Darf die Stichliste gerade von aussen veraendert werden?

        Nur im Leerlauf oder in einer bestaetigten Pause: dann steht der
        Feeder-Thread nachweislich in der Warteschleife und liest weder
        _steps noch _idx.
        """
        if self.status.state in (State.IDLE, State.DONE, State.STOPPED, State.ERROR):
            return True
        return self.status.state in (State.PAUSED_MANUAL, State.PAUSED_COLOR) and self._paused_ack.is_set()

    def replace_steps(self, steps: list[tuple[int, int, str]]) -> None:
        """Tauscht die Stichliste waehrend einer Pause aus.

        Der bereits ausgefuehrte Anfang muss unveraendert bleiben - sonst
        setzte der Feeder an _idx in einer ANDEREN Liste fort (weiter
        Nadelweg, uebersprungene Teile). Das wird hier geprueft (ValueError),
        nicht nur dem Aufrufer ueberlassen. Der Fortschrittszaehler _idx
        bleibt deshalb gueltig, lediglich die Gesamtzahlen werden neu bestimmt.
        """
        with self._seek_lock:
            if not self.editable:
                raise RuntimeError("Stichliste laesst sich nur im Leerlauf oder in einer Pause aendern")
            if self.status.state in (State.PAUSED_MANUAL, State.PAUSED_COLOR):
                ri = self.resume_index
                if list(steps[:ri]) != list(self._steps[:ri]):
                    raise ValueError("Die neue Stichliste passt nicht zum bereits genaehten Teil des Auftrags")
            self._steps = steps
            self.status.total = sum(1 for _, _, c in steps if c in (STITCH, JUMP))
            self.status.color_changes_total = sum(1 for _, _, c in steps if c == COLOR_CHANGE)
        self._emit()

    def busy(self) -> bool:
        """Fuehrt ein (nicht gerade abgebrochener) Auftrag den Rahmen - laufend
        oder pausiert? Dann darf ihn niemand von Hand bewegen."""
        return (self.status.state in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR)
                and not self._abort.is_set())

    @property
    def resume_index(self) -> int:
        """Wie viele Eintraege der Stichliste sicher abgeschlossen sind (fuer
        Job-Persistenz/Wiederaufnahme nach Absturz). Punkte, die schon
        gesendet aber noch nicht von der Firmware bestaetigt wurden
        (_pending), zaehlen NICHT mit - dieselbe Rollback-Logik wie bei
        Pause, siehe _pause_for()."""
        return self._idx - len(self._pending)

    def start(self) -> None:
        if self._thread and self._thread.is_alive():
            # Frueher still ignoriert: der alte Thread beendete sich kurz danach
            # und setzte den NEUEN Auftrag auf STOPPED ("Neu starten" tat nichts).
            raise RuntimeError("Vorheriger Auftrag laeuft noch")
        if getattr(self.machine, "reset_detected", False):
            # Firmware hat seit dem letzten HOME neu gestartet: ihr Zaehler
            # steht irgendwo, jeder Punkt landete im falschen Koordinatensystem.
            raise RuntimeError("Firmware hat neu gestartet (Reset/Stromeinbruch) - Position verloren. "
                               "Erst HOME ausfuehren.")
        self._abort.clear()
        # Eine Pause-Anforderung des VORIGEN Auftrags (Pause und Stop kurz
        # hintereinander) darf den neuen nicht treffen: sie liess ihn sonst
        # einen Punkt ohne STOP zuruecknehmen und doppelt senden.
        self._pause_pending.clear()
        self._paused_ack.clear()
        self._fail_reason = None
        self._run_event.set()
        self._credit = MOVE_CREDIT
        self._fw_executed = None
        self._leer_trotz_pending = 0
        self.status.state = State.RUNNING
        self._emit()
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def pause(self) -> None:
        with self._tx_lock:
            if self.status.state != State.RUNNING or self._abort.is_set():
                return
            self.status.state = State.PAUSED_MANUAL
            self.status.message = "Rahmen gestoppt - Naehmaschine bitte manuell anhalten"
            # Erst vormerken, dann STOP - beides unter _tx_lock: der Feeder-
            # Thread sendet danach garantiert kein MOVE mehr (siehe _run).
            self._pause_pending.set()
            self._run_event.clear()
            # Sofort senden (nicht erst auf den Feeder-Thread warten): raeumt
            # den Firmware-Puffer, damit der Rahmen wirklich augenblicklich
            # stehen bleibt, auch wenn noch Punkte vorausgesendet waren.
            # send() statt stop() (nicht auf "OK STOP" warten): das laeuft im
            # HTTP-Request-Thread von /api/pause - ein blockierendes Warten
            # dort wuerde den ganzen Request (und damit den Pause-Button in
            # der Oberflaeche) verzoegern, falls die Firmware gerade in einer
            # laufenden Bewegung steckt. Die serielle Verbindung ist FIFO,
            # STOP wird trotzdem vor jedem spaeteren Befehl verarbeitet.
            if self.machine.connected:
                self._safe_send("STOP")
        self._emit()

    def steps_snapshot(self) -> list[tuple[int, int, str]]:
        """Kopie der geladenen Stichliste - fuer Aufrufer, die eine Position
        daraus ablesen wollen, ohne die laufende Liste anzufassen."""
        return list(self._steps)

    @property
    def next_stitch(self) -> int:
        """Nummer des Stichs, den der naechste Nadelstich naeht (ab 1).

        Gezaehlt wird wie in der Stichanzeige (status.done): Nadelereignisse,
        also STITCH und JUMP samt Vernaehstichen - Farbwechsel und TRIM nicht."""
        return 1 + sum(1 for _x, _y, c in self._steps[:self.resume_index] if c in (STITCH, JUMP))

    def stitch_index(self, stitch_no: int) -> int:
        """Listenindex des stitch_no-ten Nadelereignisses (1 = erster Stich)."""
        n = 0
        for i, (_x, _y, c) in enumerate(self._steps):
            if c in (STITCH, JUMP):
                n += 1
                if n == stitch_no:
                    return i
        raise ValueError(f"Stich {stitch_no} gibt es nicht - erlaubt ist 1 bis {n}")

    def seek(self, stitch_no: int) -> int:
        """In der Pause festlegen, bei welchem Stich es weitergeht.

        Der haeufigste Handgriff beim Sticken ueberhaupt: der Faden reisst,
        und die letzten Stiche sind zwar gefahren, aber ohne Faden im Stoff.
        Rueckwaerts naeht genau dieses Stueck noch einmal, vorwaerts
        ueberspringt Stiche. Danach gilt alles vor stitch_no als genaeht, und
        der naechste Nadelstich trifft genau diesen Stich.

        Farbwechsel und TRIM davor gelten als erledigt, der Farbzaehler wird
        aus der Liste neu bestimmt. Frueher blieb er beim Zurueckspulen
        stehen - ueber einen Farbwechsel hinweg zeigte er dann eine Farbe zu
        viel.

        Rueckgabe ist der neue Listenindex. Der Aufrufer muss den Rahmen
        dorthin fahren und danach frame_arrived() bzw. frame_failed() melden
        (server.py). Bis dahin ist "Weiter" gesperrt - sonst naehte der
        naechste Nadelstich vom alten Ort aus in einem Zug zum Ziel.
        """
        with self._seek_lock:
            if (self.status.state not in (State.PAUSED_MANUAL, State.PAUSED_COLOR)
                    or not self._paused_ack.is_set() or self._run_event.is_set()):
                raise RuntimeError("Zurueckspulen geht nur im pausierten Zustand")
            stitch_no = int(stitch_no)
            ziel = self.stitch_index(stitch_no)
            alt = self._idx
            # Grund der laufenden Farbwechsel-/TRIM-Pause (der Befehl steht
            # direkt vor _idx) - gilt weiter, solange das Ziel dahinter liegt.
            ursache = None
            if self.status.state == State.PAUSED_COLOR and alt > 0 and self._steps[alt - 1][2] in (COLOR_CHANGE, TRIM):
                if ziel >= alt:
                    ursache = self._steps[alt - 1][2]
            # Vorwaerts uebersprungene Fadenschnitte: der Sprung selbst faehrt
            # jetzt das Anfahren, der Faden muss trotzdem ab.
            uebersprungen = any(c == TRIM for _x, _y, c in self._steps[alt:ziel])
            self._idx = ziel
            self._pending.clear()
            self.status.done = stitch_no - 1
            self.status.sent = self.status.done
            self.status.color_index = sum(1 for _x, _y, c in self._steps[:ziel] if c == COLOR_CHANGE)
            # Positionsanzeige erst nach bestaetigter Fahrt umstellen (frame_arrived).
            self.status.resume_blocked = f"Rahmen faehrt zu Stich {stitch_no} - kurz warten."
            teile = [f"Weiter ab Stich {stitch_no}"]
            if ursache == COLOR_CHANGE:
                teile.insert(0, "Garnfarbe wechseln")
            # Das Anfahren bringt den Rahmen genau auf das Ziel - die weiten
            # Wege DANACH (Spruenge nach einem TRIM) faehrt aber wieder jeder
            # Nadelstich in einem Zug. Frueher verschwand dieser Hinweis.
            n = self._weite_wege_ab(ziel)
            if n:
                teile.append(f"nach 'Weiter' die ersten {n + 1} Stiche langsam von Hand (weiter Weg)")
            if ursache == TRIM or uebersprungen:
                teile.append("Faden danach abschneiden" + (" (Fadenschnitt uebersprungen)" if uebersprungen else ""))
            self.status.message = " - ".join(teile)
            self._emit()
            return ziel

    def frame_arrived(self) -> None:
        """Der Aufrufer hat den Rahmen erfolgreich zum Ziel des letzten seek()
        gefahren: Position anzeigen und "Weiter" freigeben."""
        with self._seek_lock:
            if 0 <= self._idx < len(self._steps):
                x, y, _c = self._steps[self._idx]
                self.status.x_mm = x / config.STEPS_PER_MM
                self.status.y_mm = y / config.STEPS_PER_MM
            self.status.resume_blocked = ""
            self._emit()

    def frame_failed(self, grund: str) -> None:
        """Die Fahrt zum Ziel ist gescheitert: der Rahmen steht irgendwo
        dazwischen. "Weiter" bleibt gesperrt, bis ein erneutes Anfahren
        klappt (oder Stop)."""
        with self._seek_lock:
            self.status.resume_blocked = grund
            self.status.message = grund
            self._emit()

    def rewind(self, stitches: int) -> int:
        """Um n Stiche zurueck (siehe seek)."""
        return self.seek(max(1, self.next_stitch - max(0, int(stitches))))

    def resume(self) -> None:
        with self._seek_lock:
            if self.status.resume_blocked and self.status.state in (State.PAUSED_MANUAL, State.PAUSED_COLOR):
                raise RuntimeError(self.status.resume_blocked)
            self._run_event.set()

    def stop(self, wait: float = 0.0) -> None:
        """wait > 0: bis zu so viele Sekunden warten, bis der Feeder-Thread
        wirklich beendet ist - wer danach einen neuen Auftrag laedt, muss das."""
        with self._tx_lock:
            self._abort.set()
            self._run_event.set()  # falls pausiert: Thread aufwecken, damit er sich beenden kann
            if self.machine.connected:
                self._safe_send("STOP")
        self.join(wait)

    def join(self, wait: float) -> None:
        """Bis zu wait Sekunden auf das Ende des Feeder-Threads warten."""
        t = self._thread
        if wait and t is not None and t is not threading.current_thread():
            t.join(timeout=wait)

    def fail(self, reason: str, wait: float = 0.0) -> bool:
        """Den laufenden oder pausierten Auftrag mit einem Fehler beenden.

        Fuer Ereignisse ausserhalb des Feeders, nach denen die Position
        verloren ist - neu verbinden (der Uno startet dabei neu), Verbindung
        trennen. Anders als stop() bleibt der Stand gesichert (ERROR statt
        STOPPED), "Auftrag fortsetzen" nach HOME geht also weiter.
        Rueckgabe: ob ein Auftrag betroffen war."""
        with self._tx_lock:
            if (self.status.state not in (State.RUNNING, State.PAUSED_MANUAL, State.PAUSED_COLOR)
                    or self._abort.is_set()):
                return False
            if self.machine.connected:
                self._safe_send("STOP")   # Restpuffer der Firmware darf nicht mehr fahren
            self._fail_reason = reason
            self.status.state = State.ERROR
            self.status.message = reason
            self.status.resume_blocked = ""
            self._abort.set()
            self._run_event.set()
        self._emit()
        self.join(wait)
        return True

    def _safe_send(self, cmd: str) -> None:
        """Fire-and-forget senden, ohne auf Antwort zu warten - fuer Pause/Stop,
        die aus dem HTTP-Request-Thread heraus sofort zurueckkehren muessen.
        Verbindungsfehler hier duerfen den aufrufenden Endpunkt nicht crashen."""
        try:
            self.machine.send(cmd)
        except Exception:
            pass

    def _emit(self) -> None:
        if self.on_status:
            self.on_status(self.status)

    def _run(self) -> None:
        try:
            # Altlasten verwerfen: W FAST von JOG/CENTER (bewertet mit einer alten
            # Nadelperiode), S/I des vorigen Auftrags. Nur ein Endsensor-Fehler
            # und ein Firmware-Neustart (seit dem letzten HOME/Verbinden) gelten
            # weiter - frueher wurde RESET hier verworfen, und der Auftrag lief
            # im verlorenen Koordinatensystem los.
            while True:
                try:
                    ev = self.machine.events.get_nowait()
                except queue.Empty:
                    break
                if ev.kind in ("FAULT", "RESET"):
                    self._apply_event(ev)
            while not self._abort.is_set():
                if self._idx >= len(self._steps) and not self._pending:
                    self.status.state = State.DONE
                    self._emit()
                    return

                if self._idx < len(self._steps):
                    x, y, cmd = self._steps[self._idx]
                    if cmd in (COLOR_CHANGE, TRIM):
                        if self._pending:
                            self._wait_pending_drained()
                            if self._abort.is_set():
                                return
                        # Kam waehrend des Wartens eine Pause, hat STOP den
                        # Firmware-Puffer geleert - _pending leert sich nie mehr.
                        # Dann NICHT hier weiter, sondern unten wie jede Pause
                        # abwickeln (Rollback); danach kommt die Schleife wieder
                        # an diesem Befehl vorbei. (Frueher: Haenger, nur Stop half.)
                        if not self._pause_pending.is_set():
                            self._idx += 1
                            if cmd == COLOR_CHANGE:
                                # Nur echte Farbwechsel zaehlen - eine TRIM-Pause
                                # ist keine neue Farbe (load() zaehlt genauso).
                                self.status.color_index += 1
                            # Nach einem TRIM folgt ein Sprung zum naechsten Teil.
                            # Der Rahmen faehrt ihn erst beim naechsten Nadelstich -
                            # und zwar in EINEM Zug, also langsam von Hand kurbeln.
                            # Nach einem Farbwechsel gilt dasselbe, falls die neue
                            # Farbe weit entfernt beginnt.
                            n = self._weite_wege()
                            von_hand = "den ersten Stich" if n <= 1 else f"die ersten {n} Stiche"
                            if cmd == COLOR_CHANGE:
                                meldung = "Garnfarbe wechseln" + (
                                    f" - danach {von_hand} langsam von Hand (weiter Weg)" if n else "")
                            else:
                                meldung = ("Sprung: Maschine anhalten (Nadel oben), nach 'Weiter' "
                                           f"{von_hand} langsam von Hand, Faden danach abschneiden")
                            self._pause_for(State.PAUSED_COLOR, meldung)
                            if self._abort.is_set():
                                return
                            continue

                    elif len(self._pending) < config.MAX_BUFFER_AHEAD and self._credit > 0:
                        with self._tx_lock:
                            # Erst HIER (unter der Sperre) entscheiden: eine Pause
                            # oder ein Stop, die seit dem letzten Durchlauf kamen,
                            # haben ihr STOP schon gesendet - ein MOVE danach
                            # wuerde die Firmware puffern, der Host aber zuruecknehmen.
                            if not (self._pause_pending.is_set() or self._abort.is_set()):
                                self._credit -= 1
                                self.machine.move(x, y)
                                self._idx += 1
                                self._pending.append((x, y))
                                self.status.sent += 1

                self._drain_events(
                    block=(len(self._pending) >= config.MAX_BUFFER_AHEAD or self._credit <= 0
                           or self._idx >= len(self._steps))
                )

                if self._pause_pending.is_set():
                    # Muss IMMER laufen, sobald pause() STOP gesendet hat -
                    # unabhaengig davon, ob resume() zwischenzeitlich schon
                    # kam. Sonst bliebe die Buchhaltung (_idx/_pending)
                    # dauerhaft aus dem Takt mit dem (von der Firmware schon
                    # verworfenen) Puffer.
                    #
                    # Das Warten auf resume() + machine.enable() gehoert
                    # bewusst MIT in diesen kantengetriggerten Block statt in
                    # einen separaten "if not self._run_event.is_set()"-Check:
                    # ein sehr schnelles resume() (bevor der Thread hier
                    # ankommt) wuerde _run_event schon wieder gesetzt haben -
                    # ein reiner Level-Check haette das dann komplett
                    # uebersprungen und NIE machine.enable() aufgerufen,
                    # obwohl pause() die Motoren per STOP abgeschaltet hatte
                    # (Motoren blieben dann dauerhaft aus, obwohl der Feeder
                    # weiter "laeuft" und neue Punkte sendet).
                    with self._tx_lock:
                        self._pause_pending.clear()
                        if self._pending:
                            self._idx -= len(self._pending)
                            self._pending.clear()
                    self._emit()
                    # Ab hier ruehrt dieser Thread die Stichliste nicht mehr an,
                    # sie darf jetzt von aussen bearbeitet werden.
                    self._paused_ack.set()
                    self._warte_in_pause()
                    self._paused_ack.clear()
                    if self._abort.is_set():
                        return
                    self._pausenmeldungen_abarbeiten()
                    if self._abort.is_set():
                        return
                    if self.machine.connected:
                        self.machine.enable()
                    self._credit = MOVE_CREDIT
                    self._leer_trotz_pending = 0
                    self.status.state = State.RUNNING
                    self.status.message = ""
                    self._emit()
        except Exception as exc:  # Naehmaschine soll nicht "einfach stehen bleiben" ohne Meldung
            self._paused_ack.clear()
            # Gepufferte Punkte duerfen nach dem Fehler nicht weiterfahren
            # (frueher lief der Rest des Firmware-Puffers bei jedem Nadelstich
            # noch ab, auch nach einem erneuten HOME).
            if self.machine.connected:
                self._safe_send("STOP")
            self.status.state = State.ERROR
            self.status.message = self._fail_reason or str(exc)
            self._emit()
        finally:
            if self._fail_reason and self.status.state != State.ERROR:
                self.status.state = State.ERROR
                self.status.message = self._fail_reason
                self._emit()
            elif self._abort.is_set() and self.status.state not in (State.DONE, State.ERROR):
                self.status.state = State.STOPPED
                self._emit()

    def _warte_in_pause(self) -> None:
        """Auf Weiter/Stop warten. Reisst dabei die USB-Verbindung ab, endet
        der Auftrag mit Fehler (Stand gesichert) - ein spaeteres Neu-Verbinden
        startet den Uno neu, die Position ist dann ohnehin verloren."""
        while not self._run_event.is_set() and not self._abort.is_set():
            if not self.machine.connected:
                raise MachineError(VERBINDUNG_WEG)
            self._run_event.wait(timeout=config.EVENT_POLL_TIMEOUT)

    def _pause_for(self, state: State, message: str = "") -> None:
        with self._tx_lock:
            if self._abort.is_set():
                return
            self.status.state = state
            if message:
                self.status.message = message
            if self._pending or self._pause_pending.is_set():
                # Firmware-Puffer wurde (von pause()) bereits geleert bzw. wird
                # hier zur Sicherheit geleert -> diese Punkte sind NICHT
                # ausgefuehrt worden und muessen beim Fortsetzen neu gesendet
                # werden.
                self._idx -= len(self._pending)
                self._pending.clear()
                if self.machine.connected:
                    self._safe_send("STOP")
            # Eine gleichzeitig angeforderte Pause ist mit DIESER Pause
            # erledigt. Blieb das Flag stehen, nahm der naechste Durchlauf nach
            # "Weiter" frisch gesendete Punkte ohne STOP zurueck und schickte
            # sie doppelt.
            self._pause_pending.clear()
            self._run_event.clear()
        self._emit()
        self._paused_ack.set()   # Stichliste ist jetzt von aussen bearbeitbar
        self._warte_in_pause()
        self._paused_ack.clear()
        if not self._abort.is_set():
            self._pausenmeldungen_abarbeiten()
        if not self._abort.is_set():
            if self.machine.connected:
                self.machine.enable()
            self._credit = MOVE_CREDIT
            self._leer_trotz_pending = 0
            self.status.state = State.RUNNING
            self.status.message = ""
            self._emit()

    def _pausenmeldungen_abarbeiten(self) -> None:
        """Nach "Weiter", VOR dem ersten neuen Punkt: alles abarbeiten, was die
        Firmware waehrend der Pause gemeldet hat.

        In der Pause laeuft die Nadel oft weiter - man dreht am Handrad, um die
        Nadel hochzustellen oder neu einzufaedeln, oder die Maschine steht nicht
        sofort. Jeder Nadelstich mit leerem Puffer meldet "I". Frueher blieben
        diese Meldungen liegen und wurden erst gelesen, als der erste Punkt
        schon unterwegs war: drei davon galten als "Firmware hat gesendete
        Punkte verloren", und der Auftrag brach mit Fehler ab. Jetzt ist noch
        nichts unterwegs, die Waechter schlagen also nicht an - ein Endsensor-
        Fehler oder ein Firmware-Neustart waehrend der Pause wird trotzdem
        erkannt."""
        self._drain_events(block=False)

    def _weite_wege(self, grenze_mm: float = 2.0) -> int:
        """Wie viele weite Wege folgen direkt auf die Pause?

        Jeder wird beim naechsten Nadelstich in EINEM Zug gefahren - ueber etwa
        2 mm hinaus muss man dafuer langsam von Hand kurbeln. Bei ungerouteten
        DST-Dateien folgen einem TRIM oft 3-8 Sprungdatensaetze hintereinander."""
        vor = next(((x, y) for x, y, c in reversed(self._steps[:max(0, self._idx - 1)])
                    if c in (STITCH, JUMP)), None)
        return self._weite_wege_zaehlen(vor, self._idx, grenze_mm)

    def _weite_wege_ab(self, ziel: int, grenze_mm: float = 2.0) -> int:
        """Wie _weite_wege, aber der Rahmen steht schon auf Stich ziel (nach
        dem Anfahren): gezaehlt werden die weiten Wege danach."""
        if not 0 <= ziel < len(self._steps):
            return 0
        x, y, _c = self._steps[ziel]
        return self._weite_wege_zaehlen((x, y), ziel + 1, grenze_mm)

    def _weite_wege_zaehlen(self, vor, ab: int, grenze_mm: float) -> int:
        grenze = grenze_mm * config.STEPS_PER_MM
        n = 0
        for x, y, c in self._steps[ab:]:
            if c not in (STITCH, JUMP):
                break
            if vor is not None and max(abs(x - vor[0]), abs(y - vor[1])) <= grenze:
                break
            n += 1
            vor = (x, y)
        return n

    def _wait_pending_drained(self) -> None:
        while self._pending and not self._abort.is_set() and not self._pause_pending.is_set():
            self._drain_events(block=True)

    def _drain_events(self, block: bool) -> None:
        if not self.machine.connected and not self._abort.is_set():
            # Im eingeschwungenen Zustand (Puffer voll) sendet der Feeder
            # nichts, nur move() haette einen Verbindungsfehler bemerkt - ein
            # gezogenes USB-Kabel liess den Auftrag sonst endlos "laufen".
            raise MachineError(VERBINDUNG_WEG)
        try:
            ev = self.machine.events.get(timeout=config.EVENT_POLL_TIMEOUT if block else 0.0)
        except queue.Empty:
            return
        self._apply_event(ev)
        while True:
            try:
                ev = self.machine.events.get_nowait()
            except queue.Empty:
                return
            self._apply_event(ev)

    def _apply_event(self, ev: StitchEvent) -> None:
        if ev.kind == "S":
            self._leer_trotz_pending = 0
            if self._fw_executed is not None and ev.executed <= self._fw_executed:
                raise RuntimeError("Firmware hat neu gestartet (Reset/Stromeinbruch): Puffer und Position "
                                   "verloren. Naehmaschine anhalten, HOME, dann Auftrag fortsetzen.")
            # "S <n>" ist kumulativ: ging eine S-Zeile verloren, holt die naechste sie nach.
            n = 1 if self._fw_executed is None else ev.executed - self._fw_executed
            self._fw_executed = ev.executed
            # Nur tatsaechlich offene Punkte zaehlen: ein "S", das erst nach der
            # Pause fuer eine schon zurueckgenommene Fahrt eintrifft, gehoert
            # zu keinem Punkt mehr - der wird ohnehin erneut gesendet (0 mm).
            # Frueher lief der Zaehler dadurch um eins vor (61/60 am Ende),
            # und "Weiter ab Stich" war gegenueber der Anzeige verschoben.
            fertig = min(n, len(self._pending))
            for _ in range(fertig):
                x, y = self._pending.popleft()
                self.status.x_mm = x / config.STEPS_PER_MM
                self.status.y_mm = y / config.STEPS_PER_MM
            self.status.done += fertig
            self._periode_merken(ev.period_ms)
            self._credit = MOVE_CREDIT
        elif ev.kind == "I":
            self._periode_merken(ev.period_ms)
            self._credit = MOVE_CREDIT
            if self._pending and not self._pause_pending.is_set():
                # Nadeltakt ohne Punkt, obwohl welche gesendet sind: kommt einmal
                # vor (Zeile noch unterwegs), dreimal hintereinander heisst die
                # Firmware hat sie verloren (Reset/Uebertragungsfehler).
                self._leer_trotz_pending += 1
                if self._leer_trotz_pending >= 3:
                    raise RuntimeError("Firmware hat gesendete Punkte verloren (Reset oder "
                                       "Uebertragungsfehler). Naehmaschine anhalten, HOME, dann "
                                       "Auftrag fortsetzen.")
        elif ev.kind == "RESET":
            # Unaufgefordertes READY: der Arduino hat neu gebootet (z.B. in der
            # Pause). Positionszaehler und Puffer sind weg - vor dem ersten
            # neuen Punkt abbrechen, statt erst nach einem Stich am S-Zaehler
            # zu merken, dass alles im falschen Koordinatensystem lief.
            raise RuntimeError("Firmware hat neu gestartet (Reset/Stromeinbruch): Puffer und Position "
                               "verloren. Naehmaschine anhalten, HOME, dann Auftrag fortsetzen.")
        elif ev.kind == "W":
            self.status.last_warning = ev.warning
            self.status.warning_seq += 1
        elif ev.kind == "F":
            # Firmware-Ringpuffer war voll: den zuletzt gesendeten Punkt als
            # nicht angekommen behandeln, damit er im naechsten Durchlauf
            # erneut geschickt wird. Bei MAX_BUFFER_AHEAD < BUF_SIZE sollte
            # das praktisch nie noetig sein - reine Absicherung.
            if self._pending:
                self._pending.pop()
                self._idx -= 1
                self.status.sent -= 1
            time.sleep(0.05)
        elif ev.kind == "FAULT":
            # Firmware hat waehrend einer Bewegung einen Endsensor erkannt
            # (ERR MOVE_LIMIT) - der Positionszaehler ist jetzt nicht mehr
            # vertrauenswuerdig (typischerweise verlorene Schritte). Motoren
            # sind firmwareseitig schon aus. Kein automatisches Weiterlaufen -
            # erst ein neues HOME schafft wieder eine verlaessliche Basis.
            self.status.state = State.ERROR
            self.status.message = (
                "Sicherheitsabbruch: Ein Endsensor hat waehrend der Bewegung "
                "ausgeloest, obwohl er das nicht sollte (Positionszaehler war "
                "nicht mehr verlaesslich - z.B. durch verlorene Schritte). "
                "Motoren sind aus. Bitte HOME erneut ausfuehren."
            )
            # Rest-Puffer der Firmware verwerfen - sonst fuehre er beim
            # naechsten ENABLE (jeder Jog/Center/Goto) noch los.
            self._safe_send("STOP")
            self._abort.set()
        self._emit()

    def _periode_merken(self, period_ms: int) -> None:
        """Nur plausible Nadelperioden uebernehmen (siehe MAX_PLAUSIBLE_PERIOD_MS);
        sonst gilt der vorige Messwert weiter."""
        if 0 < period_ms <= MAX_PLAUSIBLE_PERIOD_MS:
            self.status.period_ms = period_ms
