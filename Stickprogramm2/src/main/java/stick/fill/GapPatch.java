package stick.fill;

import stick.geom.Geo;
import stick.raster.Grid;
import stick.raster.Edt;
import stick.stitch.Kind;
import stick.stitch.StitchPath;

import java.util.ArrayList;
import java.util.List;

/**
 * Stopft Lücken, die eine Füllung offen lässt: zusammenhängende Flecken der Fläche,
 * deren Pixel weiter als {@link #COVER_MM} von jedem Motivstich liegen — Zwickel neben
 * Verzweigungen und Klecksen, Ecken, die keine Sprosse erreicht. Dort schiene sonst der
 * Stoff durch.
 *
 * <p>Jeder Fleck ab {@link #MIN_AREA_MM2} bekommt ein kleines Zickzack quer zu seiner
 * Längsachse (Sprossen im Abstand {@code spacing}, je {@link #OVERLAP_MM} über seinen
 * Rand hinaus, aber nie aus der Fläche). Eingefügt wird es dort, wo der Faden dem Fleck
 * am nächsten kommt — auch mitten auf einem Stich, der dafür geteilt wird: hinüber, das
 * Zickzack, zurück zum selben Punkt. Anfang und Ende des Fadens bleiben, wie sie sind.</p>
 */
final class GapPatch {

    /** Pixel weiter als dies von jedem Motivstich gelten als ungedeckt (wie die Abdeckungsprüfung). */
    static final double COVER_MM = 0.3;
    /** Kleinere Flecken bleiben (mm²): unsichtbar klein. */
    static final double MIN_AREA_MM2 = 0.12;
    /** So weit reichen die Sprossen über den Fleck hinaus in den gedeckten Nachbarn. */
    private static final double OVERLAP_MM = 0.2;
    /** Bis zu dieser Entfernung wird der Fleck direkt angestochen, sonst über die Wegplanung. */
    private static final double DIRECT_MM = 1.0;
    /** Schrittweite, mit der Sprossenenden in die Fläche zurückgezogen werden. */
    private static final double CLIP_STEP_MM = 0.02;

    private GapPatch() {
    }

    /**
     * Ein Zickzack für einen Fleck. Angehängt an Punkt {@code at} des Fadens, oder mit
     * {@code split} an den Punkt (sx, sy) auf dem Stich, der in Punkt {@code at} endet —
     * der Stich wird dort geteilt.
     */
    private record Patch(int at, boolean split, double sx, double sy, List<double[]> points) {
    }

    /**
     * Faden mit gestopften Lücken ({@code path} selbst, wenn es keine gibt).
     *
     * @param spacing Sprossenabstand im Zickzack
     * @param kind    Art der neuen Stiche (etwa SATIN oder FILL)
     */
    static StitchPath apply(StitchPath path, Region region, FillContext ctx, double spacing, byte kind) {
        if (path.size() < 3) {
            return path;
        }
        Grid g = region.grid;
        boolean[] open = uncovered(path, region);
        double px2 = g.mmPerPx() * g.mmPerPx();
        List<Patch> patches = new ArrayList<>();
        SegmentIndex index = null;
        int[] stack = new int[256];
        for (int p0 = 0; p0 < open.length; p0++) {
            if (!open[p0]) {
                continue;
            }
            // Fleck per Flutfüllung (8er-Nachbarn) nur über ungedeckte Pixel: kostet die Fleckgröße.
            int n = 0;
            stack[n++] = p0;
            open[p0] = false;
            int[] pixels = new int[16];
            int count = 0;
            while (n > 0) {
                int q = stack[--n];
                if (count == pixels.length) {
                    pixels = java.util.Arrays.copyOf(pixels, count * 2);
                }
                pixels[count++] = q;
                int qi = q % g.w;
                int qj = q / g.w;
                for (int dj = -1; dj <= 1; dj++) {
                    for (int di = -1; di <= 1; di++) {
                        int ni = qi + di;
                        int nj = qj + dj;
                        if ((di | dj) == 0 || !g.inside(ni, nj) || !open[nj * g.w + ni]) {
                            continue;
                        }
                        open[nj * g.w + ni] = false;
                        if (n == stack.length) {
                            stack = java.util.Arrays.copyOf(stack, n * 2);
                        }
                        stack[n++] = nj * g.w + ni;
                    }
                }
            }
            if (count * px2 < MIN_AREA_MM2) {
                continue;
            }
            ctx.cancel.check();
            List<double[]> rows = zigzag(region, java.util.Arrays.copyOf(pixels, count), spacing, ctx.minStitchMm());
            if (rows.isEmpty()) {
                continue;
            }
            if (index == null) {
                index = new SegmentIndex(path);
            }
            patches.add(attach(path, index, rows, ctx.minStitchMm()));
        }
        if (patches.isEmpty()) {
            return path;
        }
        // Je Punkt erst die Flecken, die den Stich davor teilen, dann die am Punkt selbst.
        patches.sort((a, b) -> a.at != b.at ? Integer.compare(a.at, b.at) : Boolean.compare(b.split, a.split));
        StitchPath out = new StitchPath(path.size() + 64 * patches.size());
        int next = 0;
        for (int i = 0; i < path.size(); i++) {
            while (next < patches.size() && patches.get(next).at == i && patches.get(next).split) {
                Patch p = patches.get(next++);
                out.add(p.sx, p.sy, path.kind(i));
                sew(out, p, p.sx, p.sy, path.x(i), path.y(i), kind, ctx);
            }
            out.add(path.x(i), path.y(i), path.kind(i));
            while (next < patches.size() && patches.get(next).at == i) {
                Patch p = patches.get(next++);
                sew(out, p, path.x(i), path.y(i), path.x(i + 1), path.y(i + 1), kind, ctx);
            }
        }
        return out;
    }

