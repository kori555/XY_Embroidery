# 02 · Sprungfrei sticken

Wie das Programm eine Stickdatei baut, die auf einer Maschine ohne Nadelheber und
ohne Fadenschere funktioniert — und was das Näh-Backend danach mit ihr macht.

---

## 1. Die Maschine

| Eigenschaft | Folge für die Datei |
|---|---|
| Die Nadel lässt sich nicht heben. | Jeder Punkt der Datei ist ein Einstich. Ein DST-„Sprung“ (JUMP) wird genauso genäht wie ein Stich — als gerader Faden. |
| Es gibt keine Fadenschere. | Jeder Fadenanfang und jedes Fadenende muss in der Datei vernäht sein; abgeschnitten wird später von Hand. |
| Der Rahmen hat je Nadelumdrehung ein festes Zeitfenster und fährt mit konstanter Geschwindigkeit ohne Rampe. | Jede Bewegung zwischen zwei Einstichen ist begrenzt. Die längere Achse bestimmt die Fahrzeit (Tschebyschew-Abstand: max(\|dx\|, \|dy\|)). |
| Farbwechsel und Schneide-Pausen sind Handpausen. | Sie kosten Zeit und Aufmerksamkeit; das Programm setzt sie nur, wo es nicht anders geht. |
| Faden 0,4 mm breit. | Reihenabstand 0,4 mm deckt; Stiche unter 0,3 mm verknoten den Faden. |

### Die Bewegungsgrenze

Aus der Firmware (6000 Schritte/s, 80 Schritte/mm, eine halbe Nadelumdrehung Zeit)
folgt:

```
Grenze = 2250 / Stiche pro Minute   (mm, Tschebyschew)
```

Das Programm nutzt davon 95 % und prüft **nach dem Runden auf das 0,1-mm-Raster der
DST-Datei**, denn erst das Runden entscheidet, was die Maschine wirklich fährt:

```
maxStepUnits = min(121, floor(Grenze × 10 × 0,95))     (Einheiten zu 0,1 mm)
```

121 Einheiten = 12,1 mm ist der längste Stich, den ein DST-Datensatz fasst. Diese
Obergrenze greift nur bei sehr langsamem Tempo (bis 175 Stiche/min); darüber bestimmt
die Maschine die Grenze.

| Stiche/min | Grenze | erlaubt je Stich |
|---:|---:|---:|
| 300 | 7,50 mm | 7,1 mm |
| 500 | 4,50 mm | 4,2 mm |
| **600** (Standard) | **3,75 mm** | **3,5 mm** |
| 700 | 3,21 mm | 3,0 mm |
| 800 | 2,81 mm | 2,6 mm |

Die Stichgeneratoren planen mit einer Einheit Reserve (3,4 mm bei 600/min), weil das
Runden beider Endpunkte einen Stich um bis zu 0,1 mm je Achse verlängern kann.
Tschebyschew heißt auch: Ein diagonaler Stich darf bis 3,5 · √2 ≈ 4,9 mm lang sein.

---

## 2. Das Ziel

Je Farbe **ein durchgehender Faden**. Verbindungen („Wege“) liegen unter Stichen, die
erst danach kommen — unter noch offenen Reihen derselben Fläche oder unter einer
späteren Farbe —, nicht obenauf und möglichst nie auf blankem Stoff. Wo zwei Inseln
derselben Farbe nur über blanken Stoff verbunden werden können, ist die Brücke so kurz
wie möglich.

**Pausenregel:** Bliebe ein zusammenhängendes Stück Verbindungsfaden länger als
**„Brücken nähen bis“** (Standard 10 mm) sichtbar — auf blankem Stoff oder auf schon
Gesticktem, ohne dass später noch Naht darüberkommt —, wird stattdessen pausiert:
vernähen, Schneide-Pause, von Hand weiterkurbeln, vernähen. Das gilt für Brücken
zwischen Inseln ebenso wie für Wege innerhalb einer Füllung. Mit 0 hält die Maschine
nie zum Schneiden an.

