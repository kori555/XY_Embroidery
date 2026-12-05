package stick.route;

import java.util.Arrays;
import java.util.PriorityQueue;
import java.util.SplittableRandom;

import stick.geom.Polyline;
import stick.raster.Grid;
import stick.settings.Machine;
import stick.testkit.Check;

public class AStarTest {

    /** Synthetisches Muster: Scheiben {x, y, r, Ebene} (mm) und das Kostenraster darüber. */
    static final class Design {
        final CostGrid cost;
        final double[][] discs;

        Design(CostGrid cost, double[][] discs) {
            this.cost = cost;
            this.discs = discs;
        }
    }

    /**
     * Zufällige Scheiben dreier Ebenen (≈ 50 % Fläche); in jeder vierten Scheibe der
     * Ebene 0 ist die obere Hälfte schon genäht.
     */
    static Design design(int wPx, int hPx, int discs, long seed) {
        Grid g = new Grid(wPx, hPx, 10);
        int[] owner = new int[g.size()];
        Arrays.fill(owner, -1);
        SplittableRandom rnd = new SplittableRandom(seed);
        double wMm = g.widthMm();
        double hMm = g.heightMm();
        double[][] disc = new double[discs][];
        for (int d = 0; d < discs; d++) {
            double r = rnd.nextDouble(0.03, 0.12) * Math.min(wMm, hMm);
            disc[d] = new double[]{rnd.nextDouble(wMm), rnd.nextDouble(hMm), r, rnd.nextInt(3)};
            int i0 = Math.max(0, g.col(disc[d][0] - r));
            int i1 = Math.min(g.w - 1, g.col(disc[d][0] + r));
            int j0 = Math.max(0, g.row(disc[d][1] - r));
            int j1 = Math.min(g.h - 1, g.row(disc[d][1] + r));
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) {
                    if (Math.hypot(g.cx(i) - disc[d][0], g.cy(j) - disc[d][1]) < r) {
                        owner[g.index(i, j)] = (int) disc[d][3];
                    }
                }
            }
        }
        CostGrid c = new CostGrid(g, owner, 3, 0.25);
        c.setLayerInfo(0, 0, true, 0x202020);
        c.setLayerInfo(1, 1, true, 0xE0E0E0);
        c.setLayerInfo(2, 2, false, 0x808080);
        c.setCurrent(0);
        for (int d = 0; d < discs; d += 4) {
            if (disc[d][3] == 0) {
                double r = disc[d][2];
                for (double y = disc[d][1] - r; y < disc[d][1]; y += 0.4) {
                    c.markSewn(Polyline.of(disc[d][0] - r, y, disc[d][0] + r, y), 0.4);
                }
            }
        }
        return new Design(c, disc);
    }

    public void testMatchesFullDijkstra() {
        CostGrid c = design(400, 300, 12, 5).cost;
        AStar a = new AStar(c);
        SplittableRandom rnd = new SplittableRandom(9);
        int exact = 0;
        int trials = 200;
        double worst = 1;
        for (int t = 0; t < trials; t++) {
            int ax = rnd.nextInt(c.cols());
            int ay = rnd.nextInt(c.rows());
            int bx = rnd.nextInt(c.cols());
            int by = rnd.nextInt(c.rows());
            int[] path = a.find(ax, ay, bx, by);
            Check.equal(ay * c.cols() + ax, path[0], "beginnt in a");
            Check.equal(by * c.cols() + bx, path[path.length - 1], "endet in b");
            for (int i = 1; i < path.length; i++) {
                int dx = Math.abs(path[i] % c.cols() - path[i - 1] % c.cols());
                int dy = Math.abs(path[i] / c.cols() - path[i - 1] / c.cols());
                Check.isTrue(dx <= 1 && dy <= 1 && dx + dy > 0, "Nachbarzellen");
            }
            double best = dijkstra(c, ax, ay, bx, by);
            Check.atLeast(best - 1e-9, a.lastCost(), "nie billiger als das Optimum");
            if (a.lastCost() <= best + 1e-9) {
                exact++;
            }
            worst = Math.max(worst, a.lastCost() / Math.max(best, 1e-12));
        }
        System.out.printf("         A*: %d/%d Wege optimal, schlechtester %.3f × Optimum%n", exact, trials, worst);
        Check.atLeast(0.95 * trials, exact, "Fenstersuche fast immer optimal");
        Check.atMost(1.10, worst, "sonst nahe am Optimum");
    }

    /**
     * 800 × 600 Zellen (200 × 150 mm). Drei Lastfälle: Wege innerhalb einer Fläche der
     * aktuellen Ebene (Verbindungen der Füllungen, der häufigste Aufruf), Brücken
     * zwischen benachbarten Inseln der Ebene (über Stoff) und zufällige Wege quer
     * über das Muster (Belastungsprobe).
     */
    public void testPerformance() {
        Design d = design(2000, 1500, 60, 1);
        CostGrid c = d.cost;
        Check.equal(800, c.cols(), "800 Spalten");
        Check.equal(600, c.rows(), "600 Zeilen");
        SplittableRandom rnd = new SplittableRandom(2);
        int n = 1000;
        double[][] own = new double[n][];
        double[][] bridge = new double[n][];
        // Belastungsprobe nur 200 Wege: 1000 dauern über eine Minute (gemessen 75,9 ms/Weg).
        double[][] far = new double[200][];
        int[] layer0 = java.util.stream.IntStream.range(0, d.discs.length).filter(i -> d.discs[i][3] == 0).toArray();
        for (int i = 0; i < n; i++) {
            double[] a = d.discs[layer0[rnd.nextInt(layer0.length)]];
            double[] p = inDisc(a, rnd);
            double[] q = inDisc(a, rnd);
            own[i] = new double[]{p[0], p[1], q[0], q[1]};
            double[] b = nearestOther(d.discs, layer0, a);
            double dist = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double ux = (b[0] - a[0]) / dist;
            double uy = (b[1] - a[1]) / dist;
            double jx = rnd.nextDouble(-0.5, 0.5);
            double jy = rnd.nextDouble(-0.5, 0.5);
            bridge[i] = new double[]{a[0] + ux * (a[2] - 0.3) + jx, a[1] + uy * (a[2] - 0.3) + jy,
                    b[0] - ux * (b[2] - 0.3) + jx, b[1] - uy * (b[2] - 0.3) + jy};
        }
        for (int i = 0; i < far.length; i++) {
            far[i] = new double[]{rnd.nextDouble(200), rnd.nextDouble(150), rnd.nextDouble(200), rnd.nextDouble(150)};
        }
        Travel travel = new Travel(c, new Machine());
        double[] tOwn = time(travel, own);
        double[] tBridge = time(travel, bridge);
        double[] tFar = time(travel, far);
        System.out.printf("         Travel.route auf 800×600 Zellen: in der Fläche %.2f ms (Ø %.1f mm),"
                + " Brücken %.2f ms (Ø %.1f mm), zufällig %.1f ms (Ø %.0f mm)%n",
                tOwn[0], tOwn[1], tBridge[0], tBridge[1], tFar[0], tFar[1]);
        Check.atMost(5, tOwn[0], "Wege in der Fläche");
        Check.atMost(150, tFar[0], "zufällige Wege");
    }

    /** {ms je Weg, mittlere Luftlinie in mm}; die ersten 50 Wege wärmen den JIT vor. */
    private static double[] time(Travel t, double[][] routes) {
        for (int i = 0; i < 50; i++) {
            double[] r = routes[i];
            t.route(r[0], r[1], r[2], r[3]);
        }
        double mm = 0;
        long t0 = System.nanoTime();
        for (double[] r : routes) {
            t.route(r[0], r[1], r[2], r[3]);
            mm += Math.hypot(r[2] - r[0], r[3] - r[1]);
        }
        return new double[]{(System.nanoTime() - t0) / 1e6 / routes.length, mm / routes.length};
    }

    private static double[] inDisc(double[] d, SplittableRandom rnd) {
        double a = rnd.nextDouble(2 * Math.PI);
        double r = d[2] * 0.9 * Math.sqrt(rnd.nextDouble());
        return new double[]{d[0] + r * Math.cos(a), d[1] + r * Math.sin(a)};
    }

    /** Nächste andere Scheibe derselben Ebene, gemessen von Rand zu Rand. */
    private static double[] nearestOther(double[][] discs, int[] candidates, double[] a) {
        double[] best = null;
        double bd = Double.MAX_VALUE;
        for (int i : candidates) {
            double[] b = discs[i];
            double gap = Math.hypot(b[0] - a[0], b[1] - a[1]) - a[2] - b[2];
            if (b != a && gap > 0.5 && gap < bd) {
                bd = gap;
                best = b;
            }
        }
        return best;
    }

    /** Vergleichsmaßstab: Dijkstra über das ganze Raster mit denselben Schrittkosten. */
    private static double dijkstra(CostGrid c, int ax, int ay, int bx, int by) {
        int cols = c.cols();
        int rows = c.rows();
        double[] dist = new double[cols * rows];
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        PriorityQueue<double[]> q = new PriorityQueue<>((u, v) -> Double.compare(u[0], v[0]));
        int start = ay * cols + ax;
        int goal = by * cols + bx;
        dist[start] = 0;
        q.add(new double[]{0, start});
        while (!q.isEmpty()) {
            double[] top = q.poll();
            int k = (int) top[1];
            if (top[0] > dist[k]) {
                continue;
            }
            if (k == goal) {
                return dist[k];
            }
            int x = k % cols;
            int y = k / cols;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if ((dx == 0 && dy == 0) || nx < 0 || ny < 0 || nx >= cols || ny >= rows) {
                        continue;
                    }
                    double len = (dx != 0 && dy != 0 ? Math.sqrt(2) : 1) * c.cellMm();
                    double nd = dist[k] + len * 0.5 * (c.factor(x, y) + c.factor(nx, ny));
                    int nk = ny * cols + nx;
                    if (nd < dist[nk]) {
                        dist[nk] = nd;
                        q.add(new double[]{nd, nk});
                    }
                }
            }
        }
        return dist[goal];
    }
}
