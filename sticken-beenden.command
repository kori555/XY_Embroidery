#!/usr/bin/env bash
# sticken-beenden.command — beendet das Stickprogramm und das Stick-Backend.
#
#   Doppelklick im Finder, oder im Terminal:  ./sticken-beenden.command
#
#   Optionen:
#     --nur-stickprogramm   das Backend weiterlaufen lassen
#     --force               das Backend auch beenden, wenn gerade ein Stickauftrag läuft
#
# Läuft an der Maschine gerade ein Auftrag (auch pausiert, etwa für einen
# Farbwechsel), bleibt das Backend ohne --force an — sonst bräche der Auftrag ab.

set -u

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BACKEND="$DIR/embroidery_backend"
BACKEND_URL="http://127.0.0.1:8420"

force=0
backend=1
for arg in "$@"; do
    case "$arg" in
        --force) force=1 ;;
        --nur-stickprogramm) backend=0 ;;
        -h|--help) awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"; exit 0 ;;
        *) echo "Unbekannte Option: $arg (siehe --help)" >&2; exit 2 ;;
    esac
done

# ------------------------------------------------------------ Stickprogramm
echo "== Stickprogramm"
stopped=0
for p in $(seq 8421 8440); do
    if curl -s -m 1 "http://127.0.0.1:$p/api/info" 2>/dev/null | grep -q '"app":"Stickprogramm"'; then
        curl -s -m 5 -X POST -H "X-Stick: 1" "http://127.0.0.1:$p/api/quit" >/dev/null
        echo "   beendet (Port $p)"
        stopped=1
    fi
done
[ "$stopped" = 1 ] || echo "   lief nicht"

# ------------------------------------------------------------------ Backend
[ "$backend" = 1 ] || exit 0
echo "== Stick-Backend"
status="$(curl -s -m 2 "$BACKEND_URL/api/feeder-status" 2>/dev/null)"
rc=$?
if [ -z "$status" ] && [ "$rc" != 7 ]; then
    # Keine Antwort, aber auch nicht "Verbindung abgelehnt" (rc 7): das Backend
    # läuft vermutlich und ist nur beschäftigt. Früher galt das als "lief nicht"
    # und es wurde beendet - auch mitten in einem Stickauftrag.
    status="$(curl -s -m 10 "$BACKEND_URL/api/feeder-status" 2>/dev/null)"
    rc=$?
fi
if [ -z "$status" ]; then
    if [ "$rc" = 7 ]; then
        echo "   lief nicht"
        # Eine verwaiste PID-Datei räumt stop.sh selbst auf.
        [ -f "$BACKEND/.server.pid" ] && (cd "$BACKEND" && ./stop.sh)
        exit 0
    fi
    if [ "$force" = 0 ]; then
        echo "   NICHT beendet: Das Backend antwortet nicht (beschäftigt? curl-Fehler $rc)."
        echo "   Womöglich läuft gerade ein Stickauftrag. Bewusst beenden: ./sticken-beenden.command --force"
        exit 1
    fi
    echo "   antwortet nicht (curl-Fehler $rc) — wird wegen --force trotzdem beendet."
    [ -f "$BACKEND/.server.pid" ] && (cd "$BACKEND" && ./stop.sh)
    exit 0
fi
state="$(printf '%s' "$status" | grep -o '"state": *"[A-Z_]*"' | sed 's/.*"\([A-Z_]*\)"$/\1/')"
case "$state" in
    RUNNING|PAUSED_MANUAL|PAUSED_COLOR)
        if [ "$force" = 0 ]; then
            echo "   NICHT beendet: An der Maschine läuft gerade ein Stickauftrag (Zustand $state)."
            echo "   Erst im Dashboard stoppen — oder bewusst: ./sticken-beenden.command --force"
            exit 1
        fi
        echo "   Auftrag läuft (Zustand $state) — wird wegen --force trotzdem beendet."
        ;;
esac
(cd "$BACKEND" && ./stop.sh)
