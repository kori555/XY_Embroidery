package stick.plan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import stick.fill.FillContext;
import stick.fill.FillGenerator;
import stick.fill.Fills;
import stick.fill.Region;
import stick.geom.Polyline;
import stick.raster.Grid;
import stick.route.CostGrid;
import stick.route.Mst;
import stick.route.UnionFind;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.OutlineType;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Progress;

/**
 * Plant eine Farbebene: welche Inseln wie verbunden werden und in welcher Reihenfolge
 * was gestickt wird.
 *
 * <ol>
 *   <li>Kandidaten-Verbindungen aus dem geodätischen Voronoi ({@link IslandGraph}),
 *       daraus der minimale Spannbaum. Eine Kante, deren Weg länger als
 *       {@code maxBridgeMm} am Stück sichtbar liefe (über Stoff oder über fertige
 *       Stickerei einer anderen Farbe), ist eine Pausenkante: Sie wird nur genommen,
 *       wenn es sonst keine Verbindung gibt, und dort wird nicht genäht, sondern
 *       abgeschnitten.</li>
 *   <li>Gruppen = durch genähte Brücken verbundene Inseln. Die Gruppen werden als
 *       offener Weg geordnet (nächster Nachbar, dann 2-opt), vom Stand der Nadel bis
 *       zur nächsten Farbe; zwischen zwei Gruppen liegt eine Schneide-Pause.</li>
 *   <li>Je Gruppe ein durchgehender Faden: Tiefensuche über den Spannbaum ab der Insel
 *       am Einstieg. Jede Insel wird erst gestickt, wenn alle ihre Unterbäume fertig
 *       sind (Postorder): Bis dahin ist sie noch offen, und der Weg zu den Brücken
 *       läuft verdeckt unter ihrer späteren Füllung. Über eine Brücke geht es hin und
 *       auf denselben Einstichen zurück — nur der Ast zum Ausgang (nächste Gruppe
 *       oder Farbe) wird zuletzt genommen und nicht zurückgegangen. Diesen Ast
 *       („Rückgrat") macht die Planung so lang wie möglich, wenn Ein- oder Ausgang frei
 *       sind: Jede Brücke auf ihm wird nur einmal genäht.</li>
 *   <li>Je Insel: Unterlage (nur unter Reihen- und Konturfüllungen), Deckfüllung
 *       (endet am Abgang der letzten Brücke bzw. am Ausgang), Rand.</li>
 *   <li>Zuletzt wird der Faden an jeder Verbindung geschnitten, die länger als
 *       {@code maxBridgeMm} am Stück sichtbar bliebe (auch innerhalb einer Füllung).</li>
 * </ol>
 */
final class LayerPlanner {

    /** Gewichtszuschlag für Pausenkanten: im Spannbaum nur, wenn es keine genähte Verbindung gibt. */
    private static final double PAUSE_WEIGHT = 1e9;
    /** Je Block dieser Kantenlänge dient ein Randpixel einer Insel als Stichprobe für Gruppenabstände. */
    private static final double SAMPLE_MM = 1.0;
    private static final int MAX_2OPT_PASSES = 50;
    /**
     * Ab so vielen durch Pausen getrennten Gruppen wird ihre Reihenfolge nur grob geplant: Die
     * Abstandstabelle wüchse quadratisch (16 000 Gruppen: 2 GB und 40 s), etwa bei Tausenden
     * weit verstreuten Pünktchen.
     */
    static final int MAX_ORDERED_CLUSTERS = 3000;
    /** Punkte näher als dies gelten als gleich (mm). */
    private static final double SAME_MM = 1e-3;

    /** Ein Punkt einer Insel. */
    private record Target(double x, double y, int region) {
        double[] xy() {
            return new double[]{x, y};
        }
    }

    /** Eine Insel auf dem Stapel der Tiefensuche. */
    private static final class Frame {
        final int region;
        final IslandGraph.Edge parent;
        final boolean onSpine;
        final List<IslandGraph.Edge> returning;
        final IslandGraph.Edge last;
        /** Einstiche der Hinbrücke im Faden: [bridgeFrom, bridgeTo]. */
        final int bridgeFrom;
        final int bridgeTo;
        boolean sewn;

        Frame(int region, IslandGraph.Edge parent, boolean onSpine, List<IslandGraph.Edge> returning,
              IslandGraph.Edge last, int bridgeFrom, int bridgeTo) {
            this.region = region;
            this.parent = parent;
            this.onSpine = onSpine;
            this.returning = returning;
            this.last = last;
            this.bridgeFrom = bridgeFrom;
            this.bridgeTo = bridgeTo;
        }
    }

