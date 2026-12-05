package stick.fill;

import java.util.Arrays;

import stick.geom.Polyline;
import stick.raster.FloatField;
import stick.raster.Grid;
import stick.util.Cancel;

/**
 * Die Reihenstücke einer Fläche: Niveaulinien eines {@link RowField}, auf die Fläche
 * zugeschnitten und um den Zugausgleich verlängert.
 *
 * <p>Jede Reihe k wird in Spalten längs u abgetastet (gerade Reihen: 0,1 mm, wie die
 * SPEC es für den schnellen Weg verlangt; gekrümmte: {@link RowField#columnStep()}),
 * das Randabstandsfeld an jedem Punkt ausgewertet und an Vorzeichenwechseln linear
 * die Nullstelle gesucht. Das ersetzt für gekrümmte Felder die in der SPEC genannten
 * Marching Squares: Weil jede Reihe ein Funktionsgraph über u ist, liefert das
 * dieselben Linien, aber mit exakter Reihennummer und ohne Topologie-Nacharbeit.</p>
 *
 * <p>Stücke unter {@link #MIN_PIECE_MM} entfallen (die Fadenbreite der Nachbarreihen
 * deckt sie), Lücken unter {@link #MERGE_GAP_MM} innerhalb einer Reihe werden
 * überbrückt (schmaler als der Faden, also ohnehin nicht darstellbar). Der
 * Zugausgleich verlängert jedes Ende längs der Reihe um {@code pullComp}, aber nie
 * dorthin, wo das Feld unter −pullComp fällt, und nie weiter als bis kurz vor die Mitte
 * einer Lücke zum nächsten Stück derselben Reihe — sonst wüchsen schmale Lücken zu.
 * Endet eine geknickte Reihe (Zickzack) knapp hinter einem Knick, endet sie stattdessen
 * auf dem Knick.</p>
 *
 * <p>Stück i läuft von a (kleineres u) nach b. Gespeichert sind die Nadelenden
 * (verlängert) und die Randpunkte (unverlängert, für die Zuordnung zum Umriss).</p>
 */
final class Rows {

    /** Kürzere Reihenstücke entfallen. */
    static final double MIN_PIECE_MM = 0.2;
    /**
     * Schmalere Lücken zwischen zwei Stücken einer Reihe werden überbrückt; breitere
     * bleiben auch nach dem Zugausgleich mindestens so breit (sonst gäbe es dort eine
     * Wende unter der Mindeststichlänge).
     */
    static final double MERGE_GAP_MM = 0.3;
    /** Rand um das Ausschnittsraster, über den hinaus noch abgetastet wird. */
    private static final double MARGIN_MM = 1.0;
    /** Schrittweite beim Verlängern der Enden. */
    private static final double EXTEND_STEP_MM = 0.02;
    /** Reihenenden so nah hinter einem Knick werden auf den Knick zurückgenommen. */
    private static final double KNICK_END_MM = 0.3;
    /** Knick einer gekrümmten Reihe: Richtungsänderung über 20°. */
    static final double KNICK_COS = Math.cos(Math.toRadians(20));
    /** Höhe der Querbänder, in denen die Lage der Fläche längs der Reihen vermerkt wird. */
    private static final double BAND_MM = 0.2;
    /** Pixel so weit außerhalb zählen noch zur Fläche (Glättung des Randabstands). */
    private static final double BAND_SLACK_MM = 0.3;
    /** Spaltenblock, auf den die Fenster gekrümmter, nicht periodischer Reihen beginnen. */
    private static final int NOISE_BLOCK = 64;
    /** Wert außerhalb des Ausschnitts: sicher außen. */
    private static final double OUTSIDE_MM = -1.0;

    private final RowField field;
    int count;
    int[] k = new int[64];
    /** Nadelenden (mit Zugausgleich). */
    double[] ax = new double[64];
    double[] ay = new double[64];
    double[] bx = new double[64];
    double[] by = new double[64];
    /** Randpunkte (Feld = Niveau). */
    double[] rax = new double[64];
    double[] ray = new double[64];
    double[] rbx = new double[64];
    double[] rby = new double[64];
    /** Gekrümmte Reihen: Stützpunkte von a nach b; gerade: null. */
    Polyline[] curve = new Polyline[64];
    /** Globale Bogenlänge am Punkt a (Stichgitter gekrümmter Reihen). */
    double[] arcOffset = new double[64];

