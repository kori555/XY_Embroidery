# 04 · Architektur

Für alle, die am Programm weiterbauen. Java 21, nur das JDK, keine Bibliotheken; die
Oberfläche ist statisches HTML/CSS/JavaScript ohne Build-Schritt.

## Grundregeln

- **Einheiten:** Geometrie in **Millimetern** (`double`), Ursprung oben links im
  Arbeitsbild, **y nach unten** (Bildkonvention). Erst die Schreiber rechnen um (DST:
  0,1-mm-Einheiten, y nach oben, Ursprung in der Mitte der Einstiche).
- **Arbeitsraster:** 10 Pixel je mm (1 Pixel = 0,1 mm, die Auflösung der Stickformate).
  Bei großen Mustern weniger, sodass die längste Seite höchstens 2400 Pixel hat (ab
  240 mm). Das Muster wird dadurch nicht kleiner, nur das Rechenraster gröber.
  Mustergrößen 5–1000 mm je Kante.
- **Deterministisch:** gleiche Eingabe + gleiche Einstellungen → gleiche Datei. Keine
  zeitbegrenzte Optimierung (nur Iterationsgrenzen), Zufall nur mit festem Startwert
  (`SplittableRandom`).
- **Abbruch:** lange Schleifen rufen `cancel.check()`; das wirft
  `Cancel.CancelledException`.
- **Sprache:** Bezeichner englisch, Kommentare und Javadoc deutsch, Texte für den
  Nutzer deutsch mit Umlauten und „…“.
- **Warnungsfrei** unter `javac -Xlint:all` (ohne `this-escape` und `serial`).

## Pakete

| Paket | Inhalt |
|---|---|
| `stick` | `App` — Einstieg: Server + App-Fenster, oder `--cli` |
| `stick.util` | `Cancel`, `Progress`, `Json` (eigener Parser/Schreiber nach RFC 8259) |
| `stick.geom` | `Polyline`; `Geo` (Abstände, RDP, Chaikin, gleichmäßiges Unterteilen, Schnitte) |
| `stick.raster` | `Grid`, `FloatField`; exakte Distanztransformation (`Edt`), vorzeichenbehaftetes Randabstandsfeld (`Sdf`), `Labeling`, `MarchingSquares`, `Skeleton` (Ausdünnen), `SkelGraph`, `Morph`, `Blur`; `Stripes` (große Raster in Streifen parallel rechnen) |
| `stick.image` | `ImageLoader`, `Analyzer` → `Analysis`; intern `Prepare`, `Background`, `Tones`, `Quantizer`, `KMeans`, `Resample`, `Cleanup`, `LabelMap` |
| `stick.settings` | `Settings`, `Machine`, `LayerStyle`, `LayerOverride`, Aufzählungen; `SettingsJson`, `Schema` (eine Tabelle aller Felder mit Bereich und Text), `Profiles`, `LegacyProfile` (Import alter `.stickprofil`), `Hoops` |
| `stick.stitch` | `Kind` (Herkunft eines Nadelpunkts), `StitchPath`; `Running` (Laufstich), `RowStitcher` (Tatami-Einstiche), `SatinStitcher` |
| `stick.route` | `CostGrid` (Kostenraster), `AStar`, `Travel` (Verbindungswege), `Mst`, `UnionFind`, `Matching` |
| `stick.fill` | `FillGenerator`, `FillContext`, `Region` (eine Insel); die Sticharten (`TatamiFill`, `ContourFill`, `SpiralFill`, `SatinFill`, `CenterlineFill`, `OutlineRun`, `SatinBorder`, `UnderlayFill`) und ihre Helfer (etwa `GapPatch` zum Stopfen von Zwickeln, `LoopIndex` als räumlicher Index der Umrisse); `Fills` (Zuordnung, Automatik, Linienbänder) |
| `stick.plan` | `DesignPlanner`, `LayerPlanner`, `IslandGraph`, `PlanBuilder`, `Ties`, `Safety`, `LayerMatch` (Ebenen-Einstellungen den Analysefarben zuordnen); `StitchList`, `Plan`; Kennzahlen `Stats`, `Visibility`, `Coverage` (Deckung und Überstand) |
| `stick.io` | `DstWriter`, `DstReader`, `DstCheck`, `ExpWriter`, `PesWriter`, `JefWriter`, `SvgWriter`, `PngRenderer`, `Exporter`, `AtomicFile` |
| `stick.server` | `StickServer`, `Api`, `ProfileApi`, `Planning`, `Session`, `Payloads`, `StitchFileView`, `Http`, `Os` |
| `stick.cli` | `Cli` |

