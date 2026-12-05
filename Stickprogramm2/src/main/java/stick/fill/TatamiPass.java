package stick.fill;

import java.util.List;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.route.UnionFind;
import stick.stitch.Kind;
import stick.stitch.RowStitcher;
import stick.stitch.Running;
import stick.stitch.StitchPath;

/**
 * Eine Lage Reihen (Deckfüllung, eine Kreuz-Lage oder die Flächenunterlage) als ein
 * durchgehender Faden: Reihen schneiden ({@link Rows}), Stickgraph und Euler-Weg
 * ({@link TatamiGraph}), dann Nadelpunkte ausgeben.
 *
 * <p>Ausgabe: Reihen über {@link RowStitcher} (globales Stichgitter mit Versatz),
 * danach sofort als genäht gemeldet — so plant die nächste Verbindung schon um sie
 * herum. Zwischen zwei Reihen wird direkt gewendet (Art der Lage), wenn die Sehne in
 * der Fläche bleibt und kurz ist (bis {@link #turnMax}; zwischen Nachbarreihen bis
 * {@link #ADJACENT_TURN_MM}); sonst plant {@code ctx.travel} eine Verbindung (TRAVEL).</p>
 *
 * <p>Weg: Ink/Stitchs Kreis vom Endknoten aus, oder — wenn Anfang und Ende auf demselben
 * Umriss liegen — ein offener Weg vom Anfang zum Ende ({@link TatamiGraph#openPath}).
 * Der offene Weg spart meist den halben Verbindungsfaden, lässt aber manchmal eine
 * Verbindung über fertige Reihen laufen. Darum werden beide durchgespielt (auf einer
 * Kopie des Genäht-Zustands) und der mit den geringeren Kosten genommen: Faden obenauf
 * oder auf Stoff zählt {@link #VISIBLE_WEIGHT}-fach, verdeckter einfach.</p>
 */
final class TatamiPass {

    /** Reihenwenden bis zu dieser Länge werden direkt gestickt (SPEC B1.4). */
    static final double TURN_MM = 2.0;
    /**
     * Wenden zwischen den Enden benachbarter Reihen dürfen länger sein: Bei flach
     * angeschnittenem Rand liegen sie zwischen beiden Reihen und werden von der
     * nächsten gedeckt — als Verbindung geplant lägen sie auf der gerade fertigen Reihe.
     */
    static final double ADJACENT_TURN_MM = 5.0;
    /** Stichlänge einer Wende, die dem Rand folgt. */
    static final double EDGE_TURN_STITCH_MM = 2.0;
    /** Toleranz einer Wende, die dem Rand folgt. */
    private static final double EDGE_TURN_TOL_MM = 0.1;
    /** Größte Abweichung eines Stichs von einer gekrümmten Reihe. */
    static final double CURVE_TOL_MM = 0.1;
    /** 1 mm sichtbarer Verbindungsfaden wiegt so viel wie diese Länge verdeckter. */
    static final double VISIBLE_WEIGHT = 50;
    /** Eine Wendesehne darf so weit über den Zugausgleich hinaus außerhalb liegen. */
    private static final double TURN_SLACK_MM = 0.1;
    private static final double CHORD_STEP_MM = 0.1;

    private final Region region;
    private final FillContext ctx;
    private final double level;
    private final double pullComp;
    private final double stitchMm;
    private final int staggers;
    private final byte kind;
    private final boolean mark;
    private final double turnMax;

    private Rows rows;
    private TatamiGraph graph;
    /** Knoten, an dem die zuletzt gestickte Reihe endete (−1: Nadel steht woanders). */
    private int lastNode = -1;
    /** Messwerte des laufenden Durchgangs. */
    private TatamiStats stats = new TatamiStats();
    /** Ab diesem Punkt ist der Faden noch nicht als genäht gemeldet. */
    private int markFrom;

