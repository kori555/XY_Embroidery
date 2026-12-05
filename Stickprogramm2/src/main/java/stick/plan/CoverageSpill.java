package stick.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.stitch.Kind;

/**
 * Überstand einer Farbe: Wie weit ragt ihr Motivfaden über die Fläche hinaus, die sie
 * sticken darf? Rechenkern von {@link Coverage#spill}.
 *
 * <p>Erlaubt ist die Fläche, die die Planung der Farbe gibt — ihre Pixel in der
 * {@link LabelMap}, dazu die Pixel später gestickter Farben, deren Mitte höchstens
 * {@code overlapMm} von einem eigenen Pixel entfernt ist (wie die Überlappung der
 * Planung; nie in den Stoff) —, ringsum erweitert um den Zugausgleich
 * {@code pullCompMm}. Pixel gelten als Quadrate, der Rand liegt auf den Pixelkanten.</p>
 *
 * <p>Gezählt wird nur Motivfaden (FILL, UNDERLAY, SATIN, RUN, OUTLINE): Verbindungen
 * dürfen die Fläche verlassen, darüber urteilt {@link Visibility}. Die Länge wird alle
 * {@link #STEP_MM} abgetastet, je Tastpunkt mit dem Abstand seiner Pixelmitte (auf
 * 0,1 mm Raster höchstens 0,07 mm daneben); die Einstiche selbst werden genau gemessen.
 * Gesucht wird ohne Distanztransformation: Fast aller Faden liegt in erlaubten Pixeln, nur
 * für die übrigen wird ringsum nach dem nächsten erlaubten Pixel gesucht — so kostet die
 * Prüfung nicht die Fläche des ganzen Musters je Farbe.</p>
 */
final class CoverageSpill {

    /** Faden, der weiter als dies außerhalb der erlaubten Fläche liegt, zählt als Überstand (mm). */
    static final double TOLERANCE_MM = 0.3;
    /** Weiter wird nicht gesucht; fernere Einstiche zählen mit diesem Abstand (mm). */
    static final double SEARCH_MM = 5.0;
    /** Tastschritt entlang der Stiche (mm). */
    private static final double STEP_MM = 0.05;

    private static final byte UNKNOWN = 0;
    private static final byte ALLOWED = 1;
    private static final byte OUTSIDE = 2;

    private final LabelMap labels;
    private final Grid g;
    /** Zustand je Pixel für die aktuelle Farbe. */
    private final byte[] state;
    /** Abstand der Pixelmitte zur erlaubten Fläche in px (NaN = noch nicht gesucht). */
    private final float[] centreDist;
    /** Suchversätze {di, dj}, nach Abstand der Pixelmitten sortiert. */
    private final int[] offsets;
    private final double[] offsetDist;
    private final double searchPx;

    private int layer;
    private boolean[] later;
    private int[] overlapOffsets;

    /** Ergebnis je Farbe: Überstand (mm Faden), größter Einstichabstand und wo er liegt. */
    record Result(double spillMm, double maxSpillMm, double worstX, double worstY) {
    }

    CoverageSpill(LabelMap labels) {
        this.labels = labels;
        this.g = labels.grid;
        this.state = new byte[g.size()];
        this.centreDist = new float[g.size()];
        this.searchPx = SEARCH_MM * g.ppm;
        int r = (int) Math.ceil(searchPx) + 1;
        List<int[]> list = new ArrayList<>();
        for (int dj = -r; dj <= r; dj++) {
            for (int di = -r; di <= r; di++) {
                if (di * di + dj * dj <= r * r) {
                    list.add(new int[]{di, dj});
                }
            }
        }
        list.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
        offsets = new int[2 * list.size()];
        offsetDist = new double[list.size()];
        for (int k = 0; k < list.size(); k++) {
            offsets[2 * k] = list.get(k)[0];
            offsets[2 * k + 1] = list.get(k)[1];
            offsetDist[k] = Math.hypot(list.get(k)[0], list.get(k)[1]);
        }
    }

