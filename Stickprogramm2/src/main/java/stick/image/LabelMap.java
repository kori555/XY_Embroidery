package stick.image;

import stick.raster.Grid;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/**
 * Das Ergebnis der Bildanalyse: eine Garnfarbe je Arbeitspixel.
 *
 * <p>Eine Beschriftung statt einer Maske je Farbe garantiert eine Zerlegung ohne Überlappung;
 * Masken entstehen erst auf Anfrage. Beschriftung 0 hat die meisten Pixel (wird zuerst, also
 * zuunterst gestickt), −1 heißt „nicht sticken".</p>
 */
public final class LabelMap {

    public final int w;
    public final int h;
    public final Grid grid;
    /** Beschriftung je Pixel (zeilenweise), −1 = nicht sticken. Nur lesen. */
    public final int[] labels;
    private final int[] rgb;
    private final int[] pixels;
    /** Inseln je Farbe, erst auf Anfrage gezählt (idempotent, daher ohne Sperre). */
    private volatile int[] islands;

    private LabelMap(Grid grid, int[] labels, int[] rgb, int[] pixels) {
        this.w = grid.w;
        this.h = grid.h;
        this.grid = grid;
        this.labels = labels;
        this.rgb = rgb;
        this.pixels = pixels;
    }

    /**
     * Baut eine Beschriftung aus beliebigen Werten (−1 oder 0 … rgb.length−1): leere Farben
     * fallen weg, die übrigen werden nach Pixelzahl absteigend umnummeriert (Gleichstand: alte
     * Reihenfolge). Übernimmt {@code labels} (wird umgeschrieben).
     *
     * @param rgb Farbe je alter Beschriftung (0xRRGGBB)
     */
    public static LabelMap of(Grid grid, int[] labels, int[] rgb) {
        if (labels.length != grid.size()) {
            throw new IllegalArgumentException("Beschriftung " + labels.length + " passt nicht zu " + grid);
        }
        int k = rgb.length;
        int[] count = new int[k];
        for (int l : labels) {
            if (l >= k || l < -1) {
                throw new IllegalArgumentException("Beschriftung " + l + " ohne Farbe (" + k + " Farben)");
            }
            if (l >= 0) {
                count[l]++;
            }
        }
        long[] order = new long[k];
        int used = 0;
        for (int l = 0; l < k; l++) {
            if (count[l] > 0) {
                // absteigend nach Pixeln, bei Gleichstand nach alter Nummer
                order[used++] = ((long) (Integer.MAX_VALUE - count[l]) << 32) | l;
            }
        }
        Arrays.sort(order, 0, used);
        int[] map = new int[k];
        Arrays.fill(map, -1);
        int[] newRgb = new int[used];
        int[] newCount = new int[used];
        for (int i = 0; i < used; i++) {
            int old = (int) order[i];
            map[old] = i;
            newRgb[i] = rgb[old] & 0xFFFFFF;
            newCount[i] = count[old];
        }
        for (int p = 0; p < labels.length; p++) {
            if (labels[p] >= 0) {
                labels[p] = map[labels[p]];
            }
        }
        return new LabelMap(grid, labels, newRgb, newCount);
    }

    /** Anzahl der Farben. */
    public int count() {
        return rgb.length;
    }

    /** Garnfarbe 0xRRGGBB. */
    public int rgb(int label) {
        return rgb[label];
    }

    public int pixels(int label) {
        return pixels[label];
    }

    public double areaMm2(int label) {
        return pixels[label] / (grid.ppm * grid.ppm);
    }

    /** Zahl der Inseln (8-verbundene Flächen) einer Farbe. */
    public int islands(int label) {
        int[] is = islands;
        if (is == null) {
            is = new int[rgb.length];
            Components cc = Components.of(labels, w, h);
            for (int c = 0; c < cc.count; c++) {
                if (cc.value[c] >= 0) {
                    is[cc.value[c]]++;
                }
            }
            islands = is;
        }
        return is[label];
    }

    /** Alle Farben in Beschriftungsreihenfolge (Kopie). */
    public int[] palette() {
        return rgb.clone();
    }

    public boolean[] mask(int label) {
        boolean[] m = new boolean[labels.length];
        for (int p = 0; p < labels.length; p++) {
            m[p] = labels[p] == label;
        }
        return m;
    }

    /** Gestickte Pixel aller Farben. */
    public int stitchedPixels() {
        int s = 0;
        for (int c : pixels) {
            s += c;
        }
        return s;
    }

    /** Die Farbflächen auf transparentem Grund, in Arbeitsauflösung. */
    public BufferedImage preview() {
        int[] argb = new int[labels.length];
        for (int p = 0; p < labels.length; p++) {
            int l = labels[p];
            argb[p] = l < 0 ? 0 : 0xFF000000 | rgb[l];
        }
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, w, h, argb, 0, w);
        return img;
    }
}
