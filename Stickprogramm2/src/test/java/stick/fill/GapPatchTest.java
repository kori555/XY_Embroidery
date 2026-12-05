package stick.fill;

import stick.geom.Geo;
import stick.raster.Grid;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class GapPatchTest {

    /** Rechteck x 1…11, y 1…4 mm auf 12 × 6 mm bei 10 px/mm. */
    private static SatinKit.Scene rect() {
        Grid g = new Grid(120, 60, 10);
        boolean[] m = new boolean[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                m[j * g.w + i] = x > 1 && x < 11 && y > 1 && y < 4;
            }
        }
        return new SatinKit.Scene(m, g);
    }

    /** Senkrechte Sprossen im Abstand 0,4 über x 1,2…10,8, ohne die über [x0, x1]. */
    private static StitchPath rungs(double x0, double x1) {
        StitchPath p = new StitchPath();
        boolean up = true;
        for (double x = 1.2; x <= 10.8 + 1e-9; x += 0.4) {
            if (x > x0 && x < x1) {
                continue;
            }
            p.add(x, up ? 1.05 : 3.95, Kind.SATIN);
            p.add(x, up ? 3.95 : 1.05, Kind.SATIN);
            up = !up;
        }
        return p;
    }

    public void testGapIsFilledInside() {
        SatinKit.Scene sc = rect();
        StitchPath before = rungs(4.5, 6.5);
        Grid rg = sc.region.grid;
        Check.isTrue(GapPatch.uncovered(before, sc.region)[rg.row(3.0) * rg.w + rg.col(5.5)], "Lücke bei x 5,5 vorher offen");
        StitchPath after = GapPatch.apply(before, sc.region, sc.ctx, 0.4, Kind.SATIN);
        Check.isTrue(after.size() > before.size(), "Stiche ergänzt");
        boolean[] open = GapPatch.uncovered(after, sc.region);
        int left = 0;
        for (boolean b : open) {
            left += b ? 1 : 0;
        }
        Check.equal(0, left, "keine ungedeckten Pixel mehr");
        Check.isTrue(after.x(0) == before.x(0) && after.y(0) == before.y(0), "Anfang bleibt");
        Check.isTrue(after.lastX() == before.lastX() && after.lastY() == before.lastY(), "Ende bleibt");
        for (int i = 1; i < after.size(); i++) {
            Check.atMost(sc.ctx.maxStepMm() + 1e-9, Geo.cheb(after.x(i - 1), after.y(i - 1), after.x(i), after.y(i)),
                    "Maschinengrenze bei " + i);
            Check.atLeast(sc.ctx.minStitchMm() - 1e-9,
                    Math.hypot(after.x(i) - after.x(i - 1), after.y(i) - after.y(i - 1)), "kein Kurzstich bei " + i);
            if (!Kind.isConnector(after.kind(i))) {
                Check.atLeast(-1e-6, sc.region.sdfAt(after.x(i), after.y(i)), "Einstich in der Fläche bei " + i);
            }
        }
    }

    public void testCoveredPathStaysUnchanged() {
        SatinKit.Scene sc = rect();
        StitchPath full = rungs(99, 99);
        Check.isTrue(GapPatch.apply(full, sc.region, sc.ctx, 0.4, Kind.SATIN) == full, "nichts zu stopfen");
    }
}
