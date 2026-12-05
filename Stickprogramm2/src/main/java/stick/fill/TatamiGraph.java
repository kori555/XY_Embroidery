package stick.fill;

import java.util.Arrays;
import java.util.List;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.route.Matching;
import stick.route.UnionFind;

/**
 * Der Stickgraph einer Tatami-Lage nach Ink/Stitch ({@code build_fill_stitch_graph},
 * {@code find_stitch_path}).
 *
 * <p>Knoten sind die Reihenenden (Knoten 2i = Ende a von Stück i, 2i + 1 = Ende b).
 * Kanten: je Reihenstück eine Reihenkante; je Umriss die Randkanten zwischen den
 * nach Bogenlänge sortierten Enden, zyklisch, und jede zweite davon doppelt. So hat
 * jeder Knoten Grad 4 (1 Reihe + 2 Rand + 1 doppelt) — vorausgesetzt, jeder Umriss hat
 * eine gerade Zahl Enden, was für geschlossene Umrisse gilt. Wo die Zuordnung zum
 * nächsten Umriss das verletzt (enge Stellen zwischen Loch und Außenrand), paart
 * {@link Matching} die ungeraden Knoten je Zusammenhangskomponente mit Zusatzkanten.</p>
 *
 * <p>Der Weg: Hierholzer ab dem END-Knoten, Reihenkanten bevorzugt; die Kanten
 * werden beim Zurücklaufen gesammelt. Das Ergebnis ist ein Kreis vom Endknoten zum
 * Endknoten (nach {@link #openPath} ein Weg vom Start- zum Endknoten), und — die
 * entscheidende Eigenschaft — Randwege liegen darin vor den Reihen ihrer Gegend:
 * Verbindungen laufen unter noch offene Reihen. Abweichend von Ink/Stitch wird ohne
 * freie Reihenkante die kürzeste freie Kante genommen (siehe {@link #circuit}).</p>
 */
final class TatamiGraph {

    static final byte SEGMENT = 0;
    static final byte OUTLINE = 1;
    static final byte EXTRA = 2;
    static final byte FIX = 3;
    /** Gelöschte Doppelung (siehe {@link #openPath}). */
    static final byte DEAD = 4;
    /** Sortierschlüssel: Knotennummer in den unteren 28 Bit, darüber die Bogenlänge in µm. */
    private static final int NODE_BITS = 28;
    private static final long NODE_MASK = (1L << NODE_BITS) - 1;
    private static final double ARC_UNITS = 1e3;

    private final Rows rows;
    private final List<Polyline> loops;
    private final double[][] loopCum;

    int nodes;
    double[] x;
    double[] y;
    private int[] nodeLoop;
    private double[] nodeArc;

    int edges;
    int[] eu;
    int[] ev;
    byte[] type;

    /** Je Umriss: Knoten nach Bogenlänge und je Paar (i, i+1) die Doppelung. */
    private final Ring[] rings;

    private int[] adjStart;
    private int[] adj;
    private boolean[] used;

    private TatamiGraph(Rows rows, List<Polyline> loops) {
        this.rows = rows;
        this.loops = loops;
        this.rings = new Ring[loops.size()];
        this.loopCum = new double[loops.size()][];
        for (int l = 0; l < loopCum.length; l++) {
            loopCum[l] = Geo.arcLengths(loops.get(l));
        }
    }

    /** Graph aus den Reihenstücken und den Umrissen, an denen sie enden. */
    static TatamiGraph build(Rows rows, List<Polyline> loops) {
        TatamiGraph g = new TatamiGraph(rows, loops);
        g.buildNodes();
        g.buildEdges();
        g.fixParity();
        return g;
    }

    // --------------------------------------------------------------------- Aufbau

