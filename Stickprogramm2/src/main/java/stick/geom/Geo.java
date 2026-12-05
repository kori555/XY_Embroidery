package stick.geom;

/**
 * Geometrische Grundfunktionen auf {@link Polyline}s (mm, y nach unten).
 *
 * <p>Alles ohne Punktobjekte und ohne Rekursion: Füllungen rufen diese Funktionen
 * für Hunderttausende Stützpunkte auf, und ein tief verschachteltes RDP würde bei
 * langen Konturen den Stack sprengen.</p>
 *
 * <p>Geschlossene Züge ({@link Polyline#closed}) zählen ihre Schlusskante überall
 * mit; Bogenlängen laufen dann bis zur Rückkehr zum ersten Punkt.</p>
 */
public final class Geo {

    private Geo() {
    }

    /** Euklidischer Abstand. */
    public static double dist(double ax, double ay, double bx, double by) {
        return Math.hypot(bx - ax, by - ay);
    }

    /** Tschebyschew-Abstand max(|dx|, |dy|) — die Fahrzeit des Rahmens. */
    public static double cheb(double ax, double ay, double bx, double by) {
        return Math.max(Math.abs(bx - ax), Math.abs(by - ay));
    }

    /** Parameter t ∈ [0, 1] des Punkts der Strecke ab, der p am nächsten liegt. */
    public static double projectOnSegment(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double l2 = dx * dx + dy * dy;
        if (l2 <= 0) {
            return 0;
        }
        double t = ((px - ax) * dx + (py - ay) * dy) / l2;
        return t < 0 ? 0 : Math.min(1, t);
    }

    /** Quadrat des Abstands von p zur Strecke ab. */
    public static double distSqToSegment(double px, double py, double ax, double ay, double bx, double by) {
        double t = projectOnSegment(px, py, ax, ay, bx, by);
        double qx = ax + t * (bx - ax) - px;
        double qy = ay + t * (by - ay) - py;
        return qx * qx + qy * qy;
    }

    public static double distToSegment(double px, double py, double ax, double ay, double bx, double by) {
        return Math.sqrt(distSqToSegment(px, py, ax, ay, bx, by));
    }

    /**
     * Kumulierte Bogenlänge je Stützpunkt: {@code cum[i]} = Länge bis Punkt i. Bei
     * geschlossenen Zügen ein Eintrag mehr: {@code cum[n]} = Gesamtlänge inklusive
     * Schlusskante (Rückkehr zu Punkt 0).
     */
    public static double[] arcLengths(Polyline p) {
        int n = p.size();
        boolean wrap = p.closed && n > 1;
        double[] cum = new double[wrap ? n + 1 : Math.max(n, 1)];
        for (int i = 1; i < n; i++) {
            cum[i] = cum[i - 1] + dist(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
        }
        if (wrap) {
            cum[n] = cum[n - 1] + dist(p.x(n - 1), p.y(n - 1), p.x(0), p.y(0));
        }
        return cum;
    }

    /**
     * Punkt bei Bogenlänge {@code s} (geklemmt auf [0, Gesamtlänge]) nach
     * {@code out[0..1]}. {@code cum} stammt aus {@link #arcLengths}; gesucht wird
     * binär, damit viele Abfragen auf langen Zügen billig bleiben.
     */
    public static void pointAt(Polyline p, double[] cum, double s, double[] out) {
        int n = p.size();
        int last = cum.length - 1;
        if (n == 0) {
            out[0] = Double.NaN;
            out[1] = Double.NaN;
            return;
        }
        if (s <= 0 || last == 0) {
            out[0] = p.x(0);
            out[1] = p.y(0);
            return;
        }
        if (s >= cum[last]) {
            int k = last % n;
            out[0] = p.x(k);
            out[1] = p.y(k);
            return;
        }
        int lo = 0;
        int hi = last;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (cum[mid] <= s) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        double seg = cum[hi] - cum[lo];
        double t = seg > 0 ? (s - cum[lo]) / seg : 0;
        int b = hi % n;
        out[0] = p.x(lo) + t * (p.x(b) - p.x(lo));
        out[1] = p.y(lo) + t * (p.y(b) - p.y(lo));
    }

    /**
     * Nächster Punkt des Zugs zu (x, y): {x, y, Bogenlänge dort, Abstand}. Bei
     * leerem Zug lauter NaN.
     */
    public static double[] nearest(Polyline p, double x, double y) {
        int n = p.size();
        if (n == 0) {
            return new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        }
        double[] best = {p.x(0), p.y(0), 0, dist(x, y, p.x(0), p.y(0))};
        double bestSq = best[3] * best[3];
        int segs = p.closed && n > 1 ? n : n - 1;
        double arc = 0;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            double ax = p.x(i);
            double ay = p.y(i);
            double bx = p.x(j);
            double by = p.y(j);
            double t = projectOnSegment(x, y, ax, ay, bx, by);
            double qx = ax + t * (bx - ax);
            double qy = ay + t * (by - ay);
            double d2 = (qx - x) * (qx - x) + (qy - y) * (qy - y);
            double len = dist(ax, ay, bx, by);
            if (d2 < bestSq) {
                bestSq = d2;
                best[0] = qx;
                best[1] = qy;
                best[2] = arc + t * len;
            }
            arc += len;
        }
        best[3] = Math.sqrt(bestSq);
        return best;
    }

