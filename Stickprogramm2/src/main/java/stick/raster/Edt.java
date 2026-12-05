package stick.raster;

import java.util.Arrays;

/**
 * Exakte euklidische Distanztransformation nach Felzenszwalb–Huttenlocher.
 *
 * <p>Gemessen wird von Pixelmitte zu Pixelmitte, in Pixeln. Das Verfahren ist
 * separierbar: erst je Spalte der Abstand zum nächsten Hintergrund, dann je Zeile
 * die untere Einhüllende der Parabeln {@code (x − q)² + g(q)} — linear in der
 * Pixelzahl und exakt, anders als Chamfer-Näherungen, deren Richtungsfehler bei
 * Konturabständen und Breitenmessung sichtbar würde. Große Raster rechnen beide
 * Schritte in Streifen parallel ({@link Stripes}); das Ergebnis hängt davon nicht ab.</p>
 */
public final class Edt {

    private Edt() {
    }

    /**
     * Abstand jeder Vordergrund-Pixelmitte zur nächsten Hintergrund-Pixelmitte
     * (0 für Hintergrund). Pixel außerhalb des Bildes zählen als Hintergrund.
     */
    public static float[] distanceToBackground(boolean[] fg, int w, int h) {
        return distanceToBackground(fg, w, h, true);
    }

    /**
     * Wie {@link #distanceToBackground(boolean[], int, int)}, aber wählbar, ob das
     * Bildäußere als Hintergrund zählt. Ohne diese Annahme und ohne jeden
     * Hintergrund im Bild ist das Ergebnis {@link Float#POSITIVE_INFINITY}.
     */
    public static float[] distanceToBackground(boolean[] fg, int w, int h, boolean outsideIsBackground) {
        float[] d = squared(fg, w, h, false, outsideIsBackground);
        Stripes.run(h, (long) w * h, (j0, j1) -> {
            for (int p = j0 * w; p < j1 * w; p++) {
                d[p] = (float) Math.sqrt(d[p]);
            }
        });
        return d;
    }

    /**
     * Merkmalstransformation: Index {@code j * w + i} der nächsten
     * Hintergrund-Pixelmitte (für Hintergrund der eigene Index). Es zählt nur echter
     * Hintergrund im Bild, denn für das Äußere gibt es keinen Index; −1, wenn das
     * Bild gar keinen Hintergrund hat. Bei gleich weiten Kandidaten gewinnt einer
     * davon, stets derselbe.
     */
    public static int[] nearestBackground(boolean[] fg, int w, int h) {
        int[] feature = new int[w * h];
        transform(fg, w, h, false, false, new float[w * h], feature);
        return feature;
    }

    /**
     * Quadrierte Abstände (exakte Ganzzahlen als float). Mit {@code invert} wird
     * {@code !fg} transformiert, ohne eine Kopie der Maske anzulegen.
     */
    static float[] squared(boolean[] fg, int w, int h, boolean invert, boolean outsideIsBackground) {
        float[] sq = new float[w * h];
        transform(fg, w, h, invert, outsideIsBackground, sq, null);
        return sq;
    }

    private static void transform(boolean[] fg, int w, int h, boolean invert, boolean outsideBg,
                                  float[] sq, int[] feature) {
        if (fg.length != w * h) {
            throw new IllegalArgumentException("Maske " + fg.length + " passt nicht zu " + w + "×" + h);
        }
        int[] nearRow = feature != null ? new int[w * h] : null;
        long pixels = (long) w * h;
        Stripes.run(w, pixels, (i0, i1) -> columns(fg, w, h, invert, outsideBg, sq, nearRow, i0, i1));
        Stripes.run(h, pixels, (j0, j1) -> rows(w, j0, j1, outsideBg, sq, nearRow, feature));
    }

