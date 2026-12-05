package stick.route;

import java.util.Arrays;

/** Minimaler Spannwald nach Kruskal auf einer Kantenliste. */
public final class Mst {

    private Mst() {
    }

    /**
     * Wählt die Kanten eines minimalen Spannwalds über die Knoten 0..n−1.
     * Gleich schwere Kanten entscheidet ihr Index — das Ergebnis ist deterministisch.
     *
     * @return Indizes der gewählten Kanten in Auswahlreihenfolge (aufsteigendes Gewicht);
     *         bei unzusammenhängendem Graphen weniger als n − 1
     */
    public static int[] kruskal(int n, int[] u, int[] v, double[] w) {
        int m = w.length;
        if (u.length != m || v.length != m) {
            throw new IllegalArgumentException("Kantenfelder unterschiedlich lang");
        }
        Integer[] idx = new Integer[m];
        for (int i = 0; i < m; i++) {
            idx[i] = i;
        }
        Arrays.sort(idx, (a, b) -> {
            int c = Double.compare(w[a], w[b]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        UnionFind uf = new UnionFind(n);
        int[] chosen = new int[Math.max(0, n - 1)];
        int k = 0;
        for (int i = 0; i < m && k < chosen.length; i++) {
            int e = idx[i];
            if (uf.union(u[e], v[e])) {
                chosen[k++] = e;
            }
        }
        return Arrays.copyOf(chosen, k);
    }
}
