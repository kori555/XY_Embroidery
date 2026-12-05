package stick.stitch;

import java.util.Arrays;

/**
 * Eine zusammenhängende Folge von Nadelpunkten (mm) mit ihrer {@link Kind}.
 *
 * <p>Das ist die Einheit, die jeder Stichgenerator zurückgibt: ein durchgehender
 * Faden, jeder Punkt ein Einstich. Zwischen zwei aufeinanderfolgenden Punkten wird
 * genäht — es gibt hier keine Sprünge.</p>
 */
public final class StitchPath {

    private double[] xs;
    private double[] ys;
    private byte[] kinds;
    private int n;

    public StitchPath() {
        this(64);
    }

    public StitchPath(int capacity) {
        int c = Math.max(4, capacity);
        xs = new double[c];
        ys = new double[c];
        kinds = new byte[c];
    }

    public void add(double x, double y, byte kind) {
        if (n == xs.length) {
            int cap = n * 2;
            xs = Arrays.copyOf(xs, cap);
            ys = Arrays.copyOf(ys, cap);
            kinds = Arrays.copyOf(kinds, cap);
        }
        xs[n] = x;
        ys[n] = y;
        kinds[n] = kind;
        n++;
    }

    /**
     * Hängt {@code other} an. Ist dessen erster Punkt identisch mit dem letzten
     * Punkt hier (Abstand unter 1 µm), wird er nicht doppelt eingestochen.
     */
    public void append(StitchPath other) {
        for (int i = 0; i < other.n; i++) {
            if (i == 0 && n > 0 && Math.abs(other.xs[0] - xs[n - 1]) < 1e-3
                    && Math.abs(other.ys[0] - ys[n - 1]) < 1e-3) {
                continue;
            }
            add(other.xs[i], other.ys[i], other.kinds[i]);
        }
    }

    public int size() {
        return n;
    }

    public boolean isEmpty() {
        return n == 0;
    }

    public double x(int i) {
        return xs[i];
    }

    public double y(int i) {
        return ys[i];
    }

    public byte kind(int i) {
        return kinds[i];
    }

    public double lastX() {
        return xs[n - 1];
    }

    public double lastY() {
        return ys[n - 1];
    }

    public void setKind(int i, byte kind) {
        kinds[i] = kind;
    }

    public void removeLast() {
        if (n > 0) {
            n--;
        }
    }

    /** Dreht die Stichfolge um (in place). */
    public void reverse() {
        for (int i = 0, j = n - 1; i < j; i++, j--) {
            double tx = xs[i];
            xs[i] = xs[j];
            xs[j] = tx;
            double ty = ys[i];
            ys[i] = ys[j];
            ys[j] = ty;
            byte tk = kinds[i];
            kinds[i] = kinds[j];
            kinds[j] = tk;
        }
    }

    /** Größte Tschebyschew-Distanz zwischen zwei aufeinanderfolgenden Punkten (mm). */
    public double maxChebyshev() {
        double m = 0;
        for (int i = 1; i < n; i++) {
            m = Math.max(m, Math.max(Math.abs(xs[i] - xs[i - 1]), Math.abs(ys[i] - ys[i - 1])));
        }
        return m;
    }

    /** Fadenlänge in mm. */
    public double length() {
        double len = 0;
        for (int i = 1; i < n; i++) {
            len += Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
        }
        return len;
    }

    /** Fadenlänge der Strecken, deren Zielpunkt die Art {@code kind} trägt. */
    public double length(byte kind) {
        double len = 0;
        for (int i = 1; i < n; i++) {
            if (kinds[i] == kind) {
                len += Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
            }
        }
        return len;
    }

    public StitchPath copy() {
        StitchPath p = new StitchPath(n);
        System.arraycopy(xs, 0, p.xs, 0, n);
        System.arraycopy(ys, 0, p.ys, 0, n);
        System.arraycopy(kinds, 0, p.kinds, 0, n);
        p.n = n;
        return p;
    }

    @Override
    public String toString() {
        return "StitchPath[" + n + " Punkte, " + String.format(java.util.Locale.ROOT, "%.1f", length()) + " mm]";
    }
}
