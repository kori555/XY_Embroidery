package stick.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import stick.fill.Region;
import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.Grid;
import stick.route.CostGrid;
import stick.util.Cancel;

/**
 * Welche Inseln einer Farbebene sich wie günstig verbinden lassen.
 *
 * <p>Eine Dijkstra-Suche auf dem {@link CostGrid} startet gleichzeitig in allen
 * Zellen aller Inseln (Stand: Beginn der Ebene). Jede Zelle erbt die Insel, von der
 * aus sie am billigsten erreicht wird — ein geodätisches Voronoi-Diagramm nach den
 * Wegkosten, nicht nach der Luftlinie: Eine Brücke unter einer später gestickten
 * Farbe ist „näher" als eine gleich lange über blankem Stoff. Grenzen zwei
 * Zellen verschiedener Inseln aneinander, ist der Weg über diese Grenze ein
 * Kandidat; je Inselpaar zählt der billigste. Daraus wählt die Planung den minimalen
 * Spannbaum. Wie im euklidischen Fall enthält der Nachbarschaftsgraph der
 * Voronoi-Zellen den minimalen Spannbaum aller Paare, weitere Paare braucht es nicht.</p>
 *
 * <p>Die Wege werden aus dem Vorgängerbaum der Suche selbst zurückverfolgt, nicht mit
 * A* neu gesucht: A* ist nur in seinem Suchfenster optimal. Danach werden sie
 * geglättet (Sehnen statt Zelltreppe, dann Chaikin) — aber nur, wo das nicht teurer
 * wird, durch keine teurere Zellart führt und keine andere Insel überquert. Eine
 * Brücke berührt deshalb nur ihre beiden Inseln, und zwar in je einem Landepunkt:
 * dem Pixel der Startzelle, das am tiefsten in der Insel liegt.</p>
 *
 * <p>Die Felder werden einmal je Kostenraster angelegt und für jede Ebene
 * wiederverwendet.</p>
 */
final class IslandGraph {

    /** Kandidat für eine Verbindung zwischen den Inseln {@link #a} und {@link #b}. */
    static final class Edge {
        final int a;
        final int b;
        /** Wegkosten (mm × Faktor) nach der Suche. */
        final double cost;
        /** Geglätteter Weg vom Landepunkt in a zum Landepunkt in b (mm). */
        final Polyline path;
        /**
         * Längste zusammenhängend sichtbare Strecke (mm): auf Stoff oder auf einer
         * anderen, nicht mehr überstickten Farbe ({@link CostGrid#visibleAt}).
         */
        final double visibleMm;

        Edge(int a, int b, double cost, Polyline path, double visibleMm) {
            this.a = a;
            this.b = b;
            this.cost = cost;
            this.path = path;
            this.visibleMm = visibleMm;
        }

        int other(int region) {
            return region == a ? b : a;
        }
    }

    /** Index der längsten sichtbaren Strecke im Ergebnis von {@link CostGrid#classify}. */
    static final int VISIBLE_RUN = 4;
    /** Vorgänger-Markierung: Zelle gehört selbst zu einer Insel. */
    private static final byte SOURCE = -1;
    private static final byte UNREACHED = -2;
    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DY = {0, 0, 1, -1, 1, -1, 1, -1};
    /** Nachbarn „vorwärts" in Rasterrichtung (rechts, unten, unten rechts, unten links): jedes Paar einmal. */
    private static final int[] FORWARD = {0, 2, 4, 6};
    /** Glätten darf die Wegkosten höchstens um diesen Faktor erhöhen (wie {@link stick.route.Travel}). */
    private static final double SMOOTH_MAX_COST_RATIO = 1.10;
    private static final int SMOOTH_ITERATIONS = 2;
    private static final int CANCEL_EVERY = 1 << 16;

    private final CostGrid cost;
    private final int cols;
    private final int rows;
    private final double[] dist;
    private final int[] label;
    private final byte[] from;
    /** Je Inselzelle: globaler Pixelindex des Landepunkts und dessen Randabstand. */
    private final int[] rep;
    private final float[] repDepth;
    /** Kostenfaktoren je Zelle zu Beginn der Ebene. */
    private final float[] fac;
    private final int[] delta = new int[8];
    private final double[] halfStep = new double[8];

