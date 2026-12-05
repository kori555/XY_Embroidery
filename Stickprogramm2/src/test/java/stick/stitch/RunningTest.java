package stick.stitch;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.testkit.Check;

public class RunningTest {

    public void testCircleToleranceAndStep() {
        double r = 5;
        int n = 720;
        Polyline c = new Polyline(n);
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n;
            c.add(10 + r * Math.cos(a), 10 + r * Math.sin(a));
        }
        c.closed = true;
        StitchPath out = new StitchPath();
        double tol = 0.1;
        Running.stitch(c, 3.0, tol, 3.4, Kind.RUN, out, false);
        Check.near(0, Geo.dist(out.x(0), out.y(0), out.lastX(), out.lastY()), 1e-9, "zurück am Start");
        Check.atMost(3.4, out.maxChebyshev(), "Maschinengrenze");
        double worst = 0;
        double shortest = Double.MAX_VALUE;
        for (int i = 1; i < out.size(); i++) {
            worst = Math.max(worst, chordDeviation(c, out.x(i - 1), out.y(i - 1), out.x(i), out.y(i)));
            shortest = Math.min(shortest, Geo.dist(out.x(i - 1), out.y(i - 1), out.x(i), out.y(i)));
        }
        Check.atMost(tol + 1e-9, worst, "Sehnenabweichung");
        // Sehne mit Pfeilhöhe 0,1 mm auf r = 5: 1,99 mm — die Stiche sollen fast so lang werden.
        Check.atLeast(1.6, shortest, "Stiche nicht unnötig kurz");
    }

    public void testSquareCornersAreNeedlePoints() {
        Polyline sq = Polyline.of(0, 0, 10, 0, 10, 10, 0, 10);
        sq.closed = true;
        StitchPath out = new StitchPath();
        Running.stitch(sq, 3.0, 0.2, 3.4, Kind.RUN, out, false);
        double[][] corners = {{10, 0}, {10, 10}, {0, 10}, {0, 0}};
        for (double[] k : corners) {
            boolean hit = false;
            for (int i = 0; i < out.size(); i++) {
                hit |= Geo.dist(out.x(i), out.y(i), k[0], k[1]) < 1e-9;
            }
            Check.isTrue(hit, "Einstich auf Ecke " + k[0] + "/" + k[1]);
        }
        Check.equal(17, out.size(), "je Kante 4 Stiche à 2,5 mm plus Start");
    }

    public void testDenseSquareCornersOnly() {
        Polyline sq = Polyline.of(0, 0, 10, 0, 10, 10, 0, 10);
        sq.closed = true;
        StitchPath out = new StitchPath();
        Running.stitch(Geo.densify(sq, 0.1), 3.0, 0.2, 3.4, Kind.RUN, out, false);
        Check.equal(17, out.size(), "dicht gestützt: gleiche Stiche wie mit vier Ecken");
    }

    public void testPixelStaircaseHasNoCorners() {
        // Diagonale als 0,1-mm-Pixeltreppe: jeder Stützpunkt knickt um 90°, keine echte Ecke.
        Polyline stairs = new Polyline();
        for (int i = 0; i < 100; i++) {
            stairs.add(i * 0.1, i * 0.1);
            stairs.add((i + 1) * 0.1, i * 0.1);
        }
        stairs.add(10, 10);
        StitchPath out = new StitchPath();
        Running.stitch(stairs, 2.0, 0.1, 3.4, Kind.RUN, out, false);
        // Die Treppe ist √2-mal länger als ihre Sehne: 2 mm Bogen ≈ 1,41 mm Stich.
        for (int i = 1; i < out.size(); i++) {
            Check.atLeast(1.35, Geo.dist(out.x(i - 1), out.y(i - 1), out.x(i), out.y(i)), "keine Stummelstiche");
        }
        // Treppe mit echter Ecke: waagerecht, dann senkrecht — die Nadel trifft die Ecke.
        Polyline ell = new Polyline();
        for (int i = 0; i <= 50; i++) {
            ell.add(i * 0.1, (i % 2) * 0.05);
        }
        for (int i = 1; i <= 50; i++) {
            ell.add(5 + (i % 2) * 0.05, i * 0.1);
        }
        StitchPath l = new StitchPath();
        Running.stitch(ell, 2.0, 0.1, 3.4, Kind.RUN, l, false);
        double near = Double.MAX_VALUE;
        for (int i = 0; i < l.size(); i++) {
            near = Math.min(near, Geo.dist(l.x(i), l.y(i), 5, 0));
        }
        Check.atMost(0.11, near, "Einstich an der Ecke trotz Zacken");
    }

    public void testStraightEvenSpacing() {
        StitchPath out = new StitchPath();
        Running.stitch(Polyline.of(0, 0, 10, 0), 3.0, 0.2, 3.4, Kind.RUN, out, false);
        Check.equal(5, out.size(), "4 gleiche Stiche");
        for (int i = 1; i < out.size(); i++) {
            Check.near(2.5, out.x(i) - out.x(i - 1), 1e-9, "Stichlänge");
        }
    }

    public void testShallowCornerIsNotSplitButFollowed() {
        // 30°-Knick: keine Ecke, die Toleranz hält den Stich trotzdem nah am Zug.
        Polyline p = Polyline.of(0, 0, 5, 0, 5 + 5 * Math.cos(Math.toRadians(30)), 5 * Math.sin(Math.toRadians(30)));
        StitchPath out = new StitchPath();
        Running.stitch(p, 3.0, 0.1, 3.4, Kind.RUN, out, false);
        for (int i = 1; i < out.size(); i++) {
            Check.atMost(0.1 + 1e-9, chordDeviationOpen(p, out.x(i - 1), out.y(i - 1), out.x(i), out.y(i)),
                    "Abweichung am flachen Knick");
        }
    }

    public void testLongStitchCappedByMachine() {
        StitchPath out = new StitchPath();
        Running.stitch(Polyline.of(0, 0, 20, 7), 5.0, 0.2, 3.4, Kind.RUN, out, false);
        Check.atMost(3.4 + 1e-9, out.maxChebyshev(), "Grenze statt Stichlänge");
    }

    public void testSkipFirstAndTinyPath() {
        StitchPath out = new StitchPath();
        out.add(0, 0, Kind.FILL);
        Running.stitch(Polyline.of(0, 0, 6, 0), 3.0, 0.2, 3.4, Kind.RUN, out, true);
        Check.equal(3, out.size(), "Start nicht doppelt");
        StitchPath one = new StitchPath();
        Running.stitch(Polyline.of(1, 1), 3.0, 0.2, 3.4, Kind.RUN, one, false);
        Check.equal(1, one.size(), "Einzelpunkt");
    }

    public void testBean() {
        StitchPath in = new StitchPath();
        Running.stitch(Polyline.of(0, 0, 10, 0, 10, 4), 2.0, 0.2, 3.4, Kind.RUN, in, false);
        StitchPath same = Running.bean(in, 1);
        Check.equal(in.size(), same.size(), "1 = unverändert");
        StitchPath triple = Running.bean(in, 3);
        Check.near(3 * in.length(), triple.length(), 1e-9, "dreifache Fadenlänge");
        Check.equal(3 * (in.size() - 1) + 1, triple.size(), "zwei Zusatzpunkte je Stich");
        Check.near(in.lastX(), triple.lastX(), 0, "endet am selben Punkt");
        StitchPath rounded = Running.bean(in, 2);
        Check.equal(triple.size(), rounded.size(), "gerade Werte werden aufgerundet");
    }

    /** Größter Abstand der Kreispunkte zwischen den Sehnenenden (im Umlaufsinn) zur Sehne. */
    private static double chordDeviation(Polyline c, double ax, double ay, double bx, double by) {
        int n = c.size();
        double a0 = angle(c, ax, ay);
        double a1 = angle(c, bx, by);
        if (a1 < a0) {
            a1 += 2 * Math.PI;
        }
        double worst = 0;
        for (int i = 0; i < 2 * n; i++) {
            double a = 2 * Math.PI * i / n;
            if (a > a0 && a < a1) {
                int k = i % n;
                worst = Math.max(worst, Geo.distToSegment(c.x(k), c.y(k), ax, ay, bx, by));
            }
        }
        return worst;
    }

    private static double chordDeviationOpen(Polyline p, double ax, double ay, double bx, double by) {
        Polyline dense = Geo.densify(p, 0.01);
        double sa = Geo.nearest(dense, ax, ay)[2];
        double sb = Geo.nearest(dense, bx, by)[2];
        double[] cum = Geo.arcLengths(dense);
        double worst = 0;
        for (int i = 0; i < dense.size(); i++) {
            if (cum[i] > sa && cum[i] < sb) {
                worst = Math.max(worst, Geo.distToSegment(dense.x(i), dense.y(i), ax, ay, bx, by));
            }
        }
        return worst;
    }

    private static double angle(Polyline c, double x, double y) {
        double a = Math.atan2(y - 10, x - 10);
        return a < -1e-12 ? a + 2 * Math.PI : Math.max(0, a);
    }
}