    private void buildNodes() {
        int n = 2 * rows.count;
        x = new double[n];
        y = new double[x.length];
        nodeLoop = new int[x.length];
        nodeArc = new double[x.length];
        nodes = n;
        LoopIndex index = new LoopIndex(loops, loopCum);
        double[] hit = new double[3];
        for (int i = 0; i < rows.count; i++) {
            x[2 * i] = rows.ax[i];
            y[2 * i] = rows.ay[i];
            x[2 * i + 1] = rows.bx[i];
            y[2 * i + 1] = rows.by[i];
            index.nearest(rows.rax[i], rows.ray[i], hit);
            nodeLoop[2 * i] = (int) hit[0];
            nodeArc[2 * i] = hit[1];
            index.nearest(rows.rbx[i], rows.rby[i], hit);
            nodeLoop[2 * i + 1] = (int) hit[0];
            nodeArc[2 * i + 1] = hit[1];
        }
    }

    private void buildEdges() {
        int n = rows.count;
        eu = new int[Math.max(8, 4 * n)];
        ev = new int[eu.length];
        type = new byte[eu.length];
        for (int i = 0; i < n; i++) {
            addEdge(2 * i, 2 * i + 1, SEGMENT);
        }
        // Knoten je Umriss sammeln (Zählsortierung), dann je Umriss nach Bogenlänge: Schlüssel
        // = Bogenlänge in µm und Knoten in einem long — primitiv sortiert, Gleichstand nach Knoten.
        int[] start = new int[loops.size() + 1];
        for (int v = 0; v < nodes; v++) {
            start[nodeLoop[v] + 1]++;
        }
        for (int l = 0; l < loops.size(); l++) {
            start[l + 1] += start[l];
        }
        long[] keys = new long[nodes];
        int[] fill = Arrays.copyOf(start, loops.size());
        for (int v = 0; v < nodes; v++) {
            keys[fill[nodeLoop[v]]++] = (Math.round(nodeArc[v] * ARC_UNITS) << NODE_BITS) | v;
        }
        for (int l = 0; l < loops.size(); l++) {
            Arrays.sort(keys, start[l], start[l + 1]);
            int m = start[l + 1] - start[l];
            Ring r = new Ring(m);
            for (int i = 0; i < m; i++) {
                r.node[i] = (int) (keys[start[l] + i] & NODE_MASK);
            }
            if (m >= 2) {
                for (int i = 0; i < m; i++) {
                    int a = r.node[i];
                    int b = r.node[(i + 1) % m];
                    addEdge(a, b, OUTLINE);
                    r.extra[i] = i % 2 == 0 ? addEdge(a, b, EXTRA) : -1;
                }
            }
            rings[l] = r;
        }
    }

    /** Ungerade Knoten (je Komponente) mit möglichst kurzen Zusatzkanten paaren. */
    private void fixParity() {
        int[] deg = degrees();
        UnionFind uf = components();
        int[] odd = new int[nodes];
        int nOdd = 0;
        for (int v = 0; v < nodes; v++) {
            if (deg[v] % 2 != 0) {
                odd[nOdd++] = v;
            }
        }
        if (nOdd == 0) {
            return;
        }
        boolean[] done = new boolean[nOdd];
        int[] group = new int[nOdd];
        for (int i = 0; i < nOdd; i++) {
            if (done[i]) {
                continue;
            }
            int m = 0;
            int root = uf.find(odd[i]);
            for (int j = i; j < nOdd; j++) {
                if (!done[j] && uf.find(odd[j]) == root) {
                    group[m++] = odd[j];
                    done[j] = true;
                }
            }
            int[] members = Arrays.copyOf(group, m);
            int[] mate = Matching.minWeightPairs(m, (a, b) -> Geo.dist(x[members[a]], y[members[a]],
                    x[members[b]], y[members[b]]));
            for (int a = 0; a < m; a++) {
                if (a < mate[a]) {
                    addEdge(members[a], members[mate[a]], FIX);
                }
            }
        }
    }

    int[] degrees() {
        int[] deg = new int[nodes];
        for (int e = 0; e < edges; e++) {
            if (type[e] == DEAD) {
                continue;
            }
            deg[eu[e]]++;
            deg[ev[e]]++;
        }
        return deg;
    }

    /** Zusammenhangskomponenten über alle Kanten. */
    UnionFind components() {
        UnionFind uf = new UnionFind(nodes);
        for (int e = 0; e < edges; e++) {
            if (type[e] != DEAD) {
                uf.union(eu[e], ev[e]);
            }
        }
        return uf;
    }

