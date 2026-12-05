package stick.fill;

import stick.route.Matching;
import stick.route.UnionFind;
import stick.util.Cancel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Offener Briefträgerweg (Chinese Postman) über einen zusammenhängenden
 * Multigraphen: Jede Kante wird mindestens einmal durchlaufen, möglichst wenige
 * doppelt, und an Kreuzungen geht es möglichst geradeaus weiter.
 *
 * <p><b>Verdoppeln:</b> Ein Weg von s nach t braucht genau s und t als Knoten
 * ungeraden Grades. Die ungeraden Knoten werden deshalb paarweise durch kürzeste
 * Wege verbunden (verdoppelt), bis auf zwei, die Anfang und Ende werden. Welche zwei,
 * entscheidet dieselbe Paarung ({@link Matching}): Zwei virtuelle Knoten S* und T*
 * nehmen daran teil; „S* mit v" kostet den Weg vom gewünschten Start zu v (v wird
 * Anfang, das Stück dazwischen doppelt genäht), „S* mit T*" den Weg zwischen Start
 * und Ziel. Ohne Wunsch kostet der virtuelle Partner nichts. Kanten, die mehrere
 * Paarwege benutzen, zählen nur mit der Parität ihrer Benutzung.</p>
 *
 * <p><b>Geradeaus:</b> Statt Hierholzer mit Vorzugsregel ein Übergangssystem: An
 * jedem Knoten werden die Kantenenden zu Übergängen gepaart, die geradesten zuerst
 * (Wendekosten (1 + cos) / 2 der beiden Armrichtungen: 0 geradeaus, 1 Umkehr).
 * Das zerlegt den Graphen in geschlossene Züge. Diese werden verschmolzen, indem an
 * einem gemeinsamen Knoten zwei Übergänge umgepaart werden — immer dort, wo das die
 * Wendekosten am wenigsten erhöht. Ein Hierholzer-Weg dagegen bricht beim Einfügen
 * seiner Teilkreise genau die bevorzugten Übergänge wieder auf.</p>
 */
final class PostmanRoute {

    /**
     * Höchstzahl der Einträge der Wegetabelle (Quellen × Knoten) für die Paarung;
     * darüber die lineare Baum-Näherung ({@link #treeDoubling}) — ein verrauschtes
     * Foto als Mittellinie hätte sonst Tausende ungerade Knoten und bräuchte
     * Gigabytes.
     */
    static final long MAX_TABLE = 4_000_000;

    private PostmanRoute() {
    }

    /**
     * @param n     Knotenzahl
     * @param ea    Anfangsknoten je Kante
     * @param eb    Endknoten je Kante (Schleife: gleich {@code ea})
     * @param len   Länge je Kante (mm)
     * @param dir   Armrichtungen je Kante, {@code dir[4e..4e+3]}: am Anfang und am Ende,
     *              jeweils vom Knoten in die Kante hinein
     * @param start gewünschter Anfangsknoten oder −1
     * @param end   gewünschter Endknoten oder −1
     * @return Durchlaufene Kanten in Reihenfolge: {@code 2e} = e vorwärts (ea → eb),
     * {@code 2e + 1} = rückwärts
     */
    static int[] route(int n, int[] ea, int[] eb, double[] len, double[] dir, int start, int end, Cancel cancel) {
        return route(n, ea, eb, len, dir, start, end, MAX_TABLE, cancel);
    }

    /** Wie oben, mit eigener Grenze der Wegetabelle (Tests der Baum-Näherung). */
    static int[] route(int n, int[] ea, int[] eb, double[] len, double[] dir, int start, int end, long maxTable,
                       Cancel cancel) {
        int m = len.length;
        if (m == 0) {
            return new int[0];
        }
        Adjacency adj = new Adjacency(n, ea, eb, m);
        boolean[] extra = doubling(n, ea, eb, len, adj, start, end, maxTable, cancel);
        return new Transitions(n, ea, eb, dir, extra, start, end).walk(cancel);
    }

    // ------------------------------------------------------------ Verdoppeln