    /**
     * Teilstück zwischen den Bogenlängen s0 und s1 als offener Zug. Offene Züge:
     * geklemmt, s0 ≤ s1 verlangt. Geschlossene Züge: ab s0 (modulo Umfang) vorwärts
     * um min(s1 − s0, Umfang), über den Startpunkt hinweg.
     */
    public static Polyline slice(Polyline p, double[] cum, double s0, double s1) {
        int n = p.size();
        int last = cum.length - 1;
        double total = cum[last];
        Polyline out = new Polyline();
        if (n == 0) {
            return out;
        }
        double[] q = new double[2];
        if (!(p.closed && n > 1)) {
            double a = Math.max(0, Math.min(total, s0));
            double b = Math.max(a, Math.min(total, s1));
            pointAt(p, cum, a, q);
            out.add(q[0], q[1]);
            for (int i = 0; i <= last; i++) {
                if (cum[i] > a && cum[i] < b) {
                    out.add(p.x(i), p.y(i));
                }
            }
            pointAt(p, cum, b, q);
            out.add(q[0], q[1]);
            return out;
        }
        if (total <= 0) {
            out.add(p.x(0), p.y(0));
            return out;
        }
        double a = s0 - Math.floor(s0 / total) * total;
        double len = Math.max(0, Math.min(total, s1 - s0));
        pointAt(p, cum, a, q);
        out.add(q[0], q[1]);
        double end = a + len;
        // Stützpunkte auf bis zu zwei Umläufen durchgehen (Überlauf über den Startpunkt).
        for (int lap = 0; lap < 2; lap++) {
            for (int i = 0; i < last; i++) {
                double s = cum[i] + lap * total;
                if (s > a && s < end) {
                    out.add(p.x(i), p.y(i));
                }
            }
        }
        pointAt(p, cum, end > total ? end - total : end, q);
        out.add(q[0], q[1]);
        return out;
    }

