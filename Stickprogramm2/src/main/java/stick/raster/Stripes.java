package stick.raster;

import java.util.stream.IntStream;

/**
 * Teilt die Zeilen oder Spalten eines großen Rasters in Streifen und rechnet sie
 * parallel. Jeder Streifen schreibt nur seine eigenen Pixel, das Ergebnis ist also
 * dasselbe wie nacheinander gerechnet. Kleine Raster bleiben im aufrufenden Faden —
 * dort kostete das Verteilen mehr, als es bringt.
 */
final class Stripes {

    /** Unter so vielen Pixeln wird nicht verteilt. */
    static final long MIN_PIXELS = 1L << 18;

    /** Arbeit an den Zeilen oder Spalten [from, to). */
    @FunctionalInterface
    interface Range {
        void run(int from, int to);
    }

    private Stripes() {
    }

    /**
     * Ruft {@code body} für Streifen von [0, n) auf, bei mindestens {@link #MIN_PIXELS}
     * Pixeln parallel.
     *
     * @param pixels Größe des ganzen Rasters (entscheidet, ob sich das Verteilen lohnt)
     */
    static void run(int n, long pixels, Range body) {
        int cores = Runtime.getRuntime().availableProcessors();
        int parts = pixels < MIN_PIXELS || cores < 2 ? 1 : Math.min(n, 2 * cores);
        if (parts <= 1) {
            body.run(0, n);
            return;
        }
        IntStream.range(0, parts).parallel()
                .forEach(k -> body.run((int) ((long) n * k / parts), (int) ((long) n * (k + 1) / parts)));
    }
}
