/*
 * embroidery_firmware.ino
 * -----------------------
 * Firmware fuer die DIY-CNC-Stickmaschine (Arduino Uno + CNC-Shield V3).
 *
 * Aufgabe der Firmware ("schneller, dummer Ausfuehrer"):
 *   - X/Y-Rahmen ueber Hall-Endsensoren referenzieren und ZENTRIEREN
 *   - vom Host gestreamte Zielpunkte in einem Ringpuffer halten
 *   - bei jedem Nadel-oben-Ereignis (Hall-Sensor an der Nadel) EINEN Punkt
 *     aus dem Puffer abarbeiten -> Rahmen faehrt, waehrend die Nadel oben ist
 *   - die Maschinengeschwindigkeit ueber die Nadelperiode messen und melden
 *
 * Die eigentliche Muster-Logik (Reihenfolge, Farbwechsel, Endwarnung) macht
 * der Host (Python). Die Firmware meldet nur, was sie ausgefuehrt hat.
 *
 * Benoetigte Bibliothek (Arduino IDE -> Bibliotheksverwalter):
 *   "AccelStepper" von Mike McCauley  (enthaelt MultiStepper)
 *
 * Serielles Protokoll @115200:
 *   Host -> FW:
 *     PING                 -> READY
 *     HOME                 -> Homing+Zentrieren -> "HOMED <limX> <limY>"
 *     CENTER               -> zur Mitte fahren   -> "OK CENTER"
 *     MOVE <x> <y>         -> Zielpunkt (Schritte, relativ zur Mitte) puffern
 *     JOG  <dx> <dy>       -> sofortige Relativfahrt (Setup) -> "OK JOG"
 *     ENABLE / DISABLE     -> Treiber an/aus
 *     STOP                 -> Puffer leeren, Treiber aus -> "OK STOP"
 *     STATUS               -> "POS <x> <y> SPD <periodMs>"
 *     SENSORS              -> "SENSORS X_HOME=.. X_END=.. Y_HOME=.. Y_END=.. NEEDLE=.."
 *                              (rohe digitalRead()-Werte 0/1, zur Diagnose)
 *   FW  -> Host:
 *     READY
 *     HOMED <limX> <limY>
 *     S <ausgefuehrt> <periodMs>   (ein gepufferter Punkt wurde gestickt)
 *     I <periodMs>                 (Nadelereignis, Puffer leer / Leerlauf)
 *     W FAST | W LAG | W BOUNDS    (Warnungen)
 *     F                            (Puffer voll)
 *     ERR HOMING <achse>           (Homing-Sicherheitsabbruch, siehe unten)
 *     ERR MOVE_LIMIT               (Sicherheitsabbruch WAEHREND einer Bewegung:
 *                                   ein Endsensor hat ausgeloest, obwohl der
 *                                   Steps-Zaehler das nicht erwartet hat -
 *                                   z.B. durch verlorene Schritte. Treiber
 *                                   sind dann aus, ein neues HOME ist noetig,
 *                                   bevor der Positionszaehler wieder
 *                                   vertrauenswuerdig ist.)
 *     OK ... / ERR ...
 */

#include <AccelStepper.h>
#include <MultiStepper.h>

/* ===================== ANPASSEN AN DEINE MASCHINE ===================== */

// --- CNC-Shield-Pinbelegung (Motor 1 im X-Sockel, Motor 2 im Z-Sockel) ---
#define PIN_X_STEP   2
#define PIN_X_DIR    5
#define PIN_Y_STEP   4      // Z-Sockel des Shields
#define PIN_Y_DIR    7
#define PIN_ENABLE   8      // aktiv LOW

// --- Nadel-Hall-Sensor (Synchronisation) -> 2. Hardware-Interrupt-Pin ---
#define PIN_NEEDLE   3

