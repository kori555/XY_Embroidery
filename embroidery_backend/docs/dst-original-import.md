# Entwurf: DST 1:1 uebernehmen ("Original-Import")

Stand: der bestehende Import passt jede Datei an den Rahmen an. Fuer
selbst konvertierte Bilder ist das richtig. Fuer eine **fertig
digitalisierte** Stickdatei ist es falsch.

## Warum das ueberhaupt ein Problem ist

Eine professionell digitalisierte DST enthaelt mehr als eine Umrisslinie.
Satinbreiten, Fuelldichten, Unterlagen und Vernaehstiche sind fuer **genau
eine Groesse** gerechnet. Skaliert man das Muster, skalieren die
Stichabstaende mit:

* Eine Satinnaht, die bei 100 % noch geschlossen deckt, bekommt bei 130 %
  Luecken - der Stoff blitzt durch.
* Eine Fuellung mit 0.45 mm Zeilenabstand wird bei 70 % zu 0.32 mm. Die
  Nadel perforiert dieselbe Stelle mehrfach, der Stoff wird hart und reisst.
* Unterlagen sitzen nicht mehr unter der Decknaht, sondern daneben.

Deshalb bieten kommerzielle Programme "resize" nur mit einer Neuberechnung
der Stichdichte an - und darunter nur in engen Grenzen. Was dieses Projekt
bisher macht (rein geometrisch skalieren) ist fuer digitalisierte Dateien
die schlechteste aller Varianten.

Der Original-Import loest das nicht durch bessere Skalierung, sondern indem
er gar nicht erst skaliert.

## Wo die aktuelle Kette vom Original abweicht

Gemessen an `bullit.dst` (13198 Eintraege, 67.00 x 170.00 mm):

| Stelle | Abweichung | vermeidbar? |
|---|---|---|
| `pattern._load_embroidery_file` | nur der END-Marker faellt weg; Koordinaten exakt (`/10.0`) | - |
| `transform.fit_pattern`: Zentrierung | zentriert auf die **Bounding-Box**, nicht auf den Nullpunkt der Datei | **ja** |
| `transform.fit_pattern`: Skalierung | die Oberflaeche sendet immer `width_cm`, also `scale != 1` | **ja** |
| `transform.fit_pattern`: Rahmengrenze | verkleinert zusaetzlich, wenn es nicht passt (`hoop_clamped`) | **ja** |
| Schrittwandlung | `round(mm * 80)` = Raster von 0.0125 mm | nein, die Maschine kennt nur Schritte |

`bullit.dst` ist bereits auf (0,0) zentriert - dort faellt Punkt 2 nicht auf.
Bei Dateien mit eigenem Nullpunkt verschiebt die Bounding-Box-Zentrierung das
Motiv aber sichtbar.

## Entscheidungen

1. **Massstab exakt 1.0.** Das Breitenfeld wird ignoriert, nicht
   ueberschrieben - beim Umschalten auf den normalen Import steht der alte
   Wert wieder da.
2. **Position aus der Datei, nicht aus der Bounding-Box.** `to_steps_absolute`
   statt Zentrierung: (0,0) der Datei wird zur vermessenen Rahmenmitte. Das
   ist die einzige Lesart, die "wie im Original" wirklich einhaelt.
3. **Keine Rahmenverkleinerung.** Passt es nicht, wird es nicht kleiner
   gerechnet, sondern gemeldet.
4. **Keine automatische Optimierung.** Reihenfolge, Spruenge, TRIMs und
   Farbwechsel bleiben exakt wie in der Datei. Die Optimierer bleiben
   erreichbar, aber nur auf ausdruecklichen Knopfdruck.
5. **Jede Bearbeitung hebt den Zustand auf.** Wer radiert, zeichnet oder
   optimiert, hat kein Original mehr. Das wird angezeigt statt verschwiegen.

## Was der Original-Import NICHT verspricht

Ehrlichkeitshalber, damit die Bezeichnung nicht mehr behauptet als sie haelt:

* **Schrittraster.** Die Maschine faehrt ganze Schritte. Bei 80 Schritten/mm
  liegt jeder Punkt auf einem 0.0125-mm-Raster. Groesster moeglicher Fehler
  je Achse: 0.00625 mm.
* **Kommandos.** `STOP` wird wie `COLOR_CHANGE` behandelt (beides erfordert
  hier einen Handgriff), `SEQUIN` und aehnliches faellt weg - diese Maschine
  kann es nicht ausfuehren.
* **Kein Fadenabschneider.** `TRIM` bleibt in der Stichliste erhalten und
  wird angezeigt, aber die Maschine kann nicht schneiden. Der Faden muss von
  Hand getrennt werden.

## Wenn es nicht in den Rahmen passt

`bullit.dst` ist 170 mm hoch, der gemessene Verfahrweg betraegt 110 mm. 1:1
passt das nicht.

Die Firmware klemmt Zielpunkte auf ihre Grenzen und meldet `W BOUNDS` -
mechanisch also ungefaehrlich, die Achse faehrt nicht in den Endschalter.
Aber alles ausserhalb wuerde auf den Rand gequetscht: das Werkstueck waere
ruiniert, ohne dass unterwegs etwas auffaellt.

Deshalb: **Start wird blockiert**, mit Angabe des Ueberstands in mm je
Achse und den drei sinnvollen Auswegen (groesserer Rahmen, normaler Import
mit Anpassung, oder in Teilstuecke zerlegen). Ein bewusstes Uebergehen
bleibt moeglich, ist aber eine ausdrueckliche Entscheidung.

## Nachweis

Der Import gilt als korrekt, wenn fuer jede Testdatei gilt:

1. Stichzahl und Kommandofolge stimmen mit pyembroidery ueberein (ohne END).
2. Jede Koordinate weicht um hoechstens ein halbes Schrittraster ab
   (< 0.00626 mm).
3. Die Bounding-Box hat exakt die Groesse aus der Datei.
4. Ein erneutes Schreiben als DST ergibt dieselben Relativbewegungen.

Punkt 4 ist der schaerfste Test: er prueft die ganze Kette, nicht nur den
Anfang.

## Umsetzung

| Datei | Aenderung |
|---|---|
| `transform.py` | `fit_pattern(..., original=False)`: erzwingt scale 1.0, keine Zentrierung, keine Rahmenverkleinerung; meldet den Ueberstand |
| `server.py` | `_original_mode` merken; `_fit_for_body` beachtet ihn; Start-Sperre bei Ueberstand; jede Bearbeitung hebt ihn auf |
| `static/index.html` | Haken beim Dateiimport, Kennzeichnung in der Vorschau, Warnung bei Ueberstand |
| `tests/` | die vier Nachweise oben gegen `bullit.dst` |

## Ergebnis der Umsetzung

Gemessen an `bullit.dst` (67.00 x 170.00 mm, 13197 Eintraege), Rahmen
10713 x 12433 Schritte, Zielbreite im Feld 8 cm:

| | Massstab | Groesse | groesste Abweichung je Koordinate |
|---|---|---|---|
| normaler Import | 1.1940 | 80.00 x 202.99 mm | **16.49 mm** |
| Original 1:1 | 1.0000 | 67.00 x 170.00 mm | **0.00000 mm** |

Die Null ist kein Rundungsglueck: DST speichert in 1/10 mm, und bei 80
Schritten/mm sind das **exakt 8 Schritte**. Solange `STEPS_PER_MM` ein
Vielfaches von 10 ist, laesst sich jede DST-Koordinate verlustfrei
darstellen - der im Entwurf eingeplante Rasterfehler von 0.00625 mm tritt
dann gar nicht auf. Bei einer krummen Kalibrierung (z.B. 76.3) greift die
Rastergrenze wieder; der Test prueft deshalb weiterhin gegen das halbe
Raster und nicht gegen Null.

