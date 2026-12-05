package stick.image;

/**
 * Farbrechnung für die Bildanalyse: sRGB → CIE-Lab (D65), Farbabstand ΔE*ab, Luma.
 *
 * <p>Die Analyse fasst Farben in 5-Bit-Fächern zusammen (32×32×32 = 32768 Fächer). Deren
 * Lab-Werte stehen einmal vorberechnet in einer Tabelle, damit keine Schleife je Pixel
 * {@code Math.pow}/{@code cbrt} rechnet oder Objekte anlegt. Der Rundungsfehler von höchstens
 * ±4 je Kanal ist für Garnfarben ohne Belang.</p>
 */
public final class ColorUtil {

    /** Ab diesem Alpha-Wert gilt ein Pixel als vorhanden; darunter wird nie gestickt. */
    public static final int ALPHA_MIN = 128;
    /** Anzahl der 5-Bit-Fächer. */
    public static final int BINS = 32768;

    /** Lab je Fach: {@code BIN_LAB[3 * bin + 0..2]}. */
    private static final float[] BIN_LAB = buildBinLab();

    private ColorUtil() {
    }

    /** Fach (0 … 32767) einer ARGB-Farbe: je Kanal die oberen 5 Bit. */
    public static int bin(int argb) {
        return ((argb >> 9) & 0x7C00) | ((argb >> 6) & 0x3E0) | ((argb >> 3) & 0x1F);
    }

    public static boolean opaque(int argb) {
        return (argb >>> 24) >= ALPHA_MIN;
    }

    /** Die vorberechnete Lab-Tabelle der Fächer (nicht verändern). */
    static float[] binLab() {
        return BIN_LAB;
    }

    /** Rec.-601-Luma 0 … 255 — für „hell oder dunkel" genügt das und passt zur Schwelle 0–255. */
    public static int luma(int rgb) {
        return (299 * ((rgb >> 16) & 0xFF) + 587 * ((rgb >> 8) & 0xFF) + 114 * (rgb & 0xFF)) / 1000;
    }

    /** sRGB (0xRRGGBB) nach Lab; schreibt L, a, b nach {@code out[0..2]}. */
    public static void rgbToLab(int rgb, double[] out) {
        double rl = linear(((rgb >> 16) & 0xFF) / 255.0);
        double gl = linear(((rgb >> 8) & 0xFF) / 255.0);
        double bl = linear((rgb & 0xFF) / 255.0);
        double fx = labF((0.4124564 * rl + 0.3575761 * gl + 0.1804375 * bl) / 0.95047);
        double fy = labF(0.2126729 * rl + 0.7151522 * gl + 0.0721750 * bl);
        double fz = labF((0.0193339 * rl + 0.1191920 * gl + 0.9503041 * bl) / 1.08883);
        out[0] = 116 * fy - 16;
        out[1] = 500 * (fx - fy);
        out[2] = 200 * (fy - fz);
    }

    public static double[] lab(int rgb) {
        double[] out = new double[3];
        rgbToLab(rgb, out);
        return out;
    }

    /** ΔE*ab zwischen zwei Lab-Tripeln an den Stellen {@code i} und {@code j}. */
    static double dist(double[] a, int i, double[] b, int j) {
        double dl = a[i] - b[j];
        double da = a[i + 1] - b[j + 1];
        double db = a[i + 2] - b[j + 2];
        return Math.sqrt(dl * dl + da * da + db * db);
    }

    public static double dist(double[] a, double[] b) {
        return dist(a, 0, b, 0);
    }

    /** ΔE zwischen einem Fach und einer Lab-Farbe. */
    static double binDist(int bin, double[] lab) {
        float[] t = BIN_LAB;
        double dl = t[3 * bin] - lab[0];
        double da = t[3 * bin + 1] - lab[1];
        double db = t[3 * bin + 2] - lab[2];
        return Math.sqrt(dl * dl + da * da + db * db);
    }

    /**
     * Abstand des Punkts x von der Strecke a–b (alle Lab, ab den angegebenen Stellen) und die
     * Lage t des Lotfußpunkts (0 = a, 1 = b, nicht begrenzt) in {@code tOut[0]}.
     */
    static double segDist(double[] x, int xi, double[] a, int ai, double[] b, int bi, double[] tOut) {
        double ux = b[bi] - a[ai];
        double uy = b[bi + 1] - a[ai + 1];
        double uz = b[bi + 2] - a[ai + 2];
        double vx = x[xi] - a[ai];
        double vy = x[xi + 1] - a[ai + 1];
        double vz = x[xi + 2] - a[ai + 2];
        double len2 = ux * ux + uy * uy + uz * uz;
        double t = len2 > 0 ? (vx * ux + vy * uy + vz * uz) / len2 : 0;
        tOut[0] = t;
        double tc = Math.max(0, Math.min(1, t));
        double dx = vx - tc * ux;
        double dy = vy - tc * uy;
        double dz = vz - tc * uz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** „#RRGGBB". */
    public static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    /** Repräsentative Farbe eines Fachs; die Enden 0 und 255 bleiben exakt, damit Weiß Weiß ist. */
    static int binRgb(int bin) {
        return (spread(bin >> 10) << 16) | (spread((bin >> 5) & 31) << 8) | spread(bin & 31);
    }

    private static int spread(int v5) {
        return (v5 * 255 + 15) / 31;
    }

    private static float[] buildBinLab() {
        float[] t = new float[3 * BINS];
        double[] lab = new double[3];
        for (int bin = 0; bin < BINS; bin++) {
            rgbToLab(binRgb(bin), lab);
            t[3 * bin] = (float) lab[0];
            t[3 * bin + 1] = (float) lab[1];
            t[3 * bin + 2] = (float) lab[2];
        }
        return t;
    }

    private static double linear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double labF(double t) {
        return t > 216.0 / 24389.0 ? Math.cbrt(t) : (841.0 / 108.0) * t + 4.0 / 29.0;
    }
}