// --- Hall-Endsensoren der Achsen (Homing) -------------------------------
// PIN_..._HOME = der Sensor, den die Achse ZUERST erreicht, wenn sie in
// HOME_DIR_./. faehrt. PIN_..._END = der Sensor am jeweils anderen Ende.
// Das ist NICHT zwangslaeufig, wie die Shield-Header beschriftet sind -
// massgeblich ist die tatsaechliche Einbaurichtung des Sensors am Rahmen.
#define PIN_X_HOME   9      // Shield-Header "X-"/"X+" (D9, gleicher Pin) - links, wird zuerst erreicht
// Optionale ZWEITE Sensoren am jeweils anderen Ende (fuer Auto-Verfahrweg):
// WICHTIG bei diesem CNC-Shield (Protoneer V3 Klon): "X-"/"X+" sind intern
// DERSELBE Pin (D9), genau wie "Y-"/"Y+" (D10) - man kann dort KEINEN
// zweiten, unabhaengigen Sensor anschliessen. Die zweiten Sensoren muessen
// auf tatsaechlich freie, unabhaengige Pins - hier: "Z+"/"Z-" (auch beide
// = D11, aber ungenutzt, da keine Z-Achse) fuer X, und "SpnEn" (D12) fuer Y.
#define X_DUAL_ENDSTOP 1    // auf 1, wenn zweiter X-Sensor vorhanden
#define Y_DUAL_ENDSTOP 1
#define PIN_X_END   11      // Shield-Header "Z+" oder "Z-" - rechts, zweiter Sensor
// Y: am Rahmen sitzt der Sensor, der beim Homing zuerst erreicht wird,
// verkabelungsbedingt auf "SpnEn" (D12) und nicht auf dem "Y-"-Header (D10) -
// deshalb hier vertauscht zu X (dort stimmt die Zuordnung zu den
// Shield-Headern zufaellig mit der Einbaurichtung ueberein, bei Y nicht).
#define PIN_Y_HOME  12      // Shield-Header "SpnEn" - wird zuerst erreicht
#define PIN_Y_END   10      // Shield-Header "Y-"/"Y+" (D10, gleicher Pin) - fernes Ende

// Hall-Modul KY-003: Ausgang LOW bei Magnet. Mit INPUT_PULLUP -> aktiv LOW.
#define HALL_ACTIVE  LOW

// --- Mechanik ------------------------------------------------------------
const float STEPS_PER_MM = 80.0;   // 200*16 / (20*2mm)  @ 1/16 Mikroschritt
// Nur relevant, wenn KEIN zweiter Endsensor vorhanden ist (Einzel-Homing):
const float TRAVEL_X_MM  = 180.0;  // nutzbarer Verfahrweg X
const float TRAVEL_Y_MM  = 110.0;  // nutzbarer Verfahrweg Y (in den Rachen)

// Homing-Richtung: Vorzeichen der Geschwindigkeit, das ZUM Home-Sensor faehrt.
const int HOME_DIR_X = -1;
const int HOME_DIR_Y = -1;

// --- Geschwindigkeiten (Schritte/s) -------------------------------------
const float MOVE_SPEED   = 6000;   // Rahmenfahrt beim Sticken
const float HOMING_SPEED = 2000;   // schnelle Anfahrt
const float HOMING_SLOW  = 400;    // langsame Prazisions-Anfahrt
const float HOMING_ACCEL = 8000;
const long  BACKOFF_STEPS = 200;   // Rueckzug zwischen den Anfahrten
const long  EDGE_MARGIN_STEPS = 80;// Sicherheitsabstand zu den Enden

// Sicherheitsabbruch fuers Homing: loest ein Sensor innerhalb dieser Zeit
// NICHT aus (falsche Verkabelung, falsche Polaritaet, defekter Sensor, Kabel
// ab), faehrt der Motor sonst unbegrenzt weiter bis zum mechanischen Anschlag.
// 15s sind bei HOMING_SPEED/HOMING_SLOW großzügig mehr als der volle
// Verfahrweg je Achse braucht.
const unsigned long HOMING_TIMEOUT_MS = 15000;

// Nadel-Entprellung: kuerzere Abstaende als Fehltrigger verwerfen.
const unsigned long MIN_STITCH_MS = 30;

/* ===================================================================== */

AccelStepper stepperX(AccelStepper::DRIVER, PIN_X_STEP, PIN_X_DIR);
AccelStepper stepperY(AccelStepper::DRIVER, PIN_Y_STEP, PIN_Y_DIR);
MultiStepper steppers;

