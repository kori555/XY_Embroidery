package stick.image;

/**
 * Innenabstand in einer Beschriftung: für jedes Pixel der Abstand zum nächsten Pixel mit
 * anderem Wert (Pixel außerhalb des Bildes zählen als anders).
 *
 * <p>3-4-Chamfer-Abstand in Drittelpixeln (Fehler höchstens etwa 6 %), zwei Durchläufe,
 * Ausbreitung nur zwischen Pixeln gleichen Werts. Das genügt, um schmale Säume von
 * tragfähigen Flächen zu unterscheiden, und ist ein einziger O(n)-Lauf für alle Farben
 * zugleich. Die kürzeste Verbindung zum nächsten fremden Pixel verläuft immer durch Pixel
 * des eigenen Werts, daher verfälscht die Beschränkung nichts.</p>
 */
final class Dist {

    /** Abstand eines Pixels, dessen 4er-Nachbar fremd ist: ein Pixel = 3 Einheiten. */
    static final int UNIT = 3;
    private static final int DIAG = 4;

    private Dist() {
    }

    /**
     * @return Abstand in Drittelpixeln; Randpixel einer Fläche haben 3 (bzw. 4, wenn nur ein
     *         Diagonalnachbar fremd ist)
     */
    static int[] inner(int[] lab, int w, int h) {
        int n = w * h;
        int[] d = new int[n];
        int inf = Integer.MAX_VALUE / 2;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = y * w + x;
                int v = lab[p];
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1
                        || lab[p - 1] != v || lab[p + 1] != v || lab[p - w] != v || lab[p + w] != v) {
                    d[p] = UNIT;
                } else if (lab[p - w - 1] != v || lab[p - w + 1] != v || lab[p + w - 1] != v || lab[p + w + 1] != v) {
                    d[p] = DIAG;
                } else {
                    d[p] = inf;
                }
            }
        }
        for (int y = 1; y < h; y++) {
            for (int x = 1; x < w - 1; x++) {
                int p = y * w + x;
                int v = lab[p];
                int m = d[p];
                if (m <= DIAG) {
                    continue;
                }
                if (lab[p - 1] == v) {
                    m = Math.min(m, d[p - 1] + UNIT);
                }
                if (lab[p - w] == v) {
                    m = Math.min(m, d[p - w] + UNIT);
                }
                if (lab[p - w - 1] == v) {
                    m = Math.min(m, d[p - w - 1] + DIAG);
                }
                if (lab[p - w + 1] == v) {
                    m = Math.min(m, d[p - w + 1] + DIAG);
                }
                d[p] = m;
            }
        }
        for (int y = h - 2; y >= 0; y--) {
            for (int x = w - 2; x >= 1; x--) {
                int p = y * w + x;
                int v = lab[p];
                int m = d[p];
                if (m <= DIAG) {
                    continue;
                }
                if (lab[p + 1] == v) {
                    m = Math.min(m, d[p + 1] + UNIT);
                }
                if (lab[p + w] == v) {
                    m = Math.min(m, d[p + w] + UNIT);
                }
                if (lab[p + w + 1] == v) {
                    m = Math.min(m, d[p + w + 1] + DIAG);
                }
                if (lab[p + w - 1] == v) {
                    m = Math.min(m, d[p + w - 1] + DIAG);
                }
                d[p] = m;
            }
        }
        return d;
    }
}
