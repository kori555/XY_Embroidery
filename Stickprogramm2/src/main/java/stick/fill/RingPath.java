package stick.fill;

import stick.geom.Polyline;
import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.Running;
import stick.stitch.StitchPath;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Der gemeinsame Kern von {@link ContourFill} und {@link SpiralFill}: läuft den
 * Ringbaum ab, legt den Faden als Folge von Stücken fest und stickt sie.
 *
 * <p><b>Ring mit Kindern</b> (Ink/Stitch „inner to outer"): Der Ring beginnt am
 * Punkt, der dem Eintritt am nächsten liegt. Für jedes Kind zählt die erste Stelle
 * entlang des Rings, die ihm auf 1,5 Abstände nahekommt (sonst 2,05, sonst die
 * nächste). Bis dorthin wird der Ring gestickt, dann springt der Faden eine Reihe
 * hinüber ins Kind, stickt dessen ganzen Teilbaum, kommt eine Reihe weiter
 * zurück und läuft weiter. Am Ende fehlt dem Ring genau diese eine Reihe vor
 * seinem Anfang — dort liegt die Verbindung nach außen. Das Kind läuft
 * gegenläufig zu den Eltern: dann liegen Hin- und Rückverbindung parallel
 * nebeneinander statt über Kreuz. Die Rekursion läuft über einen eigenen Stapel,
 * weil tiefe Flächen Tausende Ringe verschachteln. Ringe ungerader Tiefe setzen
 * ihren ersten Stich eine halbe Stichlänge später an, damit die Einstiche
 * benachbarter Ringe nicht in radialen Reihen stehen.</p>
 *
 * <p><b>Spirale:</b> Ketten (Ringe mit genau einem Kind) aus mindestens drei
 * Ringen werden zu einer Fermat-Doppelspirale ({@link FermatPocket}); deren
 * innerster Ring nimmt die Kinder auf wie oben. Kürzere Ketten laufen als Ringe.</p>
 *
 * <p>Verbindungen zwischen Stücken sind gerade Stiche von etwa einer Reihe
 * (Art FILL). Verbindungswege des Ringbaums (Teile, die eine Engstelle schmaler als
 * eine Reihe trennt) laufen auf dem Weg der Ringbaumsuche durch die Engstelle, hin und
 * zurück, und werden gestickt (FILL): Sie decken die Engstelle, die sonst kein Ring
 * erreicht, und bleiben in der Fläche. Nur die Anfahrt und längere Sprünge laufen über
 * {@link FillContext#travel} (Art TRAVEL); vorher wird alles bisher Gestickte als genäht
 * gemeldet, damit der Weg darunter statt darüber führt.</p>
 */
final class RingPath {

    /**
     * Toleranz des Laufstichs auf Ringen und Spiralen. Kleiner als die 0,15 mm der
     * SPEC: Bei 0,4 mm Reihenabstand öffnet jede Sehne, die in der Kurve nach innen
     * abkürzt, sonst einen Spalt zum Nachbarring (gemessen: Deckung der Hantel
     * 98,6 % statt 99,3 %, bei ~10 % mehr Einstichen).
     */
    static final double STITCH_TOL_MM = 0.1;
    /** Längere gerade Verbindungen zwischen Stücken werden geplant statt gerade gestickt (× Abstand). */
    private static final double MAX_CONNECTOR = 3.0;
    /** Anfahrt nur, wenn Start und Ziel weiter auseinander liegen (mm), sonst endet der Faden von selbst nahe am Start. */
    private static final double LEAD_MIN_MM = 1.5;
    /** Der Start gilt als in der Fläche, wenn sdf nicht tiefer als dies ist (mm). */
    private static final double START_INSIDE_MM = -0.5;

    /** Kennzahlen eines Laufs, für Tests und Auswertung. */
    static final class Stats {
        int rings;
        int pockets;
        int travelEdges;
        int connectors;
        int connectorsOver2;
        double connectorMaxMm;
        double travelMm;
        double travelHiddenMm;
        double travelOnTopMm;
        double travelBareMm;
    }

    static final class Result {
        final StitchPath path;
        final Stats stats;

        Result(StitchPath path, Stats stats) {
            this.path = path;
            this.stats = stats;
        }
    }

    /** Ein Stück Faden: Linienzug (FILL) oder Ziel einer geplanten Verbindung (TRAVEL). */
    record Piece(Polyline pts, boolean travel, boolean phase) {
    }

    private final RingTree tree;
    private final double gap;
    private final boolean spiral;
    private final List<Piece> pieces = new ArrayList<>();
    private final Deque<Object> stack = new ArrayDeque<>();
    /** Kind-Nummer je Ring während der Nachbarsuche eines Rings, sonst −1. */
    private final int[] kidSlot;
    private int pockets;

    private RingPath(RingTree tree, boolean spiral) {
        this.tree = tree;
        this.gap = tree.spacing;
        this.spiral = spiral;
        this.kidSlot = new int[tree.ringCount()];
        Arrays.fill(kidSlot, -1);
    }

    /** Erzeugt den Faden für eine Fläche; {@code spiral} wählt Fermat-Spiralen statt Ringen. */
    static Result run(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end, boolean spiral) {
        double spacing = Math.max(0.1, style.spacingMm);
        RingTree tree = RingTree.build(region, spacing, ctx.cancel);
        Stats stats = new Stats();
        stats.rings = tree.ringCount();
        stats.travelEdges = tree.travelEdgeCount();
        if (tree.ringCount() == 0) {
            return new Result(dot(region), stats);
        }
        double[] lead = null;
        double[] entry = start != null ? start : end;
        if (start != null && end != null && Math.hypot(start[0] - end[0], start[1] - end[1]) > LEAD_MIN_MM
                && region.sdfAt(start[0], start[1]) >= START_INSIDE_MM) {
            // Anfahrt unter der noch offenen Fläche hindurch: verdeckt, und das Ende landet bei end.
            lead = start;
            entry = end;
        }
        int root = entry != null ? tree.nearestRing(entry[0], entry[1]) : longestOuter(tree);
        tree.rootAt(root);
        RingPath rp = new RingPath(tree, spiral);
        double[] p = entry;
        if (p == null) {
            Ring r = tree.rings[root];
            p = new double[]{r.xs[0], r.ys[0]};
        }
        rp.build(root, p);
        stats.pockets = rp.pockets;
        double[] tail = lead == null && end != null ? end : null;
        StitchPath path = rp.emit(ctx, style, lead, tail, stats);
        return new Result(path, stats);
    }

    /** Längster Ring (keine Gratlinie) des äußersten Niveaus, bei Gleichstand der erste. */
    private static int longestOuter(RingTree tree) {
        int best = 0;
        for (Ring r : tree.rings) {
            Ring b = tree.rings[best];
            if (!r.extra && (r.level < b.level || (r.level == b.level && r.len > b.len))) {
                best = r.id;
            }
        }
        return best;
    }

    /** Fläche ohne jeden Ring (kaum mehr als ein Pixel): ein Einstich an der tiefsten Stelle. */
    private static StitchPath dot(Region region) {
        StitchPath out = new StitchPath(4);
        float[] v = region.sdf.v;
        int best = -1;
        for (int k = 0; k < v.length; k++) {
            if (region.mask[k] && (best < 0 || v[k] > v[best])) {
                best = k;
            }
        }
        if (best >= 0) {
            out.add(region.grid.cx(best % region.grid.w), region.grid.cy(best / region.grid.w), Kind.FILL);
        }
        return out;
    }

    // ------------------------------------------------------------------ Aufbau

    /** Ring, der gerade abgelaufen wird, mit den Kindern, die unterwegs eingefügt werden. */
    private final class RingFrame {
        final Ring ring;
        final double s0;
        final int dir;
        final double total;
        final int depth;
        final int[] kids;
        final double[] kidT;
        int next;
        double pos;
        boolean returnTravel;
        /** Rückweg durch die Engstelle zum Kind, das gerade gestickt wird; sonst null. */
        Polyline returnWay;
        /** Laufweg des zuletzt eingefügten Kinds, bis zur Rückkehr; sonst NaN. */
        double resumeFrom = Double.NaN;

        RingFrame(Ring ring, double s0, int dir, double total, int depth, int[] kids) {
            this.ring = ring;
            this.s0 = s0;
            this.dir = dir;
            this.total = total;
            this.depth = depth;
            double[] t = kidPositions(ring, s0, dir, total, kids);
            Integer[] order = new Integer[kids.length];
            for (int i = 0; i < kids.length; i++) {
                order[i] = i;
            }
            Arrays.sort(order, (a, b) -> {
                int c = Double.compare(t[a], t[b]);
                return c != 0 ? c : Integer.compare(kids[a], kids[b]);
            });
            this.kids = new int[kids.length];
            this.kidT = new double[kids.length];
            for (int i = 0; i < kids.length; i++) {
                this.kids[i] = kids[order[i]];
                this.kidT[i] = t[order[i]];
            }
        }
    }

    /** Rest einer Spirale, der nach ihrem innersten Ring folgt. */
    private record Tail(List<Piece> post) {
    }

    private void build(int root, double[] p) {
        open(root, p[0], p[1], Double.NaN, Double.NaN, 0);
        double[] q = new double[2];
        double[] tan = new double[2];
        while (!stack.isEmpty()) {
            Object top = stack.peek();
            if (top instanceof Tail t) {
                pieces.addAll(t.post());
                stack.pop();
                continue;
            }
            RingFrame f = (RingFrame) top;
            if (f.returnTravel) {
                f.ring.pointAt(f.s0 + f.dir * f.pos, q);
                if (f.returnWay != null) {
                    // Zurück durch dieselbe Engstelle, dann eine Reihe weiter auf den Ring.
                    pieces.add(new Piece(f.returnWay, false, false));
                    pieces.add(new Piece(Polyline.of(q[0], q[1]), false, false));
                    f.returnWay = null;
                } else {
                    pieces.add(new Piece(Polyline.of(q[0], q[1]), true, false));
                }
                f.returnTravel = false;
            } else if (!Double.isNaN(f.resumeFrom)) {
                f.pos = resumeAt(f, f.resumeFrom);
            }
            f.resumeFrom = Double.NaN;
            if (f.next < f.kids.length) {
                int k = f.next++;
                int kid = f.kids[k];
                double t = Math.min(f.total, Math.max(f.kidT[k], f.pos));
                arcPiece(f, f.pos, t);
                f.pos = Math.min(f.total, t + gap);
                if (tree.isTravel(kid)) {
                    Ring kr = tree.rings[kid];
                    int v = tree.vertexOnChild(kid);
                    Polyline way = tree.travelPath(kid);
                    if (way != null) {
                        // Der Weg durch die Engstelle bleibt in der Fläche und wird gestickt:
                        // Die Engstelle (schmaler als eine Reihe) hat keinen eigenen Ring.
                        pieces.add(new Piece(way, false, false));
                        f.returnWay = way.copy();
                        f.returnWay.reverse();
                    } else {
                        pieces.add(new Piece(Polyline.of(kr.xs[v], kr.ys[v]), true, false));
                    }
                    f.returnTravel = true;
                    open(kid, kr.xs[v], kr.ys[v], Double.NaN, Double.NaN, f.depth + 1);
                } else {
                    double s = f.s0 + f.dir * t;
                    f.ring.pointAt(s, q);
                    f.ring.tangent(s, gap, tan);
                    f.resumeFrom = t;
                    open(kid, q[0], q[1], f.dir * tan[0], f.dir * tan[1], f.depth + 1);
                }
            } else {
                arcPiece(f, f.pos, f.total);
                stack.pop();
            }
        }
    }

    /**
     * Wo der Ring nach einem Kind weiterläuft: wie bei Ink/Stitch eine Reihe hinter
     * der Anschlussstelle. Läge der Austritt des Kinds (letzter Punkt bisher) von
     * dort mehr als zwei Reihen weg — kleine, stark gekrümmte Ringe, Gratlinien —,
     * dann an der Stelle in [t + ½, t + 2½] Reihen, die ihm am nächsten liegt.
     */
    private double resumeAt(RingFrame f, double t) {
        Polyline last = pieces.get(pieces.size() - 1).pts();
        double ex = last.lastX();
        double ey = last.lastY();
        double[] q = new double[2];
        double best = Math.min(f.total, t + gap);
        f.ring.pointAt(f.s0 + f.dir * best, q);
        double bestD = Math.hypot(q[0] - ex, q[1] - ey);
        if (bestD <= 2 * gap) {
            return best;
        }
        for (double u = t + 0.5 * gap; u <= t + 2.5 * gap + 1e-9 && u <= f.total; u += 0.05) {
            f.ring.pointAt(f.s0 + f.dir * u, q);
            double d = Math.hypot(q[0] - ex, q[1] - ey);
            if (d < bestD - 1e-9) {
                bestD = d;
                best = u;
            }
        }
        return best;
    }

    /**
     * Beginnt den Teilbaum ab Ring {@code ring}: Eintritt nahe (px, py), Austritt
     * etwa eine Reihe weiter in Richtung (tx, ty) (Laufrichtung der Eltern; NaN =
     * frei). Legt die nötigen Rahmen auf den Stapel.
     */
    private void open(int ring, double px, double py, double tx, double ty, int depth) {
        if (spiral) {
            int[] chain = chainFrom(ring);
            if (chain.length >= 3) {
                FermatPocket fp = FermatPocket.build(tree, chain, px, py, tx, ty, gap);
                pockets++;
                pieces.addAll(fp.pre);
                stack.push(new Tail(fp.post));
                Ring host = tree.rings[chain[chain.length - 1]];
                stack.push(new RingFrame(host, fp.hostStart, fp.hostDir, fp.hostLength, depth,
                        tree.children(host.id)));
                return;
            }
        }
        Ring r = tree.rings[ring];
        double e = entryArc(r, px, py);
        int dir = 1;
        if (!Double.isNaN(tx)) {
            double[] tan = new double[2];
            r.tangent(e, gap, tan);
            dir = tan[0] * tx + tan[1] * ty > 0 ? -1 : 1;
        }
        stack.push(new RingFrame(r, e, dir, Math.max(0, r.len - gap), depth, tree.children(ring)));
    }

    /** Eintrittsstelle auf r nahe (px, py); auf zerschnittenen Gratlinien der nächste gestickte Punkt. */
    private double entryArc(Ring r, double px, double py) {
        double e = tree.nearestArc(r, px, py);
        if (!r.hasGaps() || r.segKeep[r.segment(e)]) {
            return e;
        }
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (int v = 0; v < r.n; v++) {
            double d = Math.hypot(r.xs[v] - px, r.ys[v] - py);
            if (r.vertexKept(v) && d < bd) {
                bd = d;
                best = v;
            }
        }
        return r.cum[Math.max(0, best)];
    }

    /**
     * Kette ab {@code ring} für eine Spirale: solange genau ein Kind folgt, das über
     * eine Ringkante (keinen Verbindungsweg) hängt, keine Lücken hat und parallel
     * zum Vorgänger läuft ({@link RingTree#parallel}) — sonst verzerrte die
     * Überblendung zweier ungleicher Ringe die Windungen.
     */
    private int[] chainFrom(int ring) {
        int[] out = new int[8];
        int n = 0;
        int cur = ring;
        while (true) {
            if (n == out.length) {
                out = Arrays.copyOf(out, n * 2);
            }
            out[n++] = cur;
            int[] kids = tree.children(cur);
            if (tree.rings[cur].hasGaps() || kids.length != 1 || tree.isTravel(kids[0])
                    || tree.rings[kids[0]].hasGaps() || !tree.parallel(tree.rings[cur], tree.rings[kids[0]])) {
                break;
            }
            cur = kids[0];
        }
        return Arrays.copyOf(out, n);
    }

    /**
     * Bogen [a, b] (Laufweg ab s0) als Stück; auch ein leerer Bogen setzt einen
     * Punkt. Auf zerschnittenen Gratlinien fallen die Lücken heraus — die Stücke
     * davor und danach verbindet dann ein kurzer Stich.
     */
    private void arcPiece(RingFrame f, double a, double b) {
        boolean phase = (f.depth & 1) == 1;
        Polyline pl = new Polyline();
        f.ring.appendArc(pl, f.s0 + f.dir * a, f.dir, Math.max(0, b - a));
        if (!f.ring.hasGaps()) {
            pieces.add(new Piece(pl, false, phase));
            return;
        }
        Polyline cur = new Polyline();
        double arc = f.s0 + f.dir * a;
        for (int k = 1; k < pl.size(); k++) {
            double step = Math.hypot(pl.x(k) - pl.x(k - 1), pl.y(k) - pl.y(k - 1));
            boolean kept = f.ring.segKeep[f.ring.segment(arc + f.dir * 0.5 * step)];
            arc += f.dir * step;
            if (kept) {
                if (cur.isEmpty()) {
                    cur.add(pl.x(k - 1), pl.y(k - 1));
                }
                cur.add(pl.x(k), pl.y(k));
            } else if (!cur.isEmpty()) {
                pieces.add(new Piece(cur, false, phase));
                cur = new Polyline();
            }
        }
        if (!cur.isEmpty()) {
            pieces.add(new Piece(cur, false, phase));
        }
    }

    /**
     * Anschlussstelle jedes Kinds als Laufweg t ∈ [0, total] ab s0: wie bei Ink/Stitch
     * die erste Stelle, die dem Kind auf {@link RingTree#NEAR} Abstände nahekommt,
     * sonst die erste auf {@link RingTree#FAR}, sonst die nächste überhaupt. Die
     * früheste Stelle (statt der nächsten) legt Hin- und Rückverbindungen aller
     * Ringe auf eine gerade Naht; Lücken und Verbindungen decken sich dort.
     * Kinder an Verbindungswegen hängen am gespeicherten Kantenpunkt.
     */
    private double[] kidPositions(Ring ring, double s0, int dir, double total, int[] kids) {
        int nk = kids.length;
        Probe pr = new Probe(nk, gap);
        int open = 0;
        for (int k = 0; k < nk; k++) {
            if (tree.isTravel(kids[k])) {
                pr.first[k] = edgeT(ring, s0, dir, total, kids[k]);
            } else {
                kidSlot[kids[k]] = k;
                open++;
            }
        }
        if (open > 0) {
            double start = ring.wrap(s0);
            int seg = ring.segment(start);
            for (int c = 0; c < ring.n; c++) {
                // Stützpunkte in Laufrichtung ab s0, mit ihrem Laufweg t.
                int idx;
                double t;
                if (dir > 0) {
                    idx = seg + 1 + c;
                    t = (idx <= ring.n ? ring.cum[idx] : ring.cum[idx - ring.n] + ring.len) - start;
                } else {
                    idx = seg - c;
                    t = start - (idx >= 0 ? ring.cum[idx] : ring.cum[idx + ring.n] - ring.len);
                }
                if (t > total) {
                    break;
                }
                int v = Math.floorMod(idx, ring.n);
                if (ring.vertexKept(v)) {
                    probe(ring.xs[v], ring.ys[v], t, pr);
                }
            }
        }
        double[] out = new double[nk];
        for (int k = 0; k < nk; k++) {
            kidSlot[kids[k]] = -1;
            out[k] = pr.first[k] >= 0 ? pr.first[k] : pr.firstFar[k] >= 0 ? pr.firstFar[k]
                    : pr.minD[k] < Double.MAX_VALUE ? pr.minT[k] : edgeT(ring, s0, dir, total, kids[k]);
        }
        return out;
    }

    /** Nachbarsuche eines Rings: je Kind erste Treffer und nächste Stelle. */
    private static final class Probe {
        final double near2;
        final double far2;
        final double[] first;
        final double[] firstFar;
        final double[] minD;
        final double[] minT;

        Probe(int nk, double gap) {
            near2 = Math.pow(RingTree.NEAR * gap, 2);
            far2 = Math.pow(RingTree.FAR * gap, 2);
            first = new double[nk];
            firstFar = new double[nk];
            minD = new double[nk];
            minT = new double[nk];
            Arrays.fill(first, -1);
            Arrays.fill(firstFar, -1);
            Arrays.fill(minD, Double.MAX_VALUE);
        }
    }

    /** Prüft die (gestickten) Kinderpunkte um (x, y) beim Laufweg t. */
    private void probe(double x, double y, double t, Probe pr) {
        int cx = tree.cellCol(x);
        int cy = tree.cellRow(y);
        for (int j = Math.max(0, cy - 1); j <= Math.min(tree.rows() - 1, cy + 1); j++) {
            for (int i = Math.max(0, cx - 1); i <= Math.min(tree.cols() - 1, cx + 1); i++) {
                for (int e = tree.cellFrom(i, j), end = tree.cellTo(i, j); e < end; e++) {
                    int k = kidSlot[tree.entRing[e]];
                    if (k < 0) {
                        continue;
                    }
                    Ring kr = tree.rings[tree.entRing[e]];
                    int v = tree.entVert[e];
                    if (!kr.vertexKept(v)) {
                        continue;
                    }
                    double dx = kr.xs[v] - x;
                    double dy = kr.ys[v] - y;
                    double d2 = dx * dx + dy * dy;
                    if (d2 <= pr.near2 && pr.first[k] < 0) {
                        pr.first[k] = t;
                    }
                    if (d2 <= pr.far2 && pr.firstFar[k] < 0) {
                        pr.firstFar[k] = t;
                    }
                    if (d2 < pr.minD[k]) {
                        pr.minD[k] = d2;
                        pr.minT[k] = t;
                    }
                }
            }
        }
    }

    /** Laufweg bis zum Punkt der Baumkante zum Kind (für Verbindungswege und als letzter Ausweg). */
    private double edgeT(Ring ring, double s0, int dir, double total, int kid) {
        double arc = ring.cum[tree.vertexOnParent(kid)];
        return Math.min(total, ring.wrap(dir * (arc - s0)));
    }

    // ------------------------------------------------------------------ Sticken

    /** Stickt die Stücke; meldet Genähtes vor jeder geplanten Verbindung. */
    private StitchPath emit(FillContext ctx, LayerStyle style, double[] lead, double[] tail, Stats stats) {
        double stitch = Math.min(style.stitchMm, ctx.maxStepMm());
        double maxConnector = MAX_CONNECTOR * gap;
        Emitter em = new Emitter(ctx, stats);
        if (lead != null) {
            em.out.add(lead[0], lead[1], Kind.TRAVEL);
            em.marked = 0;
            em.leadPending = true;
        }
        for (Piece p : pieces) {
            ctx.cancel.check();
            if (p.travel()) {
                em.travelTo(p.pts().x(0), p.pts().y(0));
                continue;
            }
            Polyline pl = p.pts();
            double fx = pl.x(0);
            double fy = pl.y(0);
            StitchPath out = em.out;
            if (out.isEmpty()) {
                out.add(fx, fy, Kind.FILL);
            } else if (!same(out.lastX(), out.lastY(), fx, fy)) {
                double d = Math.hypot(fx - out.lastX(), fy - out.lastY());
                if (em.leadPending || d > maxConnector) {
                    em.travelTo(fx, fy);
                } else {
                    // Bei großem Abstand kann die Verbindung (bis 3 × Abstand) länger als ein
                    // Maschinenschritt sein: dann in gleiche Stücke teilen.
                    double cheb = Math.max(Math.abs(fx - out.lastX()), Math.abs(fy - out.lastY()));
                    int parts = Math.max(1, (int) Math.ceil(cheb / ctx.maxStepMm() - 1e-9));
                    double sx = out.lastX();
                    double sy = out.lastY();
                    for (int k = 1; k < parts; k++) {
                        double t = (double) k / parts;
                        out.add(sx + t * (fx - sx), sy + t * (fy - sy), Kind.FILL);
                    }
                    out.add(fx, fy, Kind.FILL);
                    stats.connectors++;
                    stats.connectorMaxMm = Math.max(stats.connectorMaxMm, d);
                    if (d > 2 * gap + 1e-6) {
                        stats.connectorsOver2++;
                    }
                }
            }
            em.leadPending = false;
            if (pl.size() >= 2) {
                stitchPiece(pl, p.phase(), stitch, ctx.maxStepMm(), out);
            }
        }
        if (tail != null && !em.out.isEmpty()
                && Math.hypot(tail[0] - em.out.lastX(), tail[1] - em.out.lastY()) > LEAD_MIN_MM) {
            em.travelTo(tail[0], tail[1]);
        }
        ctx.sewn(em.out, em.marked, em.out.size());
        return cleanShort(em.out, ctx.minStitchMm(), ctx.maxStepMm());
    }

    /**
     * Laufstich über ein Stück. Mit {@code phase} sitzt der erste Einstich eine halbe
     * Stichlänge weiter — auf Nachbarringen stehen die Einstiche dann versetzt statt
     * in radialen Reihen.
     */
    private static void stitchPiece(Polyline pl, boolean phase, double stitch, double maxStep, StitchPath out) {
        double[] cum = stick.geom.Geo.arcLengths(pl);
        double total = cum[cum.length - 1];
        if (phase && total > 1.5 * stitch) {
            Polyline head = stick.geom.Geo.slice(pl, cum, 0, 0.5 * stitch);
            Polyline rest = stick.geom.Geo.slice(pl, cum, 0.5 * stitch, total);
            Running.stitch(head, stitch, STITCH_TOL_MM, maxStep, Kind.FILL, out, true);
            Running.stitch(rest, stitch, STITCH_TOL_MM, maxStep, Kind.FILL, out, true);
        } else {
            Running.stitch(pl, stitch, STITCH_TOL_MM, maxStep, Kind.FILL, out, true);
        }
    }

    /** Hält den wachsenden Pfad und den Stand der Genäht-Meldung. */
    private static final class Emitter {
        final FillContext ctx;
        final Stats stats;
        final StitchPath out = new StitchPath(1024);
        int marked;
        boolean leadPending;

        Emitter(FillContext ctx, Stats stats) {
            this.ctx = ctx;
            this.stats = stats;
        }

        void travelTo(double x, double y) {
            if (out.isEmpty()) {
                out.add(x, y, Kind.FILL);
                return;
            }
            if (same(out.lastX(), out.lastY(), x, y)) {
                return;
            }
            ctx.sewn(out, marked, out.size());
            Polyline r = ctx.travel.route(out.lastX(), out.lastY(), x, y);
            double[] cls = ctx.cost.classify(r);
            stats.travelMm += r.length();
            stats.travelHiddenMm += cls[0];
            stats.travelOnTopMm += cls[1];
            stats.travelBareMm += cls[2];
            ctx.travel.stitch(r, Kind.TRAVEL, out, true);
            marked = out.size() - 1;
        }
    }

    private static boolean same(double ax, double ay, double bx, double by) {
        return Math.abs(ax - bx) < 1e-6 && Math.abs(ay - by) < 1e-6;
    }

    /**
     * Entfernt Einstiche, die näher als {@code minStitch} am vorigen liegen, sofern
     * der dann längere Stich die Maschinengrenze einhält. Erster und letzter Punkt
     * bleiben; ist der letzte Stich zu kurz, fällt stattdessen der vorletzte Punkt.
     */
    static StitchPath cleanShort(StitchPath in, double minStitch, double maxStep) {
        int n = in.size();
        if (n <= 2) {
            return in;
        }
        StitchPath out = new StitchPath(n);
        out.add(in.x(0), in.y(0), in.kind(0));
        for (int i = 1; i < n - 1; i++) {
            double d = Math.hypot(in.x(i) - out.lastX(), in.y(i) - out.lastY());
            if (d < minStitch && cheb(out.lastX(), out.lastY(), in.x(i + 1), in.y(i + 1)) <= maxStep) {
                continue;
            }
            out.add(in.x(i), in.y(i), in.kind(i));
        }
        double lx = in.x(n - 1);
        double ly = in.y(n - 1);
        int m = out.size();
        if (m >= 2 && Math.hypot(lx - out.lastX(), ly - out.lastY()) < minStitch
                && cheb(out.x(m - 2), out.y(m - 2), lx, ly) <= maxStep) {
            out.removeLast();
        }
        if (Math.hypot(lx - out.lastX(), ly - out.lastY()) > 1e-9) {
            out.add(lx, ly, in.kind(n - 1));
        }
        return out;
    }

    private static double cheb(double ax, double ay, double bx, double by) {
        return Math.max(Math.abs(ax - bx), Math.abs(ay - by));
    }
}
