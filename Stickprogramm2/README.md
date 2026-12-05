# Stickprogramm

Macht aus einem Bild eine Stickdatei für die selbstgebaute Stickmaschine
(Haushaltsnähmaschine mit X/Y-Rahmen): Bild öffnen oder ein Bildschirmfoto einfügen,
Größe in Millimetern wählen, Farben und Sticharten prüfen, den Stickablauf ansehen,
als DST speichern.

Die Maschine kann die Nadel **nicht heben** und hat **keine Fadenschere**. Jeder Punkt
der Datei wird genäht, auch ein „Sprung“. Deshalb plant das Programm jede Farbe als
einen durchgehenden Faden, legt die Verbindungen unter Flächen, die erst danach
gestickt werden, und hält jede Rahmenbewegung unter der Grenze der Maschine
(3,5 mm je Stich bei 600 Stichen/min). Wo eine sichtbare Verbindung länger als 10 mm
würde, setzt es stattdessen eine Schneide-Pause mit Vernähstichen.

Version 3 ist eine Neuentwicklung in reinem Java 21, **ohne fremde Bibliotheken**.
PEmbroider und Processing sind nicht mehr dabei. Die Oberfläche läuft im Browser,
gerechnet wird lokal.

*(Bild „Oberfläche: Drache, 120 mm, drei Garnfarben“ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

Falls du nur eine Zeile liest:

> **Die Dateien enthalten keine Sprünge mehr.** Gemessen an 14 Prüfbildern, wie das
> Backend sie liest: vorher 723 Bewegungen über 3,75 mm mit voller Geschwindigkeit und
> 41 ungewollte Schneide-Pausen, jetzt 0 und 0 — kein Stich über 3,5 mm. Zahlen und
> Messbedingungen: [docs/05-messungen.md](docs/05-messungen.md).

## Schnellstart

**macOS / Linux**

```bash
./build.sh && ./run.sh
```

**Windows** (PowerShell im Projektordner)

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
.\run.ps1
```

Danach genügt ein Doppelklick auf `StickConverter.bat` (startet ohne Konsolenfenster).

## Was beim Start passiert

1. Ein kleiner Webserver startet **nur auf diesem Rechner** (127.0.0.1, Port 8421,
   sonst der nächste freie bis 8440). Er ist aus dem Netz nicht erreichbar.
2. Die Oberfläche öffnet sich in deinem **Standardbrowser**. Ist er Chromium-basiert
   (Brave, Chrome, Edge, Vivaldi), als eigenes App-Fenster ohne Adressleiste, sonst als
   Tab. Der Browser wird nie als zweite Instanz gestartet — die würde alte Tabs
   wiederherstellen, etwa ein altes Dashboard des Stick-Backends.
3. Läuft das Programm schon, öffnet sich nur ein weiteres Fenster darauf. Jedes Fenster
   kann ein eigenes Bild bearbeiten.
4. Schließt du das letzte Fenster, beendet sich der Server nach 90 Sekunden von selbst
   (ohne Lebenszeichen der Seite nach 3 Minuten ohnehin).

| Option | Wirkung |
|---|---|
| `--no-browser` | nur den Server starten, die Adresse wird angezeigt |
| `--port <n>` | genau diesen Port benutzen |
| `--stay` | nicht von selbst beenden |
| `--data <ordner>` | Profile und gesicherte Einstellungen dort statt in `~/.stickprogramm` |

Die Oberfläche ist mit Chrome getestet (Brave nutzt dieselbe Technik). Sie braucht
aktuelle Browserfunktionen; Safari und Firefox in aktueller Version sollten gehen, sind
aber nicht geprüft.

**Zusammen mit dem Stick-Backend:** Im Arbeitsordner darüber (`~/Desktop/Projekte/sticken`) startet
`sticken-starten.command` beides — Backend (Port 8420) und Stickprogramm (8421) — und
öffnet sie im Standardbrowser; `sticken-beenden.command` beendet beides (das Backend
nicht, solange an der Maschine ein Auftrag läuft). Das Stickprogramm läuft dort mit
niedrigerer Priorität, damit es dem Backend beim Sticken nie Rechenzeit wegnimmt; nach
einer großen Rechnung gibt es seinen Arbeitsspeicher binnen einer halben Minute zurück.

## Voraussetzungen

- **JDK 21 oder neuer** zum Bauen (`javac` und `jar`), zum Starten reicht Java 21.
- `build.sh` und `run.sh` suchen es der Reihe nach unter `JAVA_HOME`, in
  `~/.local/jdk/` (ein einfach entpacktes JDK reicht), über `/usr/libexec/java_home`
  (macOS) und im `PATH`. Unter Windows: `JAVA_HOME`, sonst das JDK hinter `java`
  im `PATH`.
- Kein Maven, kein Gradle, kein Netzzugriff beim Bauen. Bauen dauert wenige Sekunden.

## Kommandozeile

Dieselbe Rechnung ohne Fenster, zum Beispiel für viele Dateien auf einmal:

```bash
./run.sh --cli bild.png bild.dst --width 150 --check
./run.sh --cli logo.png logo.dst --width 80 --fill tatami --also logo.png --also logo.pes
./run.sh --cli dose.png dose.dst --width 150 --profile Strichzeichnung --json dose.json
```

| Gruppe | Wichtige Optionen |
|---|---|
| Größe | `--width <mm>`, `--height <mm>`, `--no-trim`, `--fit contain\|cover\|stretch`, `--hoop 190x130\|<name>` |
| Farben | `--colors <n>`, `--mono`, `--multi`, `--threshold <0–255>`, `--invert`, `--keep-background` |
| Stiche | `--fill auto\|tatami\|cross\|wave\|zigzag\|noise\|concentric\|spiral\|satin\|centerline\|outline\|none`, `--angle`, `--angle2`, `--spacing`, `--stitch`, `--underlay`, `--outline [run\|triple\|satin]`, `--outline-width` |
| Maschine | `--spm <n>`, `--no-ties`, `--max-bridge <mm>` (0 = nie anhalten) |
| Einstellungen | `--profile <name\|datei>`, `--settings <datei.json>` |
| Ausgabe | `--also <datei>` (mehrfach; Format aus der Endung), `--check`, `--json <datei>`, `--quiet` |

Rückgabewerte: 0 in Ordnung, 1 Fehler, 2 falscher Aufruf, 3 Prüfung fehlgeschlagen
(`--check`). Keine Ausgabe darf eine Eingabedatei (Bild, Einstellungen, Profil) oder eine
andere Ausgabe überschreiben — das gilt als falscher Aufruf. Alle Optionen zeigt
`./run.sh --cli --help`.

## Projektstruktur

```
src/main/java/stick/
  App.java     Einstieg: Server + Fenster, oder --cli
  util/        Abbruch, Fortschritt, JSON
  geom/        Linienzüge und Geometrie-Helfer
  raster/      Distanzfelder, Beschriftung, Isolinien, Skelett
  image/       Bild laden, Hintergrund, Farbzerlegung, Aufräumen
  settings/    Einstellungen, Profile, Rahmen, Import alter .stickprofil
  stitch/      Laufstich, Tatami-Reihen, Satin-Zickzack
  route/       Kostenraster, A*, Verbindungswege, Spannbaum, Paarung
  fill/        die Sticharten (je Fläche ein durchgehender Faden)
  plan/        Planung des ganzen Musters, Vernähen, Sicherheit, Kennzahlen
  io/          DST, EXP, PES, JEF, SVG, PNG; DST lesen und prüfen
  server/      lokaler Webserver und JSON-Schnittstelle
  cli/         Kommandozeile
src/main/resources/web/   Oberfläche (HTML, CSS, JavaScript, ohne Build-Schritt)
src/test/java/stick/      Tests, eigener kleiner Testläufer, Auswertung (EvalMain)
samples/                  Prüfbilder
tools/                    evaldst.py und renderdst.py (Gegenprobe und Bild einer Stickdatei,
                          Python mit pyembroidery), MakeSamples.java (erzeugt die Prüfbilder)
build.sh, build.ps1       Bauen (macOS/Linux, Windows); mit „test“ auch alle Tests
run.sh, run.ps1           Starten; StickConverter.bat für den Doppelklick unter Windows
alt/                      Quelltext der Version 2 (PEmbroider), nur zum Nachschlagen
lib/, tools/fetch-lib.ps1 Reste der Version 2, werden nicht mehr benutzt
```

## Dokumentation

| Datei | Inhalt |
|---|---|
| [docs/01-bedienung.md](docs/01-bedienung.md) | Bedienung: Oberfläche, Sticharten, Einstellungen, Ablauf, Export, Profile, Tastenkürzel |
| [docs/02-sprungfrei.md](docs/02-sprungfrei.md) | Wie das Sprungproblem gelöst ist, DST-Einzelheiten, was das Backend mit der Datei macht |
| [docs/03-sticharten.md](docs/03-sticharten.md) | Jede Stichart: Verfahren in Worten, Parameter, wofür |
| [docs/04-architektur.md](docs/04-architektur.md) | Für Entwickler: Pakete, Datenfluss, Threads, Server-Schnittstelle, Bauen, Testen, Auswertung |
| [docs/05-messungen.md](docs/05-messungen.md) | Vorher/nachher gemessen, mit Messbedingungen |
| [docs/06-entscheidungen.md](docs/06-entscheidungen.md) | Warum es so gebaut ist — und was verworfen wurde |

## Lizenz

Das Programm bindet **keine fremden Bibliotheken** mehr ein, nur das JDK. Die
Bedingungen von PEmbroider (GPLv3 und Anti-Capitalist Software License), die für
Version 2 galten, betreffen es deshalb nicht mehr.

Zwei Reste der Version 2 liegen noch im Ordner: `lib/PEmbroider.jar` (GPLv3 und ACSL)
und `lib/core.jar` (Processing, LGPL). Sie werden nicht gebaut und nicht benutzt und
sind per `.gitignore` ausgeschlossen. Wer das Programm weitergibt, lässt `lib/` weg.

Einige Füllverfahren folgen veröffentlichten Vorbildern (Ink/Stitch; Fermat-Spiralen
nach Zhao u. a. 2016) und sind in Java neu geschrieben. Eine eigene Lizenz für dieses
Projekt ist noch nicht festgelegt.
