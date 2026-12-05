package stick.raster;

import stick.geom.Polyline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Das Skelett als Graph: Knoten an Verzweigungen und Enden, Kanten entlang der
 * Pixelketten dazwischen, in Millimetern.
 *
 * <p>Knoten: Verzweigungspixel (≥ 3 Skelettnachbarn) werden mit ihren
 * 8-Nachbarn gleicher Art zu einem Knoten im Schwerpunkt zusammengefasst;
 * Endpixel (1 Nachbar) sind Knoten an ihrer Pixelmitte; ein einzelnes Pixel ohne
 * Nachbarn ist ein Knoten ohne Kanten. Kanten laufen von Knoten zu Knoten durch
 * die Pixelmitten der Kette. Eine reine Schleife (Ring ohne Verzweigung) wird eine
 * Kante mit {@code a == b} an einem Knoten auf ihrem ersten Pixel.</p>
 *
 * <p>Breiten: {@code 2·(edt − 0,5 px)} — dieselbe Randlage wie {@link Sdf}, exakt
 * für ungerade Strichbreiten, gerade erscheinen 1 px schmaler.</p>
 */
public final class SkelGraph {

    /** Ein Verzweigungs-, End- oder Schleifenknoten. */
    public static final class Node {
        /** Lage in mm (global). */
        public final double x;
        public final double y;
        /** Strichbreite am Knoten in mm. */
        public final double widthMm;
        /**
         * Anliegende Kanten; eine Schleife steht zweimal darin (beide Enden), damit
         * {@code edges.size()} der Grad ist.
         */
        public final List<Edge> edges = new ArrayList<>(4);
        /** Position in {@link SkelGraph#nodes}. */
        public int index;
        private boolean removed;

        Node(double x, double y, double widthMm) {
            this.x = x;
            this.y = y;
            this.widthMm = widthMm;
        }

        public int degree() {
            return edges.size();
        }
    }

    /** Eine Pixelkette zwischen zwei Knoten. */
    public static final class Edge {
        public final Node a;
        public final Node b;
        /** Von a nach b (offen; bei a == b sind erster und letzter Punkt gleich). */
        public final Polyline path;
        /** Strichbreite in mm je Punkt von {@link #path}. */
        public final double[] widthMm;
        public final double lengthMm;
        /** Position in {@link SkelGraph#edges}. */
        public int index;
        private boolean removed;

        Edge(Node a, Node b, Polyline path, double[] widthMm) {
            this.a = a;
            this.b = b;
            this.path = path;
            this.widthMm = widthMm;
            this.lengthMm = path.length();
        }

        public boolean isLoop() {
            return a == b;
        }

        /** Das andere Ende, von {@code n} aus gesehen. */
        public Node other(Node n) {
            return n == a ? b : a;
        }
    }

    public final Grid grid;
    public final List<Node> nodes = new ArrayList<>();
    public final List<Edge> edges = new ArrayList<>();

    private SkelGraph(Grid grid) {
        this.grid = grid;
    }

    /**
     * @param skel  1 px breites Skelett (etwa aus {@link Skeleton#thin}) auf {@code g}
     * @param edtPx Randabstand je Pixel wie {@link Edt#distanceToBackground}
     */
    public static SkelGraph build(boolean[] skel, float[] edtPx, Grid g) {
        return new Builder(skel, edtPx, g).build();
    }

    /** Summe aller Kantenlängen in mm. */
    public double totalLengthMm() {
        double s = 0;
        for (Edge e : edges) {
            s += e.lengthMm;
        }
        return s;
    }

    /**
     * Entfernt Sporne: Endkanten (ein Ende hat Grad 1, das andere ≥ 3) kürzer als
     * {@code minLenMm}, die kürzeste zuerst, bis keine mehr übrig ist. Ein Knoten,
     * der dadurch Grad 2 bekommt, verschwindet, seine beiden Kanten werden eine.
     * Eine Kante zwischen zwei Enden bleibt immer — so geht keine Komponente verloren.
     *
     * @return Anzahl entfernter Sporne
     */
    public int prune(double minLenMm) {
        PriorityQueue<Edge> queue = new PriorityQueue<>(
                Comparator.<Edge>comparingDouble(e -> e.lengthMm).thenComparingInt(e -> e.index));
        for (Edge e : edges) {
            if (isSpur(e, minLenMm)) {
                queue.add(e);
            }
        }
        int removed = 0;
        int serial = edges.size();
        while (!queue.isEmpty()) {
            Edge e = queue.poll();
            if (e.removed || !isSpur(e, minLenMm)) {
                continue;
            }
            Node tip = e.a.degree() == 1 ? e.a : e.b;
            Node hub = e.other(tip);
            e.removed = true;
            hub.edges.remove(e);
            tip.edges.clear();
            tip.removed = true;
            removed++;
            if (hub.degree() == 2 && hub.edges.get(0) != hub.edges.get(1)) {
                Edge merged = merge(hub);
                merged.index = serial++;
                if (isSpur(merged, minLenMm)) {
                    queue.add(merged);
                }
            }
        }
        if (removed > 0) {
            edges.removeIf(x -> x.removed);
            nodes.removeIf(x -> x.removed);
            renumber();
        }
        return removed;
    }

