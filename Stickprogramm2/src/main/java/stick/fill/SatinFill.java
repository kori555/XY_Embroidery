package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.StitchPath;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Satinsäulen quer über schmale Flächen, von Rand zu Rand.
 *
 * <p>Gerüst ist das aufbereitete Skelett ({@link SatinNet}): je Kante eine Säule,
 * deren Sprossen senkrecht auf der geglätteten Mittellinie stehen und bis an den
 * Rand reichen ({@link SatinColumn}) — höchstens bis ins Gebiet einer anderen Kante
 * ({@link SatinTerritory}), so decken Säulen seitliche Kleckse, ohne in benachbarte
 * Stücke der Fläche zu laufen. An Verzweigungen läuft das geradeste Armpaar durch
 * (bei deutlichem Knick auf Gehrung), die übrigen Arme enden knapp unter dieser Säule,
 * schräg ankommende entlang ihrer Kante beschnitten.</p>
 *
 * <p>Ein Faden ohne sichtbare Verbindungen: Eine Tiefensuche über das Skelett geht
 * jede Kante zweimal — hinunter als Mittellauf (Laufstich auf der Mittellinie, Art
 * {@link Kind#TRAVEL}), zurück als Satin, der den Mittellauf zudeckt und ihm als
 * Unterlage dient. Nur die Kanten auf dem Weg vom Start- zum Endknoten werden einmal
 * gestickt, direkt als Satin; ihre Seitenäste werden unterwegs erledigt. Damit der
 * Weg in Ringen lang wird, sucht die Tiefensuche zuerst die vom Ende am weitesten
 * entfernten Äste ab. Reine Schleifen (Ring eines O) werden in einem Zug gestickt.</p>
 *
 * <p>An jedem Knoten kommen die endenden Arme vor den durchlaufenden an die Reihe:
 * So führen die kurzen Wege zwischen den Armen durch die noch offene Verzweigung,
 * die die durchlaufende Säule danach zudeckt. Jede Säule endet an der Schiene, von
 * der aus es weitergeht.</p>
 */
public final class SatinFill implements FillGenerator {

    /** Sporne kürzer als so viele (typische) Strichbreiten fallen weg … */
    private static final double PRUNE_WIDTHS = 0.9;
    /** … mindestens aber die unter dieser Länge. */
    private static final double PRUNE_MIN_MM = 0.5;
    /**
     * Schienensuche im Gebiet eines Nachbararms höchstens bis halbe Referenzbreite × dies
     * + {@link #CAP_MM} — sonst liefe sie den Nachbararm entlang.
     */
    private static final double CAP_WIDTHS = 1.15;
    private static final double CAP_MM = 0.12;
    /**
     * Sonst bis halbe Breite × dies + {@link #LOOSE_MM}: In engen Kurven und an Klecksen
     * liegt der Rand weit hinter der halben Strichbreite.
     */
    private static final double LOOSE_WIDTHS = 3.0;
    private static final double LOOSE_MM = 0.3;
    /** Halbe Basis der Richtungs-Sekante: Breite × dies, geklemmt — glättet Knicke zu Fächern. */
    private static final double REACH_WIDTHS = 0.3;
    private static final double REACH_MIN_MM = 0.15;
    private static final double REACH_MAX_MM = 1.0;
    /** Anteil des Zugausgleichs je Schiene (der Wert des Stils gilt für die ganze Sprosse). */
    private static final double PULL_SHARE = 0.5;
    /** Die Sprosse muss mindestens so viel länger sein als der kürzeste Stich. */
    private static final double MIN_RUNG_EXTRA_MM = 0.05;
    /** So viel Partnerlinie zählt an einem durchlaufenden Knoten für die Richtung mit. */
    private static final double PARTNER_MM = 2.5;
    /** Ab diesem Knick (Grad) läuft ein durchlaufendes Armpaar auf Gehrung statt im Fächer … */
    private static final double NODE_MITRE_DEG = 35;
    /** … bis zu diesem; fast umkehrende Paare entarten zur Gehrung ohne Ende. */
    private static final double NODE_MITRE_MAX_DEG = 150;
    /** Verlängerung über den Knoten: halbe Breite × tan(Knick/2) × dies + {@link #MITRE_EXT_MM}. */
    private static final double MITRE_EXT_FACTOR = 1.3;
    private static final double MITRE_EXT_MM = 0.3;
    /** Kürzere Verlängerungen der Achse eines endenden Arms fallen weg (mm). */
    private static final double MIN_EXT_MM = 0.02;
    /** Zielpunkt der Schienenwahl vor einem Mittellauf: so weit in den Lauf hinein. */
    private static final double ANCHOR_MM = 1.0;

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        StitchPath out = new StitchPath();
        double prune = Math.max(PRUNE_MIN_MM, PRUNE_WIDTHS * region.medianWidthMm);
        SatinNet net = SatinNet.of(region, prune);
        ctx.cancel.check();
        if (net.edges.isEmpty()) {
            return out;
        }
        new Sewing(net, region, style, ctx, out).run(start, end);
        // Zwickel an Klecksen und Verzweigungen, die keine Sprosse erreicht, gestopft.
        StitchPath full = GapPatch.apply(out, region, ctx, style.satinSpacingMm, Kind.SATIN);
        return SatinColumn.tidy(full, ctx.minStitchMm(), ctx.maxStepMm());
    }

    /** Ein Schritt des Plans: Mittellauf oder Satin über eine Kante von s0 nach s1. */
    private record Action(boolean satin, int edge, double s0, double s1) {
    }

    /** Platzhalter im Arbeitsstapel: Knoten besuchen. */
    private record Visit(int node) {
    }

    /** Planung und Ausgabe für eine Fläche. */
    private static final class Sewing {
        private final SatinNet net;
        private final Region region;
        private final FillContext ctx;
        private final StitchPath out;
        private final double spacing;
        private final double pull;
        private final double minRung;
        private SatinTerritory territory;
        /** Arme je Knoten des fertigen Gerüsts. */
        private List<List<Integer>> arms;

        Sewing(SatinNet net, Region region, LayerStyle style, FillContext ctx, StitchPath out) {
            this.net = net;
            this.region = region;
            this.ctx = ctx;
            this.out = out;
            this.spacing = style.satinSpacingMm;
            this.pull = PULL_SHARE * style.pullCompMm;
            this.minRung = ctx.minStitchMm() + MIN_RUNG_EXTRA_MM;
        }

        void run(double[] start, double[] end) {
            int s = start != null ? net.place(start[0], start[1]) : -1;
            int e = end != null ? net.place(end[0], end[1]) : -1;
            if (s < 0) {
                s = farthest(e >= 0 ? e : net.edges.get(0).a);
            }
            net.mergeDegreeTwo(s, e >= 0 ? e : s);
            net.classify();
            territory = SatinTerritory.of(region.grid, net.edges);
            arms = net.arms();
            List<Action> plan = e >= 0 ? plan(s, e) : freeEnd(s);
            if (start != null && region.contains(start[0], start[1])) {
                out.add(start[0], start[1], Kind.TRAVEL);
            }
            List<SatinColumn> pending = null;
            for (int i = 0; i < plan.size(); i++) {
                ctx.cancel.check();
                Action a = plan.get(i);
                Action b = i + 1 < plan.size() ? plan.get(i + 1) : null;
                if (!a.satin()) {
                    // Folgt der Satin derselben Kante gleich zurück (Rückkante), läuft der
                    // Mittellauf nur so weit, wie die Säule reicht — hinter ihren Enden läge
                    // er in der Verzweigung, womöglich auf schon gestickter Säule.
                    pending = b != null && b.satin() && b.edge() == a.edge() ? columnFor(b) : null;
                    walk(a, pending);
                } else {
                    List<SatinColumn> legs = pending != null ? pending : columnFor(a);
                    pending = null;
                    if (legs != null) {
                        sew(legs, b != null ? anchor(b) : end);
                    }
                }
            }
        }

        // ------------------------------------------------------------ Planung

        /**
         * Plan mit freiem Ende: Probiert als Ende den Start selbst (ein Ring schließt sich
         * dann ohne Mittellauf), seine Nachbarn (die Tiefensuche geht dann den langen Weg
         * um einen Ring herum) und den entferntesten Knoten (Baum: der längste Ast wird
         * nur einmal gestickt) — genommen wird der mit dem kürzesten Mittellauf.
         */
        private List<Action> freeEnd(int s) {
            List<Integer> candidates = new ArrayList<>();
            candidates.add(s);
            for (int arm : net.arms().get(s)) {
                candidates.add(far(arm));
            }
            candidates.add(farthest(s));
            List<Action> best = null;
            double bestWalk = Double.MAX_VALUE;
            for (int e : candidates) {
                List<Action> plan = plan(s, e);
                double walk = 0;
                for (Action a : plan) {
                    walk += a.satin() ? 0 : Math.abs(a.s1() - a.s0());
                }
                if (walk < bestWalk - 1e-9) {
                    bestWalk = walk;
                    best = plan;
                }
            }
            return best;
        }

        /** Kürzeste Wege über die Kanten von {@code from} aus (Kantenlänge). */
        private double[] distances(int from) {
            double[] dist = new double[net.nodes];
            Arrays.fill(dist, Double.POSITIVE_INFINITY);
            dist[from] = 0;
            List<List<Integer>> arms = net.arms();
            PriorityQueue<double[]> queue = new PriorityQueue<>(Comparator.comparingDouble(q -> q[0]));
            queue.add(new double[]{0, from});
            while (!queue.isEmpty()) {
                double[] top = queue.poll();
                int u = (int) top[1];
                if (top[0] > dist[u]) {
                    continue;
                }
                for (int arm : arms.get(u)) {
                    SatinNet.Edge ed = net.edges.get(arm >> 1);
                    int v = ed.node(1 - (arm & 1));
                    double d = dist[u] + ed.length();
                    if (d < dist[v]) {
                        dist[v] = d;
                        queue.add(new double[]{d, v});
                    }
                }
            }
            return dist;
        }

        private int farthest(int from) {
            double[] dist = distances(from);
            int best = from;
            for (int v = 0; v < dist.length; v++) {
                if (dist[v] != Double.POSITIVE_INFINITY && dist[v] > dist[best]) {
                    best = v;
                }
            }
            return best;
        }

        /**
         * Tiefensuche ab s, Weg s → e einmal, alles andere hin (Mittellauf) und
         * zurück (Satin). Iterativ über einen Arbeitsstapel, weil Skelette großer
         * Strichzeichnungen tausende Knoten tief sein können.
         */
        private List<Action> plan(int s, int e) {
            int nodes = net.nodes;
            List<List<Integer>> arms = net.arms();
            double[] distE = distances(e);
            List<List<Integer>> children = lists(nodes);
            List<List<Integer>> backs = lists(nodes);
            List<List<Integer>> loops = lists(nodes);
            int[] parentArm = new int[nodes];
            Arrays.fill(parentArm, -1);
            boolean[] seen = new boolean[nodes];
            boolean[] used = new boolean[net.edges.size()];
            Deque<int[]> stack = new ArrayDeque<>();
            seen[s] = true;
            sortArms(arms.get(s), s, e, distE);
            stack.push(new int[]{s, 0});
            while (!stack.isEmpty()) {
                int[] top = stack.peek();
                int u = top[0];
                List<Integer> list = arms.get(u);
                if (top[1] >= list.size()) {
                    stack.pop();
                    continue;
                }
                int arm = list.get(top[1]++);
                int ei = arm >> 1;
                if (used[ei]) {
                    continue;
                }
                used[ei] = true;
                SatinNet.Edge ed = net.edges.get(ei);
                int far = ed.node(1 - (arm & 1));
                if (ed.loop()) {
                    loops.get(u).add(ei);
                } else if (!seen[far]) {
                    seen[far] = true;
                    children.get(u).add(arm);
                    parentArm[far] = arm ^ 1;
                    sortArms(arms.get(far), far, e, distE);
                    stack.push(new int[]{far, 0});
                } else {
                    backs.get(u).add(arm);
                }
            }
            int[] pathArm = new int[nodes];
            Arrays.fill(pathArm, -1);
            if (seen[e]) {
                for (int v = e; v != s; ) {
                    int up = parentArm[v];
                    int parent = net.edges.get(up >> 1).node(1 - (up & 1));
                    pathArm[parent] = up ^ 1;
                    v = parent;
                }
            }
            List<Action> plan = new ArrayList<>();
            Deque<Object> work = new ArrayDeque<>();
            work.push(new Visit(s));
            while (!work.isEmpty()) {
                Object item = work.pop();
                if (item instanceof Action a) {
                    plan.add(a);
                    continue;
                }
                int u = ((Visit) item).node();
                List<Object> seq = visit(u, children.get(u), backs.get(u), loops.get(u), pathArm[u]);
                for (int k = seq.size() - 1; k >= 0; k--) {
                    work.push(seq.get(k));
                }
            }
            return plan;
        }

        /**
         * Arbeitsschritte an Knoten u: Schleifen, Rückkanten und Kinder (hin als
         * Mittellauf, zurück als Satin) — endende Arme vor durchlaufenden —, zuletzt
         * die Kante des Hauptwegs als Satin vorwärts.
         */
        private List<Object> visit(int u, List<Integer> children, List<Integer> backs, List<Integer> loops,
                                   int pathArm) {
            List<int[]> side = new ArrayList<>();
            for (int ei : loops) {
                side.add(new int[]{0, 2 * ei});
            }
            for (int arm : backs) {
                side.add(new int[]{1, arm});
            }
            for (int arm : children) {
                if (arm != pathArm) {
                    side.add(new int[]{2, arm});
                }
            }
            double[] key = new double[side.size()];
            for (int k = 0; k < side.size(); k++) {
                int arm = side.get(k)[1];
                SatinNet.Edge ed = net.edges.get(arm >> 1);
                boolean through = ed.type[arm & 1] == SatinNet.THROUGH
                        || (ed.loop() && ed.type[1 - (arm & 1)] == SatinNet.THROUGH);
                double[] d = net.direction(arm);
                key[k] = (through ? 10 : 0) + Math.atan2(d[1], d[0]) + Math.PI;
            }
            Integer[] order = new Integer[side.size()];
            for (int k = 0; k < order.length; k++) {
                order[k] = k;
            }
            Arrays.sort(order, Comparator.comparingDouble(k -> key[k]));
            List<Object> seq = new ArrayList<>();
            for (int k : order) {
                int kind = side.get(k)[0];
                int arm = side.get(k)[1];
                int ei = arm >> 1;
                SatinNet.Edge ed = net.edges.get(ei);
                double here = ed.span[arm & 1];
                double there = ed.span[1 - (arm & 1)];
                if (kind == 0) {
                    seq.add(new Action(true, ei, ed.span[0], ed.span[1]));
                } else if (kind == 1) {
                    seq.add(new Action(false, ei, here, there));
                    seq.add(new Action(true, ei, there, here));
                } else {
                    seq.add(new Action(false, ei, here, ed.nodeArc(1 - (arm & 1))));
                    seq.add(new Visit(ed.node(1 - (arm & 1))));
                    seq.add(new Action(true, ei, there, here));
                }
            }
            if (pathArm >= 0) {
                SatinNet.Edge ed = net.edges.get(pathArm >> 1);
                seq.add(new Action(true, pathArm >> 1, ed.span[pathArm & 1], ed.span[1 - (pathArm & 1)]));
                seq.add(new Visit(ed.node(1 - (pathArm & 1))));
            }
            return seq;
        }

        /**
         * Reihenfolge der Tiefensuche: Arme, die nicht direkt zum Ende führen, und
         * davon die mit dem weitesten Rest zum Ende zuerst — so erreicht die Suche
         * das Ende spät, und der einmal gestickte Weg wird lang (in einem Ring der
         * lange Bogen).
         */
        private void sortArms(List<Integer> list, int u, int e, double[] distE) {
            list.sort(Comparator.<Integer>comparingInt(arm -> far(arm) == e && far(arm) != u ? 1 : 0)
                    .thenComparingDouble(arm -> -finite(distE[far(arm)]))
                    .thenComparingDouble(arm -> -net.edges.get(arm >> 1).length())
                    .thenComparingInt(arm -> arm));
        }

        private int far(int arm) {
            return net.edges.get(arm >> 1).node(1 - (arm & 1));
        }

        private static double finite(double d) {
            return d == Double.POSITIVE_INFINITY ? 1e18 : d;
        }

        private static List<List<Integer>> lists(int n) {
            List<List<Integer>> l = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                l.add(new ArrayList<>(2));
            }
            return l;
        }

        // ------------------------------------------------------------- Ausgabe

        /** Mittelpunkt, an dem ein Schritt beginnt — Ziel für die Schienenwahl davor. */
        private double[] anchor(Action a) {
            SatinNet.Edge ed = net.edges.get(a.edge());
            double s = a.s0();
            if (!a.satin()) {
                // Ein Mittellauf beginnt oft genau auf der Mittellinie der vorigen Sprosse —
                // erst ein Stück weiter entscheidet sich, welche Schiene näher liegt.
                s += Math.signum(a.s1() - a.s0()) * Math.min(ANCHOR_MM, Math.abs(a.s1() - a.s0()));
            }
            double[] p = new double[2];
            Geo.pointAt(ed.line, ed.cum, s, p);
            return p;
        }

        /**
         * Mittellauf über die Kante; mit {@code col} (der gleich folgenden Säule zurück)
         * nur vom Ende bis zum Anfang dieser Säule.
         */
        private void walk(Action a, List<SatinColumn> col) {
            SatinNet.Edge ed = net.edges.get(a.edge());
            Polyline path = Geo.slice(ed.line, ed.cum, Math.min(a.s0(), a.s1()), Math.max(a.s0(), a.s1()));
            if (a.s1() < a.s0()) {
                path.reverse();
            }
            if (col != null && !col.isEmpty()) {
                double[] cum = Geo.arcLengths(path);
                double[] last = col.get(col.size() - 1).lastMid();
                double[] first = col.get(0).firstMid();
                double from = Geo.nearest(path, last[0], last[1])[2];
                double to = Geo.nearest(path, first[0], first[1])[2];
                if (to > from) {
                    path = Geo.slice(path, cum, from, to);
                }
            }
            moveTo(path.x(0), path.y(0));
            ctx.travel.stitch(path, Kind.TRAVEL, out, !out.isEmpty());
        }

        /** Säule(n) für einen Satinschritt, fertig für die Ausgabe; null bei leerer Spanne. */
        private List<SatinColumn> columnFor(Action a) {
            SatinNet.Edge ed = net.edges.get(a.edge());
            if (!(ed.span[0] < ed.span[1] - 1e-6)) {
                return null;
            }
            List<SatinColumn> legs = column(a.edge(), a.s0(), a.s1());
            if (legs.isEmpty()) {
                return null;
            }
            for (SatinColumn c : legs) {
                c.finish(pull, minRung);
            }
            return legs;
        }

        /** Stickt die Säule(n); die letzte endet an der Schiene zu {@code next} hin. */
        private void sew(List<SatinColumn> legs, double[] next) {
            double[] p0 = SatinColumn.firstPoint(legs, next);
            moveTo(p0[0], p0[1]);
            int from = out.size();
            SatinColumn.emitAll(legs, out, next, ctx.maxStepMm(), ctx.minStitchMm(), Kind.SATIN);
            ctx.sewn(out, Math.max(0, from - 1), out.size());
        }

        /** Verbindung (Art TRAVEL) zum Punkt; ein leerer Faden beginnt erst mit dem nächsten Stich. */
        private void moveTo(double x, double y) {
            if (!out.isEmpty() && Math.hypot(x - out.lastX(), y - out.lastY()) >= ctx.minStitchMm()) {
                ctx.travel.travelTo(out, x, y, Kind.TRAVEL);
            }
        }

        /**
         * Säule über Kante ed von s0 nach s1. Die Enden der Linie richten sich nach dem
         * Anschluss:
         * <ul>
         *   <li>durchlaufend, fast gerade: um ein Stück der Partnerkante verlängert — die
         *       Richtung der Sprossen geht stetig über den Knoten, beide Säulen enden auf
         *       derselben Sprosse und teilen sich einen leichten Knick als Fächer;</li>
         *   <li>durchlaufend mit Knick ab {@link #NODE_MITRE_DEG}: Gehrung wie an einer
         *       scharfen Ecke — die Achse läuft über den Knoten hinaus, die Sprossen enden
         *       an der Winkelhalbierenden beider Arme;</li>
         *   <li>endend: die Linie beginnt erst an der Säule, auf der Achse des Arms (das
         *       Skelett in der Verzweigung ist verbogen), die Sprossen werden an der Kante
         *       der durchlaufenden Säule beschnitten.</li>
         * </ul>
         */
        private List<SatinColumn> column(int ei, double s0, double s1) {
            SatinNet.Edge ed = net.edges.get(ei);
            double len = ed.length();
            double cut0 = ed.type[0] == SatinNet.STOP ? Math.max(ed.span[0], ed.axisStart(0)) : 0;
            double cut1 = ed.type[1] == SatinNet.STOP ? Math.min(ed.span[1], len - ed.axisStart(1)) : len;
            if (cut1 <= cut0) {
                cut0 = ed.type[0] == SatinNet.STOP ? ed.span[0] : 0;
                cut1 = ed.type[1] == SatinNet.STOP ? ed.span[1] : len;
            }
            Polyline body = Geo.slice(ed.line, ed.cum, cut0, cut1);
            double[] mitre = {mitreExtension(ed, ei, 0), mitreExtension(ed, ei, 1)};
            Polyline ext = new Polyline(body.size() + 64);
            boolean joined = false;
            if (mitre[0] > 0) {
                double[] d = net.direction(2 * ei);
                ext.add(body.x(0) - mitre[0] * d[0], body.y(0) - mitre[0] * d[1]);
            } else if (ed.partner[0] >= 0) {
                ext.addAll(partnerPiece(ed.partner[0], true), false);
                joined = true;
            } else if (cut0 > ed.span[0]) {
                double[] d = net.direction(2 * ei);
                double back = inside(body.x(0), body.y(0), -d[0], -d[1], cut0 - ed.span[0]);
                if (back > MIN_EXT_MM) {
                    ext.add(body.x(0) - back * d[0], body.y(0) - back * d[1]);
                }
            }
            ext.addAll(body, joined);
            // Bogenlänge auf ext = Bogenlänge auf der Kante + off.
            double off = Geo.nearest(ext, body.x(0), body.y(0))[2] - cut0;
            if (mitre[1] > 0) {
                double[] d = net.direction(2 * ei + 1);
                ext.add(body.lastX() - mitre[1] * d[0], body.lastY() - mitre[1] * d[1]);
            } else if (ed.partner[1] >= 0) {
                ext.addAll(partnerPiece(ed.partner[1], false), true);
            } else if (cut1 < ed.span[1]) {
                double[] d = net.direction(2 * ei + 1);
                double back = inside(body.lastX(), body.lastY(), -d[0], -d[1], ed.span[1] - cut1);
                if (back > MIN_EXT_MM) {
                    ext.add(body.lastX() - back * d[0], body.lastY() - back * d[1]);
                }
            }
            double lo = Math.min(s0, s1);
            double hi = Math.max(s0, s1);
            if (mitre[0] > 0 && lo <= ed.span[0] + 1e-9) {
                lo -= mitre[0];
            }
            if (mitre[1] > 0 && hi >= ed.span[1] - 1e-9) {
                hi += mitre[1];
            }
            double[] cum = Geo.arcLengths(ext);
            // Die Achse endet, wo sie die Fläche verlässt (siehe inside) — die Spanne auch.
            double total = cum[cum.length - 1];
            double a = Math.max(0, Math.min(total, (s0 <= s1 ? lo : hi) + off));
            double b = Math.max(0, Math.min(total, (s0 <= s1 ? hi : lo) + off));
            double shift = off;
            int[] friends = {ei, ed.partner[0] >> 1, ed.partner[1] >> 1};
            int[] near = neighbours(ed, ei);
            SatinColumn.Rails rails = (cx, cy, nx, ny, s, o) -> {
                double hw = 0.5 * ed.widthAt(s - shift);
                o[0] = rail(cx, cy, nx, ny, hw, friends, near);
                o[1] = rail(cx, cy, -nx, -ny, hw, friends, near);
            };
            SatinColumn.Profile profile = new SatinColumn.Profile() {
                @Override
                public double reach(double s) {
                    return Math.max(REACH_MIN_MM, Math.min(REACH_MAX_MM, REACH_WIDTHS * ed.widthAt(s - shift)));
                }

                @Override
                public double halfWidth(double s) {
                    return 0.5 * ed.widthAt(s - shift);
                }
            };
            return SatinColumn.legs(ext, cum, a, b, spacing, region.sdf, rails, profile, clips(ed, ei, off, mitre));
        }

        /**
         * Schienenabstand von (cx, cy) in Richtung (dx, dy): bis zum Rand, höchstens
         * {@link #LOOSE_WIDTHS} halbe Breiten. Im Gebiet einer benachbarten Kante (am
         * selben Knoten) nur bis {@link #CAP_WIDTHS} — dort liefe die Sprosse sonst den
         * Nachbararm entlang —, im Gebiet einer fremden Kante gar nicht.
         *
         * @param friends eigene Kante und Partner an durchlaufenden Enden (−1 = keiner)
         * @param near    Kanten an den eigenen Knoten
         */
        private double rail(double cx, double cy, double dx, double dy, double hw, int[] friends, int[] near) {
            double loose = LOOSE_WIDTHS * hw + LOOSE_MM;
            double tight = CAP_WIDTHS * hw + CAP_MM;
            double step = 0.5 / region.grid.ppm;
            if (region.sdf.sample(cx, cy) <= 0) {
                return 0;
            }
            double prev = 0;
            // Das Gebiet wechselt längs der Schiene selten: das Urteil über die letzte Kante gilt weiter.
            int lastOwner = Integer.MIN_VALUE;
            boolean lastFriend = true;
            boolean lastNear = false;
            while (prev < loose) {
                double t = Math.min(loose, prev + step);
                double x = cx + t * dx;
                double y = cy + t * dy;
                if (region.sdf.sample(x, y) <= 0) {
                    return SatinColumn.bisect(region.sdf, cx, cy, dx, dy, 0, prev, t, true);
                }
                int o = territory.at(x, y);
                if (o >= 0) {
                    if (o != lastOwner) {
                        lastOwner = o;
                        lastFriend = contains(friends, o);
                        lastNear = !lastFriend && contains(near, o);
                    }
                    if (!lastFriend && !(t <= tight && lastNear)) {
                        return prev;
                    }
                }
                prev = t;
            }
            return loose;
        }

        private static boolean contains(int[] a, int v) {
            for (int x : a) {
                if (x == v) {
                    return true;
                }
            }
            return false;
        }

        /** Kanten, die an einem Knoten von ed (Kante ei) hängen. */
        private int[] neighbours(SatinNet.Edge ed, int ei) {
            List<Integer> at = new ArrayList<>(arms.get(ed.a));
            at.addAll(arms.get(ed.b));
            int[] out = new int[at.size()];
            int n = 0;
            for (int arm : at) {
                if ((arm >> 1) != ei) {
                    out[n++] = arm >> 1;
                }
            }
            return Arrays.copyOf(out, n);
        }

        /**
         * Wie weit die gerade verlängerte Achse eines endenden Arms von (x, y) in Richtung
         * (dx, dy) in der Fläche bleibt, höchstens {@code cap}. In einer großen, löchrigen
         * Verzweigung liefe sie sonst geradeaus über den Rand hinaus — die Sprossen fielen dort
         * auf die Achse zusammen, und die Säule läge mm-weit auf dem Stoff oder auf fremder Farbe.
         */
        private double inside(double x, double y, double dx, double dy, double cap) {
            return SatinColumn.walkDown(region.sdf, x, y, dx, dy, 0, cap);
        }

        /**
         * Länge, um die die Achse an einem durchlaufenden, geknickten Ende über den
         * Knoten hinausläuft (0: kein Gehrungsende): so weit, bis die Sprossen an der
         * Winkelhalbierenden verschwinden.
         */
        private double mitreExtension(SatinNet.Edge ed, int ei, int end) {
            if (ed.partner[end] < 0 || ed.junction[end] <= 0) {
                return 0;
            }
            double[] di = net.direction(2 * ei + end);
            double[] dj = net.direction(ed.partner[end]);
            double bend = 180 - Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, di[0] * dj[0] + di[1] * dj[1]))));
            if (bend < NODE_MITRE_DEG || bend > NODE_MITRE_MAX_DEG) {
                return 0;
            }
            return MITRE_EXT_FACTOR * 0.5 * ed.endWidth(end) * Math.tan(Math.toRadians(0.5 * bend)) + MITRE_EXT_MM;
        }

        /**
         * Halbebenen, an denen die Sprossen enden, je nur für Sprossen nahe ihrem Ende
         * (sie sind unbegrenzt, ein zurückgebogener Arm liefe sonst hinein): Schnittkante
         * endender Enden, Winkelhalbierende an Gehrungsenden.
         */
        private double[] clips(SatinNet.Edge ed, int ei, double off, double[] mitre) {
            double[] out = new double[12];
            int n = 0;
            // Ein kurzer Steg zwischen zwei Verzweigungen, an beiden Enden endend, bliebe nach
            // zwei Schnitten fast leer — und die Säulen daneben enden an seinem Gebiet.
            boolean bridge = ed.type[0] == SatinNet.STOP && ed.type[1] == SatinNet.STOP
                    && ed.length() < ed.zoneR[0] + ed.zoneR[1] + 0.5 * (ed.endWidth(0) + ed.endWidth(1));
            for (int end = 0; end < 2; end++) {
                double[] c = bridge ? null : ed.stopClip[end];
                double reach;
                if (mitre[end] > 0) {
                    double[] di = net.direction(2 * ei + end);
                    double[] dj = net.direction(ed.partner[end]);
                    double mx = di[0] - dj[0];
                    double my = di[1] - dj[1];
                    double ml = Math.hypot(mx, my);
                    double jx = end == 0 ? ed.line.x(0) : ed.line.lastX();
                    double jy = end == 0 ? ed.line.y(0) : ed.line.lastY();
                    c = new double[]{jx, jy, mx / ml, my / ml};
                    reach = ed.junction[end] + 2 * ed.endWidth(end);
                } else if (c != null) {
                    reach = c[4];
                } else {
                    continue;
                }
                System.arraycopy(c, 0, out, n, 4);
                // Reichweite ab dem Knoten, in Bogenlänge der verlängerten Linie.
                out[n + 4] = end == 0 ? Double.NEGATIVE_INFINITY : ed.length() + off - reach;
                out[n + 5] = end == 0 ? off + reach : Double.POSITIVE_INFINITY;
                n += 6;
            }
            return Arrays.copyOf(out, n);
        }

        /**
         * Das knotennahe Stück eines Partnerarms: als Vorspann ({@code toNode}) zum
         * Knoten hin gerichtet, sonst vom Knoten weg.
         */
        private Polyline partnerPiece(int arm, boolean toNode) {
            SatinNet.Edge pe = net.edges.get(arm >> 1);
            double len = pe.length();
            double reach = Math.min(len, PARTNER_MM);
            boolean atStart = (arm & 1) == 0;
            Polyline piece = atStart ? Geo.slice(pe.line, pe.cum, 0, reach)
                    : Geo.slice(pe.line, pe.cum, len - reach, len);
            // Am a-Ende läuft das Stück vom Knoten weg, am b-Ende zum Knoten hin.
            if (atStart == toNode) {
                piece.reverse();
            }
            return piece;
        }
    }
}