    private int addEdge(int a, int b, byte t) {
        if (edges == eu.length) {
            int c = 2 * edges;
            eu = Arrays.copyOf(eu, c);
            ev = Arrays.copyOf(ev, c);
            type = Arrays.copyOf(type, c);
        }
        eu[edges] = a;
        ev[edges] = b;
        type[edges] = t;
        adjStart = null;
        return edges++;
    }

    // ----------------------------------------------------------------- Offener Weg

    /**
     * Macht aus dem Kreis durch s und e einen offenen Weg von s nach e: Auf dem
     * kürzeren Umrissbogen zwischen beiden wird jede Doppelung umgekehrt (vorhandene
     * entfällt, fehlende kommt hinzu). Das ändert den Grad jedes inneren Bogenknotens
     * um 0 oder ±2, nur s und e werden ungerade — ein Euler-Weg von s nach e existiert
     * dann, und der Faden muss nicht erst zu e und von dort wieder zurück. Geht nur,
     * wenn beide auf demselben Umriss liegen; sonst {@code false}.
     */
    boolean openPath(int s, int e) {
        if (s == e || nodeLoop[s] != nodeLoop[e]) {
            return false;
        }
        Ring r = rings[nodeLoop[s]];
        int m = r.size();
        int ps = r.indexOf(s);
        int pe = r.indexOf(e);
        if (ps < 0 || pe < 0) {
            return false;
        }
        double total = loopCum[nodeLoop[s]][loopCum[nodeLoop[s]].length - 1];
        double forward = nodeArc[e] - nodeArc[s];
        forward -= Math.floor(forward / total) * total;
        int from = forward <= total / 2 ? ps : pe;
        int to = forward <= total / 2 ? pe : ps;
        for (int i = from; i != to; i = (i + 1) % m) {
            if (r.extra[i] >= 0) {
                type[r.extra[i]] = DEAD;
                r.extra[i] = -1;
            } else {
                r.extra[i] = addEdge(r.node[i], r.node[(i + 1) % m], EXTRA);
            }
        }
        adjStart = null;
        return true;
    }

    // -------------------------------------------------------------------- Abfragen

    /** Umriss, dem Knoten v zugeordnet ist. */
    int loopOf(int v) {
        return nodeLoop[v];
    }

    /** Bogenlänge von Knoten v auf seinem Umriss. */
    double arcOf(int v) {
        return nodeArc[v];
    }

    /** Umriss l und seine Bogenlängen ({@link Geo#arcLengths}). */
    Polyline loop(int l) {
        return loops.get(l);
    }

    double[] loopArcs(int l) {
        return loopCum[l];
    }

    /** Nächster Punkt aller Umrisse zu (px, py): {x, y}. */
    double[] nearestOnOutline(double px, double py) {
        double[] best = null;
        for (Polyline loop : loops) {
            double[] q = Geo.nearest(loop, px, py);
            if (best == null || q[3] < best[3]) {
                best = q;
            }
        }
        return best == null ? null : new double[]{best[0], best[1]};
    }

