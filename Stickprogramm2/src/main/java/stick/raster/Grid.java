package stick.raster;

/**
 * Lage und Auflösung eines Rasters in Millimetern.
 *
 * <p>Pixel (i, j) deckt [x0 + i/ppm, x0 + (i+1)/ppm) × [y0 + j/ppm, y0 + (j+1)/ppm)
 * ab, sein Mittelpunkt liegt bei (x0 + (i+0,5)/ppm, y0 + (j+0,5)/ppm). Der Ursprung
 * (x0, y0) erlaubt zugeschnittene Teilraster (etwa eine einzelne Insel), deren
 * Koordinaten trotzdem global bleiben. y zeigt nach unten, wie im Bild.</p>
 */
public final class Grid {

    public final int w;
    public final int h;
    /** Pixel je Millimeter. */
    public final double ppm;
    /** Lage der linken oberen Pixelecke in mm. */
    public final double x0;
    public final double y0;

    public Grid(int w, int h, double ppm) {
        this(w, h, ppm, 0, 0);
    }

    public Grid(int w, int h, double ppm, double x0, double y0) {
        if (w <= 0 || h <= 0 || !(ppm > 0)) {
            throw new IllegalArgumentException("Ungültiges Raster " + w + "×" + h + " bei " + ppm + " px/mm");
        }
        this.w = w;
        this.h = h;
        this.ppm = ppm;
        this.x0 = x0;
        this.y0 = y0;
    }

    /** Kantenlänge eines Pixels in mm. */
    public double mmPerPx() {
        return 1.0 / ppm;
    }

    public int size() {
        return w * h;
    }

    public double widthMm() {
        return w / ppm;
    }

    public double heightMm() {
        return h / ppm;
    }

    /** x-Koordinate (mm) der Pixelmitte in Spalte i. */
    public double cx(int i) {
        return x0 + (i + 0.5) / ppm;
    }

    /** y-Koordinate (mm) der Pixelmitte in Zeile j. */
    public double cy(int j) {
        return y0 + (j + 0.5) / ppm;
    }

    /** Spalte, in der x (mm) liegt; kann außerhalb [0, w) liegen. */
    public int col(double xMm) {
        return (int) Math.floor((xMm - x0) * ppm);
    }

    /** Zeile, in der y (mm) liegt; kann außerhalb [0, h) liegen. */
    public int row(double yMm) {
        return (int) Math.floor((yMm - y0) * ppm);
    }

    public boolean inside(int i, int j) {
        return i >= 0 && j >= 0 && i < w && j < h;
    }

    public int index(int i, int j) {
        return j * w + i;
    }

    /**
     * Teilraster ab Pixel (i0, j0) mit Größe cw × ch — gleiche Auflösung, globale
     * Koordinaten bleiben erhalten.
     */
    public Grid crop(int i0, int j0, int cw, int ch) {
        return new Grid(cw, ch, ppm, x0 + i0 / ppm, y0 + j0 / ppm);
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "Grid[%d×%d, %.3f px/mm, Ursprung %.2f/%.2f mm]", w, h, ppm, x0, y0);
    }
}
