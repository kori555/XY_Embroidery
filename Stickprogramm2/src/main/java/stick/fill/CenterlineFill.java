package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.Running;
import stick.stitch.StitchPath;

import java.util.ArrayList;
import java.util.List;

/**
 * Mittellinie: ein Laufstich auf dem Skelett dünner Striche, als eine durchgehende Naht.
 *
 * <p>Ablauf: Mittelliniennetz der Fläche ({@link SkelNet}: Skelett, Sporne gekappt,
 * geglättet) → jede Kante einmal in Laufstiche zerlegt → offener Briefträgerweg
 * ({@link PostmanRoute}) über das Netz, geradeaus durch Kreuzungen → die Kanten in
 * Wegreihenfolge aneinandergehängt. Muss eine Kante zweimal genäht werden, sticht
 * der zweite Durchgang exakt in die Löcher des ersten, rückwärts: Der doppelte Faden
 * liegt genau aufeinander und wirkt wie eine etwas kräftigere Linie. So gibt es in
 * einem zusammenhängenden Strichnetz keine einzige Verbindung neben der Linie.</p>
 *
 * <p>Der Weg beginnt am Netzpunkt, der {@code start} am nächsten liegt, und endet am
 * Netzpunkt nächst {@code end} — was dafür doppelt genäht werden muss, entscheidet
 * dieselbe Paarung, die auch die übrigen Verdopplungen wählt.</p>
 */
public final class CenterlineFill implements FillGenerator {

    /** Sporne unter dieser Länge (mm) sind Skelett-Artefakte, keine Striche … */
    static final double PRUNE_MIN_MM = 0.8;
    /** … ebenso Sporne unter so vielen typischen Strichbreiten. */
    static final double PRUNE_WIDTHS = 1.5;
    /** Größte Abweichung eines Stichs von der geglätteten Mittellinie. */
    static final double TOL_MM = 0.1;
    /** Über diese Bogenlänge wird die Richtung eines Arms an einer Kreuzung gemessen. */
    static final double ARM_MM = 1.0;
    /** Ein Netz, das kürzer ist, wird als Heftstich gestochen (Punkt, Fleck). */
    static final double TACK_MM = 0.6;

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        double prune = Math.max(PRUNE_MIN_MM, PRUNE_WIDTHS * region.medianWidthMm);
        SkelNet net = SkelNet.of(region, prune, ctx.minStitchMm()).stitched(style.runStitchMm, TOL_MM,
                ctx.maxStepMm(), ctx.minStitchMm());
        List<SkelNet> parts = new ArrayList<>(net.components());
        StitchPath out = new StitchPath();
        double[] cur = start;
        while (!parts.isEmpty()) {
            ctx.cancel.check();
            SkelNet part = parts.remove(nearest(parts, cur));
            StitchPath seam = parts.isEmpty() ? sew(part, ctx, cur, end) : sew(part, ctx, cur, null);
            if (style.runRepeats > 1) {
                seam = Running.bean(seam, style.runRepeats);
            }
            int from = out.size();
            if (from > 0) {
                CenterlineStitch.travel(out, seam.x(0), seam.y(0), ctx);
                from = out.size() - 1;
            }
            out.append(seam);
            ctx.sewn(out, from, out.size());
            cur = new double[]{out.lastX(), out.lastY()};
        }
        return out;
    }

    /** Index des Teilnetzes, das {@code p} am nächsten liegt (ohne p: das erste). */
    private static int nearest(List<SkelNet> parts, double[] p) {
        if (p == null) {
            return 0;
        }
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < parts.size(); i++) {
            double d = parts.get(i).distanceTo(p[0], p[1]);
            if (d < bd) {
                bd = d;
                best = i;
            }
        }
        return best;
    }

    /** Ein zusammenhängendes Netz als eine Naht (Art RUN). */
    private static StitchPath sew(SkelNet net, FillContext ctx, double[] start, double[] end) {
        if (net.totalLength() < TACK_MM) {
            return tack(net, ctx.minStitchMm());
        }
        int s = start == null ? -1 : net.nodeNearest(start[0], start[1]);
        int e = end == null ? -1 : net.nodeNearest(end[0], end[1]);
        int m = net.edgeCount();
        int[] ea = new int[m];
        int[] eb = new int[m];
        double[] len = new double[m];
        for (int i = 0; i < m; i++) {
            ea[i] = net.edgeA[i];
            eb[i] = net.edgeB[i];
            len[i] = net.length(i);
        }
        int[] steps = PostmanRoute.route(net.nodes, ea, eb, len, net.armDirections(ARM_MM), s, e, ctx.cancel);
        StitchPath seam = new StitchPath();
        for (int code : steps) {
            Polyline p = net.edges.get(code >> 1);
            boolean reverse = (code & 1) != 0;
            int n = p.size();
            for (int k = seam.isEmpty() ? 0 : 1; k < n; k++) {
                int i = reverse ? n - 1 - k : k;
                seam.add(p.x(i), p.y(i), Kind.RUN);
            }
        }
        return seam;
    }

    /**
     * Heftstich für ein winziges Netz (Punkt, Fleck): zwei Stiche hin und zurück
     * durch seine Mitte, längs seiner Ausdehnung, mindestens so lang wie der
     * kürzeste erlaubte Stich.
     */
    private static StitchPath tack(SkelNet net, double minStitch) {
        double cx = 0;
        double cy = 0;
        for (int v = 0; v < net.nodes; v++) {
            cx += net.nodeX[v] / net.nodes;
            cy += net.nodeY[v] / net.nodes;
        }
        double ux = 1;
        double uy = 0;
        double extent = 0;
        for (int v = 0; v < net.nodes; v++) {
            double d = Geo.dist(cx, cy, net.nodeX[v], net.nodeY[v]);
            if (d > extent) {
                extent = d;
                ux = (net.nodeX[v] - cx) / d;
                uy = (net.nodeY[v] - cy) / d;
            }
        }
        double half = Math.max(0.5 * minStitch + 0.05, Math.min(extent, 0.5 * TACK_MM));
        StitchPath p = new StitchPath(3);
        p.add(cx - half * ux, cy - half * uy, Kind.RUN);
        p.add(cx + half * ux, cy + half * uy, Kind.RUN);
        p.add(cx - half * ux, cy - half * uy, Kind.RUN);
        return p;
    }
}
