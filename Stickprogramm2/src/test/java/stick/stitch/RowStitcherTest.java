package stick.stitch;

import java.util.SplittableRandom;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.testkit.Check;

public class RowStitcherTest {

    private static final double L = 3.0;
    private static final int STAGGERS = 4;
    private static final double MIN = 0.3;
    private static final double MAX = 3.4;

    public void testGlobalLatticeAcrossRowsAndHoles() {
        SplittableRandom rnd = new SplittableRandom(7);
        for (int k = -5; k < 20; k++) {
            double y = k * 0.4;
            // Zwei Teilreihen derselben Reihe (Loch dazwischen), beliebige Starts, beide Richtungen.
            double a = rnd.nextDouble(0, 6);
            double b = a + rnd.nextDouble(5, 20);
            double c = b + rnd.nextDouble(1, 4);
            double d = c + rnd.nextDouble(5, 20);
            StitchPath out = new StitchPath();
            RowStitcher.stitchRow(a, y, b, y, k, L, STAGGERS, MIN, MAX, Kind.FILL, out, false);
            RowStitcher.stitchRow(d, y, c, y, k, L, STAGGERS, MIN, MAX, Kind.FILL, out, false);
            double phase = Math.floorMod(k, STAGGERS) / (double) STAGGERS * L;
            int onLattice = 0;
            for (int i = 0; i < out.size(); i++) {
                double x = out.x(i);
                boolean end = x == a || x == b || x == c || x == d;
                double off = ((x - phase) % L + L) % L;
                boolean lattice = Math.min(off, L - off) < 1e-9;
                if (lattice) {
                    onLattice++;
                }
                // Innere Punkte liegen auf dem Gitter oder halbieren ein zu langes Endstück.
                Check.isTrue(end || lattice || nearEnd(x, a, b, c, d), "Punkt " + x + " in Reihe " + k);
            }
            Check.atLeast(4, onLattice, "Gitterpunkte in Reihe " + k);
        }
    }

    public void testDirectionDoesNotMoveNeedles() {
        double[][] rows = {{1.3, 2.2, 17.9, 9.1}, {0, 5, 0, 25}, {3, 3, 21, 21}, {-4, 7, 12, 7.0000000001}};
        for (double[] r : rows) {
            StitchPath fwd = new StitchPath();
            StitchPath back = new StitchPath();
            RowStitcher.stitchRow(r[0], r[1], r[2], r[3], 3, L, STAGGERS, MIN, MAX, Kind.FILL, fwd, false);
            RowStitcher.stitchRow(r[2], r[3], r[0], r[1], 3, L, STAGGERS, MIN, MAX, Kind.FILL, back, false);
            back.reverse();
            Check.equal(fwd.size(), back.size(), "gleiche Punktzahl");
            for (int i = 0; i < fwd.size(); i++) {
                Check.near(0, Geo.dist(fwd.x(i), fwd.y(i), back.x(i), back.y(i)), 1e-9, "gleicher Einstich");
            }
        }
    }

    public void testNoShortStitchesAndNoneLongerThanLattice() {
        SplittableRandom rnd = new SplittableRandom(11);
        for (int t = 0; t < 5000; t++) {
            double ax = rnd.nextDouble(-20, 20);
            double ay = rnd.nextDouble(-20, 20);
            double ang = rnd.nextDouble(0, Math.PI);
            double len = rnd.nextDouble(0.05, 12);
            double bx = ax + len * Math.cos(ang);
            double by = ay + len * Math.sin(ang);
            StitchPath out = new StitchPath();
            RowStitcher.stitchRow(ax, ay, bx, by, t, L, STAGGERS, MIN, MAX, Kind.FILL, out, false);
            for (int i = 1; i < out.size(); i++) {
                double s = Geo.dist(out.x(i - 1), out.y(i - 1), out.x(i), out.y(i));
                if (len >= MIN) {
                    Check.atLeast(MIN - 1e-9, s, "Mindeststich");
                }
                Check.atMost(L + 1e-9, s, "höchstens L");
            }
            Check.atMost(MAX + 1e-9, out.maxChebyshev(), "Maschinengrenze");
        }
    }

