package stick.plan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Das Ergebnis einer Planung: Stichfolge, Garnfarben, Kennzahlen und Hinweise.
 *
 * <p>Reine Daten. Vorschau, Schreiber und Kommandozeile lesen nur diese Klasse; sie
 * kann beliebig oft exportiert werden, ohne neu zu rechnen.</p>
 */
public final class Plan {

    /** Eine Garnfarbe in Stickreihenfolge. */
    public static final class Thread {
        /** Farbe als 0xRRGGBB. */
        public final int rgb;
        public final String name;
        /** Index der Farbebene in der {@link stick.image.LabelMap}. */
        public final int layer;

        public Thread(int rgb, String name, int layer) {
            this.rgb = rgb & 0xFFFFFF;
            this.name = name;
            this.layer = layer;
        }

        public String hex() {
            return String.format("#%06X", rgb);
        }
    }

    public final StitchList stitches;
    /** Garnfarben in der Reihenfolge, in der sie gestickt werden (ein Eintrag je Farbblock). */
    public final List<Thread> threads;
    /**
     * Kennzahlen als JSON-taugliche Werte (Zahlen, Texte, Listen, Maps) — so können
     * Oberfläche und Kommandozeile sie ohne eigene Klassen anzeigen. Die Schlüssel
     * beschreibt {@code stick.plan.Stats}.
     */
    public final Map<String, Object> stats = new LinkedHashMap<>();
    /** Bemerkenswertes aus dem Lauf (deutsch, ganze Sätze). */
    public final List<String> notes = new ArrayList<>();
    /** Probleme, die der Nutzer vor dem Sticken sehen muss (deutsch). */
    public final List<String> warnings = new ArrayList<>();

    public Plan(StitchList stitches, List<Thread> threads) {
        this.stitches = stitches;
        this.threads = threads;
    }

    public boolean isEmpty() {
        return stitches.needleCount() == 0;
    }
}