    private final FloatField sdf;
    private final double level;

    private Rows(RowField field, FloatField sdf, double level) {
        this.field = field;
        this.sdf = sdf;
        this.level = level;
    }

    /**
     * Schneidet alle Reihen des Felds mit {sdf ≥ level}.
     *
     * @param sdf      Randabstand der Fläche (mm, global)
     * @param level    Niveau des Rands: 0 für die Deckfüllung, der Einzug für die Unterlage
     * @param pullComp Verlängerung je Ende (mm)
     */
    static Rows build(RowField field, FloatField sdf, double level, double pullComp, Cancel cancel) {
        Rows rows = new Rows(field, sdf, level);
        rows.scan(pullComp, cancel);
        return rows;
    }

    /** Randabstand relativ zum Niveau; außerhalb des Ausschnitts sicher negativ. */
    double inside(double x, double y) {
        return sample(sdf, x, y) - level;
    }

    private boolean outsideGrid(double x, double y) {
        return !inGrid(sdf.grid, x, y);
    }

    private static boolean inGrid(Grid g, double x, double y) {
        return x >= g.x0 && y >= g.y0 && x <= g.x0 + g.w / g.ppm && y <= g.y0 + g.h / g.ppm;
    }

    /**
     * Randabstand an (x, y). Außerhalb des Ausschnitts setzt {@link FloatField#sample}
     * den Randwert fort — bei Flächen, die den Bildrand berühren, wäre das „innen" bis
     * ins Unendliche. Darum dort ein sicher negativer Wert.
     */
    static double sample(FloatField sdf, double x, double y) {
        return inGrid(sdf.grid, x, y) ? sdf.sample(x, y) : OUTSIDE_MM;
    }

    boolean curved(int i) {
        return curve[i] != null;
    }

    private void scan(double pullComp, Cancel cancel) {
        Grid grid = sdf.grid;
        double gx1 = grid.x0 + grid.w / grid.ppm;
        double gy1 = grid.y0 + grid.h / grid.ppm;
        double uLo = Double.MAX_VALUE;
        double uHi = -Double.MAX_VALUE;
        double vLo = Double.MAX_VALUE;
        double vHi = -Double.MAX_VALUE;
        double[][] corners = {{grid.x0, grid.y0}, {gx1, grid.y0}, {grid.x0, gy1}, {gx1, gy1}};
        for (double[] c : corners) {
            double u = field.u(c[0], c[1]);
            double v = field.v(c[0], c[1]);
            uLo = Math.min(uLo, u);
            uHi = Math.max(uHi, u);
            vLo = Math.min(vLo, v);
            vHi = Math.max(vHi, v);
        }
        boolean straight = field.straight();
        double h = straight ? RowField.STEP_MM : field.columnStep();
        double period = field.period();
        double u0 = period > 0 ? Math.floor((uLo - MARGIN_MM) / period) * period : uLo - MARGIN_MM;
        int cols = (int) Math.ceil((uHi + MARGIN_MM - u0) / h) + 1;
        // Spaltenfenster beginnen auf ganzen Perioden (Bogenlänge dort exakt bekannt), beim
        // Fluss auf festen Blöcken, damit Nachbarreihen dieselbe Bogenlängen-Bezugsspalte haben.
        int snap = period > 0 ? (int) Math.round(period / h) : straight ? 1 : NOISE_BLOCK;
        Scan s = new Scan(field, u0, h, cols, straight, snap, new Bands(vLo, vHi, u0, h));
        int k0 = field.firstRow(vLo);
        int k1 = field.lastRow(vHi);
        for (int k = k0; k <= k1; k++) {
            if (((k - k0) & 31) == 0) {
                cancel.check();
            }
            s.row(k, pullComp);
        }
    }

    /**
     * Wo die Fläche längs der Reihen liegt: je Querband (v) der Bereich in u, den ihre
     * Pixel einnehmen. Eine Reihe wird nur in diesem Fenster (plus Rand) abgetastet —
     * sonst liefe jede Reihe über die ganze Diagonale des Ausschnitts, bei gekrümmten
     * Reihen mit einer Rauschauswertung je Spalte.
     */
    private final class Bands {
        final double vLo;
        final double u0;
        final double h;
        final double[] lo;
        final double[] hi;

