package stick.plan;

import java.util.ArrayList;
import java.util.List;

import stick.fill.FillContext;
import stick.fill.FillGenerator;
import stick.fill.Region;
import stick.geom.Geo;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.OutlineType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;

/**
 * Testbausteine für die Planung: synthetische Beschriftungen und ein einfacher
 * Reihen-Generator, der den {@link FillGenerator}-Vertrag einhält (die echten
 * Füllungen entstehen parallel und sind hier nicht nötig).
 */
final class PlannerFixtures {

    static final double PPM = 10;

    private PlannerFixtures() {
    }

    /** Eine Form je Farbe: {@code shapes[k]} liefert true, wenn (x, y) in mm zur Farbe k gehört. */
    interface Shape {
        boolean contains(double x, double y);
    }

    static Shape disc(double cx, double cy, double r) {
        return (x, y) -> Math.hypot(x - cx, y - cy) <= r;
    }

    static Shape ring(double cx, double cy, double r0, double r1) {
        return (x, y) -> {
            double d = Math.hypot(x - cx, y - cy);
            return d > r0 && d <= r1;
        };
    }

    static Shape rect(double x0, double y0, double x1, double y1) {
        return (x, y) -> x >= x0 && x < x1 && y >= y0 && y < y1;
    }

    static Shape union(Shape... parts) {
        return (x, y) -> {
            for (Shape s : parts) {
                if (s.contains(x, y)) {
                    return true;
                }
            }
            return false;
        };
    }

