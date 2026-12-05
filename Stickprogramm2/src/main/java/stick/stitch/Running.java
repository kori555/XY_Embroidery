package stick.stitch;

import stick.geom.Polyline;

/**
 * Laufstich entlang eines Linienzugs, nach Ink/Stitch ({@code running_stitch.py}).
 *
 * <ul>
 *   <li>An Ecken, die schärfer als 45° abknicken, wird der Zug geteilt: Die Nadel
 *       sticht genau auf die Ecke, statt sie abzuschneiden. Der Knick wird über
 *       ±0,5 mm gemessen, nicht Punkt für Punkt: Züge aus dem
 *       Raster (Skelett, Konturen) knicken an jeder Pixelstufe um 45–90°, dort soll
 *       die Nadel nicht einstechen.</li>
 *   <li>Jedes Teilstück der Restlänge d bekommt gleich lange Stiche
 *       {@code d / ceil(d / L)} — kein Stummelstich am Ende. Gemessen wird längs des
 *       Zugs, nicht als Sehne wie in Ink/Stitch: Sonst holt auf einem zackigen Zug
 *       (Bogen deutlich länger als Sehne) jeder Stich mehr Bogen als eingeplant, die
 *       Stiche werden zum Ende hin immer kürzer und der letzte bleibt ein Stummel.</li>
 *   <li>In Kurven wird ein Stich verkürzt, bis die Sehne höchstens {@code tol} von der
 *       Kurve abweicht (Hülsen-Verfahren nach Zhao–Saalfeld: Richtungskegel, den jeder
 *       Kurvenpunkt auf ±asin(tol/r) einengt).</li>
 *   <li>Kein Stich ist länger als {@code min(L, maxStep)}; damit bleibt auch die
 *       Tschebyschew-Distanz jeder Bewegung unter der Maschinengrenze.</li>
 * </ul>
 */
public final class Running {

    /** cos 45°: Knickt die Richtung stärker ab, ist der Punkt eine Ecke. */
    private static final double CORNER_COS = Math.sqrt(0.5);
    /** Bogenlänge vor und nach einem Punkt, über die sein Knick gemessen wird. */
    private static final double CORNER_WINDOW_MM = 0.5;
    /**
     * Kürzere Stücke werden an einer Ecke nicht abgetrennt — sonst entstünden an
     * gezackten Linien Stiche unter der Mindeststichlänge der Maschine.
     */
    private static final double MIN_PIECE_MM = 0.3;
    /**
     * Ein Kurvenpunkt darf höchstens so weit hinter den bisher entferntesten
     * zurückfallen (Anteil von tol): Sonst läge er jenseits des Sehnenendes.
     */
    private static final double BACKTRACK_FRACTION = 0.1;
    private static final double EPS = 1e-9;

    private Running() {
    }

    /**
     * Hängt den Laufstich entlang {@code path} an {@code out} an.
     *
     * @param path      Linienzug; geschlossen heißt: der Stich kehrt zum Start zurück
     * @param stitchMm  gewünschte Stichlänge L
     * @param tolMm     größte Abweichung einer Sehne von der Kurve
     * @param maxStepMm Maschinengrenze je Stich (Tschebyschew)
     * @param skipFirst Startpunkt nicht einstechen (liegt meist schon am Ende von {@code out})
     */
    public static void stitch(Polyline path, double stitchMm, double tolMm, double maxStepMm, byte kind,
                              StitchPath out, boolean skipFirst) {
        double len = Math.min(stitchMm, maxStepMm);
        if (!(len > 0) || !(tolMm >= 0)) {
            throw new IllegalArgumentException("Ungültige Stichlänge " + stitchMm + " / Toleranz " + tolMm);
        }
        int n = path.size();
        if (n == 0) {
            return;
        }
        int total = path.closed ? n + 1 : n;
        double[] xs = new double[total];
        double[] ys = new double[total];
        int m = 0;
        for (int i = 0; i < total; i++) {
            double x = path.x(i % n);
            double y = path.y(i % n);
            if (m > 0 && Math.abs(x - xs[m - 1]) < EPS && Math.abs(y - ys[m - 1]) < EPS) {
                continue;
            }
            xs[m] = x;
            ys[m] = y;
            m++;
        }
        if (!skipFirst) {
            out.add(xs[0], ys[0], kind);
        }
        if (m < 2) {
            return;
        }
        double[] cum = new double[m];
        for (int i = 1; i < m; i++) {
            cum[i] = cum[i - 1] + Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
        }
        boolean[] corner = corners(xs, ys, cum, m);
        int start = 0;
        for (int i = 1; i < m - 1; i++) {
            if (corner[i] && cum[i] - cum[start] >= MIN_PIECE_MM && cum[m - 1] - cum[i] >= MIN_PIECE_MM) {
                piece(xs, ys, cum, start, i, len, tolMm, kind, out);
                start = i;
            }
        }
        piece(xs, ys, cum, start, m - 1, len, tolMm, kind, out);
    }

