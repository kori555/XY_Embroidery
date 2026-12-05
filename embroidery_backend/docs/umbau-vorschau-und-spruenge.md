# Umbau: exakte Stickdateien und sprungfreie Wegführung

Stand vor dem Umbau, gemessen an den Dateien in `muster_daten/` (alle aus
Stickprogramm2, 10.000–27.000 Stiche, Median-Stichlänge 0,36–1,27 mm).

## Teil 1 — Die Datei ist unantastbar

### Was vorher passierte

| Ursache | Wirkung (Karpfen, 132,7 × 114,9 mm) |
|---|---|
| Zentrierung auf die Bounding-Box, bei **jeder** Anfrage neu | Ursprung der Datei liegt 5,7 mm neben der Box-Mitte |
| Breitenfeld rundet auf 0,1 cm und wird zurückgeschickt | 132,7 → „13,3" → Maßstab 1,00226 ohne Zutun |
| Rahmenanpassung verkleinert still | Motiv kleiner als die Datei |
| Vernähstiche werden immer ergänzt | 6 Stiche mehr, obwohl die Datei eigene hat |
| Vorschau passt sich dem Rahmen an (267 mm) | 2,6 px/mm, Faden auf ≥ 1,1 px deckend → Klumpen |

Zusammen: bis **5,8 mm** Abweichung im Standardweg.

### Regeln ab jetzt

1. **Es wird nie skaliert.** `fit_pattern` verschiebt nur (starr, ganzzahlig in
   Schritten) und spiegelt auf Wunsch. Größe ändern heißt *neu erzeugen*:
   PNG → neu konvertieren, SVG → neu abtasten, Stickdatei → in Stickprogramm2.
   Nur dort wird die Stichdichte passend neu gerechnet.
2. **Ein fester Anker.** Die Platzierung wird einmal beim Laden bestimmt (Mitte
   der Bounding-Box) und ändert sich danach durch keine Bearbeitung mehr.
3. **Ganzzahlig und exakt.** DST speichert in 0,1 mm = 8 Schritte bei 80 /mm.
   Der Anker wird einmal auf ganze Schritte gerundet und dann abgezogen — jede
   Relativbewegung der Datei bleibt dadurch bitgenau erhalten.
4. **Eine einzige Stichfolge.** Vorschau und Maschine lesen dieselbe Liste.
   Vernähstiche kommen nur noch bei selbst erzeugten Mustern dazu.
5. **Passt nicht → melden, nicht verkleinern.** Überstand in mm je Achse,
   Start gesperrt.

### Vorschau

- Übertragung in ganzen Schritten, nicht in gerundeten Millimetern.
- Faden in echter Stärke (0,4 mm). Unter 1 px wird **Teildeckung** gezeichnet
  statt einer Mindestbreite — sonst wird ein dichtes Motiv zum Klumpen.
- Ab ausreichendem Zoom Nadeleinstiche als Punkte.
- Ansicht passt sich standardmäßig dem **Muster** an, nicht dem Rahmen.
- Das fertig gezeichnete Muster liegt in einer Zwischenebene; Markierungen,
  Fortschritt und Werkzeuge werden darüber gezeichnet, ohne das ganze Muster
  jedes Mal neu zu rechnen.

## Teil 2 — Sprünge nur noch zwischen Inseln

### Warum der bisherige Weg nicht reichte

Der alte Optimierer hat nahe Punkte mit einer Toleranz zu einem Knoten
**verschmolzen**. Stickprogramm2 hat genau diesen Ansatz gemessen und
verworfen (`docs/07-wegfuehrung.md` dort): bei Stichen, die kürzer sind als die
Toleranz, zieht das transitive Verschmelzen ganze Abschnitte zu Klumpen
zusammen. Die Stichlängen hier liegen im Median bei 0,4 mm — genau dieser Fall.

### Das Verfahren

1. **Fadengraph ohne Verschmelzen.** Jeder Stichpunkt ist ein eigener Knoten,
   jeder Stich eine Kante. Lange Stiche bekommen Zwischenpunkte, damit sich
   kreuzende Nähte überhaupt einen Punkt in der Nähe haben.