Die Oberfläche (`src/main/resources/web/`): `index.html`, `app.css`, `theme.js`
(Hell/Dunkel vor dem ersten Zeichnen), `app.js` (Zustand, Datenfluss, Tastatur),
`api.js`, `stitchdata.js` (Stichspalten dekodieren, Kennzahlen nachrechnen),
`visibility.js` (Sichtbarkeit der Verbindungen wie `Visibility`), `viewer.js`
(Leinwand mit zwischengespeicherten Ebenen je Zoomstufe), `timeline.js`
(Stickablauf), `explore.js` („Stellen ansehen“), `sidebar.js`, `controls.js`,
`layers.js`, `patterns.js` (Bilder der Sticharten), `overview.js`, `exportdlg.js`,
`profiles.js`, `keys.js` (Fenster „Tastenkürzel“), `format.js`. `selftest.html` prüft
die rechnenden Teile der Oberfläche ohne Server in jedem Browser.

## Datenfluss

```
Bilddatei ──ImageLoader──▶ BufferedImage (ARGB)
          ──Analyzer────▶ Analysis
               Prepare:   Hintergrund am Original, Farbmodus, Randzuschnitt, Größe
               Quantizer: Farbzerlegung in Originalauflösung (k-Means in Lab / Schwelle)
               Resample:  Beschriftung aufs Arbeitsraster (nicht die Farben)
               Cleanup:   Flecken, Säume, Löcher der Nachbarfarbe zuschlagen
               (bleibt danach deutlich weniger zu sticken: enger zuschneiden, neu übertragen)
          ──DesignPlanner──▶ Plan
               Ebenen-Einstellungen zuordnen (LayerMatch), Stickreihenfolge,
               „Automatisch“ je Ebene auflösen, Überlappung, Kostenraster (Linienbänder)
               je Ebene LayerPlanner: Inseln (Region), IslandGraph, Spannbaum,
                 Pausenkanten, Gruppen, Postorder-Tiefensuche
                 je Insel: Unterlage → Füllung (FillGenerator) → Rand
                 zuletzt: zu lang sichtbare Verbindungen schneiden
               PlanBuilder: Anfahrt, Vernähen, Farbwechsel, Schnitt, END
               Safety: Runden auf 0,1 mm, Grenzen prüfen, kurze Stiche verschmelzen
                 oder verlängern
               Stats: Kennzahlen (Visibility, Coverage mit Überstand)
          ──Exporter──▶ DST / EXP / PES / JEF / SVG / PNG   (DstCheck nach dem Schreiben)
```

**Vertrag der Sticharten** (`FillGenerator.generate(region, style, ctx, start, end)`):
Der Faden beginnt so nah wie möglich an `start` und endet so nah wie möglich an
`end` (beide dürfen `null` sein). Jede Bewegung ≤ `ctx.maxStepMm()` (Tschebyschew),
kein Stich unter `ctx.minStitchMm()` außer Wenden und Vernähen. Verbindungen nur über
`ctx.travel`; jede gestickte Strecke wird über `ctx.sewn(...)` in Stickreihenfolge
gemeldet (außer Unterlage). Jeder Punkt trägt seine `Kind`. Jeder Aufruf von
`Fills.generatorFor` liefert eine neue Instanz (eine abgebrochene Planung darf noch
laufen, während die nächste beginnt).

**`StitchList`** ist spaltenweise gespeichert (x, y in mm, Befehl, Art, Ebene). Befehle:
STITCH, JUMP, TRIM, COLOR_CHANGE, END. JUMP steht nur dort, wo eine Bewegung bewusst
länger als die Grenze ist und von Hand gekurbelt wird: am Anfang, nach Farbwechsel,
nach Schnitt.

## Threads und Abbruch

- Der Server (`com.sun.net.httpserver.HttpServer`) beantwortet Anfragen mit 8 Threads.
- Geplant wird auf **einem** Hintergrund-Thread (`Planning`); es rechnet immer nur ein
  Auftrag, die übrigen warten in der Schlange. Ein Auftrag gehört zu Bild und
  Einstellungen; eine gleiche Anfrage rechnet nicht neu, sondern wartet mit. Eine neue
  Vorschau ersetzt ältere Vorschauen **desselben Fensters** (Kennung `client`, die jede
  Seite beim Start würfelt — auch für ein anderes Bild, sonst rechnete der Thread nach
  einem Bildwechsel das verlassene Bild zu Ende; andere Fenster bleiben unberührt, auch
  mit demselben Bild), ohne Kennung (Skripte) ältere Vorschauen **desselben Bilds**: Deren wartende Anfragen
  bekommen **sofort** 409 (`code` `cancelled`, dazu `"cancelled": true`), und ein
  Auftrag, auf den niemand mehr wartet, bricht ab (sein `Cancel` löst aus, der Planer
  steigt beim nächsten `check()` aus). Exporte bricht nichts ab; einer mit den
  Einstellungen des letzten fertigen Plans bekommt diesen sofort.