    /**
     * Misst eine Farbe.
     *
     * @param later     je Beschriftung: wird später als diese Farbe gestickt?
     * @param overlapMm Überlappung in später gestickte Farben
     * @param pullMm    Zugausgleich
     */
    Result measure(StitchList s, int layer, boolean[] later, double overlapMm, double pullMm) {
        this.layer = layer;
        this.later = later;
        Arrays.fill(state, UNKNOWN);
        Arrays.fill(centreDist, Float.NaN);
        double r = Math.max(0, overlapMm) * g.ppm;
        List<Integer> ov = new ArrayList<>();
        int ri = (int) Math.floor(r);
        for (int dj = -ri; dj <= ri; dj++) {
            for (int di = -ri; di <= ri; di++) {
                if (di * di + dj * dj <= r * r) {
                    ov.add(di);
                    ov.add(dj);
                }
            }
        }
        overlapOffsets = ov.stream().mapToInt(Integer::intValue).toArray();
        double limitPx = (Math.max(0, pullMm) + TOLERANCE_MM) * g.ppm;
        double spill = 0;
        double worst = 0;
        double wx = Double.NaN;
        double wy = Double.NaN;
        int prev = -1;
        for (int i = 0; i < s.size(); i++) {
            byte cmd = s.cmd(i);
            if (cmd == StitchList.TRIM || cmd == StitchList.COLOR_CHANGE) {
                prev = -1;
                continue;
            }
            if (!s.isNeedle(i)) {
                continue;
            }
            if (s.layer(i) == layer && isMotif(s.kind(i))) {
                double d = distancePx(s.x(i), s.y(i));
                if (d > worst) {
                    worst = d;
                    wx = s.x(i);
                    wy = s.y(i);
                }
                if (prev >= 0) {
                    spill += outsideLength(s.x(prev), s.y(prev), s.x(i), s.y(i), limitPx);
                }
            }
            prev = i;
        }
        double maxSpill = Math.max(0, worst / g.ppm - Math.max(0, pullMm));
        return new Result(spill, maxSpill, wx, wy);
    }

    /** Faden der Motivarten; Verbindungen und Vernähstiche zählen nicht. */
    static boolean isMotif(byte kind) {
        return kind == Kind.FILL || kind == Kind.UNDERLAY || kind == Kind.SATIN || kind == Kind.RUN
                || kind == Kind.OUTLINE;
    }

    /** Länge der Strecke a–b, deren Tastpunkte weiter als {@code limitPx} draußen liegen. */
    private double outsideLength(double ax, double ay, double bx, double by, double limitPx) {
        double len = Math.hypot(bx - ax, by - ay);
        int n = Math.max(1, (int) Math.ceil(len / STEP_MM));
        double piece = len / n;
        double out = 0;
        for (int k = 0; k < n; k++) {
            double t = (k + 0.5) / n;
            if (sampleDistancePx(ax + t * (bx - ax), ay + t * (by - ay)) > limitPx) {
                out += piece;
            }
        }
        return out;
    }

    /** Abstand eines Tastpunkts: der seiner Pixelmitte (je Pixel einmal gesucht). */
    private double sampleDistancePx(double x, double y) {
        int i = g.col(x);
        int j = g.row(y);
        if (!g.inside(i, j)) {
            return distancePx(x, y);
        }
        int p = j * g.w + i;
        if (allowed(p)) {
            return 0;
        }
        float c = centreDist[p];
        if (Float.isNaN(c)) {
            c = (float) distancePx(g.cx(i), g.cy(j));
            centreDist[p] = c;
        }
        return c;
    }

    /** Genauer Abstand (px) des Punkts zur erlaubten Fläche (Vereinigung der Pixelquadrate). */
    double distancePx(double x, double y) {
        double fx = (x - g.x0) * g.ppm;
        double fy = (y - g.y0) * g.ppm;
        int i = (int) Math.floor(fx);
        int j = (int) Math.floor(fy);
        double best = searchPx;
        for (int k = 0; k < offsetDist.length; k++) {
            // Der Punkt liegt höchstens eine halbe Diagonale neben der Mitte seines Pixels,
            // jedes Quadrat reicht eine halbe Diagonale über seine Mitte hinaus.
            if (offsetDist[k] - Math.sqrt(2) > best) {
                break;
            }
            int qi = i + offsets[2 * k];
            int qj = j + offsets[2 * k + 1];
            if (!g.inside(qi, qj) || !allowed(qj * g.w + qi)) {
                continue;
            }
            double dx = Math.max(0, Math.abs(fx - (qi + 0.5)) - 0.5);
            double dy = Math.max(0, Math.abs(fy - (qj + 0.5)) - 0.5);
            best = Math.min(best, Math.hypot(dx, dy));
            if (best == 0) {
                return 0;
            }
        }
        return best;
    }

    /** Darf die Farbe in Pixel p sticken (eigenes Pixel oder Überlappung in eine spätere Farbe)? */
    private boolean allowed(int p) {
        byte st = state[p];
        if (st != UNKNOWN) {
            return st == ALLOWED;
        }
        int l = labels.labels[p];
        boolean ok = l == layer;
        if (!ok && l >= 0 && l < later.length && later[l]) {
            int i = p % g.w;
            int j = p / g.w;
            for (int k = 0; k < overlapOffsets.length && !ok; k += 2) {
                int qi = i + overlapOffsets[k];
                int qj = j + overlapOffsets[k + 1];
                ok = g.inside(qi, qj) && labels.labels[qj * g.w + qi] == layer;
            }
        }
        state[p] = ok ? ALLOWED : OUTSIDE;
        return ok;
    }
}
