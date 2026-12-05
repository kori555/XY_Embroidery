package stick.route;

import java.util.Arrays;
import java.util.SplittableRandom;

import stick.testkit.Check;

public class MstTest {

    public void testSmallGraph() {
        // 0–1 (1), 1–2 (2), 0–2 (2,5), 2–3 (1), 1–3 (4)
        int[] u = {0, 1, 0, 2, 1};
        int[] v = {1, 2, 2, 3, 3};
        double[] w = {1, 2, 2.5, 1, 4};
        int[] e = Mst.kruskal(4, u, v, w);
        Check.isTrue(Arrays.equals(new int[]{0, 3, 1}, e), "Kanten nach Gewicht, Gleichstand nach Index");
    }

    public void testForestAndTies() {
        int[] e = Mst.kruskal(5, new int[]{0, 3, 0}, new int[]{1, 4, 1}, new double[]{2, 2, 2});
        Check.isTrue(Arrays.equals(new int[]{0, 1}, e), "Wald: parallele Kante verworfen");
        Check.equal(0, Mst.kruskal(1, new int[0], new int[0], new double[0]).length, "ein Knoten");
    }

    public void testRandomAgainstPrim() {
        SplittableRandom rnd = new SplittableRandom(4);
        int n = 60;
        double[][] p = new double[n][];
        for (int i = 0; i < n; i++) {
            p[i] = new double[]{rnd.nextDouble(), rnd.nextDouble()};
        }
        int m = n * (n - 1) / 2;
        int[] u = new int[m];
        int[] v = new int[m];
        double[] w = new double[m];
        int k = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                u[k] = i;
                v[k] = j;
                w[k++] = Math.hypot(p[i][0] - p[j][0], p[i][1] - p[j][1]);
            }
        }
        int[] e = Mst.kruskal(n, u, v, w);
        Check.equal(n - 1, e.length, "Baum");
        double sum = 0;
        for (int x : e) {
            sum += w[x];
        }
        Check.near(prim(p), sum, 1e-9, "gleiches Gewicht wie Prim");
    }

    public void testUnionFind() {
        UnionFind uf = new UnionFind(6);
        Check.equal(6, uf.sets(), "anfangs einzeln");
        Check.isTrue(uf.union(0, 1), "vereint");
        Check.isTrue(uf.union(2, 3), "vereint");
        Check.isTrue(uf.union(1, 3), "vereint");
        Check.isFalse(uf.union(0, 2), "schon eine Menge");
        Check.isTrue(uf.connected(0, 3), "verbunden");
        Check.isFalse(uf.connected(0, 4), "getrennt");
        Check.equal(3, uf.sets(), "drei Mengen");
    }

    private static double prim(double[][] p) {
        int n = p.length;
        boolean[] in = new boolean[n];
        double[] d = new double[n];
        Arrays.fill(d, Double.POSITIVE_INFINITY);
        d[0] = 0;
        double sum = 0;
        for (int it = 0; it < n; it++) {
            int b = -1;
            for (int i = 0; i < n; i++) {
                if (!in[i] && (b < 0 || d[i] < d[b])) {
                    b = i;
                }
            }
            in[b] = true;
            sum += d[b];
            for (int i = 0; i < n; i++) {
                d[i] = Math.min(d[i], Math.hypot(p[i][0] - p[b][0], p[i][1] - p[b][1]));
            }
        }
        return sum;
    }
}