        Bands(double vLo, double vHi, double u0, double h) {
            this.vLo = vLo;
            this.u0 = u0;
            this.h = h;
            int n = (int) Math.ceil((vHi - vLo) / BAND_MM) + 1;
            lo = new double[n];
            hi = new double[n];
            Arrays.fill(lo, Double.MAX_VALUE);
            Arrays.fill(hi, -Double.MAX_VALUE);
            Grid g = sdf.grid;
            float[] v = sdf.v;
            double min = level - BAND_SLACK_MM;
            for (int j = 0; j < g.h; j++) {
                double y = g.cy(j);
                for (int i = 0; i < g.w; i++) {
                    if (v[j * g.w + i] >= min) {
                        double x = g.cx(i);
                        int b = Math.min(n - 1, Math.max(0, (int) ((field.v(x, y) - vLo) / BAND_MM)));
                        double u = field.u(x, y);
                        lo[b] = Math.min(lo[b], u);
                        hi[b] = Math.max(hi[b], u);
                    }
                }
            }
        }

        /** Spaltenfenster {c0, c1} für Querkoordinaten in [va, vb], oder {@code null}, wenn die Fläche dort fehlt. */
        int[] window(double va, double vb, int cols, int snap) {
            int b0 = Math.max(0, (int) Math.floor((va - vLo) / BAND_MM) - 1);
            int b1 = Math.min(lo.length - 1, (int) Math.floor((vb - vLo) / BAND_MM) + 1);
            double ua = Double.MAX_VALUE;
            double ub = -Double.MAX_VALUE;
            for (int b = b0; b <= b1; b++) {
                ua = Math.min(ua, lo[b]);
                ub = Math.max(ub, hi[b]);
            }
            if (ua > ub) {
                return null;
            }
            int c0 = Math.max(0, (int) Math.floor((ua - MARGIN_MM - u0) / h));
            c0 -= c0 % snap;
            int c1 = Math.min(cols - 1, (int) Math.ceil((ub + MARGIN_MM - u0) / h));
            return c1 - c0 >= 2 ? new int[]{c0, c1} : null;
        }
    }

    /**
     * Abtastpuffer einer Reihe. Positionen auf der Reihe sind Spaltenbrüche t (Spalte +
     * Anteil), gültig im Fenster [c0, c1] der aktuellen Reihe.
     */
    private final class Scan {
        final RowField f;
        final double u0;
        final double h;
        final int snap;
        final Bands bands;
        final int cols;
        final double[] xs;
        final double[] ys;
        final double[] sd;
        final double[] cum;
        double[] roots = new double[16];
        int c0;
        int c1;
        /** Globale Bogenlänge an Spalte c0. */
        double arcBase;

        Scan(RowField f, double u0, double h, int cols, boolean straight, int snap, Bands bands) {
            this.f = f;
            this.u0 = u0;
            this.h = h;
            this.cols = cols;
            this.snap = snap;
            this.bands = bands;
            this.xs = new double[cols];
            this.ys = new double[cols];
            this.sd = new double[cols];
            this.cum = straight ? null : new double[cols];
        }

