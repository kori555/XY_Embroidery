package stick.fill;

import stick.geom.Polyline;

/**
 * Ein geschlossener Ring: eine Isolinie des Randabstands einer Fläche, oder eine
 * Gratlinie (siehe {@link RingTree}), deren nicht gestickte Kanten {@link #segKeep}
 * markiert.
 *
 * <p>Die Stützpunkte liegen höchstens {@link #MAX_SEG_MM} auseinander, damit
 * Abstandsabfragen über die Punkte (statt über die Kanten) genau genug sind. Der
 * erste Punkt wird am Ende nicht wiederholt; {@code cum[i]} ist die Bogenlänge bis
 * Punkt i, {@code cum[n]} die Gesamtlänge. „Vorwärts" heißt: in der Reihenfolge der
 * Stützpunkte, so wie die Isolinie aus {@code MarchingSquares} kommt.</p>
 */
final class Ring {

    /** Längste Kante nach dem Verdichten. */
    private static final double MAX_SEG_MM = 0.25;
    /** Toleranz, mit der die Rasterstufen der Isolinie vorher vereinfacht werden. */
    private static final double SIMPLIFY_MM = 0.01;

    final int id;
    /**
     * Niveau k: Ringe liegen bei sdf = (k + ½)·Abstand, Gratlinien ({@link #extra})
     * bei (k + 1,1)·Abstand — zwischen Ring k und dem Grat, wo Ring k+1 fehlt.
     */
    final int level;
    /** Gratlinie statt Ring (siehe {@link RingTree}). */
    final boolean extra;
    /** Je Kante: wird sie gestickt? {@code null} = alle (geschlossener Ring). */
    final boolean[] segKeep;
    final double[] xs;
    final double[] ys;
    final int n;
    final double[] cum;
    final double len;

    private Ring(int id, int level, double[] xs, double[] ys, int n, boolean extra, boolean[] segKeep) {
        this.id = id;
        this.level = level;
        this.extra = extra;
        this.segKeep = segKeep;
        this.xs = xs;
        this.ys = ys;
        this.n = n;
        this.cum = new double[n + 1];
        for (int i = 1; i <= n; i++) {
            int a = i - 1;
            int b = i % n;
            cum[i] = cum[a] + Math.hypot(xs[b] - xs[a], ys[b] - ys[a]);
        }
        this.len = cum[n];
    }

    /**
     * Baut einen Ring aus einer Isolinie (auch offene Linien werden geschlossen).
     * Liefert {@code null} für entartete Linien.
     */
    static Ring of(int id, int level, Polyline line) {
        Polyline p = line.copy();
        p.closed = true;
        if (p.size() > 3) {
            p = stick.geom.Geo.rdp(p, SIMPLIFY_MM);
        }
        int m = p.size();
        if (m < 3) {
            return null;
        }
        double[] xs = new double[m * 2];
        double[] ys = new double[m * 2];
        int n = 0;
        for (int i = 0; i < m; i++) {
            double ax = p.x(i);
            double ay = p.y(i);
            double bx = p.x((i + 1) % m);
            double by = p.y((i + 1) % m);
            int pieces = Math.max(1, (int) Math.ceil(Math.hypot(bx - ax, by - ay) / MAX_SEG_MM));
            for (int k = 0; k < pieces; k++) {
                if (n == xs.length) {
                    xs = java.util.Arrays.copyOf(xs, n * 2);
                    ys = java.util.Arrays.copyOf(ys, n * 2);
                }
                double t = (double) k / pieces;
                xs[n] = ax + t * (bx - ax);
                ys[n] = ay + t * (by - ay);
                n++;
            }
        }
        Ring r = new Ring(id, level, xs, ys, n, false, null);
        return r.len > 1e-6 ? r : null;
    }

    /** Derselbe Linienzug unter neuer Nummer, als Gratlinie mit den gestickten Kanten {@code keep}. */
    Ring asExtra(int newId, boolean[] keep) {
        return new Ring(newId, level, xs, ys, n, true, keep);
    }

    /**
     * Gratlinien-Stück aus den Punkten [from, from + count] (umgebrochen) dieses
     * Rings. Liegen seine Enden höchstens {@code closeMm} auseinander, schließt es
     * eine nicht gestickte Kante (ein kurzer Sprung); sonst läuft es hin und zurück
     * — dann braucht es keinen langen Rückweg.
     */
    Ring run(int newId, int from, int count, double closeMm) {
        int m = count + 1;
        double ex = xs[(from + count) % n] - xs[from % n];
        double ey = ys[(from + count) % n] - ys[from % n];
        boolean hairpin = Math.hypot(ex, ey) <= closeMm;
        int total = hairpin ? m : 2 * m - 2;
        double[] rx = new double[total];
        double[] ry = new double[total];
        for (int k = 0; k < m; k++) {
            rx[k] = xs[(from + k) % n];
            ry[k] = ys[(from + k) % n];
        }
        for (int k = m; k < total; k++) {
            rx[k] = rx[2 * m - 2 - k];
            ry[k] = ry[2 * m - 2 - k];
        }
        boolean[] keep = null;
        if (hairpin) {
            keep = new boolean[total];
            java.util.Arrays.fill(keep, true);
            keep[total - 1] = false;
        }
        return new Ring(newId, level, rx, ry, total, true, keep);
    }

