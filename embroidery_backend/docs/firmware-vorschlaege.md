# Firmware: Vorschläge aus der Fehlerprüfung (NICHT eingebaut)

Die Prüfung vom 24.09.2026 hat die Firmware nur gelesen und gegen einen
Emulator (`tests/fakefw.py`) getestet. Die folgenden Änderungen sind
**weder kompiliert noch an der Maschine erprobt**. Sie sind deshalb nicht in
`embroidery_firmware.ino` eingebaut, sondern hier dokumentiert. Die
Host-Seite (`feeder.py`, `machine.py`) fängt die Folgen inzwischen selbst ab.

## 1. Nach einem Endsensor-Fehler (`ERR MOVE_LIMIT`)

Datei: `firmware-vorschlag.patch`

Heute schaltet die Firmware die Motoren ab, **behält aber den Ringpuffer** und
meldet trotzdem `S`. JOG/CENTER antworten nach einem Auslösen weiter mit `OK`.

Vorschlag:
- den Puffer leeren und ein Flag `faulted` setzen;
- bis zum nächsten HOME `ERR FAULTED` auf JOG/CENTER antworten und keine
  MOVE mehr puffern;
- nach einer abgebrochenen Fahrt kein `S` melden.

Host-seitig bereits erledigt: Der Feeder sendet nach einem Fehler STOP, und
`machine.py` lehnt JOG/CENTER bis zum HOME ab.

## 2. `W FAST` nur für Fahrten zwischen zwei Nadelstichen

Heute bewertet `doMove` auch JOG/CENTER mit der zuletzt gemessenen
Nadelperiode. Das erzeugt Fehlwarnungen, sobald der Rahmen von Hand weiter
als etwa 3,75 mm fährt. Der Patch führt dafür den Parameter `synced` ein.
Host-seitig bereits erledigt: Der Feeder verwirft beim Start alte Meldungen.

## 3. Serielle Daten während einer Fahrt weiterlesen

Während `doMove()` liest die Firmware nichts, und der Empfangspuffer des Uno
fasst 64 Byte. Ein Schwall von MOVE-Zeilen, etwa nach „Weiter" mit laufender
Nadel, konnte im Emulator überlaufen: Ziele gingen verloren oder wurden
verstümmelt. Host-seitig schickt der Feeder deshalb höchstens 3 Zeilen je
Nadeltakt.

Dauerhafte Lösung in der Firmware: In der `while (steppers.run())`-Schleife
Bytes aus `Serial` in `cmdBuf` übernehmen (ohne `handleCommand` aufzurufen)
und die fertigen Zeilen nach der Fahrt verarbeiten.

## 4. `needlePeriodMs` atomar lesen

`needlePeriodMs` (volatile, 32 Bit) wird in `loop()`, `doMove()` und `STATUS`
ohne `noInterrupts()`/`ATOMIC_BLOCK` gelesen. Auf dem 8-Bit-AVR kann ein
halb aktualisierter Wert entstehen, also eine falsche W-FAST-Warnung oder
falsche Geschwindigkeitsanzeige. Abhilfe: den Wert unter `ATOMIC_BLOCK` in
eine lokale Variable kopieren.

## Nachtrag: Fehlerprüfung vom 04.10.2026 (ebenfalls UNGETESTET)

Die folgenden Punkte wurden mit einem Simulator gefunden, der die unveränderte
`.ino` gegen AccelStepper/MultiStepper übersetzt. Auch diese Änderungen sind
**weder hier kompiliert noch an der Maschine erprobt**. Wo es geht, fängt der
Host die Folgen inzwischen selbst ab (jeweils angegeben) – die Firmware-
Änderung wäre dann eine zweite Absicherung.

### 5. Abgebrochenes HOME lässt den Zähler auf dem Wert der Ausreißerfahrt

**Problem.** `runUntilTriggered()` hält bei Zeitüberschreitung an, der Zähler
steht dann z. B. auf −29763. `reportHomingError()` schaltet nur die Motoren ab.
Ein späteres `JOG 0 80` (1 mm in Y!) bildet daraus ein **absolutes** Ziel
`currentPosition()+d`, `doMove()` klemmt es auf ±limit – X fährt mit voller
Geschwindigkeit quer über den Rahmen (Simulator: 182–283 mm, ohne Rampe, nicht
unterbrechbar). Auch `CENTER` fährt dorthin.

**Host-seitig erledigt:** `machine.home()` setzt nach jedem gescheiterten HOME
`faulted`; JOG/CENTER werden bis zum nächsten erfolgreichen HOME abgelehnt.
Der Server verwirft die alte Referenz schon vor dem HOME (`_limits = None`).

**Vorschlag (Firmware):**
```cpp
void reportHomingError(const __FlashStringHelper *where) {
  disableMotors();
  stepperX.setCurrentPosition(0);   // Zaehler ist ohnehin wertlos - lokale
  stepperY.setCurrentPosition(0);   // Jogs bleiben so lokal, CENTER = Stillstand
  bufHead = bufTail = 0;
  Serial.print(F("ERR HOMING "));
  Serial.println(where);
}
```
`setCurrentPosition()` löscht auch Ziel und Geschwindigkeit von `stop()`.
Risiko: gering; falls je das `faulted`-Flag aus Punkt 1 eingebaut wird, erst
nach `HOMED` zurücksetzen, nicht vor `homeAll()`.

### 6. JOG/CENTER mit abgeschalteten Treibern zählen blind mit

