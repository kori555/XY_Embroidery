#!/usr/bin/env bash
# build.sh — übersetzt das Stickprogramm und packt build/Stickprogramm.jar (macOS / Linux).
#
# Gegenstück zu build.ps1 unter Windows. Keine Bibliotheken, kein Maven/Gradle: ein JDK 21
# genügt. Die Weboberfläche (src/main/resources/web) kommt mit ins JAR.
#
# Aufruf:  ./build.sh          Programm bauen
#          ./build.sh test     zusätzlich alle Tests übersetzen und ausführen

set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
src="$root/src/main/java"
res="$root/src/main/resources"
tests="$root/src/test/java"
classes="$root/build/classes"
test_classes="$root/build/test-classes"
jar_path="$root/build/Stickprogramm.jar"

mode="${1:-}"
if [ "$mode" != "" ] && [ "$mode" != "test" ]; then
    echo "Aufruf: ./build.sh [test]" >&2
    exit 2
fi

# JDK finden. Reihenfolge: JAVA_HOME, ein lokal entpacktes JDK unter ~/.local/jdk,
# /usr/libexec/java_home (macOS), dann der PATH. Unter macOS ist /usr/bin/javac nur eine
# Weiterleitung, die ohne installiertes JDK abbricht — deshalb zählt nur ein Compiler, der
# wirklich läuft und mindestens Version 21 meldet.
jdk_major() {
    "$1/javac" -version 2>&1 | sed -n 's/^javac \([0-9][0-9]*\).*/\1/p'
}
usable_jdk() {
    local v
    [ -x "$1/javac" ] && [ -x "$1/jar" ] || return 1
    v="$(jdk_major "$1")"
    [ -n "$v" ] && [ "$v" -ge 21 ]
}
find_jdk() {
    local home
    if [ -n "${JAVA_HOME:-}" ] && usable_jdk "$JAVA_HOME/bin"; then
        echo "$JAVA_HOME/bin"; return 0
    fi
    for home in "$HOME"/.local/jdk/*/Contents/Home "$HOME"/.local/jdk/*; do
        usable_jdk "$home/bin" && { echo "$home/bin"; return 0; }
    done
    if [ -x /usr/libexec/java_home ]; then
        home="$(/usr/libexec/java_home -v 21+ 2>/dev/null || true)"
        [ -n "$home" ] && usable_jdk "$home/bin" && { echo "$home/bin"; return 0; }
    fi
    if command -v javac >/dev/null 2>&1; then
        home="$(dirname "$(command -v javac)")"
        usable_jdk "$home" && { echo "$home"; return 0; }
    fi
    return 1
}

if ! jdk_bin="$(find_jdk)"; then
    echo "FEHLER: Es wurde kein JDK 21 (oder neuer) gefunden." >&2
    echo "Installiere eines oder setze JAVA_HOME auf das JDK-Verzeichnis." >&2
    exit 1
fi
echo "[..]   JDK: $jdk_bin"

# Gleiche Warnstufe wie beim Entwickeln: jede Warnung ist ein Hinweis auf einen Fehler.
javac_opts=(-encoding UTF-8 -Xlint:all -Xlint:-this-escape -Xlint:-serial)

# Quelldateien als Argumentdatei (in Anführungszeichen, falls der Pfad Leerzeichen enthält).
list_sources() {
    find "$1" -name '*.java' | sed 's/.*/"&"/' > "$2"
    wc -l < "$2" | tr -d ' '
}

# ------------------------------------------------------------------ Übersetzen
rm -rf "$classes"
mkdir -p "$classes"
count="$(list_sources "$src" "$root/build/sources.txt")"
echo "[..]   Übersetze $count Quelldateien ..."
"$jdk_bin/javac" "${javac_opts[@]}" -d "$classes" @"$root/build/sources.txt"
if [ -d "$res" ]; then
    cp -R "$res/." "$classes/"
fi

# ----------------------------------------------------------------------- Packen
"$jdk_bin/jar" --create --file "$jar_path" --main-class stick.App -C "$classes" .
echo "[ok]   build/Stickprogramm.jar ($(( $(wc -c < "$jar_path") / 1024 )) KB)"

# ------------------------------------------------------------------------ Tests
if [ "$mode" = "test" ]; then
    rm -rf "$test_classes"
    mkdir -p "$test_classes"
    count="$(list_sources "$tests" "$root/build/test-sources.txt")"
    echo "[..]   Übersetze $count Testdateien ..."
    "$jdk_bin/javac" "${javac_opts[@]}" -cp "$classes" -d "$test_classes" @"$root/build/test-sources.txt"
    echo "[..]   Tests laufen ..."
    # Die Tests lesen samples/ relativ zum Projektordner.
    cd "$root"
    exec "$jdk_bin/java" -Xmx6g -Djava.awt.headless=true -cp "$classes:$test_classes" \
        stick.testkit.TestRunner "$test_classes"
fi

echo
echo "Starten:"
echo "  ./run.sh                                       (Oberfläche im Browser)"
echo "  ./run.sh --cli bild.png muster.dst --width 80  (Kommandozeile)"