2. **Berührungen als Kanten.** Punkte verschiedener Nahtstücke, die näher als
   1,5 mm beieinander liegen, werden verbunden — mit dreifachem Gewicht, damit
   der Weg über vorhandenen Faden bevorzugt wird.
3. **Inseln** = Zusammenhangskomponenten dieses Graphen.
4. **Innerhalb einer Insel** werden die Nahtstücke per Rundreise (gierig,
   dann 2-opt über **Graphabstände**) angeordnet; jedes Stück bleibt in sich
   unverändert, darf aber rückwärts laufen. Jeder Übergang wird durch den
   kürzesten Weg im Graphen ersetzt und auf ≤ 2 mm Stichlänge abgetastet.
5. **Zwischen Inseln** bleibt je ein Sprung — das ist das mathematische Minimum.
   Farbwechsel sind feste Grenzen.

### Erwartung aus den Messungen (Grenze 1,5 mm)

| Datei | Sprünge vorher | Inseln | Sprünge nachher | Zusatzfaden |
|---|---:|---:|---:|---:|
| Karpfen (png) | 11 | 1 | 0 | +2,7 % |
| Katzen | 345 | 1 | 0 | +36 % |
| Karpfen (image) | 182 | 4 | 3 | +38 % |
| Karpfen (größjer) | 400 | 7 | 6 | +33 % |
| bullit | 30 | 6 | 5 | +28 % |

Der Zusatzfaden liegt **auf vorhandener Naht** und ist dort nicht zu sehen;
der Faden, den die Sprünge vorher quer über den Stoff gelegt haben (bei dieser
Maschine wird jeder Sprung genäht), entfällt.

### Bedienung

Eigener Schritt, nicht automatisch: „Sprünge entfernen" legt die Verbinder als
markierte Stiche an. „Vorher/Nachher" zeigt das Original zum Vergleich.
„Alles zurücknehmen" stellt die Datei exakt wieder her.

---

## Ergebnis (nach der Umsetzung gemessen)

### Teil 1

An allen elf Dateien in `muster_daten/`: Relativbewegungen, Kommandofolge und
die Liste an die Maschine **bitgenau identisch** zur Datei - auch mit
absichtlich falschem Groessenfeld (5 x 3 cm). Keine zusaetzlichen
Vernaehstiche bei Stickdateien.

Vorschau: Karpfen (20.445 Stiche) in **4,3 ms** gezeichnet, Massstab 8,97 statt
vorher 2,6 px/mm. Verschieben **0,06 ms** je Bild, Zoomen 6,6 ms.

### Teil 2

| Datei | vorher | nachher | Zusatzfaden | kritisch bei 600/min |
|---|---:|---:|---:|---|
| Karpfen (png) | 11 | 0 | +2,5 % | |
| Rose | 1 | 0 | +1,6 % | |
| Katzen | 345 | 0 | +20 % | **46 -> 0** |
| Karpfen (groessjer) | 400 | 6 | +20 % | |
| Karpfen (image) | 182 | 3 | +22 % | **51 -> 2** |
| Landschaft | 51 | 2 | +18 % | |
| bullit | 30 | 5 | +26 % | |

Besser als die Vorab-Schaetzung (Katzen: erwartet +36 %, erreicht +20 %),
weil jede Insel dort betreten wird, wo man ohnehin gerade steht, und die
2-opt-Stufe vektorisiert mehr Runden schafft.

### Unterwegs gefunden

- **PNG: Groessenfeld meinte das Bild, nicht das Motiv.** Die Umwandlung
  rechnete mit der Breite des ganzen Bildes inklusive Rand, das Feld zeigte
  danach die Motivbreite. "12 cm" ergab ein kleineres Motiv - und die naechste
  Umwandlung lief mit dem zurueckgeschriebenen, noch kleineren Wert. Jetzt
  wird die Bildbreite nachgerechnet: 8 / 12 / 5 cm ergeben exakt 80,0 / 120,0 /
  50,0 mm Motiv.
- **SVG** wird bei anderer Groesse neu abgetastet: 69 -> 104 mm, Stichlaenge
  bleibt 2,5 mm (gestreckt waeren es 3,75 mm).