    private static boolean isSpur(Edge e, double minLenMm) {
        if (e.isLoop() || e.lengthMm >= minLenMm) {
            return false;
        }
        int da = e.a.degree();
        int db = e.b.degree();
        return (da == 1 && db >= 3) || (db == 1 && da >= 3);
    }

    /** Verschmilzt die beiden Kanten am Grad-2-Knoten {@code hub} zu einer. */
    private Edge merge(Node hub) {
        Edge e1 = hub.edges.get(0);
        Edge e2 = hub.edges.get(1);
        Node u = e1.other(hub);
        Node v = e2.other(hub);
        boolean flip1 = e1.a == hub;
        boolean flip2 = e2.b == hub;
        int n1 = e1.path.size();
        int n2 = e2.path.size();
        Polyline p = new Polyline(n1 + n2 - 1);
        double[] wd = new double[n1 + n2 - 1];
        for (int k = 0; k < n1; k++) {
            int s = flip1 ? n1 - 1 - k : k;
            p.add(e1.path.x(s), e1.path.y(s));
            wd[k] = e1.widthMm[s];
        }
        for (int k = 1; k < n2; k++) {
            int s = flip2 ? n2 - 1 - k : k;
            p.add(e2.path.x(s), e2.path.y(s));
            wd[n1 - 1 + k] = e2.widthMm[s];
        }
        Edge m = new Edge(u, v, p, wd);
        e1.removed = true;
        e2.removed = true;
        replace(u, e1, m);
        replace(v, e2, m);
        hub.edges.clear();
        hub.removed = true;
        edges.add(m);
        return m;
    }

    private static void replace(Node n, Edge old, Edge by) {
        n.edges.set(n.edges.indexOf(old), by);
    }

    private void renumber() {
        for (int i = 0; i < nodes.size(); i++) {
            nodes.get(i).index = i;
        }
        for (int i = 0; i < edges.size(); i++) {
            edges.get(i).index = i;
        }
    }

    /** Aufbau aus dem Pixelskelett, auf einem Raster mit Rand gegen Bereichsprüfungen. */
    private static final class Builder {
        private final Grid g;
        private final int w;
        private final int pw;
        private final float[] edt;
        /** Skelettnachbarn + 1 je Pixel, 0 = kein Skelett; gepolstert um 1 px. */
        private final byte[] deg;
        /** Knoten + 1 je Pixel, 0 = Kettenpixel oder leer. */
        private final int[] nodeOf;
        /** Die Skelettpixel (gepolsterte Indizes), aufsteigend. */
        private final int[] pixels;
        private final boolean[] visited;
        private final int[] off;
        private final SkelGraph graph;
        /** Pixel aller Knoten hintereinander; Knoten k belegt [start[k], start[k+1]). */
        private int[] nodePix = new int[64];
        private int[] start = new int[16];

        Builder(boolean[] skel, float[] edtPx, Grid g) {
            if (skel.length != g.size() || edtPx.length != g.size()) {
                throw new IllegalArgumentException("Skelett/Abstandsfeld passt nicht zu " + g);
            }
            this.g = g;
            this.w = g.w;
            this.pw = w + 2;
            this.edt = edtPx;
            int size = pw * (g.h + 2);
            deg = new byte[size];
            nodeOf = new int[size];
            visited = new boolean[size];
            off = new int[]{-pw, -pw + 1, 1, pw + 1, pw, pw - 1, -1, -pw - 1};
            graph = new SkelGraph(g);
            // Nur die Skelettpixel anfassen (in Rasterreihenfolge): Das Raster ist oft das
            // Begrenzungsrechteck eines dünnen Rings, fast leer.
            int count = 0;
            for (boolean b : skel) {
                count += b ? 1 : 0;
            }
            pixels = new int[count];
            for (int j = 0, k = 0; j < g.h; j++) {
                for (int i = 0; i < w; i++) {
                    if (skel[j * w + i]) {
                        int q = (j + 1) * pw + i + 1;
                        deg[q] = 1;
                        pixels[k++] = q;
                    }
                }
            }
            for (int q : pixels) {
                int n = 1;
                for (int d : off) {
                    n += deg[q + d] != 0 ? 1 : 0;
                }
                deg[q] = (byte) n;
            }
        }

        SkelGraph build() {
            makeNodes();
            int nodeCount = graph.nodes.size();
            for (int id = 0; id < nodeCount; id++) {
                traceFrom(id);
            }
            makeLoops();
            graph.renumber();
            return graph;
        }

        private int neighbours(int q) {
            return deg[q] - 1;
        }