        void row(int k, double pullComp) {
            double base = f.baseV(k);
            int[] w = bands.window(base - f.reach(), base + f.reach(), cols, snap);
            if (w == null) {
                return;
            }
            c0 = w[0];
            c1 = w[1];
            arcBase = f.arcAtPeriodStart(u0 + c0 * h);
            boolean any = false;
            double prev = Double.NaN;
            double prev2 = Double.NaN;
            for (int i = c0; i <= c1; i++) {
                double u = u0 + i * h;
                // Schätzwert: die Reihe aus den beiden Vorgängerspalten gerade fortgesetzt.
                double v = f.rowV(k, u, Double.isNaN(prev2) ? prev : 2 * prev - prev2);
                prev2 = prev;
                prev = v;
                xs[i] = f.x(u, v);
                ys[i] = f.y(u, v);
                sd[i] = inside(xs[i], ys[i]);
                any |= sd[i] >= 0;
            }
            if (!any) {
                return;
            }
            if (cum != null) {
                cum[c0] = 0;
                for (int i = c0 + 1; i <= c1; i++) {
                    cum[i] = cum[i - 1] + Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
                }
            }
            int n = 0;
            for (int i = c0 + 1; i <= c1; i++) {
                boolean in0 = sd[i - 1] >= 0;
                boolean in1 = sd[i] >= 0;
                if (in0 != in1) {
                    if (n == roots.length) {
                        roots = Arrays.copyOf(roots, 2 * n);
                    }
                    roots[n++] = outsideGrid(xs[i - 1], ys[i - 1]) || outsideGrid(xs[i], ys[i])
                            ? gridCrossing(i - 1) : (i - 1) + sd[i - 1] / (sd[i - 1] - sd[i]);
                }
            }
            // Am Fensterrand ist das Feld negativ (Rand über der Fläche): die Wechsel kommen
            // paarweise. Lücken unter MERGE_GAP_MM (schmaler als der Faden) werden
            // überstickt: getrennt gäbe es dort nur eine Wende unter der Mindeststichlänge.
            int merged = 0;
            for (int j = 0; j + 1 < n; j += 2) {
                if (merged > 0 && arc(roots[j]) - arc(roots[merged - 1]) < MERGE_GAP_MM) {
                    roots[merged - 1] = roots[j + 1];
                } else {
                    roots[merged++] = roots[j];
                    roots[merged++] = roots[j + 1];
                }
            }
            int kept = 0;
            for (int j = 0; j + 1 < merged; j += 2) {
                if (arc(roots[j + 1]) - arc(roots[j]) >= MIN_PIECE_MM) {
                    roots[kept++] = roots[j];
                    roots[kept++] = roots[j + 1];
                }
            }
            for (int j = 0; j < kept; j += 2) {
                double lo = j == 0 ? Double.NEGATIVE_INFINITY : 0.5 * (arc(roots[j - 1]) + arc(roots[j]));
                double hi = j + 2 >= kept ? Double.POSITIVE_INFINITY : 0.5 * (arc(roots[j + 1]) + arc(roots[j + 2]));
                double ta = extend(roots[j], -1, pullComp, lo + MERGE_GAP_MM / 2);
                double tb = extend(roots[j + 1], +1, pullComp, hi - MERGE_GAP_MM / 2);
                if (cum != null) {
                    ta = endAtKnick(ta, tb, +1);
                    tb = endAtKnick(tb, ta, -1);
                }
                add(k, roots[j], roots[j + 1], ta, tb);
            }
        }

        /**
         * Liegt ein Knick (Zickzack) näher als {@link #KNICK_END_MM} am Reihenende t, endet
         * die Reihe dort: Das Reststück hinter dem Knick gäbe einen Stich unter der
         * Mindestlänge (die Nadel sitzt auf jedem Knick). {@code dir} zeigt ins Innere.
         */
        private double endAtKnick(double t, double other, int dir) {
            double a0 = arc(t);
            int c = dir > 0 ? (int) Math.floor(t) + 1 : (int) Math.ceil(t) - 1;
            for (; c > c0 && c < c1 && Math.abs(arc(c) - a0) < KNICK_END_MM && (c - other) * dir < 0; c += dir) {
                double ax = xs[c] - xs[c - 1];
                double ay = ys[c] - ys[c - 1];
                double bx = xs[c + 1] - xs[c];
                double by = ys[c + 1] - ys[c];
                if (ax * bx + ay * by < KNICK_COS * Math.hypot(ax, ay) * Math.hypot(bx, by)) {
                    return c;
                }
            }
            return t;
        }

        /**
         * Wo die Strecke zwischen Spalte i und i + 1 den Rand des Ausschnitts kreuzt (als
         * Spaltenbruch): Dort springt das Feld auf „sicher außen", eine lineare Nullstelle
         * läge irgendwo dazwischen, womöglich jenseits des Bildrands.
         */
        private double gridCrossing(int i) {
            boolean in0 = !outsideGrid(xs[i], ys[i]);
            double lo = 0;
            double hi = 1;
            for (int it = 0; it < 30; it++) {
                double m = 0.5 * (lo + hi);
                boolean in = !outsideGrid(xs[i] + m * (xs[i + 1] - xs[i]), ys[i] + m * (ys[i + 1] - ys[i]));
                if (in == in0) {
                    lo = m;
                } else {
                    hi = m;
                }
            }
            return i + (in0 ? lo : hi);
        }