    /** Binärheap über Zellen mit Schlüssel {@link #dist}; {@link #heapPos} = Platz im Heap, −1 = nicht drin. */
    private final int[] heap;
    private final int[] heapPos;
    private int heapSize;

    /** Arbeitsraster der Inselmasken (Landepunkte sind Pixelmitten darauf). */
    private Grid full;
    // Ergebnis der letzten Abtastung (vermeidet Objekte in der heißen Schleife).
    private double sampledMax;
    private boolean sampledForeign;

    IslandGraph(CostGrid cost) {
        this.cost = cost;
        this.cols = cost.cols();
        this.rows = cost.rows();
        int cells = cols * rows;
        dist = new double[cells];
        label = new int[cells];
        from = new byte[cells];
        rep = new int[cells];
        repDepth = new float[cells];
        fac = new float[cells];
        heap = new int[cells];
        heapPos = new int[cells];
        Arrays.fill(heapPos, -1);
        for (int d = 0; d < 8; d++) {
            delta[d] = DY[d] * cols + DX[d];
            halfStep[d] = 0.5 * cost.cellMm() * (d < 4 ? 1 : Math.sqrt(2));
        }
    }

    /**
     * Kandidatenkanten zwischen den Inseln, nach dem aktuellen Zustand des Kostenrasters
     * (aktuelle Ebene muss gesetzt sein). Die Reihenfolge ist deterministisch.
     *
     * @param full Arbeitsraster, auf dem die Masken der Inseln liegen
     */
    List<Edge> build(List<Region> regions, Grid full, Cancel cancel) {
        List<Edge> edges = new ArrayList<>();
        if (regions.size() < 2) {
            return edges;
        }
        snapshotFactors();
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        Arrays.fill(label, -1);
        Arrays.fill(from, UNREACHED);
        this.full = full;
        PairMap pairs = new PairMap();
        seed(regions, pairs, edges);
        cancel.check();
        search(cancel);
        collectPairs(pairs);
        cancel.check();
        for (int p = 0; p < pairs.size; p++) {
            if (pairs.direct[p]) {
                continue;
            }
            int[] ca = trace(pairs.cellA[p]);
            int[] cb = trace(pairs.cellB[p]);
            Polyline path = smooth(rawPath(ca, cb), ca[ca.length - 1], cb[cb.length - 1]);
            edges.add(new Edge(pairs.lo(p), pairs.hi(p), pairs.cost[p], path, cost.classify(path)[VISIBLE_RUN]));
        }
        return edges;
    }

    // ------------------------------------------------------------------ Suche

    private void snapshotFactors() {
        for (int cy = 0, k = 0; cy < rows; cy++) {
            for (int cx = 0; cx < cols; cx++, k++) {
                fac[k] = (float) cost.factor(cx, cy);
            }
        }
    }

    /**
     * Markiert die Zellen jeder Insel als Quelle (Abstand 0) mit ihrem tiefsten Pixel
     * als Landepunkt. Teilen sich zwei Inseln eine Zelle, liegen sie weniger als eine
     * Zelle auseinander: Dann verbindet sie direkt eine Kante der Kosten 0 zwischen
     * ihren beiden Pixeln.
     */
    private void seed(List<Region> regions, PairMap pairs, List<Edge> edges) {
        for (int r = 0; r < regions.size(); r++) {
            Region reg = regions.get(r);
            Grid g = reg.grid;
            int i0 = (int) Math.round((g.x0 - full.x0) * full.ppm);
            int j0 = (int) Math.round((g.y0 - full.y0) * full.ppm);
            for (int j = 0; j < g.h; j++) {
                int cy = cost.cellY(g.cy(j));
                for (int i = 0; i < g.w; i++) {
                    int p = j * g.w + i;
                    if (!reg.mask[p]) {
                        continue;
                    }
                    int k = cy * cols + cost.cellX(g.cx(i));
                    int px = (j0 + j) * full.w + i0 + i;
                    float depth = reg.sdf.v[p];
                    int owner = label[k];
                    if (owner < 0) {
                        label[k] = r;
                        from[k] = SOURCE;
                        dist[k] = 0;
                        rep[k] = px;
                        repDepth[k] = depth;
                    } else if (owner == r) {
                        if (depth > repDepth[k]) {
                            rep[k] = px;
                            repDepth[k] = depth;
                        }
                    } else if (pairs.direct(owner, r, k)) {
                        Polyline path = Polyline.of(full.cx(rep[k] % full.w), full.cy(rep[k] / full.w),
                                full.cx(i0 + i), full.cy(j0 + j));
                        edges.add(new Edge(Math.min(owner, r), Math.max(owner, r), 0,
                                owner < r ? path : reversed(path), cost.classify(path)[VISIBLE_RUN]));
                    }
                }
            }
        }
    }