    /**
     * @param level    Randniveau: 0 für die Deckfüllung, der Einzug für die Unterlage
     * @param pullComp Verlängerung je Reihenende
     * @param kind     Art der Reihen und Wenden
     * @param mark     Reihen als genäht melden (nicht bei der Unterlage)
     * @param turnMax  längste direkte Wende zwischen beliebigen Enden
     */
    TatamiPass(Region region, FillContext ctx, double level, double pullComp, double stitchMm, int staggers,
               byte kind, boolean mark, double turnMax) {
        this.region = region;
        this.ctx = ctx;
        this.level = level;
        this.pullComp = pullComp;
        this.stitchMm = stitchMm;
        this.staggers = staggers;
        this.kind = kind;
        this.mark = mark;
        this.turnMax = turnMax;
    }

    /** Messwerte seit der letzten Abfrage (und zurücksetzen). */
    TatamiStats takeStats() {
        TatamiStats s = stats;
        stats = new TatamiStats();
        return s;
    }

    /**
     * Stickt alle Reihen des Felds und hängt sie an {@code out} an. Ist {@code out}
     * leer, beginnt der Faden bei {@code start} (liegt es außerhalb: am nächsten
     * Umrisspunkt); sonst an seinem letzten Punkt. Er endet am Reihenende nächst
     * {@code end} (ohne end: nächst dem Anfang) — nicht genau dort, denn eine
     * Verbindung dorthin läge zuletzt auf lauter fertigen Reihen.
     *
     * @param loops Umrisse auf dem Randniveau
     * @return {@code false}, wenn keine Reihe die Fläche trifft ({@code out} bleibt dann unverändert)
     */
    boolean sew(RowField field, List<Polyline> loops, double[] start, double[] end, StitchPath out) {
        rows = Rows.build(field, region.sdf, level, pullComp, ctx.cancel);
        if (rows.count == 0) {
            return false;
        }
        TatamiGraph circuit = TatamiGraph.build(rows, loops);
        UnionFind uf = circuit.components();
        double[] p0 = out.isEmpty() ? firstPoint(circuit, start) : new double[]{out.lastX(), out.lastY()};
        double[] target = end != null ? end : p0 != null ? p0 : new double[]{region.bounds[0], region.bounds[1]};
        int endNode = circuit.nearestNode(target[0], target[1]);
        int startNode = end != null && p0 != null ? circuit.nearestNode(p0[0], p0[1]) : endNode;
        if (out.isEmpty()) {
            out.add(p0 != null ? p0[0] : circuit.x[endNode], p0 != null ? p0[1] : circuit.y[endNode], kind);
        }
        TatamiGraph open = null;
        if (startNode != endNode && uf.find(startNode) == uf.find(endNode)) {
            open = TatamiGraph.build(rows, loops);
            if (!open.openPath(startNode, endNode)) {
                open = null;
            }
        }
        if (open == null) {
            emit(circuit, uf, endNode, endNode, out);
            return true;
        }
        TatamiStats outer = takeStats();
        long[] before = ctx.cost.saveSewn();
        StitchPath a = trial(circuit, uf, endNode, endNode, out);
        TatamiStats sa = takeStats();
        long[] afterA = ctx.cost.saveSewn();
        ctx.cost.restoreSewn(before);
        StitchPath b = trial(open, uf, startNode, endNode, out);
        TatamiStats sb = takeStats();
        boolean takeOpen = score(sb) < score(sa);
        if (!takeOpen) {
            ctx.cost.restoreSewn(afterA);
        }
        StitchPath best = takeOpen ? b : a;
        for (int i = 1; i < best.size(); i++) {
            out.add(best.x(i), best.y(i), best.kind(i));
        }
        outer.add(takeOpen ? sb : sa);
        stats = outer;
        return true;
    }

    private static double score(TatamiStats s) {
        return s.travelMm + VISIBLE_WEIGHT * (s.bodyOnTopMm + s.bodyBareMm);
    }

    /** Spielt einen Weg ab dem Pfadende durch; der Genäht-Zustand ändert sich dabei wirklich. */
    private StitchPath trial(TatamiGraph g, UnionFind uf, int startNode, int endNode, StitchPath out) {
        StitchPath t = new StitchPath(4 * rows.count + 16);
        t.add(out.lastX(), out.lastY(), out.kind(out.size() - 1));
        emit(g, uf, startNode, endNode, t);
        return t;
    }

