#!/usr/bin/env bash
# Stoppt das im Hintergrund laufende Stickmaschinen-Dashboard (siehe start.sh).
cd "$(dirname "$0")"

PIDFILE=".server.pid"
if [ ! -f "$PIDFILE" ]; then
  echo "Kein laufender Server bekannt (keine $PIDFILE gefunden)."
  exit 0
fi

# Gehoert die PID wirklich zu DIESEM Backend? (siehe start.sh) Eine alte
# PID-Datei nach einem Neustart des Macs zeigt sonst womoeglich auf ein
# fremdes Programm - das wurde dann per SIGKILL beendet.
is_backend() {
  ps -p "$1" -o command= 2>/dev/null | grep -q "main.py" || return 1
  if command -v lsof >/dev/null 2>&1; then
    lsof -a -p "$1" -d cwd -Fn 2>/dev/null | grep -qx "n$(pwd -P)" || return 1
  fi
  return 0
}

PID=$(cat "$PIDFILE")
if kill -0 "$PID" 2>/dev/null && ! is_backend "$PID"; then
  echo "Verwaiste PID-Datei entfernt (PID $PID gehoert nicht zu diesem Server) - nichts beendet."
  rm -f "$PIDFILE"
  exit 0
fi
if kill -0 "$PID" 2>/dev/null; then
  kill "$PID"
  # SIGTERM allein reicht nicht immer: uvicorns Graceful-Shutdown kann bei
  # offenen WebSocket-Verbindungen (z.B. ein noch offener Browser-Tab)
  # haengen bleiben ("Waiting for background tasks to complete") und den
  # Prozess dauerhaft am Leben lassen, obwohl das Skript "gestoppt" meldet -
  # das hat zuvor verwaiste Prozesse hinterlassen, die spaeter den seriellen
  # Port blockiert haben. Deshalb hier aktiv nachpruefen und noetigenfalls
  # hart nachfassen.
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    kill -0 "$PID" 2>/dev/null || break
    sleep 0.3
  done
  if kill -0 "$PID" 2>/dev/null; then
    echo "Server (PID $PID) reagiert nicht auf SIGTERM, beende hart (SIGKILL)."
    kill -9 "$PID" 2>/dev/null
  else
    echo "Server (PID $PID) gestoppt."
  fi
else
  echo "Prozess $PID laeuft nicht mehr."
fi
rm -f "$PIDFILE"