    /** Welche Kanten ein zweites Mal genäht werden. */
    private static boolean[] doubling(int n, int[] ea, int[] eb, double[] len, Adjacency adj,
                                      int start, int end, long maxTable, Cancel cancel) {
        int m = len.length;
        int[] deg = new int[n];
        for (int e = 0; e < m; e++) {
            deg[ea[e]]++;
            deg[eb[e]]++;
        }
        int[] odd = new int[n];
        int k = 0;
        for (int v = 0; v < n; v++) {
            if (deg[v] % 2 != 0) {
                odd[k++] = v;
            }
        }
        if ((long) (k + 2) * n > maxTable) {
            return treeDoubling(n, ea, eb, len, adj, deg, start, end);
        }
        // Quellen der kürzesten Wege: alle ungeraden Knoten, dazu Start und Ziel.
        int[] sources = Arrays.copyOf(odd, k + 2);
        int ns = k;
        if (start >= 0) {
            sources[ns++] = start;
        }
        if (end >= 0 && end != start) {
            sources[ns++] = end;
        }
        double[][] dist = new double[ns][];
        int[][] pred = new int[ns][];
        int[] srcIndex = new int[n];
        Arrays.fill(srcIndex, -1);
        for (int i = 0; i < ns; i++) {
            cancel.check();
            if (srcIndex[sources[i]] >= 0) {
                continue;
            }
            srcIndex[sources[i]] = i;
            dist[i] = new double[n];
            pred[i] = new int[n];
            dijkstra(sources[i], ea, eb, len, adj, dist[i], pred[i], null);
        }
        final int kk = k;
        int sStar = k;
        int tStar = k + 1;
        Matching.Cost cost = (i, j) -> {
            int lo = Math.min(i, j);
            int hi = Math.max(i, j);
            if (hi < kk) {
                return dist[srcIndex[odd[lo]]][odd[hi]];
            }
            if (lo == sStar) {
                return start >= 0 && end >= 0 ? dist[srcIndex[start]][end] : 0;
            }
            int wish = hi == sStar ? start : end;
            return wish >= 0 ? dist[srcIndex[wish]][odd[lo]] : 0;
        };
        int[] mate = Matching.minWeightPairs(k + 2, cost);
        boolean[] extra = new boolean[m];
        for (int i = 0; i < k + 2; i++) {
            int j = mate[i];
            if (i > j) {
                continue;
            }
            int a;
            int b;
            if (j < k) {
                a = odd[i];
                b = odd[j];
            } else if (i == sStar) {
                a = start;
                b = end;
            } else {
                a = j == sStar ? start : end;
                b = odd[i];
            }
            if (a >= 0 && b >= 0) {
                int[] p = pred[srcIndex[a]];
                for (int v = b; v != a; ) {
                    int e = p[v];
                    extra[e] = !extra[e];
                    v = ea[e] == v ? eb[e] : ea[e];
                }
            }
        }
        return extra;
    }

    /**
     * Näherung für sehr große Netze, deren Wegetabelle zu groß würde: der kürzeste
     * T-Verbund auf dem Baum kürzester Wege ab einem Wurzelknoten. Eine Baumkante wird
     * genau dann verdoppelt, wenn unter ihr eine ungerade Zahl von T-Knoten liegt (T =
     * die ungeraden Knoten, Start und Ziel umgeschaltet) — linear statt einer
     * Paarung über alle Paare. Freie Enden werden die vom Wurzelknoten entferntesten
     * T-Knoten; ohne jeden Wunsch wird zuvor der entfernteste ungerade Knoten zur
     * Wurzel (doppelter Durchlauf wie bei der Baumdurchmesser-Suche), damit der
     * lange Weg zwischen den Enden einfach bleibt.
     */
    private static boolean[] treeDoubling(int n, int[] ea, int[] eb, double[] len, Adjacency adj, int[] deg,
                                          int start, int end) {
        double[] dist = new double[n];
        int[] pred = new int[n];
        int[] order = new int[n];
        boolean[] t = new boolean[n];
        for (int v = 0; v < n; v++) {
            t[v] = deg[v] % 2 != 0;
        }
        int root = start >= 0 ? start : end;
        if (root < 0) {
            int reached = dijkstra(ea[0], ea, eb, len, adj, dist, pred, order);
            root = farthest(t, dist, order, reached);
            if (root < 0) {
                root = ea[0];
            }
            t[root] = false;
        }
        int settled = dijkstra(root, ea, eb, len, adj, dist, pred, order);
        if (start >= 0) {
            t[start] = !t[start];
        }
        if (end >= 0 && end != start) {
            t[end] = !t[end];
        }
        if (start < 0 || end < 0) {
            int far = farthest(t, dist, order, settled);
            if (far >= 0) {
                t[far] = false;
            }
        }
        boolean[] extra = new boolean[len.length];
        for (int i = settled - 1; i > 0; i--) {
            int v = order[i];
            if (t[v]) {
                int e = pred[v];
                extra[e] = true;
                int parent = ea[e] == v ? eb[e] : ea[e];
                t[parent] = !t[parent];
            }
        }
        return extra;
    }