    private void emit(TatamiGraph g, UnionFind uf, int startNode, int endNode, StitchPath out) {
        graph = g;
        markFrom = out.size() - 1;
        lastNode = -1;
        sewComponents(g, uf, startNode, endNode, out);
    }

    /**
     * Erst alle anderen Komponenten (jeweils die nächste, als Kreis), zuletzt die mit dem
     * Endknoten: als Weg vom Startknoten zum Endknoten (ein Kreis, wenn beide gleich sind).
     */
    private void sewComponents(TatamiGraph g, UnionFind uf, int startNode, int endNode, StitchPath out) {
        int endRoot = uf.find(endNode);
        int[] deg = g.degrees();
        boolean[] done = new boolean[g.nodes];
        while (true) {
            ctx.cancel.check();
            int best = -1;
            double bd = Double.MAX_VALUE;
            for (int v = 0; v < g.nodes; v++) {
                int root = uf.find(v);
                if (deg[v] == 0 || done[root] || root == endRoot) {
                    continue;
                }
                double d = Geo.dist(out.lastX(), out.lastY(), g.x[v], g.y[v]);
                if (d < bd) {
                    bd = d;
                    best = v;
                }
            }
            if (best < 0) {
                break;
            }
            done[uf.find(best)] = true;
            walk(g, best, best, out);
        }
        walk(g, startNode, endNode, out);
    }

    /**
     * Euler-Weg der Komponente von {@code last}: hinfahren zu {@code first}, dann Reihen
     * und Wege bis {@code last}. Aufeinanderfolgende Randkanten werden zu einer
     * einzigen Verbindung zusammengefasst (Ink/Stitchs {@code collapse_sequential_outline_edges}):
     * Die Nadel fährt erst los, wenn die nächste Reihe ansteht.
     */
    private void walk(TatamiGraph g, int first, int last, StitchPath out) {
        int[] c = g.circuit(last);
        connect(g.x[first], g.y[first], first, out);
        int at = first;
        for (int t = 0; t < c.length; t += 3) {
            int e = c[t];
            if (g.type[e] != TatamiGraph.SEGMENT) {
                continue;
            }
            int from = c[t + 1];
            if (from != at) {
                connect(g.x[from], g.y[from], from, out);
            }
            row(e, from == 2 * e, out);
            at = c[t + 2];
            if ((t & 63) == 0) {
                ctx.cancel.check();
            }
        }
        if (c.length > 0 && c[c.length - 1] != at) {
            connect(g.x[c[c.length - 1]], g.y[c[c.length - 1]], c[c.length - 1], out);
        }
    }

    private void row(int i, boolean forward, StitchPath out) {
        int before = out.size();
        double maxStep = ctx.maxStepMm();
        double minStitch = ctx.minStitchMm();
        if (rows.curved(i)) {
            curve(i, forward, out);
        } else if (forward) {
            RowStitcher.stitchRow(rows.ax[i], rows.ay[i], rows.bx[i], rows.by[i], rows.k[i], stitchMm, staggers,
                    minStitch, maxStep, kind, out, true);
        } else {
            RowStitcher.stitchRow(rows.bx[i], rows.by[i], rows.ax[i], rows.ay[i], rows.k[i], stitchMm, staggers,
                    minStitch, maxStep, kind, out, true);
        }
        keepFirstStep(out, before, forward ? rows.ax[i] : rows.bx[i], forward ? rows.ay[i] : rows.by[i]);
        stats.rows++;
        stats.rowMm += length(out, before - 1, out.size());
        lastNode = forward ? 2 * i + 1 : 2 * i;
        if (mark) {
            ctx.sewn(out, markFrom, out.size());
            markFrom = out.size() - 1;
        }
    }

