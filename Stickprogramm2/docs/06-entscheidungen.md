# 06 · Entscheidungen

Warum das Programm so gebaut ist — und was gemessen und verworfen wurde. Wo eine
Erkenntnis aus Version 2 weiter gilt, steht das dabei.

---

## E1 · In Java geblieben

**Alternative:** Python, wie das Näh-Backend (pyembroidery, numpy, scikit-image wären
dort schon da).

**Entschieden:** Java 21, nur das JDK.

- Auf dem Rechner ist ein JDK vorhanden, unter macOS und Windows. Ein JAR, zwei
  Startskripte, nichts zu installieren. Eine Python-Umgebung mit Bildverarbeitungs-
  paketen wäre für einen Nutzer ohne Entwicklerwerkzeuge die größere Hürde.
- Was an Bildverarbeitung gebraucht wird (Distanztransformation, Skelett, Isolinien,
  Beschriftung, Dijkstra), ist überschaubar und in Java schnell genug: exakte
  Distanztransformation auf 2400 × 2400 Pixeln 12 ms (in Streifen parallel auf 8
  Kernen), die ganze Bildanalyse des Drachen bei 250 mm etwa 260 ms.
- Programm und Backend bleiben getrennt; die Schnittstelle ist die DST-Datei.

## E2 · PEmbroider entfernt

Version 2 ließ PEmbroider füllen, optimieren und schreiben. Gemessen (siehe
[05-messungen.md](05-messungen.md)) war das für diese Maschine nicht zu retten:

- **Der Schreiber erzeugt Sprünge.** Jeder Linienzug beginnt mit einem Sprung; jede
  Bewegung ab 10 mm wird in 5–10 mm lange Sprünge zerlegt — immer über der Grenze von
  3,75 mm. Ab 20 mm entstehen drei Datensätze, die das Backend als Schneide-Pause liest.
- **Reihen kommen als lose Stücke.** Jede Füllreihe war ein eigener Linienzug, erst
  danach über Endpunktabstände zusammengeklebt. Ergebnis weit über dem Nötigen: 60
  Linienzüge für eine Silhouette aus 2 Flächen.
- **Nicht wiederholbar.** Zufällige Optimierungsversuche ohne festen Startwert: Die Zahl
  der Sprünge schwankte zwischen zwei Läufen um 5–40 %.
- **Langsam und nicht abbrechbar.** `optimize()` kostete 2,2–4,2 s je Lauf (Kreuz: 13 s)
  und ließ sich nicht unterbrechen.
- **Lizenz:** GPLv3 plus Anti-Capitalist Software License, vererbt auf das ganze
  Programm.

Übernommen wurden die **Muster**, die gefallen haben (parallel, Kreuz, konzentrisch,
Spirale, Perlin, Mittellinie) — neu gebaut, sodass jede Fläche ein Faden wird.

## E3 · Eigener DST-Schreiber

Nur wer jeden Datensatz selbst setzt, kann garantieren, was die Maschine tut:

- Ein zu langer Stich bricht das Schreiben ab, statt still zu Sprüngen zu werden.
- Die Anfahrt vom Ursprung landet genau auf dem ersten Punkt (pyembroidery endete mit
  einem bis zu 12,1 mm langen Stich).
- Der Schnittdreier steht nur direkt nach einem Stich, wo pyembroidery ihn als Schnitt
  ohne Einstich liest; überall sonst würde er als Wackelstiche genäht.
- END genau einmal, nichts dahinter.

Nachgeprüft mit pyembroidery 1.5.1: Die Stichdaten sind bei gleichen Datensätzen
byteweise gleich, EXP und JEF ganz, PES bis auf zwei begründete Abweichungen (Schnitt-
Markierung, Palettenreihenfolge). JEF hat keinen Schnittbefehl; pyembroidery liest eine
Sprungkette über 3 mm nach einem Stich als Schnitt. Folgt auf einen Schnitt nur ein
kurzer Stich oder gar keine Fahrt (kleine „max. Brücke“), setzt `JefWriter` dort einen
Umweg aus zwei Sprüngen (3,1 mm hin und zurück) — pyembroidery setzt dann den Schnitt und
verwirft die Sprünge; ohne ihn gingen solche Schnitte beim Einlesen verloren. `DstReader` bildet die Schnitt-Erkennung von
pyembroidery nach und stimmt auf allen Testdateien mit ihr überein — deshalb kann das
Programm jede Datei ohne Python selbst prüfen.

## E4 · Oberfläche im Browser statt Swing

Die alte Swing-Oberfläche: eine 1500 Pixel lange Spalte mit 44 Reglern, keine
Live-Vorschau, keine Einstellungen je Farbe, kein Ablauf, eine abgeschnittene
Werkzeugleiste, ein Abbrechen-Knopf ohne Wirkung und Fachbegriffe wie „Otsu“ und
„2-Opt“.

