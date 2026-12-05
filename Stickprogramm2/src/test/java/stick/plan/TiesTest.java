package stick.plan;

import stick.raster.Grid;
import stick.route.CostGrid;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class TiesTest {

    public void testForwardAlongSeamAroundCorner() {
        StitchPath p = new StitchPath();
        p.add(0, 0, Kind.FILL);
        p.add(0.5, 0, Kind.FILL);
        p.add(0.5, 2, Kind.FILL);
        double[] q = Ties.forward(p, 0.8, 0.3);
        Check.near(0.5, q[0], 1e-12, "um die Ecke");
        Check.near(0.3, q[1], 1e-12, "0,8 mm Bogenlänge");
        StitchPath tiny = new StitchPath();
        tiny.add(0, 0, Kind.FILL);
        tiny.add(0.1, 0, Kind.FILL);
        Check.isTrue(Ties.forward(tiny, 0.8, 0.3) == null, "zu kurze Naht: kein Punkt");
        StitchPath shortOne = new StitchPath();
        shortOne.add(0, 0, Kind.FILL);
        shortOne.add(0.5, 0, Kind.FILL);
        Check.near(0.5, Ties.forward(shortOne, 0.8, 0.3)[0], 1e-12, "kürzere Naht: ihr Ende");
    }

    public void testBackwardStopsAtCommand() {
        StitchList l = new StitchList();
        l.stitch(10, 0, Kind.FILL, 0);
        l.add(StitchList.COLOR_CHANGE, 10, 0, Kind.PAUSE_TRAVEL, 0);
        l.stitch(0, 0, Kind.FILL, 0);
        l.stitch(2, 0, Kind.FILL, 0);
        double[] q = Ties.backward(l, 0.8, 0.3);
        Check.near(1.2, q[0], 1e-12, "0,8 mm zurück");
        StitchList m = new StitchList();
        m.stitch(10, 0, Kind.FILL, 0);
        m.add(StitchList.TRIM, 10, 0, Kind.PAUSE_TRAVEL, 0);
        m.stitch(0, 0, Kind.FILL, 0);
        m.stitch(0.5, 0, Kind.FILL, 0);
        Check.near(0, Ties.backward(m, 0.8, 0.3)[0], 1e-12, "nicht über den Schnitt hinaus");
    }

    public void testChoosePrefersStitchedCells() {
        Grid g = new Grid(100, 100, 10);
        int[] owner = new int[g.size()];
        for (int p = 0; p < owner.length; p++) {
            owner[p] = g.cy(p / g.w) < 5 ? 0 : -1;
        }
        CostGrid c = new CostGrid(g, owner, 1, 0.25);
        double[] seam = {2, 3};
        Check.isTrue(Ties.choose(seam, 2, 2, 0.8, c, 0) == seam, "Naht auf der Fläche: bleibt");
        double[] q = Ties.choose(new double[]{2, 5.8}, 2, 4.9, 0.8, c, 0);
        Check.isTrue(q[1] < 5, "Naht auf Stoff: Ausweichpunkt auf der Fläche");
        Check.near(0.8, Math.hypot(q[0] - 2, q[1] - 4.9), 1e-9, "im Vernähabstand");
        StitchList out = new StitchList();
        Ties.emit(out, 1, 1, new double[]{1.8, 1}, 0);
        Check.equal(4, out.size(), "q, a, q, a");
        Check.near(1, out.x(3), 1e-12, "endet in a");
    }

    /** Am Musterrand: Punkte jenseits des Rasters sind Stoff, auch wenn die Randzelle gestickt ist. */
    public void testChooseNeverLeavesTheGrid() {
        Grid g = new Grid(100, 100, 10);
        int[] owner = new int[g.size()];
        for (int p = 0; p < owner.length; p++) {
            owner[p] = p % g.w >= 95 ? 0 : -1;
        }
        CostGrid c = new CostGrid(g, owner, 1, 0.25);
        Check.equal(-1, c.ownerAtMm(10.7, 5), "rechts außerhalb: Stoff");
        Check.equal(0, c.ownerAt(c.cellX(10.7), c.cellY(5)), "geklemmt: die Randzelle");
        Check.equal(0, c.ownerAtMm(9.9, 5), "Randstreifen");
        Check.isFalse(c.contains(-0.01, 5) || c.contains(5, 10.0), "Ränder");
        double[] q = Ties.choose(null, 9.9, 5.0, 0.8, c, 0);
        Check.isTrue(c.contains(q[0], q[1]) && c.ownerAtMm(q[0], q[1]) == 0,
                "auf dem Streifen: " + q[0] + ", " + q[1]);
        Check.near(0.8, Math.hypot(q[0] - 9.9, q[1] - 5), 1e-9, "im Vernähabstand");
        double[] seamOut = {10.6, 5};
        double[] r = Ties.choose(seamOut, 9.9, 5.0, 0.8, c, 0);
        Check.isTrue(r != seamOut && c.contains(r[0], r[1]), "Nahtpunkt außerhalb wird nicht genommen");
        // Nur Stoff ringsum: zuletzt eine Richtung im Raster, nicht +x hinaus.
        java.util.Arrays.fill(owner, -1);
        CostGrid bare = new CostGrid(g, owner, 1, 0.25);
        double[] b = Ties.choose(null, 9.9, 5.0, 0.8, bare, 0);
        Check.isTrue(bare.contains(b[0], b[1]), "ohne Fläche: trotzdem im Raster");
    }
}
