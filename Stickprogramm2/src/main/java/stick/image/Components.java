package stick.image;

/**
 * Zusammenhangskomponenten einer Beschriftung (Union-Find, zwei Durchläufe).
 *
 * <p>Farbflächen (Wert ≥ 0) hängen über die 8er-Nachbarschaft zusammen, Hintergrund (−1) über
 * die 4er-Nachbarschaft. Das ist das topologisch passende Paar: Eine diagonale 1-Pixel-Linie
 * bleibt ein Stück und trennt trotzdem den Hintergrund links und rechts von ihr — nur so
 * zerfällt Strichzeichnung nicht in Einzelpixel und Löcher werden als Löcher erkannt.</p>
 *
 * <p>Die Nummern folgen der Rasterreihenfolge des ersten Pixels — deterministisch.</p>
 */
final class Components {

    /** Komponente je Pixel; −1 für ausgelassene Pixel (nur {@link #ofMask}). */
    final int[] id;
    final int count;
    /** Beschriftung je Komponente. */
    final int[] value;
    final int[] area;
    /** Berührt die Komponente den Bildrand? */
    final boolean[] border;

    private Components(int[] id, int count, int[] value, int[] area, boolean[] border) {
        this.id = id;
        this.count = count;
        this.value = value;
        this.area = area;
        this.border = border;
    }

    /** Komponenten gleicher Werte; jedes Pixel gehört zu einer. */
    static Components of(int[] labels, int w, int h) {
        return build(labels, null, w, h);
    }

    /** 8-verbundene Komponenten der gesetzten Pixel; ungesetzte bekommen −1. */
    static Components ofMask(boolean[] mask, int w, int h) {
        return build(null, mask, w, h);
    }

    private static Components build(int[] labels, boolean[] mask, int w, int h) {
        int n = w * h;
        int[] id = new int[n];
        int[] parent = new int[Math.max(16, n / 8)];
        int next = 0;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int p = row + x;
                int v = labels != null ? labels[p] : (mask[p] ? 0 : -1);
                if (labels == null && v < 0) {
                    id[p] = -1;
                    continue;
                }
                int cur = -1;
                if (x > 0 && value(labels, mask, p - 1) == v) {
                    cur = id[p - 1];
                }
                if (y > 0) {
                    cur = join(parent, cur, value(labels, mask, p - w) == v ? id[p - w] : -1);
                    if (v >= 0) {
                        if (x > 0 && value(labels, mask, p - w - 1) == v) {
                            cur = join(parent, cur, id[p - w - 1]);
                        }
                        if (x < w - 1 && value(labels, mask, p - w + 1) == v) {
                            cur = join(parent, cur, id[p - w + 1]);
                        }
                    }
                }
                if (cur < 0) {
                    if (next == parent.length) {
                        parent = java.util.Arrays.copyOf(parent, Math.min(n, parent.length * 2));
                    }
                    parent[next] = next;
                    cur = next++;
                }
                id[p] = cur;
            }
        }
        int[] compact = new int[next];
        java.util.Arrays.fill(compact, -1);
        int count = 0;
        for (int p = 0; p < n; p++) {
            if (id[p] < 0) {
                continue;
            }
            int r = find(parent, id[p]);
            if (compact[r] < 0) {
                compact[r] = count++;
            }
            id[p] = compact[r];
        }
        int[] value = new int[count];
        int[] area = new int[count];
        boolean[] border = new boolean[count];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = y * w + x;
                int c = id[p];
                if (c < 0) {
                    continue;
                }
                area[c]++;
                value[c] = labels != null ? labels[p] : 0;
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) {
                    border[c] = true;
                }
            }
        }
        return new Components(id, count, value, area, border);
    }

    private static int value(int[] labels, boolean[] mask, int p) {
        return labels != null ? labels[p] : (mask[p] ? 0 : -1);
    }

    /** Vereinigt zwei vorläufige Nummern (−1 = keine); die kleinere Wurzel bleibt. */
    private static int join(int[] parent, int a, int b) {
        if (a < 0) {
            return b;
        }
        if (b < 0) {
            return a;
        }
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra < rb) {
            parent[rb] = ra;
            return ra;
        }
        parent[ra] = rb;
        return rb;
    }

    static int find(int[] parent, int a) {
        int r = a;
        while (parent[r] != r) {
            r = parent[r];
        }
        while (parent[a] != r) {
            int nx = parent[a];
            parent[a] = r;
            a = nx;
        }
        return r;
    }
}