**Entschieden:** statische Seite im Programmpaket, ausgeliefert vom HTTP-Server, der im
JDK steckt — also weiterhin ohne Bibliothek. Der Standardbrowser öffnet sie, bei
Brave, Chrome, Edge oder Vivaldi als App-Fenster ohne Adressleiste.

- Leinwand mit Zwischenspeicher je Zoomstufe: 213 020 Stiche verschieben, zoomen und
  abspielen mit 16,5–16,7 ms je Bild (gemessen in Chrome ohne Bildschirm).
- Jede Änderung rechnet nach 300 ms neu; überholte Rechnungen werden wirklich
  abgebrochen.
- Preis: ein lokaler Server. Er ist nur an 127.0.0.1 gebunden, prüft `Host` und
  `Origin` und verlangt für jede Änderung eine eigene Kopfzeile, die fremde Webseiten
  nicht senden können ([04-architektur.md](04-architektur.md)).
- Getestet ist nur Chrome (Brave beruht auf derselben Technik).
- Neben dem Python-Backend: zwei getrennte Prozesse, verbunden nur über die DST-Datei.
  Gemessen, während das Stickprogramm den Drachen bei 250 mm plante (Rechner zugleich
  durch andere Prozesse ausgelastet, Last 26–31 auf 8 Kernen): Das Backend antwortete
  im Median weiter nach 3–7 ms (p95 45 ms statt 9–12 ms im Leerlauf). Der Puffer der
  Maschine hält 16 Stiche, bei 600/min 1,6 s — solche Verzögerungen spürt sie nicht.

## E5 · Wegkosten statt Sprungstrafe

Version 2 hat versucht, Sprünge in der Wegoptimierung zu bestrafen: 50 oder 150 mm
Aufschlag je langem Sprung — **messbar wirkungslos** (Strichzeichnung 37 → 35 Sprünge,
Logo 12 → 10–11, im Rauschen). Das gilt weiter: Wenn die Stücke schon fest liegen, hilft
keine Strafe beim Ordnen.

Version 3 ordnet nicht nachträglich, sondern **baut** den Faden so, dass Verbindungen
gar nicht erst sichtbar werden: Kostenraster mit festen Faktoren
([02-sprungfrei.md](02-sprungfrei.md)): unter eigener offener Füllung 1, unter späterer
Farbe 1,5, auf eigener Linie 4, auf eigener fertiger Naht 6, auf fremder 12, auf Stoff
20. Die Reihenfolge der Faktoren ist das Entscheidende; die Werte sind von Hand an den
Prüfbildern eingestellt, nicht optimiert.

Die Grenze für genähte Brücken (10 mm sichtbar am Stück) ist dieselbe wie in der
Wegführung des Backends.

Auch der „Underpath“ von Version 2 (Wege über schon genähten Faden) ist ersetzt: Er
fand nur für etwa ein Drittel der Sprünge einen vollständigen Weg, weil das Ziel per
Definition noch nicht genäht ist. Jetzt laufen Wege bevorzugt **unter** noch offene
Flächen; obenauf nur, wenn es nicht anders geht.

## E6 · Graphen aus der Geometrie, nicht aus verschmolzenen Endpunkten

**Was aus Version 2 weiter gilt:** Jedes Verfahren, das Endpunkte innerhalb einer
Toleranz verschmilzt, braucht Stücke, die deutlich länger sind als diese Toleranz.
Transitives Verschmelzen unterscheidet nicht zwischen „quer benachbart“ und „längs
benachbart“ — zu klein, und keine Kreuzung wird gefunden; zu groß, und die Naht fällt
der Länge nach in sich zusammen. Gemessen damals: Euler-Zerlegung der PEmbroider-Ausgabe
im Mittellinienmodus 0,71 m → 2,58 m Faden, weil PEmbroider dort nur Einzelpunkte
lieferte.

**Was daraus folgt:** Der Euler-Ansatz war nicht falsch, die Eingabe war es. Version 3
baut ihre Graphen direkt aus der Geometrie:

- Tatami: Knoten sind die exakten Reihenenden, ihre Lage auf dem Umriss ist eine
  Bogenlänge — nichts wird verschmolzen. Damit funktioniert der Euler-Weg nach Ink/Stitch.
- Mittellinie: Das Netz kommt aus dem Pixelskelett. Zusammengelegt werden nur
  Verzweigungen, die ein Steg von höchstens einer Strichbreite verbindet, und flache
  Kreuzungen — gezielt, nicht transitiv.

## E7 · Briefträgerweg statt Spannbaum für Linien

**Was aus Version 2 weiter gilt:** Eine Strichzeichnung per Tiefensuche über einen
Spannbaum abzulaufen, verdoppelt den Faden (gemessen +108 %), weil jede Baumkante zweimal
gegangen wird.