    private final int layer;
    private final String name;
    private final LayerStyle style;
    private final List<Region> regions;
    private final FillType[] types;
    private final FillContext ctx;
    private final IslandGraph graph;
    private final Grid full;
    private final PlanFills fills;
    private final Map<FillType, LayerStyle> styles = new EnumMap<>(FillType.class);

    private List<List<IslandGraph.Edge>> tree;
    private double[][] samples;
    private StitchPath thread;
    private Progress progress;
    private double doneArea;
    private double totalArea;
    private int doneRegions;
    private int pauses;
    /** Zahl der Gruppen, wenn ihre Reihenfolge nur grob geplant wurde, sonst 0. */
    private int coarseClusters;

    /**
     * @param regions Inseln der Ebene (Masken auf Ausschnitten von {@code full})
     * @param types   aufgelöste Stichart je Insel (kein AUTO)
     */
    LayerPlanner(int layer, String name, LayerStyle style, List<Region> regions, FillType[] types,
                 FillContext ctx, IslandGraph graph, Grid full, PlanFills fills) {
        this.layer = layer;
        this.name = name;
        this.style = style;
        this.regions = regions;
        this.types = types;
        this.ctx = ctx;
        this.graph = graph;
        this.full = full;
        this.fills = fills;
    }

    /**
     * Plant die Ebene und hängt ihre Fäden an {@code out} an.
     *
     * @param nextFeature je Pixel von {@code full} der Index des nächsten Pixels der
     *                    nächsten Farbe (Merkmalstransformation), {@code null} für die letzte
     */
    void plan(PlanBuilder out, int[] nextFeature, Progress progress) {
        this.progress = progress;
        ctx.cost.setCurrent(layer);
        if (regions.isEmpty()) {
            return;
        }
        for (Region r : regions) {
            totalArea += r.areaMm2;
        }
        List<int[]> clusters = spanningTree();
        progress.report(0.02, "Farbe " + name + ": Inseln verbunden");
        int[] order = orderClusters(clusters, out.position(), nextFeature);
        boolean sewn = false;
        for (int n = 0; n < order.length; n++) {
            int[] cluster = clusters.get(order[n]);
            double[] needle = out.position();
            Target entry = needle == null ? null : nearestPixel(cluster, needle[0], needle[1]);
            Target exit;
            if (n + 1 < order.length) {
                exit = closestSample(cluster, clusters.get(order[n + 1]));
            } else {
                exit = nextFeature == null ? null : nearestToFeature(cluster, nextFeature);
            }
            thread = new StitchPath(1024);
            sewCluster(cluster, entry, exit);
            for (StitchPath piece : cutVisibleLinks(thread)) {
                if (sewsSomething(piece)) {
                    if (sewn) {
                        out.requestTrim();
                        pauses++;
                    }
                    out.append(piece, layer);
                    sewn = true;
                }
            }
        }
    }

    /**
     * Schneidet den Faden an jeder Verbindungskette (aufeinanderfolgende TRAVEL- und
     * BRIDGE-Stiche), die länger als {@code maxBridgeMm} am Stück sichtbar bliebe. Statt
     * der Kette kommt dort eine Schneide-Pause: Das Stück davor endet am letzten
     * Nahtpunkt, das nächste beginnt am Ziel der Kette.
     *
     * <p>Das trifft auch Wege, die ein Generator plant — etwa zwischen weit
     * auseinanderliegenden Teilen einer schmalen Ringfläche quer über fertige Farben
     * oder über die eigenen, schon fertigen Reihen. Brücken prüft schon der Spannbaum;
     * diese Wege sieht erst der fertige Faden. Gemessen wird wie in {@link Visibility}:
     * Ein Stück ist verdeckt, wenn später im Faden noch Naht darüber läuft oder wenn es
     * in einer später gestickten deckenden Farbe liegt
     * ({@link CostGrid#coveredLater}); sonst sichtbar — auf dem Stoff, auf
     * früheren Farben und auf schon fertiger eigener Naht.</p>
     */
    private List<StitchPath> cutVisibleLinks(StitchPath t) {
        double limit = ctx.machine.maxBridgeMm;
        int n = t.size();
        if (!(limit > 0) || n < 2 || !hasLink(t)) {
            return List.of(t);
        }
        double[] longest = longestVisible(t);
        List<StitchPath> pieces = new ArrayList<>(1);
        int start = 0;
        for (int i = 1; i < n; i++) {
            if (!isLink(t.kind(i))) {
                continue;
            }
            int b = i;
            while (b + 1 < n && isLink(t.kind(b + 1))) {
                b++;
            }
            if (longest[i] > limit) {
                pieces.add(slice(t, start, i));
                start = b;
            }
            i = b;
        }
        pieces.add(start == 0 ? t : slice(t, start, n));
        return pieces;
    }