    /**
     * Beschriftung auf {@code wMm × hMm}; spätere Formen überschreiben frühere. Die
     * Farben werden von {@link LabelMap#of} nach Fläche umnummeriert.
     */
    static LabelMap labels(double wMm, double hMm, int[] rgb, Shape... shapes) {
        Grid g = new Grid((int) Math.round(wMm * PPM), (int) Math.round(hMm * PPM), PPM);
        int[] lab = new int[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                int l = -1;
                for (int k = 0; k < shapes.length; k++) {
                    if (shapes[k].contains(g.cx(i), g.cy(j))) {
                        l = k;
                    }
                }
                lab[g.index(i, j)] = l;
            }
        }
        return LabelMap.of(g, lab, rgb);
    }

    /** Einfache Generatoren für alle Sticharten: Reihen; kein Rand, keine Unterlage. */
    static PlanFills rows() {
        return new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                return new RowFill();
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                return null;
            }

            @Override
            public FillGenerator underlay() {
                return (region, style, ctx, start, end) -> new StitchPath();
            }
        };
    }

    /**
     * Die echten Generatoren, wo sie schon fertig sind; Platzhalter (werfen
     * {@link UnsupportedOperationException}) ersetzt der Reihen-Testgenerator bzw. „kein Rand".
     * Nur für Sichtprüfungen mit dem Stand der anderen Teams.
     */
    static PlanFills realOrRows() {
        return new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                return fallback(PlanFills.STANDARD.fill(type), new RowFill());
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                FillGenerator g = PlanFills.STANDARD.outline(type);
                return g == null ? null : fallback(g, (region, style, ctx, start, end) -> new StitchPath());
            }

            @Override
            public FillGenerator underlay() {
                return fallback(PlanFills.STANDARD.underlay(), (region, style, ctx, start, end) -> new StitchPath());
            }
        };
    }

    private static FillGenerator fallback(FillGenerator real, FillGenerator spare) {
        return (region, style, ctx, start, end) -> {
            try {
                return real.generate(region, style, ctx, start, end);
            } catch (UnsupportedOperationException e) {
                return spare.generate(region, style, ctx, start, end);
            }
        };
    }

    /** Wie {@code base}, misst aber die Zeit in den Generatoren (ns, aufsummiert). */
    static PlanFills timed(long[] nanos) {
        return timed(rows(), nanos);
    }

    static PlanFills timed(PlanFills base, long[] nanos) {
        return new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                FillGenerator g = base.fill(type);
                return (region, style, ctx, start, end) -> {
                    long t = System.nanoTime();
                    StitchPath p = g.generate(region, style, ctx, start, end);
                    nanos[0] += System.nanoTime() - t;
                    return p;
                };
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                return base.outline(type);
            }

            @Override
            public FillGenerator underlay() {
                return base.underlay();
            }
        };
    }

    /**
     * Waagerechte Reihen im Abstand {@code style.spacingMm}, abwechselnd hin und her;
     * Wenden bis 2 mm innerhalb der Fläche direkt, sonst über {@code ctx.travel}. Wie
     * die echten Füllungen endet der Generator am Ziel: Mit {@code end} ist die letzte
     * Reihe die, die dem Ziel am nächsten liegt — erst die Reihen auf der einen Seite von
     * ihr, dann (Fahrt unter den noch offenen Reihen) die der anderen Seite zu ihr hin.
     * Ohne Ziel eine Bahn, beginnend an der Seite, die {@code start} näher liegt.
     */
    static final class RowFill implements FillGenerator {

        @Override
        public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
            Grid g = region.grid;
            int step = Math.max(1, (int) Math.round(style.spacingMm * g.ppm));
            List<double[]> rows = new ArrayList<>();
            for (int j = step / 2; j < g.h; j += step) {
                int i = 0;
                while (i < g.w) {
                    if (!region.mask[j * g.w + i]) {
                        i++;
                        continue;
                    }
                    int a = i;
                    while (i < g.w && region.mask[j * g.w + i]) {
                        i++;
                    }
                    rows.add(new double[]{g.cx(a), g.cx(i - 1), g.cy(j)});
                }
            }
            if (rows.isEmpty()) {
                return new StitchPath();
            }
            List<double[]> seq = order(rows, start, end);
            int m = seq.size();
            boolean[] right = new boolean[m];
            if (end != null) {
                double[] last = seq.get(m - 1);
                boolean r = Math.abs(end[0] - last[1]) <= Math.abs(end[0] - last[0]);
                for (int k = m - 1; k >= 0; k--, r = !r) {
                    right[k] = r;
                }
            } else {
                boolean r = start == null || Math.abs(start[0] - seq.get(0)[0]) <= Math.abs(start[0] - seq.get(0)[1]);
                for (int k = 0; k < m; k++, r = !r) {
                    right[k] = r;
                }
            }
            double len = Math.min(style.stitchMm, ctx.maxStepMm());
            StitchPath p = new StitchPath();
            for (int k = 0; k < m; k++) {
                double[] r = seq.get(k);
                double ax = right[k] ? r[0] : r[1];
                double bx = right[k] ? r[1] : r[0];
                double y = r[2];
                if (p.isEmpty()) {
                    p.add(ax, y, Kind.FILL);
                } else if (Geo.dist(p.lastX(), p.lastY(), ax, y) <= 2.0 && inside(region, p.lastX(), p.lastY(), ax, y)) {
                    p.add(ax, y, Kind.FILL);
                } else {
                    ctx.travel.travelTo(p, ax, y, Kind.TRAVEL);
                }
                int from = p.size() - 1;
                int n = Math.max(1, (int) Math.ceil(Math.abs(bx - ax) / len));
                for (int q = 1; q <= n; q++) {
                    p.add(ax + (bx - ax) * q / n, y, Kind.FILL);
                }
                ctx.sewn(p, from, p.size());
                ctx.cancel.check();
            }
            if (end != null && Geo.dist(p.lastX(), p.lastY(), end[0], end[1]) > 1e-3) {
                ctx.travel.travelTo(p, end[0], end[1], Kind.TRAVEL);
            }
            return p;
        }

        /** Reihenfolge der Reihen (von oben nach unten gelistet), siehe Klassenbeschreibung. */
        private static List<double[]> order(List<double[]> rows, double[] start, double[] end) {
            int n = rows.size();
            List<double[]> seq = new ArrayList<>(rows);
            boolean startTop = start != null && Math.abs(start[1] - rows.get(0)[2])
                    <= Math.abs(start[1] - rows.get(n - 1)[2]);
            if (end == null) {
                if (start != null && !startTop) {
                    java.util.Collections.reverse(seq);
                }
                return seq;
            }
            int k = 0;
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                double[] r = rows.get(i);
                double dx = Math.max(0, Math.max(r[0] - end[0], end[0] - r[1]));
                double d = Math.hypot(dx, r[2] - end[1]);
                if (d < best) {
                    best = d;
                    k = i;
                }
            }
            boolean topFirst = start != null ? startTop : k >= n - 1 - k;
            seq.clear();
            if (topFirst) {
                seq.addAll(rows.subList(0, k));
                for (int i = n - 1; i >= k; i--) {
                    seq.add(rows.get(i));
                }
            } else {
                for (int i = n - 1; i > k; i--) {
                    seq.add(rows.get(i));
                }
                seq.addAll(rows.subList(0, k + 1));
            }
            return seq;
        }

        private static boolean inside(Region r, double ax, double ay, double bx, double by) {
            int n = (int) Math.ceil(Geo.dist(ax, ay, bx, by) / 0.1);
            for (int k = 0; k <= n; k++) {
                double t = n == 0 ? 0 : (double) k / n;
                if (r.sdfAt(ax + t * (bx - ax), ay + t * (by - ay)) < -0.1) {
                    return false;
                }
            }
            return true;
        }
    }
}
