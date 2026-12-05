package stick.settings;

/**
 * Die Stickmaschine: Tempo, Rahmen und was daraus für die Stiche folgt.
 *
 * <p>Die Nadel lässt sich nicht heben und es gibt keinen Fadenabschneider: Jeder
 * Punkt der Datei wird genäht. Der Rahmen hat pro Nadelstich ein festes Zeitfenster
 * und fährt mit konstanter Geschwindigkeit ohne Rampe — die längste Achse
 * bestimmt die Fahrzeit (Tschebyschew-Distanz). Aus der Firmware
 * (6000 Schritte/s, 80 Schritte/mm, halbe Umdrehung Zeit) folgt
 * {@code Grenze = 2250 / Stiche pro Minute} mm, bei 600/min also 3,75 mm.</p>
 */
public final class Machine {

    /** Nähgeschwindigkeit in Stichen pro Minute. */
    public int spm = 600;
    /** Anteil der Grenze, der genutzt wird — Reserve für Rundung und Zeitmessung. */
    public double safety = 0.95;
    /** Stichlänge von Verbindungen (verdeckt oder Brücke). */
    public double travelStepMm = 2.0;
    /** Kürzester Stich; kürzere verknoten den Faden. */
    public double minStitchMm = 0.3;
    /** Fadenanfang und -ende vernähen (die Maschine tut es nicht selbst). */
    public boolean ties = true;
    /** Länge eines Vernähstichs. */
    public double tieMm = 0.8;
    /**
     * Längste Verbindung, die sichtbar genäht werden darf. Gezählt wird jedes
     * zusammenhängende Stück Verbindungsfaden — Brücke zwischen Inseln oder Weg in einer
     * Füllung —, das auf blankem Stoff oder auf schon fertiger Naht liegt und nicht
     * später überstickt wird. Längere Stücke werden zu einer Schneide-Pause (vernähen,
     * anhalten, Faden später abschneiden). 0 = keine Grenze, es wird nie angehalten.
     */
    public double maxBridgeMm = 10;
    /**
     * Längster Stich in mm, unabhängig vom Tempo (Einstellung „Längster Stich“). Längere
     * Stiche werden geteilt — bei Satin entsteht so ein Zwischenstich in der Säule. Es gilt
     * immer die kleinere Grenze aus Tempo und diesem Wert. 0 = automatisch: nur das Tempo
     * zählt (wie früher).
     */
    public double maxStitchMm = 0;

    // ------------------------------------------------------------------ Rahmen
    public String hoopName = "R1 mit backup";
    public double hoopWidthMm = 190;
    public double hoopHeightMm = 130;
    public double hoopCornerMm = 15;

    /**
     * Längster Stich, den jedes Ausgabeformat in einem Datensatz trägt (Einheiten zu 0,1 mm):
     * DST ±121 (EXP/JEF 127, PES 2047). Ein längerer STITCH ließe sich nicht speichern.
     */
    public static final int MAX_FORMAT_UNITS = 121;

    /** Mechanische Grenze je Stich in mm (Tschebyschew). */
    public double limitMm() {
        return 2250.0 / Math.max(1, spm);
    }

    /**
     * Größte erlaubte Bewegung je Stich auf dem 0,1-mm-Raster der Datei (Einheiten): die
     * Grenze der Maschine mit Reserve, höchstens {@link #MAX_FORMAT_UNITS} — unter etwa
     * 180 Stichen/min begrenzt das Dateiformat, nicht der Rahmen.
     */
    public int maxStepUnits() {
        int units = tempoStepUnits();
        if (maxStitchMm > 0) {
            units = Math.min(units, (int) Math.floor(maxStitchMm * 10.0 + 1e-9));
        }
        return units;
    }

    /** Grenze allein aus dem Tempo (mit Reserve und Formatgrenze), ohne „Längster Stich“. */
    public int tempoStepUnits() {
        return Math.min(MAX_FORMAT_UNITS, (int) Math.floor(limitMm() * 10.0 * safety + 1e-9));
    }

    /** Bestimmt „Längster Stich“ die Grenze (und nicht das Tempo)? */
    public boolean stitchLimitSet() {
        return maxStepUnits() < tempoStepUnits();
    }

    /**
     * Größte Bewegung, mit der die Generatoren planen (mm). Eine Einheit unter
     * {@link #maxStepUnits()}, weil das Runden beider Endpunkte auf 0,1 mm einen
     * Stich um bis zu 0,1 mm je Achse verlängern kann.
     */
    public double maxStepMm() {
        return Math.max(0.5, (maxStepUnits() - 1) / 10.0);
    }

    public Machine copy() {
        Machine c = new Machine();
        c.spm = spm;
        c.safety = safety;
        c.travelStepMm = travelStepMm;
        c.minStitchMm = minStitchMm;
        c.ties = ties;
        c.tieMm = tieMm;
        c.maxBridgeMm = maxBridgeMm;
        c.maxStitchMm = maxStitchMm;
        c.hoopName = hoopName;
        c.hoopWidthMm = hoopWidthMm;
        c.hoopHeightMm = hoopHeightMm;
        c.hoopCornerMm = hoopCornerMm;
        return c;
    }
}