    /**
     * Je Kette (Index ihres ersten Verbindungsstichs) die längste zusammenhängend
     * sichtbare Strecke in mm, nach {@link Visibility} über diesen Faden allein; Stücke
     * in später gestickten deckenden Farben gelten zusätzlich als verdeckt.
     */
    private double[] longestVisible(StitchPath t) {
        StitchList list = new StitchList();
        for (int i = 0; i < t.size(); i++) {
            list.stitch(t.x(i), t.y(i), t.kind(i), layer);
        }
        // Wie die fertige Datei: Auf dem 0,1-mm-Raster rücken knapp nebeneinander
        // liegende Weg- und Nahtstiche zusammen oder auseinander.
        list.quantize();
        RunSink sink = new RunSink(ctx.cost, t.size());
        Visibility.classify(list, sink);
        return sink.longest;
    }

    /** Sammelt die Stücke aus {@link Visibility} zu zusammenhängend sichtbaren Strecken je Kette. */
    private static final class RunSink implements Visibility.PieceSink {
        private final CostGrid cost;
        private final double step;
        final double[] longest;
        private int chain = -1;
        private int last = -2;
        private double run;

        RunSink(CostGrid cost, int size) {
            this.cost = cost;
            this.step = cost.cellMm() / 2;
            this.longest = new double[size];
        }

        @Override
        public void piece(int entry, double ax, double ay, double bx, double by, int cls) {
            if (entry != last && entry != last + 1) {
                // Neue Kette: ihr erster Verbindungsstich.
                chain = entry;
                run = 0;
            }
            last = entry;
            if (cls == Visibility.HIDDEN) {
                run = 0;
                return;
            }
            double len = Math.hypot(bx - ax, by - ay);
            int k = Math.max(1, (int) Math.ceil(len / step));
            for (int q = 0; q < k; q++) {
                double f = (q + 0.5) / k;
                if (cost.coveredLater(cost.cellX(ax + f * (bx - ax)), cost.cellY(ay + f * (by - ay)))) {
                    run = 0;
                } else {
                    run += len / k;
                    longest[chain] = Math.max(longest[chain], run);
                }
            }
        }
    }

