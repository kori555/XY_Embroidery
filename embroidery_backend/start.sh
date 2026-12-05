#!/usr/bin/env bash
# Startet das Stickmaschinen-Dashboard im Hintergrund.
# Aufruf: ./start.sh [--port 8420] [weitere main.py-Argumente]
set -e
cd "$(dirname "$0")"

if [ ! -d .venv ]; then
  echo "Kein .venv gefunden - bitte zuerst einrichten:"
  echo "  python3 -m venv .venv && source .venv/bin/activate && pip install -r requirements.txt"
  exit 1
fi

PIDFILE=".server.pid"

# Gehoert die PID wirklich zu DIESEM Backend? Nach einem Neustart des Macs
# kann die alte Nummer laengst einem anderen Programm gehoeren - "kill -0"
# allein hielt das fuer den laufenden Server (Start verweigert, stop.sh
# beendete das fremde Programm).
is_backend() {
  ps -p "$1" -o command= 2>/dev/null | grep -q "main.py" || return 1
  if command -v lsof >/dev/null 2>&1; then
    lsof -a -p "$1" -d cwd -Fn 2>/dev/null | grep -qx "n$(pwd -P)" || return 1
  fi
  return 0
}

if [ -f "$PIDFILE" ]; then
  OLDPID="$(cat "$PIDFILE")"
  if kill -0 "$OLDPID" 2>/dev/null && is_backend "$OLDPID"; then
    echo "Server laeuft bereits (PID $OLDPID). Zum Neustarten erst ./stop.sh ausfuehren."
    exit 0
  fi
  echo "Verwaiste PID-Datei entfernt (PID $OLDPID gehoert nicht zu diesem Server)."
  rm -f "$PIDFILE"
fi

# Direkt das Python der .venv aufrufen statt "source .venv/bin/activate":
# activate enthaelt den absoluten Pfad, unter dem die .venv angelegt wurde.
# Nach dem Verschieben des Projektordners zeigte er ins Leere, und "python3"
# war dann das System-Python ohne fastapi. .venv/bin/python findet seine
# Pakete dagegen relativ zu sich selbst - das uebersteht jedes Verschieben.
nohup .venv/bin/python main.py "$@" > server.log 2>&1 &
echo $! > "$PIDFILE"

sleep 1
if kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
  echo "Server gestartet (PID $(cat "$PIDFILE"))."
  echo "Dashboard: http://127.0.0.1:8420"
  echo "Log: server.log  (Stoppen mit ./stop.sh)"
else
  echo "Server konnte nicht gestartet werden - siehe server.log:"
  tail -n 20 server.log
  rm -f "$PIDFILE"
  exit 1
fi
