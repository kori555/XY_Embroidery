"""Konstanten, die mit embroidery_firmware.ino uebereinstimmen muessen."""

STEPS_PER_MM = 80.0  # siehe STEPS_PER_MM im .ino
BAUDRATE = 115200

# Wie viele Punkte wir dem Firmware-Ringpuffer (BUF_SIZE=32, 1 Slot Reserve)
# hoechstens vorauslegen. Klein genug, damit Pause/Stop zuegig reagieren.
MAX_BUFFER_AHEAD = 16

# Wie oft der Feeder-Thread hoechstens auf neue Nadel-Ereignisse wartet, bevor
# er erneut prueft, ob pausiert/gestoppt werden soll. Kleiner = reaktionsschneller,
# aber mehr Leerlauf-Wakeups.
EVENT_POLL_TIMEOUT = 0.2

# Vernaehstiche am Anfang und am Ende: zusaetzliche Nadelstiche auf DERSELBEN
# Position, ohne den Rahmen zu bewegen. Sie verknoten den Faden dort, sonst
# zieht er sich am Anfang wieder heraus und das Ende droeselt auf.
TIE_STITCHES = 3

# Wie breit ein Faden auf dem Stoff auftraegt. Bestimmt, wie viele parallele
# Naehte fuer eine gewuenschte Strichbreite noetig sind (Madeira 60 ist duenn).
THREAD_WIDTH_MM = 0.4