Im Programm trägt jeder Nadelpunkt seine Herkunft mit (Füllung, Unterlage, Kontur,
Satin, Linie, verdeckte Verbindung, Brücke, Vernähstich, Fahrt nach Pause). In der
Datei steht das nicht, aber Vorschau und Kennzahlen können so genau sagen, welcher
Faden sichtbar bleibt.

---

## 3. Das Kostenraster

Alle Wegentscheidungen beruhen auf einem Raster über das ganze Muster (Zellen
0,25 mm; bei sehr großen Mustern gröber, höchstens 4 Millionen Zellen). Jede Zelle
weiß, welcher Farbe sie gehört, ob sie am Rand einer Fläche liegt und ob dort schon
Faden liegt. Ein Millimeter Verbindungsfaden kostet:

| Zelle | Faktor | Warum |
|---|---:|---|
| eigene Fläche, noch offen, deckende Stichart | 1 | verschwindet unter den eigenen Reihen |
| … davon die Randzone (0,3 mm) | ×2 | am Rand schaut Faden leicht heraus |
| spätere Farbe, deckende Stichart | 1,5 | verdeckt, aber erst nach dem Farbwechsel |
| … wenn diese deutlich heller ist (ΔL* > 35) | ×2 | dunkler Faden scheint durch helle Füllung |
| eigene Linie oder Kontur (nicht deckend) | 4 | nur teilweise überdeckt |
| auf schon genähtem eigenem Faden | 6 | sichtbar obenauf |
| auf schon genähtem Faden einer anderen Farbe | 12 | sichtbar, andere Farbe |
| blanker Stoff | 20 | voll sichtbar |

Schon liegender Faden zählt nicht, wo später noch Naht darüberkommt: Früherer Faden in
der eigenen, noch offenen Fläche (etwa der Überlappungsstreifen einer vorigen Farbe)
kostet wie deren Rand, jeder Faden in einer späteren deckenden Farbe wie diese.

Jede Stichart meldet jede fertige Reihe **sofort** als genäht. Die nächste Verbindung
sieht sie also schon und läuft um sie herum, unter die Reihen, die noch kommen.

Wegsuche: kurze gerade Wege (unter 2 mm, keine teurere Zelle unterwegs) bleiben gerade;
sonst A* auf dem Raster, danach Abkürzen, Vereinfachen und Glätten — jeweils nur, wenn
der Weg dadurch höchstens 10 % teurer wird und keine teurere Zellart berührt. Genäht
wird der Weg als Laufstich mit höchstens 2 mm Stichlänge.

**Linienbänder.** Eine Mittellinie deckt nur ihre Fadenbreite. Deshalb gehört eine
Linienfläche im Kostenraster nur mit einem schmalen Band (±0,15 mm) um dasselbe
Skelett, aus dem auch die Mittellinie genäht wird, ihrer Farbe; der Rest der
Strichfläche zählt als Stoff. Verbindungen zwischen Linieninseln laufen dadurch genau
auf der gestickten Linie und liegen unter oder auf ihr. Ohne das lagen Brücken, die die
Planung für verdeckt hielt, 0,3–0,5 mm neben der Linie auf dem Stoff (gemessen an der
Strichzeichnung). Bei „Nur Kontur“ gilt dasselbe für das Randband, auf dem die Kontur
läuft.

---

## 4. Innerhalb einer Fläche

Jede Stichart liefert für eine zusammenhängende Fläche einen einzigen Faden. Wie, steht
im Einzelnen in [03-sticharten.md](03-sticharten.md); das Prinzip:

- **Tatami und Varianten** — Reihen als Kanten eines Graphen, Randwege zwischen den
  Reihenenden, jede zweite doppelt; dann ist jeder Knoten gerade, und ein Euler-Weg
  existiert (Verfahren von Ink/Stitch). Der Weg wird vom Endpunkt aus gesucht und
  bevorzugt Reihen; dadurch liegen die Randwege einer Gegend **vor** deren Reihen und
  werden von ihnen zugedeckt. Kurze Wenden zwischen Nachbarreihen werden direkt genäht.
- **Konzentrisch, Spirale** — die Verbindungen zwischen den Ringen sind etwa eine Reihe
  lang und liegen unter den danach gestickten Ringen.
- **Satin** — Tiefensuche über das Skelett: hinunter ein Laufstich auf der Mittellinie,
  zurück die Satinsäule darüber. Der Mittellauf ist zugleich Unterlage und ganz verdeckt.
- **Mittellinie** — offener Briefträgerweg über das Liniennetz. Muss eine Linie zweimal
  genäht werden, sticht der zweite Durchgang exakt in die Löcher des ersten. In einem
  zusammenhängenden Strichnetz gibt es so keine Verbindung neben der Linie.

---

## 5. Zwischen den Inseln einer Farbe

*(Bild „Strichzeichnung 150 mm: Brücken (orange) zwischen den Buchstaben, sonst alles auf der Linie“ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

1. **Kandidaten.** Eine Dijkstra-Suche startet gleichzeitig in allen Inseln der Farbe
   und läuft über die Wegkosten des Rasters. Jede Zelle gehört danach zu der Insel, von
   der aus sie am billigsten erreichbar ist (ein Voronoi-Diagramm nach Wegkosten statt
   Luftlinie). Wo zwei solche Gebiete aneinanderstoßen, ist der Weg über die Grenze ein
   Kandidat; je Inselpaar zählt der billigste. Eine Brücke unter einer später gestickten
   Farbe ist damit „näher“ als eine gleich lange über blankem Stoff.
2. **Spannbaum.** Aus den Kandidaten wählt Kruskal den minimalen Spannbaum — die
   billigste Art, alle Inseln zu verbinden.
3. **Pausenkanten.** Eine Baumkante, deren Weg länger als „Brücken nähen bis“ (10 mm)
   **am Stück sichtbar** bliebe — auf Stoff oder auf fertiger Stickerei, die nicht mehr
   überstickt wird —, wird zur Pausenkante. Sie wird nur genommen, wenn es keine andere
   Verbindung gibt; dort wird geschnitten statt genäht.
4. **Gruppen und Reihenfolge.** Inseln, die durch genähte Brücken verbunden sind, bilden
   eine Gruppe (ein Faden). Die Gruppen werden als offener Weg geordnet (nächster
   Nachbar, dann 2-opt), von der Nadel bis zur nächsten Farbe.
5. **Nähen einer Gruppe.** Tiefensuche über den Baum. Jede Insel wird erst gestickt,
   wenn alle ihre Unterbäume fertig sind: Bis dahin ist sie offen, und der Weg zur
   nächsten Brücke läuft verdeckt unter ihrer späteren Füllung. Über eine Brücke geht es
   hin und auf **denselben Einstichen** zurück. Nur der Ast zum Ausgang wird zuletzt
   genommen und nicht zurückgegangen; diesen Ast macht die Planung so lang wie möglich,
   damit möglichst wenige Brücken doppelt genäht werden.
6. **Je Insel:** Unterlage, Deckfüllung (endet am Abgang der letzten Brücke bzw. am
   Ausgang), Rand.
7. **Nachprüfung des fertigen Fadens.** Manche Wege zeigen sich erst im fertigen Faden,
   etwa ein Weg, den eine Stichart quer über eigene fertige Reihen plant. Deshalb misst die
   Planung zuletzt jede Kette aus Verbindungsstichen so wie die Kennzahlen (verdeckt ist
   nur, worüber später noch Naht läuft oder was in einer später gestickten deckenden
   Farbe liegt) und schneidet an jeder, die länger als „Brücken nähen bis“ am Stück
   sichtbar bliebe: Das Stück davor endet am letzten Nahtpunkt, nach der Schneide-Pause
   geht es am Ziel der Kette weiter. Zellen, die eine spätere Farbe nur mit einem
   Randpixel berühren (Zellmitte Stoff), gelten dabei nicht als überstickt. Bleibt in
   den Kennzahlen trotzdem ein Stück länger als „Brücken nähen bis“ (+0,5 mm) sichtbar,
   erscheint eine Warnung.

## 6. Zwischen den Farben

- **Reihenfolge:** Was du in der Ebenenliste festlegst, sonst die größte Fläche zuerst
  (sie liegt dann zuunterst).
- **Überlappung:** Jede Farbe wächst um 0,3 mm unter die später gestickten Nachbarfarben
  (nie in den Stoff). Sonst blitzen an den Farbgrenzen Lücken durch, weil der Stoff beim
  Sticken zieht.
- **Ausgang und Eingang:** Eine Farbe endet an ihrem Punkt, der der nächsten Farbe am
  nächsten liegt; die nächste beginnt an ihrem Punkt, der der Nadel am nächsten liegt.
  So bleibt die Fahrt nach dem Farbwechsel kurz, meist kürzer als ein Stich.
- **Ablauf:** vernähen, Farbwechsel (C3), Fahrt zum Anfang der neuen Farbe, vernähen.
  Passt die Fahrt in die Bewegungsgrenze, ist sie ein normaler Stich; sonst ein JUMP,
  den du nach dem Garnwechsel von Hand kurbelst. Wäre sie kürzer als ein Mindeststich,
  entfällt sie, und der neue Faden beginnt an der Nadel (ein Stummel von 0,1–0,2 mm
  würde nur den Faden verknoten). Dasselbe gilt nach einer Schneide-Pause.

## 7. Vernähen

Muster wie im Backend: `[q, a, q, a]` — a ist der Anfangs- bzw. Endpunkt, q liegt
0,8 mm entfernt **auf der Naht**, die dort ohnehin verläuft (am Anfang auf der kommenden,
am Ende auf der letzten). Die Vernähstiche verschwinden so unter bzw. in dieser Naht.
Läge q auf blankem Stoff, rückt es in die eigene Farbe, notfalls in irgendeine gestickte.

Vernäht wird am Musteranfang und -ende sowie vor und nach jedem Farbwechsel und jeder
Schneide-Pause. Das Backend setzt für Dateien **keine** Vernähstiche; ohne sie zöge sich
der Faden nach einem Schnitt wieder heraus.

## 8. Letzte Prüfung (Safety)

Nach der Planung, auf dem gerundeten 0,1-mm-Raster:

1. Jeder Stich, der länger als die Grenze ist, wird in gleiche Stücke geteilt. Das sollte
   nie nötig sein; die Zahl steht in den Hinweisen (in allen Prüffällen 0).
2. Stiche ohne Bewegung fallen weg — außer Vernähstichen und dem Stich direkt vor einem
   Schnitt, den das Backend als Auslöser der Pause braucht.
3. Innere Stiche unter 0,3 mm werden verschmolzen, sofern der neue Stich die Grenze
   einhält, kein Vernähstich betroffen ist und dort keine Wende liegt (Richtungswechsel
   über 90°: Reihenenden sind absichtlich kurz).
4. Was dann noch zu kurz ist (Wenden, Anschlüsse an Vernähstiche und Brücken, vom
   Runden verkürzte Stiche), wird verlängert: Ein Punkt rückt auf einen Nachbarpunkt des
   Rasters, höchstens √5 Einheiten ≈ 0,22 mm weit — gut eine halbe Fadenbreite — und nie
   über die bisherige Ausdehnung des Musters hinaus. Die Nachbarbewegungen müssen dabei
   die Grenze halten und dürfen nicht selbst zu kurz werden; Vernähstiche und die
   Punkte, auf die sie zurückkehren, bleiben, wo sie sind.

Sprünge, Schnitte, Farbwechsel und das Ende werden dabei nie entfernt und nie für sich
verschoben; sie wandern nur mit, wenn der Stich direkt davor rückt.

---

## 9. Die DST-Datei

Das Programm schreibt DST selbst (Tajima: 512 Byte Kopf, je Datensatz 3 Byte,
höchstens ±121 Einheiten = 12,1 mm je Achse, +y zeigt nach oben). Die Kodierung ist
dieselbe wie bei pyembroidery; bei gleichen Datensätzen sind die Stichdaten
byteweise gleich.

| Befehl im Programm | in der Datei |
|---|---|
| Stich | ein Stich-Datensatz. Einer über 121 Einheiten bricht das Schreiben ab, statt heimlich zu Sprüngen zu werden. |
| Sprung (nur nach Pausen und am Anfang) | die kleinste Zahl gleich langer JUMP-Datensätze |
| Schnitt | der pyembroidery-Schnittdreier JUMP(+2,+2), JUMP(−4,−4), JUMP(+2,+2) |
| Farbwechsel | C3-Datensatz |
| Ende | END (`00 00 F3`), genau einmal, danach nichts mehr |

- **Ursprung** ist die Mitte der Einstiche. Die Datei beginnt dort und fährt mit
  möglichst wenigen Sprüngen zum ersten Nadelpunkt; der letzte Sprung landet genau
  darauf (pyembroidery würde die Kette mit einem bis zu 12,1 mm langen Stich beenden,
  den diese Maschine mit voller Geschwindigkeit nähen würde).
- **Kopf:** `ST` zählt die Nadel-Datensätze, `+Y`/`−Y` die Ausdehnung nach oben/unten.

### Warum nie drei Sprünge hintereinander

Das Backend liest DST mit pyembroidery in der Standardeinstellung. Dabei gilt:

- 1–2 JUMP-Datensätze nach einem Stich bleiben Sprünge und werden **mit voller
  Geschwindigkeit genäht**;
- **3 oder mehr** JUMP-Datensätze nach einem Stich werden zu einer **Schneide-Pause**
  („Sprung: Maschine anhalten …“), danach wird jeder Sprung von Hand gekurbelt;
- Sprungketten nach einem Farbwechsel, nach einem Schnitt oder am Dateianfang werden nie
  zu einer Schneide-Pause.

Deshalb schreibt das Programm **jede Bewegung im Motiv als Stich** — sie ist ja immer
kürzer als die Grenze. JUMP gibt es nur am Anfang und nach Pausen, wo keine
Schneide-Pause entstehen kann. Die einzige Folge von drei Sprüngen direkt nach einem Stich ist der
gewollte Schnittdreier. Er wirkt nur **direkt nach einem Stich** als Schnitt ohne
Einstich; nach einem Sprung würde er als ±0,2-mm-Wackelstiche genäht. Die Planung setzt
deshalb vor jeden Schnitt einen Stich (das Vernähen), und der Schreiber verweigert einen
Schnitt an anderer Stelle.

Zum Vergleich die alte Version (PEmbroider-Schreiber): Jeder Linienzug begann mit einem
Sprung, und jede Bewegung ab 10 mm wurde in 5–10 mm lange Sprünge zerlegt — immer über
der Grenze, ab 20 mm drei Datensätze und damit eine ungewollte Schneide-Pause.

*(Bild „Die Datei der alten Version für dasselbe Motiv (150 mm) in „Datei ansehen“: 30 Bewegungen über 3,5 mm, 2 ungewollte Schneide-Pausen, längster Stich 9,5 mm, kein Endbefehl“ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

### Selbstprüfung nach dem Speichern

Jede gespeicherte DST-Datei wird sofort neu gelesen, so wie das Backend sie liest
(Schnitte wie pyembroidery erkannt, Ketten mit Summe 0 entfernt, Anfahrt auf ihr Ziel
gelegt), und geprüft: keine ungewollte Schneide-Pause, keine Bewegung über der Grenze
ohne Pause davor, END vorhanden und nichts dahinter, passt in den Rahmen (mittig, mit
abgerundeten Ecken). Die Oberfläche meldet „Datei geprüft: keine Probleme“ oder die
Liste; auf der Kommandozeile macht das `--check`. Eine unabhängige Gegenprobe mit
pyembroidery selbst steht in [05-messungen.md](05-messungen.md).

---

## 10. Was das Backend mit der Datei macht

Gelesen im Quelltext des Backends (`embroidery_backend/stitchhost`) und mit
Testdateien nachgeprüft:

- **Hochladen** im Dashboard (`POST /api/pattern`): pyembroidery liest die Datei mit
  Standardeinstellungen, Einheiten ÷ 10 = mm, gelesen wird bis zum ersten END. Sonst
  passiert nichts: keine Wegoptimierung, keine Sprungentfernung, keine Skalierung, keine
  Vernähstiche. „Sprünge entfernen“ und „Automatisch ausbessern“ laufen nur auf
  Knopfdruck — für Dateien dieses Programms sind sie nicht nötig.
- **Stich und Sprung** sind dort dasselbe: ein `MOVE` und ein Nadelzyklus.
- **Schneide-Pause und Farbwechsel** halten an, bis du „Weiter“ drückst. Die Meldung
  zählt die folgenden Bewegungen über 2 mm („die ersten N Stiche langsam von Hand“).
- **Anfahrt:** Eine Kette aus mindestens zwei Sprüngen am Dateianfang wird auf ihr Ziel
  gelegt; der Rahmen fährt dorthin, bevor genäht wird. Die k Sprünge werden k Einstiche
  im selben Loch — sie gehören praktisch zum Vernähen am Anfang.
- **Lage:** Die Mitte des Begrenzungsrechtecks (aller Stiche und Sprünge) kommt in die
  Rahmenmitte. Der Ursprung der Datei wird nicht benutzt.
- **Rahmen:** Ragt das Muster über den gewählten Rahmen (R1 190 × 130 mm mit 15 mm
  Eckenradius, r3 130 × 80 mm), verweigert das Backend den Start. Skaliert wird nie —
  die Größe aus dem Programm ist endgültig.
- **Zu lange Bewegung:** Das Backend fährt sie trotzdem und meldet danach nur
  „W FAST“. Geteilt wird nichts. Die Datei muss also stimmen — daher die Prüfung oben.

### Oben und unten (Y-Richtung) — bitte einmal testen

Das Programm schreibt Standard-DST: +y zeigt im Bild nach oben, wie bei pyembroidery und
PEmbroider. Das Backend rechnet für seinen **eigenen** PNG-Import mit y nach oben, liest
DST aber über pyembroidery, das y beim Lesen umdreht, und dreht es danach nicht zurück.
Folge: **Dateien dieses Programms kommen im Backend an der Waagerechten gespiegelt an**,
verglichen mit einem PNG, das das Backend selbst umwandelt. Das war mit der alten
Version genauso (gemessen an einer Testdatei: ein Balken oben links im Bild lag im
Backend unten).

Welche der beiden Richtungen auf dem Stoff richtig herum ist, hängt von Motorrichtung
und Verdrahtung der Y-Achse ab. Das entscheidet **eine Probestickerei** eines
unsymmetrischen Motivs (etwa ein großes „F“). Liegt es falsch herum, hilft im Backend der
Haken „Spiegel Y“ (er wird dort nicht gespeichert). Das Programm kann auch gespiegelt
schreiben, bietet das aber absichtlich erst an, wenn der Test entschieden hat.
