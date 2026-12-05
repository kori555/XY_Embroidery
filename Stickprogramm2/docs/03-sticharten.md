# 03 · Sticharten

Was jede Stichart macht, wie sie es macht und wann sie passt. Allen gemeinsam:

- Eine zusammenhängende Fläche („Insel“) wird **ein einziger Faden**. Verbindungen
  darin plant die Wegsuche über das Kostenraster ([02-sprungfrei.md](02-sprungfrei.md)).
- Keine Bewegung ist länger als die Maschinengrenze (3,4 mm geplant, 3,5 mm nach dem
  Runden, bei 600/min). Eine eingestellte Stichlänge darüber wird entsprechend
  verkürzt; die Oberfläche weist darauf hin.
- Kein Stich unter 0,3 mm: Was eine Stichart kürzer erzeugt (etwa an Reihenwenden),
  verschmilzt oder verlängert die letzte Prüfung
  ([02-sprungfrei.md](02-sprungfrei.md#8-letzte-prüfung-safety)).
- Gleiche Eingabe, gleiche Einstellungen → gleiche Datei. Zufallsmuster haben einen
  festen Startwert.

Längen in mm, Winkel in Grad gegen den Uhrzeigersinn ab waagerecht, so wie du auf den
Bildschirm schaust (0° waagerechte Reihen, 90° senkrechte, 45° nach rechts ansteigend).

*(Bild „Sticharten am Beispiel des Logos“ ist im öffentlichen Repository nicht enthalten: Das gezeigte Motiv stammt nicht von mir, die Bildrechte sind ungeklärt.)*

## Überblick

| Stichart | Schlüssel | deckt? | gut für |
|---|---|---|---|
| Automatisch | `auto` | je Fläche | fast alles; wählt Mittellinie, Satin oder Tatami |
| Tatami (parallel) | `tatami` | ja | Flächen jeder Größe — die ruhige Standardfüllung |
| Kreuz | `cross` | ja | dichte, textile Flächen (doppelte Stichzahl) |
| Wellen | `wave` | ja | dekorative Flächen |
| Zickzack | `zigzag` | ja | Fischgrat-Muster |
| Fluss (Perlin) | `noise` | ja | Fell, Wasser, organische Flächen |
| Konzentrisch | `concentric` | ja | Formen betonen, runde Flächen |
| Spirale | `spiral` | ja | runde und längliche Flächen ohne sichtbaren Ansatz |
| Satin | `satin` | ja | schmale Streifen 1–5 mm: Schrift, Ränder, Striche |
| Mittellinie | `centerline` | nein | Strichzeichnungen, dünne Linien |
| Nur Kontur | `outline` | nein | nur den Umriss sticken |
| Nicht sticken | `none` | – | Farbe auslassen |

„Deckt“ heißt: Die Stichart verdeckt Faden, der vorher darunter gelegt wurde. Nur unter
deckenden Farben dürfen Verbindungen anderer Farben verschwinden.

---

## Automatisch

Entscheidet nach der Strichbreite, gemessen auf dem Skelett der Fläche. Zuerst je Insel:

1. typische Breite (Median) unter **„Linie bis“** (0,8 mm) → **Mittellinie**;
2. sonst: auch die breiten Stellen (90-%-Wert der Skelettpunkte) höchstens
   **„Satin bis“** (5 mm) breit **und** die Fläche länglich (Fläche / Breite² > 3,
   Breite = dieser 90-%-Wert) → **Satin**;
3. sonst **Tatami**.

Median und 90-%-Wert statt der größten Breite, weil Kreuzungen und Kleckse an einer
Linie die größte Breite weit über die Strichstärke heben; ein breiter Körper mit
schmalen Ausläufern hat dagegen einen hohen 90-%-Wert und bleibt Tatami.

Dann **je Farbe**: Zwischen Mittellinie und Satin entscheidet für alle Linieninseln
einer Farbe gemeinsam deren typische Strichbreite (der flächengewichtete Median). So
werden gleich dicke Striche einer Zeichnung alle gleich gestickt, auch wenn ihre
gemessene Breite knapp um „Linie bis“ schwankt. Nur Inseln, die deutlich dünner
(unter „Linie bis“ ÷ 1,5, also 0,53 mm) oder deutlich breiter (über „Linie bis“ × 1,5,
also 1,2 mm) sind, behalten ihre eigene Wahl; Tatami-Inseln bleiben Tatami. Was
gewählt wurde, zeigt die Oberfläche an der Ebene und in der Übersicht.

**Parameter:** „Linie bis“ (0–5 mm, Standard 0,8), „Satin bis“ (0–12 mm, Standard 5).
Warum 0,8 mm: Ein Laufstich deckt 0,4 mm; ab etwa 0,8 mm Strichbreite gibt eine
Satinsäule in Strichbreite das Bild treuer wieder.

---

## Tatami (parallel)

Gerade Reihen im eingestellten Winkel, die Einstiche von Reihe zu Reihe versetzt
(Ziegelmuster).

**Verfahren:**

1. **Reihen.** Reihe k liegt bei (k + ½) · Reihenabstand, gemessen vom festen Ursprung
   des Musters — die Reihen benachbarter Inseln liegen deshalb auf denselben Linien.
   Jede Reihe wird alle 0,1 mm gegen das Randabstandsfeld der Fläche geprüft; wo das
   Vorzeichen wechselt, liegt ihr Ende (linear interpoliert). Reihenstücke unter 0,2 mm
   entfallen (die Nachbarreihen decken sie), Lücken unter 0,3 mm in einer Reihe werden
   überbrückt.
2. **Zugausgleich.** Jedes Reihenende wird um den Zugausgleich verlängert (Standard
   0,2 mm), aber nie in eine schmale Lücke hinein — sonst wüchse sie zu.
3. **Graph und Weg** (Verfahren von Ink/Stitch). Knoten sind die Reihenenden. Kanten:
   jede Reihe, und entlang jedes Umrisses (Außenrand und Löcher) die Randstücke zwischen
   benachbarten Reihenenden, jedes zweite doppelt. Dann hat jeder Knoten geraden Grad,
   und ein Euler-Weg existiert. Er wird vom **Endpunkt** aus gesucht und nimmt, wo er
   kann, eine Reihe; ohne freie Reihe die kürzeste freie Randkante (Ink/Stitch nimmt die
   erste). Rückwärts gelesen liegen so die Randwege einer Gegend **vor** ihren Reihen und
   werden von ihnen zugedeckt.
4. **Kreis oder offener Weg.** Liegen Anfang und Ende auf demselben Umriss, wird
   zusätzlich ein offener Weg vom Anfang zum Ende gebaut. Beide werden durchgespielt; der
   billigere gewinnt, wobei sichtbarer Verbindungsfaden 50-fach zählt. Der offene Weg
   spart meist die Hälfte des Verbindungsfadens.
5. **Nähen.** Einstiche auf einem globalen Gitter längs der Reihe; Reihe k ist um
   (k / Versatz mod 1) · Stichlänge verschoben. Beide Reihenenden werden eingestochen,
   Gitterpunkte näher als 0,3 mm an einem Ende entfallen. Jede Reihe wird sofort als
   genäht gemeldet. Wenden zwischen Nachbarreihen bis 5 mm werden direkt genäht (entlang
   des Umrisses, wenn die Sehne die Fläche verlassen würde); sonst plant die Wegsuche.
6. Trifft keine Reihe die Fläche (schmaler als ein Reihenabstand quer zu den Reihen),
   wird ihr Umriss als Laufstich gestickt.

| Parameter | Standard | Bereich | Wirkung |
|---|---:|---|---|
| Winkel der Reihen | 45° | ±360° | Glanz und Wirkung ändern sich mit der Richtung |
| Reihenabstand | 0,4 mm | 0,15–5 | 0,4 deckt normales 40er-Garn; größer wirkt lichter |
| Stichlänge | 3,0 mm | 0,8–12 | länger glatter und glänzender; über der Maschinengrenze wird verkürzt |
| Versatz der Einstiche | 4 Reihen | 1–8 | nach so vielen Reihen wiederholt sich das Muster; verhindert Rillen |
| Zugausgleich | 0,2 mm | 0–1 | gilt für alle Ebenen (eine Eigenschaft des Stoffs) |

**Grenzen:** Bei baumartigen Formen (Kamm, Krallen) muss jeder Ast außer dem letzten
verdeckt angefahren und zurück gestickt werden — viel verdeckter Verbindungsfaden. An
Taschenecken bleiben kleine sichtbare Wege (gemessen 1–3 mm je Fläche).

## Kreuz

Zwei Tatami-Lagen übereinander, im Winkel und im zweiten Winkel (Standard 45° und
135°). Die zweite Lage beginnt, wo die erste endet. Während ihrer Planung gilt die erste
im Kostenraster als offen (sie liegt ja darunter), danach wieder als genäht. Etwa die
doppelte Stichzahl.

## Wellen und Zickzack

Tatami-Reihen, die seitlich ausschwingen. Die Reihen sind Höhenlinien eines Feldes
φ = c · (v + A · sin(2π u / λ)); u läuft längs, v quer zu den Reihen, A ist der
Ausschlag, λ die Wellenlänge. Zickzack nimmt statt des Sinus eine Dreieckswelle, und
jede Reihe bekommt an jedem Knick einen Einstich.

Weil die Reihen in den Flanken der Welle enger zusammenrücken, hält der Faktor c den
tatsächlichen Reihenabstand zwischen −20 % und +25 % des eingestellten. Reicht das
nicht, wird der Ausschlag verkleinert (bei Wellen höchstens 0,19 λ). Beim Zickzack
gleicht c die Flanken exakt aus, aber an jedem Knick klafft zwischen Nachbarreihen ein
kleines Dreieck, das mit der Steigung wächst (bei Steigung 10: Deckung nur noch ≈ 96 %).
Deshalb ist der Ausschlag beim Zickzack auf 0,75 λ begrenzt (Flankensteigung 4A/λ ≤ 3).
Abgetastet werden gekrümmte Reihen so, dass die Spalten auch in steilen Flanken
höchstens 0,1 mm Faden auseinanderliegen — sonst sprängen die Reihen über schmale Löcher.

| Parameter | Standard | Bereich |
|---|---:|---|
| Ausschlag | 1,5 mm | 0–10 |
| Wellenlänge | 10 mm | 1–100 |

Dazu alle Tatami-Parameter.

## Fluss (Perlin)

Reihen, die einem ruhigen Zufallsfeld folgen, wie gekämmtes Fell:
φ = c · (v + A · N(p / σ)) mit geglättetem Perlin-Rauschen N aus zwei Oktaven. Der
Ausschlag wird so begrenzt, dass jede Reihe ein durchgehender Bogen ohne Schleife
bleibt. Gleiche Nummer („Muster Nr. …“), gleiches Muster; „Neu würfeln“ wählt eine
andere.

| Parameter | Standard | Bereich |
|---|---:|---|
| Größe der Strömung | 12 mm | 1–100; groß = weite, ruhige Bögen |
| Stärke | 2,5 mm | 0–10 |
| Muster-Nummer | 1 | beliebig |

---

## Konzentrisch

Ringe entlang der Kontur, Ring um Ring nach innen; betont die Form.

**Verfahren:** Die Ringe sind Höhenlinien des Randabstands bei (k + ½) · Reihenabstand
— der äußere Ring liegt eine halbe Reihe innerhalb des Rands, Nachbarringe eine Reihe
auseinander. Ein Spannbaum verbindet Ringe, die sich auf höchstens gut zwei Reihen
nahekommen. Genäht wird wie bei Ink/Stitch „innen nach außen“: Der Faden taucht am
Eintritt Ring für Ring nach innen und stickt die Ringe auf dem Rückweg, jeweils bis
eine Reihe vor den eigenen Anfang. Die Verbindungen sind etwa eine Reihe lang und
liegen unter den danach gestickten Ringen; bei sehr großem Reihenabstand (eine
Verbindung darf bis drei Reihen lang sein) werden sie in Stiche bis zur Maschinengrenze
geteilt. Benachbarte Ringe beginnen um eine halbe
Stichlänge versetzt, damit die Einstiche nicht in radialen Linien stehen.

**Gratlinien:** Endet der innerste Ring eines Streifens, bevor die Mitte erreicht ist,
bliebe eine bis zu zwei Reihen breite weiße Mittellinie. Dort wird zusätzlich die
Höhenlinie bei (k + 1,1) · Abstand gestickt (am Plus-Test: Deckung 96,9 % → 99,8 %).
Zerfällt die Fläche an einer Engstelle schmaler als eine Reihe, verbindet ein verdeckter
Weg die Teile — kein Teil geht verloren.

**Parameter:** Reihenabstand, Stichlänge (wie Tatami). Der Faden endet eine Reihe
neben seinem Anfang.

## Spirale

Eine durchgehende Doppelspirale je Fläche (verbundene Fermat-Spiralen nach Zhao u. a.
2016), ohne sichtbaren Ansatz.

**Verfahren:** Der Ringbaum (wie bei Konzentrisch) zerfällt in Ketten verschachtelter
Ringe. Jede Kette aus mindestens drei Ringen wird eine Fermat-Doppelspirale: einwärts
über die geraden Ringe, auswärts über die ungeraden zurück; jede Windung wandert
gleichmäßig von einem Ring auf den übernächsten. Ein- und Austritt liegen eine Reihe
nebeneinander auf dem äußeren Ring. Verzweigt die Fläche, hängen die Spiralen der Äste
mit zwei kurzen Verbindungen im innersten Ring der Eltern-Spirale. **Kein Ast wird
weggelassen** (Ink/Stitch schneidet Äste ab). Kürzere Ketten laufen als Ringe.

**Grenzen:** Am Eintritt und an der Wende in der Mitte liegen die Linien für eine
Windung etwas dichter (etwa 5 % mehr Faden, sichtbar dichterer Rand am Eintritt).

---

## Satin

Glänzende Stiche quer über schmale Streifen, von Rand zu Rand. Für Schrift, Ränder und
Striche von etwa 1 bis 5 mm Breite.

**Verfahren:**

1. **Gerüst** ist das Skelett der Fläche, aufbereitet: Sporne gekappt, dicht
   benachbarte Verzweigungen zu einem Knoten zusammengelegt, freie Enden bis kurz vor
   den Strichrand verlängert (nie aus der Fläche hinaus), Mittellinien geglättet.
2. **Sprossen** stehen senkrecht auf der Mittellinie und reichen bis an den Rand — oder
   bis ins Gebiet einer anderen Kante des Gerüsts. So deckt eine Säule einen seitlichen
   Klecks, läuft aber nicht in ein benachbartes Stück der Fläche.
3. **Abstand** der Sprossen richtet sich nach der Schiene, die schneller vorrückt: Auf
   der Außenseite einer Kurve liegen die Einstiche 0,4 mm auseinander. Wo die Innenseite
   zu dicht würde, rücken Einstiche stufenweise nach innen (0 / 15 / 30 / 45 % der
   Breite), sonst stapelte sich dort der Faden zu einem Knoten.
4. **Ecken** zwischen 100° und 160° Knick werden auf Gehrung genäht. An Verzweigungen
   läuft das geradeste Armpaar als Säule durch; die anderen Arme enden knapp darunter.
5. **Lange Sprossen:** Ist eine Sprosse länger als die Maschinengrenze, wird sie
   geteilt; die Teilungspunkte wandern von Sprosse zu Sprosse um den goldenen Schnitt,
   damit keine sichtbare Naht quer über die Säule entsteht.
6. **Ein Faden:** Tiefensuche über das Gerüst. Hinunter läuft ein Laufstich auf der
   Mittellinie (verdeckt, zugleich Unterlage), zurück die Satinsäule darüber. Kanten auf
   dem Weg vom Anfang zum Ende werden nur einmal genäht, direkt als Satin.
7. Zugausgleich: die Hälfte des Werts je Schiene; sehr schmale Striche (1 Pixel) werden
   zu einer 0,35-mm-Säule.
8. **Zwickel stopfen:** Stellen der Fläche, die keine Sprosse erreicht (weiter als
   0,3 mm von jedem Stich, ab 0,12 mm² — etwa neben Verzweigungen und Klecksen),
   bekommen ein kleines Zickzack quer zu ihrer Längsachse, eingefügt dort, wo der Faden
   ihnen am nächsten kommt.

**Parameter:** „Dichte der Satinstiche“ (Abstand entlang der Säule, 0,2–1,5 mm,
Standard 0,4). Satin bekommt keine zusätzliche Unterlage — der Mittellauf ist schon eine.

**Grenzen:** Kleckse und stark verzweigte Flächen (Krallen) werden zwar gedeckt, aber
dichter und unruhiger als echte Satinsäulen. An geknickten Y-Verzweigungen bei 5 mm
Breite liegt der endende Arm teils auf der durchlaufenden Säule.

---

## Mittellinie

Eine Laufstichlinie auf der Mitte dünner Striche — die Stichart für Strichzeichnungen.

**Verfahren:**

1. **Liniennetz** aus dem Skelett der Fläche. Aufbereitet, weil das rohe Pixelskelett
   sichtbar falsch näht: Sporne kürzer als max(0,8 mm, 1,5 × Strichbreite) weg; dicht
   benachbarte Verzweigungen und flache Kreuzungen werden ein Knoten (zwei sich
   kreuzende Striche ergeben im Skelett oft zwei Gabeln mit einem Steg); Verzweigungen
   rücken auf die Gerade ihrer durchlaufenden Arme (sonst Delle im Balken eines T) —
   aber nur, wenn jeder Arm vom neuen Knoten aus in der Fläche bleibt (sonst kürzte etwa
   eine dünne Linie, die aus einem Punkt kommt, gerade über den Stoff ab);
   freie Enden werden bis kurz vor das Strichende verlängert; jede Kante wird geglättet
   (±0,25 mm) und vereinfacht (0,05 mm).
2. **Laufstich** je Kante: Stichlänge 2 mm, in Kurven kürzer, bis die Sehne höchstens
   0,1 mm von der Linie abweicht; an Ecken über 45° sticht die Nadel genau auf die Ecke.
   Danach werden Stiche unter 0,3 mm verschmolzen.
3. **Offener Briefträgerweg.** Jede Linie mindestens einmal, möglichst wenige doppelt:
   Die Knoten ungeraden Grades werden paarweise über kürzeste Wege verbunden (bis 16
   exakt, darüber gierig mit Verbesserung), bis auf zwei, die Anfang und Ende werden —
   gewählt in derselben Paarung, damit der Faden nahe am gewünschten Anfang beginnt und
   Richtung nächste Insel endet.
4. **Geradeaus durch Kreuzungen.** An jedem Knoten werden die ankommenden Linien zu
   Übergängen gepaart, die geradesten zuerst; die so entstehenden Schleifen werden dort
   verbunden, wo es am wenigsten Richtungswechsel kostet.
5. **Doppelte Strecken** sticht der zweite Durchgang **exakt in die Löcher des ersten**,
   rückwärts. Der doppelte Faden liegt genau aufeinander und wirkt wie eine etwas
   kräftigere Linie.
6. Winzige Flecken ohne Skelett bekommen einen kurzen Heftstich.

| Parameter | Standard | Bereich | Wirkung |
|---|---:|---|---|
| Stichlänge der Linie | 2,0 mm | 0,8–5 | kürzer folgt Kurven genauer, länger wirkt ruhiger |
| Dreifachstich | aus | an/aus | jede Linie vor, zurück, vor — kräftiger, dreifache Stichzahl |

**Gemessen** (Dosen-Strichzeichnung, 150 mm): 4,9 % mehr Faden als das Liniennetz lang
ist, alle Skelettpixel bis auf die gekappten Spitzen spitzer Ecken höchstens 0,3 mm von
der Naht. Zeichnungen mit vielen Sackgassen kosten mehr: Strichzeichnung (Skelett)
+15,8 %. Spitze Ecken verlieren ihre äußerste Spitze (bis 0,7 mm).

## Nur Kontur

Nur der Umriss als Laufstich (oder Dreifachstich), die Fläche bleibt frei. Die Linie
läuft 0,2 mm innerhalb des Rands, damit der 0,4 mm breite Faden ganz auf der Fläche
liegt. Jeder Umriss (Außenrand und Löcher) wird ganz umrundet; die Umrisse werden vom
jeweils aktuellen Punkt aus angefahren. Nach der Runde läuft der Faden auf denselben
Einstichen weiter bis zu der Stelle, von der aus der nächste Umriss am nächsten liegt —
sonst läge der Weg dorthin quer über der Fläche, hier also auf blankem Stoff. Striche
unter 1 mm Breite bekommen stattdessen einen Laufstich auf ihrer Mitte (eine Kontur um
einen 0,5-mm-Strich zerfiele in Bruchstücke). Parameter: Stichlänge der Linie,
Dreifachstich.

## Nicht sticken

Die Farbe wird ausgelassen — wie das Auge-Symbol in der Ebenenliste.

---

## Unterlage

Eine lockere Stützlage in derselben Garnfarbe **vor** der Deckfüllung. Hält große
Flächen glatt und verhindert, dass die Füllung im Stoff versinkt. Nur unter flächigen
Sticharten (Tatami und Varianten, Konzentrisch, Spirale); Satin hat seinen Mittellauf.

| Art | was gestickt wird |
|---|---|
| Keine | nichts (Standard) |
| Kante | ein Laufstich um die Fläche, um den Einzug nach innen versetzt (2,5-mm-Stiche) |
| Fläche | Tatami-Reihen quer zur Deckfüllung (Winkel + 90°), weiter Abstand, 3-mm-Stiche |
| Beides | erst Kante, dann Fläche |

| Parameter | Standard | Bereich |
|---|---:|---|
| Abstand zum Rand (Einzug) | 0,6 mm | 0–3 |
| Reihenabstand der Unterlage | 2,0 mm | 0,8–10 |

Flächen, die schmaler sind als 2 × Einzug + Reihenabstand, bekommen keine Unterlage.
Die Unterlage wird im Kostenraster nicht als genäht gemeldet: Die Deckfüllung kommt
darüber, Verbindungen dürfen also auch über ihr verschwinden.

## Rand

Wird nach der Füllung einer Fläche gestickt und macht Kanten sauber.

| Art | was gestickt wird |
|---|---|
| Kein | nichts (Standard) |
| Laufstich | wie „Nur Kontur“, 0,2 mm innerhalb des Rands |
| Dreifach | dasselbe als Dreifachstich |
| Satin | ein Satinband der eingestellten Breite (0,5–6 mm, Standard 1,5) auf der Innenseite jedes Rands |

**Satinrand:** Die Mitte des Bandes ist die Höhenlinie des Randabstands bei halber
Breite; die Sprossen stehen damit senkrecht auf dem Rand. Die äußere Schiene liegt
0,1 mm innerhalb des Rands, die innere bei der vollen Breite — oder am Grat, wo die
Fläche schmaler als zwei Bandbreiten ist (dann liegt die Mitte tiefer; die innere
Schiene erreicht auf breiten Teilen derselben Fläche trotzdem die volle Breite). Scharfe
Ecken auf Gehrung, einspringende Ecken mit Kurzstich-Versatz; Eckfenster und Gehrung
richten sich nach der tatsächlichen Bandbreite in der Umgebung, damit an schmalen
Spitzen nichts über die Fläche hinaussticht. Mit Unterlage im Stil läuft vorher ein Mittellauf um das
Band. Die Wege zwischen mehreren Rändern (Außenrand, Löcher) liegen zwangsläufig auf der
eigenen Füllung. Linien und Konturen bekommen keinen zusätzlichen Rand.

---

## Für alle Farben

| Einstellung | Standard | Wirkung |
|---|---:|---|
| Überlappung der Farben | 0,3 mm | jede Farbe reicht so weit unter die später gestickte Nachbarfarbe (nie in den Stoff) — gegen Lücken, wenn der Stoff zieht |
| Zugausgleich | 0,2 mm | Reihen und Satinsprossen werden um so viel verlängert |
| Kleinste Fläche | 0,8 mm² | kleinere Flecken gehen in der Nachbarfarbe auf |
| Schmalster Saum | 0,3 mm | schmalere Farbsäume an Kanten (vom Kantenglätten) gehen an die Nachbarfarbe |