    /**
     * Neuer Pfad, in dem jeder Stich {@code repeats}-mal genäht wird: 1 = unverändert,
     * 3 = vor–zurück–vor (Dreifachstich), 5 = zweimal hin und her. Gerade Werte werden
     * aufgerundet, weil der Faden sonst rückwärts endete. Verbindungen und
     * Vernähstiche bleiben einfach.
     */
    public static StitchPath bean(StitchPath in, int repeats) {
        int r = Math.max(1, repeats);
        if (r % 2 == 0) {
            r++;
        }
        int n = in.size();
        StitchPath out = new StitchPath(n * r);
        for (int i = 0; i < n; i++) {
            byte k = in.kind(i);
            out.add(in.x(i), in.y(i), k);
            if (i == 0 || r == 1 || Kind.isConnector(k) || k == Kind.TIE
                    || (Math.abs(in.x(i) - in.x(i - 1)) < EPS && Math.abs(in.y(i) - in.y(i - 1)) < EPS)) {
                continue;
            }
            for (int b = 1; b < r; b += 2) {
                out.add(in.x(i - 1), in.y(i - 1), k);
                out.add(in.x(i), in.y(i), k);
            }
        }
        return out;
    }

    /**
     * Ecken: Stützpunkte, an denen die Richtung von {@link #CORNER_WINDOW_MM} davor
     * bis {@link #CORNER_WINDOW_MM} danach um mehr als 45° dreht. Eine echte Ecke
     * erfüllt das für alle Punkte in ihrer Nähe; von jeder Gruppe solcher Punkte (keine
     * zwei weiter als das Fenster auseinander) zählt nur der mit dem schärfsten eigenen
     * Knick.
     */
    private static boolean[] corners(double[] xs, double[] ys, double[] cum, int m) {
        boolean[] corner = new boolean[m];
        int best = -1;
        double bestCos = 2;
        int last = -1;
        int jb = 0;
        int jf = 0;
        for (int i = 1; i < m - 1; i++) {
            double sb = cum[i] - CORNER_WINDOW_MM;
            while (jb + 1 < i && cum[jb + 1] <= sb) {
                jb++;
            }
            double tb = sb <= 0 ? 0 : (sb - cum[jb]) / (cum[jb + 1] - cum[jb]);
            double inX = xs[i] - (xs[jb] + tb * (xs[jb + 1] - xs[jb]));
            double inY = ys[i] - (ys[jb] + tb * (ys[jb + 1] - ys[jb]));
            double sf = cum[i] + CORNER_WINDOW_MM;
            jf = Math.max(jf, i);
            while (jf + 2 < m && cum[jf + 1] < sf) {
                jf++;
            }
            double tf = Math.min(1, (sf - cum[jf]) / (cum[jf + 1] - cum[jf]));
            double outX = xs[jf] + tf * (xs[jf + 1] - xs[jf]) - xs[i];
            double outY = ys[jf] + tf * (ys[jf + 1] - ys[jf]) - ys[i];
            if (inX * outX + inY * outY < CORNER_COS * Math.hypot(inX, inY) * Math.hypot(outX, outY)) {
                if (best >= 0 && cum[i] - cum[last] > CORNER_WINDOW_MM) {
                    corner[best] = true;
                    best = -1;
                    bestCos = 2;
                }
                double c = turnCos(xs, ys, i);
                if (c < bestCos) {
                    bestCos = c;
                    best = i;
                }
                last = i;
            }
        }
        if (best >= 0) {
            corner[best] = true;
        }
        return corner;
    }

    /** Kosinus des Knicks am Stützpunkt i (1 = gerade, −1 = Umkehr). */
    private static double turnCos(double[] xs, double[] ys, int i) {
        double ax = xs[i] - xs[i - 1];
        double ay = ys[i] - ys[i - 1];
        double bx = xs[i + 1] - xs[i];
        double by = ys[i + 1] - ys[i];
        return (ax * bx + ay * by) / (Math.hypot(ax, ay) * Math.hypot(bx, by));
    }