    /**
     * Die Reihe wird ohne ihren Anfangspunkt ausgegeben, weil die Nadel dort steht —
     * oder, nach einer übersprungenen Mini-Wende ({@link #connect}), bis zu minStitch
     * daneben. Dann kann der erste Stich um diese Strecke länger sein als das Stichgitter
     * erlaubt; überschreitet er die Maschinengrenze, wird der Anfangspunkt doch
     * eingestochen.
     */
    private void keepFirstStep(StitchPath out, int before, double sx, double sy) {
        if (before >= out.size() || Geo.cheb(out.x(before - 1), out.y(before - 1), out.x(before), out.y(before))
                <= ctx.maxStepMm()) {
            return;
        }
        int n = out.size() - before;
        double[] xs = new double[n];
        double[] ys = new double[n];
        byte[] ks = new byte[n];
        for (int j = n - 1; j >= 0; j--) {
            xs[j] = out.lastX();
            ys[j] = out.lastY();
            ks[j] = out.kind(out.size() - 1);
            out.removeLast();
        }
        out.add(sx, sy, kind);
        for (int j = 0; j < n; j++) {
            out.add(xs[j], ys[j], ks[j]);
        }
    }

    /**
     * Gekrümmte Reihe über {@link RowStitcher#stitchCurve}, an Knicken (Zickzack) in
     * Stücke geteilt: So sitzt auf jedem Knick ein Einstich. Ungeteilt würde das Stück
     * über den Knick in gleich lange Bögen zerlegt, bis die Sehnen passen — mit Stichen
     * unter der Mindestlänge. Das Stichgitter läuft über die Stücke hinweg weiter.
     */
    private void curve(int i, boolean forward, StitchPath out) {
        Polyline p = rows.curve[i];
        int n = p.size();
        int[] cut = new int[n];
        int m = 0;
        cut[m++] = 0;
        for (int j = 1; j < n - 1; j++) {
            double ax = p.x(j) - p.x(j - 1);
            double ay = p.y(j) - p.y(j - 1);
            double bx = p.x(j + 1) - p.x(j);
            double by = p.y(j + 1) - p.y(j);
            double cos = (ax * bx + ay * by) / Math.max(1e-12, Math.hypot(ax, ay) * Math.hypot(bx, by));
            if (cos < Rows.KNICK_COS) {
                cut[m++] = j;
            }
        }
        cut[m++] = n - 1;
        double[] cum = Geo.arcLengths(p);
        for (int q = 0; q < m - 1; q++) {
            int part = forward ? q : m - 2 - q;
            int from = cut[part];
            int to = cut[part + 1];
            Polyline piece = new Polyline(to - from + 1);
            for (int j = from; j <= to; j++) {
                piece.add(p.x(j), p.y(j));
            }
            RowStitcher.stitchCurve(piece, rows.k[i], rows.arcOffset[i] + cum[from], !forward, stitchMm, staggers,
                    ctx.minStitchMm(), ctx.maxStepMm(), CURVE_TOL_MM, kind, out, true);
        }
    }

    /**
     * Vom letzten Punkt zum Knoten {@code node} (−1: beliebiger Punkt) bei (bx, by):
     * direkte Wende, wenn kurz und innen, sonst Verbindung.
     */
    void connect(double bx, double by, int node, StitchPath out) {
        double ax = out.lastX();
        double ay = out.lastY();
        double d = Geo.dist(ax, ay, bx, by);
        if (d < ctx.minStitchMm()) {
            // Die Nadel steht praktisch schon dort; ein Stich wäre zu kurz.
            return;
        }
        boolean adjacent = rowGap(node) == 1;
        double limit = adjacent ? Math.max(turnMax, ADJACENT_TURN_MM) : turnMax;
        if (d <= limit && chordInside(ax, ay, bx, by)) {
            int n = Math.max(1, (int) Math.ceil(Geo.cheb(ax, ay, bx, by) / ctx.maxStepMm() - 1e-9));
            for (int j = 1; j <= n; j++) {
                out.add(ax + (bx - ax) * j / n, ay + (by - ay) * j / n, kind);
            }
            turned(d);
            return;
        }
        Polyline edge = rowGap(node) <= 1 ? edgeTurn(node, bx, by) : null;
        if (edge != null) {
            int from = out.size() - 1;
            Running.stitch(edge, EDGE_TURN_STITCH_MM, EDGE_TURN_TOL_MM, ctx.maxStepMm(), kind, out, true);
            mergeShort(out, from);
            turned(edge.length());
            return;
        }
        Polyline r = ctx.travel.route(ax, ay, bx, by);
        int i0 = out.size() - 1;
        ctx.travel.stitch(r, Kind.TRAVEL, out, true);
        mergeShort(out, i0);
        Polyline thread = new Polyline(out.size() - i0);
        for (int i = i0; i < out.size(); i++) {
            thread.add(out.x(i), out.y(i));
        }
        stats.travel(ctx.cost.classify(thread), body(thread));
        markFrom = out.size() - 1;
        lastNode = -1;
    }

