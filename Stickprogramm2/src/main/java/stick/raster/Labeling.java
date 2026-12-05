package stick.raster;

import java.util.Arrays;

/**
 * Zusammenhangskomponenten (4er- oder 8er-Nachbarschaft) in zwei Durchläufen mit
 * Union-Find.
 *
 * <p>Die Komponenten sind in Rasterreihenfolge ihres ersten Pixels nummeriert
 * (0 = die zuerst angetroffene) — das macht das Ergebnis unabhängig von
 * Zufälligkeiten der Vereinigung und damit reproduzierbar.</p>
 */
public final class Labeling {

    public final int w;
    public final int h;
    /** Komponente je Pixel, −1 = nicht markiert (Hintergrund der Maske). */
    public final int[] labels;
    public final int count;
    /** Pixelzahl je Komponente. */
    public final int[] area;
    /** Begrenzung je Komponente in Pixeln, jeweils einschließlich. */
    public final int[] minX;
    public final int[] minY;
    public final int[] maxX;
    public final int[] maxY;
    /**
     * Index des ersten Pixels (Rasterreihenfolge) je Komponente — bei
     * {@link #ofLabels} liefert {@code labelMap[first[c]]} den Wert der Komponente.
     */
    public final int[] first;

    private Labeling(int w, int h, int[] labels, int count) {
        this.w = w;
        this.h = h;
        this.labels = labels;
        this.count = count;
        area = new int[count];
        minX = new int[count];
        minY = new int[count];
        maxX = new int[count];
        maxY = new int[count];
        first = new int[count];
        Arrays.fill(minX, Integer.MAX_VALUE);
        Arrays.fill(minY, Integer.MAX_VALUE);
        Arrays.fill(first, -1);
        for (int j = 0, p = 0; j < h; j++) {
            for (int i = 0; i < w; i++, p++) {
                int c = labels[p];
                if (c < 0) {
                    continue;
                }
                if (area[c]++ == 0) {
                    first[c] = p;
                    minY[c] = j;
                }
                minX[c] = Math.min(minX[c], i);
                maxX[c] = Math.max(maxX[c], i);
                maxY[c] = j;
            }
        }
    }

    /** Komponenten der gesetzten Pixel einer Maske. */
    public static Labeling of(boolean[] mask, int w, int h, boolean eight) {
        check(mask.length, w, h);
        int[] cls = new int[w * h];
        for (int p = 0; p < cls.length; p++) {
            cls[p] = mask[p] ? 0 : -1;
        }
        return label(cls, w, h, eight, true);
    }

    /**
     * Komponenten gleicher Werte einer Beschriftungskarte. Jedes Pixel wird
     * markiert, auch negative Werte (Hintergrund bildet eigene Komponenten — so
     * findet die Bereinigung Löcher).
     */
    public static Labeling ofLabels(int[] labelMap, int w, int h, boolean eight) {
        check(labelMap.length, w, h);
        return label(labelMap, w, h, eight, false);
    }

    private static void check(int length, int w, int h) {
        if (length != w * h || w <= 0 || h <= 0) {
            throw new IllegalArgumentException("Feld " + length + " passt nicht zu " + w + "×" + h);
        }
    }

    /**
     * Erster Durchlauf: vorläufige Marken je Pixel, Gleichheiten im Union-Find;
     * zweiter Durchlauf: Marken auf die fortlaufende Endnummer abbilden.
     */
    private static Labeling label(int[] cls, int w, int h, boolean eight, boolean skipNegative) {
        int[] lab = new int[w * h];
        UnionFind uf = new UnionFind(1024);
        for (int j = 0, p = 0; j < h; j++) {
            for (int i = 0; i < w; i++, p++) {
                int c = cls[p];
                if (skipNegative && c < 0) {
                    lab[p] = -1;
                    continue;
                }
                boolean top = j > 0;
                boolean left = i > 0;
                boolean right = i < w - 1;
                int n = p - w;
                if (top && cls[n] == c) {
                    // N berührt W, NW und NE selbst — die sind längst mit N vereint.
                    lab[p] = lab[n];
                    if (!eight && left && cls[p - 1] == c) {
                        uf.union(lab[n], lab[p - 1]);
                    }
                    continue;
                }
                int l = -1;
                if (left && cls[p - 1] == c) {
                    l = lab[p - 1];
                } else if (eight && top && left && cls[n - 1] == c) {
                    l = lab[n - 1];
                }
                if (eight && top && right && cls[n + 1] == c) {
                    if (l < 0) {
                        l = lab[n + 1];
                    } else {
                        uf.union(l, lab[n + 1]);
                    }
                }
                lab[p] = l >= 0 ? l : uf.add();
            }
        }
        int count = uf.flatten();
        for (int p = 0; p < lab.length; p++) {
            if (lab[p] >= 0) {
                lab[p] = uf.parent[lab[p]];
            }
        }
        return new Labeling(w, h, lab, count);
    }

    /** Union-Find, dessen Wurzel stets die kleinste Marke ist. */
    private static final class UnionFind {
        int[] parent;
        int n;

        UnionFind(int capacity) {
            parent = new int[capacity];
        }

        int add() {
            if (n == parent.length) {
                parent = Arrays.copyOf(parent, n * 2);
            }
            parent[n] = n;
            return n++;
        }

        int find(int a) {
            while (parent[a] != a) {
                parent[a] = parent[parent[a]];
                a = parent[a];
            }
            return a;
        }

        void union(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra < rb) {
                parent[rb] = ra;
            } else if (rb < ra) {
                parent[ra] = rb;
            }
        }

        /**
         * Ersetzt jeden Eintrag durch die Endnummer seiner Komponente. Die Wurzeln
         * sind aufsteigend nach erstem Auftreten, die Nummern also auch; jede
         * Nicht-Wurzel zeigt auf eine kleinere, schon umgeschriebene Marke.
         */
        int flatten() {
            int count = 0;
            for (int a = 0; a < n; a++) {
                parent[a] = parent[a] == a ? count++ : parent[parent[a]];
            }
            return count;
        }
    }
}