    /** Sticht das Teilstück [s, e] ohne dessen Startpunkt. */
    private static void piece(double[] xs, double[] ys, double[] cum, int s, int e, double len, double tol,
                              byte kind, StitchPath out) {
        double cx = xs[s];
        double cy = ys[s];
        double arc = cum[s];
        int next = s + 1;
        while (cum[e] - arc > EPS) {
            double rem = cum[e] - arc;
            int k = (int) Math.ceil(rem / len - EPS);
            // Bogenlänge, bei der dieser Stich spätestens endet; der letzte genau am Stückende.
            double stop = k <= 1 ? cum[e] : arc + rem / k;

            // Ein Stich von c aus: Kurvensegmente p→v ablaufen, solange alles zulässig bleibt.
            boolean cone = false;
            double base = 0;
            double lo = 0;
            double hi = 0;
            double rmax = 0;
            double px = cx;
            double py = cy;
            double pArc = arc;
            int i = next;
            while (true) {
                double vx = xs[i];
                double vy = ys[i];
                double ox = px - cx;
                double oy = py - cy;
                double dx = vx - px;
                double dy = vy - py;
                double ex = vx - cx;
                double ey = vy - cy;
                if (dx * dx + dy * dy < EPS * EPS && i < e) {
                    // Nadel liegt schon auf dem Stützpunkt (Schnitt genau an dessen Stelle).
                    px = vx;
                    py = vy;
                    pArc = cum[i];
                    i++;
                    continue;
                }
                double t = cum[i] > stop ? (stop - pArc) / (cum[i] - pArc) : 1;
                if (cone) {
                    t = Math.min(t, coneExit(ox, oy, dx, dy, base, lo, hi));
                }
                double back = rmax - BACKTRACK_FRACTION * tol;
                if (back > 0) {
                    t = Math.min(t, backExit(ox, oy, dx, dy, back));
                }
                if (t < 1) {
                    cx = px + t * dx;
                    cy = py + t * dy;
                    arc = pArc + t * (cum[i] - pArc);
                    next = i;
                    break;
                }
                if (i == e) {
                    cx = vx;
                    cy = vy;
                    arc = cum[e];
                    break;
                }
                double r = Math.hypot(ex, ey);
                if (r > tol) {
                    double a = Math.atan2(ey, ex);
                    double half = Math.asin(tol / r);
                    if (!cone) {
                        cone = true;
                        base = a;
                        lo = -half;
                        hi = half;
                    } else {
                        double rel = wrap(a - base);
                        lo = Math.max(lo, rel - half);
                        hi = Math.min(hi, rel + half);
                    }
                }
                rmax = Math.max(rmax, r);
                px = vx;
                py = vy;
                pArc = cum[i];
                i++;
            }
            out.add(cx, cy, kind);
        }
    }

    /**
     * Wo das Segment o→o+d den Richtungskegel [lo, hi] (um base) verlässt. Die
     * Richtung ab c ändert sich entlang einer Strecke monoton; liegt das Ende noch
     * im Kegel, ist das ganze Segment zulässig.
     */
    private static double coneExit(double ox, double oy, double dx, double dy, double base, double lo, double hi) {
        double ex = ox + dx;
        double ey = oy + dy;
        if (ex * ex + ey * ey < EPS * EPS) {
            return 1;
        }
        double rel = wrap(Math.atan2(ey, ex) - base);
        if (rel >= lo && rel <= hi) {
            return 1;
        }
        double best = Double.MAX_VALUE;
        for (int s = 0; s < 2; s++) {
            double phi = base + (s == 0 ? lo : hi);
            double wx = Math.cos(phi);
            double wy = Math.sin(phi);
            double den = wx * dy - wy * dx;
            if (Math.abs(den) < 1e-15) {
                continue;
            }
            double t = -(wx * oy - wy * ox) / den;
            if (t >= 0 && t <= 1 && wx * (ox + t * dx) + wy * (oy + t * dy) > 0) {
                best = Math.min(best, t);
            }
        }
        return best == Double.MAX_VALUE ? 0 : best;
    }

    /** Erstes t, bei dem |o + t·d| unter {@code minR} fällt (1, falls nie). */
    private static double backExit(double ox, double oy, double dx, double dy, double minR) {
        double a = dx * dx + dy * dy;
        if (a < EPS * EPS) {
            return 1;
        }
        double b = ox * dx + oy * dy;
        double tc = Math.max(0, Math.min(1, -b / a));
        double qx = ox + tc * dx;
        double qy = oy + tc * dy;
        if (qx * qx + qy * qy >= minR * minR) {
            return 1;
        }
        double c = ox * ox + oy * oy - minR * minR;
        double disc = Math.max(0, b * b - a * c);
        double t = (-b - Math.sqrt(disc)) / a;
        return Math.max(0, Math.min(tc, t));
    }

    /** Winkel nach [−π, π). */
    private static double wrap(double a) {
        return a - 2 * Math.PI * Math.floor((a + Math.PI) / (2 * Math.PI));
    }
}