long limitX = 0, limitY = 0;         // halbe Verfahrwege (Grenzen ab Mitte)
unsigned long executed = 0;          // Zaehler ausgefuehrter Stiche

// --- Nadel-Interrupt -----------------------------------------------------
volatile bool          needleFlag = false;
volatile unsigned long needlePeriodMs = 0;
volatile unsigned long lastNeedleUs = 0;

void needleISR() {
  unsigned long now = micros();
  unsigned long dt = now - lastNeedleUs;
  if (dt < MIN_STITCH_MS * 1000UL) return;   // entprellen
  needlePeriodMs = dt / 1000UL;
  lastNeedleUs = now;
  needleFlag = true;
}

// --- Ringpuffer fuer Zielpunkte -----------------------------------------
#define BUF_SIZE 32
long bufX[BUF_SIZE], bufY[BUF_SIZE];
uint8_t bufHead = 0, bufTail = 0;

uint8_t bufCount() { return (uint8_t)((bufHead - bufTail + BUF_SIZE) % BUF_SIZE); }

bool bufPush(long x, long y) {
  if (bufCount() >= BUF_SIZE - 1) return false;
  bufX[bufHead] = x; bufY[bufHead] = y;
  bufHead = (bufHead + 1) % BUF_SIZE;
  return true;
}

bool bufPop(long &x, long &y) {
  if (bufCount() == 0) return false;
  x = bufX[bufTail]; y = bufY[bufTail];
  bufTail = (bufTail + 1) % BUF_SIZE;
  return true;
}

// --- Hilfen --------------------------------------------------------------
inline bool hallTriggered(uint8_t pin) { return digitalRead(pin) == HALL_ACTIVE; }
inline void enableMotors()  { digitalWrite(PIN_ENABLE, LOW); }
inline void disableMotors() { digitalWrite(PIN_ENABLE, HIGH); }

// Faehrt mit konstanter Geschwindigkeit, bis der Sensor ausloest. Gibt bei
// Erfolg true zurueck. Loest der Sensor nicht innerhalb HOMING_TIMEOUT_MS aus,
// wird der Motor sofort angehalten und false zurueckgegeben - Sicherheitsnetz,
// damit ein nicht erkannter/falsch verkabelter Sensor den Rahmen nicht
// unbegrenzt gegen den mechanischen Anschlag fahren laesst.
bool runUntilTriggered(AccelStepper &st, uint8_t pin, float speed) {
  st.setSpeed(speed);
  unsigned long start = millis();
  while (!hallTriggered(pin)) {
    if (millis() - start > HOMING_TIMEOUT_MS) {
      st.stop();
      st.setSpeed(0);
      return false;
    }
    st.runSpeed();
  }
  return true;
}

// Faehrt zu einer bereits per moveTo() gesetzten Zielposition (Rueckzug
// zwischen den Anfahrten, Zentrierung). Wie runUntilTriggered() zeitlich
// abgesichert: eine rein softwareseitige Schrittzaehl-Schleife OHNE
// Zeitbudget kann - wenn aus irgendeinem Grund distanceToGo() nie Null
// erreicht - die gesamte Firmware unbegrenzt blockieren, ohne dass der Host
// je eine Antwort/Fehlermeldung bekommt. Frueher hatte nur die eigentliche
// Sensorsuche (runUntilTriggered) dieses Netz, diese Schritt-Zaehl-Schleifen
// nicht - genau das liess HOME nach erfolgreich gefundenen Sensoren beim
// Rueckzug/Zentrieren kommentarlos "einfrieren" koennen.
bool runToPositionSafe(AccelStepper &st, unsigned long timeoutMs = HOMING_TIMEOUT_MS) {
  unsigned long start = millis();
  while (st.distanceToGo() != 0) {
    if (millis() - start > timeoutMs) {
      st.stop();
      return false;
    }
    st.run();
  }
  return true;
}

