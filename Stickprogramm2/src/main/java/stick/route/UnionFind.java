package stick.route;

/** Disjunkte Mengen über 0..n−1 (Vereinigung nach Größe, Pfadhalbierung). */
public final class UnionFind {

    private final int[] parent;
    private final int[] size;
    private int sets;

    public UnionFind(int n) {
        parent = new int[n];
        size = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            size[i] = 1;
        }
        sets = n;
    }

    public int find(int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    /** Vereinigt die Mengen von a und b; {@code false}, wenn sie schon eine waren. */
    public boolean union(int a, int b) {
        int ra = find(a);
        int rb = find(b);
        if (ra == rb) {
            return false;
        }
        if (size[ra] < size[rb] || (size[ra] == size[rb] && rb < ra)) {
            int t = ra;
            ra = rb;
            rb = t;
        }
        parent[rb] = ra;
        size[ra] += size[rb];
        sets--;
        return true;
    }

    public boolean connected(int a, int b) {
        return find(a) == find(b);
    }

    /** Anzahl der Mengen. */
    public int sets() {
        return sets;
    }
}
