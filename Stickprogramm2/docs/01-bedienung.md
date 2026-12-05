# 01 · Bedienung

Vom Bild zur DST-Datei für die eigene Maschine. Start mit `./run.sh` (Windows:
`StickConverter.bat`); die Oberfläche öffnet sich als eigenes Fenster.

*(Bild „Die Oberfläche: Drache, 120 mm, drei Garnfarben“ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

| Bereich | Inhalt |
|---|---|
| **Kopfzeile** | Dateiname, Status („Berechne … 45 %“, „Aktuell“, Fehler), Tastenkürzel (?), Farbschema, *Bild öffnen*, *Profile*, *Exportieren* |
| **Links** | Einstellungen in vier Abschnitten: *Bild & Größe*, *Farben*, *Stichart*, *Maschine* |
| **Mitte** | Vorschau mit Linealen und Werkzeugleiste, darunter der *Stickablauf* |
| **Rechts** | *Übersicht*: Stiche, Dauer, Faden, Farbwechsel, Schneide-Pausen, Sprung-Status mit den Verbindungen, Rahmen, Garnfarben, Hinweise |

## Der normale Ablauf

1. **Bild öffnen:** Knopf *Bild öffnen* (⌘O), Datei irgendwohin ins Fenster ziehen, oder
   ein Bildschirmfoto mit **⌘V einfügen**. PNG, JPEG, GIF, BMP. Eine `.dst`-Datei öffnet
   sich zum Ansehen (siehe [Datei ansehen](#datei-ansehen)).
2. **Größe** in Millimetern eingeben und den Rahmen wählen. Das Abzeichen neben dem
   Rahmen sagt „passt“ oder „ragt 12 mm über“.
3. **Farben** prüfen: Stimmen die erkannten Ebenen? Garnfarbe und Reihenfolge anpassen.
4. **Stichart** wählen — „Automatisch“ passt meistens.
5. **Ablauf ansehen:** Leertaste startet die Simulation.
6. **Exportieren** (⌘E) als DST, „Speichern“ — die Datei wird dabei gleich geprüft.

Jede Änderung wird nach 0,3 Sekunden neu berechnet. Bis das neue Ergebnis da ist,
bleibt das alte gedimmt stehen; Zoom und Ausschnitt bleiben, wo sie sind. Die
Einstellungen werden laufend gesichert und beim nächsten Start wiederhergestellt. Das
Bild selbst wird nicht gespeichert: Nach einem Neustart öffnest du es neu.

**Mehrere Fenster:** Ein zweiter Start öffnet ein weiteres Fenster, und jedes kann ein
eigenes Bild bearbeiten. Das Programm hält die zuletzt benutzten vier Bilder im
Speicher. Ist das Bild eines Fensters inzwischen verdrängt (oder wurde das Programm neu
gestartet, während das Fenster offen blieb), lädt die Oberfläche es von selbst noch
einmal hoch — du musst nichts tun.

**Gut geeignet:** Strichzeichnungen, Logos, Grafiken mit klaren Flächen, auch
Bildschirmfotos. Fotos gehen mit wenigen Farben, werden aber grob.

---

## Bild & Größe

| Einstellung | Wirkung |
|---|---|
| **Breite / Höhe** (mm) | Größe des **Motivs** auf dem Stoff, 5–1000 mm. Mit dem Kettensymbol gekoppelt: Die Höhe folgt dem Motiv. |
| **Einpassung** | nur ohne Kopplung: *Einpassen* (ganzes Motiv, es bleibt Rand), *Ausfüllen* (Format ganz gefüllt, Überstand fällt weg), *Strecken* (verzerrt) |
| **Leeren Rand abschneiden** | transparente oder einfarbige Ränder zählen nicht zur Größe (Standard an), ebenso einzelne Flecken, die zu klein zum Sticken sind. Sonst bestimmt der Bildrahmen die Größe, nicht das Motiv. |
| **Rahmen** | „R1 mit backup“ 190 × 130 mm (15 mm Eckenradius), „r3“ 130 × 80 mm, „Maschine: voller Verfahrweg“ 288 × 303 mm, „Eigene Größe …“ (Breite, Höhe, Eckenradius). Die Rahmen des Backends (`hoops.json`) werden gelesen, wenn es daneben liegt. |

Der Rahmen-Check rechnet wie das Backend: Muster mittig eingespannt, mit abgerundeten
Ecken. Ragt es über, verweigert das Backend den Start.

## Farben

| Einstellung | Wirkung |
|---|---|
| **Farben erkennen** | *Automatisch* (erkennt zweifarbige Vorlagen selbst), *Einfarbig*, *Mehrfarbig*. Darunter steht, was erkannt wurde. |
| **Anzahl Garnfarben** | bei mehrfarbig 2–12; höchstens so viele Farben, weniger heißt weniger Garnwechsel |
| **Schwelle** | bei einfarbig: *Automatisch* oder fest (0–255). Gestickt wird, was sich vom Grund abhebt: auf hellem Grund das Dunkle, auf dunklem Grund das Helle — helle Schrift auf dunklem Grund erkennt das Programm also selbst. Trifft eine feste Schwelle kein Pixel, bleibt nichts zu sticken (mit Hinweis) — nur eine Vorlage ganz ohne Helligkeitsunterschied wird dann vollständig gestickt. |
| **Umkehren (hell statt dunkel)** | stickt die andere Seite der Schwelle: den Grund statt der Grafik, die Grafik bleibt als Stoff frei — wie ein Negativ |
| **Hintergrund weglassen** | die Farbe am Bildrand wird nicht gestickt (Standard an). Farbe: automatisch erkannt, transparent, oder mit der Pipette selbst gewählt (klick ins Bild, Esc bricht ab). **Toleranz**: wie ähnlich eine Farbe dem Hintergrund sein darf, um mit wegzufallen. |
| **Aufräumen** | *Kleinste Fläche* (0,8 mm²): kleinere Flecken gehen in der Nachbarfarbe auf. *Schmalster Saum* (0,3 mm): schmalere Farbsäume an Kanten (vom Kantenglätten) gehen an die Nachbarfarbe. |

### Ebenen

Die Liste **„Ebenen in Stickreihenfolge“** zeigt jede Garnfarbe als Zeile: Farbkreis,
Name, Stichart, Fläche, Stiche, Zahl der getrennten Teile, Auge. Heißen zwei Farben
gleich, werden sie unterschieden („Dunkelrot“ und „Hellrot“, sonst durchnummeriert).

- **Reihenfolge:** Zeile ziehen, oder Alt + ↑/↓. Ohne Eingriff wird die größte Fläche
  zuerst gestickt (sie liegt dann zuunterst).
- **Garnfarbe:** Farbkreis anklicken. Die Farbe gilt für Vorschau und Datei (DST
  speichert keine Farben, PES und JEF schon).
- **Name:** anklicken und umbenennen, etwa „Madeira 1147“.
- **Auge:** Ebene auslassen („wird ausgelassen“).
- **Stichart:** Das Kästchen zeigt, was gestickt wird — bei „Automatisch“ die
  tatsächliche Wahl, etwa „Auto: Satin + Linie“.
- **Zeile anklicken:** Der Abschnitt *Stichart* bearbeitet dann **nur diese Ebene**
  („Nur für …“). *Wie Standard* nimmt die Abweichung zurück. Die anderen Ebenen werden in
  der Vorschau gedimmt.

Was du an einer Ebene einstellst (Garnfarbe, Name, Auge, Reihenfolge, eigene Stichart),
hängt an ihrer Farbe. Verschiebt sich die erkannte Farbe ein wenig, weil du Größe,
Farbanzahl oder Toleranz änderst, folgt die Einstellung ihr trotzdem — bis zu einem
Farbabstand von ΔE 12 (Lab).

## Stichart

Oben der Umschalter **„Standard für alle“ / „Nur für &lt;Ebene&gt;“**. Darunter die
Kacheln mit einem kleinen Bild je Stichart und ein Satz dazu; bei „Automatisch“ steht
dort auch, was gewählt wurde („Gewählt: Rot → Tatami · Orange → Satin“). Es erscheinen
nur die Regler, die zur gewählten Stichart gehören. Einzelheiten und Verfahren:
[03-sticharten.md](03-sticharten.md).

| Stichart | wann |
|---|---|
| **Automatisch** | fast immer: dünne Linien als Mittellinie, schmale Streifen als Satin, Flächen als Tatami; gleich dicke Linien einer Farbe werden gleich gestickt |
| **Tatami** | ruhige Füllung für Flächen jeder Größe |
| **Kreuz** | dichter, textiler; doppelte Stichzahl |
| **Wellen**, **Zickzack** | dekorative Flächen |
| **Fluss** | Fell, Wasser, organische Flächen; „Neu würfeln“ gibt ein anderes Muster |
| **Konzentrisch** | Ringe entlang der Kontur, betont die Form |
| **Spirale** | eine Doppelspirale je Fläche, ohne sichtbaren Ansatz |
| **Satin** | Schrift, Ränder, Striche von etwa 1–5 mm |
| **Mittellinie** | Strichzeichnungen |
| **Nur Kontur** | nur der Umriss |
| **Nicht sticken** | Farbe auslassen |

| Regler | bei | Standard |
|---|---|---:|
| Winkel der Reihen (Drehknopf, Zahl, 0°/45°/90°/135°) | Tatami-Arten | 45° |
| Zweiter Winkel | Kreuz | 135° |
| Reihenabstand | Tatami-Arten, Konzentrisch, Spirale | 0,4 mm |
| Stichlänge | Tatami-Arten, Konzentrisch, Spirale | 3,0 mm |
| Versatz der Einstiche | Tatami-Arten | 4 Reihen |
| Ausschlag, Wellenlänge | Wellen, Zickzack | 1,5 / 10 mm |
| Größe der Strömung, Stärke, Muster-Nr. | Fluss | 12 / 2,5 mm, Nr. 1 |
| Dichte der Satinstiche | Satin | 0,4 mm |
| Stichlänge der Linie, Dreifachstich | Mittellinie, Nur Kontur | 2,0 mm, aus |
| Linie bis / Satin bis | Automatisch | 0,8 / 5 mm |

**Unterlage** (*Keine*, *Kante*, *Fläche*, *Beides*; dazu Abstand zum Rand und
Reihenabstand): eine lockere Stützlage unter der Füllung, hält große Flächen glatt.
Kostet etwas mehr Stiche.

**Rand** (*Kein*, *Laufstich*, *Dreifach*, *Satin*; beim Satin die Breite): wird nach der
Füllung gestickt, macht Kanten sauber.

Ist eine Stichlänge größer, als die Maschine je Stich schafft, sagt der Regler das; die
Stiche werden dann kürzer.

## Maschine

Standardmäßig eingeklappt.

| Einstellung | Standard | Wirkung |
|---|---:|---|
| **Tempo** | 600/min | daraus folgt der größte Rahmenweg je Stich: bei 600/min 3,5 mm. Schneller heißt kürzere Stiche. Mehr als 12,1 mm fasst ein Stich in der DST-Datei nicht; das begrenzt erst bei sehr langsamem Tempo (bis 175/min). |
| **Vernähen** | an, 0,8 mm | Fadenanfang und -ende mit kleinen Stichen sichern — die Maschine tut es nicht selbst; dazu die Länge der Vernähstiche |
| **Brücken nähen bis** | 10 mm | jedes Stück Verbindungsfaden, das sichtbar bleibt (auf blankem Stoff oder auf schon Gesticktem, ohne später überstickt zu werden), wird bis zu dieser Länge genäht — zwischen getrennten Teilen ebenso wie innerhalb einer Fläche. Längere Stücke werden zur Schneide-Pause. 0 = keine Grenze, die Maschine hält nie zum Schneiden an. |
| **Verbindungsstich** | 2,0 mm | Stichlänge der Wege unter späteren Stichen; kurz bleibt besser versteckt |
| **Mindeststich** | 0,3 mm | kürzere Stiche werden zusammengelegt oder verlängert, sie würden den Faden verknoten |
| **Überlappung der Farben** | 0,3 mm | so weit reicht eine Farbe unter die Nachbarfarbe — gegen Lücken |
| **Zugausgleich** | 0,2 mm | Reihen werden an beiden Enden verlängert, weil der Faden den Stoff zusammenzieht; gilt für alle Ebenen |

Stell das Tempo auf das, womit du wirklich stickst. Die Grenze gilt dann für jede
Bewegung der Datei.

---

## Vorschau

| Element | Wirkung |
|---|---|
| **Stickerei / Bild / Farbflächen** (Tasten 1, 2, 3) | wie gestickt · das aufbereitete Bild · die erkannten Farbflächen |
| **Verbindungen** (Taste V) | Verbindungswege hervorheben: *verdeckt* (fein gestrichelt), *sichtbar auf dem Stoff* (orange), *sichtbar auf der Stickerei* (violett), *Fahrt nach Pause* (rot gestrichelt, wird später abgeschnitten) |
| **Einstiche** | Einstiche als Punkte (ab starkem Zoom) |
| **Rahmen** | Rahmenumriss mit Eckenradius; rot, wenn das Muster übersteht |
| **Stoff** | hell, dunkel, Jeans oder eigene Farbe |
| **Zoom** | Mausrad oder Zwei-Finger-Geste um den Mauszeiger, ⌘+ / ⌘−, *Einpassen* (⌘0 oder Doppelklick); 100 % = Originalgröße |
| **Verschieben** | ziehen |

Unten links steht die Lage des Mauszeigers in mm.

## Stickablauf

*(Bild „Stickablauf: Stich 6.652 von 15.486, zweite Farbe halb fertig, Verbindungen eingeblendet“ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

Die Leiste unter der Vorschau ist die Simulation: Bis zur Position ist der Faden
gestickt, der Rest blass, die Nadel markiert, die letzten Stiche hervorgehoben.

| Bedienung | Wirkung |
|---|---|
| **Leertaste** / Abspielknopf | abspielen, anhalten |
| **1×, 10×, 50×, 200×** | Tempo; 1× ist so schnell wie die Maschine |
| **Leiste klicken oder ziehen** | springen; Farbabschnitte, Garnrollen-Symbol = Farbwechsel, Schere = Schneide-Pause. Ein Klick auf ein Symbol springt genau zu dieser Pause und zeigt sie im Bild. |
| **← / →** | einen Stich zurück / vor; mit Umschalt 100 Stiche |
| **Bild ↑ / Bild ↓** | vorige / nächste Pause (Farbwechsel oder Schneide-Pause) |
| **Pos1 / Ende** | an den Anfang / das Ende |

Die Zeile darunter sagt zum Beispiel „Stich 1.234 von 12.345 · 2:03 von 20:34 min ·
Farbe 2/4 · Schneide-Pause folgt“ (steht die Nadel genau auf einer Pause: „Hier:
Farbwechsel“).

## Übersicht

| Anzeige | Bedeutung |
|---|---|
| **Stiche** | Einstiche insgesamt (jeder Punkt der Datei ist einer) |
| **Dauer** | Stiche × 60 / Tempo, **ohne** Pausen |
| **Faden** | alles, was genäht wird, einschließlich Verbindungen |
| **Farbwechsel**, **Schneide-Pausen** | die Handpausen; anklickbar (siehe unten) |
| **„0 Sprünge — alles genäht“** | keine Bewegung über der Grenze; sonst „… Sprünge — zu lang für die Maschine“ mit *Zeigen*. Darunter die Verbindungen zwischen den Nähten: *verdeckt* (m) und *sichtbar* (mm, mit der Zahl der Stellen), dazu der längste Stich mit Grenze |
| **Warnungen** (gelb, direkt darunter) | etwa zu geringe Deckung, Stiche über den Rand einer Fläche hinaus, ein zu großes Muster oder ein sichtbares Stück Verbindungsfaden, das länger als „Brücken nähen bis“ geblieben ist |
| **Größe & Rahmen** | gestickte Größe, Rahmen, passt? |
| **Garnfarben in Stickreihenfolge** | je Farbe Stiche, Fadenlänge und die Stichart, die wirklich gestickt wird |
| **Hinweise** | was Analyse und Planung bemerkt haben (grau), etwa erkannter Hintergrund, abgeschnittener Rand, aufgeräumte Flecken |

**Stellen ansehen:** *Farbwechsel*, *Schneide-Pausen*, *sichtbar · … Stellen* und bei zu
langen Bewegungen *Zeigen* lassen sich anklicken. Die Vorschau zoomt dann auf die erste
Stelle und hebt sie hervor (sichtbare Verbindungen: die längste zuerst); eine Leiste
oben in der Vorschau sagt, was dort liegt, blättert mit ihren Pfeilen oder Bild ↑/↓ weiter,
*Im Ablauf zeigen* setzt den Stickablauf dorthin, Esc schließt. *verdeckt* anklicken
blendet alle Verbindungen ein oder aus (wie Taste V). Das Feld klappt mit dem Symbol
oben rechts ein.

---

## Exportieren

⌘E oder *Exportieren*.

| Format | wofür |
|---|---|
| **DST** | für die eigene Maschine (empfohlen) |
| EXP | andere Stickmaschinen |
| PES | Brother (Farben aus der Brother-Palette) |
| JEF | Janome (Farben aus der Janome-Palette) |
| SVG | Vektorbild der Stiche zum Ansehen |
| PNG | Vorschaubild wie gestickt |

- **Dateiname** (vorgeschlagen: Bildname) und **Ordner** (vorgeschlagen:
  `Stickdateien` im Arbeitsordner neben Stickprogramm und Backend, bei dir
  `~/Desktop/Projekte/sticken/Stickdateien` — bestimmt aus dem Ort des Programms, passt
  also auch nach einem Verschieben; zuletzt benutzte Ordner zur Auswahl). Der Name bekommt
  immer die Endung des gewählten Formats — das Backend erkennt das Format an der Endung.
- **Speichern** schreibt die Datei. Gibt es sie schon, fragt das Programm. Eine DST wird
  danach sofort so gelesen, wie das Backend sie liest, und geprüft: „Datei geprüft:
  keine Probleme — so kann die Maschine sie sticken“ oder die Liste der Probleme. Dann
  *Im Finder zeigen*.
- **Herunterladen** gibt die Datei über den Browser aus (ohne Prüfung), ebenfalls
  immer mit der Endung des gewählten Formats.
- Während gespeichert oder vorbereitet wird, lässt sich der Dialog nicht schließen — der
  Export liefe im Programm ohnehin weiter. Wird ein anderes Bild geöffnet (auch per
  Ziehen oder Einfügen), schließt sich der Dialog: Er gehört zum vorigen Bild.

Die Datei lädst du dann im Dashboard des Backends hoch. Beim ersten Mal: bitte eine
Probe sticken, ob oben und unten stimmen ([02-sprungfrei.md](02-sprungfrei.md#oben-und-unten-y-richtung--bitte-einmal-testen)).

## Datei ansehen

Eine fertige `.dst` (öffnen oder hineinziehen) wird so gezeigt, wie das Backend sie
liest: Vorschau, Stickablauf, Kennzahlen und Prüfung — auch Dateien anderer Programme
oder der alten Version. Sprünge, die mit voller Geschwindigkeit genäht würden, erscheinen
als Brücke; Sprünge nach Pausen als „Fahrt nach Pause“. Geprüft wird mit der Maschine
(Tempo, Rahmen) dieses Fensters, so wie sie beim Öffnen eingestellt ist. Die Einstellungen sind in diesem
Modus ausgeblendet; *Zurück zu &lt;Bildname&gt;* kehrt zum geöffneten Bild zurück.

*(Bild „Die Datei der alten Version für die Dose (150 mm) in „Datei ansehen““ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

## Profile

Ein Profil speichert, **wie** gestickt wird: Maschine, Farbregeln, Standard-Stichart.
Nicht gespeichert werden Größe, Einpassung, eine selbst gewählte Hintergrundfarbe und
die Einstellungen einzelner Ebenen — die gehören zum Bild.

| Vorlage | Inhalt |
|---|---|
| Strichzeichnung | einfarbig, Mittellinie, 2-mm-Stiche |
| Logo / Flächen | Farben automatisch, Tatami 45°, Flächenunterlage |
| Aufnäher mit Satinrand | Tatami, Satinrand 2 mm, Unterlage Kante + Fläche |
| Fotomotiv grob | mehrfarbig, 5 Farben, Tatami mit 0,45 mm Abstand, kleinste Fläche 2 mm² |

Im Menü *Profile*: Vorlage oder eigenes Profil laden, *Aktuelle Einstellungen
speichern*, eigenes Profil löschen, **altes Profil importieren** (`.stickprofil` der
Version 2; nicht mehr passende Einstellungen werden mit Hinweis weggelassen).

Ablage: `~/.stickprogramm/profile/`. Die zuletzt benutzten Einstellungen liegen in
`~/.stickprogramm/letzte-einstellungen.json`; auf der Kommandozeile gehen beide mit
`--profile` bzw. `--settings`.

## Tastenkürzel

(Unter Windows Strg statt ⌘.) Die Taste **?** oder der Tastatur-Knopf in der Kopfzeile
zeigt die Übersicht auch im Programm.

| Taste | Wirkung |
|---|---|
| ⌘O | Bild oder Stickdatei öffnen |
| ⌘V | Bild aus der Zwischenablage einfügen |
| ⌘E | Exportieren |
| ⌘0 · ⌘+ · ⌘− | Einpassen · vergrößern · verkleinern |
| 1 · 2 · 3 | Vorschau: Stickerei · Bild · Farbflächen |
| V | Verbindungen zeigen / ausblenden |
| Leertaste | Stickablauf abspielen / anhalten |
| ← / → | einen Stich zurück / vor (mit Umschalt: 100) |
| Pos1 / Ende | Ablauf an den Anfang / das Ende |
| Bild ↑ / Bild ↓ | vorige / nächste Pause; in „Stellen ansehen“ die vorige / nächste Stelle |
| ↑ / ↓ | in Zahlenfeldern um einen Schritt ändern (mit Umschalt: zehn) |
| Alt + ↑ / ↓ | ausgewählte Ebene in der Reihenfolge verschieben |
| ? | Übersicht der Tastenkürzel |
| Esc | Stellen-Ansicht schließen, Pipette abbrechen, Dialog schließen |

Alle Bedienelemente sind auch mit der Tabulatortaste erreichbar. Das Farbschema (wie
das System, hell, dunkel) wechselt der Knopf mit dem Halbkreis in der Kopfzeile.

---

## Wenn etwas nicht klappt

| Anzeige | Was tun |
|---|---|
| Banner „Keine Verbindung zum Stickprogramm“ | Das Programm wurde beendet (etwa weil das Fenster lange zu war). Neu starten, dann *Erneut versuchen*. |
| „ragt … mm über“ | kleiner machen oder anderen Rahmen wählen; das Backend startet sonst nicht |
| Linien werden als Satin statt als Mittellinie gestickt | ihre Breite liegt über „Linie bis“ (0,8 mm): Stichart *Mittellinie* wählen oder „Linie bis“ erhöhen |
| Zu viele Farben / Grautöne als eigene Ebene | *Einfarbig* wählen oder die Anzahl Garnfarben senken |
| Weißes im Motiv fehlt | Weiß auf weißem Papier gilt als Hintergrund, auch mitten im Motiv (bewusst so, siehe [06](06-entscheidungen.md)). Abhilfe: den Hintergrund im Bildprogramm transparent machen — dann ist Weiß eine Motivfarbe. |
| Schneide-Pausen, die du nicht willst | „Brücken nähen bis“ erhöhen (oder 0 für nie) — die Verbindung bleibt dann sichtbar genäht |
| Warnung „… % der Fläche sind bestickt“ | eine Fläche wird nicht ganz gedeckt; meist sehr schmale Stellen. Andere Stichart probieren. |
| Warnung „Stiche ragen bis … mm über die Fläche hinaus“ | dort wird das Muster größer als gezeichnet. Andere Stichart probieren. |
| Nach dem Neustart ist das Bild weg | Bilder werden nicht gespeichert, nur die Einstellungen. Bild neu öffnen. |