- Bei großen Rastern rechnen Distanztransformation, Randabstand, Morphologie und
  Weichzeichnen in Streifen parallel (`Stripes`; jeder Streifen schreibt nur seine
  eigenen Pixel, das Ergebnis ist dasselbe wie nacheinander gerechnet), das Ausdünnen
  einer großen Insel läuft nebenher. Auch die Kennzahlen Sichtbarkeit, Deckung und
  Überstand rechnen nebeneinander, die Deckung je Farbe.
- Die Oberfläche schickt Änderungen 300 ms verzögert und bricht überholte Anfragen
  zusätzlich per `AbortController` ab. Das alte Ergebnis bleibt gedimmt stehen, bis das
  neue da ist; Zoom und Ausschnitt bleiben.
- Fortschritt: `Progress` mit Unterbereichen (0–10 % Inseln, der Rest je Ebene nach
  Fläche), abrufbar über `/api/progress`.
- Die Sitzung hält die zuletzt benutzten **vier Bilder** (zusammen höchstens
  120 Millionen Pixel; je Fenster eins), die letzten drei Analysen (Schlüssel: Bild +
  analyserelevante Einstellungen) und je Bild den letzten Plan; eine Stichart-Änderung
  rechnet nur die Planung neu. Gleiche Analyse-Anfragen teilen sich eine Rechnung.
- `Settings` werden nie zurückgeschrieben; wer sie an einen Thread gibt, gibt eine
  `copy()`.

## Server-Schnittstelle

Nur an 127.0.0.1 gebunden. Jede Anfrage muss als `Host` genau `127.0.0.1:<port>` oder
`localhost:<port>` tragen (gegen DNS-Rebinding), ein mitgeschicktes `Origin` muss dazu
passen, jedes POST/DELETE braucht `X-Stick: 1` (fremde Seiten könnten das nur mit
einer CORS-Vorabfrage senden, die dieser Server nie beantwortet). Schickt der Browser
`Sec-Fetch-Site`, nimmt `/api/` nur `same-origin` und `none` an (auch bei GET). Statische
Dateien nur aus `web/` im Programmpaket, jedes Pfadsegment gegen ein strenges Muster
geprüft. Alle Antworten `no-store`, `nosniff`, `X-Frame-Options: DENY`.

Fehler immer als `{"error": "deutscher Text", "code": "<Kennung>"}`. Die Kennungen
stehen in `Http`: `badRequest`, `badJson`, `invalidSettings`, `noImage`, `imageGone`,
`emptyFile`, `badImage`, `badStitchFile`, `tooLarge`, `cancelled`, `plannerMissing`,
`badFormat`, `badFileName`, `badFolder`, `fileExists`, `notWritten`, `fileGone`,
`badProfile`, `profileNotFound`, `forbidden`, `notFound`, `methodNotAllowed`,
`ioError`, `outOfMemory` (500, „Zu wenig Arbeitsspeicher für dieses Muster …“),
`internal`.

**Mehrere Fenster:** Jedes Fenster schickt bei Analyse, Plan und Export die Kennung
seines Bilds mit (`imageId`, ein Hash des Inhalts). Kennt der Server das Bild nicht
mehr (von neueren Bildern verdrängt oder nach einem Neustart), antwortet er 409 mit
`code` `imageGone`; die Oberfläche lädt das Bild dann von selbst noch einmal hoch
(gleiche Bytes, gleiche Kennung) und wiederholt die Anfrage. Ohne `imageId` gilt das
zuletzt hochgeladene Bild (für Skripte).