Version 3 nimmt für Linien den offenen Briefträgerweg: Nur so viele Strecken werden
doppelt genäht, wie die Zahl der Verzweigungen erzwingt, und der zweite Durchgang sticht
in dieselben Löcher. Gemessen: Dose +4,9 %, Strichzeichnung +15,8 % Faden. Der
Spannbaum ist geblieben, wo er hingehört: zwischen getrennten Inseln (Brücken).

## E8 · Farben: Hintergrund zuerst, Kantenglättung auflösen

- **Beibehalten:** k-Means im Lab-Farbraum über ein Histogramm (32 768 Fächer), mit
  festen Startwerten. In RGB fielen dunkle Töne zusammen; Lab trennt, wie ein Mensch
  trennt. Jetzt mit k-Means++-Start und vier Durchläufen, der beste gewinnt.
- **Entfallen:** „Ein Cluster mehr, wenn der Hintergrund entfernt wird“. Der Hintergrund
  wird jetzt vorher am Originalbild bestimmt und aus der Zerlegung herausgenommen; die
  Cluster sehen nur noch Motivpixel.
- **Neu, weil gemessen:** Die alte Voreinstellung (4 Farben) machte aus Strichzeichnungen
  drei zusätzliche Grau-Ebenen aus Kantenglättung — bei der Strichzeichnung 18 % der
  Pixel, 928 unvermeidbare Sprünge und 3 Farbwechsel. Jetzt erkennt „Automatisch“
  zweifarbige Vorlagen, und Übergangsfarben zwischen zwei Farben werden der näheren
  zugeschlagen.
- **Hintergrund je Pixel statt Flutfüllung vom Rand:** Mit Flutfüllung stickte
  erzwungenes „Mehrfarbig“ bei Strichzeichnungen das Papier zwischen den Linien als
  weiße Fläche (19 771 mm² bei 240 mm). Der Preis: Weiße Details in einem Logo auf
  weißem Papier werden nicht gestickt.
- **Beschriftung skalieren, nicht Farben:** Die Zerlegung läuft in Originalauflösung;
  erst die Beschriftung wird aufs Arbeitsraster gebracht. Farben zu vergrößern hätte die
  Kantenglättung mit vergrößert.

## E9 · Wiederholbar statt zeitbegrenzt

Version 2 lieferte bei jedem Lauf eine andere Datei (Zufall ohne Startwert,
Wegoptimierung mit Zeitbudget); jeder Vergleich brauchte mehrere Läufe. Version 3 hat
nur Iterationsgrenzen und feste Startwerte. `EvalMain --twice` prüft das.

## E10 · Kein Maven, kein Gradle (gilt weiter)

Jetzt gibt es gar keine Bibliothek mehr; `build.sh` ruft `javac` und `jar` auf und
braucht rund 2 Sekunden. Nebenbefund, weiter gültig: Unter Windows liegt `jar.exe` nicht
im Oracle-`javapath`-Verzeichnis neben `java.exe`; `build.ps1` sucht das JDK deshalb über
`java -XshowSettings:properties`.

## E11 · Kommandozeile als gleichwertiger Modus (gilt weiter)

Oberfläche und Kommandozeile rechnen mit derselben Pipeline. Alle Zahlen dieser Doku sind
ohne Bildschirm gemessen, und Stapelläufe gehen ohne Zusatzaufwand.

## E12 · Standard-DST, Spiegeln erst nach der Probe

Die Datei folgt dem DST-Standard (+y oben). Das Backend zeigt und stickt DST-Dateien
verglichen mit seinem eigenen PNG-Import gespiegelt ([02-sprungfrei.md](02-sprungfrei.md)).
Welche Richtung auf dem Stoff stimmt, sagt nur eine Probestickerei; bis dahin bietet das
Programm keinen Spiegel-Schalter an, damit nicht aus Versehen doppelt gespiegelt wird.

---

## Bewusst nicht gebaut (oder noch offen)

- **Mehrfach-Einspannen:** Ein Muster, das größer als der Rahmen ist, wird gemeldet,
  aber nicht in rahmengroße Teile zerlegt.
- **Garnkataloge:** Geschrieben wird die Farbe aus dem Bild (bzw. die gewählte); PES und
  JEF nehmen die nächste Farbe der Hersteller-Palette.
- **Sackgassen in Linien** werden doppelt genäht (10–16 % mehr Faden bei vielen
  Sackgassen); eine Option „stattdessen vernähen und schneiden“ gibt es nicht.
- **Paarung ungerader Knoten** ist bis 16 Knoten exakt, darüber gierig mit Verbesserung
  (gemessen höchstens 2,8 % über dem Optimum bei 18 Knoten).
- **Rückgängig** gibt es in der Oberfläche nicht.
