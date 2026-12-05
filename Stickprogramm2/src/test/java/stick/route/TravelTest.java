package stick.route;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.Grid;
import stick.settings.Machine;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class TravelTest {

    /** Rechtecke {x0, y0, x1, y1} (mm) je Ebene auf 40 × 30 mm, 10 px/mm. */
    static CostGrid grid(double[][]... layers) {
        Grid g = new Grid(400, 300, 10);
        int[] owner = new int[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                int o = -1;
                for (int l = 0; l < layers.length && o < 0; l++) {
                    for (double[] r : layers[l]) {
                        if (g.cx(i) >= r[0] && g.cx(i) < r[2] && g.cy(j) >= r[1] && g.cy(j) < r[3]) {
                            o = l;
                        }
                    }
                }
                owner[g.index(i, j)] = o;
            }
        }
        CostGrid c = new CostGrid(g, owner, layers.length, 0.25);
        for (int l = 0; l < layers.length; l++) {
            c.setLayerInfo(l, l, true, 0x404040);
        }
        c.setCurrent(0);
        return c;
    }

    private static CostGrid block() {
        return grid(new double[][]{{5, 5, 35, 25}});
    }

    private static void markRows(CostGrid c, double x0, double x1, double y0, double y1) {
        for (double y = y0; y <= y1 + 1e-9; y += 0.4) {
            c.markSewn(Polyline.of(x0, y, x1, y), 0.4);
        }
    }

    public void testStraightWhenCheap() {
        Travel t = new Travel(block(), new Machine());
        Polyline shortOne = t.route(10, 10, 11.5, 10.5);
        Check.equal(2, shortOne.size(), "kurz und billig: gerade");
        Polyline longOne = t.route(8, 8, 30, 20);
        Check.equal(8.0, longOne.x(0), "Start exakt");
        Check.equal(20.0, longOne.lastY(), "Ende exakt");
        Check.atMost(1.01 * Geo.dist(8, 8, 30, 20), longOne.length(), "gleichmäßige Fläche: fast gerade");
    }

    public void testAvoidsSewnBandWhenDetourExists() {
        CostGrid c = block();
        markRows(c, 10, 30, 13, 17);
        Travel t = new Travel(c, new Machine());
        Polyline p = t.route(20, 9, 20, 21);
        double[] cls = c.classify(p);
        Check.atMost(0.05, cls[1], "nicht über das genähte Band");
        Check.near(0, cls[2], 1e-9, "nicht auf den Stoff");
        Check.isTrue(c.pathCost(p) < c.pathCost(Polyline.of(20, 9, 20, 21)), "Umweg billiger als quer");
        StitchPath s = new StitchPath();
        s.add(20, 9, Kind.FILL);
        t.stitch(p, Kind.TRAVEL, s, true);
        Check.atMost(new Machine().maxStepMm(), s.maxChebyshev(), "Maschinengrenze");
        Polyline sewn = new Polyline();
        for (int i = 0; i < s.size(); i++) {
            sewn.add(s.x(i), s.y(i));
            if (i > 0) {
                Check.atMost(2.0 + 1e-9, Geo.dist(s.x(i - 1), s.y(i - 1), s.x(i), s.y(i)), "Stichlänge");
            }
        }
        Check.atMost(0.2, c.classify(sewn)[1], "auch die Stiche meiden das Band");
        Check.near(0, Geo.dist(20, 21, s.lastX(), s.lastY()), 1e-12, "endet exakt in b");
    }

    public void testCrossesSewnWhenOnlyBareDetour() {
        CostGrid c = block();
        markRows(c, 5, 35, 13, 17);
        Travel t = new Travel(c, new Machine());
        Polyline p = t.route(20, 9, 20, 21);
        double[] cls = c.classify(p);
        Check.near(0, cls[2], 1e-9, "lieber obenauf als auf blankem Stoff");
        Check.atMost(5.5, cls[1], "quer, nicht längs über das Band");
    }

    public void testHidesUnderLaterLayerInsteadOfBare() {
        // Zwei Inseln der Ebene 0, dazwischen 16 mm Stoff; darunter verbindet sie ein Band der späteren Ebene 1.
        CostGrid c = grid(new double[][]{{2, 10, 12, 20}, {28, 10, 38, 20}}, new double[][]{{2, 20, 38, 26}});
        Travel t = new Travel(c, new Machine());
        Polyline p = t.route(7, 15, 33, 15);
        double[] cls = c.classify(p);
        Check.atMost(0.3, cls[2], "kein blanker Stoff");
        Check.atLeast(20, cls[0], "verdeckt unter der späteren Farbe");
    }

    public void testTravelToAppendsWithoutDuplicate() {
        Travel t = new Travel(block(), new Machine());
        StitchPath out = new StitchPath();
        out.add(8, 8, Kind.FILL);
        t.travelTo(out, 20, 20, Kind.TRAVEL);
        Check.isTrue(Geo.dist(out.x(0), out.y(0), out.x(1), out.y(1)) > 0.1, "Start nicht doppelt");
        Check.equal(20.0, out.lastX(), "Ziel x");
        Check.equal(20.0, out.lastY(), "Ziel y");
        for (int i = 1; i < out.size(); i++) {
            Check.equal(Kind.TRAVEL, out.kind(i), "Art");
        }
        StitchPath empty = new StitchPath();
        t.travelTo(empty, 3, 4, Kind.TRAVEL);
        Check.equal(1, empty.size(), "leerer Pfad: nur das Ziel");
    }

    public void testStitchHitsCorners() {
        Travel t = new Travel(block(), new Machine());
        StitchPath out = new StitchPath();
        t.stitch(Polyline.of(10, 10, 20, 10, 20, 17), Kind.TRAVEL, out, false);
        boolean corner = false;
        for (int i = 0; i < out.size(); i++) {
            corner |= Geo.dist(out.x(i), out.y(i), 20, 10) < 1e-9;
        }
        Check.isTrue(corner, "Einstich auf der Ecke");
        Check.equal(10, out.size(), "5 + 4 Stiche à 2,0 / 1,75 mm");
    }
}
