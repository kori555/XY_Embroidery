package stick.stitch;

/**
 * Herkunft eines Nadelpunkts.
 *
 * <p>Die Markierung wandert mit dem Punkt bis in die Vorschau und die Statistik:
 * Nur so lässt sich sagen, wie viel Verbindungsfaden sichtbar bleibt und wo er
 * liegt. In der DST-Datei selbst steht sie nicht — dort ist jeder Punkt ein Stich.</p>
 */
public final class Kind {

    /** Deckfüllung (Reihen und Wenden am Rand). */
    public static final byte FILL = 0;
    /** Unterlage unter der Deckfüllung. */
    public static final byte UNDERLAY = 1;
    /** Kontur als Laufstich. */
    public static final byte OUTLINE = 2;
    /** Satinstich (Säule oder Satinrand). */
    public static final byte SATIN = 3;
    /** Laufstich einer Linie (Mittellinie). */
    public static final byte RUN = 4;
    /** Verbindung innerhalb einer Insel, gedacht zum Verschwinden unter späterer Naht. */
    public static final byte TRAVEL = 5;
    /** Verbindung zwischen zwei Inseln — kann sichtbar sein. */
    public static final byte BRIDGE = 6;
    /** Vernähstich am Fadenanfang oder -ende. */
    public static final byte TIE = 7;
    /** Fahrt nach einer Pause (Farbwechsel oder Schnitt); wird von Hand gekurbelt. */
    public static final byte PAUSE_TRAVEL = 8;

    public static final int COUNT = 9;

    private static final String[] NAMES = {
            "Füllung", "Unterlage", "Kontur", "Satin", "Linie",
            "Verbindung (verdeckt)", "Brücke", "Vernähstich", "Fahrt nach Pause"};

    private static final String[] KEYS = {
            "fill", "underlay", "outline", "satin", "run", "travel", "bridge", "tie", "pause"};

    private Kind() {
    }

    /** Deutscher Name für Oberfläche und Protokoll. */
    public static String name(byte kind) {
        return kind >= 0 && kind < COUNT ? NAMES[kind] : "?";
    }

    /** Kurzer englischer Schlüssel für JSON und Tests. */
    public static String key(byte kind) {
        return kind >= 0 && kind < COUNT ? KEYS[kind] : "?";
    }

    /** Verbindungsfaden, der nicht zum Motiv gehört. */
    public static boolean isConnector(byte kind) {
        return kind == TRAVEL || kind == BRIDGE || kind == PAUSE_TRAVEL;
    }
}