    /**
     * Stickt ein Zickzack ab dem letzten Punkt von {@code out} (= Anschluss (ax, ay)) und kehrt
     * zum Anschluss zurück — außer der nächste Stich des Fadens (nach (nx, ny)) geht auch so.
     */
    private static void sew(StitchPath out, Patch p, double ax, double ay, double nx, double ny, byte kind,
                            FillContext ctx) {
        int from = out.size() - 1;
        double[] q0 = p.points.get(0);
        moveTo(out, q0[0], q0[1], kind, ctx);
        for (double[] q : p.points) {
            stitchTo(out, q[0], q[1], kind, ctx);
        }
        boolean skip = Math.hypot(ax - out.lastX(), ay - out.lastY()) < ctx.minStitchMm()
                && Math.hypot(nx - out.lastX(), ny - out.lastY()) >= ctx.minStitchMm()
                && Geo.cheb(out.lastX(), out.lastY(), nx, ny) <= ctx.maxStepMm();
        if (!skip) {
            moveTo(out, ax, ay, kind, ctx);
            if (Math.hypot(ax - out.lastX(), ay - out.lastY()) > 1e-9) {
                // Zu kurz für einen eigenen Stich: den Anschluss trotzdem treffen, sonst liefe
                // der nächste Stich des Fadens von hier aus schräg.
                out.add(ax, ay, kind);
            }
        }
        ctx.sewn(out, from, out.size());
    }

    /**
     * Pixel der Maske ohne Motivstich im Umkreis {@link #COVER_MM}: Die Stiche werden ins
     * Raster gezeichnet, eine Distanztransformation misst den Abstand jedes Pixels zum
     * nächsten gestochenen — von Pixelmitte zu Pixelmitte; der Stich liegt bis zu einer
     * halben Pixeldiagonale neben der Mitte seines Pixels, darum so viel großzügiger: Als
     * ungedeckt gilt nur, was sicher weiter als {@link #COVER_MM} entfernt ist.
     */
    static boolean[] uncovered(StitchPath path, Region region) {
        Grid g = region.grid;
        boolean[] free = new boolean[g.size()];
        java.util.Arrays.fill(free, true);
        double step = 0.5 / g.ppm;
        for (int k = 1; k < path.size(); k++) {
            byte kd = path.kind(k);
            if (Kind.isConnector(kd) || kd == Kind.TIE) {
                continue;
            }
            double ax = path.x(k - 1);
            double ay = path.y(k - 1);
            double bx = path.x(k);
            double by = path.y(k);
            int m = Math.max(1, (int) Math.ceil(Math.hypot(bx - ax, by - ay) / step));
            for (int t = 0; t <= m; t++) {
                double f = (double) t / m;
                int i = g.col(ax + f * (bx - ax));
                int j = g.row(ay + f * (by - ay));
                if (g.inside(i, j)) {
                    free[j * g.w + i] = false;
                }
            }
        }
        float[] d = Edt.distanceToBackground(free, g.w, g.h, false);
        double limit = COVER_MM * g.ppm + 0.5 * Math.sqrt(2);
        boolean[] open = new boolean[g.size()];
        for (int p = 0; p < open.length; p++) {
            open[p] = region.mask[p] && d[p] > limit;
        }
        return open;
    }

