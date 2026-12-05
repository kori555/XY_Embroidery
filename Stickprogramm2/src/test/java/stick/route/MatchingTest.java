package stick.route;

import java.util.Arrays;
import java.util.SplittableRandom;

import stick.testkit.Check;

public class MatchingTest {

    private static double[][] points(int n, long seed) {
        SplittableRandom rnd = new SplittableRandom(seed);
        double[][] p = new double[n][];
        for (int i = 0; i < n; i++) {
            p[i] = new double[]{rnd.nextDouble(100), rnd.nextDouble(100)};
        }
        return p;
    }

    private static double[][] matrix(double[][] p) {
        int n = p.length;
        double[][] m = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                m[i][j] = Math.hypot(p[i][0] - p[j][0], p[i][1] - p[j][1]);
            }
        }
        return m;
    }

    public void testValidDeterministicAndNotWorseThanGreedy() {
        double improved = 0;
        for (long seed = 1; seed <= 10; seed++) {
            double[][] m = matrix(points(200, seed));
            int[] a = Matching.minWeightPairs(200, m);
            int[] b = Matching.minWeightPairs(200, (i, j) -> m[i][j]);
            Check.isTrue(Arrays.equals(a, b), "Matrix und Rückruf gleich (deterministisch)");
            for (int i = 0; i < a.length; i++) {
                Check.isTrue(a[i] != i && a[a[i]] == i, "gültige Paarung bei " + i);
            }
            double total = Matching.total(a, (i, j) -> m[i][j]);
            double greedy = greedyTotal(m);
            Check.atMost(greedy + 1e-9, total, "nicht schlechter als gierig");
            improved += 1 - total / greedy;
        }
        System.out.printf("         Paarung: 2-opt %.1f %% kürzer als gierig (200 Punkte, Mittel über 10)%n",
                improved * 10);
    }

    public void testSmallSetsExact() {
        for (long seed = 1; seed <= 30; seed++) {
            int n = 2 + 2 * (int) (seed % 8);
            double[][] m = matrix(points(n, seed));
            double got = Matching.total(Matching.minWeightPairs(n, m), (i, j) -> m[i][j]);
            Check.near(exact(m), got, 1e-9, "exakt bei n = " + n);
        }
    }

    public void testHeuristicNearOptimal() {
        int optimal = 0;
        double worst = 1;
        double sum = 0;
        int runs = 20;
        for (long seed = 1; seed <= runs; seed++) {
            double[][] m = matrix(points(18, seed));
            double best = exact(m);
            double got = Matching.total(Matching.minWeightPairs(18, m), (i, j) -> m[i][j]);
            Check.atLeast(best - 1e-9, got, "nie besser als exakt");
            if (got <= best + 1e-9) {
                optimal++;
            }
            worst = Math.max(worst, got / best);
            sum += got / best;
        }
        System.out.printf("         Paarung 18 Punkte (gierig + 2-opt): %d/%d exakt, Mittel %.3f, schlechteste %.3f"
                + " × Optimum%n", optimal, runs, sum / runs, worst);
        Check.atMost(1.25, worst, "nahe am Optimum");
    }

    public void testEdgeCases() {
        Check.equal(0, Matching.minWeightPairs(0, new double[0][0]).length, "leer");
        int[] two = Matching.minWeightPairs(2, new double[][]{{0, 5}, {5, 0}});
        Check.equal(1, two[0], "ein Paar");
        Check.throwsAny(IllegalArgumentException.class, () -> Matching.minWeightPairs(3, new double[3][3]),
                "ungerade Anzahl");
        // Gleichstände: alle Kosten gleich → Paare nach Knotennummer.
        int[] ties = Matching.minWeightPairs(6, (i, j) -> 1.0);
        Check.isTrue(Arrays.equals(new int[]{1, 0, 3, 2, 5, 4}, ties), "Gleichstand nach Nummer");
    }

    /** Globale Gier: alle Paare nach Kosten sortiert, jedes freie Paar nehmen. */
    private static double greedyTotal(double[][] m) {
        int n = m.length;
        long[] pairs = new long[n * (n - 1) / 2];
        double[] cost = new double[pairs.length];
        Integer[] idx = new Integer[pairs.length];
        int k = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                pairs[k] = (long) i << 32 | j;
                cost[k] = m[i][j];
                idx[k] = k;
                k++;
            }
        }
        Arrays.sort(idx, (a, b) -> Double.compare(cost[a], cost[b]));
        boolean[] used = new boolean[n];
        double total = 0;
        for (int e : idx) {
            int i = (int) (pairs[e] >>> 32);
            int j = (int) pairs[e];
            if (!used[i] && !used[j]) {
                used[i] = true;
                used[j] = true;
                total += cost[e];
            }
        }
        return total;
    }

    /** Exakt per Teilmengen-DP (nur für kleine n). */
    private static double exact(double[][] m) {
        int n = m.length;
        double[] best = new double[1 << n];
        Arrays.fill(best, Double.POSITIVE_INFINITY);
        best[0] = 0;
        for (int s = 0; s < (1 << n); s++) {
            if (best[s] == Double.POSITIVE_INFINITY) {
                continue;
            }
            int i = Integer.numberOfTrailingZeros(~s);
            if (i >= n) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                if ((s & (1 << j)) == 0) {
                    int t = s | (1 << i) | (1 << j);
                    best[t] = Math.min(best[t], best[s] + m[i][j]);
                }
            }
        }
        return best[(1 << n) - 1];
    }
}
