"""Faithful-enough emulation of embroidery_firmware.ino behind a fake pyserial
object, so the REAL MachineLink/StitchFeeder code can be driven against it.

Emulated details (see .ino line refs in comments):
  - UART at 115200 baud (11.52 bytes/ms) into a 64-byte Uno RX ring buffer;
    bytes arriving while the buffer is full are DROPPED (HardwareSerial).
  - loop(): readSerial() then needle handling (bufPop -> doMove -> "S").
  - doMove() blocks for max(|dx|,|dy|)/MOVE_SPEED seconds (MultiStepper, no
    accel) and does not read serial meanwhile.
  - BUF_SIZE 32 with one reserve slot -> 31 usable; overflow prints "F".
  - STOP clears buffer + disables motors; ENABLE/DISABLE; JOG/CENTER use
    doMove and print W FAST with the stale needle period.
  - optional endstop trip: doMove prints ERR MOVE_LIMIT, disables motors,
    returns; loop() STILL prints S (line 446-450) and keeps the buffer.
"""
from __future__ import annotations

import collections
import sys
import threading
import time

import os
sys.path.insert(0, os.environ.get("STITCH_ROOT", os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

MOVE_SPEED = 6000.0
BUF_SIZE = 32
RX_CAP = 64
BAUD_BYTES_PER_S = 11520.0


class FakeFirmware:
    def __init__(self, limit=(11535, 12147), period_ms=100, rx_cap=RX_CAP,
                 baud_bytes_per_s=BAUD_BYTES_PER_S, time_scale=1.0):
        self.limitX, self.limitY = limit
        self.period_ms = period_ms
        self.rx_cap = rx_cap
        self.bps = baud_bytes_per_s
        self.ts = time_scale  # <1 speeds everything up uniformly
        self.lock = threading.RLock()
        self.wire = collections.deque()     # bytes written by host, not yet on UART
        self.rx = collections.deque()       # Uno RX ring buffer (64)
        self.tx = bytearray()               # firmware -> host
        self.tx_cv = threading.Condition(self.lock)
        self.buf = collections.deque()      # stitch ring buffer
        self.x = 0; self.y = 0              # step counters (stepperX/Y.currentPosition)
        self.enabled = False
        self.needleFlag = False
        self.needlePeriodMs = 0
        self.needle_running = False
        self.executed = 0
        self.dropped = 0
        self.cmdbuf = bytearray()
        self.trip_at_move = None            # index of doMove call that trips an endstop
        self.move_calls = 0
        self.log = []                       # (kind, tx, ty, enabled, dist)
        self.lines_handled = []
        # HOME blockiert wie homeAll() (liest nichts). home_s: Dauer in s.
        # Ein Reset (DTR-Wechsel aus -> an, wie der Auto-Reset des Uno) bricht
        # es ab: Puffer leer, Treiber aus, Zaehler 0, nach boot_s "READY".
        self.home_s = 0.05
        self.boot_s = 0.3
        self.resets = 0
        self._reset_now = threading.Event()
        self._dtr = True
        self.dtr_works = True                # False: DTR-Wechsel bewirkt nichts (Rueckfall testen)
        self.running = True
        for fn in (self._uart, self._loop, self._needle):
            threading.Thread(target=fn, daemon=True).start()
        self.println("READY")

    # ---- fake pyserial side (used by MachineLink) ----
    is_open = True

    def write(self, data: bytes):
        with self.lock:
            self.wire.extend(data)
        return len(data)

    def read(self, n):
        deadline = time.time() + 0.2
        with self.tx_cv:
            while not self.tx and time.time() < deadline:
                self.tx_cv.wait(timeout=max(0.0, deadline - time.time()))
            out = bytes(self.tx[:n]); del self.tx[:n]
            return out

    def close(self):
        self.running = False

    @property
    def dtr(self):
        return self._dtr

    @dtr.setter
    def dtr(self, on):
        on = bool(on)
        if on and not self._dtr and self.dtr_works:
            self._reset_now.set()
            threading.Thread(target=self._reboot, daemon=True).start()
        self._dtr = on

    def _reboot(self):
        with self.lock:
            self.resets += 1
            self.buf.clear(); self.enabled = False; self.x = self.y = 0
            self.rx.clear(); self.cmdbuf = bytearray()
        time.sleep(self.boot_s * self.ts)
        self._reset_now.clear()
        self.println("READY")

    # ---- firmware side ----
    def println(self, s):
        with self.tx_cv:
            self.tx.extend((s + "\n").encode())
            self.tx_cv.notify_all()

    def _uart(self):
        per_byte = 1.0 / self.bps * self.ts
        while self.running:
            with self.lock:
                b = self.wire.popleft() if self.wire else None
                if b is not None:
                    if len(self.rx) >= self.rx_cap:
                        self.dropped += 1
                    else:
                        self.rx.append(b)
            if b is None:
                time.sleep(0.0005)
            else:
                time.sleep(per_byte)

    def _needle(self):
        while self.running:
            time.sleep(self.period_ms / 1000.0 * self.ts)
            if self.needle_running:
                with self.lock:
                    self.needlePeriodMs = self.period_ms
                    self.needleFlag = True

    def _read_serial(self):
        while True:
            with self.lock:
                if not self.rx:
                    return
                c = self.rx.popleft()
            if c in (10, 13):
                if self.cmdbuf:
                    line = self.cmdbuf.decode(errors="replace"); self.cmdbuf = bytearray()
                    self.handle(line)
            elif len(self.cmdbuf) < 39:
                self.cmdbuf.append(c)

    def _loop(self):
        while self.running:
            self._read_serial()
            fire = False
            with self.lock:
                if self.needleFlag:
                    self.needleFlag = False; fire = True
            if fire:
                if self.buf:
                    tx, ty = self.buf.popleft()
                    self.do_move(tx, ty, "needle")
                    self.executed += 1
                    self.println(f"S {self.executed} {self.needlePeriodMs}")
                else:
                    self.println(f"I {self.needlePeriodMs}")
            time.sleep(0.0002)

    def do_move(self, tx, ty, kind):
        clamped = False
        if tx > self.limitX: tx = self.limitX; clamped = True
        if tx < -self.limitX: tx = -self.limitX; clamped = True
        if ty > self.limitY: ty = self.limitY; clamped = True
        if ty < -self.limitY: ty = -self.limitY; clamped = True
        dist = max(abs(tx - self.x), abs(ty - self.y))
        dur = dist / MOVE_SPEED
        self.move_calls += 1
        tripped = self.trip_at_move is not None and self.move_calls >= self.trip_at_move
        if tripped:
            dur = dur / 2
        time.sleep(dur * self.ts)
        self.log.append((kind, tx, ty, self.enabled, dist))
        self.x, self.y = (tx, ty) if not tripped else ((self.x + tx) // 2, (self.y + ty) // 2)
        if tripped:
            self.enabled = False
            self.println("ERR MOVE_LIMIT")
            return
        if clamped:
            self.println("W BOUNDS")
        if self.needlePeriodMs > 0 and dur * 1000 * 2 > self.needlePeriodMs:
            self.println("W FAST")

    def handle(self, line):
        self.lines_handled.append(line)
        if line == "PING":
            self.println("READY")
        elif line == "CENTER":
            self.do_move(0, 0, "center"); self.println("OK CENTER")
        elif line.startswith("MOVE"):
            parts = line[4:].split()
            def atol(s):
                s2 = ""
                for i, ch in enumerate(s):
                    if ch.isdigit() or (i == 0 and ch in "+-"):
                        s2 += ch
                    else:
                        break
                try:
                    return int(s2)
                except ValueError:
                    return 0
            x = atol(parts[0]) if len(parts) > 0 else 0
            y = atol(parts[1]) if len(parts) > 1 else 0
            if len(self.buf) >= BUF_SIZE - 1:
                self.println("F")
            else:
                self.buf.append((x, y))
        elif line.startswith("JOG"):
            parts = line[3:].split()
            dx = int(parts[0]) if parts else 0
            dy = int(parts[1]) if len(parts) > 1 else 0
            self.do_move(self.x + dx, self.y + dy, "jog"); self.println("OK JOG")
        elif line == "ENABLE":
            self.enabled = True; self.println("OK ENABLE")
        elif line == "DISABLE":
            self.enabled = False; self.println("OK DISABLE")
        elif line == "STOP":
            self.buf.clear(); self.enabled = False; self.println("OK STOP")
        elif line == "STATUS":
            self.println(f"POS {self.x} {self.y} SPD {self.needlePeriodMs}")
        elif line == "SENSORS":
            self.println("SENSORS X_HOME=1 X_END=1 Y_HOME=1 Y_END=1 NEEDLE=1")
        elif line == "HOME":
            self.enabled = True
            if self._reset_now.wait(self.home_s * self.ts):
                return                        # Reset mitten im HOME: kein HOMED
            self.x = self.y = 0
            self.println(f"HOMED {self.limitX} {self.limitY}")
        elif line:
            self.println(f"ERR {line}")


def attach(link, fw):
    """Wire a MachineLink to the fake firmware without touching a real port."""
    link._ser = fw
    link._read_error = None
    link._stop.clear()
    link._ready_seen = False             # like connect(): the boot READY of this link is expected
    link._reader = threading.Thread(target=link._read_loop, daemon=True)
    link._reader.start()
    link._wait_for("READY", timeout=2.0)
    link._ready_seen = True              # what connect() does after the boot READY
    link.reset_detected = False
    return link
