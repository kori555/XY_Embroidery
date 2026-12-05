#!/usr/bin/env bash
# run.sh — startet das Stickprogramm (macOS / Linux).
#
#   ./run.sh                                       öffnet die Oberfläche im Browser
#   ./run.sh --no-browser --stay                   nur der Server (Adresse wird angezeigt)
#   ./run.sh --cli bild.png muster.dst --width 60  rechnet ohne Oberfläche
#   ./run.sh --help                                zeigt alle Optionen

set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
jar="$root/build/Stickprogramm.jar"

if [ ! -f "$jar" ]; then
    echo "Stickprogramm.jar fehlt — das Projekt wurde noch nicht gebaut."
    echo "Baue es mit:  ./build.sh"
    exit 1
fi

# Java finden (JDK oder JRE, mindestens 21). Reihenfolge wie in build.sh.
java_major() {
    "$1" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -n 1
}
usable_java() {
    local v
    [ -x "$1" ] || return 1
    v="$(java_major "$1")"
    [ -n "$v" ] && [ "$v" -ge 21 ]
}
find_java() {
    local home
    if [ -n "${JAVA_HOME:-}" ] && usable_java "$JAVA_HOME/bin/java"; then
        echo "$JAVA_HOME/bin/java"; return 0
    fi
    for home in "$HOME"/.local/jdk/*/Contents/Home "$HOME"/.local/jdk/*; do
        usable_java "$home/bin/java" && { echo "$home/bin/java"; return 0; }
    done
    if [ -x /usr/libexec/java_home ]; then
        home="$(/usr/libexec/java_home -v 21+ 2>/dev/null || true)"
        [ -n "$home" ] && usable_java "$home/bin/java" && { echo "$home/bin/java"; return 0; }
    fi
    if command -v java >/dev/null 2>&1 && usable_java "$(command -v java)"; then
        command -v java; return 0
    fi
    return 1
}

if ! java_bin="$(find_java)"; then
    echo "FEHLER: Es wurde keine Java-Laufzeit 21 (oder neuer) gefunden." >&2
    exit 1
fi

# Der Server braucht keine Grafik: headless und UIElement verhindern ein Dock-Symbol unter
# macOS (die Oberfläche läuft im Browser). UTF-8, sonst werden Umlaute zu Fragezeichen.
# G1PeriodicGCInterval/HeapFreeRatio: nach einer großen Planung gibt die JVM den Speicher
# binnen einer halben Minute an das System zurück (gemessen 1060 → 174 MB), statt ihn zu
# behalten — wichtig, wenn daneben das Stick-Backend läuft.
exec "$java_bin" -Dfile.encoding=UTF-8 -Dapple.awt.UIElement=true -Djava.awt.headless=true \
    -XX:+UseG1GC -XX:G1PeriodicGCInterval=15000 -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 \
    -jar "$jar" "$@"