**Problem.** `STOP` und `DISABLE` schalten die Treiber ab, `JOG`/`CENTER`
schalten sie nicht wieder ein, `currentPosition()` zählt trotzdem weiter. Kam
nach einem Stop noch ein JOG-Stück (Anfahren, Trockenlauf, Ecken), stand der
Rahmen, während der Zähler weiterlief (bis 70 mm Versatz, unbemerkt bis zum
nächsten HOME). Dasselbe gilt für gepufferte MOVEs nach `DISABLE` mitten im
Auftrag.

**Host-seitig erledigt:** Stop/„Motoren aus" brechen Rahmenfahrten so ab, dass
nach STOP/DISABLE kein JOG/ENABLE mehr gesendet wird; „Motoren aus" ist
während des Stickens gesperrt.

**Vorschlag (Firmware):** Treiberzustand mitführen und blinde Fahrten ablehnen.
```cpp
bool motorsOn = false;
inline void enableMotors()  { digitalWrite(PIN_ENABLE, LOW);  motorsOn = true; }
inline void disableMotors() { digitalWrite(PIN_ENABLE, HIGH); motorsOn = false; }
// in handleCommand, JOG und CENTER:
if (!motorsOn) { Serial.println(F("ERR DISABLED")); return; }
// DISABLE:
bufHead = bufTail = 0; disableMotors(); Serial.println(F("OK DISABLE"));
```
Risiko: Der Host muss `ERR DISABLED` verstehen – `machine.command()` meldet
jede `ERR`-Zeile bereits als Fehler, der Ablauf bricht dann sauber ab. Vor dem
Einbau prüfen, dass jeder Host-Weg vor JOG/CENTER `ENABLE` sendet (heute der
Fall: `_goto_machine`, `/api/jog`, `/api/center`).

### 7. HOME leert den Ringpuffer nicht

**Problem.** Liegen nach einem Fehler noch Punkte im Ringpuffer, fahren sie nach
einem erneuten HOME bei jedem Handraddreh los (`loop()` holt sie ab).

**Host-seitig erledigt:** Der Feeder sendet bei jedem Fehler STOP, der Server
sendet vor jedem HOME ein STOP.

**Vorschlag (Firmware):** am Anfang des HOME-Zweigs in `handleCommand()`
`bufHead = bufTail = 0;`. Risiko: keines erkennbar.

### 8. Nach einer überlangen Fahrt startet der nächste Stich sofort

**Problem.** `needleISR()` setzt nur ein Flag. Dauert eine Fahrt länger als eine
ganze Nadelperiode (> 7,5 mm bei 600/min, also schon eine gemeldete
Überlänge), ist das Flag beim Ende bereits wieder gesetzt, und der nächste
Punkt fährt sofort – mit der Nadel im Stoff (Simulator: 61 ms nach dem
Auslösen). Kleiner Zusatzschaden, weil die Fahrt davor schon `W FAST` war.

**Vorschlag (Firmware):** in `loop()` das Alter des Ereignisses prüfen.
```cpp
noInterrupts();
unsigned long last = lastNeedleUs, per = needlePeriodMs;
bool flag = needleFlag; needleFlag = false;
interrupts();
if (flag && per > 0 && (micros() - last) > per * 500UL) {
  Serial.println(F("W LAG"));   // NICHT "I": das zaehlt der Host als verlorenen Punkt
} else if (flag) { /* bisheriger Ablauf: bufPop / doMove / S */ }
```
Risiko: mittel – ändert das Zeitverhalten; zuerst mit dem Pedal auf langsamer
Stufe erproben. Der Host kennt `W LAG` noch nicht als eigene Warnung (er zeigt
jede `W`-Zeile nur an).

### 9. HOME meldet Erfolg bei dauerhaft aktivem Endsensor

**Problem.** `measureTravel()` kehrt sofort zurück, wenn der End-Sensor schon
aktiv ist; heraus kommt z. B. `HOMED 20 4320` (0,5-mm-Rahmen).

**Host-seitig erledigt:** Der Server lehnt einen gemeldeten Verfahrweg unter
2 × 10 mm ab, speichert ihn nicht und verlangt ein neues HOME.

**Vorschlag (Firmware):** in `homeAxis()`/`measureTravel()` vor der Anfahrt
prüfen, dass der jeweilige Sensor NICHT aktiv ist, sonst
`reportHomingError(F("X_END"))` usw. Risiko: gering; eine Achse, die beim
Start schon auf dem Home-Sensor steht, muss dann erst ein Stück zurück –
dafür den Rückzug vor die Prüfung setzen.

### 10. Erste Nadelperiode nach Stillstand = ganze Stillstandszeit

**Problem.** `needleISR()` hat keine Obergrenze: nach 25 s Pause meldet der erste
Stich `S 1 25222`. Bis zum nächsten Stich halten Sprungprüfung und
Satinbreitengrenze jede Bewegung für schaffbar.

**Host-seitig erledigt:** Der Feeder übernimmt nur Perioden bis 3000 ms.

**Vorschlag (Firmware):** in `needleISR()` `needlePeriodMs = (dt > 3000000UL) ? 0 : dt / 1000UL;`
Risiko: keines erkennbar (0 = „nicht gemessen", wie nach dem Einschalten).

`firmware-vorschlag.patch` enthält weiterhin nur die Punkte 1 und 2; die
Punkte 5–10 sind hier als Codeausschnitte beschrieben.

## Erprobung

Jede Änderung einzeln einspielen. Mit einem Magneten an jedem Endsensor
prüfen, dass nach dem Auslösen nichts mehr fährt, bis HOME gelaufen ist. Für
Punkt 3: „Weiter" bei laufendem Pedal drücken und im Dashboard-Log auf
`F`-, `W`- und `S`-Zeilen achten.
