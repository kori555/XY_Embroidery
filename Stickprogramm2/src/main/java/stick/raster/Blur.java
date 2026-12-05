package stick.raster;

/**
 * Separierbarer Gauß-Weichzeichner auf {@code float}-Feldern.
 *
 * <p>Am Bildrand wird der Randwert fortgesetzt, damit ein Distanzfeld dort nicht
 * künstlich zur Null gezogen wird. Große Felder werden in Zeilenstreifen parallel
 * gerechnet ({@link Stripes}).</p>
 */
public final class Blur {

    private Blur() {
    }

    /** Geglättete Kopie; {@code sigmaPx <= 0} liefert eine unveränderte Kopie. */
    public static float[] gaussian(float[] src, int w, int h, double sigmaPx) {
        float[] out = src.clone();
        gaussianInPlace(out, w, h, sigmaPx);
        return out;
    }

    /** Glättet {@code v} an Ort und Stelle (Sigma in Pixeln, Radius 3σ). */
    public static void gaussianInPlace(float[] v, int w, int h, double sigmaPx) {
        if (v.length != w * h) {
            throw new IllegalArgumentException("Feld " + v.length + " passt nicht zu " + w + "×" + h);
        }
        if (!(sigmaPx > 0)) {
            return;
        }
        float[] k = kernel(sigmaPx);
        int r = k.length - 1;
        float[] tmp = new float[w * h];
        long pixels = (long) w * h;
        Stripes.run(h, pixels, (j0, j1) -> horizontal(v, tmp, w, j0, j1, k, r));
        Stripes.run(h, pixels, (j0, j1) -> vertical(tmp, v, w, h, j0, j1, k, r));
    }

    /** Halber Kern k[0..r] (k[0] = Mitte), normiert auf Summe 1. */
    private static float[] kernel(double sigma) {
        int r = Math.max(1, (int) Math.ceil(3 * sigma));
        double[] g = new double[r + 1];
        double sum = 0;
        for (int i = 0; i <= r; i++) {
            g[i] = Math.exp(-(double) i * i / (2 * sigma * sigma));
            sum += i == 0 ? g[i] : 2 * g[i];
        }
        float[] k = new float[r + 1];
        for (int i = 0; i <= r; i++) {
            k[i] = (float) (g[i] / sum);
        }
        return k;
    }

    private static void horizontal(float[] src, float[] dst, int w, int j0, int j1, float[] k, int r) {
        float[] pad = new float[w + 2 * r];
        for (int j = j0; j < j1; j++) {
            int row = j * w;
            System.arraycopy(src, row, pad, r, w);
            for (int i = 0; i < r; i++) {
                pad[i] = src[row];
                pad[r + w + i] = src[row + w - 1];
            }
            for (int i = 0; i < w; i++) {
                int c = i + r;
                float s = k[0] * pad[c];
                for (int t = 1; t <= r; t++) {
                    s += k[t] * (pad[c - t] + pad[c + t]);
                }
                dst[row + i] = s;
            }
        }
    }

    /** Zeile für Zeile aufsummiert, damit der innere Lauf linear durch den Speicher geht. */
    private static void vertical(float[] src, float[] dst, int w, int h, int j0, int j1, float[] k, int r) {
        float[] acc = new float[w];
        for (int j = j0; j < j1; j++) {
            int c = j * w;
            float k0 = k[0];
            for (int i = 0; i < w; i++) {
                acc[i] = k0 * src[c + i];
            }
            for (int t = 1; t <= r; t++) {
                int up = Math.max(0, j - t) * w;
                int dn = Math.min(h - 1, j + t) * w;
                float kt = k[t];
                for (int i = 0; i < w; i++) {
                    acc[i] += kt * (src[up + i] + src[dn + i]);
                }
            }
            System.arraycopy(acc, 0, dst, c, w);
        }
    }
}