// Eine Achse gegen ihren Home-Sensor referenzieren (Position 0 an der Seite).
// Gibt false zurueck, wenn der Sensor innerhalb des Sicherheits-Timeouts nicht
// ausgeloest hat (siehe runUntilTriggered) oder der Rueckzug haengen bleibt.
bool homeAxis(AccelStepper &st, uint8_t pin, int dir) {
  st.setMaxSpeed(HOMING_SPEED);
  st.setAcceleration(HOMING_ACCEL);
  // schnelle Anfahrt
  if (!runUntilTriggered(st, pin, dir * HOMING_SPEED)) return false;
  // Rueckzug
  st.setCurrentPosition(0);
  st.moveTo(-dir * BACKOFF_STEPS);
  if (!runToPositionSafe(st)) return false;
  // langsame Prazisions-Anfahrt
  if (!runUntilTriggered(st, pin, dir * HOMING_SLOW)) return false;
  st.setCurrentPosition(0);          // Home-Seite = 0
  return true;
}

// Verfahrweg messen (nur mit zweitem Endsensor am anderen Ende).
// Gleiches Zweiphasen-Vorgehen wie homeAxis() (schnell + Praezisions-Nachfahrt),
// damit die gemessene Distanz genauso genau ist wie die Home-Seite. Gibt bei
// Sicherheits-Timeout false zurueck (siehe runUntilTriggered/runToPositionSafe).
bool measureTravel(AccelStepper &st, uint8_t endPin, int dir, long &outTravel) {
  st.setMaxSpeed(HOMING_SPEED);
  st.setAcceleration(HOMING_ACCEL);
  // schnelle Anfahrt zum zweiten Sensor
  if (!runUntilTriggered(st, endPin, dir * HOMING_SPEED)) return false;
  // Rueckzug
  st.moveTo(st.currentPosition() - dir * BACKOFF_STEPS);
  if (!runToPositionSafe(st)) return false;
  // langsame Praezisions-Anfahrt
  if (!runUntilTriggered(st, endPin, dir * HOMING_SLOW)) return false;
  outTravel = labs(st.currentPosition());
  return true;
}

// Achse von der Home-Seite (Pos 0) zur Mitte fahren. Gibt false zurueck, wenn
// die Zielposition innerhalb des Sicherheits-Timeouts nicht erreicht wurde.
bool centerAxis(AccelStepper &st, int homeDir, long halfTravel) {
  st.setMaxSpeed(HOMING_SPEED);
  st.setAcceleration(HOMING_ACCEL);
  st.moveTo(-homeDir * halfTravel);
  return runToPositionSafe(st);
}

// Bricht das Homing sauber ab: Motoren aus, Fehlermeldung an den Host.
// (kein Serial.println(F(...)) mit variablem Text moeglich ohne mehr RAM zu
// verbrauchen als noetig - daher Zwei-Teile-Print statt String-Konkatenation.)
void reportHomingError(const __FlashStringHelper *where) {
  disableMotors();
  Serial.print(F("ERR HOMING "));
  Serial.println(where);
}

void homeAll() {
  if (!homeAxis(stepperX, PIN_X_HOME, HOME_DIR_X)) { reportHomingError(F("X_HOME")); return; }
  if (!homeAxis(stepperY, PIN_Y_HOME, HOME_DIR_Y)) { reportHomingError(F("Y_HOME")); return; }

  long travelX, travelY;
#if X_DUAL_ENDSTOP
  if (!measureTravel(stepperX, PIN_X_END, -HOME_DIR_X, travelX)) { reportHomingError(F("X_END")); return; }
#else
  travelX = (long)(TRAVEL_X_MM * STEPS_PER_MM);
#endif
#if Y_DUAL_ENDSTOP
  if (!measureTravel(stepperY, PIN_Y_END, -HOME_DIR_Y, travelY)) { reportHomingError(F("Y_END")); return; }
#else
  travelY = (long)(TRAVEL_Y_MM * STEPS_PER_MM);
#endif

  limitX = travelX / 2 - EDGE_MARGIN_STEPS;
  limitY = travelY / 2 - EDGE_MARGIN_STEPS;

  if (!centerAxis(stepperX, HOME_DIR_X, travelX / 2)) { reportHomingError(F("CENTER_X")); return; }
  if (!centerAxis(stepperY, HOME_DIR_Y, travelY / 2)) { reportHomingError(F("CENTER_Y")); return; }

  stepperX.setCurrentPosition(0);    // Mitte = Nullpunkt
  stepperY.setCurrentPosition(0);

  needleFlag = false;                // evtl. Ereignisse aus dem Homing verwerfen
  Serial.print(F("HOMED "));
  Serial.print(limitX); Serial.print(' '); Serial.println(limitY);
}