| Methode und Pfad | Zweck |
|---|---|
| `GET /` und statische Dateien | Oberfläche |
| `GET /api/info` | Version, Standardeinstellungen, Sticharten mit Text, Unterlagen, Ränder, Farbmodi, Einpassungen, Rahmen, Formate, Größengrenzen, Exportordner |
| `POST /api/image` | Bild (Rohbytes, Kopf `X-Filename`) → `imageId`, Name, Pixelgröße, Vorschaubild |
| `POST /api/analyze` | `{imageId, settings}` → Arbeitsfläche, erkannter Modus, Schwelle, Hintergrund, Ebenen, Farbflächen-PNG, Hinweise. 409 `imageGone` |
| `POST /api/plan` | `{imageId, settings, client}` (`client` freiwillig, siehe oben) → Analyse (zwischengespeichert) + Planung → Garnfarben, Stiche, Kennzahlen, Hinweise, Warnungen, Zeiten. 409 `cancelled` bei Abbruch, 409 `imageGone` |
| `GET /api/progress` | `{running, fraction, message}` |
| `POST /api/export` | `{imageId, settings, format, fileName, folder, mode}`; der Name bekommt immer die Endung des Formats. `download` → Datei; `save` → schreibt, prüft DST, `{path, fileName, bytes, check, problems, notes}`; 409 `fileExists` (mit `exists: true`) ohne `overwrite: true` — geprüft vor der Planung und noch einmal unmittelbar vor dem Schreiben (unter einer Sperre), damit ein inzwischen von einem anderen Export geschriebenes Ergebnis nicht still ersetzt wird; 409 `imageGone` |
| `POST /api/reveal` | `{path}` → im Finder/Explorer zeigen (nur selbst geschriebene Dateien) |
| `POST /api/stitchfile` | DST-Bytes → gleiche Form wie `/api/plan`, dazu `check` (Sicht des Backends). Geprüft für die Maschine aus `?settings=` (JSON, die Seite schickt `{"machine": …}` ihres Fensters), ohne Angabe für die zuletzt gesendeten Einstellungen |
| `GET /api/profiles` | `[{name, builtin}]` |
| `GET/POST/DELETE /api/profiles/<name>` | laden (Warnungen im Kopf `X-Stick-Warnings`) / speichern / löschen |
| `POST /api/profile-import` | altes `.stickprofil` oder `.json` → `{settings, warnings}` (alter Pfad `/api/profiles/import` geht weiter) |
| `GET/POST /api/state` | zuletzt benutzte Einstellungen (und Bild, falls die Sitzung es noch hält) / sichern |
| `POST /api/heartbeat`, `/api/bye`, `/api/quit` | Lebenszeichen (alle 30 s); Fenster geschlossen (Ende nach 90 s ohne neues Lebenszeichen — länger als der Herzschlag eines verdeckten Fensters, den Chrome auf eine Minute drosselt —, sonst nach 180 s Stille; `StickServer.Options.byeGraceMs`, `heartbeatTimeoutMs`); beenden |

Stiche gehen als Base64-Spalten über die Leitung: x und y als Int32 (little endian) in
0,1-mm-Einheiten, y nach unten; Befehl, Art und Ebene als Uint8. 150 000 Stiche sind
rund 2 MB JSON, in etwa 20 ms geschrieben.

Ablage: Profile in `~/.stickprogramm/profile/*.json`, zuletzt benutzte Einstellungen in
`~/.stickprogramm/letzte-einstellungen.json` (atomar geschrieben), Name des letzten
Bildes in `sitzung.json`. Mit `--data <ordner>` woanders (für Tests).

## Bauen und Testen

```bash
./build.sh           # übersetzt src/main/java, kopiert web/ ins JAR → build/Stickprogramm.jar
./build.sh test      # zusätzlich src/test/java übersetzen und alle Tests ausführen
```

Unter Windows dasselbe mit `build.ps1` bzw. `build.ps1 test`. Die Skripte übergeben die
Quelldateien als Argumentdatei an `javac` und bauen mit `-Xlint:all`.

Tests laufen ohne JUnit über den eigenen kleinen Läufer `stick.testkit.TestRunner`:
Jede Klasse `*Test` mit öffentlichem Standardkonstruktor, jede öffentliche Methode
`test*()` wird mit frischer Instanz ausgeführt; Zusicherungen in `stick.testkit.Check`.
Einzelne Pakete:

```bash
java -cp build/classes:build/test-classes stick.testkit.TestRunner build/test-classes stick.fill
```