    /** Knoten mit mindestens einer Kante, der (px, py) am nächsten liegt. */
    int nearestNode(double px, double py) {
        int[] deg = degrees();
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (int v = 0; v < nodes; v++) {
            if (deg[v] == 0) {
                continue;
            }
            double d = Geo.dist(px, py, x[v], y[v]);
            if (d < bd) {
                bd = d;
                best = v;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- Euler-Kreis

    /**
     * Euler-Weg durch die Komponente von {@code end}, endend dort, in Nährichtung als
     * Tripel (Kante, von, nach): ein Kreis, wenn alle Grade gerade sind, sonst ab dem
     * anderen ungeraden Knoten (siehe {@link #openPath}). Hierholzer mit Stapel ab dem
     * Endknoten; an jedem Knoten wird die Reihenkante bevorzugt, sonst die kürzeste
     * freie Kante. (Ink/Stitch nimmt die erste. Die kürzeste hält die Suche örtlich:
     * Lange Randwege fallen erst an, wenn eine Gegend fertig ist, und stehen nach dem
     * Umdrehen vor deren Reihen — gemessen am U bei 90° 0 statt 30 mm obenauf.) Die
     * Kanten fallen beim Zurücklaufen an, darum stehen Randwege vor ihren Reihen.
     */
    int[] circuit(int end) {
        ensureAdjacency();
        int[] out = new int[3 * 16];
        int n = 0;
        int[] stV = new int[edges + 1];
        int[] stE = new int[edges + 1];
        int sp = 0;
        stV[sp] = end;
        stE[sp] = -1;
        sp++;
        int lastV = -1;
        int lastE = -1;
        while (sp > 0) {
            int v = stV[sp - 1];
            int e = nextEdge(v);
            if (e < 0) {
                if (lastV >= 0) {
                    if (n + 3 > out.length) {
                        out = Arrays.copyOf(out, 2 * out.length);
                    }
                    out[n++] = lastE;
                    out[n++] = lastV;
                    out[n++] = v;
                }
                lastV = v;
                lastE = stE[sp - 1];
                sp--;
            } else {
                used[e] = true;
                stV[sp] = eu[e] == v ? ev[e] : eu[e];
                stE[sp] = e;
                sp++;
            }
        }
        return Arrays.copyOf(out, n);
    }

    private int nextEdge(int v) {
        if (v < 2 * rows.count && !used[v / 2]) {
            return v / 2;
        }
        int best = -1;
        double bestLen = Double.MAX_VALUE;
        for (int a = adjStart[v]; a < adjStart[v + 1]; a++) {
            int e = adj[a];
            if (!used[e]) {
                double len = Geo.dist(x[eu[e]], y[eu[e]], x[ev[e]], y[ev[e]]);
                if (len < bestLen) {
                    bestLen = len;
                    best = e;
                }
            }
        }
        return best;
    }

    private void ensureAdjacency() {
        if (adjStart != null) {
            return;
        }
        adjStart = new int[nodes + 1];
        for (int e = 0; e < edges; e++) {
            if (type[e] != DEAD) {
                adjStart[eu[e] + 1]++;
                adjStart[ev[e] + 1]++;
            }
        }
        for (int v = 0; v < nodes; v++) {
            adjStart[v + 1] += adjStart[v];
        }
        adj = new int[adjStart[nodes]];
        int[] fill = Arrays.copyOf(adjStart, nodes);
        for (int e = 0; e < edges; e++) {
            if (type[e] != DEAD) {
                adj[fill[eu[e]]++] = e;
                adj[fill[ev[e]]++] = e;
            }
        }
        if (used == null || used.length < edges) {
            used = new boolean[edges];
        }
    }

    // ---------------------------------------------------------------------- Hilfen

    /** Knoten eines Umrisses in Bogenlängenfolge und die Doppelungen zwischen Nachbarn. */
    private static final class Ring {
        final int[] node;
        /** Doppelung des Paars (i, i+1), −1 = keine. */
        final int[] extra;

        Ring(int m) {
            node = new int[m];
            extra = new int[m];
            Arrays.fill(extra, -1);
        }

        int size() {
            return node.length;
        }

        int indexOf(int v) {
            for (int i = 0; i < node.length; i++) {
                if (node[i] == v) {
                    return i;
                }
            }
            return -1;
        }
    }

    /**
     * Nächster Umrisspunkt für viele Anfragen: Stützpunkte in Eimern von
     * {@link #CELL_MM}, gesucht in wachsenden Ringen um die Anfrage.
     */
    private static final class LoopIndex {
        private static final double CELL_MM = 0.5;
        private final List<Polyline> loops;
        private final double[][] cum;
        private final double x0;
        private final double y0;
        private final int cw;
        private final int ch;
        private final int[] head;
        private final int[] next;
        private final int[] vLoop;
        private final int[] vIdx;
        private final double maxSeg;

        LoopIndex(List<Polyline> loops, double[][] cum) {
            this.loops = loops;
            this.cum = cum;
            double bx0 = Double.MAX_VALUE;
            double by0 = Double.MAX_VALUE;
            double bx1 = -Double.MAX_VALUE;
            double by1 = -Double.MAX_VALUE;
            int total = 0;
            double seg = 0;
            for (int l = 0; l < loops.size(); l++) {
                Polyline p = loops.get(l);
                total += p.size();
                for (int i = 0; i < p.size(); i++) {
                    bx0 = Math.min(bx0, p.x(i));
                    by0 = Math.min(by0, p.y(i));
                    bx1 = Math.max(bx1, p.x(i));
                    by1 = Math.max(by1, p.y(i));
                }
                for (int i = 1; i < cum[l].length; i++) {
                    seg = Math.max(seg, cum[l][i] - cum[l][i - 1]);
                }
            }
            maxSeg = seg;
            x0 = total == 0 ? 0 : bx0;
            y0 = total == 0 ? 0 : by0;
            cw = total == 0 ? 1 : (int) ((bx1 - bx0) / CELL_MM) + 1;
            ch = total == 0 ? 1 : (int) ((by1 - by0) / CELL_MM) + 1;
            head = new int[cw * ch];
            Arrays.fill(head, -1);
            next = new int[total];
            vLoop = new int[total];
            vIdx = new int[total];
            int k = 0;
            for (int l = 0; l < loops.size(); l++) {
                Polyline p = loops.get(l);
                for (int i = 0; i < p.size(); i++, k++) {
                    int c = cell(p.x(i), p.y(i));
                    vLoop[k] = l;
                    vIdx[k] = i;
                    next[k] = head[c];
                    head[c] = k;
                }
            }
        }

        private int cell(double px, double py) {
            int cx = Math.max(0, Math.min(cw - 1, (int) ((px - x0) / CELL_MM)));
            int cy = Math.max(0, Math.min(ch - 1, (int) ((py - y0) / CELL_MM)));
            return cy * cw + cx;
        }

        /** {Umriss, Bogenlänge, Abstand} des nächsten Umrisspunkts. */
        void nearest(double px, double py, double[] out) {
            out[0] = 0;
            out[1] = 0;
            out[2] = Double.MAX_VALUE;
            if (next.length == 0) {
                return;
            }
            int c = cell(px, py);
            int cx = c % cw;
            int cy = c / cw;
            int rMax = Math.max(cw, ch);
            for (int r = 0; r <= rMax; r++) {
                for (int yy = cy - r; yy <= cy + r; yy++) {
                    if (yy < 0 || yy >= ch) {
                        continue;
                    }
                    boolean edgeRow = yy == cy - r || yy == cy + r;
                    for (int xx = cx - r; xx <= cx + r; xx += edgeRow ? 1 : 2 * r) {
                        if (xx >= 0 && xx < cw) {
                            scanCell(yy * cw + xx, px, py, out);
                        }
                        if (r == 0) {
                            break;
                        }
                    }
                }
                // Alles außerhalb von Ring r ist mindestens r·Zelle entfernt (minus eine Strecke).
                if (out[2] <= r * CELL_MM - maxSeg) {
                    return;
                }
            }
        }

        private void scanCell(int c, double px, double py, double[] out) {
            for (int k = head[c]; k >= 0; k = next[k]) {
                int l = vLoop[k];
                Polyline p = loops.get(l);
                int n = p.size();
                int i = vIdx[k];
                segment(l, p, i, (i + 1) % n, i, px, py, out);
                segment(l, p, (i - 1 + n) % n, i, (i - 1 + n) % n, px, py, out);
            }
        }

        private void segment(int l, Polyline p, int a, int b, int arcIdx, double px, double py, double[] out) {
            if (a == b) {
                double d = Geo.dist(px, py, p.x(a), p.y(a));
                if (d < out[2]) {
                    out[0] = l;
                    out[1] = cum[l][a];
                    out[2] = d;
                }
                return;
            }
            double t = Geo.projectOnSegment(px, py, p.x(a), p.y(a), p.x(b), p.y(b));
            double qx = p.x(a) + t * (p.x(b) - p.x(a));
            double qy = p.y(a) + t * (p.y(b) - p.y(a));
            double d = Geo.dist(px, py, qx, qy);
            if (d < out[2]) {
                out[0] = l;
                out[1] = cum[l][arcIdx] + t * (cum[l][arcIdx + 1] - cum[l][arcIdx]);
                out[2] = d;
            }
        }
    }
}