// Koordinierte Fahrt zu absoluter Zielposition (blockiert bis erreicht).
//
// Der Steps-Clamp unten (tx/ty auf +-limit begrenzen) ist fuer sich
// genommen mathematisch sicher - ABER er schuetzt nur, wenn die interne
// Positionszaehlung (stepperX/Y.currentPosition()) noch mit der echten
// physischen Position uebereinstimmt. Schrittmotoren sind open-loop: verliert
// ein Motor Schritte (Stall durch mechanischen Widerstand, zu hohe
// Geschwindigkeit/Beschleunigung fuers verfuegbare Drehmoment), merkt die
// Software das NICHT - der Clamp rechnet dann mit einer falschen Vorstellung
// von "wo bin ich" und verhindert ein echtes Ueberfahren nicht mehr.
// Deshalb werden hier waehrend JEDER Bewegung (nicht nur beim Homing) alle 4
// Endsensoren live mitgeprueft: loest waehrend einer normalen Stickbewegung
// einer davon aus, ist das IMMER ein Fehlerfall (der EDGE_MARGIN_STEPS-Puffer
// haelt normale Bewegungen davon grundsaetzlich fern) - sofort stoppen statt
// dem (moeglicherweise falschen) Steps-Zaehler weiter zu vertrauen.
void doMove(long tx, long ty) {
  bool clamped = false;
  if (tx >  limitX) { tx =  limitX; clamped = true; }
  if (tx < -limitX) { tx = -limitX; clamped = true; }
  if (ty >  limitY) { ty =  limitY; clamped = true; }
  if (ty < -limitY) { ty = -limitY; clamped = true; }

  stepperX.setMaxSpeed(MOVE_SPEED);
  stepperY.setMaxSpeed(MOVE_SPEED);
  long pos[2] = { tx, ty };
  unsigned long t0 = millis();
  steppers.moveTo(pos);

  bool tripped = false;
  while (steppers.run()) {
    if (hallTriggered(PIN_X_HOME) || hallTriggered(PIN_X_END) ||
        hallTriggered(PIN_Y_HOME) || hallTriggered(PIN_Y_END)) {
      tripped = true;
      break;
    }
  }
  unsigned long dur = millis() - t0;

  if (tripped) {
    disableMotors();  // sofort - nicht die Bewegung zu Ende fahren lassen
    Serial.println(F("ERR MOVE_LIMIT"));
    return;
  }

  if (clamped) Serial.println(F("W BOUNDS"));
  // Bewegung laenger als halbe Nadelperiode -> Maschine zu schnell
  if (needlePeriodMs > 0 && dur * 2 > needlePeriodMs) Serial.println(F("W FAST"));
}

// --- Serielle Befehle ----------------------------------------------------
char cmdBuf[40];
uint8_t cmdLen = 0;

