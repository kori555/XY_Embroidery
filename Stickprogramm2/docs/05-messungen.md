# 05 · Messungen: vorher und nachher

**Vorher** = Version 2 (PEmbroider), **nachher** = Version 3 im endgültigen Stand.
Gemessen wurden die DST-Dateien, nicht die Anzeigen der Programme — mit denselben
Werkzeugen für beide Versionen.

## Messbedingungen

| | Vorher (Version 2) | Nachher (Version 3) |
|---|---|---|
| Lauf | 14 Kommandozeilenläufe der alten Version, je 3×; Ergebnisse aus der ersten Messreihe vor dem Umbau | Kopie des endgültigen Projektstands, gebaut mit `./build.sh test` (443 Tests, alle bestanden); dieselben 14 Fälle über die Kommandozeile mit **denselben Optionen**, je 3×; dazu `EvalMain --suite --twice --compare` (15 Fälle), 6 Zusatzfälle und 5 große Muster |
| Bilder | `samples/*.png`; `designer.png` und `freisteller.png` | dieselben; `dose-linien.png` und `drache.png` sind byteweise gleich mit `designer.png` und `freisteller.png` |
| Rechner | Apple M2, 8 Kerne, 16 GB, macOS 26; Last 5–75 durch andere Prozesse | derselbe; Last 2–3 |
| Java | JDK 21 (Temurin 21.0.12) | dasselbe |
| Werkzeuge | `tools/evaldst.py` (liest mit pyembroidery 1.5.1 wie das Backend; Grenze 3,75 mm) und `DstCheck` des neuen Programms (Sicht des Backends, Grenze auf 3,75 mm gestellt) — **auf beide Versionen gleich angewandt** | |

Wo sich Einstellungen unterscheiden: Die alte Voreinstellung war „mehrfarbig, 4 Farben,
parallel“, die neue „Farben automatisch, Stichart automatisch“. Mit denselben Optionen
aufgerufen, zerlegt und stickt Version 3 deshalb teils anders (Strichzeichnungen
einfarbig statt mit drei Grau-Ebenen; dünne Linien als Mittellinie oder Satin statt als
Füllung). Für die Strichzeichnungen stehen zusätzlich Läufe mit gleicher Stichart
(`--hatch parallel`) in der Tabelle. `--colors 3` beim Drachen ergibt in Version 3 nur
2 Farben (Hinweis des Programms: „Das Motiv hat nur 2 deutlich verschiedene Farben“);
automatisch erkennt es 3.

