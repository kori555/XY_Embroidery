package stick.raster;

/**
 * Ein Skalarfeld auf einem {@link Grid}: ein Wert je Pixelmitte.
 *
 * <p>{@link #sample} interpoliert bilinear zwischen den Pixelmitten und nimmt
 * <b>globale</b> Millimeterkoordinaten entgegen. Außerhalb des Rasters wird der
 * Randwert fortgesetzt.</p>
 */
public final class FloatField {

    public final Grid grid;
    public final float[] v;

    public FloatField(Grid grid) {
        this(grid, new float[grid.size()]);
    }

    public FloatField(Grid grid, float[] values) {
        if (values.length != grid.size()) {
            throw new IllegalArgumentException("Feldgröße " + values.length + " passt nicht zu " + grid);
        }
        this.grid = grid;
        this.v = values;
    }

    public float get(int i, int j) {
        return v[j * grid.w + i];
    }

    public void set(int i, int j, float value) {
        v[j * grid.w + i] = value;
    }

    /** Bilinear interpolierter Wert an (x, y) in mm. */
    public double sample(double xMm, double yMm) {
        Grid g = grid;
        double fx = (xMm - g.x0) * g.ppm - 0.5;
        double fy = (yMm - g.y0) * g.ppm - 0.5;
        if (fx < 0) {
            fx = 0;
        } else if (fx > g.w - 1) {
            fx = g.w - 1;
        }
        if (fy < 0) {
            fy = 0;
        } else if (fy > g.h - 1) {
            fy = g.h - 1;
        }
        int i = (int) fx;
        int j = (int) fy;
        if (i >= g.w - 1) {
            i = g.w - 2;
        }
        if (j >= g.h - 1) {
            j = g.h - 2;
        }
        if (i < 0 || j < 0) {
            // Raster mit nur einer Spalte oder Zeile: nächster Wert.
            int ci = Math.max(0, Math.min(g.w - 1, (int) Math.round(fx)));
            int cj = Math.max(0, Math.min(g.h - 1, (int) Math.round(fy)));
            return v[cj * g.w + ci];
        }
        double tx = fx - i;
        double ty = fy - j;
        int k = j * g.w + i;
        double a = v[k];
        double b = v[k + 1];
        double c = v[k + g.w];
        double d = v[k + g.w + 1];
        return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty;
    }

    public float max() {
        float m = Float.NEGATIVE_INFINITY;
        for (float f : v) {
            if (f > m) {
                m = f;
            }
        }
        return m;
    }
}
