# Sprünge entfernen – sprungfreie Wegführung

Stand nach dem Umbau von `stitchhost/routing.py`. Ziel: **kein Sprung mehr, und
das Bild wird dabei nicht schlechter.**

## Warum das hier anders ist als bei jeder Stickmaschine

Die Nadel lässt sich nicht heben, es gibt keinen Fadenabschneider. Ein Sprung
wird deshalb nicht übersprungen, sondern als gerade Linie quer über den Stoff
**genäht**. Und der Rahmen hat pro Nadelstich nur ein festes Zeitfenster
(Tschebyschew-Distanz ≤ 3,75 mm bei 600 Stichen/min): Ein weiterer Weg heißt,
die Nadel sticht in fahrenden Stoff.

Jeder Übergang zwischen zwei Nahtstücken muss also genäht werden. Die einzige
Frage ist, **wo** der Faden dabei liegt:

| Lage des Verbinders | sichtbar? |
|---|---|
| unter Naht, die **später** noch genäht wird | nein (Ink/Stitch „underpath“, Brother US8335584B2) |
| auf Naht, die **schon fertig** ist | ja, als Faden obenauf |
| auf blankem Stoff | ja; unter ~3 mm fällt es kaum auf (Wilcom/Hatch-Schwelle) |

## Ausgangslage (altes `route()`), gemessen

- Zwischen Inseln blieb je ein Sprung, und zwar dort, wo die vorige Insel
  zufällig endete: bis **105 mm** als eine einzige Bewegung, obwohl die Inseln
  an anderer Stelle nur 1,6–4,8 mm auseinanderlagen (Summe des minimalen
  Spannbaums je Datei: 6,6–16,2 mm).
- 25–75 % des Verbinderfadens lagen **auf schon fertiger Naht**.
- Nahtstücke wurden frei umgedreht und umsortiert. Dabei wurden die Lagen
  überlagernder Stücke vertauscht (größjer: 218 von 504 Paaren). Bei Satin mit
  Unterlage im selben Stück lag danach die Unterlage **oben**.
- Normale Stiche über der Zeitgrenze blieben kritisch (Karpfen-png: 517 Stiche
  bis 11,9 mm).
- Verbinder stachen jeden 0,4-mm-Punkt einzeln: 4640 Stiche für 2,5 m.

## Das Verfahren

1. **Fadengraph ohne Verschmelzen.** Jeder Stichpunkt ist ein Knoten. Punkte
   verschiedener Stücke, die näher als „verbunden ab“ liegen, werden als
   kurze Berührung verbunden.
2. **Inseln verbinden** über den minimalen Spannbaum der nächsten
   Punktpaare. Das nächste Paar zweier Punktmengen ist immer eine
   Delaunay-Kante, also reicht die Triangulation als Kandidatenmenge.
   Zusätzlich gelten alle Querverbindungen ≤ 3 mm als mögliche Brücken:
   Liegen zwei Inseln auf langer Strecke nah beieinander, darf man überall
   hinüber.
3. **Lagen.** Stücke, die sich flächig **kreuzen** (≥ 25°, ≥ 1 mm), behalten
   ihre Reihenfolge aus der Datei. Das ist eine Präzedenz im
   Rundreiseproblem, beachtet von Greedy, 2-opt (Tabelle der längsten
   umkehrbaren Teilstücke) und Or-opt. Deckungsgleiches Übereinander
   (Doppel-/Dreifachnaht) schränkt nicht ein. Ein Stück, das sich selbst
   flächig kreuzt (Satin mit Unterlage, Kreuzschraffur in einem Zug), wird
   nie umgedreht und nie rotiert.
4. **Rundreise.** Vier Startlösungen: vorwärts gierig und in
   Dateireihenfolge, außerdem **rückwärts geplant**. Das ist dieselbe Aufgabe
   in umgekehrter Zeit, mit gespiegelter Präzedenz und gespiegelten
   Richtungen. Jede Startlösung wird mit 2-opt und Or-opt über Graphabstände
   verbessert. Geschlossene Schleifen zählen mit ihrem Abstand zur ganzen
   Schleife.