**Wiederholen:** siehe [Wie die Zahlen entstehen](#wie-die-zahlen-entstehen).

---

## Kurzfassung

Summe über die 14 Fälle, jeweils so, wie das Backend die Datei liest:

| | vorher | nachher |
|---|---:|---:|
| Bewegungen über 3,75 mm, **mit voller Geschwindigkeit** genäht | **723** | **0** |
| ungewollte Schneide-Pausen (≥ 3 Sprünge nach einem Stich) | **41** | **0** |
| von Hand zu kurbelnde Bewegungen nach Pausen | 370 | 11 |
| Stiche unter 0,3 mm (Zählung von `evaldst.py`) | 23 074 | 28 ¹ |
| Dateien mit Endbefehl (END) | 0 von 14 | 14 von 14 |
| Wandzeit je Lauf (Kommandozeile, JVM-Start inklusive) | 2,3–30,5 s | 1,1–1,9 s |

¹ Alle 28 sind genau 0,3 mm lang: `evaldst.py` rechnet in Millimetern, und eine Länge
wie −16,6 − (−16,9) kommt als 0,29999… heraus. Mit 0,295 mm als Schwelle (so zählt
auch die Prüfsuite) sind es nachher **0**, vorher 22 060.

In allen 15 Fällen der Prüfsuite, den 6 Zusatzfällen, den 5 großen Mustern und den 16
Kommandozeilenläufen: **kein Stich über 3,5 mm** (längster 3,4 mm), **kein Sprung ohne
Pause**, jede Pause im Backend ist eine geplante. Die unabhängige Gegenprobe mit
pyembroidery stimmt in allen 21 Fällen von Suite und Zusatzfällen mit den eigenen
Zählungen überein. Jeder Suite-Fall wurde zweimal geplant: identisch.

---

## Je Fall: was an der Maschine ankommt

Werte „vorher → **nachher**“. *Voll* = mit voller Geschwindigkeit genäht; *Kurbel* =
Sprünge nach einem Farbwechsel oder einer Schneide-Pause, die du von Hand fährst.
Einstiche und Minuten zählen jeden Nadelpunkt so, wie das Backend die Datei liest.

| Fall (Optionen) | Einstiche | Farbw. | ungewollte Pausen | geplante Schneide-Pausen | > 3,75 mm voll | längste volle Bewegung mm | Kurbel | Stiche < 0,3 mm | Minuten bei 600/min |
|---|---|---|---|---:|---|---|---|---|---|
| logo (`--width 80`) | 4565 → **4761** | 3 → **3** | 1 → **0** | 0 | 0 → **0** | 3,0 → **2,4** | 18 → **0** | 164 → **1** | 7,6 → **7,9** |
| silhouette (`--width 80`) | 12799 → **6810** | 3 → **0** | 1 → **0** | 0 | 50 → **0** | 9,7 → **2,7** | 9 → **0** | 2969 → **0** | 21,3 → **11,4** |
| strichzeichnung (`--width 80`) | 13909 → **9335** | 3 → **0** | 5 → **0** | 1 | 233 → **0** | 9,9 → **2,9** | 47 → **1** | 4250 → **6** | 23,2 → **15,6** |
| transparenz (`--width 80`) | 6155 → **5501** | 3 → **1** | 1 → **0** | 0 | 7 → **0** | 7,7 → **2,5** | 10 → **0** | 526 → **0** | 10,3 → **9,2** |
| verlauf (`--width 80`) | 6451 → **6240** | 3 → **3** | 0 → **0** | 0 | 0 → **0** | 3,0 → **2,4** | 22 → **6** | 344 → **0** | 10,8 → **10,4** |
| weiss-auf-dunkel (`--width 80`) | 6159 → **2851** | 3 → **0** | 5 → **0** | 1 | 52 → **0** | 9,7 → **3,1** | 19 → **2** | 1668 → **0** | 10,3 → **4,8** |
| strichzeichnung (`--hatch spine`) | 2015 → **1271** | 3 → **0** | 15 → **0** | 0 | 21 → **0** | 9,8 → **2,0** | 140 → **0** | 0 → **0** | 3,4 → **2,1** |
| strichzeichnung (`--hatch cross`) | 24927 → **12829** | 3 → **0** | 3 → **0** | 1 | 222 → **0** | 9,9 → **2,6** | 30 → **2** | 10835 → **2** | 41,5 → **21,4** |
| Dose 150 mm (`--mono`) | 5600 → **1333** | 0 → **0** | 2 → **0** | 0 | 27 → **0** | 9,5 → **2,0** | 8 → **0** | 557 → **4** | 9,3 → **2,2** |
| Dose 150 mm (`--mono --hatch spine`) | 872 → **1317** | 0 → **0** | 6 → **0** | 0 | 12 → **0** | 8,8 → **2,0** | 22 → **0** | 0 → **4** | 1,5 → **2,2** |
| Drache 120 mm (`--colors 3`) | 14275 → **15697** | 2 → **1** | 0 → **0** | 0 | 76 → **0** | 9,8 → **3,4** | 9 → **0** | 1503 → **7** | 23,8 → **26,2** |
| logo (`--hatch concentric`) | 7223 → **4333** | 3 → **3** | 2 → **0** | 0 | 8 → **0** | 8,7 → **3,1** | 15 → **0** | 75 → **3** | 12,0 → **7,2** |
| logo (`--hatch spiral`) | 6907 → **4935** | 3 → **3** | 0 → **0** | 0 | 7 → **0** | 6,5 → **3,1** | 11 → **0** | 71 → **0** | 11,5 → **8,2** |
| logo (`--hatch perlin`) | 7809 → **4924** | 3 → **3** | 0 → **0** | 0 | 8 → **0** | 5,0 → **2,6** | 10 → **0** | 112 → **1** | 13,0 → **8,2** |
| *strichzeichnung (`--hatch parallel`)* | – → **6492** | – → **0** | – → **0** | 0 | – → **0** | – → **2,7** | – → **0** | – → **1** | – → **10,8** |
| *Dose 150 mm (`--mono --hatch parallel`)* | – → **5804** | – → **0** | – → **0** | 0 | – → **0** | – → **3,2** | – → **0** | – → **3** | – → **9,7** |

Zum Lesen:

- **„Längste volle Bewegung“ 3,0 mm vorher bei logo und verlauf:** Dort lagen alle zu
  langen Bewegungen der alten Datei direkt nach Farbwechseln oder in Ketten, die das
  Backend zu Pausen macht — die Maschine hätte sie von Hand gefahren (18 bzw. 22 Kurbel-
  Bewegungen), dafür mit 1 bzw. 0 ungewollten Pausen.
- **Kurbel-Bewegungen nachher** sind die Fahrten nach geplanten Pausen: bei verlauf die
  Wege zur nächsten Farbe (6), bei strichzeichnung (auch mit Kreuz) und
  weiss-auf-dunkel die Fahrt nach der einen geplanten Schneide-Pause (1–2 Bewegungen).
- **Mehr Einstiche** bei der Dose mit Mittellinie (872 → 1317): Die alte Datei sprang
  zwischen den Linien (307 mm Sprungfaden, 238 mm davon auf blankem Stoff); die neue
  näht jede Verbindung, mit höchstens 2-mm-Stichen. Beim Drachen (+10 %) wird der helle
  Rand als Satin gestickt, und die Farben überlappen sich um 0,3 mm.
- **Stiche unter 0,3 mm** nachher: Die letzte Prüfung verschmilzt zu kurze Stiche oder
  verlängert sie (Wenden, Anschlüsse an Vernähstiche), indem sie einen Punkt um höchstens
  0,22 mm verschiebt ([02-sprungfrei.md](02-sprungfrei.md#8-letzte-prüfung-safety)). In
  keinem Messfall bleibt einer übrig; was `evaldst.py` noch zählt, sind Stiche von genau
  0,3 mm (siehe ¹ oben).
- **Strichzeichnung** (80 × 185 mm) passt nicht in den Rahmen R1 (190 × 130 mm) — das
  meldet die Prüfung in Version 3 als Problem (Rückgabe 3 bei `--check`); in Version 2
  war der Standardrahmen 100 × 100 mm, und es gab nur eine Warnung.

## Verbindungsfaden

Wie viel Faden liegt als Verbindung auf dem Stoff? **Achtung, unterschiedliche
Messverfahren:** Für die alte Version zählt `evaldst.py` nur Sprung-Datensätze ohne
Pause (gerader Faden). Gerade *genähte* Verbindungen, die Version 2 aus kurzen Sprüngen
machte, sind darin nicht enthalten — die alten Werte sind also eine Untergrenze. Für die
neue Version rechnet `Visibility` jede Verbindung aus der fertigen Stichfolge nach
(Zeitraster 0,1 mm): verdeckt, wenn später noch Naht darüber läuft; obenauf, wenn nur
früher genäht wurde; auf Stoff, wenn dort nie genäht wird.

| Fall | vorher: Sprungfaden ohne Pause | davon sichtbar / auf Stoff | nachher: verdeckt | obenauf | auf Stoff | längstes sichtbares Stück | Brücken |
|---|---:|---:|---:|---:|---:|---:|---:|
| logo | 46 mm | 14 / 0 mm | 235 mm | 0 mm | 0 mm | 0,4 mm | 0 |
| silhouette | 1183 mm | 747 / 130 mm | 375 mm | 1 mm | 5 mm | 2,3 mm | 1 |
| strichzeichnung | 3208 mm | 2562 / 1067 mm | 1212 mm | 9 mm | 36 mm | 9,7 mm | 14 |
| transparenz | 307 mm | 142 / 0 mm | 187 mm | 0 mm | 1 mm | 1,1 mm | 0 |
| verlauf | 0 mm | 0 / 0 mm | 438 mm | 1 mm | 4 mm | 0,9 mm | 0 |
| weiss-auf-dunkel | 1006 mm | 659 / 190 mm | 89 mm | 5 mm | 2 mm | 7,1 mm | 0 |
| strichzeichnung spine | 948 mm | 796 / 633 mm | 208 mm | 1 mm | 84 mm | 8,8 mm | 15 |
| strichzeichnung cross | 2853 mm | 2135 / 936 mm | 1794 mm | 9 mm | 42 mm | 7,3 mm | 15 |
| Dose (`--mono`) | 377 mm | 288 / 271 mm | 261 mm | 2 mm | 61 mm | 4,3 mm | 45 |
| Dose spine | 307 mm | 263 / 238 mm | 246 mm | 2 mm | 67 mm | 4,2 mm | 45 |
| Drache | 922 mm | 364 / 131 mm | 1698 mm | 58 mm | 3 mm | 3,6 mm | 10 |
| logo concentric | 112 mm | 2 / 0 mm | 28 mm | 0 mm | 0 mm | 0 mm | 0 |
| logo spiral | 44 mm | 1 / 0 mm | 28 mm | 0 mm | 0 mm | 0 mm | 0 |
| logo perlin | 326 mm | 79 / 47 mm | 230 mm | 0 mm | 0 mm | 0 mm | 0 |

Was sichtbar bleibt, sind vor allem **Brücken bei Strichzeichnungen**: kurze genähte
Stücke zwischen Buchstaben und Linien, die nicht zusammenhängen (Dose: 45 Brücken,
zusammen 63 mm sichtbar, längstes Stück 4,3 mm; siehe Bild in
[02-sprungfrei.md](02-sprungfrei.md#5-zwischen-den-inseln-einer-farbe)). Jedes sichtbare
Stück ist kürzer als die Pausengrenze von 10 mm; wo eines länger würde, setzt das
Programm eine Schneide-Pause (strichzeichnung, weiss-auf-dunkel: je eine). Beim Drachen
(`--colors 3`, also 2 Farben) liegen 58 mm Verbindung obenauf auf schon Gesticktem,
einzelne Stücke bis 3,6 mm; automatisch mit 3 Farben sind es 26 mm (Prüfsuite unten).

---

## Prüfsuite (nur Version 3)

`EvalMain --suite --twice --compare`: die sechs Beispielbilder bei 80 mm, Dose bei
150 mm und Drache bei 120 mm (alles automatisch), dazu das Logo mit jeder Stichart.
Zeiten mit warmer JVM im selben Prozess (der erste Fall enthält das Aufwärmen).

| Fall | B × H mm | Farben | Stiche | Faden m | Verbindungen verdeckt / obenauf / Stoff mm | Brücken | Schneide-Pausen | Farbw. | längster Stich mm | Deckung min. % | Prüfung | Analyse + Planung ms |
|---|---|---:|---:|---:|---|---:|---:|---:|---:|---:|---|---:|
| logo | 80,2 × 49,4 | 4 | 4760 | 10,78 | 235 / 0 / 0 | 0 | 0 | 3 | 2,4 | 99,9 | ok | 197 + 429 |
| silhouette | 80,2 × 123,3 | 1 | 6807 | 15,94 | 375 / 1 / 5 | 1 | 0 | 0 | 2,7 | 100,0 | ok | 121 + 139 |
| strichzeichnung | 80,2 × 184,8 | 1 | 9329 | 13,95 | 1212 / 9 / 36 | 14 | 1 | 0 | 2,9 | 100,0 | zu groß für R1 | 64 + 242 |
| transparenz | 80,2 × 80,2 | 2 | 5499 | 13,46 | 187 / 0 / 1 | 0 | 0 | 1 | 2,5 | 100,0 | ok | 47 + 70 |
| verlauf | 80,2 × 80,2 | 4 | 6233 | 16,94 | 438 / 1 / 4 | 0 | 0 | 3 | 2,4 | 99,5 | ok | 41 + 106 |
| weiss-auf-dunkel | 80,2 × 116,6 | 1 | 2848 | 6,01 | 89 / 5 / 3 | 0 | 1 | 0 | 3,1 | 100,0 | ok | 32 + 61 |
| Dose | 149,4 × 58,6 | 1 | 1332 | 2,03 | 261 / 2 / 61 | 45 | 0 | 0 | 2,0 | 100,0 | ok | 47 + 118 |
| Drache | 119,8 × 96,9 | 3 | 15486 | 29,39 | 1638 / 26 / 3 | 11 | 0 | 2 | 3,4 | 99,4 | ok | 85 + 443 |
| logo Tatami | 80,2 × 49,4 | 4 | 4760 | 10,78 | 235 / 0 / 0 | 0 | 0 | 3 | 2,4 | 99,9 | ok | 23 + 60 |
| logo Kreuz | 80,2 × 49,4 | 4 | 9402 | 21,57 | 501 / 0 / 0 | 0 | 0 | 3 | 3,1 | 100,0 | ok | 25 + 82 |
| logo Wellen | 80,4 × 49,6 | 4 | 9928 | 11,54 | 160 / 0 / 0 | 0 | 0 | 3 | 3,3 | 100,0 | ok | 25 + 83 |
| logo Fluss | 80,4 × 49,6 | 4 | 4923 | 11,12 | 230 / 0 / 0 | 0 | 0 | 3 | 2,6 | 100,0 | ok | 24 + 106 |
| logo Konzentrisch | 79,6 × 48,8 | 4 | 4332 | 9,97 | 28 / 0 / 0 | 0 | 0 | 3 | 3,1 | 99,9 | ok | 24 + 186 |
| logo Spirale | 79,6 × 48,8 | 4 | 4934 | 12,07 | 28 / 0 / 0 | 0 | 0 | 3 | 3,1 | 99,9 | ok | 24 + 141 |
| logo Tatami + Satinrand | 80,2 × 49,4 | 4 | 8413 | 16,71 | 242 / 4 / 0 | 0 | 0 | 3 | 2,4 | 100,0 | ok | 23 + 97 |

In allen 15 Fällen: 0 Stiche über der Grenze, 0 Sprünge ohne Pause, 0 Stiche unter
0,3 mm, 0 mm Überstand über die Farbflächen hinaus, zweimal geplant identisch, und
`evaldst.py` zählt dieselben Stiche, Farbwechsel, Schneide-Pausen, Größen und
Fadenlängen („gleich“). `evaldst.py` meldet bei strichzeichnung 1 und bei
weiss-auf-dunkel 2 „Sprünge über der Grenze“: Das sind die von Hand gekurbelten Fahrten
nach der geplanten Schneide-Pause — `evaldst.py` sieht den Schnittdreier in der
Rohdatei als gewöhnliche Sprünge.

**Zusatzfälle** (gleiche Bedingungen, ebenfalls alle „gleich“ in der Gegenprobe):

| Fall | Stiche | Verbindungen verdeckt / obenauf / Stoff mm | Brücken | Schneide-Pausen | längster Stich | Deckung min. % |
|---|---:|---|---:|---:|---:|---:|
| strichzeichnung Tatami | 6486 | 976 / 7 / 53 | 15 | 0 | 2,7 | 99,9 |
| strichzeichnung Mittellinie | 1265 | 208 / 1 / 84 | 15 | 0 | 2,0 | 99,1 |
| strichzeichnung Kreuz | 12822 | 1794 / 9 / 42 | 15 | 1 | 2,6 | 100,0 |
| Dose Tatami, 150 mm | 5803 | 862 / 6 / 35 | 41 | 0 | 3,2 | 99,9 |
| logo Zickzack | 6200 | 155 / 2 / 0 | 0 | 0 | 3,0 | 100,0 |
| logo Satin | 12238 | 178 / 1 / 1 | 0 | 0 | 3,4 | 99,9 |

Satin auf den breiten Logo-Flächen (breiter als „Satin bis“) ist ein Grenzfall: Es
deckt (99,9 %), braucht aber mit 12 238 Stichen mehr als doppelt so viele wie Tatami
(4760). Satin ist für Streifen bis etwa 5 mm gedacht.

**Große Muster** (je ein Aufruf von `EvalMain` mit `--warmup`, also warmer JVM):

| Fall | B × H mm | Stiche | Faden m | Verbindungen verdeckt / obenauf / Stoff mm | Brücken | Schneide-Pausen | längster Stich mm | Rahmen R1 | Analyse + Planung ms |
|---|---|---:|---:|---|---:|---:|---:|---|---:|
| Drache automatisch, 250 mm | 250,2 × 203,8 | 59 322 | 127,05 | 4221 / 112 / 14 | 13 | 0 | 3,4 | zu groß | 261 + 1531 |
| Drache Tatami, 300 mm | 300,2 × 244,6 | 57 368 | 114,41 | 6494 / 108 / 105 | 15 | 4 | 3,4 | zu groß | 259 + 2096 |
| Logo automatisch, 180 mm | 180,2 × 111,0 | 19 866 | 51,87 | 514 / 0 / 0 | 0 | 0 | 3,3 | passt | 132 + 330 |
| Dose automatisch, 250 mm | 249,2 × 97,9 | 2005 | 3,30 | 335 / 2 / 108 | 43 | 0 | 2,0 | zu groß | 137 + 256 |
| Drache Satin, 120 mm | 120,2 × 98,0 | 28 060 | 51,14 | 2092 / 44 / 2 | 11 | 0 | 3,4 | passt | 107 + 506 |

Auch hier 0 Stiche über der Grenze und 0 Sprünge ohne Pause. Beim Drachen mit Tatami
auf 300 mm werden vier Verbindungen länger als 10 mm sichtbar; dort setzt das Programm
Schneide-Pausen.

## Zeiten

| Fall | vorher: kürzeste Wandzeit | nachher: 3 Läufe | nachher kürzeste |
|---|---:|---|---:|
| logo | 2,79 s | 1,19 / 1,24 / 1,22 s | 1,19 s |
| silhouette | 4,73 s | 1,24 / 1,26 / 1,25 s | 1,24 s |
| strichzeichnung | 5,97 s | 1,45 / 1,47 / 1,45 s | 1,45 s |
| transparenz | 2,52 s | 1,26 / 1,25 / 1,26 s | 1,25 s |
| verlauf | 2,34 s | 1,31 / 1,29 / 1,36 s | 1,29 s |
| weiss-auf-dunkel | 3,42 s | 1,11 / 1,17 / 1,17 s | 1,11 s |
| strichzeichnung spine | 19,91 s | 1,38 / 1,36 / 1,39 s | 1,36 s |
| strichzeichnung cross | 30,54 s | 1,44 / 1,45 / 1,46 s | 1,44 s |
| Dose (`--mono`) | 5,26 s | 1,32 / 1,33 / 1,31 s | 1,31 s |
| Dose spine | 6,20 s | 1,34 / 1,34 / 1,33 s | 1,33 s |
| Drache | 5,02 s | 1,86 / 1,85 / 1,91 s | 1,85 s |
| logo concentric | 3,09 s | 1,31 / 1,34 / 1,34 s | 1,31 s |
| logo spiral | 3,92 s | 1,37 / 1,39 / 1,36 s | 1,36 s |
| logo perlin | 2,65 s | 1,28 / 1,27 / 1,27 s | 1,27 s |

Kommandozeile, jeweils mit JVM-Start (allein gemessen unter 0,05 s), Bild laden,
rechnen, DST schreiben und prüfen. Vorher lief die Messung bei Last 5–75 (Streuung bis
2×, die kürzeste Zeit ist der beste Schätzwert); nachher bei Last 2–3. In der
Oberfläche ist die JVM schon warm: Analyse 23–121 ms, Planung 60–443 ms je Fall
(Prüfsuite oben, ohne den ersten Fall mit dem Aufwärmen); große Muster bis etwa 2 s
(Drache Tatami, 300 mm). Eine Stichart-Änderung plant nur neu; die Analyse ist
zwischengespeichert.

Bauen: `./build.sh` rund 2 s. Tests: `./build.sh test` rund 45 s (davon 40 s für die
Tests); im Messlauf 443 Tests, alle bestanden, ohne Warnungen von `javac -Xlint`.

---

## Was nicht gemessen ist

- **Keine Probestickerei.** Alle Zahlen stammen aus den Dateien. Wie die Stiche auf
  Stoff aussehen (Zug, Deckung bei echtem Garn) und welche Y-Richtung richtig ist
  ([02-sprungfrei.md](02-sprungfrei.md#oben-und-unten-y-richtung--bitte-einmal-testen)),
  sagt erst die Maschine.
- **Schönheit** misst keine Zahl. Die Bilder in [03-sticharten.md](03-sticharten.md)
  und die Vorschau zeigen, wie es aussehen soll.
- Die alte Version war nicht deterministisch (Sprungzahl ±5–40 % zwischen zwei
  Läufen); ihre Werte stammen aus einem Lauf je Fall.

## Wie die Zahlen entstehen

```bash
./build.sh test
# Prüfsuite mit Gegenprobe (tools/evaldst.py, Python mit pyembroidery)
java -cp build/classes:build/test-classes stick.eval.EvalMain --out build/eval \
     --samples samples --suite --twice \
     --compare --python ../embroidery_backend/.venv/bin/python
# Zusatzfälle: --width/--fill gelten für die danach genannten Bilder
java -cp build/classes:build/test-classes stick.eval.EvalMain --out build/eval-extra \
     --samples samples --compare --python ../embroidery_backend/.venv/bin/python \
     --width 80 --fill tatami samples/strichzeichnung.png \
     --fill centerline samples/strichzeichnung.png --fill cross samples/strichzeichnung.png \
     --width 150 --fill tatami samples/dose-linien.png \
     --width 80 --fill zigzag samples/logo.png --fill satin samples/logo.png
# ein Fall über die Kommandozeile, wie in der Tabelle
./run.sh --cli samples/strichzeichnung.png s.dst --width 80 --hatch spine --check --json s.json
# alte und neue Dateien mit demselben Werkzeug
python tools/evaldst.py alt/*.dst neu/*.dst --extra --islands --visible --crit 3.75
```

Die Spalten „> 3,75 mm voll“, „Kurbel“, „ungewollte Pausen“ und „Einstiche“ kommen aus
`DstCheck.analyze` mit `Machine.safety = 1,0` (Grenze 37 Einheiten = 3,7 mm, also genau
„über 3,75 mm“ auf dem 0,1-mm-Raster), angewandt auf alte und neue Dateien; „Stiche
< 0,3 mm“ und der Sprungfaden aus `evaldst.py` (Schwelle 0,3 mm wie bei der ersten
Messreihe).