    private static boolean hasLink(StitchPath t) {
        for (int i = 1; i < t.size(); i++) {
            if (isLink(t.kind(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLink(byte kind) {
        return kind == Kind.TRAVEL || kind == Kind.BRIDGE;
    }

    private static StitchPath slice(StitchPath t, int from, int to) {
        StitchPath p = new StitchPath(to - from);
        for (int i = from; i < to; i++) {
            p.add(t.x(i), t.y(i), t.kind(i));
        }
        return p;
    }

    /** Enthält der Faden Motivstiche? Nur Verbindungen (alle Generatoren leer) lohnen keinen Faden. */
    private static boolean sewsSomething(StitchPath p) {
        for (int i = 0; i < p.size(); i++) {
            if (!Kind.isConnector(p.kind(i)) && p.kind(i) != Kind.TIE) {
                return true;
            }
        }
        return false;
    }

    /** Zahl der Gruppen, deren Reihenfolge nur grob geplant wurde ({@link #MAX_ORDERED_CLUSTERS}), sonst 0. */
    int coarseClusters() {
        return coarseClusters;
    }

    /** Schneide-Pausen dieser Ebene: zwischen Inselgruppen und statt zu weit sichtbarer Verbindungen. */
    int pauses() {
        return pauses;
    }

    // ------------------------------------------------------------ Spannbaum

    /** Minimaler Spannbaum; liefert die Gruppen (Inseln, die genähte Brücken verbinden). */
    private List<int[]> spanningTree() {
        int n = regions.size();
        List<IslandGraph.Edge> cand = graph.build(regions, full, ctx.cancel);
        double maxBridge = ctx.machine.maxBridgeMm;
        int m = cand.size();
        int[] u = new int[m];
        int[] v = new int[m];
        double[] w = new double[m];
        boolean[] pause = new boolean[m];
        for (int e = 0; e < m; e++) {
            IslandGraph.Edge ed = cand.get(e);
            u[e] = ed.a;
            v[e] = ed.b;
            pause[e] = maxBridge > 0 && ed.visibleMm > maxBridge;
            w[e] = ed.cost + (pause[e] ? PAUSE_WEIGHT : 0);
        }
        tree = new ArrayList<>(n);
        for (int r = 0; r < n; r++) {
            tree.add(new ArrayList<>(2));
        }
        UnionFind uf = new UnionFind(n);
        for (int e : Mst.kruskal(n, u, v, w)) {
            if (!pause[e]) {
                IslandGraph.Edge ed = cand.get(e);
                tree.get(ed.a).add(ed);
                tree.get(ed.b).add(ed);
                uf.union(ed.a, ed.b);
            }
        }
        int[] id = new int[n];
        Arrays.fill(id, -1);
        int[] size = new int[n];
        int k = 0;
        for (int r = 0; r < n; r++) {
            int root = uf.find(r);
            if (id[root] < 0) {
                id[root] = k++;
            }
            size[id[root]]++;
        }
        List<int[]> clusters = new ArrayList<>(k);
        int[] fill = new int[k];
        for (int c = 0; c < k; c++) {
            clusters.add(new int[size[c]]);
        }
        for (int r = 0; r < n; r++) {
            int c = id[uf.find(r)];
            clusters.get(c)[fill[c]++] = r;
        }
        return clusters;
    }

    // ------------------------------------------------------ Gruppenreihenfolge

    /**
     * Offener Weg über die Gruppen von der Nadel (virtueller Anfang) zur nächsten Farbe
     * (virtuelles Ende): nächster Nachbar, dann 2-opt mit festen Enden. Gemessen wird der
     * Luftabstand der Ränder — das ist der Weg, den der Nutzer nach jeder Pause kurbelt.
     */
    private int[] orderClusters(List<int[]> clusters, double[] needle, int[] nextFeature) {
        int k = clusters.size();
        if (k == 1) {
            return new int[]{0};
        }
        samples = new double[regions.size()][];
        if (k > MAX_ORDERED_CLUSTERS) {
            coarseClusters = k;
            return curveOrder(clusters, needle);
        }
        double[] toStart = new double[k];
        double[] toEnd = new double[k];
        double[][] d = new double[k][k];
        for (int c = 0; c < k; c++) {
            ctx.cancel.check();
            if (needle != null) {
                toStart[c] = minDist(clusters.get(c), needle[0], needle[1]);
            }
            if (nextFeature != null) {
                Target t = nearestToFeature(clusters.get(c), nextFeature);
                int f = nextFeature[full.row(t.y) * full.w + full.col(t.x)];
                toEnd[c] = Math.hypot(t.x - full.cx(f % full.w), t.y - full.cy(f / full.w));
            }
            for (int e = 0; e < c; e++) {
                Target t = closestSample(clusters.get(c), clusters.get(e));
                double dd = minDist(clusters.get(e), t.x, t.y);
                d[c][e] = dd;
                d[e][c] = dd;
            }
        }
        int[] seq = new int[k];
        boolean[] used = new boolean[k];
        for (int i = 0; i < k; i++) {
            int best = -1;
            double bd = Double.POSITIVE_INFINITY;
            for (int c = 0; c < k; c++) {
                double dc = i == 0 ? toStart[c] : d[seq[i - 1]][c];
                if (!used[c] && dc < bd) {
                    bd = dc;
                    best = c;
                }
            }
            seq[i] = best;
            used[best] = true;
        }
        for (int pass = 0; pass < MAX_2OPT_PASSES; pass++) {
            boolean improved = false;
            for (int i = 0; i < k - 1; i++) {
                for (int j = i + 1; j < k; j++) {
                    double before = link(seq, i - 1, i, d, toStart, toEnd) + link(seq, j, j + 1, d, toStart, toEnd);
                    double after = (i == 0 ? toStart[seq[j]] : d[seq[i - 1]][seq[j]])
                            + (j == k - 1 ? toEnd[seq[i]] : d[seq[i]][seq[j + 1]]);
                    if (after < before - 1e-9) {
                        for (int a = i, b = j; a < b; a++, b--) {
                            int t = seq[a];
                            seq[a] = seq[b];
                            seq[b] = t;
                        }
                        improved = true;
                    }
                }
            }
            if (!improved) {
                break;
            }
        }
        return seq;
    }

    /**
     * Grobe Reihenfolge für sehr viele Gruppen: entlang einer Hilbert-Kurve über die Mitten
     * ihrer Begrenzungsrechtecke (benachbarte Kurvenstücke liegen nebeneinander), so gedreht,
     * dass der Anfang der Nadel näher liegt. Aufwand k·log k statt k².
     */
    private int[] curveOrder(List<int[]> clusters, double[] needle) {
        int k = clusters.size();
        double[][] box = new double[k][];
        double x0 = Double.MAX_VALUE;
        double y0 = Double.MAX_VALUE;
        double x1 = -Double.MAX_VALUE;
        double y1 = -Double.MAX_VALUE;
        for (int c = 0; c < k; c++) {
            double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            for (int r : clusters.get(c)) {
                double[] q = regions.get(r).bounds;
                b[0] = Math.min(b[0], q[0]);
                b[1] = Math.min(b[1], q[1]);
                b[2] = Math.max(b[2], q[2]);
                b[3] = Math.max(b[3], q[3]);
            }
            box[c] = b;
            x0 = Math.min(x0, b[0]);
            y0 = Math.min(y0, b[1]);
            x1 = Math.max(x1, b[2]);
            y1 = Math.max(y1, b[3]);
        }
        int side = 1 << 16;
        double scale = (side - 1) / Math.max(1e-9, Math.max(x1 - x0, y1 - y0));
        long[] key = new long[k];
        for (int c = 0; c < k; c++) {
            int hx = (int) Math.round(((box[c][0] + box[c][2]) / 2 - x0) * scale);
            int hy = (int) Math.round(((box[c][1] + box[c][3]) / 2 - y0) * scale);
            // Kurvenlage in den oberen Bits, Gruppennummer unten: eindeutig und deterministisch.
            key[c] = (hilbert(side, hx, hy) << 20) | c;
        }
        Arrays.sort(key);
        int[] seq = new int[k];
        for (int i = 0; i < k; i++) {
            seq[i] = (int) (key[i] & ((1 << 20) - 1));
        }
        if (needle != null && boxDist(box[seq[k - 1]], needle) < boxDist(box[seq[0]], needle)) {
            for (int a = 0, b = k - 1; a < b; a++, b--) {
                int t = seq[a];
                seq[a] = seq[b];
                seq[b] = t;
            }
        }
        return seq;
    }

    /** Lage von (x, y) auf der Hilbert-Kurve über ein {@code n × n}-Raster (n Zweierpotenz). */
    static long hilbert(int n, int x, int y) {
        long d = 0;
        for (int s = n / 2; s > 0; s /= 2) {
            int rx = (x & s) > 0 ? 1 : 0;
            int ry = (y & s) > 0 ? 1 : 0;
            d += (long) s * s * ((3 * rx) ^ ry);
            if (ry == 0) {
                if (rx == 1) {
                    x = n - 1 - x;
                    y = n - 1 - y;
                }
                int t = x;
                x = y;
                y = t;
            }
        }
        return d;
    }

    /** Abstand des Punkts p vom Rechteck b = {x0, y0, x1, y1}. */
    private static double boxDist(double[] b, double[] p) {
        return Math.hypot(Math.max(0, Math.max(b[0] - p[0], p[0] - b[2])),
                Math.max(0, Math.max(b[1] - p[1], p[1] - b[3])));
    }

    /** Abstand zwischen den Positionen i und j (= i + 1) der Folge; −1 und k sind Anfang und Ende. */
    private static double link(int[] seq, int i, int j, double[][] d, double[] toStart, double[] toEnd) {
        if (i < 0) {
            return toStart[seq[j]];
        }
        if (j >= seq.length) {
            return toEnd[seq[i]];
        }
        return d[seq[i]][seq[j]];
    }

    // ---------------------------------------------------------------- Gruppe

    /** Ein durchgehender Faden über alle Inseln der Gruppe. */
    private void sewCluster(int[] cluster, Target entry, Target exit) {
        int root;
        int end;
        if (entry == null && exit == null) {
            end = farthest(cluster[0]);
            root = farthest(end);
        } else if (entry == null) {
            end = exit.region;
            root = farthest(end);
        } else {
            root = entry.region;
            end = exit == null ? farthest(root) : exit.region;
        }
        IslandGraph.Edge[] parent = new IslandGraph.Edge[regions.size()];
        rootTree(root, parent);
        // Rückgrat: je Insel darauf die Kante zur nächsten Richtung Ausgang.
        IslandGraph.Edge[] last = new IslandGraph.Edge[regions.size()];
        for (int r = end; r != root; ) {
            IslandGraph.Edge e = parent[r];
            r = e.other(r);
            last[r] = e;
        }
        if (entry != null) {
            thread.add(entry.x, entry.y, Kind.TRAVEL);
        }
        double[] exitXy = exit == null ? null : exit.xy();
        ArrayDeque<Frame> stack = new ArrayDeque<>();
        stack.push(frame(root, null, true, last, -1, -1));
        while (!stack.isEmpty()) {
            Frame f = stack.peek();
            if (!f.returning.isEmpty()) {
                IslandGraph.Edge e = nearestDeparture(f);
                int from = crossBridge(e, f.region);
                int child = e.other(f.region);
                stack.push(frame(child, e, false, last, from, thread.size() - 1));
                continue;
            }
            if (!f.sewn) {
                f.sewn = true;
                double[] target;
                if (f.last != null) {
                    target = departure(f.last, f.region);
                } else if (f.onSpine) {
                    target = exitXy;
                } else {
                    target = departure(f.parent, f.region);
                }
                sewRegion(f.region, target);
                if (f.last != null) {
                    int from = crossBridge(f.last, f.region);
                    stack.push(frame(f.last.other(f.region), f.last, true, last, from, thread.size() - 1));
                    continue;
                }
            }
            stack.pop();
            if (!f.onSpine && f.parent != null) {
                // Zurück über dieselben Einstiche wie auf dem Hinweg.
                moveTo(thread.x(f.bridgeTo), thread.y(f.bridgeTo));
                for (int i = f.bridgeTo - 1; i >= f.bridgeFrom; i--) {
                    thread.add(thread.x(i), thread.y(i), Kind.BRIDGE);
                }
            }
        }
    }

    private Frame frame(int region, IslandGraph.Edge parentEdge, boolean onSpine, IslandGraph.Edge[] last,
                        int bridgeFrom, int bridgeTo) {
        List<IslandGraph.Edge> returning = new ArrayList<>();
        for (IslandGraph.Edge e : tree.get(region)) {
            if (e != parentEdge && e != last[region]) {
                returning.add(e);
            }
        }
        return new Frame(region, parentEdge, onSpine, returning, onSpine ? last[region] : null,
                bridgeFrom, bridgeTo);
    }

    /** Nächster Abgang von der aktuellen Nadellage aus (entfernt ihn aus der Liste). */
    private IslandGraph.Edge nearestDeparture(Frame f) {
        int best = 0;
        if (!thread.isEmpty()) {
            double bd = Double.POSITIVE_INFINITY;
            for (int i = 0; i < f.returning.size(); i++) {
                double[] p = departure(f.returning.get(i), f.region);
                double dd = Math.hypot(p[0] - thread.lastX(), p[1] - thread.lastY());
                if (dd < bd) {
                    bd = dd;
                    best = i;
                }
            }
        }
        return f.returning.remove(best);
    }

    /**
     * Fährt verdeckt zum Abgang der Brücke in {@code region} und näht die Brücke.
     *
     * @return Index des Abgangspunkts im Faden
     */
    private int crossBridge(IslandGraph.Edge e, int region) {
        Polyline b = e.path;
        if (region != e.a) {
            b = b.copy();
            b.reverse();
        }
        moveTo(b.x(0), b.y(0));
        int from = thread.size() - 1;
        ctx.travel.stitch(b, Kind.BRIDGE, thread, true);
        // Als genäht gilt nur, was sichtbar bleibt; unter späterer Füllung soll die
        // Wegplanung weiter billig laufen dürfen.
        for (int i = from; i + 1 < thread.size(); i++) {
            Polyline seg = Polyline.of(thread.x(i), thread.y(i), thread.x(i + 1), thread.y(i + 1));
            if (ctx.cost.classify(seg)[0] < 0.5 * seg.length()) {
                ctx.sewn(thread, i, i + 2);
            }
        }
        return from;
    }

    /** Landepunkt der Kante auf der Seite von {@code region}. */
    private static double[] departure(IslandGraph.Edge e, int region) {
        Polyline p = e.path;
        return region == e.a ? new double[]{p.x(0), p.y(0)} : new double[]{p.lastX(), p.lastY()};
    }

    // ------------------------------------------------------------------ Insel

    /** Unterlage, Deckfüllung (endet bei {@code target}), Rand. */
    private void sewRegion(int r, double[] target) {
        ctx.cancel.check();
        Region region = regions.get(r);
        FillType type = types[r];
        LayerStyle st = styleFor(type);
        if (st.underlay != UnderlayType.NONE && Fills.takesUnderlay(type)) {
            add(fills.underlay().generate(region, st, ctx, position(), null));
        }
        add(fills.fill(type).generate(region, st, ctx, position(), target));
        if (st.outline != OutlineType.NONE && type != FillType.CENTERLINE && type != FillType.OUTLINE) {
            FillGenerator outline = fills.outline(st.outline);
            if (outline != null) {
                add(outline.generate(region, st, ctx, position(), target));
            }
        }
        doneArea += region.areaMm2;
        doneRegions++;
        progress.report(0.02 + 0.98 * doneArea / totalArea, "Farbe " + name + ": Insel "
                + doneRegions + " von " + regions.size());
    }

    /** Stil mit der aufgelösten Stichart — die Generatoren lesen {@code style.fill}. */
    private LayerStyle styleFor(FillType type) {
        if (type == style.fill) {
            return style;
        }
        return styles.computeIfAbsent(type, t -> {
            LayerStyle s = style.copy();
            s.fill = t;
            return s;
        });
    }

    private void add(StitchPath p) {
        if (p == null || p.isEmpty()) {
            return;
        }
        if (!thread.isEmpty()) {
            moveTo(p.x(0), p.y(0));
        }
        thread.append(p);
    }

    /** Verbindung zum Punkt über die Wegplanung (Art TRAVEL); ein leerer Faden beginnt dort. */
    private void moveTo(double x, double y) {
        if (thread.isEmpty()) {
            thread.add(x, y, Kind.TRAVEL);
        } else if (Math.hypot(x - thread.lastX(), y - thread.lastY()) > SAME_MM) {
            ctx.travel.travelTo(thread, x, y, Kind.TRAVEL);
        }
    }

    private double[] position() {
        return thread.isEmpty() ? null : new double[]{thread.lastX(), thread.lastY()};
    }

    // ------------------------------------------------------------------ Baum

    /** Elternkante jeder Insel der Gruppe, von {@code root} aus. */
    private void rootTree(int root, IslandGraph.Edge[] parent) {
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            int r = stack.pop();
            for (IslandGraph.Edge e : tree.get(r)) {
                if (e != parent[r]) {
                    int c = e.other(r);
                    parent[c] = e;
                    stack.push(c);
                }
            }
        }
    }

    /** Die Insel mit dem längsten Brückenweg im Baum ab {@code start} (Gleichstand: kleinster Index). */
    private int farthest(int start) {
        double[] dist = new double[regions.size()];
        Arrays.fill(dist, -1);
        dist[start] = 0;
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        stack.push(start);
        int best = start;
        while (!stack.isEmpty()) {
            int r = stack.pop();
            if (dist[r] > dist[best] || (dist[r] == dist[best] && r < best)) {
                best = r;
            }
            for (IslandGraph.Edge e : tree.get(r)) {
                int c = e.other(r);
                if (dist[c] < 0) {
                    dist[c] = dist[r] + e.path.length();
                    stack.push(c);
                }
            }
        }
        return best;
    }

    // ------------------------------------------------------ Punkte der Inseln

    /** Das Pixel der Gruppe, das (x, y) am nächsten liegt. */
    private Target nearestPixel(int[] cluster, double x, double y) {
        double best = Double.POSITIVE_INFINITY;
        Target t = null;
        for (int r : cluster) {
            Region reg = regions.get(r);
            Grid g = reg.grid;
            for (int j = 0; j < g.h; j++) {
                double dy = g.cy(j) - y;
                if (dy * dy >= best) {
                    continue;
                }
                for (int i = 0; i < g.w; i++) {
                    if (reg.mask[j * g.w + i]) {
                        double dx = g.cx(i) - x;
                        double d = dx * dx + dy * dy;
                        if (d < best) {
                            best = d;
                            t = new Target(g.cx(i), g.cy(j), r);
                        }
                    }
                }
            }
        }
        return t;
    }

    /** Das Pixel der Gruppe, das der nächsten Farbe am nächsten liegt (über deren Merkmalstransformation). */
    private Target nearestToFeature(int[] cluster, int[] feature) {
        long best = Long.MAX_VALUE;
        Target t = null;
        for (int r : cluster) {
            Region reg = regions.get(r);
            Grid g = reg.grid;
            int i0 = (int) Math.round((g.x0 - full.x0) * full.ppm);
            int j0 = (int) Math.round((g.y0 - full.y0) * full.ppm);
            for (int j = 0; j < g.h; j++) {
                for (int i = 0; i < g.w; i++) {
                    if (!reg.mask[j * g.w + i]) {
                        continue;
                    }
                    int f = feature[(j0 + j) * full.w + i0 + i];
                    if (f < 0) {
                        continue;
                    }
                    long dx = i0 + i - f % full.w;
                    long dy = j0 + j - f / full.w;
                    long d = dx * dx + dy * dy;
                    if (d < best) {
                        best = d;
                        t = new Target(g.cx(i), g.cy(j), r);
                    }
                }
            }
        }
        return t != null ? t : nearestPixel(cluster, full.cx(0), full.cy(0));
    }

    /** Die Stichprobe von {@code a}, die einer Stichprobe von {@code b} am nächsten liegt. */
    private Target closestSample(int[] a, int[] b) {
        double best = Double.POSITIVE_INFINITY;
        Target t = null;
        for (int ra : a) {
            double[] sa = samples(ra);
            for (int rb : b) {
                double[] sb = samples(rb);
                if (boxGap(ra, rb) >= best) {
                    continue;
                }
                for (int i = 0; i < sa.length; i += 2) {
                    for (int j = 0; j < sb.length; j += 2) {
                        double dx = sa[i] - sb[j];
                        double dy = sa[i + 1] - sb[j + 1];
                        double d = dx * dx + dy * dy;
                        if (d < best) {
                            best = d;
                            t = new Target(sa[i], sa[i + 1], ra);
                        }
                    }
                }
            }
        }
        return t;
    }

    /** Kleinster Abstand von (x, y) zu den Stichproben der Gruppe. */
    private double minDist(int[] cluster, double x, double y) {
        double best = Double.POSITIVE_INFINITY;
        for (int r : cluster) {
            double[] s = samples(r);
            for (int i = 0; i < s.length; i += 2) {
                best = Math.min(best, Math.hypot(s[i] - x, s[i + 1] - y));
            }
        }
        return best;
    }

    /** Quadrat des Abstands der Begrenzungsrechtecke zweier Inseln (untere Schranke). */
    private double boxGap(int a, int b) {
        double[] p = regions.get(a).bounds;
        double[] q = regions.get(b).bounds;
        double dx = Math.max(0, Math.max(p[0] - q[2], q[0] - p[2]));
        double dy = Math.max(0, Math.max(p[1] - q[3], q[1] - p[3]));
        return dx * dx + dy * dy;
    }

    /**
     * Randpixel der Insel, je {@link #SAMPLE_MM}-Block eines, als {x0, y0, x1, y1, …}.
     * Genügt für Gruppenabstände auf etwa 1 mm genau.
     */
    private double[] samples(int r) {
        if (samples[r] != null) {
            return samples[r];
        }
        Region reg = regions.get(r);
        Grid g = reg.grid;
        int block = Math.max(1, (int) Math.round(SAMPLE_MM * g.ppm));
        int bw = g.w / block + 1;
        boolean[] taken = new boolean[bw * (g.h / block + 1)];
        double[] out = new double[64];
        int n = 0;
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                int p = j * g.w + i;
                if (!reg.mask[p] || !border(reg, i, j)) {
                    continue;
                }
                int b = (j / block) * bw + i / block;
                if (taken[b]) {
                    continue;
                }
                taken[b] = true;
                if (n + 2 > out.length) {
                    out = Arrays.copyOf(out, out.length * 2);
                }
                out[n++] = g.cx(i);
                out[n++] = g.cy(j);
            }
        }
        samples[r] = Arrays.copyOf(out, n);
        return samples[r];
    }

    private static boolean border(Region reg, int i, int j) {
        Grid g = reg.grid;
        return i == 0 || j == 0 || i == g.w - 1 || j == g.h - 1 || !reg.mask[j * g.w + i - 1]
                || !reg.mask[j * g.w + i + 1] || !reg.mask[(j - 1) * g.w + i] || !reg.mask[(j + 1) * g.w + i];
    }
}