    /**
     * Sprossen über einen Fleck (seine Pixel): quer zur Längsachse (Hauptachse der
     * Pixelverteilung), gleichmäßig über seine Länge verteilt, jede über die Pixel ihres
     * Streifens plus {@link #OVERLAP_MM}, die Enden in die Fläche zurückgezogen; je Sprosse
     * {px, py, qx, qy}, der Reihe nach. Sprossen kürzer als der kürzeste Stich fallen weg.
     */
    private static List<double[]> zigzag(Region region, int[] pixels, double spacing, double minStitch) {
        Grid g = region.grid;
        double sx = 0;
        double sy = 0;
        for (int p : pixels) {
            sx += g.cx(p % g.w);
            sy += g.cy(p / g.w);
        }
        double mx = sx / pixels.length;
        double my = sy / pixels.length;
        double cxx = 0;
        double cyy = 0;
        double cxy = 0;
        for (int p : pixels) {
            double dx = g.cx(p % g.w) - mx;
            double dy = g.cy(p / g.w) - my;
            cxx += dx * dx;
            cyy += dy * dy;
            cxy += dx * dy;
        }
        // Längsachse a; die Sprossen laufen quer dazu (Richtung b).
        double angle = 0.5 * Math.atan2(2 * cxy, cxx - cyy);
        double ax = Math.cos(angle);
        double ay = Math.sin(angle);
        double bx = -ay;
        double by = ax;
        double half = 0.5 * g.mmPerPx();
        double lo = Double.MAX_VALUE;
        double hi = -Double.MAX_VALUE;
        for (int p : pixels) {
            double t = (g.cx(p % g.w) - mx) * ax + (g.cy(p / g.w) - my) * ay;
            lo = Math.min(lo, t - half);
            hi = Math.max(hi, t + half);
        }
        int rungs = Math.max(1, (int) Math.ceil((hi - lo) / spacing));
        double step = (hi - lo) / rungs;
        double[] from = new double[rungs];
        double[] to = new double[rungs];
        java.util.Arrays.fill(from, Double.MAX_VALUE);
        java.util.Arrays.fill(to, -Double.MAX_VALUE);
        for (int p : pixels) {
            double px = g.cx(p % g.w) - mx;
            double py = g.cy(p / g.w) - my;
            double t = px * ax + py * ay;
            double u = px * bx + py * by;
            int k = Math.min(rungs - 1, Math.max(0, (int) Math.floor((t - lo) / step)));
            from[k] = Math.min(from[k], u - half);
            to[k] = Math.max(to[k], u + half);
        }
        List<double[]> out = new ArrayList<>();
        for (int k = 0; k < rungs; k++) {
            if (from[k] > to[k]) {
                continue;
            }
            double t = lo + (k + 0.5) * step;
            double cx = mx + t * ax;
            double cy = my + t * ay;
            double[] p = inside(region, cx, cy, bx, by, from[k] - OVERLAP_MM, to[k] + OVERLAP_MM, true);
            double[] q = inside(region, cx, cy, bx, by, to[k] + OVERLAP_MM, from[k] - OVERLAP_MM, false);
            if (p == null || q == null || Math.hypot(q[0] - p[0], q[1] - p[1]) < minStitch) {
                continue;
            }
            out.add(new double[]{p[0], p[1], q[0], q[1]});
        }
        return out;
    }

    /**
     * Einstiche über die Sprossen, beginnend am Ende {@code fromLast}. Ist der Fleck lang,
     * geht es hin über jede zweite Sprosse und zurück über die übrigen: Der Faden endet
     * wieder am Anfang, statt über den fertigen Fleck zurückzulaufen.
     */
    private static List<double[]> points(List<double[]> rows, boolean fromLast) {
        int n = rows.size();
        List<Integer> order = new ArrayList<>(n);
        double[] r0 = rows.get(0);
        double[] r1 = rows.get(n - 1);
        double span = Math.hypot(0.5 * (r1[0] + r1[2] - r0[0] - r0[2]), 0.5 * (r1[1] + r1[3] - r0[1] - r0[3]));
        if (n >= 3 && span > DIRECT_MM) {
            for (int k = 0; k < n; k += 2) {
                order.add(k);
            }
            for (int k = (n - 1) % 2 == 0 ? n - 2 : n - 1; k >= 1; k -= 2) {
                order.add(k);
            }
        } else {
            for (int k = 0; k < n; k++) {
                order.add(k);
            }
        }
        List<double[]> out = new ArrayList<>(2 * n);
        boolean flip = false;
        for (int k : order) {
            double[] r = rows.get(fromLast ? n - 1 - k : k);
            out.add(flip ? new double[]{r[2], r[3]} : new double[]{r[0], r[1]});
            out.add(flip ? new double[]{r[0], r[1]} : new double[]{r[2], r[3]});
            flip = !flip;
        }
        return out;
    }