5. **Zeitbewusstes Verlegen.** Jeder Kandidat wird tatsächlich verlegt, und
   der mit den geringsten „sichtbaren Kosten“ gewinnt. Die Kosten pro mm:

   | Lage | Kosten pro mm |
   |---|---|
   | später überdeckt | 1 |
   | auf fertiger Naht | 4 |
   | Berührungs-Hüpfer | 3 |
   | blanker Stoff | 20 |

   Für jeden Übergang werden zwei Wege gerechnet:
   - **Fadengraph:** Dijkstra mit Gewichten, die sich beim Nähen ändern.
   - **Abdeckungsraster:** 0,2 mm, Lücken zwischen Füllreihen ≤ 0,6 mm
     gelten als bedeckt, `skimage.graph.MCP_Geometric` im Fenster um Start
     und Ziel.

   Der günstigere gewinnt. Ein Rasterweg darf aber kein Stück über blanken
   Stoff enthalten, das länger ist als 3 mm, als ohnehin nötig oder als die
   Brückengrenze.
6. **Stiche.** Verbinder werden vereinfacht: höchstens 0,15 mm neben dem
   Faden, beim Rasterweg 0,25 mm. Dann werden sie in gleich lange Stiche von
   höchstens min(2 mm, 0,95 × Maschinengrenze) zerlegt. Mit „lange Stiche
   teilen“ werden Originalstiche über der Grenze auf ihrer eigenen Linie
   geteilt, mit versetztem Teilungspunkt (goldener Schnitt, 25–75 %). So
   liegen die Einstiche benachbarter Reihen nicht auf einer Linie.
7. **Weite Brücken** (länger als „Brücke bis“, Vorgabe 10 mm) werden nicht
   genäht. Stattdessen: Vernähstich (1 mm vor und zurück), TRIM-Pause, Sprung,
   Vernähstich. Nach „Weiter“ den ersten Stich langsam von Hand kurbeln und
   den Faden später abschneiden.
8. **Vernähen**, wo der Router einen Fadenanfang oder ein Fadenende
   verschoben hat (auch an Farbwechseln).

Markierungen der eingefügten Stiche:

| Markierung | Bedeutung |
|---|---|
| `kind="connector"` | Verbinder oder Brücke, pink in der Vorschau |
| `"tie"` | Vernähstich |
| `"split"` | Teilungspunkt eines zu langen Originalstichs |

## Ergebnis (600 Stiche/min)

**Sichtbar** ist die Summe aus vier Anteilen des Verbinderfadens:
- obenauf auf fertiger Naht
- in der Lücke neben früher genähter Naht
- über blankem Stoff
- Sprungfäden

Gemessen wurde mit einem vom Verfahren unabhängigen Zeitraster (Faden 0,4 mm
breit).

| Datei | Sprünge danach | längste Bewegung | kritisch | Zusatzfaden | Verbinderstiche | sichtbar | Lagen vertauscht |
|---|---|---|---|---|---|---|---|
| Karpfen-png | 0 → 0 | 8,7 → 3,6 mm | 517 → 0 | 2,5 → 2,1 % | 935 → 342 | 408 → 243 mm | 5 → 0 |
| Rose | 0 → 0 | 4,0 → 3,5 mm | 7 → 0 | 1,6 → 0,1 % | 516 → 14 | 0 → 0 | 0 → 0 |
| akrpfen_größer | 6 → 0 | 82,6 → 3,5 mm | 20 → 0 | 40 → 25 % | 4640 → 1282 | 1407 → 762 mm | 14 → 1 |
| akrpfen_größer11 | 0 → 0 | 9,6 → 3,5 mm | 84 → 0 | 15 → 6 % | 2205 → 445 | 590 → 257 mm | 1 → 0 |
| akrpfen_größjer | 6 → 0 | 36,7 → 3,5 mm | 59 → 0 | 22 → 26 % | 4564 → 2115 | 1100 → 985 mm | 218 → 14 |
| bullit | 5 → 0 | 50,5 → 3,5 mm | 99 → 0 | 27 → 14 % | 4518 → 1907 | 1865 → 200 mm | 0 → 0 |
| car | 0 → 0 | 3,8 → 3,4 mm | 1 → 0 | 0 → 0 % | 0 → 0 | 0 → 0 | 0 → 0 |
| car_klein | 0 → 0 | 3,6 → 3,3 mm | 0 → 0 | 0,8 → 0,8 % | 186 → 112 | 26 → 21 mm | 0 → 0 |
| Katzen | 0 → 0 | 2,2 → 2,2 mm | 0 → 0 | 20 → 17 % | 2798 → 802 | 636 → 304 mm | 192 → 1 |
| Karpfen (image) | 3 → 0 | 41,6 → 2,2 mm | 2 → 0 | 23 → 21 % | 2894 → 986 | 664 → 386 mm | 68 → 8 |
| Landschaft | 2 → 0 | 36,4 → 3,3 mm | 2 → 0 | 19 → 11 % | 2913 → 828 | 685 → 206 mm | 26 → 0 |