    public void testChebyshevCapOnDiagonalAndStraightRows() {
        StitchPath diag = new StitchPath();
        RowStitcher.stitchRow(0, 0, 30, 30, 0, 4.0, STAGGERS, MIN, MAX, Kind.FILL, diag, false);
        Check.atMost(MAX + 1e-9, diag.maxChebyshev(), "45°: Tschebyschew");
        int full = 0;
        for (int i = 1; i < diag.size(); i++) {
            if (Math.abs(Geo.dist(diag.x(i - 1), diag.y(i - 1), diag.x(i), diag.y(i)) - 4.0) < 1e-9) {
                full++;
            }
        }
        Check.atLeast(8, full, "45°: Stiche behalten L = 4 (Tschebyschew 2,83)");
        StitchPath flat = new StitchPath();
        RowStitcher.stitchRow(0, 0, 30, 0, 0, 4.0, STAGGERS, MIN, MAX, Kind.FILL, flat, false);
        Check.atMost(MAX + 1e-9, flat.maxChebyshev(), "waagerecht: Gitter auf 3,4 verkürzt");
    }

    public void testRowShorterThanMinStitch() {
        StitchPath out = new StitchPath();
        RowStitcher.stitchRow(1, 1, 1.2, 1, 0, L, STAGGERS, MIN, MAX, Kind.FILL, out, false);
        Check.equal(2, out.size(), "nur die beiden Enden");
        StitchPath skip = new StitchPath();
        RowStitcher.stitchRow(1, 1, 7, 1, 0, L, STAGGERS, MIN, MAX, Kind.FILL, skip, true);
        Check.isTrue(skip.x(0) > 1, "Start übersprungen");
    }

    public void testCurveMatchesStraightLatticeAndReverse() {
        // Gerader Zug als Kurve: dieselben Einstiche wie stitchRow (arcOffset = Projektion des Starts).
        Polyline line = Geo.densify(Polyline.of(2.2, 1, 19.7, 1), 0.3);
        StitchPath curve = new StitchPath();
        RowStitcher.stitchCurve(line, 2, 2.2, false, L, STAGGERS, MIN, MAX, 0.1, Kind.FILL, curve, false);
        StitchPath straight = new StitchPath();
        RowStitcher.stitchRow(2.2, 1, 19.7, 1, 2, L, STAGGERS, MIN, MAX, Kind.FILL, straight, false);
        Check.equal(straight.size(), curve.size(), "Punktzahl");
        for (int i = 0; i < curve.size(); i++) {
            Check.near(straight.x(i), curve.x(i), 1e-9, "Einstich " + i);
        }
        StitchPath rev = new StitchPath();
        RowStitcher.stitchCurve(line, 2, 2.2, true, L, STAGGERS, MIN, MAX, 0.1, Kind.FILL, rev, false);
        rev.reverse();
        for (int i = 0; i < curve.size(); i++) {
            Check.near(curve.x(i), rev.x(i), 1e-9, "rückwärts gleiche Einstiche");
        }
    }

    public void testWavyCurveKeepsToleranceAndLimit() {
        Polyline wave = new Polyline();
        for (int i = 0; i <= 600; i++) {
            double x = i * 0.05;
            wave.add(x, 1.5 * Math.sin(2 * Math.PI * x / 6));
        }
        StitchPath out = new StitchPath();
        double tol = 0.15;
        RowStitcher.stitchCurve(wave, 1, 0, false, 4.0, STAGGERS, MIN, MAX, tol, Kind.FILL, out, false);
        Check.atMost(MAX + 1e-9, out.maxChebyshev(), "Maschinengrenze");
        double[] cum = Geo.arcLengths(wave);
        for (int i = 1; i < out.size(); i++) {
            double s0 = Geo.nearest(wave, out.x(i - 1), out.y(i - 1))[2];
            double s1 = Geo.nearest(wave, out.x(i), out.y(i))[2];
            for (int v = 0; v < wave.size(); v++) {
                if (cum[v] > s0 && cum[v] < s1) {
                    Check.atMost(tol + 1e-9, Geo.distToSegment(wave.x(v), wave.y(v), out.x(i - 1), out.y(i - 1),
                            out.x(i), out.y(i)), "Sehnenabweichung");
                }
            }
        }
    }

    /** Liegt x innerhalb von L + minStitch an einem Teilreihenende (geteiltes Endstück)? */
    private static boolean nearEnd(double x, double a, double b, double c, double d) {
        double r = L + MIN;
        return Math.abs(x - a) <= r || Math.abs(x - b) <= r || Math.abs(x - c) <= r || Math.abs(x - d) <= r;
    }
}
