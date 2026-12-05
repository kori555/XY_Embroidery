package stick.plan;

import java.util.Arrays;

/**
 * Die fertige Stichfolge des ganzen Musters, spaltenweise gespeichert.
 *
 * <p>Jeder Eintrag hat einen Befehl ({@link #STITCH}, {@link #JUMP}, {@link #TRIM},
 * {@link #COLOR_CHANGE}, {@link #END}), eine Lage in mm (y nach unten), die
 * {@link stick.stitch.Kind Art} des Punkts und die Farbebene. Bei TRIM und
 * COLOR_CHANGE steht die aktuelle Nadelposition in x/y; die Schreiber werten sie
 * nicht als Bewegung.</p>
 *
 * <p>Semantik für diese Maschine: STITCH und JUMP sind beide ein Einstich. JUMP
 * steht nur dort, wo eine Bewegung bewusst länger als die Maschinengrenze ist und
 * von Hand gekurbelt wird — am Dateianfang, nach einem Farbwechsel und nach einem
 * Schnitt (TRIM).</p>
 */
public final class StitchList {

    public static final byte STITCH = 0;
    public static final byte JUMP = 1;
    public static final byte TRIM = 2;
    public static final byte COLOR_CHANGE = 3;
    public static final byte END = 4;

    private double[] xs = new double[1024];
    private double[] ys = new double[1024];
    private byte[] cmds = new byte[1024];
    private byte[] kinds = new byte[1024];
    private int[] layers = new int[1024];
    private int n;

    public void add(byte cmd, double x, double y, byte kind, int layer) {
        if (n == xs.length) {
            int cap = n * 2;
            xs = Arrays.copyOf(xs, cap);
            ys = Arrays.copyOf(ys, cap);
            cmds = Arrays.copyOf(cmds, cap);
            kinds = Arrays.copyOf(kinds, cap);
            layers = Arrays.copyOf(layers, cap);
        }
        xs[n] = x;
        ys[n] = y;
        cmds[n] = cmd;
        kinds[n] = kind;
        layers[n] = layer;
        n++;
    }

    public void stitch(double x, double y, byte kind, int layer) {
        add(STITCH, x, y, kind, layer);
    }

    public int size() {
        return n;
    }

    public double x(int i) {
        return xs[i];
    }

    public double y(int i) {
        return ys[i];
    }

    public byte cmd(int i) {
        return cmds[i];
    }

    public byte kind(int i) {
        return kinds[i];
    }

    public int layer(int i) {
        return layers[i];
    }

    public void set(int i, double x, double y) {
        xs[i] = x;
        ys[i] = y;
    }

    public void setCmd(int i, byte cmd) {
        cmds[i] = cmd;
    }

    public void setKind(int i, byte kind) {
        kinds[i] = kind;
    }

    /** Ist der Eintrag ein Einstich (STITCH oder JUMP)? */
    public boolean isNeedle(int i) {
        return cmds[i] == STITCH || cmds[i] == JUMP;
    }

    /** Anzahl der Einstiche (STITCH + JUMP). */
    public int needleCount() {
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (isNeedle(i)) {
                c++;
            }
        }
        return c;
    }

    /** Rundet alle Lagen auf das 0,1-mm-Raster der Stickformate. */
    public void quantize() {
        for (int i = 0; i < n; i++) {
            xs[i] = Math.round(xs[i] * 10.0) / 10.0;
            ys[i] = Math.round(ys[i] * 10.0) / 10.0;
        }
    }

    /** Begrenzung {minX, minY, maxX, maxY} aller Einstiche in mm; NaN, wenn es keine gibt. */
    public double[] bounds() {
        double x0 = Double.POSITIVE_INFINITY;
        double y0 = Double.POSITIVE_INFINITY;
        double x1 = Double.NEGATIVE_INFINITY;
        double y1 = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            if (!isNeedle(i)) {
                continue;
            }
            x0 = Math.min(x0, xs[i]);
            y0 = Math.min(y0, ys[i]);
            x1 = Math.max(x1, xs[i]);
            y1 = Math.max(y1, ys[i]);
        }
        if (x0 > x1) {
            return new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        }
        return new double[]{x0, y0, x1, y1};
    }

    /** Neue Liste mit den Einträgen [from, to). */
    public StitchList slice(int from, int to) {
        StitchList s = new StitchList();
        for (int i = from; i < to; i++) {
            s.add(cmds[i], xs[i], ys[i], kinds[i], layers[i]);
        }
        return s;
    }

    public void removeLast() {
        if (n > 0) {
            n--;
        }
    }
}
