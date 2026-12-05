package stick.fill;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.testkit.Check;

public class LoopIndexTest {

    /** Zufällige Umrisse, Anfragen innen und weit außen, schrittweise erledigt: genau wie die vollständige Suche. */
    public void testSameAsFullSearch() {
        SplittableRandom rnd = new SplittableRandom(7);
        for (int round = 0; round < 20; round++) {
            List<Polyline> loops = new ArrayList<>();
            int n = 1 + rnd.nextInt(60);
            for (int l = 0; l < n; l++) {
                double cx = rnd.nextDouble(0, 80);
                double cy = rnd.nextDouble(0, 50);
                double r = rnd.nextDouble(0.1, 6);
                int m = 1 + rnd.nextInt(40);
                Polyline p = new Polyline();
                for (int k = 0; k < m; k++) {
                    double a = 2 * Math.PI * k / m;
                    // Auf 0,1 mm gerastert: gleiche Abstände (Gleichstand) kommen wirklich vor.
                    p.add(Math.round((cx + r * Math.cos(a)) * 10) / 10.0,
                            Math.round((cy + r * Math.sin(a)) * 10) / 10.0);
                }
                p.closed = rnd.nextBoolean();
                loops.add(p);
            }
            LoopIndex idx = new LoopIndex(loops);
            boolean[] dead = new boolean[n];
            for (int step = 0; step < n; step++) {
                for (int q = 0; q < 30; q++) {
                    double x = q % 10 == 0 ? rnd.nextDouble(-300, 300) : Math.round(rnd.nextDouble(-5, 85) * 10) / 10.0;
                    double y = q % 10 == 0 ? rnd.nextDouble(-300, 300) : Math.round(rnd.nextDouble(-5, 55) * 10) / 10.0;
                    Check.equal(fullGap(loops, dead, x, y), idx.gap(x, y), "Abstand " + round + "/" + step);
                    Check.equal(fullNearestLoop(loops, dead, x, y), idx.nearestLoop(x, y), "nächster Umriss");
                    int[] want = fullNearest(loops, dead, x, y);
                    int[] got = idx.nearestVertex(x, y);
                    Check.equal(want[0] + "/" + want[1], got[0] + "/" + got[1],
                            "nächster Punkt " + round + "/" + step);
                }
                int kill = rnd.nextInt(n);
                while (dead[kill]) {
                    kill = (kill + 1) % n;
                }
                dead[kill] = true;
                idx.remove(kill);
                int firstOpen = 0;
                while (firstOpen < n && dead[firstOpen]) {
                    firstOpen++;
                }
                Check.equal(firstOpen < n ? firstOpen : -1, idx.first(), "erster offener");
                Check.equal(n - step - 1, idx.remaining(), "offen");
            }
            Check.isTrue(idx.nearestVertex(1, 1) == null, "alle erledigt");
            Check.equal(-1, idx.nearestLoop(1, 1), "kein Umriss mehr");
            Check.equal(-1, idx.first(), "keiner offen");
            Check.equal(Double.MAX_VALUE, idx.gap(1, 1), "kein Abstand mehr");
        }
    }

    private static double fullGap(List<Polyline> loops, boolean[] dead, double x, double y) {
        double best = Double.MAX_VALUE;
        for (int l = 0; l < loops.size(); l++) {
            if (!dead[l]) {
                best = Math.min(best, Geo.nearest(loops.get(l), x, y)[3]);
            }
        }
        return best;
    }

    /** Wie der Kantenlauf der Unterlage: kleinstes Geo.nearest, bei Gleichstand der erste. */
    private static int fullNearestLoop(List<Polyline> loops, boolean[] dead, double x, double y) {
        int best = -1;
        double[] hit = null;
        for (int l = 0; l < loops.size(); l++) {
            if (dead[l]) {
                continue;
            }
            double[] q = Geo.nearest(loops.get(l), x, y);
            if (hit == null || q[3] < hit[3]) {
                hit = q;
                best = l;
            }
        }
        return best;
    }

    private static int[] fullNearest(List<Polyline> loops, boolean[] dead, double x, double y) {
        int[] best = {-1, -1};
        double bd = Double.MAX_VALUE;
        for (int l = 0; l < loops.size(); l++) {
            if (dead[l]) {
                continue;
            }
            Polyline p = loops.get(l);
            for (int k = 0; k < p.size(); k++) {
                double d = Geo.dist(x, y, p.x(k), p.y(k));
                if (d < bd) {
                    bd = d;
                    best = new int[]{l, k};
                }
            }
        }
        return best;
    }
}