    /**
     * Einordnung ohne die Enden: Jede Verbindung beginnt im Einstich der gerade
     * fertigen Reihe (dort liegt zwangsläufig schon Faden) und endet oft am verlängerten
     * Reihenende knapp außerhalb der Maske. {@link TatamiStats#STUB_MM} je Ende zählen
     * darum getrennt.
     */
    private double[] body(Polyline thread) {
        double len = thread.length();
        if (len <= 2 * TatamiStats.STUB_MM) {
            return new double[4];
        }
        double[] cum = Geo.arcLengths(thread);
        return ctx.cost.classify(Geo.slice(thread, cum, TatamiStats.STUB_MM, len - TatamiStats.STUB_MM));
    }

    /**
     * Laufstiche ab Punkt {@code from} (dieser bleibt, ebenso der letzte): Stiche unter
     * der Mindestlänge entstehen dort an kurzen Eckstücken; der Zwischenpunkt entfällt,
     * wenn die Bewegung ohne ihn die Maschinengrenze hält.
     */
    private void mergeShort(StitchPath out, int from) {
        int n = out.size() - from;
        if (n < 3) {
            return;
        }
        double[] xs = new double[n];
        double[] ys = new double[n];
        byte[] ks = new byte[n];
        for (int j = n - 1; j >= 0; j--) {
            xs[j] = out.x(from + j);
            ys[j] = out.y(from + j);
            ks[j] = out.kind(from + j);
            if (j > 0) {
                out.removeLast();
            }
        }
        double min = ctx.minStitchMm();
        double max = ctx.maxStepMm();
        int kept = 0;
        for (int j = 1; j < n - 1; j++) {
            if (Geo.dist(out.lastX(), out.lastY(), xs[j], ys[j]) < min
                    && Geo.cheb(out.lastX(), out.lastY(), xs[j + 1], ys[j + 1]) <= max) {
                continue;
            }
            out.add(xs[j], ys[j], ks[j]);
            kept++;
        }
        double ex = xs[n - 1];
        double ey = ys[n - 1];
        while (kept > 0 && Geo.dist(out.lastX(), out.lastY(), ex, ey) < min
                && Geo.cheb(out.x(out.size() - 2), out.y(out.size() - 2), ex, ey) <= max) {
            out.removeLast();
            kept--;
        }
        out.add(ex, ey, ks[n - 1]);
    }

    private void turned(double len) {
        stats.turns++;
        stats.turnMm += len;
        lastNode = -1;
    }

