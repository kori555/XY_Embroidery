# Stickmaschinen-Backend

Host-Software fuer die DIY-Stickmaschine (Arduino Uno + `embroidery_firmware.ino`).
Laedt Stickmuster (Datei oder direkt aus PNG), referenziert den Rahmen, skaliert
das Muster auf eine Zielgroesse und liefert die Punkte nadelgetaktet an die
Firmware, waehrend du an der Naehmaschine kurbelst/pedaliert.

## Setup

```bash
cd embroidery_backend
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

## Tests

```
.venv/bin/python tests/test_stitching.py
.venv/bin/python tests/test_maschine.py
```

`test_maschine.py` faehrt Feeder und serielle Kommunikation gegen eine
nachgebildete Firmware (`tests/fakefw.py`: 64-Byte-Empfangspuffer des Uno,
blockierendes doMove, STOP/JOG/W FAST/Endsensor) - Pause vor einem TRIM,
gleichzeitige Befehle, Neustart, Firmware-Reset, Endsensor. Dauert etwa eine
Minute, braucht keine Hardware.

Prueft Stichfolge, Stricharten, Vernaehstiche, Startposition (inkl. des
kuerzesten Wegs und des Rueckfalls auf CENTER) und das Zuruecksetzen des
Ablaufs. Braucht weder einen laufenden Server noch
angeschlossene Hardware. `test_stitching.py` schreibt nur in einen
Temp-Ordner (storage wird vor dem Server-Import umgeleitet) - ein
unterbrochener Auftrag, gespeicherte Muster und Einstellungen in
`stitchhost/data` bleiben unberuehrt.

## Starten / Stoppen

```bash
./start.sh   # startet im Hintergrund, Dashboard: http://127.0.0.1:8420
./stop.sh    # stoppt ihn wieder
```

`start.sh` schreibt die Prozess-ID nach `.server.pid` und die Logs nach
`server.log`. `./start.sh --port 8500` startet auf einem anderen Port.
Alternativ direkt im Vordergrund: `source .venv/bin/activate && python3 main.py`
(dann mit Ctrl+C stoppen).

## Ablauf

Das Dashboard hat zwei Seiten-Tabs: **Sticken** (der eigentliche Arbeitsablauf)
und **Konfiguration** (Kalibrierung + Rahmen-Presets anlegen/loeschen - siehe
die beiden Abschnitte weiter unten).

1. **Verbindung**: Arduino per USB anschliessen, Port waehlen, "Verbinden".
2. **HOME**: referenziert beide Achsen ueber die 4 Hall-Sensoren (je 2 pro
   Achse) und faehrt zur echten, gemessenen Mitte. Solange das nicht gelaufen
   ist, zeigt "Rahmen (mechanisch)" bewusst "noch nicht gemessen" - erst
   danach kennt die Software die echten Grenzen und du kannst sticken.
3. **Muster laden**: entweder eine Datei hochladen (`.dst/.pes/.jef/.exp/...`,
   `.svg`) oder im Tab "Aus PNG erstellen" ein Bild hochladen, ein Verfahren
   waehlen (siehe unten) und "Konvertieren & Vorschau" klicken.
4. **Groesse & Ausrichtung**: Es gibt genau EIN Groessenmass (Breite/Hoehe in
   cm), das ueberall gilt - auch als Breite fuer die PNG-Konvertierung, es
   gibt kein zweites Feld dafuer. Es wird so vorbelegt: explizit von dir
   eingetragen > gewaehltes Rahmen-Preset > mechanisches Maximum (nach HOME).
   Ein Preset einfach im Dropdown "Rahmen" auswaehlen, tippt automatisch
   dessen Groesse ein; danach kannst du die Zahlen weiter von Hand anpassen.
   Seitenverhaeltnis per Haken sperrbar, bei Bedarf spiegeln. Die Vorschau
   aktualisiert sich live, ohne neu hochzuladen. Passt die gewuenschte
   Groesse nicht in den wirksamen Rahmen, wird automatisch (mit Warnhinweis +
   gestrichelter Originalkontur) verkleinert - das kann softwareseitig nicht
   umgangen werden, damit der Rahmen nie gegen den Anschlag faehrt.
5. **Testquadrat (optional)**: stickt ein kleines Fuellquadrat in eine
   Rahmenecke, um vorab die Fadenspannung zu pruefen, ohne den eigentlichen
   Auftrag zu riskieren. Danach entweder nochmal oder direkt weiter zum
   Hauptmuster.
6. **Sticken starten**: Der Rahmen faehrt zuerst automatisch zum gemessenen
   Zentrum (Homing-Referenz), erst danach beginnt der erste Stich. Ab jetzt an
   der Naehmaschine wie gewohnt naehen (Pedal/Kurbel) - der Rahmen bewegt sich
   synchron zum Nadel-Hall-Sensor, ein Stich pro Nadelzyklus. Fortschritt,
   verbleibende Zeit und Pause/Stop stehen direkt oben in der Vorschau-Karte,
   ohne dass du dafuer scrollen musst.
7. Bei Farbwechsel/Fadenschnitt pausiert das Dashboard automatisch (Banner
   unten) und wartet auf "Weiter", nachdem du das Garn gewechselt bzw. den
   Faden abgeschnitten hast.

Falls die Ausrichtung beim ersten Teststich gespiegelt ist: "Spiegel X"/
"Spiegel Y" setzen (haengt von der Verdrahtung der Motoren/Achsen ab - einmal
am Stoff testen, dann merken). Seit dem 04.10.2026 rechnen ALLE Quellen mit
derselben Richtung (y nach oben): Stickdateien (DST/PES/JEF/...), SVG und
PNG/JPG kommen gleich herum an, eine einmal gefundene Einstellung gilt also
fuer alle. Vorher kamen Stickdateien gegenueber PNG/SVG gespiegelt an.

Der rote Punkt in der Vorschau zeigt die aktuelle Rahmenposition - von Anfang
an sichtbar (Rahmenzentrum), nicht erst sobald gestickt wird.

## Wie die Nadel-Synchronisation wirklich funktioniert

Es gibt **keine elektrische Kopplung** zur Naehmaschine. Der Hall-Sensor am
Nadelrad loest per Interrupt einmal pro Umdrehung aus (idealerweise genau in
dem Moment, in dem die Nadel den Stoff nach oben verlaesst). Ab diesem
Zeitpunkt hat die Firmware ungefaehr eine halbe Umdrehung Zeit, den Rahmen zu
bewegen, bevor die Nadel wieder eintaucht - das ist eine Zeitbudget-Abschaetzung
(`needlePeriodMs / 2`), keine harte Garantie. Wird das Budget ueberschritten,
kommt die Warnung `W FAST` (siehe unten). Die Naehmaschine dreht sich immer
weiter, unabhaengig davon, was die Firmware gerade tut.

**Pause** kann deshalb nur den *Rahmen* stoppen (per `STOP`-Kommando wird der
Firmware-Puffer sofort geleert und die Motoren werden abgeschaltet), nicht die
Naehmaschine selbst - das musst du weiterhin am Pedal tun. Klickst du "Pause",
bleibt der Rahmen aber garantiert sofort stehen (spaetestens nach dem gerade
laufenden Stich), auch wenn du das Pedal noch nicht losgelassen hast - die
Nadel naeht dann ggf. noch ein paar Mal auf der Stelle, bis du wirklich
anhaeltst. "Weiter" schaltet die Motoren wieder ein und setzt exakt dort fort,
wo pausiert wurde (keine verlorenen/doppelten Stiche).

## SVG-Import

SVG-Dateien (z.B. aus Inkscape) werden ueber `svgpathtools.Document`
eingelesen. Drei Dinge, die eine naive Umsetzung falsch macht und die hier
bewusst behandelt werden:

- **Transformationen.** Inkscape verschachtelt Ebenen und Gruppen mit
  `transform="translate(...) scale(...)"`. Liest man nur die `d`-Attribute
  der `<path>`-Elemente, landet alles an der falschen Stelle. `Document`
  flacht den Baum ab und wendet die Transformationen an - dadurch werden
  auch `rect`, `circle` usw. beruecksichtigt, nicht nur `<path>`.
  `Document` sieht aber nur `<g>` und Grundformen. Deshalb wird der Baum
  vorher aufbereitet: `<use>`-Klone (auch von `<symbol>`) werden durch eine
  Kopie des Originals ersetzt, `<a>`/`<switch>` und verschachtelte `<svg>`
  werden zu Gruppen, und ausgeblendete Ebenen/Objekte (`display:none`,
  `visibility:hidden`) fliegen raus. `<text>` und eingebettete Bilder lassen
  sich nicht sticken - sie werden beim Laden als Hinweis gemeldet (Text in
  Inkscape mit "Objekt in Pfad umwandeln" umwandeln).
- **Einheiten.** Ein SVG-Nutzerkoordinatensystem ist NICHT automatisch
  96 dpi. Inkscape-Dateien in mm haben typischerweise `width="210mm"` bei
  `viewBox="0 0 210 297"` - dort ist eine Nutzereinheit exakt ein
  Millimeter. Der Massstab wird deshalb aus width/height und viewBox
  berechnet. Mit der frueheren festen Annahme kam ein Motiv um den Faktor
  3.78 zu klein an.
- **Y-Richtung.** SVG zaehlt y nach UNTEN, Vorschau und Maschine nach OBEN.
  Ohne Spiegelung steht jedes importierte Motiv auf dem Kopf.

Zusaetzlich werden Ink/Stitch-Hilfsobjekte uebersprungen: der "Stitch Plan"
(`__inkstitch_stitch_plan__`) ist eine daneben gelegte Vorschau der fertigen
Stickerei und wuerde das Motiv sonst ein zweites Mal importieren, um die
Seitenbreite versetzt.

## PNG-Konvertierung: fuenf Verfahren

Ein Bild kann grundsaetzlich verschieden in Stiche uebersetzt werden - je nach
Motiv liefert nur eines davon ein brauchbares Ergebnis:

- **Flaeche** (Scanline-Fuellung): fuellt geschlossene Farbflaechen zeilenweise.
  Gut fuer Logos/Silhouetten. Fuer duenne Linien (Schrift, Tribal-Schwuenge)
  ungeeignet - die Linien verschwinden beim Fuellen oder wirken wie ein Klumpen.
- **Kontur**: eine Naht entlang des Umrisses jeder Form (inkl. Loecher, z.B.
  bei einem "O"). Gut fuer Umriss-Motive und als leichtere Alternative zur
  vollen Fuellung.
- **Mittellinie**: folgt der Skelett-Mittellinie duenner Linien (Skelettierung
  + Pfadverfolgung). Genau das richtige Verfahren fuer Rave-/Tribal-Ornamente
  und Schriftzuege/Lettering, die mit Flaechenfuellung unbrauchbar werden.
- **One-Line-Art**: fuer Zeichnungen, die aus EINER durchgehenden Linie
  bestehen (Weinglas, Konturportraits, "continuous line drawing"). Siehe
  unten - das ist mehr als eine Variante der Mittellinie.

- **Spirale**: fuellt jede zusammenhaengende Form in EINEM Zug. Siehe unten -
  fuer diese Maschine der wichtigste Unterschied.

### Flaechenfuellung: was daran ueberarbeitet wurde

Beim Vergleich mit **PEmbroider** (Processing-Bibliothek der Carnegie Mellon
University, GPLv3) und **pyembroidery** (MIT, wird hier ohnehin zum Lesen von
Stickdateien benutzt) sind drei Dinge aufgefallen. Uebernommen wurde kein
Code - PEmbroider steht unter GPLv3 und arbeitet ueberall mit
Processing-Rasterpuffern; in Python geht dasselbe kuerzer ueber
Distanztransformation und Konturen.

**1. Die Sprungmarkierung war geraten.** Die Fuellung entschied mit
`(|dx| + |dy|) > Spaltenabstand * 4`, ob eine Bewegung ein Sprung ist -
Manhattan-Distanz und ein frei gewaehlter Faktor. An echten Bruchstellen lag
sie falsch. Die Sprungpruefung sah die zu weiten Bewegungen zwar trotzdem
(`analyze()` prueft jede Bewegung, unabhaengig von der Markierung), aber
`split_runs()` nicht: das trennt Nahtstuecke ausschliesslich am JUMP. An einem
Stern waren 4 von 31 echten Unterbrechungen nicht markiert - dort konnte der
Optimierer nicht trennen und nicht umsortieren.

Die Fuellung liefert jetzt **Pfade** statt fertiger Stiche; die Markierung
entsteht zentral in `_emit_paths()`, mit derselben Regel wie bei Kontur und
Mittellinie. Am Stoff aendert das fuer sich genommen nichts - JUMP und STITCH
werden von `feeder.py` identisch gefahren, diese Maschine hat keinen
Fadenabschneider. Es macht nur die vorhandenen Optimierer wirksam.

**2. Es gab keinen Fuellwinkel.** `_fill_stitches()` tastete stur die
Bildzeilen ab, die Fuellung lief also immer waagerecht. Bei einem waagerechten
Balken laufen die Stiche damit laengs der Form statt quer - genau falsch
herum. Die Abtastlinien werden jetzt gedreht (die Maske nicht: eine gedrehte
Maske verschluckt duenne Stellen).

**3. Alle Einstiche lagen uebereinander.** Jede Zeile begann bei derselben
Phase. An einem Rechteck teilten sich dadurch 46 Einstiche dieselbe Linie -
das gibt eine sichtbare Rille und perforiert den Stoff entlang einer einzigen
Faserlinie. PEmbroider loest das ueber eine zweite, leicht verdrehte
Geradenschar (`resampleCrossIntersection`); hier reicht dieselbe Wirkung
einfacher, indem jede Zeile um `Stichversatz x Stichlaenge` verschoben
beginnt. Bei 0.5: 46 -> 23.

Ausserdem laufen die Fuellabschnitte jetzt durch dieselbe Wegoptimierung wie
Konturen und Skelettaeste - **aber nur, wenn sie dabei besser werden**. Die
Pendelnaht ist bei einer konvexen Form schon optimal (gar kein Sprung); die
allgemeine Suche startet in der Motivmitte und muss einmal zurueck, sie machte
das Rechteck von 0 auf 1 kritische Stelle schlechter. `_besser_von_beiden()`
rechnet beide Varianten und nimmt die guenstigere.

### Spirale: warum das hier kein Schoenheitsverfahren ist

Bei einer normalen Stickmaschine waehlt man die Fuellart nach dem Aussehen.
Hier entscheidet sie mit, ob das Muster ueberhaupt fahrbar ist: die Maschine
laeuft mit konstanter Drehzahl, bei 600 Stichen/min ist jede Bewegung ueber
3.75 mm kritisch - und eine zeilenweise Fuellung zerfaellt an jedem Loch in
zwei Haelften, zwischen denen gesprungen werden muss.

Die Spirale legt stattdessen konzentrische Ringe von aussen nach innen und
naeht sie hintereinander weg. Der Uebergang von einem Ring zum naechsten ist
genau einen Zeilenabstand lang, also immer fahrbar. Umgesetzt ueber
`scipy.ndimage.distance_transform_edt`: das Feld gibt fuer jeden Punkt den
Abstand zum Rand, seine Hoehenlinien **sind** die nach innen versetzten
Umrisse - inklusive korrekt behandelter Loecher, ohne Polygonversatz und ohne
dessen Selbstueberschneidungen aufloesen zu muessen. Jede zusammenhaengende
Form wird einzeln behandelt, damit die Verkettung nicht zwischen weit
auseinanderliegenden Teilen hin- und herlaeuft.

Gemessen (80 mm breit, 0.5 mm Zeilenabstand, 2 mm Stichlaenge, 600 Stiche/min):

| Form | Verfahren | Spruenge | kritisch | Einstiche je Innenlinie |
|---|---|---|---|---|
| Ring (mit Loch) | Flaeche (vorher) | 53 | - | 15 |
| Ring | Flaeche (jetzt) | 10 | 4 | 36 |
| Ring | **Spirale** | **0** | **0** | 15 |
| Stern | Flaeche (vorher) | 27 | 31 | 9 |
| Stern | Flaeche (jetzt) | 14 | 3 | 21 |
| Stern | **Spirale** | **0** | **0** | 11 |
| Rechteck | Flaeche ohne Versatz | 0 | 0 | 46 |
| Rechteck | Flaeche mit Versatz 0.5 | 0 | 0 | **23** |
| Zwei getrennte Formen | Spirale | 1 | 1 | 14 |

Der Preis: die Stichrichtung folgt der Form statt einer waehlbaren Richtung,
und die Berechnung dauert laenger (Ring: ~630 ms gegen ~140 ms). Bei zwei
wirklich getrennten Formen bleibt ein Sprung uebrig - der ist unvermeidbar.

### One-Line-Art: warum ein eigenes Verfahren

Eine One-Line-Zeichnung kreuzt sich staendig selbst. Im Skelett sieht so eine
Kreuzung aus wie eine Verzweigung mit vier Armen, und die Mittellinien-
Verfolgung zerlegt sie dort in vier Stummel. Aus einer einzigen durchgezogenen
Linie werden so Dutzende Bruchstuecke - mit einem Sprungfaden zwischen je
zweien.

Das One-Line-Verfahren macht drei Dinge anders:

1. Das Skelett wird sauber an den Verzweigungen zerlegt (statt an einer
   Kreuzung zufaellig einen der Arme weiterzuverfolgen).
2. An jeder Kreuzung werden die Arme wieder zusammengefuehrt, die **geradeaus**
   weitergehen - erkannt ueber die Richtung der beiden Arme. Damit ist die
   urspruenglich gezeichnete Linie wiederhergestellt.
3. Was danach noch getrennt ist, wird ueber einen Eulerweg zu einem Zug
   verbunden.

Gemessen an zwei echten Motiven (Testbild aus dem jeweiligen Muster gerendert,
120 mm breit, 1.8 mm Stichlaenge, 600 Stiche/min):

| Motiv | Verfahren | Spruenge | kritische Stellen |
|---|---|---|---|
| Weinglas | Mittellinie | 14 | 10 |
| Weinglas | **One-Line-Art** | **1** | **1** |
| Energy-Dose | Mittellinie | 36 | 28 |
| Energy-Dose | **One-Line-Art** | **7** | **7** |

Die Parameter wirken **sofort**: eine Aenderung (z.B. der Stichlaenge) loest
automatisch eine Neukonvertierung aus. Vorher wurden die Felder nur beim
Klick auf "Konvertieren" gelesen - man stellte die Stichlaenge um und sah in
der Vorschau unveraendert dieselbe Stichzahl, weil `/api/pattern/preview` ein
vorhandenes Muster nur neu anpasst und es nicht aus dem Bild neu erzeugt.

Eine Ausnahme gibt es bewusst: sobald von Hand Linien gezeichnet oder
geloescht wurden, wird **nicht** automatisch neu konvertiert - das wuerde
diese Arbeit stillschweigend verwerfen. Stattdessen wird der Knopf "Neu
konvertieren" hervorgehoben und sagt dazu, was dabei verloren geht.

Zum Zusammenhang Stichlaenge/Stichzahl (gemessen am Drachen-Testmotiv,
120 mm breit):

| Stichlaenge | Kontur | Mittellinie | Flaeche |
|---|---|---|---|
| 0.8 mm | 1344 | 911 | 4310 |
| 1.6 mm | 688 | 482 | 2493 |
| 3.2 mm | 356 | 174 | 1812 |

Wichtiger technischer Unterschied zur ersten Version: die Bilderkennung laeuft
jetzt bei hoher interner Aufloesung (unabhaengig von der Stichdichte) - vorher
wurde das Bild direkt auf das grobe Stickraster geschrumpft, wodurch duenne
Linien schon vor der Erkennung verschwanden. Zusaetzlich gibt es eine manuelle
"Schwelle" (0-255) als Override, falls die automatische Hell/Dunkel-Trennung
(Otsu) bei einem bestimmten Bild daneben liegt (leer lassen = automatisch).

### Bildgetreue Linien (PNG)

**Problem.** Kontur, Mittellinie und One-Line folgten der Pixeltreppe der
0/1-Maske: jede schraege Linie wurde eine Treppe mit einem Arbeitspixel
Stufenhoehe (bei 25 cm Motivbreite 0,3 mm, so breit wie der Faden), und die
Einstiche sassen abwechselnd auf Stufe und Kante - das "dreieckige" Zickzack.
Gemessen an geraden Testlinien: 2,8 Richtungswechsel je 10 mm, 0,07 mm
Zickzack, am Auto-Screenshot 3,1. Kein vorhandener Regler aendert daran etwas
(die Stichlaenge macht es nur sichtbarer oder unauffaelliger).

**Was der Haken "Bildgetreue Linien" macht** (Standard: an; nur bei Kontur,
Mittellinie, One-Line; Code in `stitchhost/linegeom.py`):

- Die Lage der Linien kommt aus dem **Graubild** (Kantenglaettung) statt aus
  der Maske - auf Bruchteile eines Pixels genau. Welche Formen, Aeste und
  Spruenge es gibt, entscheidet weiter die Maske: gleiche Pfade, gleicher
  Eulerweg wie vorher.
- Abschnitte, die nachweislich **gerade** sind, werden exakt gerade gelegt.
  **Kurven und abgerundete Ecken bleiben rund** - "gerade" heisst nicht "alles
  eckig". Eine **Ecke** wird nur gesetzt, wo das Bild sie belegt (zwei gerade
  Schenkel, kein Bogen, Material bis in die Spitze); dann sitzt genau auf der
  Ecke ein Einstich.
- Stiche nie laenger als die Stichlaenge, keine Winzstiche unter 0,3 mm.
- Aus = altes Verhalten, bitgenau. Flaeche und Spirale sind nicht betroffen.

Gemessen (Motiv 25 cm, Stich 1,6 mm; 8 Linienbilder x 12 Winkel, Formen,
echte Vorlagen; vorher -> nachher):

| | Kontur | Mittellinie | One-Line |
|---|---|---|---|
| Richtungswechsel/10 mm, Linien 1600 px | 2,79 -> 0,02 | 2,78 -> 0,00 | 2,77 -> 0,00 |
| Zickzack (mm), Linien 1600 px | 0,078 -> 0,013 | 0,074 -> 0,002 | 0,072 -> 0,002 |
| Richtungswechsel/10 mm, Linien 400 px | 2,99 -> 0,05 | 2,58 -> 0,05 | 2,64 -> 0,05 |
| Ecken mit Einstich (<= 0,15 mm) | 5 % -> 71 % | 0 % -> 36 % | 0 % -> 54 % |
| dasselbe bei 8 cm Motiv | 38 % -> 93 % | 18 % -> 89 % | 7 % -> 86 % |
| Kreis, Abweichung (mm) | 0,112 -> 0,080 | 0,142 -> 0,080 | 0,128 -> 0,052 |
| Stiche unter 0,3 mm (alle Bilder) | 53 -> 0 | 50 -> 0 | 49 -> 0 |
| Auto-Screenshot, Wechsel/10 mm | 3,12 -> 0,73 | 3,22 -> 1,11 | 3,16 -> 1,11 |
| Energy-Dose (Designer), Wechsel/10 mm | 1,58 -> 0,50 | 1,56 -> 0,54 | 1,93 -> 0,57 |

Abgerundete Ecken (Radius 1,25 mm) wandern hoechstens rund 0,05 mm nach
aussen - eine zugespitzte Ecke laege 0,5-0,8 mm draussen. Spruenge und
Konturzahl bleiben gleich (Auto als One-Line: 10 = 10 Spruenge).

**Nachbesserung nach der Treue-Pruefung (26.09.2026).** Eine Pruefung
gegen exakt gezeichnete Testbilder und die 42 echten Vorlagen fand Stellen,
an denen "bildgetreu" zu eckig oder zu spitz wurde. Behoben:

- **Kleine hartkantige Vorlagen** (200-400 px ohne Kantenglaettung): Die
  Gerade-Toleranzen wurden dort mit f_up UND einem Faktor 2 multipliziert -
  sanfte Kurven wurden Dreieckswellen, kleine Ringe D-Formen. Jetzt wird die
  Treppe weggezeichnet (Weichzeichnung f_up/2, breitere Glaettung entlang
  langer Linien), gerade Stuecke werden ueber laengere Fenster geprueft und
  eine einzelne Treppenstufe gilt nicht als Woelbung; die Toleranzen wachsen
  nur noch mit f_up. Ein Pixel-"V" (Sinuskuppe als zwei Diagonalen) wird
  erst mit laengeren Schenkeln zur Ecke.
- **Kantengeglaettete, hochskalierte Vorlagen** (400-600 px): Toleranzen
  wachsen nur noch mit sqrt(f_up); was von der Unschaerfe abhaengt
  (Schenkellaenge, Rundungszone) weiter mit f_up. Biegen sich beide
  Eckschenkel mit der Wendung (Sinuskuppe, runde Ecke), ist es ein Bogen.
- **Umriss-Spitzen ins leere Papier** (Strichenden, Blatt- und Dornspitzen,
  z.B. Koi, Skelett-Party): Die Tinten-Seite einer Spitze wurde an der
  Rundung selbst geschaetzt - bei duennen, blassen Enden zufaellig falsch,
  dann galt leeres Papier als "Beleg". Jetzt quer zu den Schenkeln gemessen;
  zusaetzlich muss an der Spitze noch Tinte eines echten Keils liegen, und
  fast parallele Schenkel (Strichende) werden nie zugespitzt.
- **Kleine Rundungen in Mittellinien** (Radius bis ~3 Arbeitspixel): Eine
  scharfe Mittellinien-Ecke (Gehrung oder runder Stoss) hat nach aussen
  mindestens die halbe Strichbreite Tinte; fehlt die, ist der Strich selbst
  rund gefuehrt und die Ecke bleibt rund.
- **Fotos von Stickereien bei 8 cm**: Jeder Buckel der Garnkante bekam einen
  Pflicht-Einstich (Winzstiche, Zickzack). Festpunkte muessen jetzt auch
  ueber eine halbe Stichlaenge knicken; Zacken, deren Schenkel kaum
  abknicken, werden bei geglaetteten Vorlagen nicht festgehalten;
  Wendungs-Einstiche werden ueber mindestens 0,35 Stichlaengen gemessen und
  brauchen beide Schenkel eine Stichlaenge lang.
- Pflichtpunkte an Ecken sassen einen halben Pixel hinter der Ecke (Fehler
  in der Stueck-Verkettung) - jetzt exakt auf der Ecke.

Gemessen mit den Pruefskripten der Treue-Pruefung (vorher -> nachher,
dahinter zum Vergleich ohne Haken):

| | vorher | nachher | ohne Haken |
|---|---|---|---|
| Sinus 400 px hartkantig, Mittellinie 8 cm: rms / flache Stellen | 0,115 mm / 27 | 0,043 mm / 0 | 0,056 mm / 0 |
| dasselbe 25 cm | 0,231 mm / 57 | 0,089 mm / 0 | 0,194 mm / 32 |
| Ring 400 px hartkantig, Umriss 25 cm: max. Abweichung | 1,10 mm | 0,31 mm | 0,31 mm |
| Rundrechteck r = 5 px, 400 px geglaettet, Mittellinie 25 cm: rms / max | 0,158 / 0,669 mm | 0,032 / 0,090 mm | 0,108 / 0,293 mm |
| Rundrechteck r = 1,5 / 3 px, Mittellinie 25 cm: naechster Einstich zur gedachten Spitze | 0,00 / 0,00 mm | 0,40 / 0,53 mm | 0,36 / 0,58 mm |
| alle Testbilder: Knicke / flache Stellen / Einstiche > 1,5 px daneben | 3859 / 4035 / 1239 | 3086 / 1996 / 865 | 7861 / 6286 / 796 |
| Koi, Umriss 25 cm: Einstiche > 2,5 px neben der Kante (davon im leeren Papier) | 14 (13) | 2 (1) | 1 (0) |
| Skelett-Party, Umriss 25 cm: dasselbe | 31 (27) | 7 (1) | 6 (0) |
| Stickfoto (Leinen), Umriss 8 cm: Stiche < 0,8 mm | 27 % | 8 % | 6 % |
| 42 echte Vorlagen x 6 Faelle gegen "ohne Haken": besser / gleich / gemischt / schlechter | 143 / 48 / 44 / 17 | 175 / 51 / 18 / 8 | |

Gerade Linien aus hochaufloesenden Vorlagen, Kreise, Kurven und echte Ecken
(Rechteck bei 8 cm: Einstich auf jeder Ecke) sind unveraendert gut.

**Grenzen.**

- Kleine, **hartkantige** Vorlagen (ohne Kantenglaettung) behalten auf
  sehr flachen Linien etwas von ihrer Treppe: bei 400 px 0-0,09
  Wechsel/10 mm (wie vorher), bei Winzvorlagen (80 px) 0,2-0,6 statt
  0,1-0,15 - der Preis dafuer, dass Kurven dort rund bleiben.
- Weich auslaufende Dornspitzen (z.B. Tribal-Rabe) werden weiter bis in den
  hellgrauen Auslauf verlaengert (Einstiche 1-2 mm hinter der 50-%-Kante,
  aber auf Tinte, nicht auf leerem Papier).
- Echte, beim Rastern gekappte Spitzen (Blatt, Dorn, 25-45 Grad) werden
  nicht mehr ganz verworfen, sondern bis dorthin gezogen, wo ein Keil dieser
  Oeffnung seine Spitze haette (Nachpruefung 28.09.: Abstand zur echten
  Spitze bei 25 cm 0,60 -> 0,25 mm bei 25 Grad, 0,35 -> 0,16 mm bei 35 Grad).
  Auf sehr unscharfen Vorlagen bekommt dadurch auch mal eine weich
  gerundete Ecke eine Spitze (1,5-2,5 Arbeitspixel hinter der Kante).
- Hartkantige Vorlagen: Ringe und Ringloecher werden durch die
  Treppen-Weichzeichnung minimal kleiner (Innenkante im Mittel ~0,1 mm bei
  25 cm, hoechstens ~0,4 Arbeitspixel) - dafuer sind sie rund statt eckig.
- Gefuellte Rundrechtecke mit Eckradius unter ~3 Arbeitspixeln bekommen im
  Umriss weiter eine spitze Ecke: das ist von der Weichzeichnung einer
  echten Ecke nicht zu unterscheiden (bei 25 cm unter 1 mm Radius).
- Kleine Ringloecher bei hochskalierten Vorlagen schrumpfen noch etwas
  (Innenkante ~0,1-0,16 mm nach innen bei 25 cm, ohne Haken ~0,05-0,1).
- **Wackelige Striche** in der Vorlage bleiben leicht wackelig: der
  Auto-Screenshot ist im "Stickerei-Look" gezeichnet und schwankt selbst um
  0,15-0,3 mm - daher 0,7-1,1 statt 0 Wechsel.
- Mittellinien-Ecken werden bei 25 cm nur teilweise exakt getroffen (das
  Skelett erreicht spitze Winkel nicht ganz). Sehr grosse, flache Boegen
  koennen aus kurzen geraden Stuecken bestehen (Abweichung unter 0,04 mm).
- Winzschrift (2-5 mm) als Kontur: Abdeckung 0,89 -> 0,85.
- Kostet **+0,15-0,3 s** je Umwandlung (der Server wandelt fuer die
  Motivbreite zweimal um); eine 15 000-Punkte-Spirale als One-Line braucht
  etwa 1,6 s.
- Gespeicherte Muster aendern sich nicht - wer das neue Ergebnis will, muss
  das PNG neu umwandeln.

### Sprungfaeden vermeiden (Sprungreihenfolge + Entrauschen)

Kontur und Mittellinie zerlegen ein Motiv in viele getrennte Pfade (jeder
Buchstabe, jede Verzierung einzeln). Frueher wurden die in der zufaelligen
Bild-Scan-Reihenfolge genaeht - da diese Maschine keinen Fadenabschneider hat,
blieb jeder Sprung als sichtbarer Faden quer ueber dem Motiv liegen.

- **Sprungreihenfolge optimieren** (Standard: an) arbeitet in drei Stufen:

  1. *Greedy-Naechster-Nachbar* als Startloesung - jeder Sprung geht zur
     raeumlich naechsten offenen Kontur. Bei geschlossenen Konturen wird der
     Startpunkt auf der Schleife rotiert, bei offenen Linien noetigenfalls
     die Laufrichtung gedreht.
  2. *2-opt-Verbesserung* gegen die bekannte Greedy-Schwaeche: Greedy bedient
     alles in der Naehe und muss am Ende einige sehr weite Spruenge machen,
     um vergessene Bereiche nachzuholen - genau die langen Faeden quer durchs
     Motiv. 2-opt dreht Teilstuecke der Reihenfolge um und behaelt die
     Aenderung, wenn die Sprungstrecke kuerzer wird. Das ist billig, weil bei
     einer solchen Umkehrung alle Uebergaenge INNERHALB des Teilstuecks
     gleich lang bleiben - nur die zwei Nahtstellen aussen aendern sich.
  3. *Feinschliff der Einstiegspunkte*: nach dem Umsortieren wird die Drehung
     jeder geschlossenen Kontur neu gewaehlt, jetzt mit Blick auf Vorgaenger
     UND Nachfolger (bei einer Schleife ist Einstieg = Ausstieg).

  Gemessen an zwei Testmotiven (Kontur- und Mittellinien-Verfahren):
  Gesamt-Sprungstrecke 58-88 % kuerzer, der **laengste** Einzelsprung faellt
  von rund 90-108 mm auf 30-40 mm. Genau der ist es, der als langer Faden
  quer ueber dem Motiv sichtbar wird.

- Zusaetzlich werden **Splitter verworfen** (Konturen/Skelett-Stummel kuerzer
  als zwei Stiche): sie kosten je einen Sprung hin und einen zurueck, tragen
  aber keine sichtbare Naht bei.
- Liegt der naechste Pfad **naeher als eine Stichlaenge**, wird der Uebergang
  als normaler Stich genaeht statt als Sprung. Physikalisch aendert das
  nichts (es gibt ohnehin keinen Fadenabschneider), aber es ist sauber
  vernaeht statt ein loser Faden - und die Zahl der Spruenge sinkt.

In der Vorschau werden Spruenge **gepunktet und gedimmt** gezeichnet, Naehte
durchgezogen. Vorher sahen beide identisch aus, wodurch ein Motiv mit vielen
Konturen wie ein Liniengewirr wirkte.
- **Entrauschen (mm)** (Standard: 0.6) entfernt Rauschflecken unterhalb dieser
  Kantenlaenge vor der Konturerkennung - typischerweise Stoffstruktur bei
  abfotografierten Motiven, die sonst jeweils eine eigene Mini-Kontur mit
  eigenem Sprung ergeben. Bei sehr feinen echten Details (winzige Punkte im
  Motiv) kleiner stellen, 0 schaltet es ab.

## Bereiche wegradieren

In der Arbeitsflaeche lassen sich Teile des Musters direkt in der Vorschau
loeschen - nuetzlich, wenn die Bilderkennung Fragmente erzeugt hat, die nicht
mitgestickt werden sollen. Drei Auswahlformen in der Werkzeugleiste ueber der
Zeichenflaeche:

- **Rechteck** - aufziehen
- **Kreis** - vom Mittelpunkt nach aussen ziehen
- **Frei** - beliebigen Bereich umfahren (auch konkav)

Nochmal auf dasselbe Werkzeug klicken (oder `Esc`) schaltet zurueck auf
Ansicht/Verschieben. **Rueckgaengig** nimmt die letzte Loeschung zurueck,
**Zuruecksetzen** stellt das ganze Muster wieder her.

Zwei Eigenschaften, die dabei wichtig sind:

- **Groesse und Lage aendern sich nie.** Die Anpassung rechnet weiter gegen die
  Bounding-Box *vor* der ersten Loeschung (`_base_bounds()` in `server.py`).
  Ohne das wuerde jede Loeschung die Bezugsflaeche verkleinern und den Rest auf
  dieselbe Zielbreite hochskalieren - stehengebliebene Stiche wuerden also
  ploetzlich groesser und verschoben.
- **Getestet wird in Vorschau-Koordinaten**, nicht rueckwaerts gerechnet: die
  Stiche werden mit genau der Transformation nach vorne gerechnet, die auch die
  Vorschau erzeugt hat (`erase.py`). Was umrandet aussieht, verschwindet auch -
  unabhaengig von Skalierung und Spiegelung.

Farbwechsel-Kommandos werden nie geloescht (sie tragen die Koordinate 0,0 und
wuerden sonst mitgehen, sobald jemand um die Rahmenmitte herum auswaehlt).
Faellt mitten aus einer Naht ein Stueck weg, wird der erste Stich danach zum
JUMP hochgestuft - die Naht ist dort schliesslich unterbrochen.

## Eigene Linien hinzufuegen

Zwei weitere Werkzeuge in derselben Leiste: **gerade Linie** (von A nach B
ziehen) und **Freihandlinie**. Beim Ziehen wird die entstehende Naht direkt
so angezeigt, wie sie spaeter aussieht.

Eingefuegt wird die Linie nicht stur am Ende, sondern an der Stelle der
Stichfolge, an der sie **die geringste zusaetzliche Wegstrecke** erzeugt -
auch die umgekehrte Laufrichtung wird geprueft. Haengte man sie ans Ende,
muesste die Maschine nach dem letzten Stich quer durchs Motiv zum Anfang der
neuen Linie fahren und danach wieder zurueck: man wuerde sich also genau die
langen Sprungfaeden einhandeln, die der Rest des Programms vermeidet.

## Waehrend des Stickens bearbeiten

- **Waehrend der Auftrag laeuft**, sind alle Bearbeitungswerkzeuge gesperrt
  (Server antwortet mit einer erklaerenden Meldung, die Oberflaeche deaktiviert
  die Knoepfe).
- **In der Pause** ist Bearbeiten erlaubt, aber nur fuer noch nicht Genaehtes.
  Bereits ausgefuehrte Stiche liegen schon im Stoff - sie aus der Liste zu
  nehmen wuerde nur die Buchhaltung des Feeders gegenueber der Realitaet
  verschieben. Die Grenze ist `feeder.resume_index`; die Oberflaeche zeigt sie
  an ("Aenderungen sind ab Stich N moeglich").
- Nach jeder Aenderung in der Pause wird die Rest-Stichliste im Feeder
  ausgetauscht (`feeder.replace_steps`), damit ab dem Fortsetzen wirklich das
  bearbeitete Muster genaeht wird. Der Austausch ist nur erlaubt, wenn der
  Feeder-Thread die Pause bestaetigt hat (`_paused_ack`) und die Liste
  nachweislich nicht anfasst.

## Kritische Sprungstellen finden und ausbessern

Das ist die wichtigste Sicherheitspruefung des Projekts, und sie ist
**optional**: sie verhindert das Starten nicht. Wer die Fehlstellen bewusst
in Kauf nehmen will, laesst den Haken einfach weg.

### Warum es das braucht

Die Naehmaschine laeuft mit konstanter Geschwindigkeit und laesst sich von
hier aus nicht bremsen. Zwischen zwei Nadeleinstichen hat der Rahmen ein
festes Zeitfenster - schafft er die Strecke nicht, sticht die Nadel in den
noch fahrenden Stoff: verbogene Nadel, Fadenriss oder verlorene Schritte.

Das Zeitmodell in `jumps.py` bildet die Firmware exakt ab, es ist keine
Schaetzung: `doMove()` benutzt MultiStepper, und MultiStepper faehrt mit
KONSTANTER Geschwindigkeit ohne Rampe. Beide Achsen kommen gleichzeitig an,
die Dauer bestimmt also die Achse mit dem laengsten Weg:

```
t = max(|dx|, |dy|) / MOVE_SPEED
```

Das ist die Tschebyschew-Distanz, nicht die euklidische - eine reine
Diagonale dauert genauso lang wie die entsprechende Einzelachsfahrt. Als
Grenze gilt dieselbe Schwelle, die die Firmware live ueberwacht (Warnung
`W FAST`): hoechstens die halbe Nadelperiode.

Daraus folgen ueberraschend enge Grenzen (bei 80 Steps/mm und
MOVE_SPEED = 6000):

| Naehgeschwindigkeit | max. Weg je Stich |
|---|---|
| 300/min | 7.50 mm |
| 600/min | 3.75 mm |
| 900/min | 2.50 mm |

Ein optimierter Sprung von 30 mm liegt bei 600/min also **achtmal** ueber dem
Machbaren. Deshalb ist diese Pruefung so wichtig.

Mitgeprueft wird auch die **Anfahrt vom Zentrum zum ersten Stich** - jeder
Auftrag faehrt zuerst auf das vermessene Zentrum (`machine.center()`), und
dieser erste Weg kann quer durch den ganzen Rahmen gehen. Er wird leicht
uebersehen, ist aber eine echte Bewegung.

### Bedienung

Haken "Kritische Spruenge pruefen" unter der Zeichenflaeche. Die betroffenen
Strecken werden orange hervorgehoben, mit einem Ring am Zielpunkt, damit man
sie auch im dichten Muster findet. Die zugrunde gelegte Geschwindigkeit
stellst du im Tab Konfiguration unter "Naehmaschine" ein; laeuft oder pausiert
gerade ein Auftrag, wird stattdessen die **wirklich gemessene** Nadelperiode
benutzt (die Anzeige sagt dazu "gemessen").

### Wo das Sticken anfaengt (wichtiger Fix)

Die Pfad-Reihenfolge wurde frueher ab **(0,0) in Bildkoordinaten** optimiert -
das ist die linke untere Bildecke, nicht die Rahmenmitte. Die Maschine faehrt
aber immer zuerst auf das gemessene Zentrum. Folge: der allererste Weg war
regelmaessig eine lange Diagonale von der Mitte in eine Ecke - ein kritischer
Sprung, den es gar nicht braucht.

`_order_paths()` startet die Suche jetzt in der **Mitte des Motivs**
(`paths_center()`). Am Drachen-Testmotiv faellt der erste Weg dadurch von
**49.6 mm auf 2.0 mm**, die Zahl kritischer Stellen von 19 auf 17.

### Ausbessern: erst umsortieren, dann unterteilen

**"Automatisch ausbessern"** arbeitet in zwei Stufen:

1. **Umsortieren** (`reorder_for_short_moves`): als naechstes wird immer das
   raeumlich naechstgelegene Nahtstueck genaeht, beide Laufrichtungen werden
   geprueft. Dadurch entstehen viele weite Wege gar nicht erst - das ist
   deutlich besser, als eine lange Verbindung nachtraeglich abzunaehen.
   Farbwechsel sind dabei feste Grenzen: innerhalb eines Farbblocks darf
   umsortiert werden, darueber hinweg nie (sonst waere das Muster in der
   falschen Garnfarbe genaeht).
2. **Unterteilen** (`repair_pattern`): was danach immer noch zu weit ist,
   wird in mehrere kleine, genaehte Teilstuecke zerlegt.

Der Preis der zweiten Stufe ist ehrlich: der Faden liegt danach sichtbar auf
diesen Verbindungsstrecken. Ein loser Sprungfaden waere bei konstanter
Maschinengeschwindigkeit aber gar nicht erst sauber entstanden.

### Die Optimierungen im Dropdown - und drei Fehler darin (behoben)

> **Historisch.** Die Auswahlliste (Ein Zug / Entlang Linien / Reihenfolge)
> ist durch "Spruenge entfernen" ersetzt - siehe *Spruenge nur noch zwischen
> Inseln*. Der Abschnitt bleibt stehen, weil er erklaert, warum der alte Weg
> nicht reichte.

Unter der Sprungpruefung liegt ein Auswahlfeld mit vier Verfahren. Sie waren
alle bereits eingebaut, haben die Lage aber teilweise **verschlimmert**: auf
den Testmotiven verdoppelte "Ein Zug (Eulerweg)" die Zahl kritischer Stellen
statt sie zu senken (18 -> 83 bei grober Stichlaenge). Ursache waren drei
echte Fehler:

1. **Der Eulerweg lief teilweise verkehrt herum.** Hierholzer liefert eine
   Kantenfolge, aber der Startknoten ging verloren. Bei der ersten Kante `(a,b)`
   ist dann nicht entscheidbar, ob sie vorwaerts oder rueckwaerts durchlaufen
   wird - und wer falsch raet, steht anschliessend am falschen Ende und haengt
   **jede weitere Kante verkehrt herum an**. Das Ergebnis waren Verbindungen
   quer durchs Motiv, und zwar als ganz normale **Naht** markiert, nicht als
   Sprung. Wer nur Spruenge zaehlt, sieht sie nicht - die Maschine faehrt sie
   trotzdem. Von 83 kritischen Stellen waren 81 solche Phantom-Naehte.
2. **Die Verschmelzungstoleranz wuchs unbegrenzt mit.** Sie wurde als
   2.5 x mittlere Stichlaenge berechnet; bei 3.5 mm Stichlaenge sind das
   6.65 mm. Punkte, die 6 mm auseinanderliegen, wurden dadurch zu einem Knoten
   verschmolzen - und die Luecke dazwischen als ein einzelner Stich genaeht.
   Bei 600 Stiche/min sind aber nur 3.75 mm erlaubt.
3. **"Entlang vorhandener Linien verbinden" hat nie etwas verbunden.** Zum
   Nachschlagen des Knotens wurde `node_id()` benutzt - das legt einen neuen
   Knoten an, wenn keiner passt. Der haengt an keiner Kante, jede Wegsuche von
   dort kam leer zurueck. Auf allen vier Testmustern: `bridged: 0`.

Behoben, und gegen Rueckfall abgesichert (Tests in `tests/test_stitching.py`):
Der Eulerweg bekommt den Startknoten mit, die Toleranz ist bei 3 mm gedeckelt
und zusaetzlich an die Bewegungsgrenze gebunden, verbleibende Luecken werden
in ausfuehrbare Schritte unterteilt, und `_Graph.find()` schlaegt nach ohne
anzulegen.

**Ausserdem verbessert: "Reihenfolge auf kurze Wege".** Vorher reines
Greedy-Naechster-Nachbar; das laesst systematisch einzelne Stuecke liegen und
muss am Ende quer durchs Motiv zurueck (laengster Restsprung: 151 mm). Jetzt
Greedy + **2-opt** (Teilstueck der Reihenfolge umdrehen, Laufrichtungen
mitdrehen) + **Or-opt** (einzelnes Stueck woanders einsetzen). Die 2-opt-Stufe
rechnet nur die Differenz an den beiden Nahtstellen - innerhalb des
umgedrehten Stuecks aendert sich nichts, weil die Distanz symmetrisch ist.

Das Ziel ist dabei **lexikographisch**: zuerst die Zahl der kritischen
Stellen, erst danach die Gesamtstrecke. Ohne das minimiert das Verfahren nur
die Summe und tauscht gern viele kurze gegen einen sehr weiten Sprung.
Zusaetzlich gilt: ist die neue Reihenfolge nicht besser als die
Ausgangsreihenfolge, bleibt die Ausgangsreihenfolge stehen. Stickdateien aus
richtigen Digitalisierprogrammen sind oft schon gut sortiert - das Umsortieren
darf sie nicht verschlechtern.

**Ein weiterer Fehler dabei:** beim Umdrehen eines Nahtstuecks wanderte dessen
JUMP-Markierung mit ans falsche Ende und lag danach mitten in der Naht. Daher
kam die Beobachtung, dass "Sprungreihenfolge optimieren" die Sprungzahl
scheinbar erhoeht (52 -> 73). Sie war nie erhoeht, nur falsch markiert.

#### Gemessen an den echten Mustern

170 x 100 mm Rahmen, 600 Stiche/min. "Sprungfaden" = Summe aller Bewegungen,
die zu weit fuer das Zeitfenster der Nadel sind - egal, ob als Sprung oder
als Naht markiert.

| Muster | | kritisch | laengster | Sprungfaden |
|---|---|---|---|---|
| bullit.dst | unveraendert | 58 | 6.9 mm | 315 mm |
| | Reihenfolge | 24 | 8.7 mm | 155 mm |
| | **Reihenfolge + Ein Zug** | **6** | 15.3 mm | **45 mm** |
| bullit1v2 | unveraendert | 12 | 73.1 mm | 247 mm |
| | **Reihenfolge + Ein Zug** | **6** | 48.9 mm | **110 mm** |
| bullit1 | unveraendert | 18 | 61.9 mm | 272 mm |
| | **Reihenfolge + Ein Zug** | **11** | 29.2 mm | **149 mm** |
| weinglas | unveraendert | 0 | - | 0 mm |
| | Ein Zug | 0 | - | 0 mm (0 Spruenge) |

Die empfohlene Reihenfolge ist also: **erst "Reihenfolge auf kurze Wege",
dann "Ein Zug (Eulerweg)"**.

### Warum "kritisch" bei grossen Motiven nie ganz auf null geht

Bei 600 Stiche/min darf eine Bewegung hoechstens 3.75 mm weit sein. Damit ist
praktisch **jeder** Weg zwischen zwei wirklich getrennten Motivteilen
kritisch. Auf null kommt man deshalb nur ueber einen der drei Wege: gar keine
getrennten Teile (Eulerweg), die Verbindung abnaehen ("Automatisch
ausbessern"), oder an diesen Stellen langsamer naehen.

### Von Hand aufpassen statt ausbessern

Bei nur wenigen kritischen Stellen ist es oft die bessere Wahl, an genau
diesen Stellen kurz das Pedal zurueckzuziehen. Dafuer zeigt die Oberflaeche
eine **Vorwarnung**: wie viele Stiche und wie viele Sekunden bis zur
naechsten kritischen Stelle - und **wie langsam die Maschine dort hoechstens
laufen darf** (z.B. "34.56 mm -> dort hoechstens 65 Stiche/min"). Die Anzeige
laeuft waehrend des echten Stickens mit und faerbt sich ein, wenn es
knapp wird.

### Ablauf durchspielen

Mit "Ablauf durchspielen" laesst sich das Muster **ohne echtes Sticken**
zeitlich abfahren: ein Regler bzw. Abspielknopf laeuft in Echtzeit durch die
Stichfolge, zeigt Uhrzeit, Position und dieselbe Vorwarnung. So kann man
vorher planen, wann man langsamer treten muss.

Die Position wird dabei aus der **verstrichenen Zeit** berechnet, nicht pro
Timer-Tick hochgezaehlt: Browser drosseln Timer in Hintergrund-Tabs, ein
Zaehler liefe dann zu langsam und genau die Zeitangabe waere falsch, um die
es hier geht.

### Start / Pause / Stop

- **Start** ist immer ein Neuanfang: Fortschritt, Nahtspur, Warnungen, der
  Countdown zur naechsten kritischen Stelle und ein gespeicherter Alt-Auftrag
  werden verworfen.
- **Pause** haelt an, nochmal gedrueckt ("Weiter") laeuft es an derselben
  Stelle weiter - ohne Verlust des Fortschritts.
- **Stop** beendet und setzt zurueck.

### Stichart: dickere Linien

Ein duenner Faden (Madeira 60) traegt nur ein paar Zehntel Millimeter auf -
eine einzelne Naht bleibt hauchduenn. Im Muster-Reiter stehen drei Stricharten
zur Wahl (nur bei Kontur/Mittellinie, eine Flaechenfuellung ist bereits
flaechig):

- **Einfach** - eine Naht entlang der Linie.
- **Dreifach** - dieselbe Bahn dreimal (vor, zurueck, vor). Die Linie wirkt
  kraeftiger und deckender, wird aber nicht wirklich breiter. Alle Bewegungen
  bleiben klein, mechanisch am schonendsten.
- **Satin** - die Nadel pendelt quer zur Linie und rueckt dabei jeweils ein
  kleines Stueck vor. Das ist das Standardverfahren fuer dicke Schrift und
  Konturen und ergibt eine geschlossene, wirklich breite Naht.

Ein frueherer Ansatz, die Linie mehrfach parallel versetzt zu umlaufen, ist
verworfen: das naeht das ganze Motiv mehrfach ab, statt die Linie an Ort und
Stelle breiter zu machen.

**Satinbreite ist durch die Naehgeschwindigkeit begrenzt.** Jeder
Pendelschlag ist etwa so gross wie die Breite und muss zwischen zwei
Nadeleinstichen geschafft werden - es gilt dieselbe Rechnung wie bei den
kritischen Spruengen:

| Naehgeschwindigkeit | max. Satinbreite |
|---|---|
| 200/min | 11.25 mm |
| 300/min | 7.50 mm |
| 600/min | 3.75 mm |
| 900/min | 2.50 mm |

Die Breite wird deshalb automatisch auf das Machbare **begrenzt** und der
Hinweis nennt beides: die tatsaechlich angewendete Breite und wie langsam man
naehen muesste, um die gewuenschte zu bekommen. Umgekehrt zeigt er bei jeder
eingestellten Breite die dafuer hoechstzulaessige Geschwindigkeit an - so
laesst sich vorher planen.

Die **Satin-Dichte** ist der Vorschub je Pendelschlag (Vorgabe 0.4 mm, also
etwa Fadenbreite). Sie bestimmt die Stichzahl; die Breite tut das nicht.

Zur Aufloesung: ein Motorschritt sind bei 80 Steps/mm **0.0125 mm**. Die
Eingabe arbeitet in 0.1-mm-Schritten - feiner waere nicht mehr sichtbar, da
der Faden selbst 0.4 mm auftraegt und ein riemengetriebener Rahmen etwas
Spiel hat.

In der Vorschau werden Naehte in echter Fadenstaerke gezeichnet, eine
Satinnaht sieht dort also auch wirklich breit aus.

### Vernaehstiche

Im Tab Konfiguration unter "Naehmaschine". Zusaetzliche Nadelstiche auf
derselben Stelle, je am Anfang und am Ende - der Rahmen bewegt sich dabei
nicht, die Maschine sticht mehrfach ins selbe Loch und verknotet den Faden
dort. Sie werden bewusst erst beim Start an die Stichliste gehaengt und
nicht ins Muster geschrieben: die Liste bleibt damit 1:1 zum Muster, worauf
sich Radierer und Pause-Bearbeitung verlassen.

### Abgerundete Rahmenecken

Rahmen-Presets haben einen optionalen **Eckenradius**. Das Muster wird dann
so weit verkleinert, dass auch seine Ecken innerhalb der Rundung bleiben -
sonst wuerde ueber den Rahmenrand gestickt. Der groesste passende Massstab
wird per Intervallhalbierung bestimmt (`_max_scale_rounded` in
`transform.py`): die Bedingung ist stueckweise definiert (gerade Kante vs.
Ecke), und ein Rechenfehler hiesse hier, dass die Nadel den Rahmen trifft.
Die Vorschau zeichnet die Rundung mit.

### Zum ersten Stich fahren

Der Knopf faehrt den Rahmen auf die Startposition des Musters - auf dem
**kuerzesten Weg**. Die Firmware kennt ihre absolute Position (STATUS), also
wird direkt von dort aus gefahren; nur wenn sie nicht abfragbar ist, wird
ueber CENTER referenziert.

Genau denselben Weg benutzt auch "Sticken starten". Steht der Rahmen also
schon auf dem ersten Stich, bewegt der Start ihn **gar nicht mehr**. Frueher
fuhr er dort erst zurueck zur Mitte und wieder hin - was den bereits
eingefaedelten Faden verzogen hat.

**Wichtig, und frueher falsch:** "Sticken starten" hat den Rahmen
bedingungslos wieder zentriert und damit diese Positionierung zunichte
gemacht - der erste Nadelstich zog den Rahmen dann quer zum Startpunkt,
waehrend die Nadel bereits naehte. Beide Wege benutzen jetzt dieselbe
Funktion (`_goto_first_position`), der Rahmen steht beim ersten Nadelstich
also wirklich schon auf dem ersten Stich. Dadurch faellt auch der bisherige
"kritische Sprung" ganz am Anfang weg.

## Oberflaeche: Karten einklappen, Arbeitsflaeche waechst mit

Jede Bedienkarte laesst sich per Klick auf ihre Ueberschrift einklappen; der
Zustand wird im Browser gemerkt. Nach dem Verbinden klappt sich die Karte
"Verbindung" automatisch zu - sie wird danach normalerweise nicht mehr
gebraucht.

Das ist nicht nur Aufraeumen: die Bedienkarten liegen in Spalten **fester
Breite**. Passen die verbleibenden Karten in weniger Spalten, wird der linke
Bereich schmaler und die Arbeitsflaeche bekommt die frei gewordene Breite
(`layoutOps()` in `index.html` verteilt die Karten dazu neu). Zwei
eingeklappte Karten bringen der Vorschau also real mehrere hundert Pixel.

Damit das Muster dabei **nie verzerrt** wird, ist die Zeichenflaeche
aufloesungsgekoppelt: ein `ResizeObserver` setzt das Canvas-Bitmap immer exakt
auf die tatsaechliche Anzeigegroesse mal Geraeteaufloesung. Frueher war das
Bitmap fest und wurde vom Browser in eine anders geformte Box gequetscht -
genau die Verzerrung, die es zu vermeiden gilt. Zusaetzlich benutzt die
Darstellung **einen** gemeinsamen Massstab fuer beide Achsen, sodass eine
breitere Flaeche das Bild nur groesser, nie breiter macht.

Die Live-Messwerte (Stiche, Restzeit, Tempo, Farbwechsel, Position) stehen in
der Kopfleiste statt in einer eigenen Karte - so sind sie auch beim Arbeiten
im Tab "Konfiguration" sichtbar, und die rechte Spalte gehoert ganz der
Arbeitsflaeche.

## Kamera-Overlay

Blendet das Live-Bild einer Kamera hinter die Vorschau, um das Muster auf dem
echten Kleidungsstueck zu platzieren. Zu finden unter der Zeichenflaeche
("Kamera-Overlay" aufklappen).

Wichtige Eigenschaften der Umsetzung:

- **Transformiert wird das Kamerabild, nicht das Muster.** Dadurch bleiben
  Zoom, Verschieben, Zeigerposition und der Radierer bei eingeschaltetem
  Overlay ganz normal benutzbar. (In der ersten Fassung rechnete umgekehrt
  das Muster in Kamerakoordinaten - das setzte all das ausser Kraft.)
- **Die Ausrichtung ist in Millimetern gespeichert**, nicht in Pixeln. Die
  Zeichenflaeche aendert ihre Pixelgroesse jetzt staendig (Fenstergroesse,
  ein-/ausgeklappte Karten); eine Pixel-Kalibrierung waere danach jedes Mal
  falsch. Der Kalibrierwert sagt schlicht: *wo (in Maschinen-Millimetern)
  liegt die Bildmitte der Kamera*. Nachgemessen bleibt die Ausrichtung ueber
  alle Zoomstufen und Groessenaenderungen stabil.
- **Kameraauswahl**: an Maschinen mit mehreren Kameras (eingebaute + USB)
  wuerde sonst blind die falsche genommen. Die Auswahl wird gemerkt.
- **Ausrichten-Modus**: erst wenn er aktiv ist, verschiebt Ziehen das
  Kamerabild (und Scrollen skaliert es). Sonst bedient man wie gewohnt die
  Ansicht.
- **Standbild**: friert das Bild ein - ein wackelndes Livebild laesst sich
  kaum sauber ausrichten.
- **Deckkraft** und **Spiegeln** (fuer Kameras, die von vorn auf den Rahmen
  schauen), sowie Drehung in 0,5-Grad-Schritten.
- Der Stream wird beim Verlassen der Seite gestoppt, damit die Kameralampe
  nicht anbleibt.

Praktisches Vorgehen: Rahmen-Preset waehlen (die Rahmenkontur wird auch ohne
geladenes Muster gezeichnet), Kamera starten, "Ausrichten" einschalten, dann
Ziehen/Scrollen/Drehen, bis die eingeblendete Rahmenkontur mit dem echten
Rahmen im Kamerabild deckungsgleich ist.

## Muster speichern und wiederverwenden

Ueber dem Muster-Reiter liegt ein Auswahlfeld mit allen gespeicherten
Mustern. "Speichern" legt das aktuelle Muster **inklusive aller
Bearbeitungen** unter `stitchhost/data/muster/` ab; das Auswahlfeld laedt es
spaeter direkt wieder. "Neu konvertieren" braucht man damit nur noch fuer ein
wirklich neues Bild.

Aendert man einen Bildparameter (Stichlaenge, Stichart, Breite ...), wird
automatisch neu gerechnet - **von Hand gezeichnete Linien bleiben dabei
erhalten**. Nur wenn Bereiche wegradiert wurden, geht das nicht: die
geloeschten Stiche entstehen bei der neuen Umrechnung schlicht wieder. Dann
leuchtet stattdessen "Neu konvertieren" auf und sagt, was verloren geht.

Die **Ansicht** (Zoom und Ausschnitt) bleibt bei einer Neuberechnung stehen -
zurueckgesetzt wird sie nur beim Laden eines wirklich neuen Musters.

## Rechenanzeige: was gerade laeuft und seit wann

Die Umwandlung laeuft im Server, der Browser wartet nur auf die Antwort. Ohne
Rueckmeldung ist eine lange Rechnung nicht von einem Absturz zu
unterscheiden - bei One-Line-Art war das der Fall.

Waehrend Bildumwandlung und Sprungvermeidung liegt deshalb eine Karte ueber
der Arbeitsflaeche mit:

* **Was** gerade laeuft ("Bild wird umgewandelt")
* **Welcher Schritt** - im Klartext, nicht als Prozentzahl aus dem Nichts:
  "Skelett wird gebildet", "Kreuzungen werden verbunden (709 Aeste)",
  "Eulerweg: 182 von 276 Verzweigungen verbunden"
* **Wie lange schon** - die laufende Uhr ist der einzige Beweis, dass
  wirklich noch gerechnet wird. Sie laeuft im Browser, damit sie auch dann
  weiterzaehlt, wenn ein einzelner Schritt lange ohne neue Meldung rechnet.
* Ein Balken, der nur dann einen Prozentwert zeigt, wenn wirklich einer
  bekannt ist (z.B. beim Eulerweg). Sonst laeuft er unbestimmt durch - ein
  erfundener Prozentwert waere schlechter als keiner.

Technisch: der Server haelt den Stand in `_progress`, `GET /api/progress`
liefert ihn. Das funktioniert waehrend der Rechnung, weil FastAPI normale
`def`-Endpunkte in einem Threadpool ausfuehrt - die Umwandlung blockiert also
nicht die ganze Anwendung.

### Der eigentliche Grund fuer die 10 Minuten

Die Anzeige war nur die halbe Antwort. Zwei Engpaesse haben One-Line-Art bei
verzweigten Motiven unbrauchbar langsam gemacht:

1. **Kantenlaengen wurden millionenfach neu berechnet.** Die Wegsuche fragte
   dieselbe Kante immer wieder nach ihrer Laenge und summierte jedes Mal die
   komplette Punktfolge neu auf: 278 Millionen Abstandsberechnungen. Jetzt
   wird jede Laenge einmal gerechnet und gemerkt.
2. **Fuer jedes Knotenpaar lief eine eigene Wegsuche.** Ein einziger
   Dijkstra-Lauf ab einem Knoten liefert bereits die Entfernung zu ALLEN
   anderen - bei n ungeraden Knoten wurden daraus faelschlich n^2 Laeufe
   (gemessen: 19.499 statt rund 280).
3. Danach trat ein dritter Engpass hervor: die **Verzweigungssuche** prueft
   jeden Punkt gegen jede Endstelle - 36,7 Millionen Vergleiche. Sie benutzt
   jetzt dasselbe Raster wie der Graph und prueft nur die neun Nachbarzellen.
   Dass das Ergebnis identisch bleibt, sichert ein Test gegen die
   vollstaendige Pruefung ab (150 Zufallsfaelle, 0 Abweichungen).

Gemessen an einem stark verzweigten Testmotiv (140 Linien, 900x900 px):

| Stand | Dauer |
|---|---|
| vorher | 83.70 s |
| nur Laengen gespeichert + ein Dijkstra-Lauf | 1.34 s |
| zusaetzlich Raster bei der Verzweigungssuche | **0.43 s** |

Das Ergebnis ist dabei unveraendert - gleiche Stichzahl, gleiche Sprungzahl.

## Stickdateien: exakt laden, anzeigen, sticken

Stickdateien sind der wichtigste Eingang dieses Projekts - vor allem die aus
**Stickprogramm2** (PNG -> DST mit PEmbroider). Diese Dateien bilden das Muster
bereits im Detail ab: 10.000 bis 27.000 Stiche, Median-Stichlaenge 0,4 bis
1,3 mm, tausende Stiche unter 0,3 mm. Alles, was daran skaliert, rundet oder
ausduennt, zerstoert sie sichtbar.

Details, Messungen und Entscheidungen: [`docs/umbau-vorschau-und-spruenge.md`](docs/umbau-vorschau-und-spruenge.md).

### Was vorher passierte

Nachgemessen an den eigenen Dateien, Karpfen 132,7 x 114,9 mm:

| Ursache | Wirkung |
|---|---|
| Zentrierung auf die Bounding-Box, bei jeder Anfrage neu | Stickprogramm2 legt den Ursprung 5,7 mm neben die Box-Mitte |
| Breitenfeld rundet auf 0,1 cm und wird zurueckgeschickt | Massstab 1,00226, ohne dass man etwas verstellt hat |
| Rahmenanpassung verkleinert still | Motiv kleiner als die Datei |
| Vernaehstiche werden immer ergaenzt | 6 Stiche mehr, obwohl die Datei eigene hat |
| Vorschau passt sich dem Rahmen an | 2,6 px/mm, Faden deckend auf >= 1,1 px -> Klumpen |

Zusammen **bis 5,8 mm** Abweichung - bei einem Muster, dessen Stiche im Median
0,4 mm lang sind.

### Die Regeln jetzt

1. **Es wird nie skaliert.** Eine andere Groesse heisst *neu erzeugen*: PNG
   neu konvertieren, SVG neu abtasten, Stickdatei in Stickprogramm2 - nur dort
   wird die Stichdichte passend neu berechnet. Bei einer Stickdatei ist das
   Groessenfeld deshalb nur Anzeige.
2. **Ein fester Anker.** Die Platzierung (Mitte der Bounding-Box) wird einmal
   beim Laden bestimmt und aendert sich durch keine Bearbeitung mehr.
3. **Ganzzahlig und exakt.** DST speichert in 0,1 mm = genau 8 Schritte bei
   80 Schritten/mm. Der Anker wird einmal auf ganze Schritte gerundet und dann
   abgezogen - jede Relativbewegung der Datei bleibt bitgenau erhalten.
4. **Eine einzige Stichfolge.** Vorschau und Maschine lesen dieselbe Liste. Die
   Vorschau bekommt ganze Schritte, keine gerundeten Millimeter mehr.
5. **Passt nicht -> melden, nicht verkleinern.** Ueberstand in mm je Achse,
   Start gesperrt (auch bei abgerundeten Rahmenecken).

Nachgewiesen an allen elf Dateien in `muster_daten/`: Relativbewegungen,
Kommandofolge und die Liste an die Maschine sind **bitgenau identisch** zur
Datei - auch mit absichtlich falschem Groessenfeld.

### Die Vorschau

Neu geschrieben:

- **Echte Fadenstaerke** (0,4 mm). Unter einem Pixel wird *Teildeckung*
  (Transparenz) gezeichnet statt einer Mindestbreite - so bleibt sichtbar, wie
  dicht ein Muster ist, statt zu einer deckenden Flaeche zu verschwimmen.
- Ab ausreichendem Zoom **Kordel-Darstellung** (dunkle Kante, helle Mitte) und
  **Nadeleinstiche** als Punkte.
- Die Ansicht passt sich standardmaessig dem **Muster** an (Knopf "Muster" /
  "Rahmen" in der Werkzeugleiste).
- Das fertige Muster liegt in einer Zwischenebene. Beim Verschieben wird nur
  diese Ebene versetzt: **0,06 ms je Bild** statt alle Stiche neu zu zeichnen;
  Zoomen mit 14.800 Stichen **6,6 ms**.
- Fortschritt und Vorausschau faerbt der Zeichner selbst ein, statt eine
  zweite Linie ueber das Muster zu legen.

Die Anzeige sagt ehrlich, was man vor sich hat: *exakt wie in der Datei*,
*Datei + N Verbinderstiche* oder *Datei, bearbeitet*. "Alles zuruecknehmen"
stellt die Datei immer exakt wieder her.

## Spruenge entfernen (sprungfreie Wegfuehrung)

Bei dieser Maschine laesst sich die Nadel nicht heben - ein Sprung wird als
gerade Linie quer ueber den Stoff **genaeht**, und ist er laenger als die
Rahmenbewegung zwischen zwei Stichen, sticht die Nadel in fahrenden Stoff.
Jeder Uebergang zwischen zwei Nahtstuecken muss also genaeht werden - die
Frage ist nur, WO der Faden dabei liegt.

Der Knopf **"Spruenge entfernen"** (`stitchhost/routing.py`) entfernt alle
Spruenge. Ausfuehrlich mit allen Messungen und Quellen:
[`docs/spruenge-entfernen.md`](docs/spruenge-entfernen.md).

### Was das Verfahren macht

1. **Fadengraph ohne Verschmelzen** (jeder Stichpunkt ein Knoten, Faeden
   naeher als "verbunden ab" gelten als verbunden).
2. **Inseln an ihren naechsten Punkten verbinden**: minimaler Spannbaum ueber
   die Inseln, Kandidaten aus der Delaunay-Triangulation - der Weg ueber blanken
   Stoff ist damit so kurz wie ueberhaupt moeglich. Frueher wurde dort
   gesprungen, wo die vorige Insel zufaellig endete (bis 105 mm statt 5 mm).
3. **Lagen bleiben erhalten**: was sich in der Datei kreuzend ueberlagert
   (Umriss auf Fuellung, Kreuzschraffur), behaelt seine Reihenfolge. Ein Stueck
   mit innerer Lage (Satin mit Unterlage im selben Stueck) wird nie umgedreht -
   das alte Verfahren hat bei Satin rund die Haelfte der Stuecke umgedreht und
   damit die Unterlage OBEN auf die Decknaht gelegt.
4. **Rundreise** vorwaerts und **rueckwaerts geplant** (Trick aus Ink/Stitch):
   gierige Reihenfolgen muessen am Ende quer zurueck; rueckwaerts geplant liegen
   diese Wege am Anfang, wo die spaetere Naht sie zudeckt. Geschlossene
   Schleifen beginnen dort, wo man ankommt.
5. **Zeitbewusste Verbinder**: Faden, der spaeter noch ueberdeckt wird, ist
   billig; fertige Naht teurer (der Verbinder laege obenauf); blanker Stoff
   teuer. Je Uebergang gewinnt der guenstigere von zwei Wegen: entlang
   vorhandener Faeden oder quer durch eine Flaeche, die spaeter noch gefuellt
   wird (Abdeckungsraster, 0,2 mm). Ein Stueck ueber blanken Stoff darf dabei
   hoechstens 3 mm lang werden - ausser es ist unvermeidlich (Inselbruecke).
6. **Maschinengrenze**: kein Verbinderstich ist laenger, als der Rahmen bei der
   eingestellten Naehgeschwindigkeit zwischen zwei Nadelstichen faehrt. Mit
   "lange Stiche teilen" werden auch zu lange ORIGINALstiche auf ihrer eigenen
   Linie geteilt - mit versetzten Teilungspunkten, damit keine Einstichlinie
   entsteht.
7. **Weite Bruecken** (laenger als "Bruecke bis", Vorgabe 10 mm) werden nicht
   genaeht: vernaehen, Pause zum Fadenabschneiden, Sprung, vernaehen. Nach
   "Weiter" den ersten Stich langsam von Hand kurbeln. 0 = immer naehen.
8. **Vernaehen**, wo ein Fadenanfang oder -ende verschoben wurde (die
   Vernaehstiche der Datei liegen dann womoeglich mitten in der Naht).

Eingefuegte Stiche sind markiert: `connector` (pink in der Vorschau), `tie`
(Vernaehstich), `split` (Teilungspunkt). "Alles zuruecknehmen" stellt die Datei
exakt wieder her. Das Ergebnis-Chip ist nur gruen, wenn danach **kein Sprung
und keine kritische Bewegung** mehr uebrig ist; sein Tooltip schluesselt auf,
wo der Verbinderfaden liegt (unter spaeterer Naht / auf fertiger Naht / ueber
Stoff).

### Ergebnis an den eigenen Dateien (600 Stiche/min)

"Sichtbar" = Verbinderfaden obenauf auf fertiger Naht + neben frueher genaehter
Naht + ueber blankem Stoff + Sprungfaeden. Gemessen mit einem eigenen
Zeitraster (Faden 0,4 mm breit), unabhaengig vom Verfahren selbst.

| Datei | Spruenge danach | laengste Bewegung | kritisch | Zusatzfaden | sichtbar | Lagen vertauscht |
|---|---|---|---|---|---|---|
| Karpfen (png) | 0 -> 0 | 8,7 -> 3,6 mm | 517 -> **0** | 2,5 -> 2,1 % | 408 -> **243 mm** | 5 -> **0** |
| Rose | 0 -> 0 | 4,0 -> 3,5 mm | 7 -> **0** | 1,6 -> 0,1 % | 0 -> 0 | 0 -> 0 |
| Karpfen (groesser) | 6 -> **0** | 82,6 -> 3,5 mm | 20 -> **0** | 40 -> 25 % | 1407 -> **762 mm** | 14 -> **1** |
| Karpfen (groesser11) | 0 -> 0 | 9,6 -> 3,5 mm | 84 -> **0** | 15 -> 6 % | 590 -> **257 mm** | 1 -> **0** |
| Karpfen (groessjer) | 6 -> **0** | 36,7 -> 3,5 mm | 59 -> **0** | 22 -> 26 % | 1100 -> **985 mm** | 218 -> **14** |
| bullit | 5 -> **0** | 50,5 -> 3,5 mm | 99 -> **0** | 27 -> 14 % | 1865 -> **200 mm** | 0 -> 0 |
| Katzen | 0 -> 0 | 2,2 -> 2,2 mm | 0 -> 0 | 20 -> 17 % | 636 -> **304 mm** | 192 -> **1** |
| Karpfen (image) | 3 -> **0** | 41,6 -> 2,2 mm | 2 -> **0** | 23 -> 21 % | 664 -> **386 mm** | 68 -> **8** |
| Landschaft | 2 -> **0** | 36,4 -> 3,3 mm | 2 -> **0** | 19 -> 11 % | 685 -> **206 mm** | 26 -> **0** |

In allen elf Dateien: **kein Sprung, keine Bewegung ueber 3,75 mm, kein
Originalstich verloren.** Die Verbinderstiche sind 2-37-mal weniger (z.B.
bullit 4518 -> 1907, Rose 516 -> 14), weil ein Verbinder nicht mehr jeden
0,4-mm-Punkt einzeln sticht. Mehr Faden als vorher braucht nur "groessjer" - dort hat das alte
Verfahren 218 Lagen vertauscht; sie zu erhalten kostet Umwege. Rechenzeit 1-11 s
(mit Fortschrittsanzeige).

### Verworfen (gemessen)

- **Nahe Punkte verschmelzen** (Euler-Weg ueber Knotenklumpen): zieht bei
  0,4-mm-Stichen ganze Abschnitte zusammen (Stickprogramm2, docs/07).
- **Nur ueber Faden verbinden, ohne Raster**: die Verbinder laufen dann oft
  weit auf fertiger Naht (bullit: 740 mm obenauf statt 127 mm).
- **Nahtstuecke an jeder Beruehrung teilen**: bei Fuellungen doppelt so viele
  Stuecke und Lagen-Regeln, kein Gewinn.
- **Reichweitengrenze fuer die Abstandsmatrix**: schneller, aber schlechtere
  Reihenfolgen. Stattdessen wird fuer die Matrix nur je Punkt und Nachbarstueck
  die naechste Beruehrung behalten (halbe Rechenzeit, gleiche Qualitaet).

## Fehlerpruefung vom 24.09.2026 (behoben)

Nach dem Umbau der Wegfuehrung wurde das ganze Backend von unabhaengigen
Pruefern angegriffen; jeder Befund wurde reproduziert und von einem zweiten
Pruefer gegengeprueft. Behoben (mit Regressionstest in `tests/test_stitching.py`):

**Sicherheit an der Maschine**
- *Fortsetzen nach Absturz* fuhr zur Mitte, der erste Nadelstich dann bis 56 mm
  in einem Zug. Jetzt wird vorher zum zuletzt genaehten Punkt gefahren.
- *Anderes Muster mitten im Auftrag*: Laden, Hochladen oder PNG-Umwandeln
  waehrend einer Pause ersetzte das Muster, die Maschine stickte danach im
  neuen Motiv ab dem alten Fortschritt weiter. Jetzt gesperrt.
- *Rueckgaengig in der Pause* konnte bereits genaehte Stiche veraendern
  (Fortsetzen an verschobenem Index). Jetzt abgelehnt.
- *Sprungkette am Anfang jeder DST* (4-9 Datensaetze vom Ursprung) wurde als
  3-8 kritische Einzelbewegungen genaeht. "Zum ersten Stich" faehrt jetzt direkt
  zum echten Anfang.
- *Pausenmeldung* nannte nur "den ersten Stich", obwohl bei ungerouteten DSTs
  3-8 weite Spruenge folgen - sie nennt jetzt die richtige Zahl.
- *Sprungpruefung* lieferte nur die ersten 400 Stellen; danach meldete die
  Live-Warnung faelschlich "keine kritische Stelle mehr".
- *Warnung zu frueh*: bei PNG/SVG-Mustern verschwand die Vorwarnung 3 Stiche
  vor der kritischen Stelle (Vernaehstiche nicht mitgezaehlt).

**Feeder und serielle Kommunikation** (getestet in `tests/test_maschine.py`)
- *Pause, waehrend vor einem TRIM noch Stiche ausstehen*, blieb haengen
  (Weiter wirkungslos, nur Stop half, Fortschritt weg).
- *Gleichzeitige Befehle* (Sensorabfrage alle 300 ms + CENTER/Jog/enable)
  schnappten sich gegenseitig die Antworten weg -> Zeitueberschreitung, obwohl
  der Rahmen laengst gefahren war. Befehle laufen jetzt nacheinander.
- *Firmware-Neustart* (Stromeinbruch) oder *verlorene Punkte* blieben
  unbemerkt - der Auftrag lief "weiter" von einer falschen Null. Jetzt Fehler
  mit Hinweis auf HOME; der Stand bleibt fuer die Wiederaufnahme erhalten.
- *Empfangspuffer des Uno* (64 Byte): ein Schwall von 16 MOVE-Zeilen konnte
  ueberlaufen (im Emulator nachgewiesen). Jetzt hoechstens 3 Zeilen je Nadeltakt.
- *Nach einem Endsensor-Fehler* fuhr der Rest-Puffer beim naechsten Jog noch
  los; Jog/Center liefen ohne HOME weiter. Beides behoben.
- *"Neu starten"* waehrend eines Auftrags startete oft gar nichts.
- *Jog/Center/HOME/Testquadrat/Mustermitte setzen* waren mitten im Auftrag
  moeglich (danach weiter Nadelweg). Jetzt gesperrt, solange ein Auftrag laeuft
  oder pausiert.
- *Testquadrat*: 10-mm-Stiche und Anfahrt ueber die Mitte (bis 146 mm in einem
  Zug) - jetzt 2,5-mm-Stiche und Anfahrt ohne Nadel.
- *Nach dem Verbinden* galt ein altes HOME weiter, obwohl der Uno beim
  Verbinden neu startet - jetzt muss neu referenziert werden.
- Puffervorlauf auf 31 begrenzt (Firmware-Ringpuffer), falsche W-FAST-Warnung
  nach Einrichtfahrten entfernt.

Firmware-Vorschlaege dazu (nicht eingebaut, brauchen Erprobung an der
Maschine): [`docs/firmware-vorschlaege.md`](docs/firmware-vorschlaege.md).

**Bearbeiten**
- *Lupe "Stueck loeschen"* loeschte oft das falsche, lange Stueck (101 von 298
  Faellen an den eigenen Dateien) und lief ueber Farbwechsel hinweg.
- *Diagnose der Lupe* war nach dem ersten TRIM/Farbwechsel um eins verschoben.
- *"Automatisch ausbessern"* haette bewusste Pausen als sichtbare Bruecke
  zugenaeht.
- *Erneutes "Spruenge entfernen"* haeufte an jeder Pause Vernaehstiche an.
- *Radieren, dann erneut "Spruenge entfernen"*: war der erste Stich hinter der
  radierten Luecke ein Teilungspunkt, naehte der zweite Lauf die Luecke als
  gerade "Original"-Naht zu (am Karpfen 100 solche Naehte, bis 18 mm).
- *Kurze eingefuegte Verbinder* (ein einzelner Stich, Schleifenschluss) blieben
  beim erneuten Lauf als Originalnaht stehen - die Stuecke verschmolzen fuer
  immer und liessen sich mit anderen Einstellungen nicht mehr neu verlegen.
- *Unsinnige Geschwindigkeit* (Tippfehler, z.B. 20000 Stiche/min) zerhackte das
  Muster in 0,1-mm-Stiche; jetzt Fehlermeldung.
- Wegfuehrung fast doppelt so schnell (Kuerzeste-Wege-Suche ohne unnoetiges
  Transponieren der Matrix), Ergebnis unveraendert.
- *Automatische PNG-Neuumwandlung* verwarf Radieren und Wegfuehrung ohne
  Rueckfrage (die Sperre dafuer griff nie).
- Markierungen (Verbinder) gingen bei Radieren/Ausbessern/Abtrennen verloren.

**PNG/SVG-Import**
- *Spirale* versteckte Uebergaenge bis 72 mm als normale 1,6-mm-Stiche quer
  ueber blanken Stoff - jetzt echte Spruenge, die die Wegfuehrung sieht.
- *SVG mit mehreren Teilpfaden*: die Luecke wurde ein langer Stich (bis 101 mm).
  Kurven werden jetzt nach Bogenlaenge abgetastet (vorher Stiche bis 7 mm).
- *Flaechenfuellung* liess duenne Linien weg (Motiv zerfiel in Inseln), Formen
  am Bildrand ergaben offene Konturen, winzige Stiche (< 0,3 mm) an Zeilenenden.
- *Mehrfarbig*: Farbwechsel bei (0,0) verfaelschte Motivbreite und Mitte.
- Vernaehstiche an jedem Farbwechsel, und gespeicherte PNG/SVG-Muster behalten
  ihre Vernaehstiche.

**Tests**: die Zusammenfassung stand mitten in der Testdatei - Fehler in allen
spaeteren Abschnitten fielen nicht auf. Sie steht jetzt am Ende.

Nicht umgesetzt (braucht Erprobung an der echten Maschine): den Rahmen nach
einer Pause automatisch per JOG zum naechsten Punkt fahren - dafuer muss
vorher sicher erkannt werden, dass die Nadel oben steht. Ebenso aus: eine
spaetere Farbe als Abdeckung fuer Verbinder zu nutzen
(`route(..., hide_under_later_colours=True)`) - ein dunkler Faden unter einer
hellen Fuellung kann durchscheinen, im Zweifel ist die Pause sicherer.

## Fehlerpruefung vom 04.10.2026 (behoben)

Zweite Pruefung durch unabhaengige Pruefer (Befund reproduziert, gegengeprueft,
dann behoben). Regressionstests in `tests/test_stitching.py` und
`tests/test_maschine.py` (Abschnitt "Fehlerpruefung 04.10.2026").

**Position und Verbindung**
- *USB-Kabel gezogen* mitten im Auftrag: der Auftrag "lief" endlos weiter
  (bei vollem Puffer wird nichts gesendet, also fiel nichts auf), und Stop
  loeschte danach den gesicherten Stand. Jetzt Fehler mit Hinweis, Stand
  gesichert - auch wenn die Verbindung in der Pause abreisst.
- *Neu verbinden / Trennen waehrend eines pausierten Auftrags*: der Uno startet
  dabei neu, `Weiter` naehte danach im neuen Koordinatensystem (erster
  Nadelstich 23-59 mm). Jetzt endet der Auftrag mit Fehler (Stand gesichert),
  `Weiter` und `Anfahren` verlangen ein frisches HOME.
- *Firmware-Neustart erkannt* (unaufgefordertes READY), aber nur `Anfahren`
  hat darauf geachtet: Start, Fortsetzen, Testquadrat, Zum ersten Stich, Ecken
  abfahren, Mustermitte setzen und Trockenlauf liefen im verlorenen
  Koordinatensystem. Jetzt verlangen alle ein HOME, `homed` in den
  Einstellungen sagt die Wahrheit.
- *Gescheitertes HOME* liess das alte HOME gelten; ein Jog danach (selbst 1 mm)
  konnte X quer ueber den ganzen Rahmen fahren (die Firmware rechnet vom Wert
  der Ausreisserfahrt). Jetzt: Referenz weg, JOG/CENTER bis zum naechsten HOME
  gesperrt. Ein unplausibler Verfahrweg (Endsensor dauerhaft aktiv) wird
  abgelehnt statt gespeichert.
- *Stop / "Motoren aus" waehrend Anfahren, Trockenlauf oder Ecken abfahren*:
  die restlichen JOG-Stuecke liefen mit abgeschalteten Treibern, der Zaehler
  zaehlte mit (bis 70 mm Versatz bis zum naechsten HOME); "Motoren aus" im
  Trockenlauf wurde beim naechsten Punkt wieder eingeschaltet. Jetzt bricht
  beides die Fahrt sauber ab. "Motoren aus" ist waehrend des Stickens gesperrt.
- Nur noch *eine Rahmenfahrt zur Zeit*: Start, Jog, HOME usw. waehrend eines
  Trockenlaufs (oder zwei Starts gleichzeitig) werden mit 409 abgelehnt -
  vorher lief z.B. ein Auftrag im Zustand IDLE weiter (Pause/Stop gesperrt).
- Nach einem Fehler sendet der Feeder STOP (der Rest im Firmware-Puffer fuhr
  sonst weiter), vor HOME sendet der Server STOP.
- *Fortsetzen nach Absturz an einer TRIM-/Farbwechsel-Pause* lief ohne Pause
  weiter, der erste Nadelstich fuhr die ganze Bruecke (40 mm). Jetzt haelt der
  Auftrag dort erneut an, mit Hinweis.
- *HOME behaelt die gesetzte Mustermitte* (wie Neu-Verbinden): vorher wurde sie
  still auf 0 gesetzt, die Oberflaeche zeigte aber weiter "versetzt". Die
  Einstellungen und `/api/home` melden den Versatz jetzt mit.
- *Testquadrat* ignorierte die gesetzte Mustermitte (lag neben dem Stickrahmen).
- Status (`/ws/status`, `/api/feeder-status`, `/api/settings`) meldet jetzt
  `connected` und `homed`.

**Bearbeiten in der Pause**
- Die Ersatz-Stichliste wird nach dem *Rezept des Auftrags* gebaut
  (Bezugsflaeche, Spiegelung, Steps/mm, Vernaehstiche, Mustermitte vom Start),
  nicht nach der aktuellen Anfrage. Vorher spiegelte ein Haekchen "Spiegeln"
  in der Pause den Rest des Auftrags (Nadelweg bis 130 mm), eine nach HOME
  verlorene Mustermitte verschob ihn. Eine Bearbeitung mit anderer Spiegelung
  als der Auftrag wird abgelehnt; Steps/mm lassen sich mitten im Auftrag nicht
  mehr aendern.
- *"Weiter" waehrend eine Bearbeitung rechnet*: Vorschau und Verlauf zeigten
  die Aenderung, genaeht wurde die alte Liste, die naechste Bearbeitung tauschte
  eine Liste mit anderem genaehtem Anfang ein. Jetzt wird erst getauscht, dann
  der Verlauf geschrieben; kam "Weiter" dazwischen, wird das Ergebnis verworfen
  (409). Der Feeder lehnt jede Liste ab, deren genaehter Anfang sich unterscheidet.
- *Nach Absturz fortgesetzter Auftrag*: Bearbeiten nur, wenn das geladene
  Muster nachweislich genau diese Stichliste ergibt - sonst gesperrt (vorher
  wurde ein anderes Motiv in den Auftrag gespleisst, bis 83 mm Nadelweg).
- *Lange Umwandlung waehrend "Sticken starten"*: das Ergebnis landete unter dem
  laufenden Auftrag. Jetzt wird "kein Auftrag" unmittelbar vor der Uebernahme
  erneut geprueft.

**Werkzeuge**
- *Stichart, Neu abtasten, Ein Zug, Entlang Linien* warfen alle Farbwechsel und
  TRIM-Pausen weg (auch die, die "Spruenge entfernen" vor weiten Bruecken
  setzt). Jetzt wird Block fuer Block gearbeitet.
- *Unterlage*-Haekchen der Stichart-Leiste war wirkungslos.
- *Teilstueck abtrennen*: das Teil bekam keinen einzigen Fadenschnitt (Spruenge
  zwischen Buchstaben ohne Pause), und ein vorhandenes Muster gleichen Namens
  wurde still ueberschrieben (jetzt 409).
- *Bereich fuellen*: alle Zeilenstuecke wurden zu einer Naht verbunden - bei
  U-foermigem Lasso oder mehreren Bereichen lange Stiche quer ueber die Luecke.
  Jetzt ein Zug je zusammenhaengender Flaeche.
- *Automatisch ausbessern* naehte die Sprungkette am Anfang einer DST als
  26-78 mm lange Gerade vom Ursprung zum ersten Stich.
- *Linie zeichnen / Bereich fuellen* konnte mitten in diese Sprungkette
  einfuegen; der Rueckweg vom Linienende wurde ein langer GENAEHTER Stich (jetzt
  ein Sprung).
- *Gezeichnete Linien bei der PNG-Neuumwandlung*: rueckgaengig gemachte Linien
  kamen wieder, alle wurden hinten angehaengt und mit langen Stichen verbunden,
  skalierten nicht mit der Breite mit, und das Motiv verrutschte. Behoben.
- *SVG-Breite aendern* verwarf alle Bearbeitungen ohne Rueckfrage - jetzt 409
  mit Hinweis.
- *Lupe "Stueck loeschen"* loescht nur noch Ueberreste (< 3 mm), keine Naehte.
- Gespeicherte Namen mit "/" liessen sich nicht loeschen; Anfuehrungszeichen im
  Namen luden ein anderes Muster.

**Import und Algorithmen**
- *Stickdateien standen gegenueber PNG/SVG auf dem Kopf* (gespiegelt):
  pyembroidery zaehlt y nach unten, PNG/SVG-Import und Vorschau nach oben.
  Jetzt kommen Dateien y nach oben an. Gespeicherte Muster aus Stickdateien
  (aeltere Musterdateien ohne Kennung `y_up`) werden beim Laden einmal
  umgerechnet; ganz alte Dateien ohne Herkunftsangabe gelten als Stickdatei,
  wenn ihre Punkte auf dem 0,1-mm-Raster liegen. Laufende/gesicherte Auftraege
  speichern Maschinenschritte und sind nicht betroffen. Die physische
  Richtung am Stoff bleibt beim Teststich zu pruefen (dann "Spiegel Y").
- *VP3*: die Fahrt nach einem Fadenschnitt kommt dort als langer STICH; sie
  wurde von "Spruenge entfernen"/"Ausbessern" zugenaeht. Jetzt als Sprung.
- *U01*: Farbwechsel (Nadelwahl) fielen weg.
- *PNG, automatische Schwelle*: eine Farbe genau auf der Otsu-Schwelle
  verschwand komplett (z.B. Rot neben Schwarz, hartkantig bei 800 px).
- *PNG-8 mit Transparenz*: der transparente Grund wurde schwarz (eine Farbe:
  0 Stiche, mehrere Farben: das ganze Bildrechteck gefuellt). Mehrfarbig ohne
  erkennbares Motiv wurde der Hintergrund selbst gefuellt.
- *JPEG mit EXIF-Drehung* (Handyfotos) kam um 90 Grad gedreht an.
- *Rauschentfernung* loeschte 1 px duenne SCHRAEGE Linien komplett
  (4-Nachbarschaft) - jetzt 8-Nachbarschaft wie die Skelettverfolgung.
- *Fuellung*: duenne Querlinien wurden je nach Pixellage ganz oder gar nicht
  getroffen, Flaechenkanten rueckten bis 0,45 mm nach innen. Proben jetzt
  hoechstens 1 px auseinander.
- *Mittellinie*: Aeste zwischen zwei Kreuzungen (Querbalken, Leitersprossen,
  Buchstaben) zerfielen in Bruchstuecke, die als "Splitter" wegfielen (Luecken
  bis 6 mm); bei grossen Motiven wuchs die Rechenzeit quadratisch.
- *Neu abtasten*: Vernaehstiche vor einer TRIM-Pause wurden weggeglaettet,
  Verbinder verloren ihre Markierung. Jetzt bleiben sie unveraendert.
- *Automatisch ausbessern / Reihenfolge*: drehte Fuell- und Satinstuecke mit
  eigener Unterlage um (Unterlage obenauf) und tauschte sich kreuzende
  Stuecke. Jetzt gelten dieselben Lagenregeln wie bei "Spruenge entfernen".
  In der Pause mitten in einem Nahtstueck ging der Stich an der Grenze
  genaeht/ungenaeht verloren.
- *Ausbessern bei krummer Grenze* (z.B. 550 Stiche/min): ein Teilstueck lag
  nach dem Runden einen Motorschritt ueber der Grenze, die Stelle blieb
  kritisch. Jetzt wird mit einem Schritt Abstand zerlegt.
- *Lupe*: ein Datensatz einer DST-Sprungkette galt als "Nahtstueck von
  0,0 mm - loeschen"; das Loeschen verdoppelte nur die Bewegung. Jetzt keine
  solche Empfehlung mehr, und der Knopf lehnt ab.
- *Linie zeichnen / Bereich fuellen* fuegte mitten in eine Naht ein: ein
  Originalstich wurde nie mehr genaeht. Jetzt nur an Grenzen zwischen
  Nahtstuecken.

**Server und Startskripte**
- Fremde Webseiten konnten per einfachem POST Pause/Stop/Weiter/HOME/Fortsetzen
  ausloesen, per DNS-Rebinding sogar alles. Jetzt prueft der Server Host und
  Ursprung (gleiche Seite, curl und Startskripte gehen weiter).
- `start.sh`/`stop.sh` trauten einer alten `.server.pid` (nach Neustart des Macs
  womoeglich ein fremdes Programm - das wurde per SIGKILL beendet).
- `sticken-beenden.command` hielt ein beschaeftigtes Backend (keine Antwort in
  2 s) fuer "lief nicht" und beendete es auch mitten im Auftrag.

Fuer die Oberflaeche (`static/index.html`) stehen dazu bereit: das Statusfeld
`connected` (Verbindungsanzeige auch nach Neuladen), `homed`, der Versatz der
Mustermitte in `/api/settings`; `/api/stop` bricht auch einen Trockenlauf ab;
Teilstueck (`overwrite: true`) und SVG-Breite (`discard_edits: true`) lassen
sich nach Rueckfrage bewusst erzwingen.

Firmware-Vorschlaege dazu (ungetestet): `docs/firmware-vorschlaege.md`, Punkte 5-10.

## Lupe: einzelne Spruenge untersuchen

> Nach "Spruenge entfernen" (siehe oben) bleibt normalerweise keine kritische
> Stelle mehr uebrig - ausser den bewusst gesetzten Pausen bei weiten Bruecken.
> Die Lupe ist fuer Muster gedacht, die man ohne diesen Schritt naehen will.
> Der folgende Text stammt aus der Zeit davor.

Nach `Reihenfolge` und `Ein Zug` bleiben nur noch Stellen uebrig, die zwischen
wirklich getrennten Motivteilen liegen - die lassen sich nicht mehr wegrechnen.
Nachgemessen an den Testmustern: **kein** kritischer Sprung wird durch ein
winziges Nahtstueck verursacht, und bei **keinem** gaebe es auf derselben
geschlossenen Kontur einen guenstigeren Einstiegspunkt. Diese beiden Hebel
sind ausgereizt.

Was bleibt, ist eine Entscheidung pro Stelle - und die haengt vom Motiv ab,
nicht von einer Zahl:

| Weite | Ausbessern kostet | sinnvoll? |
|---|---|---|
| unter 8 mm | 1-2 Stiche, unsichtbar | ja, immer |
| 8-20 mm | schwach sichtbare Verbindung | Abwaegung |
| ueber 20 mm | deutlich sichtbarer Faden quer durchs Motiv | besser langsamer naehen |

Das Lupenwerkzeug in der Werkzeugleiste wird aktiv, sobald **weniger als 30**
kritische Stellen uebrig sind (darueber ist Einzelbetrachtung sinnlos - erst
optimieren). Ein Klick auf eine Stelle zeigt:

* Weite, benoetigte und verfuegbare Zeit, Stichnummer
* **warum** dort ein Sprung ist - inklusive der Laenge der Nahtstuecke davor
  und danach
* eine Empfehlung, und die passenden Knoepfe dazu: nur diese Stelle
  ausbessern, das verursachende Stueck loeschen, oder in der Zeitachse zeigen

Nach jeder Aktion wird neu geprueft und die naechste Stelle angeboten, sodass
man sich ohne Suchen durcharbeitet.

**Wichtig zum Gesamtbild:** pauschales `Automatisch ausbessern` bringt die Zahl
auf **null**, und zwar fuer nur 0.5 % mehr Stiche (an bullit1: 34 zusaetzliche
Stiche bei 6245). Der einzige Grund, es nicht zu tun, sind die wenigen langen
Spruenge - und genau die findet man mit der Lupe.

## Abfrage vor jedem Start

Vor `Sticken starten` kommt eine kurze Checkliste. Der wichtigste Punkt ist
der **Naehfusshebel**: bleibt er oben, sind die Spannungsscheiben des
Oberfadens offen. Der Faden bekommt dann gar keine Spannung und vernestelt
sich unter dem Stoff - sichtbar wird das oft erst nach etlichen Stichen, und
dann ist das Werkstueck hin.

## Fortschritt gehoert zum Auftrag, nicht zum Muster

Ein neu geladenes Muster faengt immer bei null an. Der Fortschritt eines
gestoppten Auftrags wird beim Laden verworfen - vorher zeigte ein frisch
geladenes Muster den alten Stand des vorherigen an.

Davon getrennt ist die **Absturz-Wiederherstellung**: der laufende Auftrag
wird waehrend des Stickens fortlaufend in `job_state.json` gesichert. Nach
einem Absturz oder Neustart bietet das Dashboard an, dort weiterzumachen. In
den gespeicherten Musterdateien steht **kein** Fortschritt - die enthalten
nur die Stiche. Fuer einen Fadenriss ist nicht diese Sicherung gedacht,
sondern die Funktion `Zurueckspulen`.

## Fadenriss: weiter ab Stich N

Reisst der Faden, sind die letzten Stiche zwar gefahren, liegen aber ohne Faden
im Stoff. `Weiter` wuerde dort fortsetzen, wo der Rahmen steht - die Luecke
bliebe fuer immer.

In der Pause erscheint deshalb unter der Zeitachse die Leiste **Fadenriss**:

- `Weiter ab Stich [7500]` + `Anfahren`: der Rahmen faehrt sofort zu Stich 7500,
  der naechste Nadelstich trifft genau diesen Stich. Vorbelegt ist der Stich, bei
  dem `Weiter` ohnehin fortsetzen wuerde.
- Auf der **Zeitachse** ziehen: die Stelle wird automatisch eingetragen - so
  sucht man in der Vorschau, wo der Faden aufhoert, und drueckt nur `Anfahren`.
- `◀ 1 Stich` / `1 Stich ▶`: stichweise, der Rahmen faehrt jedes Mal mit. Gut,
  um die Nadel genau ueber den letzten Stich mit Faden zu bringen.

Ablauf: Nadel mit dem Handrad nach **oben** drehen, Stelle waehlen, einfaedeln,
`Weiter`. Vorwaerts uebersprungene Stiche werden nicht genaeht.

Die Nummer zaehlt ueberall gleich wie die Stichanzeige oben (Nadelstiche samt
Vernaehstichen, ohne Farbwechsel/TRIM). Vorher zaehlte die Zeitachse anders -
um die Vernaehstiche und jeden Farbwechsel verschoben -, und auch die
Faerbung "genaeht" in der Vorschau lief um die Vernaehstiche voraus.

Nebenbei behoben:
- **Farbzaehler**: Zurueckspulen ueber einen Farbwechsel liess ihn stehen, die
  Anzeige zeigte danach eine Farbe zu viel. Jetzt wird er aus der Stichliste
  neu bestimmt; liegt das Ziel in einer anderen Farbe als bisher eingefaedelt,
  kommt ein Hinweis zum Garnwechsel.
- **Fehlabbruch nach langer Pause**: Dreht man in der Pause am Handrad (Nadel
  hoch, einfaedeln), meldet die Firmware jeden Nadelstich als "I" (kein Punkt).
  Diese Meldungen wurden erst nach `Weiter` gelesen, als schon ein Punkt
  unterwegs war - drei davon galten als "Firmware hat Punkte verloren", der
  Auftrag brach mit Fehler ab. Jetzt werden sie vor dem ersten neuen Punkt
  abgearbeitet (Test in `tests/test_maschine.py`, schlug vorher fehl).

Nachpruefung (28.09.2026) - behoben:
- **`Weiter` waehrend `Anfahren`**: Solange der Rahmen noch zur gewaehlten
  Stelle faehrt, war `Weiter` nicht gesperrt - Nadel- und Anfahrbewegungen
  liefen durcheinander (erster Nadelstich 24 mm). Jetzt ist `Weiter` bis zur
  bestaetigten Ankunft gesperrt (Knopf grau, Server antwortet 409).
- **Anfahren gescheitert** (Firmware-Fehler, Endsensor): Der Zaehler stand
  schon auf dem Ziel, der Rahmen nicht - `Weiter` haette die ganze
  Reststrecke in einem Nadelstich gefahren. Jetzt bleibt `Weiter` gesperrt,
  bis ein erneutes Anfahren klappt (oder Stop); die Fadenriss-Leiste zeigt
  den Fehler, die Positionsanzeige springt erst nach der Fahrt um.
- **Pausenmeldung ueberschrieben**: An einem TRIM oder Farbwechsel ersetzte
  das Anfahren "die ersten 3 Stiche langsam von Hand" bzw. "Garnfarbe
  wechseln" durch "Weiter ab Stich N". Jetzt bleibt beides erhalten, der
  Hinweis auf weite Wege wird fuer die neue Stelle neu berechnet, und ein
  vorwaerts uebersprungener Fadenschnitt wird genannt. In einer
  Farbwechsel-Pause behauptet der Farbhinweis nicht mehr, welche Farbe
  eingefaedelt ist.
- **Zaehler eins zu weit** (auch schon vorher): Kam das "S" einer langen
  Fahrt erst nach der Pause an, zaehlte es mit, obwohl der Punkt erneut
  gesendet wird (Ende 61/60). Jetzt zaehlt nur ein tatsaechlich offener Punkt.
- **Seite in der Pause neu geladen**: Die Fadenriss-Leiste fehlte, und das
  Feld war mit Stich 1 vorbelegt. Der Server schickt jetzt beim Verbinden den
  aktuellen Stand, vorbelegt wird der naechste echte Stich. Ausserdem holt
  sich die Seite Muster und Einstellungen (Spiegelung, Groesse, Rahmen) des
  laufenden Auftrags (`/api/job/current`) - vorher war die Vorschau nach dem
  Neuladen leer, und die Stelle des Fadenrisses liess sich nicht auf der
  Zeitachse suchen. Die Einstellungen werden mit dem Auftragsstand
  gesichert, gelten also auch nach einer Wiederaufnahme. Ist ein anderes (oder
  kein) Muster geladen, bleibt die Vorschau leer, Zeitachse und Hinweis zeigen
  dann die Zahlen der Stichanzeige.
- **"Aenderungen ab Stich N"** zaehlt jetzt wie die Stichanzeige und folgt
  dem Anfahren.
- **Firmware-Neustart in der Pause** (Reset, Stromeinbruch): Ein
  unaufgefordertes `READY` wird erkannt - Anfahren wird abgelehnt (die
  Position ist verloren), `Weiter` bricht vor dem ersten Punkt ab statt nach
  einem Stich. Erst HOME hebt das auf. (Neu verbinden hebt es NICHT auf: der
  Uno startet dabei selbst neu. Ein laufender oder pausierter Auftrag endet
  beim Verbinden/Trennen deshalb mit Fehler, der Stand bleibt gesichert -
  HOME, dann `Auftrag fortsetzen`.)

## Trockenlauf

`Trockenlauf` faehrt das Muster bei ausgeschalteter Naehmaschine ab - man sieht,
wo das Motiv wirklich landet und ob der Rahmen irgendwo anstoesst, bevor zum
ersten Mal eine Nadel im Stoff war. Angefahren wird eine Auswahl von rund 200
Stuetzpunkten; jeden einzelnen Stich abzufahren wuerde so lange dauern wie das
Sticken selbst.

## Teilstuecke: ein Motiv in zwei Stickgaengen

Dicke Aussenlinien und feine Schrift lassen sich nicht in einem Durchgang
sticken - sie brauchen unterschiedliche Stichbreiten. Deshalb kann ein Motiv
in Teilstuecke zerlegt werden:

1. In der Werkzeugleiste eines der **Markieren**-Werkzeuge waehlen
   (Rechteck / Kreis / frei). Mehrere Zuege addieren sich - bei einem
   Schriftzug ist jeder Buchstabe eine eigene Insel.
2. Das Markierte wird im Bild bernsteinfarben hervorgehoben, darunter
   erscheint eine Leiste mit der Zahl der markierten Stiche.
3. "Als eigenes Teilstueck abtrennen" speichert den markierten Teil als
   eigene Vorlage in der Musterliste **und entfernt ihn aus dem aktuellen
   Muster**.
4. Ersten Teil sticken. Danach das Teilstueck in der Musterliste laden, die
   Stichart anpassen, zweiten Gang starten.

**Warum das ueberhaupt passgenau funktioniert.** Eine gespeicherte Vorlage
wird sonst beim Laden auf die volle Zielbreite aufgezogen und mittig gesetzt.
Fuer ein Teilstueck waere das fatal: die Schrift laege dann nicht mehr auf der
Dose, sondern mittig im Rahmen. Deshalb bekommt jedes Teilstueck die
**Bezugsflaeche des ganzen Musters** mit in die Datei (`base_bounds`), und
`_base_bounds()` in `server.py` nimmt sie beim Laden her.

Nachgemessen: nach dem Abtrennen und Wiederladen liegen alle 982 Punkte des
Teilstuecks auf 0.01 mm genau auf denselben Stellen wie im Original.

Beim Heraustrennen entstehen an den Schnittstellen Luecken - die werden
korrekt als Sprung markiert (sonst wuerde die Maschine sie als einen
einzelnen, viel zu weiten Stich fahren). Danach lohnt einmal
"Reihenfolge auf kurze Wege".

Dieselbe Markierung treibt noch drei weitere Aktionen:
**Stichart nur hier aendern**, **Bereich fuellen**, **markierten Bereich
loeschen**.

## Stichart nachtraeglich aendern

Die Leiste unter der Arbeitsflaeche (`Einfach / Dreifach / Satin`) wirkt auf
**jedes geladene Muster** - also auch auf importierte DST-/SVG-Dateien, bei
denen es gar keine PNG-Umwandlung gab. Ist etwas markiert, gilt die Aenderung
nur dort; sonst fuer das ganze Muster. Die Breite wird automatisch auf das
begrenzt, was die Maschine bei der eingestellten Geschwindigkeit schafft.

## Fortschrittsbalken = zugleich Zeitachse

Es gibt nur noch EINEN Balken unter "Arbeitsflaeche":

- Die **Fuellung** zeigt den tatsaechlichen Fortschritt (kraeftig gruen).
- Der **Griff** laesst sich unabhaengig davon ziehen - auch waehrend genaeht
  wird. Der vorausgeschaute Bereich erscheint blass gruen; der echte
  Fortschritt laeuft weiter und wird nie ueberschrieben.
- "Zum Live-Stand" springt zurueck, "Vorschau abspielen" faehrt das Muster in
  Echtzeit ab.

Waehrend eines laufenden Auftrags zeigt die Hinweisbox beim Vorausschauen
**beide** Angaben: "Jetzt: ..." und "Ab Stich N: ...". Die
sicherheitsrelevante Live-Warnung wird also nie von der Vorausschau verdeckt.

Die orange Hinweisbox sammelt alles, was waehrend des Stickens zaehlt:
naechste kritische Stelle, gedrosselte Strichbreite und die
Bearbeitungssperre.

## Stoff ausrichten

Der X/Y-Schlitten ist vermessen, der eingespannte STOFFRAHMEN aber nicht - er
sitzt dort, wo man ihn festgeklemmt hat. Zwei Knoepfe in der Karte
"Verbindung" machen sichtbar, wo das Muster wirklich landet:

- **Zur Mustermitte** - faehrt auf den Mittelpunkt.
- **Ecken abfahren** - faehrt zwei gegenueberliegende Ecken der Musterflaeche
  an.

Gespeichert wird dabei nichts; man richtet den Stoff danach von Hand aus und
faehrt zur Kontrolle noch einmal ab.

## Rahmengroessen-Presets

Presets speichern eine benannte, nutzbare Stickbereichsgroesse (z.B. "Kleiner
Rahmen 10x10cm"), falls du verschiedene Hoops/Einspannungen auf demselben
X/Y-Rahmen verwendest. Ein Preset kann das mechanisch gemessene Limit (aus
HOME) immer nur zusaetzlich EINSCHRAENKEN, nie ueberschreiten - es gilt immer
das jeweils kleinere der beiden.

Angelegt/geloescht werden Presets im Tab **Konfiguration** (Name + Breite +
Hoehe eintragen, "Hinzufuegen") - losgeloest davon, was gerade im Tab
"Sticken" als Zielgroesse eingetragen ist. Im Tab "Sticken" waehlst du unter
"Groesse & Ausrichtung" nur noch aus der Liste aus; das setzt sofort die
Vorschau-Rahmengrenze (auch ohne geladenes Muster - siehe Kamera-Overlay
unten) und uebernimmt die Preset-Groesse als Zielgroesse.

## Auftrag nach Absturz/Neustart fortsetzen

Waehrend ein Auftrag laeuft, wird der Fortschritt laufend (min. alle 2s, bei
Pause sofort) nach `stitchhost/data/job_state.json` gesichert. Stuerzt der
Server ab oder wird er neu gestartet, zeigt das Dashboard beim naechsten
Laden automatisch ein Banner "Unterbrochener Auftrag gefunden" mit den
Optionen Fortsetzen/Verwerfen. Fortsetzen verlangt vorher ein frisches HOME
(die Motorposition ist nach einem Neustart unbekannt) und faehrt danach exakt
dort weiter, wo sicher aufgehoert wurde - keine doppelten oder fehlenden
Stiche. Ein normales, absichtliches "Stop" loescht den gespeicherten Stand
(kein Resume-Angebot beim naechsten Start).

## Wichtig: kein Trimmer, kein Farbwechsler

Diese Maschine ist ein X/Y-Rahmen unter einer normalen Naehmaschine - es gibt
keinen automatischen Fadenabschneider und keinen Garnwechsler. Deshalb:

- `JUMP`-Stiche aus der Musterdatei werden genauso behandelt wie normale
  Stiche (ein langer "Jump" wird zu einem langen sichtbaren Stich/Fadenzug,
  der Faden bleibt stehen). Fuer sauberere Ergebnisse Muster mit wenigen
  Spruengen bevorzugen bzw. in Ink/Stitch entsprechend digitalisieren.
- `TRIM`/`COLOR_CHANGE`/`STOP`-Kommandos pausieren den Ablauf, damit du von
  Hand eingreifen kannst.

## Warnungen

- **BOUNDS**: Ein Zielpunkt lag ausserhalb des gemessenen Rahmens und wurde
  auf den Rand geklemmt (Musterverzerrung an der Stelle). Sollte nach dem
  Auto-Fit beim Start eigentlich nicht mehr vorkommen.
- **FAST**: Du naehst schneller, als der Rahmen zwischen zwei Nadelzyklen
  hinterherkommt - langsamer treten. Diese Warnung kommt waehrend des
  Naehens; vorab findet dieselben Stellen die Sprungpruefung (siehe oben).

## Offener Punkt: keine Beschleunigungsrampe beim Sticken

Beim Untersuchen des Zeitmodells ist aufgefallen: `MultiStepper` (benutzt in
`doMove()`) faehrt mit **konstanter Geschwindigkeit ohne Rampe** - die
Motoren springen aus dem Stand direkt auf MOVE_SPEED = 6000 Schritte/s. Bei
1/16-Mikroschritt sind das rund 112 U/min schlagartig. Das liegt fuer viele
Schrittmotoren oberhalb der Start-Stopp-Frequenz und ist ein plausibler
Mechanismus fuer verlorene Schritte unter Last.

Das ist bewusst NICHT stillschweigend geaendert worden: MultiStepper
unterstuetzt keine Beschleunigung, ein Umbau waere ein groesserer
Firmware-Eingriff (koordinierte Rampe ueber beide Achsen selbst rechnen) und
sollte mit echter Hardware Schritt fuer Schritt erprobt werden. Falls wieder
unerklaerliche Positionsabweichungen auftreten, ist das der erste Verdaechtige
- als schneller Test genuegt es, MOVE_SPEED probeweise zu senken.

## Firmware-Fix (Homing)

`../embroidery_firmware/embroidery_firmware.ino` wurde gefixt: die zweiten
Hall-Sensoren (`X_DUAL_ENDSTOP`/`Y_DUAL_ENDSTOP`) waren im Code deaktiviert,
wodurch die Mitte nur aus einem festen Schaetzwert (`TRAVEL_X_MM`/
`TRAVEL_Y_MM`) berechnet wurde statt aus echter Messung beider Enden. Jetzt
fahren beide Achsen wirklich zu beiden Sensoren und die Mitte wird aus der
tatsaechlich gemessenen Distanz berechnet.

Ausserdem gibt es jetzt einen **Sicherheits-Timeout** (`HOMING_TIMEOUT_MS`,
15s): loest ein Sensor nicht aus, wird der Motor angehalten und
`ERR HOMING <achse>` gemeldet, statt unbegrenzt weiterzufahren.

### Shield-Falle: "X-"/"X+" und "Y-"/"Y+" sind auf manchen CNC-Shields derselbe Pin

Bei diesem Board (Protoneer-CNC-Shield-V3-Klon) sind die beiden Endstop-
Steckplaetze pro Achse ("X-"/"X+", "Y-"/"Y+") **elektrisch derselbe Pin** -
zwei Steckplaetze fuer ein Signal, kein zweiter unabhaengiger Eingang. Ein
zweiter Sensor muss auf einen wirklich freien Pin, hier: "Z+"/"Z-" (D11,
ungenutzt ohne Z-Achse) fuer X, und "SpnEn" (D12) fuer Y. Vor dem Anschliessen
mit dem Sensor-Test (siehe unten) pruefen, dass zwei Sensoren an derselben
Achse wirklich zwei unterschiedliche `SENSORS`-Werte liefern, statt beide auf
denselben Pin zu spiegeln.

Ausserdem muss `PIN_..._HOME` wirklich der Sensor sein, den die Achse in
`HOME_DIR_.` **zuerst** erreicht - nicht zwangslaeufig der, der auf dem
Shield-Header "X-"/"Y-" beschriftet ist. Bei diesem Aufbau war das fuer X
zufaellig deckungsgleich, fuer Y nicht (der zuerst erreichte Sensor hing an
"SpnEn", nicht am "Y-"-Header) - `PIN_Y_HOME`/`PIN_Y_END` sind deshalb in der
.ino vertauscht zu dem, was die Shield-Beschriftung nahelegen wuerde. Wenn
HOME nach 15s mit `ERR HOMING <achse>` abbricht, obwohl der Sensor-Test zeigt,
dass der Sensor grundsaetzlich funktioniert: pruefen, ob `PIN_..._HOME` und
`PIN_..._END` vertauscht werden muessen.

## Sensor-Test (Diagnose bei Homing-Problemen)

Tab **Konfiguration** -> Karte "Sensor-Test" -> Haken bei "Live auslesen".
Zeigt die rohen Pin-Zustaende aller 4 Hall-Sensoren + Nadelsensor alle 300ms
(neues `SENSORS`-Kommando in der Firmware). Damit laesst sich ein
Homing-Problem gezielt eingrenzen:

- **Wert aendert sich gar nicht**, wenn der Magnet an den Sensor gehalten
  wird -> falscher Pin verkabelt, Kabel/Steckverbinder defekt, oder der
  Sensor bekommt keine Spannung.
- **Wert aendert sich "andersrum"** (zeigt 1 statt 0, wenn der Magnet dran
  ist) -> dieser Sensor hat eine andere Ausgangs-Polaritaet als die anderen
  (der Code geht ueberall von aktiv-LOW aus, siehe `HALL_ACTIVE` in der
  .ino) - entweder den Sensor gegen einen mit passender Polaritaet tauschen,
  oder in der Firmware fuer genau diesen Pin die Logik invertieren.
- **Wert aendert sich korrekt (1 -> 0 bei Magnet)**, aber HOME schlaegt
  trotzdem fehl -> dann liegt es nicht mehr an der Sensor-Verkabelung
  selbst, sondern z.B. an der Homing-Logik/Reihenfolge - bitte melden.

## Konfiguration & Kalibrierung

Die host-seitigen Werte (Steps/mm, Punkte-Puffer) stellst du im Dashboard im
Tab **Konfiguration** ein (JSON-persistiert unter `stitchhost/data/
settings.json`, wirkt sofort ohne Neustart) - keine Datei-Bearbeitung noetig.
Die Firmware-Konstanten (`../embroidery_firmware/embroidery_firmware.ino`,
oben im Sketch) bleiben Handarbeit, da sie erst beim Neuflashen wirksam
werden.

### 1. STEPS_PER_MM (wichtigster Wert, muss auf BEIDEN Seiten gleich sein)

Bestimmt, wie viele Motor-Steps einem mm Rahmenbewegung entsprechen
(aktuell `80.0` = 200 Vollschritte x 16 Mikroschritte / 40mm Spindelsteigung -
je nach GT2-Riemen/Spindel bei dir anders). So kalibrierst du ihn exakt:

1. Rahmen homen und zentrieren (HOME-Button, Tab "Sticken").
2. Mit dem Jog-Pad eine grosse, bequem messbare Strecke fahren, z.B. 50mm nach
   rechts (Schrittweite auf 50 stellen, einmal "→" klicken).
3. Tatsaechlich zurueckgelegte Strecke am Stoff/Rahmen mit einem Lineal/
   Messschieber nachmessen.
4. `neuer STEPS_PER_MM = alter STEPS_PER_MM * (befohlene_mm / gemessene_mm)`
5. Den neuen Wert **sowohl** in `embroidery_firmware.ino` (`STEPS_PER_MM`,
   ganz oben, Firmware neu hochladen) **als auch** im Dashboard-Tab
   "Konfiguration" unter "Steps/mm" eintragen und speichern. Letzteres setzt
   automatisch zurueck auf "noch nicht gemessen", weil ein zuvor gemessenes
   Limit sich mit der alten Kalibrierung sonst als falscher mm-Wert
   auswirken wuerde - HOME (Schritt 1) danach also einmal wiederholen, dann
   Schritt 2+3 zur Kontrolle erneut pruefen.

### 2. Rahmengroesse / Sicherheitsraender

- `EDGE_MARGIN_STEPS` (.ino): Sicherheitsabstand zu den Endsensoren, der vom
  nutzbaren Verfahrweg abgezogen wird. Groesser = mehr Sicherheitspuffer,
  kleiner nutzbarer Stickbereich.
- `BACKOFF_STEPS` (.ino): Rueckzugsweg zwischen der schnellen und der
  langsamen Praezisions-Anfahrt beim Homing. Nur relevant, wenn Homing
  unzuverlaessig wird (z.B. Motor haengt am Sensor) - dann erhoehen.
- Nach dem Aendern: Firmware neu hochladen, `HOME` erneut ausfuehren und die
  angezeigte Rahmengroesse im Dashboard mit der echten Hoop-Groesse
  vergleichen.

### 3. Geschwindigkeiten (.ino)

- `HOMING_SPEED`/`HOMING_SLOW`/`HOMING_ACCEL`: Falls das Homing Schritte
  verliert oder der Motor beim Anfahren "knirscht"/stehen bleibt, Werte
  reduzieren.
- `MOVE_SPEED`: Geschwindigkeit der Stickbewegung selbst. Haeufige `W FAST`-
  Warnungen bei normalem Naehtempo koennen zwei Ursachen haben: (a)
  `MOVE_SPEED` ist mechanisch zu niedrig fuer dein Setup -> vorsichtig
  erhoehen, wenn Motoren/Mechanik das hergeben, oder (b) der Hall-Sensor am
  Nadelrad sitzt zu spaet im Zyklus (siehe Punkt 5) -> Sensorposition pruefen,
  bevor an der Geschwindigkeit gedreht wird.

### 4. Nadel-Entprellung

`MIN_STITCH_MS` (.ino): kuerzere Abstaende zwischen zwei Nadel-Interrupts als
dieser Wert werden als Sensor-Prellen verworfen. Muss kleiner sein als die
kuerzeste realistische Nadelperiode bei deiner maximalen Naehgeschwindigkeit
(Stiche/Minute), sonst gehen bei schnellem Naehen echte Stiche verloren. Bei
z.B. max. 1000 Stichen/min sind das 60000/1000 = 60ms pro Umdrehung -
`MIN_STITCH_MS` sollte dann deutlich darunter liegen (aktuell 30ms).

### 5. Position des Hall-Sensors am Nadelrad

Keine Software-Konstante, aber die wichtigste physische Kalibrierung: der
Magnet/Sensor sollte so sitzen, dass der Trigger genau dann ausloest, wenn die
Nadel gerade den Stoff nach oben verlassen hat (siehe Abschnitt oben zur
Nadel-Synchronisation). Zu frueh im Zyklus montiert -> weniger Zeitbudget fuer
die Rahmenbewegung -> haeufiger `W FAST`. Testen: bei gleichmaessigem,
moderatem Nahttempo sollte `W FAST` praktisch nie auftauchen; kommt es
staendig, Sensor etwas fruecher im Drehsinn (bezogen auf den Punkt, an dem die
Nadel oben ist) versetzen.

### 6. Host-seitig

- **Punkte-Puffer** (Tab "Konfiguration", Default 16, Firmware-Kapazitaet ist
  32): wie viele Stiche der Host der Firmware hoechstens vorauslegt.
  Niedriger = unkritisch, da Pause ohnehin sofort per STOP wirkt. In der
  Regel nicht noetig, das zu aendern.
- `EVENT_POLL_TIMEOUT` (Default 0.2s, nur in `stitchhost/config.py`, kein
  UI-Feld): wie oft der Feeder-Thread intern nachschaut, ob pausiert/
  gestoppt werden soll. Nur fuer Feintuning der Reaktionszeit relevant.

## Weitere Ideen fuer spaeter

- Fadenbruch-/Stillstandserkennung (Warnung, falls waehrend gepufferter Punkte
  ploetzlich keine Nadel-Ereignisse mehr kommen).
- Musterbibliothek/Verlauf der zuletzt genutzten Muster.
- Elektronische Anbindung der Naehmaschine selbst (Pedal/Motor), um Pause
  wirklich hart zu synchronisieren - groesseres, sicherheitsrelevantes
  Extra-Vorhaben (Arbeiten am Netzstrom-Motor der Naehmaschine).

## Architektur

```
stitchhost/
  config.py      Konstanten, die mit der .ino uebereinstimmen muessen (STEPS_PER_MM!)
  machine.py     Serielles Protokoll (PING/HOME/CENTER/MOVE/JOG/...)
  pattern.py     Muster laden (pyembroidery) + gemeinsame Datentypen
  svg_import.py  SVG-Pfade -> Stiche
  png_import.py  PNG/JPG -> Stiche: Flaeche/Kontur/Mittellinie (skimage), in-memory
  transform.py   Zielgroesse anwenden + auf den wirksamen Rahmen clampen
  testsquare.py  Kleines Testquadrat, in einer Rahmenecke platziert
  storage.py     JSON-Persistenz (Rahmen-Presets, Settings, laufender Auftrag)
  feeder.py      Nadel-getaktete Stream-Engine (Puffer fuellen, hart pausieren, resumefaehig)
  server.py      FastAPI: REST + WebSocket-Live-Status
  static/        Dashboard (eine HTML-Datei, keine externen Abhaengigkeiten)
  data/          Laufzeit-Daten (Presets, Auftragsfortschritt) - wird automatisch angelegt
main.py          Startet den Server (uvicorn)
start.sh/stop.sh Hintergrund-Start/Stop mit PID-Datei
```