        /**
         * Verlängert das Ende bei t in Richtung dir um bis zu pullComp Bogenlänge, bis das
         * Feld unter −pullComp fällt, höchstens bis zur Bogenlänge {@code limit}.
         */
        private double extend(double t, int dir, double pullComp, double limit) {
            if (!(pullComp > 0)) {
                return t;
            }
            double a0 = arc(t);
            double reach = dir > 0 ? Math.min(pullComp, limit - a0) : Math.min(pullComp, a0 - limit);
            if (reach <= 0) {
                return t;
            }
            double best = t;
            for (double e = EXTEND_STEP_MM; e <= reach + 1e-9; e += EXTEND_STEP_MM) {
                double tt = tAtArc(a0 + dir * Math.min(e, reach));
                double x = px(tt);
                double y = py(tt);
                if (inside(x, y) < -pullComp) {
                    break;
                }
                best = tt;
            }
            return best;
        }

        private void add(int k, double tRootA, double tRootB, double ta, double tb) {
            ensure();
            int i = count++;
            Rows.this.k[i] = k;
            ax[i] = px(ta);
            ay[i] = py(ta);
            bx[i] = px(tb);
            by[i] = py(tb);
            rax[i] = px(tRootA);
            ray[i] = py(tRootA);
            rbx[i] = px(tRootB);
            rby[i] = py(tRootB);
            if (cum == null) {
                curve[i] = null;
                arcOffset[i] = 0;
                return;
            }
            int i0 = (int) Math.floor(ta) + 1;
            int i1 = (int) Math.ceil(tb) - 1;
            Polyline p = new Polyline(Math.max(2, i1 - i0 + 3));
            p.add(ax[i], ay[i]);
            for (int c = i0; c <= i1; c++) {
                if (c > ta + 1e-9 && c < tb - 1e-9) {
                    p.add(xs[c], ys[c]);
                }
            }
            p.add(bx[i], by[i]);
            curve[i] = p;
            arcOffset[i] = arcBase + arc(ta);
        }

        /** Bogenlänge ab Spalte c0 an der Stelle t. */
        private double arc(double t) {
            if (cum == null) {
                return (t - c0) * h;
            }
            int i = clampCol(t);
            return cum[i] + (t - i) * (cum[i + 1] - cum[i]);
        }

        /** Umkehrung von {@link #arc} (lokal monoton, binär gesucht). */
        private double tAtArc(double a) {
            if (cum == null) {
                return c0 + a / h;
            }
            int lo = c0;
            int hi = c1;
            if (a <= cum[c0]) {
                return c0;
            }
            if (a >= cum[hi]) {
                return hi;
            }
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                if (cum[mid] <= a) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            double seg = cum[hi] - cum[lo];
            return lo + (seg > 0 ? (a - cum[lo]) / seg : 0);
        }

        private double px(double t) {
            int i = clampCol(t);
            double f = t - i;
            return xs[i] + f * (xs[i + 1] - xs[i]);
        }

        private double py(double t) {
            int i = clampCol(t);
            double f = t - i;
            return ys[i] + f * (ys[i + 1] - ys[i]);
        }

        private int clampCol(double t) {
            int i = (int) Math.floor(t);
            return i < c0 ? c0 : Math.min(c1 - 1, i);
        }
    }

    private void ensure() {
        if (count < k.length) {
            return;
        }
        int c = 2 * count;
        k = Arrays.copyOf(k, c);
        ax = Arrays.copyOf(ax, c);
        ay = Arrays.copyOf(ay, c);
        bx = Arrays.copyOf(bx, c);
        by = Arrays.copyOf(by, c);
        rax = Arrays.copyOf(rax, c);
        ray = Arrays.copyOf(ray, c);
        rbx = Arrays.copyOf(rbx, c);
        rby = Arrays.copyOf(rby, c);
        curve = Arrays.copyOf(curve, c);
        arcOffset = Arrays.copyOf(arcOffset, c);
    }
}
