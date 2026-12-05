package stick.raster;

/**
 * Erosion und Dilatation mit einer Kreisscheibe, exakt über die euklidische
 * Distanztransformation statt über wiederholte 3×3-Schritte (die ergäben Achtecke).
 *
 * <p>Radien in Pixeln, gemessen von Pixelmitte zu Pixelmitte. Das Bildäußere zählt
 * beim Erodieren als Hintergrund und wächst beim Dilatieren nie hinein.</p>
 */
public final class Morph {

    private Morph() {
    }

    /** Behält die Pixel, deren Scheibe vom Radius r keine Hintergrundmitte enthält. */
    public static boolean[] erode(boolean[] mask, int w, int h, double radiusPx) {
        float[] sq = Edt.squared(mask, w, h, false, true);
        double r2 = radiusPx * radiusPx;
        boolean[] out = new boolean[w * h];
        Stripes.run(h, (long) w * h, (j0, j1) -> {
            for (int p = j0 * w; p < j1 * w; p++) {
                out[p] = mask[p] && sq[p] > r2;
            }
        });
        return out;
    }

    /** Alle Pixel mit einer Maskenmitte im Abstand ≤ r. */
    public static boolean[] dilate(boolean[] mask, int w, int h, double radiusPx) {
        return dilateInto(mask, null, w, h, radiusPx);
    }

    /**
     * Wie {@link #dilate}, wächst aber nur in {@code allowed} hinein (null = überall).
     * Der Abstand ist euklidisch, nicht entlang {@code allowed} gemessen — bei den
     * kleinen Überlappungsradien, für die das gedacht ist, macht das keinen
     * Unterschied.
     */
    public static boolean[] dilateInto(boolean[] mask, boolean[] allowed, int w, int h, double radiusPx) {
        float[] sq = Edt.squared(mask, w, h, true, false);
        double r2 = radiusPx * radiusPx;
        boolean[] out = new boolean[w * h];
        Stripes.run(h, (long) w * h, (j0, j1) -> {
            for (int p = j0 * w; p < j1 * w; p++) {
                out[p] = mask[p] || (sq[p] <= r2 && (allowed == null || allowed[p]));
            }
        });
        return out;
    }
}