    /** Der erreichte markierte Knoten mit dem größten Abstand (−1 ohne solchen). */
    private static int farthest(boolean[] mark, double[] dist, int[] order, int reached) {
        int best = -1;
        for (int i = 0; i < reached; i++) {
            int v = order[i];
            if (mark[v] && (best < 0 || dist[v] > dist[best])) {
                best = v;
            }
        }
        return best;
    }

    /**
     * Kürzeste Wege ab {@code src}; {@code pred[v]} = letzte Kante dorthin. Mit
     * {@code order} die Knoten in der Reihenfolge ihres Abschlusses.
     *
     * @return Zahl der erreichten Knoten
     */
    private static int dijkstra(int src, int[] ea, int[] eb, double[] len, Adjacency adj, double[] dist, int[] pred,
                                int[] order) {
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        Arrays.fill(pred, -1);
        dist[src] = 0;
        Heap heap = new Heap(adj.n);
        heap.push(0, src);
        int settled = 0;
        while (heap.size > 0) {
            double d = heap.topKey();
            int v = heap.pop();
            if (d > dist[v]) {
                continue;
            }
            if (order != null) {
                order[settled] = v;
            }
            settled++;
            for (int q = adj.start[v]; q < adj.start[v + 1]; q++) {
                int e = adj.edge[q];
                int w = ea[e] == v ? eb[e] : ea[e];
                double nd = d + len[e];
                if (nd < dist[w]) {
                    dist[w] = nd;
                    pred[w] = e;
                    heap.push(nd, w);
                }
            }
        }
        return settled;
    }

    /** Kanten je Knoten (CSR); Schleifen stehen zweimal. */
    private static final class Adjacency {
        final int n;
        final int[] start;
        final int[] edge;

        Adjacency(int n, int[] ea, int[] eb, int m) {
            this.n = n;
            start = new int[n + 1];
            for (int e = 0; e < m; e++) {
                start[ea[e] + 1]++;
                start[eb[e] + 1]++;
            }
            for (int v = 0; v < n; v++) {
                start[v + 1] += start[v];
            }
            edge = new int[2 * m];
            int[] fill = Arrays.copyOf(start, n);
            for (int e = 0; e < m; e++) {
                edge[fill[ea[e]]++] = e;
                edge[fill[eb[e]]++] = e;
            }
        }
    }

    /** Binärer Min-Heap (Schlüssel, Knoten) mit Mehrfacheinträgen statt Schlüsselsenkung. */
    private static final class Heap {
        double[] key;
        int[] val;
        int size;

        Heap(int capacity) {
            key = new double[Math.max(4, capacity)];
            val = new int[key.length];
        }

        void push(double k, int v) {
            if (size == key.length) {
                key = Arrays.copyOf(key, size * 2);
                val = Arrays.copyOf(val, size * 2);
            }
            int i = size++;
            while (i > 0) {
                int p = (i - 1) >>> 1;
                if (key[p] <= k) {
                    break;
                }
                key[i] = key[p];
                val[i] = val[p];
                i = p;
            }
            key[i] = k;
            val[i] = v;
        }

        double topKey() {
            return key[0];
        }

        int pop() {
            int top = val[0];
            double k = key[--size];
            int v = val[size];
            int i = 0;
            while (true) {
                int c = 2 * i + 1;
                if (c >= size) {
                    break;
                }
                if (c + 1 < size && key[c + 1] < key[c]) {
                    c++;
                }
                if (key[c] >= k) {
                    break;
                }
                key[i] = key[c];
                val[i] = val[c];
                i = c;
            }
            key[i] = k;
            val[i] = v;
            return top;
        }
    }

    // ------------------------------------------------------------ Übergänge

    /**
     * Das Übergangssystem. Halbkanten: Kopie c hat {@code 2c} am Anfangsknoten ihrer
     * Kante und {@code 2c + 1} am Endknoten; {@code h ^ 1} ist das andere Ende. Bei
     * einem offenen Weg schließt eine virtuelle Kante (letzte Kopie) das Ziel an den
     * Anfang an: Der Umlauf wird dort aufgeschnitten.
     */
    private static final class Transitions {
        /** Wendekosten mit der virtuellen Kante: neutral. */
        private static final double VIRTUAL_TURN = 0.5;

        final double[] dir;
        /** Kante je Kopie; −1 = virtuell. */
        final int[] edgeOf;
        final int[] nodeOf;
        final int[] partner;
        final int[] trail;
        final int[][] at;
        final int from;
        final int virtual;