    /**
     * Douglas-Peucker-Vereinfachung mit Toleranz {@code tol} (mm), iterativ über
     * einen Stapel. Endpunkte bleiben; geschlossene Züge bleiben geschlossen und
     * werden am Startpunkt und dem davon entferntesten Punkt aufgeteilt.
     */
    public static Polyline rdp(Polyline p, double tol) {
        int n = p.size();
        boolean wrap = p.closed && n > 2;
        if (n < 3) {
            return p.copy();
        }
        int m = wrap ? n + 1 : n;
        boolean[] keep = new boolean[m];
        int[] stack = new int[2 * m];
        int sp = 0;
        keep[0] = true;
        keep[m - 1] = true;
        if (wrap) {
            int far = 0;
            double fd = -1;
            for (int i = 1; i < n; i++) {
                double d = dist(p.x(0), p.y(0), p.x(i), p.y(i));
                if (d > fd) {
                    fd = d;
                    far = i;
                }
            }
            keep[far] = true;
            stack[sp++] = 0;
            stack[sp++] = far;
            stack[sp++] = far;
            stack[sp++] = m - 1;
        } else {
            stack[sp++] = 0;
            stack[sp++] = m - 1;
        }
        double tol2 = tol * tol;
        while (sp > 0) {
            int hi = stack[--sp];
            int lo = stack[--sp];
            double ax = p.x(lo % n);
            double ay = p.y(lo % n);
            double bx = p.x(hi % n);
            double by = p.y(hi % n);
            int idx = -1;
            double md = tol2;
            for (int i = lo + 1; i < hi; i++) {
                double d = distSqToSegment(p.x(i), p.y(i), ax, ay, bx, by);
                if (d > md) {
                    md = d;
                    idx = i;
                }
            }
            if (idx >= 0) {
                keep[idx] = true;
                stack[sp++] = lo;
                stack[sp++] = idx;
                stack[sp++] = idx;
                stack[sp++] = hi;
            }
        }
        Polyline out = new Polyline();
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                out.add(p.x(i), p.y(i));
            }
        }
        out.closed = wrap;
        return out;
    }

    /**
     * Chaikin-Eckenschnitt ({@code iterations}-mal, je Kante die Punkte bei ¼ und ¾).
     * Offene Züge behalten ihre Endpunkte exakt; geschlossene bleiben geschlossen.
     */
    public static Polyline chaikin(Polyline p, int iterations) {
        Polyline cur = p;
        for (int it = 0; it < iterations; it++) {
            int n = cur.size();
            if (n < 3) {
                break;
            }
            boolean wrap = cur.closed;
            Polyline next = new Polyline(2 * n + 2);
            int segs = wrap ? n : n - 1;
            if (!wrap) {
                next.add(cur.x(0), cur.y(0));
            }
            for (int i = 0; i < segs; i++) {
                int j = (i + 1) % n;
                double ax = cur.x(i);
                double ay = cur.y(i);
                double bx = cur.x(j);
                double by = cur.y(j);
                next.add(0.75 * ax + 0.25 * bx, 0.75 * ay + 0.25 * by);
                next.add(0.25 * ax + 0.75 * bx, 0.25 * ay + 0.75 * by);
            }
            if (!wrap) {
                next.add(cur.lastX(), cur.lastY());
            }
            next.closed = wrap;
            cur = next;
        }
        return cur == p ? p.copy() : cur;
    }

    /**
     * Gleich lange Bogenstücke: {@code n = ceil(Länge / maxLen)} Stücke, also n + 1
     * Punkte, erster und letzter Punkt exakt. Geschlossene Züge werden einmal
     * umrundet; das Ergebnis ist offen und endet wieder am Startpunkt.
     */
    public static Polyline resampleEven(Polyline p, double maxLen) {
        int n = p.size();
        if (n < 2) {
            return p.copy();
        }
        double[] cum = arcLengths(p);
        double total = cum[cum.length - 1];
        int pieces = Math.max(1, (int) Math.ceil(total / maxLen - 1e-9));
        Polyline out = new Polyline(pieces + 1);
        double[] q = new double[2];
        out.add(p.x(0), p.y(0));
        for (int k = 1; k < pieces; k++) {
            pointAt(p, cum, total * k / pieces, q);
            out.add(q[0], q[1]);
        }
        int endIdx = (cum.length - 1) % n;
        out.add(p.x(endIdx), p.y(endIdx));
        return out;
    }

    /** Fügt Zwischenpunkte ein, sodass keine Kante länger als {@code maxLen} ist; Stützpunkte bleiben. */
    public static Polyline densify(Polyline p, double maxLen) {
        int n = p.size();
        Polyline out = new Polyline(n * 2);
        if (n == 0) {
            return out;
        }
        boolean wrap = p.closed && n > 1;
        int segs = wrap ? n : n - 1;
        out.add(p.x(0), p.y(0));
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            double ax = p.x(i);
            double ay = p.y(i);
            double bx = p.x(j);
            double by = p.y(j);
            int k = Math.max(1, (int) Math.ceil(dist(ax, ay, bx, by) / maxLen - 1e-9));
            int stop = wrap && j == 0 ? k - 1 : k;
            for (int s = 1; s <= stop; s++) {
                double t = (double) s / k;
                out.add(ax + t * (bx - ax), ay + t * (by - ay));
            }
        }
        out.closed = wrap;
        return out;
    }

    /** Schneiden (oder berühren) sich die Strecken ab und cd? */
    public static boolean segmentsIntersect(double ax, double ay, double bx, double by,
                                            double cx, double cy, double dx, double dy) {
        double d1 = cross(cx, cy, dx, dy, ax, ay);
        double d2 = cross(cx, cy, dx, dy, bx, by);
        double d3 = cross(ax, ay, bx, by, cx, cy);
        double d4 = cross(ax, ay, bx, by, dx, dy);
        if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) {
            return true;
        }
        return (d1 == 0 && onBox(cx, cy, dx, dy, ax, ay)) || (d2 == 0 && onBox(cx, cy, dx, dy, bx, by))
                || (d3 == 0 && onBox(ax, ay, bx, by, cx, cy)) || (d4 == 0 && onBox(ax, ay, bx, by, dx, dy));
    }

    /** Schneidet der Zug (inklusive Schlusskante) die Strecke ab? */
    public static boolean intersects(Polyline p, double ax, double ay, double bx, double by) {
        int n = p.size();
        int segs = p.closed && n > 2 ? n : n - 1;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            if (segmentsIntersect(p.x(i), p.y(i), p.x(j), p.y(j), ax, ay, bx, by)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Vorzeichenbehaftete Fläche (Gaußsche Trapezformel), den Zug als geschlossen
     * betrachtet. Positiv, wenn er auf dem Bildschirm (y nach unten) im
     * Uhrzeigersinn läuft.
     */
    public static double signedArea(Polyline p) {
        int n = p.size();
        double a = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            a += p.x(i) * p.y(j) - p.x(j) * p.y(i);
        }
        return 0.5 * a;
    }

    /** Liegt (x, y) im Innern des als geschlossen betrachteten Zugs (gerade-ungerade-Regel)? */
    public static boolean contains(Polyline loop, double x, double y) {
        int n = loop.size();
        boolean in = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double yi = loop.y(i);
            double yj = loop.y(j);
            if ((yi > y) != (yj > y)) {
                double xc = loop.x(j) + (y - yj) / (yi - yj) * (loop.x(i) - loop.x(j));
                if (x < xc) {
                    in = !in;
                }
            }
        }
        return in;
    }

    /** Kreuzprodukt (b − a) × (c − a): &gt; 0, wenn c links von ab liegt (in y-oben-Sicht). */
    private static double cross(double ax, double ay, double bx, double by, double cx, double cy) {
        return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    }

    /** Liegt c (kollinear mit ab) im achsparallelen Rechteck von ab? */
    private static boolean onBox(double ax, double ay, double bx, double by, double cx, double cy) {
        return cx >= Math.min(ax, bx) && cx <= Math.max(ax, bx) && cy >= Math.min(ay, by) && cy <= Math.max(ay, by);
    }
}