In allen elf Dateien: kein Sprung, keine Bewegung über 3,75 mm, kein
Originalsegment verloren. Die restlichen „vertauschten Lagen“ in der Tabelle
sind deckungsgleiche Überlagerungen, deren Reihenfolge unsichtbar ist. Die
Messung zählt jede Überlagerung, das Verfahren schützt nur kreuzende. Rechenzeit
1–11 s mit Fortschrittsanzeige.

## Was die einzelnen Bausteine gebracht haben (Auszug)

| Schritt | Effekt |
|---|---|
| Brücken am MST statt Sprung am Tour-Ende | längste Bewegung 105 → 2 mm, Stoffweg 230 → 15 mm (größer) |
| Lagen-Präzedenz | vertauschte Lagen 218 → 13 (größjer); spart dort sogar Faden (32 % statt 50 %), weil die Dateireihenfolge gut ist |
| Rückwärts planen | bullit: Faden obenauf 2348 → 740 mm |
| Abdeckungsraster zusätzlich zum Fadengraph | bullit: obenauf 740 → 127 mm, Zusatzfaden 31 → 14 % |
| Verbinder vereinfachen (RDP) | Verbinderstiche ÷ 2–10 |

## Quellen der Ideen

- **Ink/Stitch** (`tatami_fill.py`: Reise nur unter noch nicht genähten
  Reihen, Hierholzer in Pop-Reihenfolge = rückwärts planen; `auto_run.py`:
  MST der nächsten Punktpaare, `k_edge_augmentation`).
- **Brother-Patent US8335584B2**: ein Verbinder wird genäht, wenn später
  genähte Stiche ihn überdecken.
- **Wilcom/Hatch/BERNINA**: Verbinder unter 2–3 mm fallen nicht auf,
  Vernähstiche 1–1,5 mm, Auto-Split mit versetzten Einstichen, Branching.
- **Slicer (Cura „combing“, PrusaSlicer)**: Leerfahrten nur innerhalb
  bedeckter Fläche.
- Theorie: Sequential Ordering Problem (TSP mit Präzedenz), Rural Postman,
  euklidischer MST über Delaunay.

## Offen / nächste Schritte

- **Vorfahren in der Pause:** Nach einer TRIM- oder Farbwechsel-Pause könnte
  der Host den Rahmen per `JOG` direkt zum nächsten Punkt fahren, statt die
  Bewegung beim nächsten Nadelstich auszuführen. Das braucht vorher eine
  serialisierte `machine.command()` und eine Nadel-oben-Prüfung. Muss an der
  echten Maschine erprobt werden.
- **PNG-Import sprungfrei von Anfang an** (Ink/Stitch-artige Füllung, Fermat-
  Spirale): Die Wegführung repariert das heute nachträglich.
- **Verbinder unter späteren Farben** (bei mehrfarbigen Mustern): Das braucht
  die Garnfarben und eine Deckkraft-Regel (dunkel unter hell scheint durch).
