"""Serielle Verbindung zur Stickmaschinen-Firmware (embroidery_firmware.ino).

Trennt zwei Arten von Zeilen, die die Firmware schickt:
  - Kommando-Antworten (READY, HOMED .., OK .., POS ..) -> synchron per
    command()/_wait_for() abgeholt.
  - unaufgeforderte Telemetrie (S/I/W/F), die durch Nadel-Ereignisse entsteht
    -> landet in events und wird vom StitchFeeder konsumiert.

Robustheit ist hier besonders wichtig: eine echte USB-Seriell-Verbindung
liefert gelegentlich Muell (Reset-Boot-Meldungen, abgeschnittene Zeilen beim
Verbindungsaufbau, Rauschen). Der Reader-Thread darf dabei NIE sterben - vorher
liess ein einziger nicht parsebarer Frame den Thread mit einer unbehandelten
Exception aussteigen, wonach die Verbindung von aussen betrachtet einfach
"eingefroren" wirkte (jeder Befehl lief in den vollen Timeout, ohne
erkennbaren Grund) statt einen klaren Fehler zu zeigen.
"""
from __future__ import annotations

import queue
import re
import threading
import time
from dataclasses import dataclass
from typing import Optional

import serial
import serial.tools.list_ports

from . import config

_ASYNC_RE = re.compile(r"^(S \d+ \d+|I \d+|W \S+|F|ERR MOVE_LIMIT)$")
_READ_POLL_S = 0.5  # wie oft _wait_for() zwischendurch auf einen toten Reader prueft


class MachineError(RuntimeError):
    pass


class NoHomeRunning(MachineError):
    """abort_home() ohne laufendes HOME - nichts wurde angefasst."""


@dataclass
class StitchEvent:
    kind: str  # "S" Stich ausgefuehrt, "I" Leerlauf, "W" Warnung, "F" Puffer voll,
    # "FAULT" Sicherheitsabbruch waehrend einer Bewegung (ERR MOVE_LIMIT)
    # "RESET" unaufgefordertes READY = Firmware hat neu gestartet
    period_ms: int = 0
    executed: int = 0
    warning: str = ""