    /**
     * Dijkstra ab den Randzellen aller Inseln (innere Inselzellen können nichts
     * verbessern). Der Heap hält jede Zelle höchstens einmal (Schlüssel senken statt
     * neu einfügen): Auf großen Rastern bliebe er sonst ein Vielfaches der Zellzahl.
     */
    private void search(Cancel cancel) {
        heapSize = 0;
        for (int k = 0; k < label.length; k++) {
            if (from[k] == SOURCE && touchesOther(k)) {
                siftUp(k);
            }
        }
        int pops = 0;
        while (heapSize > 0) {
            int k = pop();
            double d = dist[k];
            if (++pops % CANCEL_EVERY == 0) {
                cancel.check();
            }
            int cy = k / cols;
            int cx = k - cy * cols;
            boolean inner = cx > 0 && cy > 0 && cx < cols - 1 && cy < rows - 1;
            double fk = fac[k];
            int lk = label[k];
            for (int dir = 0; dir < 8; dir++) {
                if (!inner) {
                    int nx = cx + DX[dir];
                    int ny = cy + DY[dir];
                    if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) {
                        continue;
                    }
                }
                int nk = k + delta[dir];
                double nd = d + halfStep[dir] * (fk + fac[nk]);
                if (nd < dist[nk]) {
                    dist[nk] = nd;
                    label[nk] = lk;
                    from[nk] = (byte) dir;
                    siftUp(nk);
                }
            }
        }
    }

    private boolean touchesOther(int k) {
        int cy = k / cols;
        int cx = k - cy * cols;
        for (int dir = 0; dir < 8; dir++) {
            int nx = cx + DX[dir];
            int ny = cy + DY[dir];
            if (nx >= 0 && ny >= 0 && nx < cols && ny < rows && label[ny * cols + nx] != label[k]) {
                return true;
            }
        }
        return false;
    }

    /** Billigster Übergang je Inselpaar über alle Paare benachbarter Zellen verschiedener Inseln. */
    private void collectPairs(PairMap pairs) {
        for (int cy = 0; cy < rows; cy++) {
            for (int cx = 0; cx < cols; cx++) {
                int k = cy * cols + cx;
                int lk = label[k];
                if (lk < 0) {
                    continue;
                }
                for (int dir : FORWARD) {
                    int nx = cx + DX[dir];
                    int ny = cy + DY[dir];
                    if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) {
                        continue;
                    }
                    int nk = k + delta[dir];
                    int ln = label[nk];
                    if (ln < 0 || ln == lk) {
                        continue;
                    }
                    double c = dist[k] + halfStep[dir] * (fac[k] + fac[nk]) + dist[nk];
                    if (lk < ln) {
                        pairs.offer(lk, ln, c, k, nk);
                    } else {
                        pairs.offer(ln, lk, c, nk, k);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Wege

    /**
     * Landepunkt in a, Zellmitten über die Grenze a|b, Landepunkt in b.
     *
     * @param ca Zellen von der Grenzzelle auf a's Seite zurück bis zu a's Quelle
     * @param cb dasselbe auf b's Seite
     */
    private Polyline rawPath(int[] ca, int[] cb) {
        Polyline p = new Polyline(ca.length + cb.length);
        int srcA = ca[ca.length - 1];
        int srcB = cb[cb.length - 1];
        addRep(p, srcA);
        for (int i = ca.length - 2; i >= 0; i--) {
            p.add(cost.centerX(ca[i] % cols), cost.centerY(ca[i] / cols));
        }
        for (int i = 0; i < cb.length - 1; i++) {
            p.add(cost.centerX(cb[i] % cols), cost.centerY(cb[i] / cols));
        }
        addRep(p, srcB);
        return p;
    }

    /** Zellen von k zurück bis zur Quelle, beide eingeschlossen. */
    private int[] trace(int k) {
        int n = 1;
        for (int c = k; from[c] != SOURCE; c -= delta[from[c]]) {
            n++;
        }
        int[] out = new int[n];
        int c = k;
        for (int i = 0; i < n; i++) {
            out[i] = c;
            if (from[c] != SOURCE) {
                c -= delta[from[c]];
            }
        }
        return out;
    }

    private void addRep(Polyline p, int cell) {
        int px = rep[cell];
        p.add(full.cx(px % full.w), full.cy(px / full.w));
    }

    /**
     * Sehnen statt Zelltreppe (galoppierende Suche wie in {@link stick.route.Travel}),
     * dann Chaikin, jeweils nur, wenn es nicht teurer wird, keine teurere Zellart
     * berührt und keine fremde Inselzelle quert.
     */
    private Polyline smooth(Polyline p, int srcA, int srcB) {
        int n = p.size();
        if (n <= 2) {
            return p;
        }
        double[] prefix = new double[n];
        double[] segMax = new double[n - 1];
        for (int i = 1; i < n; i++) {
            prefix[i] = prefix[i - 1] + sample(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i), -1, -1);
            segMax[i - 1] = sampledMax;
        }
        Polyline cut = new Polyline();
        cut.add(p.x(0), p.y(0));
        int i = 0;
        while (i < n - 1) {
            int ok = i + 1;
            int bad = n;
            for (int reach = 2; ok < n - 1; reach *= 2) {
                int j = Math.min(n - 1, i + reach);
                if (!chordFits(p, prefix, segMax, i, j, srcA, srcB)) {
                    bad = j;
                    break;
                }
                ok = j;
            }
            while (bad - ok > 1) {
                int mid = (ok + bad) >>> 1;
                if (chordFits(p, prefix, segMax, i, mid, srcA, srcB)) {
                    ok = mid;
                } else {
                    bad = mid;
                }
            }
            cut.add(p.x(ok), p.y(ok));
            i = ok;
        }
        if (cut.size() <= 2) {
            return cut;
        }
        double base = 0;
        double worst = 0;
        for (int k = 1; k < cut.size(); k++) {
            base += sample(cut.x(k - 1), cut.y(k - 1), cut.x(k), cut.y(k), -1, -1);
            worst = Math.max(worst, sampledMax);
        }
        Polyline soft = Geo.chaikin(cut, SMOOTH_ITERATIONS);
        double c = 0;
        for (int k = 1; k < soft.size(); k++) {
            c += sample(soft.x(k - 1), soft.y(k - 1), soft.x(k), soft.y(k), srcA, srcB);
            if (sampledForeign || sampledMax > worst) {
                return cut;
            }
        }
        return c <= SMOOTH_MAX_COST_RATIO * base ? soft : cut;
    }

    private boolean chordFits(Polyline p, double[] prefix, double[] segMax, int i, int j, int srcA, int srcB) {
        double worst = 0;
        for (int k = i; k < j; k++) {
            worst = Math.max(worst, segMax[k]);
        }
        double c = sample(p.x(i), p.y(i), p.x(j), p.y(j), srcA, srcB);
        return !sampledForeign && sampledMax <= worst && c <= prefix[j] - prefix[i] + 1e-9;
    }

    /**
     * Kosten der Strecke ab wie {@link CostGrid#pathCost} (Teilstücke höchstens eine
     * halbe Zelle, Faktor in deren Mitte). Nebenbei: größter Faktor ({@link #sampledMax})
     * und ob eine Inselzelle außer srcA/srcB berührt wird ({@link #sampledForeign};
     * nur geprüft, wenn srcA ≥ 0).
     */
    private double sample(double ax, double ay, double bx, double by, int srcA, int srcB) {
        double dx = bx - ax;
        double dy = by - ay;
        double len = Math.hypot(dx, dy);
        int pieces = Math.max(1, (int) Math.ceil(len / (cost.cellMm() / 2)));
        double sum = 0;
        double max = 0;
        boolean foreign = false;
        for (int k = 0; k < pieces; k++) {
            double t = (k + 0.5) / pieces;
            int c = cost.cellY(ay + t * dy) * cols + cost.cellX(ax + t * dx);
            double f = fac[c];
            sum += f;
            max = Math.max(max, f);
            foreign |= srcA >= 0 && from[c] == SOURCE && c != srcA && c != srcB;
        }
        sampledMax = max;
        sampledForeign = foreign;
        return sum * len / pieces;
    }

    private static Polyline reversed(Polyline p) {
        Polyline r = p.copy();
        r.reverse();
        return r;
    }

    // ------------------------------------------------------------------ Binärheap

    /** Fügt die Zelle ein oder rückt sie nach gesenktem Abstand nach oben. */
    private void siftUp(int cell) {
        int i = heapPos[cell];
        if (i < 0) {
            i = heapSize++;
        }
        double key = dist[cell];
        while (i > 0) {
            int parent = (i - 1) >>> 1;
            int pc = heap[parent];
            if (dist[pc] <= key) {
                break;
            }
            heap[i] = pc;
            heapPos[pc] = i;
            i = parent;
        }
        heap[i] = cell;
        heapPos[cell] = i;
    }

    private int pop() {
        int top = heap[0];
        heapPos[top] = -1;
        int n = --heapSize;
        if (n > 0) {
            int cell = heap[n];
            double key = dist[cell];
            int i = 0;
            while (true) {
                int m = 2 * i + 1;
                if (m >= n) {
                    break;
                }
                if (m + 1 < n && dist[heap[m + 1]] < dist[heap[m]]) {
                    m++;
                }
                if (dist[heap[m]] >= key) {
                    break;
                }
                heap[i] = heap[m];
                heapPos[heap[i]] = i;
                i = m;
            }
            heap[i] = cell;
            heapPos[cell] = i;
        }
        return top;
    }

    // ------------------------------------------------------------------ Inselpaare

    /**
     * Bester Übergang je Inselpaar (lo &lt; hi), offene Adressierung über den
     * 64-bit-Schlüssel lo·2³² + hi, Einfügereihenfolge = Ergebnisreihenfolge.
     */
    private static final class PairMap {
        private long[] keys = new long[64];
        private int[] slots = new int[64];
        int size;
        long[] pair = new long[16];
        double[] cost = new double[16];
        int[] cellA = new int[16];
        int[] cellB = new int[16];
        boolean[] direct = new boolean[16];

        int lo(int p) {
            return (int) (pair[p] >>> 32);
        }

        int hi(int p) {
            return (int) pair[p];
        }

        /** Meldet eine direkte Berührung; true, wenn das Paar neu ist. */
        boolean direct(int a, int b, int cell) {
            int lo = Math.min(a, b);
            int hi = Math.max(a, b);
            int p = find(lo, hi);
            if (p >= 0) {
                return false;
            }
            p = insert(lo, hi);
            cost[p] = 0;
            direct[p] = true;
            cellA[p] = cell;
            cellB[p] = cell;
            return true;
        }

        void offer(int lo, int hi, double c, int a, int b) {
            int p = find(lo, hi);
            if (p < 0) {
                p = insert(lo, hi);
                cost[p] = Double.POSITIVE_INFINITY;
            }
            if (c < cost[p] && !direct[p]) {
                cost[p] = c;
                cellA[p] = a;
                cellB[p] = b;
            }
        }

        private int find(int lo, int hi) {
            long key = ((long) lo << 32) | hi;
            int mask = keys.length - 1;
            for (int s = hash(key) & mask; ; s = (s + 1) & mask) {
                if (slots[s] == 0) {
                    return -1;
                }
                if (keys[s] == key) {
                    return slots[s] - 1;
                }
            }
        }

        private int insert(int lo, int hi) {
            if (2 * (size + 1) > keys.length) {
                rehash();
            }
            long key = ((long) lo << 32) | hi;
            if (size == pair.length) {
                int cap = size * 2;
                pair = Arrays.copyOf(pair, cap);
                cost = Arrays.copyOf(cost, cap);
                cellA = Arrays.copyOf(cellA, cap);
                cellB = Arrays.copyOf(cellB, cap);
                direct = Arrays.copyOf(direct, cap);
            }
            int p = size++;
            pair[p] = key;
            place(key, p);
            return p;
        }

        private void place(long key, int p) {
            int mask = keys.length - 1;
            int s = hash(key) & mask;
            while (slots[s] != 0) {
                s = (s + 1) & mask;
            }
            keys[s] = key;
            slots[s] = p + 1;
        }

        private void rehash() {
            keys = new long[keys.length * 2];
            slots = new int[slots.length * 2];
            for (int p = 0; p < size; p++) {
                place(pair[p], p);
            }
        }

        private static int hash(long key) {
            long h = key * 0x9E3779B97F4A7C15L;
            return (int) (h ^ (h >>> 32));
        }
    }
}