    /**
     * Wende am Rand entlang, wo die Sehne die Fläche verließe (hohler Rand, etwa um ein
     * Loch): Nadel → Umriss zwischen beiden Reihenenden → Knoten. Für die Nachbarreihe
     * und für das zweite Stück derselben Reihe jenseits einer Lochkuppe — dort läge eine
     * geplante Verbindung ebenso am Rand, nur mit abgeschnittenen Ecken. Nur wenn beide
     * Enden auf demselben Umriss höchstens {@link #ADJACENT_TURN_MM} auseinanderliegen;
     * sonst {@code null}.
     */
    private Polyline edgeTurn(int node, double bx, double by) {
        if (lastNode < 0 || graph.loopOf(lastNode) != graph.loopOf(node)) {
            return null;
        }
        int l = graph.loopOf(node);
        double[] cum = graph.loopArcs(l);
        double total = cum[cum.length - 1];
        double a = graph.arcOf(lastNode);
        double fwd = graph.arcOf(node) - a;
        fwd -= Math.floor(fwd / total) * total;
        double len = Math.min(fwd, total - fwd);
        if (len > ADJACENT_TURN_MM) {
            return null;
        }
        Polyline along = fwd <= total - fwd ? Geo.slice(graph.loop(l), cum, a, a + fwd)
                : Geo.slice(graph.loop(l), cum, graph.arcOf(node), graph.arcOf(node) + len);
        if (fwd > total - fwd) {
            along.reverse();
        }
        // Die Umrisspunkte an den Enden liegen neben den verlängerten Reihenenden: überspringen,
        // sonst liefe der Faden dort erst ein Stück zurück.
        double ax = graph.x[lastNode];
        double ay = graph.y[lastNode];
        int i0 = 0;
        int i1 = along.size() - 1;
        while (i0 <= i1 && Geo.dist(ax, ay, along.x(i0), along.y(i0)) < ctx.minStitchMm()) {
            i0++;
        }
        while (i1 >= i0 && Geo.dist(bx, by, along.x(i1), along.y(i1)) < ctx.minStitchMm()) {
            i1--;
        }
        Polyline p = new Polyline(i1 - i0 + 3);
        p.add(ax, ay);
        for (int i = i0; i <= i1; i++) {
            p.add(along.x(i), along.y(i));
        }
        p.add(bx, by);
        return p;
    }

    /**
     * Abstand in Reihen zwischen der Reihe, an deren Ende die Nadel steht, und der am
     * Knoten beginnenden (0 = zwei Stücke derselben Reihe, etwa beiderseits einer
     * Lochkuppe); {@link Integer#MAX_VALUE}, wenn die Nadel nicht an einem Reihenende steht.
     */
    private int rowGap(int node) {
        if (lastNode < 0 || node < 0 || node >= 2 * rows.count) {
            return Integer.MAX_VALUE;
        }
        return Math.abs(rows.k[node / 2] - rows.k[lastNode / 2]);
    }

    /** Liegt die Sehne ab höchstens {@link #TURN_SLACK_MM} jenseits des Zugausgleichs in der Fläche? */
    private boolean chordInside(double ax, double ay, double bx, double by) {
        int n = Math.max(1, (int) Math.ceil(Geo.dist(ax, ay, bx, by) / CHORD_STEP_MM));
        double limit = -(pullComp + TURN_SLACK_MM);
        for (int j = 0; j <= n; j++) {
            double t = (double) j / n;
            if (inside(ax + t * (bx - ax), ay + t * (by - ay)) < limit) {
                return false;
            }
        }
        return true;
    }

    /** Randabstand relativ zum Randniveau dieser Lage. */
    double inside(double x, double y) {
        return Rows.sample(region.sdf, x, y) - level;
    }

    /** Erster Punkt: start selbst, wenn er in der Fläche liegt, sonst der nächste Umrisspunkt. */
    private double[] firstPoint(TatamiGraph g, double[] start) {
        if (start == null) {
            return null;
        }
        if (inside(start[0], start[1]) >= 0) {
            return start.clone();
        }
        return g.nearestOnOutline(start[0], start[1]);
    }

    /**
     * Meldet die Strecken der Art dieser Lage in [from, to) als genäht — für die erste
     * Kreuz-Lage, deren Meldung während der zweiten zurückgenommen war.
     */
    void markRuns(StitchPath p, int from, int to) {
        int i = from + 1;
        while (i < to) {
            if (p.kind(i) != kind) {
                i++;
                continue;
            }
            int j = i;
            while (j < to && p.kind(j) == kind) {
                j++;
            }
            ctx.sewn(p, i - 1, j);
            i = j;
        }
    }

    private static double length(StitchPath p, int from, int to) {
        double len = 0;
        for (int i = Math.max(1, from + 1); i < to; i++) {
            len += Math.hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1));
        }
        return len;
    }
}
