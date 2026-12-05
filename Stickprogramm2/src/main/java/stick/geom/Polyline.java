package stick.geom;

import java.util.Arrays;

/**
 * Ein Linienzug in Millimetern, als wachsendes Paar von {@code double}-Feldern.
 *
 * <p>Bewusst ohne Punktobjekte: Füllungen erzeugen Hunderttausende Stützpunkte,
 * und ein Objekt je Punkt kostet ein Vielfaches an Speicher und Zeit.</p>
 *
 * <p>{@link #closed} bedeutet: der letzte Punkt ist mit dem ersten verbunden. Der
 * erste Punkt wird dabei <em>nicht</em> am Ende wiederholt.</p>
 */
public final class Polyline {

    private double[] xs;
    private double[] ys;
    private int n;
    public boolean closed;

    public Polyline() {
        this(16);
    }

    public Polyline(int capacity) {
        xs = new double[Math.max(2, capacity)];
        ys = new double[Math.max(2, capacity)];
    }

    public static Polyline of(double... xy) {
        Polyline p = new Polyline(xy.length / 2);
        for (int i = 0; i + 1 < xy.length; i += 2) {
            p.add(xy[i], xy[i + 1]);
        }
        return p;
    }

    public void add(double x, double y) {
        if (n == xs.length) {
            int cap = n * 2;
            xs = Arrays.copyOf(xs, cap);
            ys = Arrays.copyOf(ys, cap);
        }
        xs[n] = x;
        ys[n] = y;
        n++;
    }

    /** Hängt alle Punkte von {@code other} an; mit {@code skipFirst} ohne dessen ersten Punkt. */
    public void addAll(Polyline other, boolean skipFirst) {
        for (int i = skipFirst ? 1 : 0; i < other.n; i++) {
            add(other.xs[i], other.ys[i]);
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

    public double lastX() {
        return xs[n - 1];
    }

    public double lastY() {
        return ys[n - 1];
    }

    public void set(int i, double x, double y) {
        xs[i] = x;
        ys[i] = y;
    }

    public void removeLast() {
        if (n > 0) {
            n--;
        }
    }

    public void clear() {
        n = 0;
    }

    /** Länge in mm; bei geschlossenen Zügen inklusive der Schlusskante. */
    public double length() {
        double len = 0;
        for (int i = 1; i < n; i++) {
            len += Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
        }
        if (closed && n > 2) {
            len += Math.hypot(xs[0] - xs[n - 1], ys[0] - ys[n - 1]);
        }
        return len;
    }

    /** Dreht die Laufrichtung um (in place). */
    public void reverse() {
        for (int i = 0, j = n - 1; i < j; i++, j--) {
            double tx = xs[i];
            xs[i] = xs[j];
            xs[j] = tx;
            double ty = ys[i];
            ys[i] = ys[j];
            ys[j] = ty;
        }
    }

    /**
     * Nur für geschlossene Züge: beginnt ab Index {@code start} (in place). Der
     * Umlauf bleibt derselbe, nur der Startpunkt wandert.
     */
    public void rotate(int start) {
        if (n == 0) {
            return;
        }
        int s = Math.floorMod(start, n);
        if (s == 0) {
            return;
        }
        double[] nx = new double[xs.length];
        double[] ny = new double[ys.length];
        for (int i = 0; i < n; i++) {
            nx[i] = xs[(s + i) % n];
            ny[i] = ys[(s + i) % n];
        }
        xs = nx;
        ys = ny;
    }

    public Polyline copy() {
        Polyline p = new Polyline(n);
        System.arraycopy(xs, 0, p.xs, 0, n);
        System.arraycopy(ys, 0, p.ys, 0, n);
        p.n = n;
        p.closed = closed;
        return p;
    }

    /** Index des Stützpunkts, der (x, y) am nächsten liegt; −1 bei leerem Zug. */
    public int nearestVertex(double x, double y) {
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            double dx = xs[i] - x;
            double dy = ys[i] - y;
            double d = dx * dx + dy * dy;
            if (d < bd) {
                bd = d;
                best = i;
            }
        }
        return best;
    }

    /** Begrenzungsrechteck {minX, minY, maxX, maxY}; bei leerem Zug lauter NaN. */
    public double[] bounds() {
        if (n == 0) {
            return new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        }
        double x0 = xs[0];
        double y0 = ys[0];
        double x1 = x0;
        double y1 = y0;
        for (int i = 1; i < n; i++) {
            x0 = Math.min(x0, xs[i]);
            y0 = Math.min(y0, ys[i]);
            x1 = Math.max(x1, xs[i]);
            y1 = Math.max(y1, ys[i]);
        }
        return new double[]{x0, y0, x1, y1};
    }

    @Override
    public String toString() {
        return "Polyline[" + n + (closed ? ", geschlossen" : "") + ", " + String.format(java.util.Locale.ROOT, "%.2f", length()) + " mm]";
    }
}