    /**
     * Sprossenende auf der Geraden (cx, cy) + u·(bx, by): bei u = {@code start}, so weit
     * Richtung {@code other} zurückgezogen, bis es in der Fläche liegt; null, wenn nie.
     */
    private static double[] inside(Region region, double cx, double cy, double bx, double by, double start,
                                   double other, boolean increasing) {
        double dir = increasing ? 1 : -1;
        for (double u = start; dir * (other - u) >= 0; u += dir * CLIP_STEP_MM) {
            double x = cx + u * bx;
            double y = cy + u * by;
            if (region.sdfAt(x, y) >= 0) {
                return new double[]{x, y};
            }
        }
        return null;
    }

    /**
     * Anschluss des Zickzacks: die Stelle auf einem Motivstich des Fadens, die der ersten
     * oder letzten Sprosse am nächsten liegt (bei langen Satinsprossen mitten auf dem Stich,
     * nicht an einem Einstich). Liegt sie näher als der kürzeste Stich an einem Einstich,
     * wird dort angeschlossen. Das Zickzack beginnt am näheren Ende ({@link #points}).
     */
    private static Patch attach(StitchPath path, SegmentIndex index, List<double[]> rows, double minStitch) {
        double[] r0 = rows.get(0);
        double[] r1 = rows.get(rows.size() - 1);
        double[] a = {0.5 * (r0[0] + r0[2]), 0.5 * (r0[1] + r0[3])};
        double[] b = {0.5 * (r1[0] + r1[2]), 0.5 * (r1[1] + r1[3])};
        int n = path.size();
        double[] ha = index.nearest(a[0], a[1]);
        double[] hb = index.nearest(b[0], b[1]);
        boolean fromB = hb[2] < ha[2];
        double[] h = fromB ? hb : ha;
        int best = (int) h[0];
        double bestT = h[1];
        List<double[]> zig = points(rows, fromB);
        double px = path.x(best - 1);
        double py = path.y(best - 1);
        double qx = path.x(best);
        double qy = path.y(best);
        double len = Math.hypot(qx - px, qy - py);
        if (bestT * len >= minStitch && (1 - bestT) * len >= minStitch) {
            return new Patch(best, true, px + bestT * (qx - px), py + bestT * (qy - py), zig);
        }
        // Am näheren Einstich anschließen — nie am letzten, dort endet der Faden.
        int at = bestT * len < minStitch || best == n - 1 ? best - 1 : best;
        return new Patch(at, false, path.x(at), path.y(at), zig);
    }

    /** Stich(e) der Art {@code kind} zum Punkt, geteilt an der Maschinengrenze; zu kurze entfallen. */
    private static void stitchTo(StitchPath out, double x, double y, byte kind, FillContext ctx) {
        double ox = out.lastX();
        double oy = out.lastY();
        if (Math.hypot(x - ox, y - oy) < ctx.minStitchMm()) {
            return;
        }
        int pieces = Math.max(1, (int) Math.ceil(Geo.cheb(ox, oy, x, y) / ctx.maxStepMm()));
        for (int m = 1; m <= pieces; m++) {
            double f = (double) m / pieces;
            out.add(ox + f * (x - ox), oy + f * (y - oy), kind);
        }
    }

    /** Anschluss zum Punkt: direkt, wenn nah und kurz genug, sonst über die Wegplanung; zu kurze entfallen. */
    private static void moveTo(StitchPath out, double x, double y, byte kind, FillContext ctx) {
        double d = Math.hypot(x - out.lastX(), y - out.lastY());
        if (d < ctx.minStitchMm()) {
            return;
        }
        if (d <= DIRECT_MM && Geo.cheb(out.lastX(), out.lastY(), x, y) <= ctx.maxStepMm()) {
            out.add(x, y, kind);
        } else {
            ctx.travel.travelTo(out, x, y, Kind.TRAVEL);
        }
    }