void handleCommand(char *line) {
  if (strcmp(line, "PING") == 0) {
    Serial.println(F("READY"));
  } else if (strcmp(line, "HOME") == 0) {
    enableMotors();
    homeAll();
  } else if (strcmp(line, "CENTER") == 0) {
    doMove(0, 0);
    Serial.println(F("OK CENTER"));
  } else if (strncmp(line, "MOVE", 4) == 0) {
    char *xt = strtok(line + 4, " ");
    char *yt = strtok(NULL, " ");
    long x = xt ? atol(xt) : 0;
    long y = yt ? atol(yt) : 0;
    if (!bufPush(x, y)) Serial.println(F("F"));
  } else if (strncmp(line, "JOG", 3) == 0) {
    char *xt = strtok(line + 3, " ");
    char *yt = strtok(NULL, " ");
    long dx = xt ? atol(xt) : 0;
    long dy = yt ? atol(yt) : 0;
    doMove(stepperX.currentPosition() + dx, stepperY.currentPosition() + dy);
    Serial.println(F("OK JOG"));
  } else if (strcmp(line, "ENABLE") == 0) {
    enableMotors();  Serial.println(F("OK ENABLE"));
  } else if (strcmp(line, "DISABLE") == 0) {
    disableMotors(); Serial.println(F("OK DISABLE"));
  } else if (strcmp(line, "STOP") == 0) {
    bufHead = bufTail = 0;
    disableMotors();
    Serial.println(F("OK STOP"));
  } else if (strcmp(line, "STATUS") == 0) {
    Serial.print(F("POS ")); Serial.print(stepperX.currentPosition());
    Serial.print(' ');       Serial.print(stepperY.currentPosition());
    Serial.print(F(" SPD ")); Serial.println(needlePeriodMs);
  } else if (strcmp(line, "SENSORS") == 0) {
    // Rohe Pin-Zustaende (0=LOW, 1=HIGH), KEINE Interpretation ueber
    // HALL_ACTIVE - damit man am Wert direkt sieht, ob ein Pin ueberhaupt auf
    // den Magneten reagiert (aendert sich der Wert gar nicht -> falscher Pin/
    // keine Verbindung; aendert er sich "andersrum" -> Polaritaet pruefen).
    Serial.print(F("SENSORS X_HOME="));  Serial.print(digitalRead(PIN_X_HOME));
    Serial.print(F(" X_END="));          Serial.print(digitalRead(PIN_X_END));
    Serial.print(F(" Y_HOME="));         Serial.print(digitalRead(PIN_Y_HOME));
    Serial.print(F(" Y_END="));          Serial.print(digitalRead(PIN_Y_END));
    Serial.print(F(" NEEDLE="));         Serial.println(digitalRead(PIN_NEEDLE));
  } else if (strcmp(line, "RESUME") == 0) {
    Serial.println(F("OK"));
  } else if (line[0] != '\0') {
    Serial.print(F("ERR ")); Serial.println(line);
  }
}

void readSerial() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\n' || c == '\r') {
      if (cmdLen > 0) {
        cmdBuf[cmdLen] = '\0';
        handleCommand(cmdBuf);
        cmdLen = 0;
      }
    } else if (cmdLen < sizeof(cmdBuf) - 1) {
      cmdBuf[cmdLen++] = c;
    }
  }
}

// --- Setup / Loop --------------------------------------------------------
void setup() {
  Serial.begin(115200);

  pinMode(PIN_ENABLE, OUTPUT);
  disableMotors();

  pinMode(PIN_NEEDLE, INPUT_PULLUP);
  pinMode(PIN_X_HOME, INPUT_PULLUP);
  pinMode(PIN_Y_HOME, INPUT_PULLUP);
  // Immer konfigurieren (nicht nur wenn X_DUAL_ENDSTOP/Y_DUAL_ENDSTOP an
  // sind) - damit der SENSORS-Diagnosebefehl unabhaengig von diesen Flags
  // immer einen definierten Pegel liefert und nicht einfach einen
  // unkonfigurierten, floatenden Pin ausliest.
  pinMode(PIN_X_END, INPUT_PULLUP);
  pinMode(PIN_Y_END, INPUT_PULLUP);

  stepperX.setMaxSpeed(MOVE_SPEED);
  stepperY.setMaxSpeed(MOVE_SPEED);
  stepperX.setAcceleration(HOMING_ACCEL);
  stepperY.setAcceleration(HOMING_ACCEL);
  steppers.addStepper(stepperX);
  steppers.addStepper(stepperY);

  attachInterrupt(digitalPinToInterrupt(PIN_NEEDLE), needleISR, FALLING);
  limitX = (long)(TRAVEL_X_MM * STEPS_PER_MM / 2) - EDGE_MARGIN_STEPS;
  limitY = (long)(TRAVEL_Y_MM * STEPS_PER_MM / 2) - EDGE_MARGIN_STEPS;
  Serial.println(F("READY"));
}

void loop() {
  readSerial();

  if (needleFlag) {
    needleFlag = false;
    long tx, ty;
    if (bufPop(tx, ty)) {
      doMove(tx, ty);
      executed++;
      Serial.print(F("S "));
      Serial.print(executed); Serial.print(' ');
      Serial.println(needlePeriodMs);
    } else {
      Serial.print(F("I "));
      Serial.println(needlePeriodMs);
    }
  }
}