    /**
     * Spaltenschritt: quadrierter senkrechter Abstand zum nächsten Hintergrund.
     * Zeilenweise vorwärts und rückwärts statt spaltenweise, damit der Speicher
     * linear gelesen wird; nur die Spalten [i0, i1).
     */
    private static void columns(boolean[] fg, int w, int h, boolean invert, boolean outsideBg,
                                float[] sq, int[] nearRow, int i0, int i1) {
        // Kein Hintergrund in Reichweite: weit genug entfernt, dass jede echte Zeile gewinnt.
        final int none = -2 * (w + h) - 2;
        int[] last = new int[w];
        Arrays.fill(last, i0, i1, outsideBg ? -1 : none);
        for (int j = 0; j < h; j++) {
            for (int i = i0, p = j * w + i0; i < i1; i++, p++) {
                if (fg[p] == invert) {
                    last[i] = j;
                }
                sq[p] = j - last[i];
            }
        }
        int[] next = last;
        Arrays.fill(next, i0, i1, outsideBg ? h : Integer.MAX_VALUE / 2);
        for (int j = h - 1; j >= 0; j--) {
            for (int i = i0, p = j * w + i0; i < i1; i++, p++) {
                if (fg[p] == invert) {
                    next[i] = j;
                }
                float up = sq[p];
                int down = next[i] - j;
                boolean upWins = up <= down;
                float dy = upWins ? up : down;
                boolean found = dy <= h;
                sq[p] = found ? dy * dy : Float.POSITIVE_INFINITY;
                if (nearRow != null) {
                    nearRow[p] = !found ? -1 : upWins ? j - (int) up : next[i];
                }
            }
        }
    }

    /** Zeilenschritt: untere Einhüllende der Parabeln je Zeile, für die Zeilen [j0, j1). */
    private static void rows(int w, int j0, int j1, boolean outsideBg, float[] sq, int[] nearRow, int[] feature) {
        int cap = w + 2;
        int[] pos = new int[cap];
        double[] hgt = new double[cap];
        int[] v = new int[cap];
        double[] z = new double[cap + 1];
        for (int j = j0; j < j1; j++) {
            int row = j * w;
            int m = 0;
            if (outsideBg) {
                pos[m] = -1;
                hgt[m++] = 0;
            }
            for (int i = 0; i < w; i++) {
                float s = sq[row + i];
                if (s != Float.POSITIVE_INFINITY) {
                    pos[m] = i;
                    hgt[m++] = s;
                }
            }
            if (outsideBg) {
                pos[m] = w;
                hgt[m++] = 0;
            }
            if (m == 0) {
                if (feature != null) {
                    Arrays.fill(feature, row, row + w, -1);
                }
                continue;
            }
            envelope(pos, hgt, m, v, z);
            int site = 0;
            for (int x = 0; x < w; x++) {
                while (z[site + 1] < x) {
                    site++;
                }
                int q = v[site];
                double dx = x - pos[q];
                sq[row + x] = (float) (dx * dx + hgt[q]);
                if (feature != null) {
                    feature[row + x] = nearRow[row + pos[q]] * w + pos[q];
                }
            }
        }
    }

    /**
     * Baut die untere Einhüllende der Parabeln (pos[q], hgt[q]) auf: {@code v[0..k]}
     * sind die beteiligten Stellen, {@code z[s]..z[s+1]} der Bereich, in dem
     * Parabel {@code v[s]} minimal ist.
     */
    private static void envelope(int[] pos, double[] hgt, int m, int[] v, double[] z) {
        int k = 0;
        v[0] = 0;
        z[0] = Double.NEGATIVE_INFINITY;
        z[1] = Double.POSITIVE_INFINITY;
        for (int q = 1; q < m; q++) {
            double fq = hgt[q] + (double) pos[q] * pos[q];
            double s = intersect(pos, hgt, v[k], q, fq);
            while (s <= z[k]) {
                k--;
                s = intersect(pos, hgt, v[k], q, fq);
            }
            k++;
            v[k] = q;
            z[k] = s;
            z[k + 1] = Double.POSITIVE_INFINITY;
        }
    }

    /** Schnittstelle der Parabeln r und q (Stellen streng aufsteigend, also endlich). */
    private static double intersect(int[] pos, double[] hgt, int r, int q, double fq) {
        return (fq - (hgt[r] + (double) pos[r] * pos[r])) / (2.0 * (pos[q] - pos[r]));
    }
}