        Transitions(int n, int[] ea, int[] eb, double[] dir, boolean[] extra, int start, int end) {
            this.dir = dir;
            int m = extra.length;
            int[] deg = new int[n];
            List<Integer> copies = new ArrayList<>(m + m / 4 + 1);
            for (int e = 0; e < m; e++) {
                copies.add(e);
                if (extra[e]) {
                    copies.add(e);
                }
            }
            for (int e : copies) {
                deg[ea[e]]++;
                deg[eb[e]]++;
            }
            int s = -1;
            int t = -1;
            for (int v = 0; v < n; v++) {
                if (deg[v] % 2 == 0) {
                    continue;
                }
                if (t >= 0) {
                    throw new IllegalStateException("Briefträgerweg: mehr als zwei ungerade Knoten");
                }
                if (s < 0) {
                    s = v;
                } else {
                    t = v;
                }
            }
            // Die Paarung macht den Wunschstart (sonst das Wunschziel) zu einem der beiden Enden.
            if (s >= 0 && (start >= 0 ? start == t : end == s)) {
                int swap = s;
                s = t;
                t = swap;
            }
            boolean open = s >= 0;
            int c = copies.size() + (open ? 1 : 0);
            edgeOf = new int[c];
            nodeOf = new int[2 * c];
            for (int i = 0; i < copies.size(); i++) {
                int e = copies.get(i);
                edgeOf[i] = e;
                nodeOf[2 * i] = ea[e];
                nodeOf[2 * i + 1] = eb[e];
            }
            if (open) {
                edgeOf[c - 1] = -1;
                nodeOf[2 * c - 2] = t;
                nodeOf[2 * c - 1] = s;
                virtual = c - 1;
                from = s;
            } else {
                virtual = -1;
                from = start >= 0 ? start : end >= 0 ? end : ea[0];
            }
            int[] count = new int[n];
            for (int h = 0; h < 2 * c; h++) {
                count[nodeOf[h]]++;
            }
            at = new int[n][];
            for (int v = 0; v < n; v++) {
                at[v] = new int[count[v]];
                count[v] = 0;
            }
            for (int h = 0; h < 2 * c; h++) {
                at[nodeOf[h]][count[nodeOf[h]]++] = h;
            }
            partner = new int[2 * c];
            for (int v = 0; v < n; v++) {
                pairStraight(at[v]);
            }
            trail = new int[2 * c];
            labelTrails();
        }

        double dx(int h) {
            int e = edgeOf[h >> 1];
            return e < 0 ? 0 : dir[4 * e + 2 * (h & 1)];
        }

        double dy(int h) {
            int e = edgeOf[h >> 1];
            return e < 0 ? 0 : dir[4 * e + 2 * (h & 1) + 1];
        }

        /** Wendekosten des Übergangs h1 → h2 an einem Knoten: 0 geradeaus, 1 Umkehr. */
        double turn(int h1, int h2) {
            if (edgeOf[h1 >> 1] < 0 || edgeOf[h2 >> 1] < 0) {
                return VIRTUAL_TURN;
            }
            return (1 + dx(h1) * dx(h2) + dy(h1) * dy(h2)) / 2;
        }

        /** Paart die Kantenenden eines Knotens, die geradesten Paare zuerst. */
        private void pairStraight(int[] hs) {
            int d = hs.length;
            int pairs = d * (d - 1) / 2;
            long[] order = new long[pairs];
            double[] cost = new double[pairs];
            int q = 0;
            for (int i = 0; i < d; i++) {
                for (int j = i + 1; j < d; j++) {
                    cost[q] = turn(hs[i], hs[j]);
                    order[q] = (long) i << 32 | j;
                    q++;
                }
            }
            Integer[] idx = new Integer[pairs];
            for (int i = 0; i < pairs; i++) {
                idx[i] = i;
            }
            Arrays.sort(idx, (a, b) -> cost[a] != cost[b] ? Double.compare(cost[a], cost[b]) : Long.compare(order[a], order[b]));
            boolean[] used = new boolean[d];
            for (int p : idx) {
                int i = (int) (order[p] >>> 32);
                int j = (int) order[p];
                if (!used[i] && !used[j]) {
                    used[i] = true;
                    used[j] = true;
                    partner[hs[i]] = hs[j];
                    partner[hs[j]] = hs[i];
                }
            }
        }

