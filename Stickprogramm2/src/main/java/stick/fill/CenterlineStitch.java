package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.stitch.Kind;
import stick.stitch.Running;
import stick.stitch.StitchPath;

/**
 * Laufstich-Einstiche und Verbindungen für Mittellinie und Kontur: {@link Running#stitch}
 * bzw. {@link FillContext#travel}, danach zu kurze Stiche verschmolzen.
 *
 * <p>Warum nachträglich: Die Toleranz in Kurven verkürzt Stiche, bis die Sehne nah
 * genug an der Kurve liegt. An engen, geglätteten Ecken kleiner Buchstaben (Radius
 * weniger Zehntelmillimeter) entstehen so mehrere Stummelstiche je Ecke, die auf der
 * Maschine den Faden verknoten.</p>
 */
final class CenterlineStitch {

    /** Kürzer ist kein Stich, sondern ein doppelter Einstich. */
    private static final double EPS_MM = 1e-6;

    private CenterlineStitch() {
    }

    /** Einstiche entlang {@code path}, erster und letzter Punkt exakt dessen Enden. */
    static Polyline run(Polyline path, double stitchMm, double tolMm, double maxStepMm, double minStitchMm) {
        StitchPath tmp = new StitchPath();
        Running.stitch(path, stitchMm, tolMm, maxStepMm, (byte) 0, tmp, false);
        double[] xs = new double[tmp.size()];
        double[] ys = new double[tmp.size()];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = tmp.x(i);
            ys[i] = tmp.y(i);
        }
        return mergeShort(xs, ys, minStitchMm, maxStepMm);
    }

    /**
     * Verbindung vom letzten Punkt von {@code out} nach (x, y) über
     * {@link FillContext#travel} (Art TRAVEL), ihre zu kurzen Stiche verschmolzen —
     * an Knicken des Umwegs schneidet das Zerlegen sonst Stummel ab.
     */
    static void travel(StitchPath out, double x, double y, FillContext ctx) {
        int from = out.size() - 1;
        ctx.travel.travelTo(out, x, y, Kind.TRAVEL);
        int n = out.size() - from;
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = out.x(from + i);
            ys[i] = out.y(from + i);
        }
        Polyline merged = mergeShort(xs, ys, ctx.minStitchMm(), ctx.maxStepMm());
        for (int i = 1; i < n; i++) {
            out.removeLast();
        }
        for (int i = 1; i < merged.size(); i++) {
            out.add(merged.x(i), merged.y(i), Kind.TRAVEL);
        }
    }

    /**
     * Verschmilzt Stiche unter {@code minMm}, den kürzesten zuerst: Von seinen
     * beiden Endpunkten fällt der, dessen Wegfall die Linie am wenigsten verbiegt
     * (Abstand zur neuen Sehne) — so bleibt die Spitze eines Blitzes stehen und der
     * Punkt daneben geht. Die Kettenenden (Knoten, Einstieg) bleiben immer; ein
     * einzelner zu kurzer Stich zwischen ihnen bleibt, ebenso jeder, dessen
     * Verschmelzen die Maschinengrenze überschritte.
     */
    private static Polyline mergeShort(double[] xs, double[] ys, double minMm, double maxStepMm) {
        int n = xs.length;
        boolean[] gone = new boolean[n];
        int[] prev = new int[n];
        int[] next = new int[n];
        for (int i = 0; i < n; i++) {
            prev[i] = i - 1;
            next[i] = i + 1;
        }
        while (true) {
            int bi = -1;
            double bd = minMm;
            for (int i = 1; i < n; i++) {
                if (!gone[i] && prev[i] >= 0 && !blocked(xs, ys, prev, next, i, n, maxStepMm)) {
                    double d = Math.hypot(xs[i] - xs[prev[i]], ys[i] - ys[prev[i]]);
                    if (d < bd) {
                        bd = d;
                        bi = i;
                    }
                }
            }
            if (bi < 0) {
                break;
            }
            int drop = pick(xs, ys, prev, next, prev[bi], bi, n, maxStepMm);
            gone[drop] = true;
            next[prev[drop]] = next[drop];
            if (next[drop] < n) {
                prev[next[drop]] = prev[drop];
            }
        }
        Polyline out = new Polyline(n);
        for (int i = 0; i < n; i++) {
            if (!gone[i]) {
                out.add(xs[i], ys[i]);
            }
        }
        return out;
    }

    /** Lässt sich der Stich, der in Punkt i endet, durch Weglassen eines seiner Enden verschmelzen? */
    private static boolean blocked(double[] xs, double[] ys, int[] prev, int[] next, int i, int n, double maxStep) {
        return pick(xs, ys, prev, next, prev[i], i, n, maxStep) < 0;
    }

    /** Welcher der Punkte a, b (Nachbarn) fällt: der mit kleinerer Abweichung; −1 = keiner darf. */
    private static int pick(double[] xs, double[] ys, int[] prev, int[] next, int a, int b, int n, double maxStep) {
        double da = removable(xs, ys, prev[a], a, next[a], n, maxStep);
        double db = removable(xs, ys, prev[b], b, next[b], n, maxStep);
        if (da < 0 && db < 0) {
            return -1;
        }
        return db < 0 || (da >= 0 && da <= db) ? a : b;
    }

    /**
     * Abweichung, wenn Punkt k zwischen p und q wegfällt; −1, wenn er bleiben muss
     * (Kettenende, Maschinengrenze, oder p und q fielen zusammen — bei winzigen Ringen).
     */
    private static double removable(double[] xs, double[] ys, int p, int k, int q, int n, double maxStep) {
        double cheb = p < 0 || q >= n ? -1 : Geo.cheb(xs[p], ys[p], xs[q], ys[q]);
        if (cheb > maxStep || cheb < EPS_MM) {
            return -1;
        }
        return Geo.distToSegment(xs[k], ys[k], xs[p], ys[p], xs[q], ys[q]);
    }

}