    /**
     * Motivstiche des Fadens in einem Zellraster (1 mm), für die Suche nach dem nächsten
     * Stich: Ein Faden hat zehntausende Stiche, ein Muster hunderte Flecken.
     */
    private static final class SegmentIndex {
        private static final double CELL_MM = 1.0;
        private final StitchPath path;
        private final double x0;
        private final double y0;
        private final int cols;
        private final int rows;
        private final int[] start;
        private final int[] items;

        SegmentIndex(StitchPath path) {
            this.path = path;
            double minX = Double.MAX_VALUE;
            double minY = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE;
            double maxY = -Double.MAX_VALUE;
            for (int i = 0; i < path.size(); i++) {
                minX = Math.min(minX, path.x(i));
                minY = Math.min(minY, path.y(i));
                maxX = Math.max(maxX, path.x(i));
                maxY = Math.max(maxY, path.y(i));
            }
            x0 = minX;
            y0 = minY;
            cols = (int) Math.floor((maxX - minX) / CELL_MM) + 1;
            rows = (int) Math.floor((maxY - minY) / CELL_MM) + 1;
            int[] count = new int[cols * rows + 1];
            for (int pass = 0; pass < 2; pass++) {
                int[] fill = pass == 1 ? java.util.Arrays.copyOf(count, count.length) : null;
                int[] out = pass == 1 ? new int[count[count.length - 1]] : null;
                for (int k = 1; k < path.size(); k++) {
                    if (!motif(k)) {
                        continue;
                    }
                    int i0 = col(Math.min(path.x(k - 1), path.x(k)));
                    int i1 = col(Math.max(path.x(k - 1), path.x(k)));
                    int j0 = row(Math.min(path.y(k - 1), path.y(k)));
                    int j1 = row(Math.max(path.y(k - 1), path.y(k)));
                    for (int j = j0; j <= j1; j++) {
                        for (int i = i0; i <= i1; i++) {
                            if (pass == 0) {
                                count[j * cols + i + 1]++;
                            } else {
                                out[fill[j * cols + i]++] = k;
                            }
                        }
                    }
                }
                if (pass == 0) {
                    for (int c = 1; c < count.length; c++) {
                        count[c] += count[c - 1];
                    }
                } else {
                    items = out;
                    start = count;
                    return;
                }
            }
            throw new IllegalStateException();
        }

        private boolean motif(int k) {
            byte kd = path.kind(k);
            return !Kind.isConnector(kd) && kd != Kind.TIE;
        }

        private int col(double x) {
            return Math.max(0, Math.min(cols - 1, (int) Math.floor((x - x0) / CELL_MM)));
        }

        private int row(double y) {
            return Math.max(0, Math.min(rows - 1, (int) Math.floor((y - y0) / CELL_MM)));
        }

        /**
         * Nächster Motivstich zu (x, y): {Index des Stichendes, Lage t ∈ [0, 1] auf dem Stich,
         * Abstand}; bei Gleichstand der früheste Stich. Ohne Motivstich {1, 0, ∞}.
         */
        double[] nearest(double x, double y) {
            int ci = (int) Math.floor((x - x0) / CELL_MM);
            int cj = (int) Math.floor((y - y0) / CELL_MM);
            double bestD = Double.MAX_VALUE;
            int best = -1;
            double bestT = 0;
            int maxR = Math.max(cols, rows) + Math.max(Math.abs(ci), Math.abs(cj));
            for (int r = 0; r <= maxR; r++) {
                // Alles jenseits von Ring r liegt mindestens (r − 1) Zellen weit.
                if (best >= 0 && (r - 1) * CELL_MM > bestD) {
                    break;
                }
                for (int j = cj - r; j <= cj + r; j++) {
                    for (int i = ci - r; i <= ci + r; i++) {
                        if (Math.max(Math.abs(i - ci), Math.abs(j - cj)) != r || i < 0 || j < 0 || i >= cols
                                || j >= rows) {
                            continue;
                        }
                        int c = j * cols + i;
                        for (int e = start[c]; e < start[c + 1]; e++) {
                            int k = items[e];
                            double px = path.x(k - 1);
                            double py = path.y(k - 1);
                            double qx = path.x(k);
                            double qy = path.y(k);
                            double t = Geo.projectOnSegment(x, y, px, py, qx, qy);
                            double d = Math.hypot(px + t * (qx - px) - x, py + t * (qy - py) - y);
                            if (d < bestD || (d == bestD && k < best)) {
                                bestD = d;
                                best = k;
                                bestT = t;
                            }
                        }
                    }
                }
            }
            return best < 0 ? new double[]{1, 0, Double.POSITIVE_INFINITY} : new double[]{best, bestT, bestD};
        }
    }
}