    /**
     * Ein Stichweg hin und zurück über den offenen Linienzug {@code path} (verdichtet auf
     * {@link #MAX_SEG_MM}), als Gratlinie ohne Lücken: für dünne Stellen, die kein Ring
     * erreicht ({@link RingTree}). {@code null} bei weniger als zwei Punkten.
     */
    static Ring spur(int id, int level, Polyline path) {
        int m = path.size();
        if (m < 2) {
            return null;
        }
        double[] fx = new double[16];
        double[] fy = new double[16];
        int f = 0;
        for (int i = 0; i + 1 < m; i++) {
            double ax = path.x(i);
            double ay = path.y(i);
            double bx = path.x(i + 1);
            double by = path.y(i + 1);
            int pieces = Math.max(1, (int) Math.ceil(Math.hypot(bx - ax, by - ay) / MAX_SEG_MM));
            for (int k = 0; k < pieces; k++) {
                if (f == fx.length) {
                    fx = java.util.Arrays.copyOf(fx, f * 2);
                    fy = java.util.Arrays.copyOf(fy, f * 2);
                }
                double t = (double) k / pieces;
                fx[f] = ax + t * (bx - ax);
                fy[f] = ay + t * (by - ay);
                f++;
            }
        }
        // Hin: Punkte 0 … f (mit dem Endpunkt), zurück: f−1 … 1; der Ring schließt bei 0.
        int total = 2 * f;
        double[] xs = new double[total];
        double[] ys = new double[total];
        System.arraycopy(fx, 0, xs, 0, f);
        System.arraycopy(fy, 0, ys, 0, f);
        xs[f] = path.lastX();
        ys[f] = path.lastY();
        for (int k = 1; k < f; k++) {
            xs[f + k] = fx[f - k];
            ys[f + k] = fy[f - k];
        }
        Ring r = new Ring(id, level, xs, ys, total, true, null);
        return r.len > 1e-6 ? r : null;
    }

    /** Hat der Ring Lücken (nur Teile einer Gratlinie werden gestickt)? */
    boolean hasGaps() {
        return segKeep != null;
    }

    /** Wird an Punkt v gestickt (eine anliegende Kante bleibt)? */
    boolean vertexKept(int v) {
        return segKeep == null || segKeep[v] || segKeep[(v + n - 1) % n];
    }

    /** Bogenposition in [0, len). */
    double wrap(double s) {
        double r = s % len;
        return r < 0 ? r + len : r;
    }

    /** Index i der Kante, auf der die Bogenposition s liegt: cum[i] ≤ s &lt; cum[i+1]. */
    int segment(double s) {
        double t = wrap(s);
        int lo = 0;
        int hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (cum[mid] <= t) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /** Punkt bei Bogenposition s (beliebig, wird umgebrochen) nach {@code out}. */
    void pointAt(double s, double[] out) {
        double t = wrap(s);
        int i = segment(t);
        int j = (i + 1) % n;
        double segLen = cum[i + 1] - cum[i];
        double f = segLen > 0 ? (t - cum[i]) / segLen : 0;
        out[0] = xs[i] + f * (xs[j] - xs[i]);
        out[1] = ys[i] + f * (ys[j] - ys[i]);
    }

    /**
     * Einheitstangente bei s in Vorwärtsrichtung, als Sehne über ±{@code win}: Die
     * Rasterstufen der Isolinie sollen die Richtung nicht bestimmen.
     */
    void tangent(double s, double win, double[] out) {
        double h = Math.min(win, len / 4);
        double[] a = new double[2];
        double[] b = new double[2];
        pointAt(s - h, a);
        pointAt(s + h, b);
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double l = Math.hypot(dx, dy);
        out[0] = l > 0 ? dx / l : 1;
        out[1] = l > 0 ? dy / l : 0;
    }

    /** Bogenposition des Kantenpunkts, der (x, y) am nächsten liegt (alle Kanten). */
    double nearestArc(double x, double y) {
        double best = Double.MAX_VALUE;
        double arc = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double dx = xs[j] - xs[i];
            double dy = ys[j] - ys[i];
            double l2 = dx * dx + dy * dy;
            double t = l2 > 0 ? ((x - xs[i]) * dx + (y - ys[i]) * dy) / l2 : 0;
            t = t < 0 ? 0 : Math.min(1, t);
            double px = xs[i] + t * dx - x;
            double py = ys[i] + t * dy - y;
            double d = px * px + py * py;
            if (d < best) {
                best = d;
                arc = cum[i] + t * (cum[i + 1] - cum[i]);
            }
        }
        return wrap(arc);
    }

    /**
     * Hängt den Bogen ab Position s0 über die Länge d in Richtung dir (+1 vorwärts,
     * −1 rückwärts) an {@code out} an: Anfangspunkt, alle Stützpunkte dazwischen,
     * Endpunkt. d darf höchstens {@link #len} sein.
     */
    void appendArc(Polyline out, double s0, int dir, double d) {
        double[] q = new double[2];
        double start = wrap(s0);
        pointAt(start, q);
        out.add(q[0], q[1]);
        double eps = 1e-9;
        int i = segment(start);
        if (dir > 0) {
            for (int idx = i + 1; idx <= i + n; idx++) {
                double a = idx <= n ? cum[idx] : cum[idx - n] + len;
                if (a - start >= d - eps) {
                    break;
                }
                int v = idx % n;
                out.add(xs[v], ys[v]);
            }
        } else {
            int first = cum[i] >= start - eps ? i - 1 : i;
            for (int idx = first; idx > first - n; idx--) {
                double a = idx >= 0 ? cum[idx] : cum[idx + n] - len;
                if (start - a >= d - eps) {
                    break;
                }
                int v = Math.floorMod(idx, n);
                out.add(xs[v], ys[v]);
            }
        }
        pointAt(start + dir * d, q);
        out.add(q[0], q[1]);
    }
}
