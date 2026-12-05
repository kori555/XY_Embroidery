package stick.stitch;

import java.util.ArrayList;
import java.util.List;

import stick.testkit.Check;

public class SatinStitcherTest {

    private static final double MAX = 3.4;

    public void testNarrowColumnIsPlainZigzag() {
        int n = 20;
        double[][] rails = rails(n, 2.0);
        StitchPath out = new StitchPath();
        SatinStitcher.zigzag(rails[0], rails[1], rails[2], rails[3], n, MAX, Kind.SATIN, out);
        Check.equal(2 * n, out.size(), "L0, R0, L1, R1, …");
        Check.near(2.0, out.x(1) - out.x(0), 1e-12, "erste Sprosse");
    }

    public void testWideRungsSplitStaggered() {
        for (double width : new double[]{4.0, 6.0, 6.7, 9.5}) {
            int n = 200;
            double[][] rails = rails(n, width);
            StitchPath out = new StitchPath();
            out.add(0, 0, Kind.SATIN);
            SatinStitcher.zigzag(rails[0], rails[1], rails[2], rails[3], n, MAX, Kind.SATIN, out);
            Check.atMost(MAX + 1e-9, out.maxChebyshev(), "Maschinengrenze bei " + width);
            Check.near(0, out.x(0), 0, "L0 = letzter Punkt: kein Doppelstich");
            List<double[]> splits = splitsPerRung(out, width);
            Check.equal(2 * n - 1, splits.size(), "jede Sprosse geteilt bei " + width);
            // Nachbarsprossen liegen 0,2 mm auseinander: Ihre Teilungspunkte dürfen sich nicht decken.
            double closest = Double.MAX_VALUE;
            for (int r = 1; r < splits.size(); r++) {
                for (double a : splits.get(r - 1)) {
                    for (double b : splits.get(r)) {
                        closest = Math.min(closest, Math.abs(a - b));
                    }
                }
            }
            Check.atLeast(0.3, closest, "Abstand der Teilungspunkte benachbarter Sprossen bei " + width);
            double shortest = Double.MAX_VALUE;
            for (int i = 1; i < out.size(); i++) {
                shortest = Math.min(shortest, Math.hypot(out.x(i) - out.x(i - 1), out.y(i) - out.y(i - 1)));
            }
            Check.atLeast(0.8, shortest, "kein Stummelstich bei " + width);
        }
    }

    /** Innere x-Werte je Sprosse (zwischen zwei Schienenpunkten). */
    private static List<double[]> splitsPerRung(StitchPath out, double width) {
        List<double[]> res = new ArrayList<>();
        List<Double> cur = new ArrayList<>();
        for (int i = 1; i < out.size(); i++) {
            double x = out.x(i);
            if (x > 1e-9 && x < width - 1e-9) {
                cur.add(x);
            } else {
                if (!cur.isEmpty()) {
                    res.add(cur.stream().mapToDouble(Double::doubleValue).toArray());
                }
                cur.clear();
            }
        }
        return res;
    }

    /** Senkrechte Säule: linke Schiene x = 0, rechte x = width, Abstand 0,4 mm. */
    private static double[][] rails(int n, double width) {
        double[] lx = new double[n];
        double[] ly = new double[n];
        double[] rx = new double[n];
        double[] ry = new double[n];
        for (int i = 0; i < n; i++) {
            lx[i] = 0;
            ly[i] = i * 0.4;
            rx[i] = width;
            ry[i] = i * 0.4 + 0.2;
        }
        return new double[][]{lx, ly, rx, ry};
    }
}
