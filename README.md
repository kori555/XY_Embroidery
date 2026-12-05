# XY_Embroidery

Eine Arduino-gesteuerte Stickmaschine im Eigenbau: Eine normale Haushaltsnähmaschine
(Brother JS17S) stickt, und ein X/Y-Rahmen mit zwei Schrittmotoren schiebt den Stoff
darunter. Die Nähmaschine läuft frei per Fußpedal. Ein Hall-Sensor am Handrad meldet jeden
Nadeltakt, und bei jedem Takt fährt der Rahmen genau einen Stich weiter, während die Nadel oben ist.

![Systemübersicht](docs/hardware/systemuebersicht.svg)

## Inhalt

| Ordner | Was | Sprache |
|---|---|---|
| [`embroidery_firmware/`](embroidery_firmware/) | Firmware für Arduino Uno + CNC-Shield V3: Homing, Ringpuffer, nadelgetaktete Fahrten | Arduino (C++) |
| [`embroidery_backend/`](embroidery_backend/) | Stick-Backend mit Web-Dashboard: Muster laden (DST/PNG/SVG), platzieren, drehen/spiegeln, prüfen, an die Maschine streamen, pausieren, ab Stich N weitersticken | Python (FastAPI) |
| [`Stickprogramm2/`](Stickprogramm2/) | Stickprogramm: macht aus einem Bild eine sprungfreie DST-Datei (Füllungen, Satin, Linien) mit Web-Oberfläche | Java 21, ohne Fremdbibliotheken |
| [`docs/hardware/`](docs/hardware/) | Verdrahtung, Pinbelegung, Motor- und Treiberdaten (eigene Zeichnungen) | SVG |
| `sticken-starten.command` / `sticken-beenden.command` | Startet bzw. beendet Backend und Stickprogramm zusammen (macOS) | Bash |

Ausführliche Erklärungen stehen in den READMEs der Unterordner sowie in
[`embroidery_backend/docs/`](embroidery_backend/docs/) und [`Stickprogramm2/docs/`](Stickprogramm2/docs/).

## Hardware

| Teil | Im Aufbau |
|---|---|
| Nähmaschine | Brother JS17S (Haushaltsmaschine, ohne Fadenabschneider) |
| Steuerung | Arduino Uno (CH340-Klon) + CNC-Shield V3 |
| Motortreiber | 2 × DRV8825, 1/16 Mikroschritt |
| Motoren | 2 × NEMA 17, 17HS4417P1-X4 (1,7 A, 40 N·cm) |
| Antrieb | GT2-Riemen, 20-Zahn-Riemenscheibe → 40 mm pro Umdrehung → **80 Schritte/mm** |
| Führung | Linearschienen, Verfahrweg X ≈ 180 mm, Y ≈ 110 mm |
| Sensoren | 5 × Hall-Modul KY-003: je 2 Endsensoren pro Achse, 1 Nadelsensor am Handrad |
| Versorgung | Netzteil 12–36 V für die Motoren, Arduino über USB |

### Verdrahtung und Pinbelegung

![Verdrahtung CNC-Shield](docs/hardware/verdrahtung_cnc_shield.svg)

| Funktion | Arduino-Pin | Anschluss am CNC-Shield |
|---|---|---|
| Motor X STEP / DIR | D2 / D5 | Treibersockel X |
| Motor Y STEP / DIR | D4 / D7 | Treibersockel **Z** (Sockel Y bleibt leer) |
| Treiber ENABLE (aktiv LOW) | D8 | gemeinsam |
| Nadelsensor (Interrupt) | D3 | Stiftleiste „Y.STEP/DIR“, linker Pin |
| X Home (zuerst erreicht) | D9 | Endstop „X-“ oder „X+“ (beide D9) |
| X Ende | D11 | Endstop „Z-“ oder „Z+“ (beide D11) |
| Y Home (zuerst erreicht) | D12 | „SpnEn“ |
| Y Ende | D10 | Endstop „Y-“ oder „Y+“ (beide D10) |
| +5 V / GND der Sensoren | – | Stiftleiste „5V/GND“ |

Maßgeblich sind die `PIN_*`-Definitionen am Anfang von
[`embroidery_firmware.ino`](embroidery_firmware/embroidery_firmware.ino).

![Hall-Sensor anschließen](docs/hardware/hall_sensor_anschluss.svg)

### Motor und Treiber

![Schrittmotor 17HS4417P1-X4](docs/hardware/motor_17HS4417P1-X4.svg)

![DRV8825 Strom einstellen](docs/hardware/treiber_drv8825_strom.svg)

## Software in Kürze

**Firmware:** In der Arduino IDE die Bibliothek *AccelStepper* (enthält MultiStepper)
installieren, dann `embroidery_firmware/embroidery_firmware.ino` auf den Uno laden. Das
serielle Protokoll (115200 Baud: `HOME`, `MOVE x y`, `S`/`I`/`W`-Meldungen …) ist im Kopf
der Datei beschrieben.

**Backend:**

```bash
cd embroidery_backend
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
./start.sh            # Dashboard: http://127.0.0.1:8420
```

**Stickprogramm** (Java 21):

```bash
cd Stickprogramm2
./build.sh && ./run.sh   # Oberfläche: http://127.0.0.1:8421
```

Unter macOS startet `./sticken-starten.command` beides auf einmal.

## Was hier bewusst NICHT enthalten ist

Damit keine fremden Rechte verletzt werden, fehlen im Repository:

- **Datenblätter und Herstellerbilder** (Motor-Datenblatt, Händler-Infoblatt, Produktfotos
  und Pinbelegungs-Bilder des CNC-Shields, DRV8825-Schaltplan). Die Grafiken in
  [`docs/hardware/`](docs/hardware/) sind stattdessen neu gezeichnet und enthalten nur die
  technischen Daten. Originale bei den Herstellern:
  - CNC-Shield V3: [Protoneer](https://blog.protoneer.co.nz/arduino-cnc-shield/)
  - DRV8825-Treibermodul: [Pololu](https://www.pololu.com/product/2133), Chip-Datenblatt bei [Texas Instruments](https://www.ti.com/product/DRV8825)
  - Motor 17HS4417P1-X4: Datenblatt beim Hersteller ACT Motor bzw. beim Händler
- **Bibliotheken.** AccelStepper (Mike McCauley, [airspayce.com](https://www.airspayce.com/mikem/arduino/AccelStepper/))
  wird über den Bibliotheksverwalter der Arduino IDE installiert. Die Python-Pakete stehen in
  [`requirements.txt`](embroidery_backend/requirements.txt) und kommen per `pip`.
- **Stickmuster, Bilder und Stickdateien**, also alle DST-Dateien, Vorlagenbilder, gespeicherte
  Muster und Einstellungen des Backends. Ihre Herkunft bzw. Rechte sind nicht geklärt oder sie
  sind privat. Auch zwei Testbilder des Stickprogramms (`samples/drache.png`,
  `samples/dose-linien.png`) und Doku-Screenshots, die diese Motive zeigen, fehlen deshalb.
  Die übrigen Beispielbilder in `Stickprogramm2/samples/` erzeugt
  [`tools/MakeSamples.java`](Stickprogramm2/tools/MakeSamples.java) selbst.
- Einige Tests greifen auf diese lokalen Dateien zu und werden übersprungen bzw. schlagen
  fehl, wenn sie fehlen.

## Sicherheit

Eigenbau ohne Gewähr. Netzseitige Teile der Nähmaschine nicht verändern, Motoren nur bei
ausgeschalteter Versorgung stecken, Hände weg von Nadel und Rahmen, während die Maschine läuft.
