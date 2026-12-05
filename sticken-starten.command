#!/usr/bin/env bash
# sticken-starten.command — startet beides: das Stick-Backend (steuert die Maschine)
# und das Stickprogramm (macht aus Bildern Stickdateien).
#
#   Doppelklick im Finder, oder im Terminal:  ./sticken-starten.command
#
#   Optionen:
#     --dashboard      das Backend-Dashboard auch dann öffnen, wenn das Backend schon lief
#     --kein-browser   nichts im Browser öffnen, nur starten und die Adressen anzeigen
#
# Die beiden Programme laufen getrennt und stören sich nicht:
#   Backend      http://127.0.0.1:8420   (Python, embroidery_backend/start.sh — unverändert)
#   Stickprogramm http://127.0.0.1:8421  (Java; weicht bis 8440 aus, nie auf 8420)
# Geöffnet wird im Standardbrowser (bei Brave/Chrome/Edge das Stickprogramm als eigenes
# App-Fenster). Das Stickprogramm läuft mit niedrigerer Priorität, damit Rechnen dort nie
# dem Backend Rechenzeit wegnimmt, während die Maschine stickt.
#
# Beenden: sticken-beenden.command

set -u

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BACKEND="$DIR/embroidery_backend"
PROGRAMM="$DIR/Stickprogramm2"
BACKEND_URL="http://127.0.0.1:8420"

dashboard=0
browser=1
for arg in "$@"; do
    case "$arg" in
        --dashboard) dashboard=1 ;;
        --kein-browser) browser=0 ;;
        -h|--help) awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"; exit 0 ;;
        *) echo "Unbekannte Option: $arg (siehe --help)" >&2; exit 2 ;;
    esac
done

fail() {
    echo
    echo "FEHLER: $*" >&2
    exit 1
}

# Antwortet das Backend? (liest nur den Zustand, ändert nichts)
backend_up() {
    [ "$(curl -s -m 2 -o /dev/null -w '%{http_code}' "$BACKEND_URL/api/feeder-status")" = "200" ]
}

# Adresse eines laufenden Stickprogramms (Ports 8421–8440), sonst leer.
stick_url() {
    local p
    for p in $(seq 8421 8440); do
        if curl -s -m 1 "http://127.0.0.1:$p/api/info" 2>/dev/null | grep -q '"app":"Stickprogramm"'; then
            echo "http://127.0.0.1:$p/"
            return 0
        fi
    done
    return 1
}

# Startet das Backend mit seinem eigenen start.sh. Ausnahme: start.sh aktiviert die .venv
# über den Pfad, unter dem sie angelegt wurde. Wurde der Ordner verschoben, zeigt der ins
# Leere, und „python3“ wäre das System-Python ohne fastapi. Dann startet dieses Skript das
# Backend genauso wie start.sh (server.log, .server.pid — stop.sh beendet es wie immer),
# nur direkt mit dem Python der .venv, das auch nach dem Verschieben funktioniert.
start_backend() {
    local saved
    saved="$(sed -n 's/^ *export VIRTUAL_ENV=//p' "$BACKEND/.venv/bin/activate" 2>/dev/null | head -1 | tr -d "'\"")"
    if [ -n "$saved" ] && [ "$saved" != "$BACKEND/.venv" ] && [ -x "$BACKEND/.venv/bin/python" ]; then
        echo "   Hinweis: Die .venv des Backends verweist noch auf den alten Ort"
        echo "            $saved"
        echo "            — gestartet wird deshalb direkt mit $BACKEND/.venv/bin/python."
        (cd "$BACKEND" && { nohup .venv/bin/python main.py >server.log 2>&1 & echo $! >.server.pid; })
    else
        (cd "$BACKEND" && ./start.sh)
    fi
}

# ------------------------------------------------------------------ Backend
echo "== Stick-Backend"
if backend_up; then
    echo "   läuft bereits: $BACKEND_URL"
    backend_new=0
else
    [ -x "$BACKEND/start.sh" ] || fail "$BACKEND/start.sh fehlt."
    start_backend || fail "Das Backend ließ sich nicht starten (siehe $BACKEND/server.log)."
    for _ in $(seq 1 40); do
        backend_up && break
        sleep 0.5
    done
    backend_up || fail "Das Backend antwortet nicht auf $BACKEND_URL (siehe $BACKEND/server.log)."
    echo "   gestartet: $BACKEND_URL"
    backend_new=1
fi

# ------------------------------------------------------------ Stickprogramm
echo "== Stickprogramm"
jar="$PROGRAMM/build/Stickprogramm.jar"
if [ ! -f "$jar" ] || [ -n "$(find "$PROGRAMM/src" -type f -newer "$jar" -print -quit)" ]; then
    echo "   wird gebaut (Quellen neuer als das Programm) …"
    (cd "$PROGRAMM" && ./build.sh >/dev/null) || fail "Bauen fehlgeschlagen — im Ordner Stickprogramm2 ./build.sh aufrufen und die Meldung ansehen."
fi

log="$PROGRAMM/build/stickprogramm.log"
if url="$(stick_url)"; then
    echo "   läuft bereits: $url"
    if [ "$browser" = 1 ]; then
        # Ein zweiter Start öffnet nur ein weiteres Fenster auf das laufende Programm.
        "$PROGRAMM/run.sh" >/dev/null 2>&1
    fi
else
    opts=()
    [ "$browser" = 1 ] || opts+=(--no-browser)
    # nice: niedrigere Priorität als das Backend. nohup: läuft weiter, wenn dieses
    # Terminalfenster zugeht; es beendet sich selbst 90 s nach dem letzten Fenster.
    nohup nice -n 10 "$PROGRAMM/run.sh" ${opts[@]+"${opts[@]}"} >"$log" 2>&1 &
    for _ in $(seq 1 60); do
        url="$(stick_url)" && break
        sleep 0.5
    done
    [ -n "${url:-}" ] || fail "Das Stickprogramm antwortet nicht (siehe $log)."
    echo "   gestartet: $url"
fi

# ---------------------------------------------------------------- Dashboard
# Nur bei frisch gestartetem Backend: Zwei offene Dashboard-Tabs zeigen womöglich
# verschiedene Muster, gestickt wird aber das, das das Backend gerade hält.
if [ "$browser" = 1 ] && { [ "$backend_new" = 1 ] || [ "$dashboard" = 1 ]; }; then
    open "$BACKEND_URL" || echo "   Bitte $BACKEND_URL von Hand öffnen."
fi

echo
echo "Fertig."
echo "   Maschine (Backend):  $BACKEND_URL"
echo "   Stickprogramm:       $url"
if [ "$browser" = 1 ] && [ "$backend_new" = 0 ] && [ "$dashboard" = 0 ]; then
    echo "   Das Dashboard war schon offen und wurde nicht noch einmal geöffnet"
    echo "   (sonst: ./sticken-starten.command --dashboard)."
fi
echo "   Beenden: sticken-beenden.command"
