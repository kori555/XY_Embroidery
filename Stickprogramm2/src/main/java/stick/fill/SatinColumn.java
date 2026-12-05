package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.FloatField;
import stick.stitch.Kind;
import stick.stitch.SatinStitcher;
import stick.stitch.StitchPath;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Schienenpaare einer Satinsäule entlang einer Mittellinie und ihr Zickzack.
 *
 * <p>Jede Sprosse steht senkrecht auf der Mittellinie; ihre beiden Enden sucht
 * {@link Rails} (etwa: von der Mitte nach außen laufen, bis das Distanzfeld den
 * Rand meldet). Der Abstand zweier Sprossen richtet sich nach der Schiene, die
 * schneller vorrückt: Auf der Außenseite einer Kurve liegen die Einstiche dann
 * {@code spacing} auseinander, statt dort aufzureißen, und in engen Kurven fächern
 * die Sprossen von selbst auf, weil die Richtung stetig über eine kurze Strecke
 * dreht. Wo die Innenseite dafür zu dicht wird, rücken Einstiche stufenweise nach
 * innen (Kurzstich-Versatz wie in Ink/Stitch) — sonst stapelte sich der Faden dort
 * zu einem Knoten.</p>
 *
 * <p>Scharfe Ecken (Knick zwischen {@link #CORNER_MIN_DEG} und
 * {@link #CORNER_MAX_DEG}) werden auf Gehrung genäht: Die Säule teilt sich in zwei
 * Beine, jedes behält seine Sprossenrichtung und läuft bis an die Winkelhalbierende
 * durch die Ecke, wo seine Sprossen zur Außenspitze hin kürzer werden. Ein Fächer
 * dort bräuchte Sprossen, die weit in das andere Bein reichen, und stäche alle auf
 * einen Punkt in der Innenecke.</p>
 */
final class SatinColumn {

    /** Einstiche einer Schiene, die näher als dies beieinanderliegen, gelten als zu dicht. */
    private static final double INSET_DIST_MM = 0.25;
    /** Stufen (Anteil der Sprossenlänge), um die ein zu dichter Einstich nach innen rückt. */
    private static final double[] INSET_LEVELS = {0, 0.15, 0.3, 0.45};
    /** Mit so vielen vorigen Einstichen derselben Schiene wird verglichen. */
    private static final int INSET_MEMORY = 3;
    /** Erlaubte Abweichung des Sprossenabstands von {@code spacing}, bevor nachgeregelt wird. */
    private static final double SPACING_TOL = 0.03;
    /** Halbierungsschritte beim Einregeln des Sprossenabstands. */
    private static final int SPACING_ITER = 7;
    /**
     * Rückt die Schiene beim größten noch passenden Schritt um weniger als diesen Anteil
     * von spacing vor, liegt dahinter ein Sprung statt eines stetigen Laufs.
     */
    private static final double JUMP_SHARE = 0.6;
    /** Ein Rest unter diesem Anteil von {@code spacing} verschiebt die letzte Sprosse ans Ende. */
    private static final double TAIL_SHARE = 0.25;
    /** Ab diesem Knick (Grad) wird eine Ecke auf Gehrung genäht … */
    private static final double CORNER_MIN_DEG = 100;
    /** … bis zu diesem; eine fast volle Kehre bleibt ein Fächer (die Gehrung entartet). */
    private static final double CORNER_MAX_DEG = 160;
    /** Der Knick über das Eckfenster muss mindestens dieser Anteil des ganzen Knicks sein. */
    private static final double SHARP_SHARE = 0.6;
    /** Eckfenster: halbe Breite × dies, mindestens {@link #CORNER_MIN_MM}. */
    private static final double CORNER_HALF_WIDTHS = 1.5;
    private static final double CORNER_MIN_MM = 0.4;
    /** Abtastschritt der Eckensuche. */
    private static final double CORNER_STEP_MM = 0.1;
    /** Verlängerung eines Beins hinter die Ecke: halbe Breite × tan(Knick/2) × dies + {@link #EXT_MM}. */
    private static final double EXT_FACTOR = 1.3;
    private static final double EXT_MM = 0.3;
    /** Nur Sprossen, die die Schnittkante mindestens unter diesem Sinus kreuzen, werden verschoben. */
    private static final double MIN_CROSS = 0.25;
    /** Eine Sprossenmitte wandert zur Schnittkante höchstens so viele halbe Breiten + {@link #SHIFT_MM}. */
    private static final double SHIFT_WIDTHS = 4;
    private static final double SHIFT_MM = 1;
    /** So weit muss das Distanzfeld hinter einem Grat fallen, damit er als Grat gilt. */
    private static final double RIDGE_DROP_MM = 0.05;
    /** Werte je Halbebene in {@link #clips}. */
    private static final int CLIP = 7;
    /** Sprossen an einer Gehrung, die kürzer sind, fallen weg (hinter der Außenspitze). */
    private static final double VANISH_MM = 0.05;

    /** Findet die beiden Schienen zu einem Mittelpunkt. */
    interface Rails {
        /**
         * Abstände der Schienen von (cx, cy) längs der Einheitsnormale (nx, ny):
         * {@code out[0]} in +n-Richtung („links"), {@code out[1]} in −n-Richtung („rechts").
         *
         * @param s Bogenlänge des Mittelpunkts auf der ursprünglichen Mittellinie
         */
        void find(double cx, double cy, double nx, double ny, double s, double[] out);
    }

    /** Verlauf entlang der ursprünglichen Mittellinie. */
    interface Profile {
        /** Halbe Basis der Richtungs-Sekante — glättet die Sprossenrichtung. */
        double reach(double s);

        /** Halbe Säulenbreite (für Eckfenster und Gehrung). */
        double halfWidth(double s);
    }

    double[] lx = new double[64];
    double[] ly = new double[64];
    double[] rx = new double[64];
    double[] ry = new double[64];
    int n;

    private final Polyline line;
    private final double[] cum;
    /** Bogenlänge auf der ursprünglichen Linie je Stützpunkt von {@link #line}. */
    private final double[] orig;
    private final double total;
    private final boolean closed;
    /** Distanzfeld der Fläche (&gt; 0 innen) — für Plausibilitätsprüfungen verschobener Mitten. */
    private final FloatField field;
    private final Rails rails;
    private final Profile profile;
    /**
     * Halbebenen {p : (p − P)·M ≥ 0} als (Px, Py, Mx, My, sVon, sBis, Art), hintereinander;
     * jede gilt nur für Sprossen, deren Mitte in [sVon, sBis] liegt — gemessen als
     * ursprüngliche Bogenlänge (Art 0) oder als Bogenlänge auf dem Bein (Art 1).
     */
    private final double[] clips;
    private final double[] pt = new double[2];
    private final double[] q = new double[2];
    private final double[] d = new double[2];

    private SatinColumn(Piece piece, FloatField field, Rails rails, Profile profile, double[] clips) {
        this.field = field;
        this.line = piece.line;
        this.cum = Geo.arcLengths(piece.line);
        this.orig = piece.orig;
        this.total = cum[cum.length - 1];
        this.closed = piece.line.closed;
        this.rails = rails;
        this.profile = profile;
        this.clips = clips;
    }

    /** Ein Linienzug mit der ursprünglichen Bogenlänge je Stützpunkt. */
    private record Piece(Polyline line, double[] orig) {
    }

    /** Eine scharfe Ecke: Lage, Scheitel der Beine, Richtungen, Fenster, Verlängerung. */
    private record Corner(double s, double ax, double ay, double inX, double inY, double outX, double outY,
                          double window, double ext) {
    }

    /**
     * Säule von Bogenlänge {@code s0} bis {@code s1} (offene Linie auch rückwärts;
     * geschlossene Linie vorwärts, {@code s1} darf über den Umfang hinausgehen). Erste
     * und letzte Sprosse liegen genau auf s0 und s1. An scharfen Ecken mehrere Beine,
     * die nacheinander gestickt werden.
     */
    static List<SatinColumn> legs(Polyline line, double[] cum, double s0, double s1, double spacing,
                                  FloatField field, Rails rails, Profile profile, double[] extraClips) {
        double total = cum[cum.length - 1];
        boolean flip = !line.closed && s1 < s0;
        Polyline pl = line;
        double[] orig = cum;
        double a = s0;
        double b = s1;
        if (flip) {
            pl = line.copy();
            pl.reverse();
            double[] rc = Geo.arcLengths(pl);
            orig = new double[rc.length];
            for (int i = 0; i < rc.length; i++) {
                orig[i] = total - rc[i];
            }
            a = total - s0;
            b = total - s1;
        }
        double[] pc = Geo.arcLengths(pl);
        if (line.closed) {
            orig = Arrays.copyOf(pc, pl.size());
        }
        Piece whole = new Piece(pl, Arrays.copyOf(orig, pl.size()));
        if (line.closed) {
            // Ein Ring soll nicht auf einer Ecke beginnen: Dort bekäme sie keine Gehrung.
            double t = pc[pc.length - 1];
            for (Corner c : corners(pl, pc, whole.orig, a - t, a + 2 * t, profile)) {
                double d = c.s() - a;
                d -= Math.rint(d / t) * t;
                if (Math.abs(d) < 2 * c.window() + CORNER_STEP_MM) {
                    a += d + 2 * c.window() + CORNER_STEP_MM;
                    b = a + t;
                    break;
                }
            }
        }
        List<Corner> corners = corners(pl, pc, whole.orig, a, b, profile);
        List<SatinColumn> out = new ArrayList<>(corners.size() + 1);
        for (int k = 0; k <= corners.size(); k++) {
            Corner from = k > 0 ? corners.get(k - 1) : null;
            Corner to = k < corners.size() ? corners.get(k) : null;
            List<Double> clip = new ArrayList<>(14);
            for (int i = 0; i + 5 < extraClips.length; i += 6) {
                for (int j = 0; j < 6; j++) {
                    clip.add(extraClips[i + j]);
                }
                clip.add(0.0);
            }
            Polyline leg = new Polyline();
            List<Double> legOrig = new ArrayList<>();
            double startArc;
            if (from != null) {
                addPoint(leg, legOrig, from.ax() - from.ext() * from.outX(), from.ay() - from.ext() * from.outY(),
                        from.s());
                addPoint(leg, legOrig, from.ax(), from.ay(), from.s());
                startArc = from.s() + from.window();
            } else {
                // Offene Linie: der Vorlauf vor s0 bleibt dran (Richtung am Anfang); Ring: ab s0.
                startArc = line.closed ? a : 0;
            }
            double endArc;
            if (to != null) {
                endArc = to.s() - to.window();
            } else {
                endArc = line.closed ? b : pc[pc.length - 1];
            }
            Polyline mid = Geo.slice(pl, pc, startArc, endArc);
            double[] midCum = Geo.arcLengths(mid);
            for (int i = 0; i < mid.size(); i++) {
                addPoint(leg, legOrig, mid.x(i), mid.y(i), origAt(whole, pc, startArc + midCum[i], line.closed));
            }
            if (to != null) {
                addPoint(leg, legOrig, to.ax(), to.ay(), to.s());
                addPoint(leg, legOrig, to.ax() + to.ext() * to.inX(), to.ay() + to.ext() * to.inY(), to.s());
            }
            double[] lo = new double[legOrig.size()];
            for (int i = 0; i < lo.length; i++) {
                lo[i] = legOrig.get(i);
            }
            // Gehrungskanten wirken nur nahe ihrer Ecke (Bogenlänge auf dem Bein): Ein langes,
            // gebogenes Bein liefe sonst weit hinten wieder in die unbegrenzte Halbebene.
            double legLen = leg.length();
            if (from != null) {
                addClip(clip, from.ax(), from.ay(), from.inX() + from.outX(), from.inY() + from.outY(),
                        Double.NEGATIVE_INFINITY, from.ext() + 2 * from.window());
            }
            if (to != null) {
                addClip(clip, to.ax(), to.ay(), -(to.inX() + to.outX()), -(to.inY() + to.outY()),
                        legLen - to.ext() - 2 * to.window(), Double.POSITIVE_INFINITY);
            }
            double[] cl = new double[clip.size()];
            for (int i = 0; i < cl.length; i++) {
                cl[i] = clip.get(i);
            }
            SatinColumn c = new SatinColumn(new Piece(leg, lo), field, rails, profile, cl);
            double sa = from != null ? 0 : a - startArc;
            double sb = to != null ? legLen : legLen - (endArc - b);
            c.sample(Math.max(0, sa), Math.min(legLen, Math.max(sb, sa)), spacing);
            c.trimVanishing(from != null || extraClips.length > 0, to != null || extraClips.length > 0);
            if (c.n > 0) {
                out.add(c);
            }
        }
        return out;
    }

    /** Gehrungskante mit Wirkbereich [lo, hi] in Bogenlänge auf dem Bein. */
    private static void addClip(List<Double> clip, double px, double py, double mx, double my, double lo,
                                double hi) {
        double l = Math.hypot(mx, my);
        clip.add(px);
        clip.add(py);
        clip.add(mx / l);
        clip.add(my / l);
        clip.add(lo);
        clip.add(hi);
        clip.add(1.0);
    }

    private static void addPoint(Polyline p, List<Double> orig, double x, double y, double s) {
        if (!p.isEmpty() && Math.abs(p.lastX() - x) < 1e-9 && Math.abs(p.lastY() - y) < 1e-9) {
            return;
        }
        p.add(x, y);
        orig.add(s);
    }

    /** Ursprüngliche Bogenlänge zur Bogenlänge s der gerichteten Linie. */
    private static double origAt(Piece whole, double[] pc, double s, boolean closed) {
        if (closed) {
            double t = pc[pc.length - 1];
            return t > 0 ? s - Math.floor(s / t) * t : s;
        }
        return interpolate(pc, whole.orig, s);
    }

    /** Linear interpolierter Wert v bei Bogenlänge s (cum aufsteigend, geklemmt). */
    static double interpolate(double[] cum, double[] v, double s) {
        int n = Math.min(cum.length, v.length);
        if (s <= cum[0] || n == 1) {
            return v[0];
        }
        if (s >= cum[n - 1]) {
            return v[n - 1];
        }
        int i = Arrays.binarySearch(cum, 0, n, s);
        if (i >= 0) {
            return v[i];
        }
        int hi = -i - 1;
        int lo = hi - 1;
        double t = (s - cum[lo]) / Math.max(1e-12, cum[hi] - cum[lo]);
        return v[lo] + t * (v[hi] - v[lo]);
    }

    /**
     * Scharfe Ecken zwischen a und b. Der Knick wird zwischen den Beinrichtungen
     * außerhalb des Eckfensters gemessen ({@code outer}, über ±[w, 2w]) — die geglättete
     * Mittellinie rundet die Ecke selbst ab. Damit ein weiter Bogen nicht als Ecke gilt,
     * muss sich der Knick auf das Fenster konzentrieren: Der Knick über ±w
     * ({@code inner}) muss mindestens {@link #SHARP_SHARE} davon betragen. Gewählt wird
     * je Ecke die Stelle mit dem stärksten inneren Knick, mit mindestens zwei Fenstern
     * Abstand zu den Enden und zu anderen Ecken.
     */
    private static List<Corner> corners(Polyline pl, double[] pc, double[] orig, double a, double b,
                                        Profile profile) {
        List<Corner> found = new ArrayList<>();
        int steps = (int) Math.floor((b - a) / CORNER_STEP_MM);
        if (steps < 3) {
            return found;
        }
        double[] inner = new double[steps + 1];
        double[] outer = new double[steps + 1];
        double[] win = new double[steps + 1];
        double[] p0 = new double[2];
        double[] p1 = new double[2];
        double[] p2 = new double[2];
        double[] p3 = new double[2];
        double[] p4 = new double[2];
        boolean closed = pl.closed;
        double t = pc[pc.length - 1];
        for (int i = 0; i <= steps; i++) {
            double s = a + i * CORNER_STEP_MM;
            double os = closed ? s - Math.floor(s / t) * t : interpolate(pc, orig, s);
            double w = Math.max(CORNER_MIN_MM, CORNER_HALF_WIDTHS * profile.halfWidth(os));
            win[i] = w;
            if (s - 2 * w < a || s + 2 * w > b) {
                continue;
            }
            point(pl, pc, s - 2 * w, p0);
            point(pl, pc, s - w, p1);
            point(pl, pc, s, p2);
            point(pl, pc, s + w, p3);
            point(pl, pc, s + 2 * w, p4);
            inner[i] = angle(p2[0] - p1[0], p2[1] - p1[1], p3[0] - p2[0], p3[1] - p2[1]);
            outer[i] = angle(p1[0] - p0[0], p1[1] - p0[1], p4[0] - p3[0], p4[1] - p3[1]);
        }
        List<Integer> cand = new ArrayList<>();
        for (int i = 1; i < steps; i++) {
            if (outer[i] >= CORNER_MIN_DEG && inner[i] >= SHARP_SHARE * outer[i]
                    && inner[i] >= inner[i - 1] && inner[i] >= inner[i + 1]) {
                cand.add(i);
            }
        }
        cand.sort((x, y) -> Double.compare(inner[y], inner[x]));
        List<Integer> kept = new ArrayList<>();
        for (int i : cand) {
            boolean free = true;
            for (int j : kept) {
                double gap = Math.abs(i - j) * CORNER_STEP_MM;
                if (gap < 2 * Math.max(win[i], win[j])) {
                    free = false;
                    break;
                }
            }
            if (free) {
                kept.add(i);
            }
        }
        kept.sort(null);
        for (int i : kept) {
            Corner c = corner(pl, pc, a + i * CORNER_STEP_MM, win[i], profile, orig);
            if (c != null) {
                found.add(c);
            }
        }
        return found;
    }

    /**
     * Geometrie einer Ecke: Richtungen der Beine vor und hinter dem Eckfenster,
     * Scheitel als Schnitt ihrer Geraden. {@code null}, wenn der Knick doch außerhalb
     * des Gehrungsbereichs liegt.
     */
    private static Corner corner(Polyline pl, double[] pc, double s, double w, Profile profile, double[] orig) {
        double[] a0 = new double[2];
        double[] a1 = new double[2];
        double[] b1 = new double[2];
        double[] b2 = new double[2];
        point(pl, pc, s - 2 * w, a0);
        point(pl, pc, s - w, a1);
        point(pl, pc, s + w, b1);
        point(pl, pc, s + 2 * w, b2);
        double inX = a1[0] - a0[0];
        double inY = a1[1] - a0[1];
        double outX = b2[0] - b1[0];
        double outY = b2[1] - b1[1];
        double li = Math.hypot(inX, inY);
        double lo = Math.hypot(outX, outY);
        if (li < 1e-9 || lo < 1e-9) {
            return null;
        }
        inX /= li;
        inY /= li;
        outX /= lo;
        outY /= lo;
        double theta = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, inX * outX + inY * outY))));
        if (theta < CORNER_MIN_DEG || theta > CORNER_MAX_DEG) {
            return null;
        }
        double cross = inX * outY - inY * outX;
        double[] mid = new double[2];
        point(pl, pc, s, mid);
        double ax = mid[0];
        double ay = mid[1];
        if (Math.abs(cross) > 0.1) {
            double tt = ((b1[0] - a1[0]) * outY - (b1[1] - a1[1]) * outX) / cross;
            if (tt > 0 && tt < 3 * w) {
                ax = a1[0] + tt * inX;
                ay = a1[1] + tt * inY;
            }
        }
        if (Geo.dist(ax, ay, mid[0], mid[1]) > w) {
            // Die Beine treffen sich weit neben der Linie: keine saubere Ecke, lieber Fächer.
            return null;
        }
        double os = pl.closed ? s - Math.floor(s / pc[pc.length - 1]) * pc[pc.length - 1]
                : interpolate(pc, orig, s);
        double ext = EXT_FACTOR * profile.halfWidth(os) * Math.tan(Math.toRadians(0.5 * theta)) + EXT_MM;
        return new Corner(s, ax, ay, inX, inY, outX, outY, w, ext);
    }

    private static void point(Polyline pl, double[] pc, double s, double[] out) {
        double t = pc[pc.length - 1];
        Geo.pointAt(pl, pc, pl.closed && t > 0 ? s - Math.floor(s / t) * t : s, out);
    }

    /** Winkel zwischen zwei Richtungen in Grad. */
    private static double angle(double ax, double ay, double bx, double by) {
        double la = Math.hypot(ax, ay);
        double lb = Math.hypot(bx, by);
        if (la < 1e-9 || lb < 1e-9) {
            return 0;
        }
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (ax * bx + ay * by) / (la * lb)))));
    }

    // ------------------------------------------------------------ Sprossen

    private void sample(double s0, double s1, double spacing) {
        double[] cand = new double[4];
        double s = s0;
        rung(s, cand);
        push(cand);
        while (true) {
            double rest = s1 - s;
            if (rest < 1e-9) {
                break;
            }
            int last = n - 1;
            double step = Math.min(rest, spacing);
            rung(s + step, cand);
            if (advance(last, cand) > spacing * (1 + SPACING_TOL)) {
                // Die schneller laufende Schiene (Kurvenaußenseite) bestimmt den Schritt.
                double lo = 0;
                double hi = step;
                double advLo = 0;
                for (int it = 0; it < SPACING_ITER; it++) {
                    double mid = 0.5 * (lo + hi);
                    rung(s + mid, cand);
                    double adv = advance(last, cand);
                    if (adv > spacing) {
                        hi = mid;
                    } else {
                        lo = mid;
                        advLo = adv;
                    }
                }
                if (advLo < JUMP_SHARE * spacing) {
                    // Zwischen lo und hi springt eine Schiene (Ecke der Fläche, Kappung an
                    // einer Verzweigung): Eine Sprosse bei lo läge fast auf der vorigen.
                    // Also ein normaler Schritt, über den Sprung hinweg.
                    rung(s + step, cand);
                } else {
                    step = lo;
                    rung(s + step, cand);
                }
            }
            s += step;
            if (s1 - s < TAIL_SHARE * spacing && s1 - s > 1e-9) {
                s = s1;
                rung(s, cand);
            }
            push(cand);
        }
    }

    /** Größter Vorschub der beiden Schienen gegenüber Sprosse {@code k}. */
    private double advance(int k, double[] c) {
        return Math.max(Math.hypot(c[0] - lx[k], c[1] - ly[k]), Math.hypot(c[2] - rx[k], c[3] - ry[k]));
    }

    /**
     * Sprosse bei Bogenlänge s: {lx, ly, rx, ry}. Liegt die Mitte hinter einer
     * Gehrung, beginnt die Suche auf der Gehrungslinie; beide Schienen enden
     * spätestens dort.
     */
    private void rung(double s, double[] out) {
        at(s, pt);
        double cx = pt[0];
        double cy = pt[1];
        tangent(s, d);
        double nx = -d[1];
        double ny = d[0];
        double os = origin(s);
        for (int k = 0; k < clips.length; k += CLIP) {
            if (!active(k, s, os)) {
                continue;
            }
            double g = (cx - clips[k]) * clips[k + 2] + (cy - clips[k + 1]) * clips[k + 3];
            if (g >= 0) {
                continue;
            }
            double nm = nx * clips[k + 2] + ny * clips[k + 3];
            double t = Math.abs(nm) < MIN_CROSS ? Double.POSITIVE_INFINITY : (-g + 1e-6) / nm;
            if (Math.abs(t) > SHIFT_WIDTHS * profile.halfWidth(os) + SHIFT_MM) {
                // Die Sprosse liegt ganz jenseits der Kante und läuft fast parallel zu ihr
                // (Stiel eines T im Balken): Sie entfällt. Die Mitte zur Kante zu schieben,
                // ergäbe eine Sprosse, die nicht mehr zu dieser Säule gehört.
                empty(out, pt[0], pt[1]);
                return;
            }
            cx += t * nx;
            cy += t * ny;
            if (!connected(clips[k], clips[k + 1], cx, cy)) {
                // Die verschobene Mitte läge in einem anderen Teil der Fläche (etwa im
                // benachbarten Stück eines schmalen Bandes) — dort ist keine Sprosse dieser Säule.
                empty(out, pt[0], pt[1]);
                return;
            }
        }
        for (int k = 0; k < clips.length; k += CLIP) {
            if (active(k, s, os)
                    && (cx - clips[k]) * clips[k + 2] + (cy - clips[k + 1]) * clips[k + 3] < -1e-9) {
                empty(out, pt[0], pt[1]);
                return;
            }
        }
        rails.find(cx, cy, nx, ny, os, q);
        double tl = q[0];
        double tr = q[1];
        for (int k = 0; k < clips.length; k += CLIP) {
            if (!active(k, s, os)) {
                continue;
            }
            double g = (cx - clips[k]) * clips[k + 2] + (cy - clips[k + 1]) * clips[k + 3];
            double nm = nx * clips[k + 2] + ny * clips[k + 3];
            if (nm < -1e-12) {
                tl = Math.min(tl, g / -nm);
            } else if (nm > 1e-12) {
                tr = Math.min(tr, g / nm);
            }
        }
        out[0] = cx + tl * nx;
        out[1] = cy + tl * ny;
        out[2] = cx - tr * nx;
        out[3] = cy - tr * ny;
    }

    private boolean active(int k, double s, double os) {
        double v = clips[k + 6] > 0 ? s : os;
        return v >= clips[k + 4] && v <= clips[k + 5];
    }

    /** Verbindet die Strecke a–b zwei Punkte durch die Fläche (sdf ≥ 0 bis auf Pixelrauschen)? */
    private boolean connected(double ax, double ay, double bx, double by) {
        double len = Math.hypot(bx - ax, by - ay);
        double step = 0.5 / field.grid.ppm;
        int k = (int) Math.ceil(len / step);
        for (int i = 0; i <= k; i++) {
            double t = k == 0 ? 0 : (double) i / k;
            if (field.sample(ax + t * (bx - ax), ay + t * (by - ay)) < -step) {
                return false;
            }
        }
        return true;
    }

    private static void empty(double[] out, double x, double y) {
        out[0] = x;
        out[1] = y;
        out[2] = x;
        out[3] = y;
    }

    /** Einheitstangente als Sekante über ±reach — stetig auch an Knicken der Linie. */
    private void tangent(double s, double[] out) {
        double h = profile.reach(origin(s));
        double a = s - h;
        double b = s + h;
        if (!closed) {
            a = Math.max(0, a);
            b = Math.min(total, b);
        }
        at(b, out);
        double bx = out[0];
        double by = out[1];
        at(a, out);
        double tx = bx - out[0];
        double ty = by - out[1];
        double len = Math.hypot(tx, ty);
        if (len < 1e-9) {
            // Haarnadel: Sekante entartet — die lokale Segmentrichtung nehmen.
            at(Math.min(total, s + 1e-3), out);
            bx = out[0];
            by = out[1];
            at(Math.max(0, s - 1e-3), out);
            tx = bx - out[0];
            ty = by - out[1];
            len = Math.max(1e-12, Math.hypot(tx, ty));
        }
        out[0] = tx / len;
        out[1] = ty / len;
    }

    private double wrap(double s) {
        if (!closed || total <= 0) {
            return s;
        }
        return s - Math.floor(s / total) * total;
    }

    private void at(double s, double[] out) {
        Geo.pointAt(line, cum, wrap(s), out);
    }

    /** Bogenlänge auf der ursprünglichen Linie. */
    private double origin(double s) {
        if (closed) {
            double w = wrap(s);
            return interpolate(cum, orig, w);
        }
        return interpolate(cum, orig, s);
    }

    private void push(double[] c) {
        if (n == lx.length) {
            int cap = n * 2;
            lx = Arrays.copyOf(lx, cap);
            ly = Arrays.copyOf(ly, cap);
            rx = Arrays.copyOf(rx, cap);
            ry = Arrays.copyOf(ry, cap);
        }
        lx[n] = c[0];
        ly[n] = c[1];
        rx[n] = c[2];
        ry[n] = c[3];
        n++;
    }

    /** Entfernt an Gehrungsenden die Sprossen, die hinter der Außenspitze verschwinden. */
    private void trimVanishing(boolean atStart, boolean atEnd) {
        int from = 0;
        int to = n;
        while (atEnd && to > from && length(to - 1) < VANISH_MM) {
            to--;
        }
        while (atStart && from < to && length(from) < VANISH_MM) {
            from++;
        }
        if (from > 0) {
            System.arraycopy(lx, from, lx, 0, to - from);
            System.arraycopy(ly, from, ly, 0, to - from);
            System.arraycopy(rx, from, rx, 0, to - from);
            System.arraycopy(ry, from, ry, 0, to - from);
        }
        n = to - from;
    }

    private double length(int i) {
        return Math.hypot(lx[i] - rx[i], ly[i] - ry[i]);
    }

    /** Entfernt die letzte Sprosse (etwa die Schlusssprosse eines Rings, die auf der ersten läge). */
    void dropLast() {
        if (n > 0) {
            n--;
        }
    }

    /**
     * Zugausgleich, Mindestbreite und Kurzstich-Versatz.
     *
     * @param pullMm  jede Sprosse wird an beiden Enden um so viel verlängert (Satin zieht
     *                den Stoff zusammen, die Säule würde sonst schmaler als gezeichnet)
     * @param minRung kürzere Sprossen werden auf diese Länge gebracht, soweit das Distanzfeld
     *                bis zum doppelten {@code pullMm} außerhalb Platz lässt — sonst fallen sie
     *                beim Sticken weg, wenn ihr Stich zu kurz bliebe
     */
    void finish(double pullMm, double minRung) {
        // Verbreitert wird höchstens bis zum ganzen Zugausgleich außerhalb (beide Schienen-
        // anteile): Winzige Sprossen an Spitzen stachen sonst bis 0,5 mm neben die Fläche.
        double outside = -2 * pullMm - 1e-9;
        for (int i = 0; i < n; i++) {
            double dx = lx[i] - rx[i];
            double dy = ly[i] - ry[i];
            double len = Math.hypot(dx, dy);
            double ux;
            double uy;
            if (len > 1e-9) {
                ux = dx / len;
                uy = dy / len;
            } else {
                // Sprosse der Länge null: wie die nächste echte Sprosse ausrichten.
                double[] u = fallbackDirection(i);
                ux = u[0];
                uy = u[1];
            }
            double gl = pullMm;
            double gr = pullMm;
            double extra = minRung - len - 2 * pullMm;
            if (extra > 0) {
                // Zur Mindestlänge: zu gleichen Teilen, wo eine Seite an die Grenze stößt,
                // übernimmt die andere den Rest.
                double roomL = room(lx[i], ly[i], ux, uy, pullMm, extra, outside);
                double roomR = room(rx[i], ry[i], -ux, -uy, pullMm, extra, outside);
                double half = 0.5 * extra;
                double el = Math.min(roomL, Math.max(half, extra - roomR));
                double er = Math.min(roomR, extra - el);
                gl += el;
                gr += er;
            }
            lx[i] += gl * ux;
            ly[i] += gl * uy;
            rx[i] -= gr * ux;
            ry[i] -= gr * uy;
        }
        inset(lx, ly, rx, ry, minRung);
        inset(rx, ry, lx, ly, minRung);
    }

    /**
     * Wie weit sich ein Sprossenende (x, y), das schon um {@code base} nach außen rückt, noch
     * in Richtung (ux, uy) verlängern lässt, ohne dass das Distanzfeld unter {@code floor}
     * fällt — höchstens {@code want}.
     */
    private double room(double x, double y, double ux, double uy, double base, double want, double floor) {
        double step = 0.02;
        double ok = 0;
        for (double t = step; t <= want + 1e-9; t += step) {
            double d = Math.min(t, want);
            if (field.sample(x + (base + d) * ux, y + (base + d) * uy) < floor) {
                break;
            }
            ok = d;
        }
        return ok;
    }

    private double[] fallbackDirection(int i) {
        for (int k = 1; k < n; k++) {
            for (int j : new int[]{i - k, i + k}) {
                if (j >= 0 && j < n && length(j) > 1e-9) {
                    return new double[]{(lx[j] - rx[j]) / length(j), (ly[j] - ry[j]) / length(j)};
                }
            }
        }
        return new double[]{1, 0};
    }

    /**
     * Kurzstich-Versatz auf Schiene (ax, ay): Liegt ein Einstich näher als
     * {@link #INSET_DIST_MM} an einem der letzten {@link #INSET_MEMORY} Einstiche
     * derselben Schiene, rückt er zur Gegenschiene — um die Stufe aus
     * {@link #INSET_LEVELS}, die ihn am weitesten von ihnen wegbringt. In einer
     * Innenkurve trifft es so jeden zweiten Einstich, in einem Fächer verteilen sich
     * die Löcher auf mehrere Stufen, statt einen Punkt zu zerstechen.
     */
    private void inset(double[] ax, double[] ay, double[] bx, double[] by, double minRung) {
        double[] hx = new double[INSET_MEMORY];
        double[] hy = new double[INSET_MEMORY];
        int count = 0;
        for (int i = 0; i < n; i++) {
            double best = 0;
            double bestDist = -1;
            // Keine Stufe darf die Sprosse unter die Mindestlänge kürzen; die Endsprossen
            // bleiben ganz — an ihnen schließen Knoten, Partnersäulen und Wege an.
            double maxLevel = i == 0 || i == n - 1 ? 0 : 1 - minRung / Math.max(minRung, length(i));
            for (double level : INSET_LEVELS) {
                if (level > maxLevel) {
                    break;
                }
                double px = ax[i] + level * (bx[i] - ax[i]);
                double py = ay[i] + level * (by[i] - ay[i]);
                double near = Double.MAX_VALUE;
                for (int k = 0; k < Math.min(count, INSET_MEMORY); k++) {
                    near = Math.min(near, Math.hypot(px - hx[k], py - hy[k]));
                }
                if (level == 0 && near >= INSET_DIST_MM) {
                    best = 0;
                    break;
                }
                if (near > bestDist + 1e-9) {
                    bestDist = near;
                    best = level;
                }
            }
            ax[i] += best * (bx[i] - ax[i]);
            ay[i] += best * (by[i] - ay[i]);
            hx[count % INSET_MEMORY] = ax[i];
            hy[count % INSET_MEMORY] = ay[i];
            count++;
        }
    }

    // --------------------------------------------------------------- Ausgabe

    /**
     * Stickt das Zickzack an {@code out}. Die Seite des letzten Einstichs wählt
     * {@code endLeft}; die Seite des ersten folgt daraus. So endet eine Säule an der
     * Schiene, von der aus es weitergeht, und die anschließende Verbindung bleibt kurz.
     * Kein Stich wird kürzer als {@code minStitch}: Liegt der erste Einstich so nah am
     * letzten Punkt von {@code out}, beginnt die Säule dort (oder bei der nächsten
     * Sprosse); Sprossen, deren Rückstich zu kurz würde (winzige Sprossen an Spitzen,
     * Gehrung und Schnittkante), fallen weg.
     */
    void emit(StitchPath out, boolean endLeft, double maxStepMm, double minStitch, byte kind) {
        // zigzag beginnt links und endet rechts; für ein Ende links die Seiten tauschen.
        double[] ax = endLeft ? rx : lx;
        double[] ay = endLeft ? ry : ly;
        double[] bx = endLeft ? lx : rx;
        double[] by = endLeft ? ly : ry;
        double[] kx = new double[n];
        double[] ky = new double[n];
        double[] mx = new double[n];
        double[] my = new double[n];
        int m = 0;
        boolean open = !out.isEmpty();
        double px = open ? out.lastX() : 0;
        double py = open ? out.lastY() : 0;
        for (int i = 0; i < n; i++) {
            double sx = ax[i];
            double sy = ay[i];
            if (open && Math.hypot(sx - px, sy - py) < minStitch) {
                // Die Sprosse beginnt am letzten Punkt — wenn sie dann noch lang genug ist.
                if (Math.hypot(bx[i] - px, by[i] - py) < minStitch) {
                    continue;
                }
                sx = px;
                sy = py;
            }
            kx[m] = sx;
            ky[m] = sy;
            mx[m] = bx[i];
            my[m] = by[i];
            m++;
            open = true;
            px = bx[i];
            py = by[i];
        }
        SatinStitcher.zigzag(kx, ky, mx, my, m, maxStepMm, kind, out);
    }

    /** Erster Einstich, wenn die Säule links ({@code endLeft}) bzw. rechts endet. */
    double[] firstPoint(boolean endLeft) {
        return endLeft ? new double[]{rx[0], ry[0]} : new double[]{lx[0], ly[0]};
    }

    /** Endet die Säule besser links, um danach (x, y) zu erreichen? */
    boolean endLeftToward(double x, double y) {
        int k = n - 1;
        return Math.hypot(lx[k] - x, ly[k] - y) < Math.hypot(rx[k] - x, ry[k] - y);
    }

    /** Mitte der ersten Sprosse — Ziel für die Schienenwahl am Ende des vorigen Beins. */
    double[] firstMid() {
        return new double[]{0.5 * (lx[0] + rx[0]), 0.5 * (ly[0] + ry[0])};
    }

    /** Mitte der letzten Sprosse. */
    double[] lastMid() {
        return new double[]{0.5 * (lx[n - 1] + rx[n - 1]), 0.5 * (ly[n - 1] + ry[n - 1])};
    }

    /**
     * Stickt Beine nacheinander (nach {@link #finish}); jedes endet an der Schiene zum
     * nächsten Bein hin, das letzte zu {@code next} (beliebig bei null).
     */
    static void emitAll(List<SatinColumn> legs, StitchPath out, double[] next, double maxStepMm, double minStitch,
                        byte kind) {
        for (int k = 0; k < legs.size(); k++) {
            legs.get(k).emit(out, endLeft(legs, k, next), maxStepMm, minStitch, kind);
        }
    }

    /** Erster Einstich von {@link #emitAll} — Ziel der Verbindung davor. */
    static double[] firstPoint(List<SatinColumn> legs, double[] next) {
        return legs.get(0).firstPoint(endLeft(legs, 0, next));
    }

    private static boolean endLeft(List<SatinColumn> legs, int k, double[] next) {
        double[] target = k + 1 < legs.size() ? legs.get(k + 1).firstMid() : next;
        return target == null || legs.get(k).endLeftToward(target[0], target[1]);
    }

    /**
     * Entfernt Verbindungspunkte, die näher als {@code minStitch} am vorigen Punkt liegen,
     * solange der Stich danach die Maschinengrenze einhält. Die Wegplanung sticht auf
     * jede Ecke ihres Weges; liegt eine Ecke gleich neben dem Start, entstünde ein
     * Kurzstich, der den Faden verknotet.
     */
    static StitchPath tidy(StitchPath p, double minStitch, double maxStepMm) {
        StitchPath out = new StitchPath(p.size());
        for (int i = 0; i < p.size(); i++) {
            if (i > 0 && i + 1 < p.size() && Kind.isConnector(p.kind(i)) && !out.isEmpty()
                    && Math.hypot(p.x(i) - out.lastX(), p.y(i) - out.lastY()) < minStitch
                    && Geo.cheb(out.lastX(), out.lastY(), p.x(i + 1), p.y(i + 1)) <= maxStepMm) {
                continue;
            }
            out.add(p.x(i), p.y(i), p.kind(i));
        }
        return out;
    }

    // ------------------------------------------------------------ Schienensuche

    /**
     * Läuft von (cx, cy) in Richtung (dx, dy), bis {@code f} auf {@code level} fällt,
     * höchstens bis {@code cap}; die Nullstelle wird halbiert eingegrenzt.
     *
     * @return Abstand in mm (0, wenn schon der Startpunkt nicht über dem Niveau liegt)
     */
    static double walkDown(FloatField f, double cx, double cy, double dx, double dy, double level, double cap) {
        double step = 0.5 / f.grid.ppm;
        double prev = 0;
        if (f.sample(cx, cy) <= level) {
            return 0;
        }
        while (prev < cap) {
            double t = Math.min(cap, prev + step);
            if (f.sample(cx + t * dx, cy + t * dy) <= level) {
                return bisect(f, cx, cy, dx, dy, level, prev, t, true);
            }
            prev = t;
        }
        return cap;
    }

    /**
     * Läuft von (cx, cy) in Richtung (dx, dy), bis {@code f} auf {@code level} steigt,
     * höchstens bis {@code cap}. Fällt {@code f} vorher wieder (Grat der Fläche),
     * endet der Lauf am Grat: Dort treffen sich die Bänder beider Seiten.
     */
    static double walkUp(FloatField f, double cx, double cy, double dx, double dy, double level, double cap) {
        double step = 0.5 / f.grid.ppm;
        double prev = 0;
        double best = f.sample(cx, cy);
        double bestT = 0;
        if (best >= level) {
            return 0;
        }
        while (prev < cap) {
            double t = Math.min(cap, prev + step);
            double v = f.sample(cx + t * dx, cy + t * dy);
            if (v >= level) {
                return bisect(f, cx, cy, dx, dy, level, prev, t, false);
            }
            if (v > best) {
                best = v;
                bestT = t;
            } else if (v < best - RIDGE_DROP_MM) {
                // Deutlich gefallen: Der Grat liegt hinter uns (kleines Rauschen der
                // Interpolation zählt nicht).
                return bestT;
            }
            prev = t;
        }
        return cap;
    }

    /** Grenzt den Übergang von f über/unter {@code level} zwischen lo und hi längs (dx, dy) ein. */
    static double bisect(FloatField f, double cx, double cy, double dx, double dy, double level,
                         double lo, double hi, boolean falling) {
        for (int it = 0; it < 8; it++) {
            double mid = 0.5 * (lo + hi);
            double v = f.sample(cx + mid * dx, cy + mid * dy);
            if ((v > level) == falling) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }
}
