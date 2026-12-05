package stick.fill;

import java.util.Locale;

import stick.geom.Polyline;
import stick.raster.Grid;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class UnderlayFillTest {

    private static LayerStyle style(UnderlayType t) {
        LayerStyle st = new LayerStyle();
        st.fill = FillType.TATAMI;
        st.underlay = t;
        return st;
    }

    public void testNoneAndNarrowGiveEmptyPath() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        Check.isTrue(new UnderlayFill().generate(sc.region, style(UnderlayType.NONE), sc.ctx, null, null).isEmpty(),
                "keine Unterlage verlangt");
        Grid g = new Grid(300, 100, TatamiFixtures.PPM);
        // 3 mm breit < 2 · 0,6 + 2,0 = 3,2 mm.
        TatamiFixtures.Scene thin = new TatamiFixtures.Scene(
                TatamiFixtures.raster(TatamiFixtures.rect(2, 3, 28, 6), g), g);
        Check.isTrue(new UnderlayFill().generate(thin.region, style(UnderlayType.BOTH), thin.ctx, null, null).isEmpty(),
                "zu schmal für eine Unterlage");
    }

    public void testBothStaysInsetAndEdgeComesFirst() {
        for (String shape : TatamiFixtures.shapes().keySet()) {
            TatamiFixtures.Scene sc = TatamiFixtures.scene(shape);
            LayerStyle st = style(UnderlayType.BOTH);
            double[] b = sc.region.bounds;
            TatamiStats stats = new TatamiStats();
            StitchPath p = new UnderlayFill().generate(sc.region, st, sc.ctx, new double[]{b[0], b[1]}, null, stats);
            TatamiFixtures.Metrics m = TatamiFixtures.measure(p, sc.grid, sc.mask, Kind.UNDERLAY, sc.machine.minStitchMm);
            System.out.printf(Locale.ROOT, "  %-9s %s | %s%n", shape, m, stats);
            Check.isTrue(p.size() > 20, shape + ": Unterlage vorhanden");
            Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, shape + ": größte Bewegung");
            Check.equal(0, m.shortStitches - m.shortTurns, shape + ": keine zu kurzen Stiche außer Wenden");
            Check.equal(0.0, stats.onTopMm + stats.bareMm, shape + ": Verbindungen der Unterlage verdeckt");
            int edgePoints = 0;
            for (int i = 0; i < p.size(); i++) {
                byte k = p.kind(i);
                Check.isTrue(k == Kind.UNDERLAY || k == Kind.TRAVEL, shape + ": Art");
                double d = sc.region.sdfAt(p.x(i), p.y(i));
                if (k == Kind.UNDERLAY) {
                    Check.atLeast(st.underlayInsetMm - 0.15, d, shape + ": Unterlage bleibt eingerückt");
                }
                if (i < 30 && Math.abs(d - st.underlayInsetMm) < 0.15) {
                    edgePoints++;
                }
            }
            Check.atLeast(25, edgePoints, shape + ": erst der Kantenlauf");
        }
    }

    public void testFillOnlyRowsAtOffsetAngleAndSpacing() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        LayerStyle st = style(UnderlayType.FILL);
        st.angleDeg = 0;
        StitchPath p = new UnderlayFill().generate(sc.region, st, sc.ctx, null, null);
        int vertical = 0;
        double rowMm = 0;
        for (int i = 1; i < p.size(); i++) {
            double dx = Math.abs(p.x(i) - p.x(i - 1));
            double dy = Math.abs(p.y(i) - p.y(i - 1));
            if (p.kind(i) == Kind.UNDERLAY && dx < 1e-9 && dy > 1) {
                Check.near(0.0, Math.IEEEremainder(p.x(i) - st.underlaySpacingMm / 2, st.underlaySpacingMm), 1e-9,
                        "Reihen senkrecht (0° + 90°) auf dem 2-mm-Raster");
                Check.atMost(UnderlayFill.FILL_STITCH_MM + 1e-9, dy, "Stichlänge der Unterlage");
                vertical++;
                rowMm += dy;
            }
        }
        Check.isTrue(vertical > 100, "Reihen vorhanden: " + vertical);
        // Fläche der eingerückten Scheibe / Reihenabstand ≈ Reihenlänge.
        double expected = Math.PI * Math.pow(20 - st.underlayInsetMm, 2) / st.underlaySpacingMm;
        Check.near(expected, rowMm, 0.1 * expected, "Reihenlänge passt zu Fläche und Abstand");
    }

    public void testUnderlayIsNotMarkedSewn() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        new UnderlayFill().generate(sc.region, style(UnderlayType.BOTH), sc.ctx, null, null);
        double[] cls = sc.cost.classify(Polyline.of(12, 30, 48, 30.1));
        Check.near(0.0, cls[1], 1e-9, "nach der Unterlage gilt nichts als genäht");
    }
}