        /** Knoten in Rasterreihenfolge: Verzweigungscluster per Flutfüllung, Enden, Einzelpixel. */
        private void makeNodes() {
            int n = 0;
            for (int q : pixels) {
                if (neighbours(q) == 2 || nodeOf[q] > 0) {
                    continue;
                }
                int id = graph.nodes.size();
                start = put(start, id, n);
                nodePix = put(nodePix, n++, q);
                nodeOf[q] = id + 1;
                boolean junction = neighbours(q) >= 3;
                double sx = 0;
                double sy = 0;
                float maxEdt = 0;
                for (int k = start[id]; k < n; k++) {
                    int c = nodePix[k];
                    int i = c % pw - 1;
                    int j = c / pw - 1;
                    sx += g.cx(i);
                    sy += g.cy(j);
                    maxEdt = Math.max(maxEdt, edt[j * w + i]);
                    if (!junction) {
                        continue;
                    }
                    for (int d : off) {
                        int nq = c + d;
                        if (neighbours(nq) >= 3 && nodeOf[nq] == 0) {
                            nodeOf[nq] = id + 1;
                            nodePix = put(nodePix, n++, nq);
                        }
                    }
                }
                int count = n - start[id];
                graph.nodes.add(new Node(sx / count, sy / count, width(maxEdt)));
            }
            start = put(start, graph.nodes.size(), n);
        }

        private double width(float edtPx) {
            return Math.max(0, 2 * edtPx - 1) / g.ppm;
        }

        /**
         * Alle Kanten ab den Pixeln von Knoten {@code id}: Ketten über unbesuchte
         * Kettenpixel, direkte Nachbarknoten (nur ein Ende kann ein Endpixel direkt
         * berühren) einmal vom kleineren Knoten aus.
         */
        private void traceFrom(int id) {
            Node node = graph.nodes.get(id);
            for (int k = start[id]; k < start[id + 1]; k++) {
                int q = nodePix[k];
                for (int d : off) {
                    int nq = q + d;
                    if (deg[nq] == 0) {
                        continue;
                    }
                    int other = nodeOf[nq] - 1;
                    if (other > id) {
                        Node b = graph.nodes.get(other);
                        Polyline p = new Polyline(2);
                        p.add(node.x, node.y);
                        p.add(b.x, b.y);
                        addEdge(node, b, p, new double[]{node.widthMm, b.widthMm});
                    } else if (other < 0 && !visited[nq]) {
                        walk(node, q, nq);
                    }
                }
            }
        }

        /**
         * Folgt der Kette ab {@code first} (Nachbar des Knotenpixels {@code from}) bis
         * zum nächsten Knotenpixel. Kettenpixel haben genau zwei Nachbarn, der Weg ist
         * also eindeutig.
         */
        private void walk(Node begin, int from, int first) {
            Polyline p = new Polyline();
            double[] wd = new double[16];
            p.add(begin.x, begin.y);
            wd[0] = begin.widthMm;
            int prev = from;
            int cur = first;
            while (nodeOf[cur] == 0) {
                visited[cur] = true;
                int i = cur % pw - 1;
                int j = cur / pw - 1;
                wd = put(wd, p.size(), width(edt[j * w + i]));
                p.add(g.cx(i), g.cy(j));
                int nxt = -1;
                for (int d : off) {
                    int nq = cur + d;
                    if (deg[nq] != 0 && nq != prev) {
                        nxt = nq;
                        break;
                    }
                }
                prev = cur;
                cur = nxt;
            }
            Node end = graph.nodes.get(nodeOf[cur] - 1);
            wd = put(wd, p.size(), end.widthMm);
            p.add(end.x, end.y);
            addEdge(begin, end, p, Arrays.copyOf(wd, p.size()));
        }

        /** Reine Schleifen: übrig gebliebene Kettenpixel bekommen einen Knoten auf ihrem ersten Pixel. */
        private void makeLoops() {
            for (int q : pixels) {
                if (nodeOf[q] > 0 || visited[q]) {
                    continue;
                }
                int i = q % pw - 1;
                int j = q / pw - 1;
                Node n = new Node(g.cx(i), g.cy(j), width(edt[j * w + i]));
                nodeOf[q] = graph.nodes.size() + 1;
                graph.nodes.add(n);
                for (int d : off) {
                    if (deg[q + d] != 0) {
                        walk(n, q, q + d);
                        break;
                    }
                }
            }
        }

        private void addEdge(Node a, Node b, Polyline p, double[] wd) {
            Edge e = new Edge(a, b, p, wd);
            graph.edges.add(e);
            a.edges.add(e);
            b.edges.add(e);
        }
    }

    private static int[] put(int[] a, int n, int value) {
        if (n >= a.length) {
            a = Arrays.copyOf(a, Math.max(n + 1, a.length * 2));
        }
        a[n] = value;
        return a;
    }

    private static double[] put(double[] a, int n, double value) {
        if (n >= a.length) {
            a = Arrays.copyOf(a, Math.max(n + 1, a.length * 2));
        }
        a[n] = value;
        return a;
    }
}