Die Tests lesen `samples/` relativ zum Projektordner. Ein vollständiger Lauf dauert
rund 45 s; im letzten Messlauf 443 Tests, alle bestanden
([05-messungen.md](05-messungen.md#zeiten)).

Neben den Tests gibt es Hauptprogramme zum Nachsehen (keine Tests): `EvalMain`
(unten), `PlannerDump`, `PlannerBench`, `TatamiReport`, `ContourBench`,
`CenterlineProbe`, `SatinProbe`, `SatinImageProbe`, `FillProbe`, `CoverageProbe`,
`RasterBench`, `RoundtripDump`.

## Auswertung (EvalMain)

`stick.eval.EvalMain` (in den Testquellen) rechnet Bilder von Anfang bis Ende und
schreibt je Fall `<fall>.dst`, `<fall>.png` (Stickbild, Verbindungen grell),
`<fall>-sicht.png` (Verbindungen nach Sichtbarkeit: grün verdeckt, orange obenauf, rot
auf Stoff, blau gestrichelt Fahrt nach Pause), eine JSON-Zeile in `metrics.jsonl` und am
Ende `summary.md`.

```bash
./build.sh test        # baut auch build/test-classes
java -cp build/classes:build/test-classes stick.eval.EvalMain \
     --out build/eval --samples samples --suite
java -cp build/classes:build/test-classes stick.eval.EvalMain \
     --out build/eval --width 120 --fill satin samples/drache.png
```

| Option | Wirkung |
|---|---|
| `--suite` | die sechs Beispielbilder bei 80 mm (Automatik), `dose-linien.png` bei 150 mm, `drache.png` bei 120 mm, `logo.png` mit jeder Stichart (15 Fälle) |
| `--width`, `--fill`, `--outline` | gelten für die danach genannten Bilder |
| `--pxmm <n>` | Auflösung der PNG-Bilder |
| `--twice` | jeden Fall zweimal planen und auf Gleichheit prüfen |
| `--warmup` | erst einen Lauf zum Aufwärmen der JVM |
| `--compare [--evaldst <pfad>] [--python <pfad>]` | Gegenprobe: das Python-Werkzeug `tools/evaldst.py` liest alle DST-Dateien mit pyembroidery wie das Backend und vergleicht die Zählungen |

`tools/evaldst.py` (und `tools/renderdst.py` zum Zeichnen einer Stickdatei) braucht ein
Python mit pyembroidery, etwa das des Backends (`embroidery_backend/.venv/bin/python`).

Kennzahlen (`Plan.stats`, Schlüssel mit Einheit im Namen): `needles`, `stitchRecords`,
`jumpRecords`, `trims`, `colorChanges`, `threadMm`, `threadMmPerThread[]`,
`needlesPerThread[]`, `connectorMm{hidden, onTop, bare, pause, travel, bridge,
longestVisible}`, `connectorDetailMm`, `bridgesCount`, `pauses[]`, `maxMoveUnits`,
`maxMoveMm`, `maxStepUnits`, `movesOverLimit`, `unpausedJumps`, `handJumps`,
`shortStitches`, `zeroStitches`, `estimatedSeconds`, `designWidthMm/HeightMm`, `bbox`,
`fitsHoop`, `overflowXmm/Ymm`, `coverage[]`, `coverageMin`, `spill[]`, `spillMm`,
`maxSpillMm`.

`Visibility` rechnet die Sichtbarkeit der Verbindungen **unabhängig** von der
Buchführung der Planung nach (Zeitraster 0,1 mm, Fadenradius 0,2 mm): Eine Stelle ist
verdeckt, wenn später noch Naht darüber läuft, obenauf, wenn nur früher genäht wurde,
blank, wenn dort nie genäht wird. Dieselbe Messung nimmt die Planung für ihre
Pausenregel (dort zählt zusätzlich als verdeckt, was in einer später gestickten
deckenden Farbe liegt), und `visibility.js` rechnet sie für die Vorschau nach. `Coverage` prüft je Farbe,
welcher Anteil der Fläche höchstens 0,3 mm von einem Füll- oder Satinstich entfernt ist
(bei Linien: der Skelettpixel von einem Laufstich); unter 97 % gibt es eine Warnung.
Die Gegenrichtung ist der **Überstand**: Motivfaden, der mehr als 0,3 mm außerhalb der
erlaubten Fläche liegt (die eigene Farbfläche, um die Überlappung in später gestickte
Farben erweitert, dazu der Zugausgleich); steht ein Einstich mehr als 0,5 mm über, gibt
es eine Warnung — das Muster würde dort größer als gezeichnet.

## Speicher und Zeit

- Kostenraster etwa 6,5 Byte je Zelle, Wegsuche (A*) 13 Byte, Inselgraph 25 Byte; bei
  2400 × 1600 Pixeln und 0,25-mm-Zellen rund 15 MB für den Inselgraphen, beim Maximum
  von 4 Millionen Zellen rund 100 MB.
- Große Originalfotos werden in voller Auflösung zerlegt (11 Megapixel ≈ 1 s).
- `build.sh test` startet die Tests mit `-Xmx6g`.