class MachineLink:
    def __init__(self) -> None:
        self._ser: Optional[serial.Serial] = None
        self._reader: Optional[threading.Thread] = None
        self._stop = threading.Event()
        self._responses: "queue.Queue[str]" = queue.Queue()
        self.events: "queue.Queue[StitchEvent]" = queue.Queue()
        self._write_lock = threading.Lock()
        # command() = senden + auf DIE passende Antwort warten. Ohne Sperre
        # schnappten sich parallele Aufrufer (Sensor-Abfrage alle 300 ms, Jog,
        # enable() des Feeders) gegenseitig die Antworten weg und liefen beide
        # in den Timeout - obwohl der Rahmen laengst gefahren war.
        self._cmd_lock = threading.Lock()
        # Gesetzt durch ERR MOVE_LIMIT (Endsensor waehrend einer Fahrt) und
        # durch ein gescheitertes HOME, erst ein erfolgreiches HOME loescht es:
        # bis dahin ist die Position nicht verlaesslich, und JOG/CENTER werden
        # abgelehnt. (Nach einem abgebrochenen HOME steht der Zaehler der
        # Firmware auf dem Wert der Ausreisserfahrt - ein JOG von 1 mm baute
        # daraus ein absolutes Ziel quer ueber den ganzen Rahmen.)
        self.faulted = False
        # Vom Reader-Thread gesetzt, wenn die Verbindung unerwartet abgerissen
        # ist (USB gezogen, Port verschwunden). Getrennt von self._ser.is_open,
        # weil pyserial das bei einem Lesefehler nicht zuverlaessig zurueckstuft.
        self._read_error: Optional[str] = None
        # READY kommt beim Booten und als Antwort auf PING. Kommt es sonst,
        # hat der Arduino neu gestartet (Reset, Stromeinbruch): die Position
        # ist verloren. _ready_seen = Boot-READY dieser Verbindung schon da,
        # _ready_wanted = jemand wartet gerade auf ein READY (PING).
        self._ready_seen = False
        self._ready_wanted = False
        self.reset_detected = False
        # HOME abbrechen: die Firmware liest waehrend HOME keine Befehle (homeAll()
        # blockiert bis HOMED/ERR). Abbrechen geht deshalb nur ueber einen
        # Neustart des Arduino - derselbe DTR-Reset, der beim Verbinden ohnehin
        # passiert. _home_lock macht "HOME fertig?" und "Abbruch setzen"
        # gegeneinander atomar: sonst koennte ein gerade fertiges HOME als
        # gueltig gelten, waehrend der Arduino schon neu startet.
        self.homing = False
        self._home_abort = threading.Event()
        self._home_lock = threading.Lock()
        self._port: Optional[str] = None

    @staticmethod
    def list_ports() -> list[str]:
        return [p.device for p in serial.tools.list_ports.comports()]

    @property
    def connected(self) -> bool:
        if self._read_error is not None:
            return False
        return bool(self._ser and self._ser.is_open)

    def connect(self, port: str, baud: int = config.BAUDRATE, timeout: float = 5.0) -> None:
        if self.connected:
            self.disconnect()
        self._read_error = None
        try:
            self._ser = serial.Serial(port, baud, timeout=0.2)
        except serial.SerialException as exc:
            raise MachineError(f"Port {port} konnte nicht geoeffnet werden: {exc}") from exc
        self._port = port
        self._stop.clear()
        self._ready_seen = False
        self._reader = threading.Thread(target=self._read_loop, daemon=True)
        self._reader.start()
        try:
            # Arduino Uno resettet beim Oeffnen des Ports (DTR) -> auf Boot warten.
            self._wait_for("READY", timeout=timeout)
            self._ready_seen = True
            _drain_queue(self.events)   # Ereignisse einer frueheren Verbindung gelten nicht mehr
            self.faulted = False
            self.reset_detected = False
        except MachineError as exc:
            self.disconnect()
            raise MachineError(
                f"Firmware antwortet nicht mit READY auf {port}. Moegliche "
                "Ursachen: falscher Port/falsches Board gewaehlt, Firmware "
                "nicht (mehr) auf den Arduino geflasht, oder ein anderes "
                "Programm (z.B. Arduino-IDE-Serial-Monitor) haelt den Port "
                f"offen. ({exc})"
            ) from exc

    def disconnect(self) -> None:
        self._stop.set()
        if self._reader:
            self._reader.join(timeout=1.0)
        self._reader = None
        if self._ser is not None:
            try:
                self._ser.close()
            except (serial.SerialException, OSError):
                pass
        self._ser = None

    def _read_loop(self) -> None:
        buf = b""
        while not self._stop.is_set():
            try:
                chunk = self._ser.read(256)
            except (serial.SerialException, OSError) as exc:
                self._read_error = str(exc)
                break
            if not chunk:
                continue
            buf += chunk
            while b"\n" in buf:
                raw, buf = buf.split(b"\n", 1)
                try:
                    line = raw.decode(errors="replace").strip("\r\n").strip()
                except Exception:
                    continue
                if not line:
                    continue
                try:
                    self._dispatch(line)
                except Exception:
                    # Eine einzelne kaputte/unerwartete Zeile darf die
                    # Verbindung nie lahmlegen - einfach verwerfen und weiter.
                    continue

    def _dispatch(self, line: str) -> None:
        if _ASYNC_RE.match(line):
            ev = _parse_event(line)
            if ev is not None:
                if ev.kind == "FAULT":
                    self.faulted = True
                self.events.put(ev)
        else:
            if line == "READY" and self._ready_seen and not self._ready_wanted:
                # Neustart mitten in der Verbindung: der Feeder bricht vor dem
                # naechsten Punkt ab, Anfahren in der Pause wird abgelehnt.
                self.reset_detected = True
                self.events.put(StitchEvent(kind="RESET"))
            self._responses.put(line)

    def _wait_for(self, prefix: str, timeout: float,
                  abort: Optional[threading.Event] = None) -> str:
        deadline = time.time() + timeout
        while True:
            if abort is not None and abort.is_set():
                raise MachineError(f"Warten auf '{prefix}...' abgebrochen")
            if self._read_error is not None:
                raise MachineError(
                    f"Verbindung waehrend des Wartens auf '{prefix}...' verloren: "
                    f"{self._read_error}. Bitte neu verbinden."
                )
            remaining = deadline - time.time()
            if remaining <= 0:
                break
            try:
                line = self._responses.get(timeout=min(remaining, _READ_POLL_S))
            except queue.Empty:
                continue
            if line.startswith(prefix):
                return line
            if line.startswith("ERR"):
                raise MachineError(f"Firmware meldet: {line}")
        raise MachineError(f"Keine Antwort '{prefix}...' innerhalb {timeout}s erhalten")

    def send(self, cmd: str) -> None:
        if not self.connected:
            raise MachineError("Nicht verbunden")
        try:
            with self._write_lock:
                self._ser.write((cmd + "\n").encode())
        except (serial.SerialException, OSError) as exc:
            self._read_error = str(exc)
            raise MachineError(f"Senden fehlgeschlagen, Verbindung verloren: {exc}") from exc

    def command(self, cmd: str, expect_prefix: str, timeout: float = 30.0,
                abort: Optional[threading.Event] = None) -> str:
        fahrt = cmd.split()[0] in ("JOG", "CENTER")
        if fahrt and self.faulted:
            raise MachineError("Position unbekannt (Endsensor-Abbruch oder fehlgeschlagenes HOME) - "
                               "erst HOME ausfuehren.")
        if not self._cmd_lock.acquire(timeout=timeout):
            raise MachineError(f"Firmware ist mit einem anderen Befehl beschaeftigt ('{cmd}' nicht gesendet)")
        try:
            # Verspaetete Antworten frueherer Befehle (z.B. "OK STOP" der Pause,
            # die ohne Warten gesendet wird) verwerfen, sonst hielte man sie
            # hier faelschlich fuer die eigene.
            _drain_queue(self._responses)
            self.send(cmd)
            line = self._wait_for(expect_prefix, timeout, abort)
        finally:
            self._cmd_lock.release()
        if fahrt and self.faulted:
            # Die Firmware meldet trotz Endsensor "OK JOG"/"OK CENTER".
            raise MachineError("Ein Endsensor hat waehrend der Fahrt ausgeloest - erst HOME ausfuehren.")
        return line

    def ping(self) -> bool:
        self._ready_wanted = True
        try:
            self.command("PING", "READY", timeout=2.0)
            return True
        except MachineError:
            return False
        finally:
            self._ready_wanted = False

    def home(self) -> tuple[int, int]:
        with self._home_lock:
            self._home_abort.clear()
            self.homing = True
        fehler: Optional[MachineError] = None
        line = ""
        try:
            try:
                # Grosszuegig bemessen: ein voller Zyklus (4 Sensorsuchen + 2
                # Zentrierbewegungen) kann bei groesseren Rahmen (~300-400mm)
                # bei HOMING_SPEED=2000 Steps/s durchaus nahe an eine Minute
                # dauern - 60s waren hier schon knapp am Limit und rissen bei
                # kleinen Schwankungen ab, obwohl die Firmware selbst noch
                # laeuft (kein Hang, siehe HOMING_TIMEOUT_MS je Phase in der
                # .ino als eigentliches Sicherheitsnetz).
                line = self.command("HOME", "HOMED", timeout=150.0, abort=self._home_abort)
            except MachineError as exc:
                fehler = exc
        finally:
            with self._home_lock:
                abgebrochen = self._home_abort.is_set()
                self.homing = False
        if abgebrochen:
            # Auch wenn HOMED schon da war: abort_home() startet den Arduino neu,
            # die gemessene Lage gilt damit nicht.
            self.faulted = True
            raise MachineError("HOME abgebrochen. Der Arduino wird neu gestartet, die Motoren sind danach "
                               "aus. Vor dem Sticken HOME erneut ausfuehren.") from fehler
        try:
            if fehler is not None:
                raise fehler
            self.faulted = False
            self.reset_detected = False   # HOME schafft wieder eine verlaessliche Position
            _drain_queue(self.events)   # alte Endsensor-/W-FAST-Meldungen gelten nach HOME nicht mehr
        except MachineError as exc:
            # Abgebrochen, Zeitueberschreitung oder Verbindung weg: die Firmware
            # hat womoeglich schon einzelne Achsen genullt - die Position gilt
            # nicht mehr, Fahrten bleiben bis zum naechsten HOME gesperrt.
            self.faulted = True
            msg = str(exc)
            if "ERR HOMING" in msg:
                axis = msg.strip().split()[-1]
                raise MachineError(
                    f"Homing abgebrochen: Sensor {axis} hat innerhalb von 15s "
                    "nicht ausgeloest (Sicherheitsabbruch, Motor wurde "
                    f"angehalten, bevor er ueber den Anschlag faehrt). Pruefe "
                    f"Verkabelung und Polaritaet des Sensors {axis}."
                ) from exc
            raise
        parts = line.split()
        if len(parts) != 3:
            raise MachineError(f"Unerwartete HOMED-Antwort von der Firmware: {line!r}")
        try:
            return int(parts[1]), int(parts[2])
        except ValueError as exc:
            raise MachineError(f"Unerwartete HOMED-Antwort von der Firmware: {line!r}") from exc

    def abort_home(self, ready_timeout: float = 5.0) -> str:
        """Ein laufendes HOME abbrechen.

        Die Firmware liest waehrend HOME nichts von der seriellen Schnittstelle -
        ein Befehl kaeme erst nach dem Ende an. Abgebrochen wird deshalb ueber
        einen Neustart des Arduino (Auto-Reset ueber die DTR-Leitung, wie beim
        Verbinden und beim Hochladen der Firmware): Der Uno haelt dabei sofort
        an, nach dem Neustart schaltet setup() die Treiber aus. Danach gilt die
        Position nicht mehr, bis ein neues HOME gelaufen ist.

        Gibt zurueck, wie neu gestartet wurde ("dtr" oder "reconnect")."""
        with self._home_lock:
            if not self.homing:
                raise NoHomeRunning("Es laeuft gerade kein HOME.")
            self._home_abort.set()
        self.faulted = True
        # home() gibt die Befehlssperre spaetestens nach _READ_POLL_S frei. Erst
        # dann neu starten - sonst schnappte es sich das READY des Neustarts weg.
        # (Grosszuegig: eine Sensorabfrage kann sich dazwischen schieben und
        # bis zu ihrem eigenen Timeout warten, weil die Firmware noch homt.)
        if not self._cmd_lock.acquire(timeout=8.0):
            raise MachineError("Der Abbruch kam nicht durch. Bitte die Reset-Taste am Arduino druecken "
                               "oder das USB-Kabel ziehen.")
        try:
            return self._reset_board(ready_timeout)
        finally:
            self.faulted = True
            self._cmd_lock.release()

    def _reset_board(self, ready_timeout: float) -> str:
        """Arduino neu starten und auf sein READY warten. Aufrufer haelt _cmd_lock."""
        _drain_queue(self._responses)
        # Dieses READY ist bestellt - kein "unerwarteter Neustart" (siehe _dispatch).
        self._ready_wanted = True
        try:
            try:
                ser = self._ser
                # DTR kurz weg und wieder an: der Wechsel auf "an" zieht ueber den
                # Kondensator auf dem Uno kurz RESET nach unten.
                ser.dtr = False
                time.sleep(0.1)
                ser.dtr = True
                self._wait_for("READY", timeout=ready_timeout)
                return "dtr"
            except (MachineError, serial.SerialException, OSError, AttributeError,
                    ValueError, TypeError) as exc:
                erster = exc
            # Rueckfall: Port schliessen und neu oeffnen - genau der Weg, auf dem
            # der Uno beim Verbinden ohnehin neu startet.
            if not self._port:
                raise MachineError(f"Neustart des Arduino fehlgeschlagen ({erster}). Bitte die Reset-Taste "
                                   "druecken oder das USB-Kabel ziehen.")
            try:
                self.connect(self._port)
            except MachineError as exc:
                raise MachineError(f"Neustart des Arduino fehlgeschlagen ({exc}). Bitte die Reset-Taste "
                                   "druecken oder das USB-Kabel ziehen und neu verbinden.") from exc
            return "reconnect"
        finally:
            self._ready_wanted = False

    def center(self) -> None:
        self.command("CENTER", "OK CENTER", timeout=30.0)

    def jog(self, dx_steps: int, dy_steps: int) -> None:
        self.command(f"JOG {dx_steps} {dy_steps}", "OK JOG", timeout=10.0)

    def enable(self) -> None:
        self.command("ENABLE", "OK ENABLE")

    def disable(self) -> None:
        self.command("DISABLE", "OK DISABLE")

    def stop(self) -> None:
        self.command("STOP", "OK STOP")

    def move(self, x_steps: int, y_steps: int) -> None:
        # Kein Warten auf Antwort: MOVE puffert nur. "F" (Puffer voll) kommt,
        # falls ueberhaupt, asynchron ueber die events-Queue.
        self.send(f"MOVE {x_steps} {y_steps}")

    def status(self) -> tuple[int, int, int]:
        line = self.command("STATUS", "POS", timeout=5.0)
        parts = line.split()  # POS <x> <y> SPD <periodMs>
        if len(parts) < 5:
            raise MachineError(f"Unerwartete STATUS-Antwort von der Firmware: {line!r}")
        try:
            return int(parts[1]), int(parts[2]), int(parts[4])
        except ValueError as exc:
            raise MachineError(f"Unerwartete STATUS-Antwort von der Firmware: {line!r}") from exc

    def sensors(self) -> dict[str, int]:
        """Rohe Pin-Zustaende aller Hall-Sensoren + Nadelsensor (0/1), fuer die
        Sensor-Diagnose im Dashboard. Siehe SENSORS-Kommando in der .ino."""
        line = self.command("SENSORS", "SENSORS", timeout=2.0)
        result: dict[str, int] = {}
        for part in line.split()[1:]:
            if "=" not in part:
                continue
            key, _, value = part.partition("=")
            try:
                result[key] = int(value)
            except ValueError:
                continue
        return result


def _drain_queue(q) -> None:
    while True:
        try:
            q.get_nowait()
        except queue.Empty:
            return


def _parse_event(line: str) -> Optional[StitchEvent]:
    try:
        if line == "F":
            return StitchEvent(kind="F")
        if line == "ERR MOVE_LIMIT":
            return StitchEvent(kind="FAULT", warning="MOVE_LIMIT")
        if line.startswith("W"):
            return StitchEvent(kind="W", warning=line[2:])
        if line.startswith("S"):
            _, executed, period = line.split()
            return StitchEvent(kind="S", executed=int(executed), period_ms=int(period))
        _, period = line.split()  # "I <periodMs>"
        return StitchEvent(kind="I", period_ms=int(period))
    except (ValueError, IndexError):
        return None