        /** Nummeriert die geschlossenen Züge, die das Übergangssystem bildet. */
        private void labelTrails() {
            Arrays.fill(trail, -1);
            int id = 0;
            for (int h0 = 0; h0 < trail.length; h0++) {
                if (trail[h0] >= 0) {
                    continue;
                }
                int h = h0;
                do {
                    trail[h] = id;
                    trail[h ^ 1] = id;
                    h = partner[h ^ 1];
                } while (h != h0);
                id++;
            }
        }

        /** Verschmilzt alle Züge zu einem und liest den Weg ab. */
        int[] walk(Cancel cancel) {
            mergeTrails(cancel);
            int total = edgeOf.length - (virtual >= 0 ? 1 : 0);
            int[] out = new int[total];
            int first;
            if (virtual >= 0) {
                first = partner[2 * virtual + 1];
            } else {
                first = worstTransitionExit(at[from]);
            }
            int k = 0;
            int h = first;
            while (true) {
                out[k++] = 2 * edgeOf[h >> 1] + (h & 1);
                int next = partner[h ^ 1];
                if (next == first || (virtual >= 0 && next >> 1 == virtual)) {
                    break;
                }
                h = next;
            }
            if (k != total) {
                throw new IllegalStateException("Briefträgerweg unvollständig: " + k + " von " + total + " Kanten");
            }
            return out;
        }

        /**
         * Ein Rundweg beginnt und endet am Startknoten: Dort wird der Übergang mit den
         * höchsten Wendekosten aufgeschnitten — er käme sonst als Knick in die Naht.
         */
        private int worstTransitionExit(int[] hs) {
            int best = hs[0];
            double worst = -1;
            for (int h : hs) {
                double c = turn(h, partner[h]);
                if (c > worst + 1e-12) {
                    worst = c;
                    best = h;
                }
            }
            return best;
        }

        /**
         * Gierig über alle Knoten: jeweils die Umpaarung mit dem kleinsten Anstieg der
         * Wendekosten, die zwei verschiedene Züge verbindet. Veraltete Einträge der
         * Warteschlange werden beim Herausnehmen neu bewertet.
         */
        private void mergeTrails(Cancel cancel) {
            UnionFind uf = new UnionFind(trail.length);
            PriorityQueue<double[]> queue = new PriorityQueue<>(
                    (a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : Double.compare(a[1], b[1]));
            for (int v = 0; v < at.length; v++) {
                double[] best = bestMerge(v, uf);
                if (best != null) {
                    queue.add(new double[]{best[0], v});
                }
            }
            while (!queue.isEmpty()) {
                cancel.check();
                double[] top = queue.poll();
                int v = (int) top[1];
                double[] best = bestMerge(v, uf);
                if (best == null) {
                    continue;
                }
                if (best[0] > top[0] + 1e-12) {
                    queue.add(new double[]{best[0], v});
                    continue;
                }
                int x1 = (int) best[1];
                int x2 = (int) best[2];
                int y1 = partner[x1];
                int y2 = partner[x2];
                if (best[3] == 0) {
                    link(x1, x2);
                    link(y1, y2);
                } else {
                    link(x1, y2);
                    link(y1, x2);
                }
                uf.union(trail[x1], trail[x2]);
                double[] again = bestMerge(v, uf);
                if (again != null) {
                    queue.add(new double[]{again[0], v});
                }
            }
        }

        private void link(int a, int b) {
            partner[a] = b;
            partner[b] = a;
        }

        /**
         * Beste Umpaarung am Knoten v: {Anstieg, x1, x2, Variante} — Variante 0 paart
         * (x1, x2) und (y1, y2), Variante 1 (x1, y2) und (y1, x2); null, wenn alle
         * Übergänge dort schon zum selben Zug gehören.
         */
        private double[] bestMerge(int v, UnionFind uf) {
            int[] hs = at[v];
            double[] best = null;
            for (int i = 0; i < hs.length; i++) {
                int x1 = hs[i];
                int y1 = partner[x1];
                if (x1 > y1) {
                    continue;
                }
                for (int j = i + 1; j < hs.length; j++) {
                    int x2 = hs[j];
                    int y2 = partner[x2];
                    if (x2 > y2 || uf.find(trail[x1]) == uf.find(trail[x2])) {
                        continue;
                    }
                    double old = turn(x1, y1) + turn(x2, y2);
                    double v0 = turn(x1, x2) + turn(y1, y2) - old;
                    double v1 = turn(x1, y2) + turn(y1, x2) - old;
                    double delta = Math.min(v0, v1);
                    if (best == null || delta < best[0] - 1e-12) {
                        best = new double[]{delta, x1, x2, v0 <= v1 ? 0 : 1};
                    }
                }
            }
            return best;
        }
    }
}