Alle vier Nachweise bestehen, dazu drei Zusatzpruefungen:

* Stichzahl und Kommandofolge identisch zur Datei
* Koordinaten hoechstens ein halbes Schrittraster daneben
* Bounding-Box exakt wie in der Datei, Massstab exakt 1.0
* erneut als DST geschrieben: **identische Relativbewegungen**
* normaler Import skaliert nachweislich, der Original-Import nicht
* Ueberstand wird gemeldet statt weggerechnet (`hoop_clamped` bleibt False)
* jede Bearbeitung hebt den Zustand auf (`_push_history`)

Die Start-Sperre greift: bei kuenstlich verkleinertem Rahmen (2000 x 2000
Schritte) meldet sie *"ragt ueber den Verfahrweg hinaus (X 8.5 mm,
Y 60.0 mm)"* und nennt die drei Auswege.

## Nachtrag: der Fehler lag in der VORSCHAU, nicht im Import

Nach der Umsetzung sah eine dicht digitalisierte Datei in der Oberflaeche
weiterhin aus wie ein Liniengewirr, obwohl die Messung 0.00000 mm Abweichung
ergab. Beides stimmte: der Import war exakt, die **Darstellung** war es nicht.

`_preview_points()` hat jeden n-ten Stich genommen:

```python
stride = max(1, len(steps) // 4000)
return [...for x, y, cmd in steps[::stride]]
```

An `bullit.dst` gemessen:

| | |
|---|---|
| Eintraege | 13197 |
| in der Vorschau gezeigt | 4399 (**66.7 % weggelassen**) |
| laengste Naht, echt | 4.10 mm |
| laengste Naht, wie gezeichnet | **25.72 mm** |

Die Vorschau hat also Linien gezeichnet, die es im Muster nicht gibt. Bei
Umriss-Motiven faellt das kaum auf - man sieht weiterhin die Form. Bei einer
Satinsaeule, die alle 0.4 mm die Seite wechselt, bleibt vom Pendeln nichts
uebrig: aus einer geschlossenen Flaeche wird ein Gewirr aus Zufallsstrecken.
Genau das war zu sehen.

**Behoben:** bis 120.000 Punkte wird nichts mehr weggelassen (Canvas zeichnet
das als einen Pfad in wenigen Millisekunden; bullit.dst braucht 9 ms und
319 KB). Muss darueber hinaus reduziert werden, geschieht das nach ABSTAND
zur echten Linie statt nach Position in der Liste - es verschwinden nur
Punkte, die ohnehin auf der Verbindung ihrer Nachbarn liegen. Ueber Sprung-
und Kommandogrenzen hinweg wird nie vereinfacht.

**Ein Fehlversuch unterwegs, festgehalten:** zuerst stand dort
Douglas-Peucker. Der entartet ausgerechnet bei einer Satin-Zickzacklinie zu
quadratischer Laufzeit - jeder Punkt weicht weit von der Sehne ab, wird also
behalten, und die Rekursion zerfaellt in lauter Einzelschritte. Bei 200.000
Punkten lief das nicht mehr durch. Der jetzige Einzeldurchlauf ist linear und
liefert fuer den Zweck dasselbe.

Nachgemessen nach der Korrektur:

| Fall | Punkte | Zeit | Ergebnis |
|---|---|---|---|
| bullit.dst | 13197 -> 13197 | 9 ms | laengste Naht 4.10 mm = **identisch** |
| Satin, 40.000 Stiche | 40000 -> 40000 | 51 ms | alle 39999 Seitenwechsel erhalten |
| 200.000 Stiche | 200000 -> 200000 | 322 ms | Breite 3.00 mm unveraendert |

Dass in allen drei Faellen nichts wegfaellt, ist das erwartete Ergebnis: bei
einem Pendelmuster gibt es keinen einzigen Punkt, der ohne sichtbare
Aenderung entfernt werden koennte. Genau deshalb war das alte Verfahren dort
so zerstoererisch.
