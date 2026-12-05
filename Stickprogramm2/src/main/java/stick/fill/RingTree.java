package stick.fill;

import stick.geom.Polyline;
import stick.raster.Edt;
import stick.raster.Grid;
import stick.raster.MarchingSquares;
import stick.raster.SkelGraph;
import stick.route.Mst;
import stick.route.UnionFind;
import stick.util.Cancel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Die Ringe einer Fläche und der Baum, der sie verbindet.
 *
 * <p>Ringe sind die Isolinien des Randabstands bei (k + ½)·Abstand, k = 0, 1, … — so
 * liegt der äußerste Ring eine halbe Reihe innerhalb des Rands, und benachbarte
 * Ringe liegen genau eine Reihe auseinander. Zwei Ringe sind verwandt, wenn sie
 * sich irgendwo auf höchstens 2,05 Abstände nähern: Nachbarniveaus (k−1, k) als
 * „Ebenenkante", gleiches Niveau (zwei Ringe, die sich über einen Grat ansehen,
 * etwa Außen- und Lochring eines schmalen Rings) als teurere „Gratkante". Der
 * minimale Spannbaum darüber (wie im Ink/Stitch-Prototyp) ist der Ringbaum.
 * Zerfällt der Graph — eine Engstelle schmaler als eine Reihe schneidet die Ringe
 * ab —, verbinden geodätisch kürzeste Wege durch die Fläche die Teile; sie werden
 * später als verdeckte Verbindung gestickt. So geht kein Teil verloren.</p>
 *
 * <p><b>Gratlinien:</b> Endet der innerste Ring k eines Streifens, weil der Grat
 * (größter Randabstand M) unter dem nächsten Niveau bleibt, klafft zwischen seinen
 * beiden Seiten bis zu 2·(M − (k+½)·Abstand) — bis fast zwei Reihen, sichtbar als
 * weiße Mittellinie. Dort liegt die Isolinie bei (k + 1,1)·Abstand: eine schmale
 * Schleife um den Grat, je 0,6 Reihen neben Ring k. Gestickt werden ihre Teile, die
 * weiter als 0,6 Reihen von jedem Ring k+1 entfernt sind (parallel liegt er 0,4 Reihen daneben); wo Ring k+1 existiert, ist
 * sie überflüssig. Eine ganz erhaltene Gratlinie ist ein Ring wie jeder andere
 * (auch in Spiralketten). Eine zerschnittene hängt als Blatt an ihrem Ring k:
 * sind ihre Lücken kurz, überspringt sie sie mit kurzen Stichen, sonst zerfällt
 * sie in einzelne Stücke ({@link #splitRuns}).</p>
 */
final class RingTree {

    static final byte LEVEL = 0;
    static final byte SAME = 1;
    static final byte TRAVEL = 2;

    /** Ebenenkanten bis zu diesem Vielfachen des Abstands gelten als gute (radiale) Verbindung. */
    static final double NEAR = 1.5;
    /** Weiter entfernte Ringe sind nicht verwandt. */
    static final double FAR = 2.05;
    /** Strafgewichte: Ebenenkanten jenseits von {@link #NEAR}, Gratkanten, Verbindungswege. */
    private static final double FAR_PENALTY = 10;
    private static final double SAME_PENALTY = 20;
    private static final double TRAVEL_PENALTY = 1000;
    /** Niveau der Gratlinien über Ring k, in Abständen: (k + EXTRA_LEVEL)·Abstand. */
    private static final double EXTRA_LEVEL = 1.1;
    /** Gratlinien-Punkte näher als dies (× Abstand) an Ring k+1 werden nicht gestickt. */
    private static final double EXTRA_CUT = 0.6;
    /** Skelettpunkte weiter als dies (× Abstand) von jedem Ring sind dünne Stellen ohne Ring. */
    private static final double SPUR_COVER = 0.75;
    /** Kürzere dünne Stücke (mm) bleiben ohne eigenen Stichweg. */
    private static final double SPUR_MIN_MM = 0.3;
    /** Kürzere Skelettsporne (mm) sind Randrauschen. */
    private static final double SPUR_PRUNE_MM = 0.3;

    private final Region region;
    final double spacing;
    final Ring[] rings;

    // Punkt-Raster (CSR): alle Ringpunkte nach Zellen der Größe cell.
    private final double cell;
    private final double hx0;
    private final double hy0;
    private final int hcols;
    private final int hrows;
    private final int[] cellStart;
    final int[] entRing;
    final int[] entVert;

    // Baumkanten
    private int[] eA = new int[0];
    private int[] eB = new int[0];
    private int[] eVa = new int[0];
    private int[] eVb = new int[0];
    private byte[] eType = new byte[0];
    /** Je Baumkante vom Typ {@link #TRAVEL} der Weg durch die Fläche von eA nach eB, sonst null. */
    private Polyline[] ePath = new Polyline[0];
    private int travelEdges;
    /** Vorgänger je Pixel aus der Suche der Verbindungswege (nur während {@link #connect}). */
    private int[] travelPred;

    // Wurzelung
    private int[] parentEdge;
    private int[][] children;

    private RingTree(Region region, double spacing, Ring[] rings) {
        this.region = region;
        this.spacing = spacing;
        this.rings = rings;
        this.cell = Math.max(0.25, FAR * spacing);
        Grid g = region.grid;
        this.hx0 = g.x0;
        this.hy0 = g.y0;
        this.hcols = Math.max(1, (int) Math.ceil(g.widthMm() / cell) + 1);
        this.hrows = Math.max(1, (int) Math.ceil(g.heightMm() / cell) + 1);
        int total = 0;
        for (Ring r : rings) {
            total += r.n;
        }
        int[] count = new int[hcols * hrows + 1];
        for (Ring r : rings) {
            for (int v = 0; v < r.n; v++) {
                count[cellIndex(r.xs[v], r.ys[v]) + 1]++;
            }
        }
        for (int c = 1; c < count.length; c++) {
            count[c] += count[c - 1];
        }
        this.cellStart = count;
        this.entRing = new int[total];
        this.entVert = new int[total];
        int[] fill = Arrays.copyOf(count, count.length - 1);
        for (Ring r : rings) {
            for (int v = 0; v < r.n; v++) {
                int k = fill[cellIndex(r.xs[v], r.ys[v])]++;
                entRing[k] = r.id;
                entVert[k] = v;
            }
        }
    }

    /**
     * Ringe und Ringbaum einer Fläche. Ist die Fläche schmaler als eine Reihe (kein
     * Ring bei ½·Abstand), gibt es einen einzigen Ring auf halber größter Tiefe — er
     * umrundet die Mittellinie und deckt den schmalen Strich.
     */
    static RingTree build(Region region, double spacing, Cancel cancel) {
        double max = region.sdf.max();
        List<Ring> list = new ArrayList<>();
        if (max >= 0.5 * spacing) {
            MarchingSquares.levels(region.sdf, 0.5 * spacing, spacing, null, (k, p) -> {
                if (k >= 0) {
                    Ring r = Ring.of(list.size(), k, p);
                    if (r != null) {
                        list.add(r);
                    }
                }
            });
        } else if (max > 0) {
            for (var p : MarchingSquares.contours(region.sdf, 0.5 * max)) {
                Ring r = Ring.of(list.size(), 0, p);
                if (r != null) {
                    list.add(r);
                }
            }
        }
        cancel.check();
        RingTree t = new RingTree(region, spacing, list.toArray(new Ring[0]));
        List<Ring> extras = t.ridgeLines(list.size());
        if (!extras.isEmpty()) {
            list.addAll(extras);
            t = new RingTree(region, spacing, list.toArray(new Ring[0]));
        }
        List<Ring> spurs = t.thinSpurs(list.size());
        if (!spurs.isEmpty()) {
            list.addAll(spurs);
            t = new RingTree(region, spacing, list.toArray(new Ring[0]));
        }
        cancel.check();
        t.connect(cancel);
        return t;
    }

    /** Gratlinien (siehe Klassenbeschreibung), nummeriert ab {@code firstId}. */
    private List<Ring> ridgeLines(int firstId) {
        List<Ring> out = new ArrayList<>();
        if (region.sdf.max() < EXTRA_LEVEL * spacing) {
            return out;
        }
        double cut = EXTRA_CUT * spacing;
        MarchingSquares.levels(region.sdf, EXTRA_LEVEL * spacing, spacing, null, (k, p) -> {
            Ring r = k >= 0 ? Ring.of(0, k, p) : null;
            if (r == null) {
                return;
            }
            boolean[] keepV = new boolean[r.n];
            for (int v = 0; v < r.n; v++) {
                keepV[v] = nearestOnLevel(r.xs[v], r.ys[v], k + 1) > cut;
            }
            boolean[] keep = new boolean[r.n];
            boolean all = true;
            double kept = 0;
            for (int v = 0; v < r.n; v++) {
                keep[v] = keepV[v] && keepV[(v + 1) % r.n];
                all &= keep[v];
                kept += keep[v] ? r.cum[v + 1] - r.cum[v] : 0;
            }
            if (kept <= 2 * spacing) {
                return;
            }
            if (all) {
                out.add(r.asExtra(firstId + out.size(), null));
                return;
            }
            splitRuns(r, keep, firstId, out);
        });
        return out;
    }

    /**
     * Dünne Stellen: Mittellinienstücke (Skelett der Fläche), die weiter als
     * {@link #SPUR_COVER} Abstände von jedem Ring entfernt liegen — Striche schmaler als eine
     * Reihe, wo kein Ring bei ½·Abstand existiert, und spitze Zipfel. Jedes solche Stück
     * wird ein Stichweg hin und zurück ({@link Ring#spur}, Niveau 0, Gratlinie), der sich wie
     * jeder Ring in den Baum hängt. Ohne sie blieben dünne Ränder und Ausläufer leer, und
     * der Faden liefe als Verbindung durch sie.
     */
    private List<Ring> thinSpurs(int firstId) {
        List<Ring> out = new ArrayList<>();
        Grid g = region.grid;
        int w = g.w;
        int h = g.h;
        boolean[] free = new boolean[w * h];
        Arrays.fill(free, true);
        boolean any = false;
        for (Ring r : rings) {
            for (int v = 0; v < r.n; v++) {
                int i = g.col(r.xs[v]);
                int j = g.row(r.ys[v]);
                if (r.vertexKept(v) && g.inside(i, j)) {
                    free[j * w + i] = false;
                    any = true;
                }
            }
        }
        float[] dist = any ? Edt.distanceToBackground(free, w, h, false) : null;
        double limit = SPUR_COVER * spacing * g.ppm;
        SkelGraph sg = region.skeletonGraph(SPUR_PRUNE_MM);
        for (SkelGraph.Edge e : sg.edges) {
            Polyline p = e.path;
            int n = p.size();
            int k = 0;
            while (k < n) {
                if (covered(p, k, dist, limit)) {
                    k++;
                    continue;
                }
                int a = k;
                while (k < n && !covered(p, k, dist, limit)) {
                    k++;
                }
                // Ein Punkt mehr an jedem Ende: Der Weg reicht bis in die Nähe der Ringe.
                int from = Math.max(0, a - 1);
                int to = Math.min(n - 1, k);
                Polyline run = new Polyline(to - from + 1);
                for (int q = from; q <= to; q++) {
                    run.add(p.x(q), p.y(q));
                }
                if (run.length() >= SPUR_MIN_MM) {
                    Ring r = Ring.spur(firstId + out.size(), 0, run);
                    if (r != null) {
                        out.add(r);
                    }
                }
            }
        }
        return out;
    }

    private boolean covered(Polyline p, int k, float[] dist, double limit) {
        if (dist == null) {
            return false;
        }
        Grid g = region.grid;
        int i = g.col(p.x(k));
        int j = g.row(p.y(k));
        return !g.inside(i, j) || dist[j * g.w + i] <= limit;
    }

    /**
     * Zerschnittene Gratlinie: Sind alle Lücken kurz (Enden der Nachbarstücke
     * höchstens 2 Abstände auseinander, etwa die beiden Seiten eines Grats zwischen
     * zwei dickeren Stellen), bleibt sie ein Ring mit Lücken. Sonst wird jedes Stück
     * ein eigener Ring ({@link Ring#run}).
     */
    private void splitRuns(Ring r, boolean[] keep, int firstId, List<Ring> out) {
        int n = r.n;
        int first = 0;
        while (keep[first]) {
            first++;
        }
        // Läufe gestickter Kanten ab der ersten Lücke: Start-Punkt und Kantenzahl.
        List<int[]> runs = new ArrayList<>();
        for (int c = 1; c <= n; c++) {
            int v = (first + c) % n;
            if (keep[v] && !keep[(v + n - 1) % n]) {
                int len = 0;
                while (keep[(v + len) % n]) {
                    len++;
                }
                runs.add(new int[]{v, len});
            }
        }
        double close = 2 * spacing;
        boolean shortJumps = true;
        for (int i = 0; i < runs.size(); i++) {
            int[] a = runs.get(i);
            int[] b = runs.get((i + 1) % runs.size());
            int end = (a[0] + a[1]) % n;
            shortJumps &= Math.hypot(r.xs[end] - r.xs[b[0]], r.ys[end] - r.ys[b[0]]) <= close;
        }
        if (shortJumps) {
            out.add(r.asExtra(firstId + out.size(), keep));
            return;
        }
        for (int[] run : runs) {
            double len = 0;
            for (int k = 0; k < run[1]; k++) {
                int v = (run[0] + k) % n;
                len += r.cum[v + 1] - r.cum[v];
            }
            if (len > 2 * spacing) {
                out.add(r.run(firstId + out.size(), run[0], run[1], close));
            }
        }
    }

    /** Abstand von (x, y) zum nächsten Punkt eines Rings auf Niveau {@code level} in den Nachbarzellen (sonst ∞). */
    private double nearestOnLevel(double x, double y, int level) {
        int cx = cellCol(x);
        int cy = cellRow(y);
        double best = Double.POSITIVE_INFINITY;
        for (int j = Math.max(0, cy - 1); j <= Math.min(hrows - 1, cy + 1); j++) {
            for (int i = Math.max(0, cx - 1); i <= Math.min(hcols - 1, cx + 1); i++) {
                for (int e = cellFrom(i, j), end = cellTo(i, j); e < end; e++) {
                    Ring o = rings[entRing[e]];
                    if (o.level == level && !o.extra) {
                        int v = entVert[e];
                        best = Math.min(best, Math.hypot(o.xs[v] - x, o.ys[v] - y));
                    }
                }
            }
        }
        return best;
    }

    int ringCount() {
        return rings.length;
    }

    int travelEdgeCount() {
        return travelEdges;
    }

    // ------------------------------------------------------------------ Punkt-Raster

    int cellCol(double x) {
        int c = (int) Math.floor((x - hx0) / cell);
        return c < 0 ? 0 : Math.min(hcols - 1, c);
    }

    int cellRow(double y) {
        int c = (int) Math.floor((y - hy0) / cell);
        return c < 0 ? 0 : Math.min(hrows - 1, c);
    }

    private int cellIndex(double x, double y) {
        return cellRow(y) * hcols + cellCol(x);
    }

    int cols() {
        return hcols;
    }

    int rows() {
        return hrows;
    }

    /** Einträge der Zelle (cx, cy): [cellFrom, cellTo). */
    int cellFrom(int cx, int cy) {
        return cellStart[cy * hcols + cx];
    }

    int cellTo(int cx, int cy) {
        return cellStart[cy * hcols + cx + 1];
    }

    /**
     * Bogenposition des Punkts auf {@code ring}, der (x, y) am nächsten liegt. Sucht
     * erst in den Nachbarzellen; liegt dort nichts näher als eine Zelle, alle Kanten.
     */
    double nearestArc(Ring ring, double x, double y) {
        int cx = cellCol(x);
        int cy = cellRow(y);
        double best = Double.MAX_VALUE;
        double arc = 0;
        for (int j = Math.max(0, cy - 1); j <= Math.min(hrows - 1, cy + 1); j++) {
            for (int i = Math.max(0, cx - 1); i <= Math.min(hcols - 1, cx + 1); i++) {
                for (int e = cellFrom(i, j), end = cellTo(i, j); e < end; e++) {
                    if (entRing[e] != ring.id) {
                        continue;
                    }
                    int v = entVert[e];
                    for (int s = v - 1; s <= v; s++) {
                        int a = Math.floorMod(s, ring.n);
                        int b = (a + 1) % ring.n;
                        double dx = ring.xs[b] - ring.xs[a];
                        double dy = ring.ys[b] - ring.ys[a];
                        double l2 = dx * dx + dy * dy;
                        double t = l2 > 0 ? ((x - ring.xs[a]) * dx + (y - ring.ys[a]) * dy) / l2 : 0;
                        t = t < 0 ? 0 : Math.min(1, t);
                        double px = ring.xs[a] + t * dx - x;
                        double py = ring.ys[a] + t * dy - y;
                        double d = px * px + py * py;
                        if (d < best) {
                            best = d;
                            arc = ring.cum[a] + t * (ring.cum[a + 1] - ring.cum[a]);
                        }
                    }
                }
            }
        }
        if (best > 0.81 * cell * cell) {
            return ring.nearestArc(x, y);
        }
        return ring.wrap(arc);
    }

    /** Ring mit dem Punkt, der (x, y) am nächsten liegt; −1 ohne Ringe. */
    int nearestRing(double x, double y) {
        if (rings.length == 0) {
            return -1;
        }
        int cx = cellCol(x);
        int cy = cellRow(y);
        int best = -1;
        double bestD = Double.MAX_VALUE;
        int maxR = Math.max(hcols, hrows);
        for (int r = 0; r <= maxR; r++) {
            for (int j = cy - r; j <= cy + r; j++) {
                if (j < 0 || j >= hrows) {
                    continue;
                }
                boolean edgeRow = j == cy - r || j == cy + r;
                for (int i = cx - r; i <= cx + r; i += edgeRow ? 1 : 2 * r) {
                    if (i < 0 || i >= hcols) {
                        if (r == 0) {
                            break;
                        }
                        continue;
                    }
                    for (int e = cellFrom(i, j), end = cellTo(i, j); e < end; e++) {
                        Ring ring = rings[entRing[e]];
                        int v = entVert[e];
                        double d = Math.hypot(ring.xs[v] - x, ring.ys[v] - y);
                        if (d < bestD || (d == bestD && ring.id < best)) {
                            bestD = d;
                            best = ring.id;
                        }
                    }
                    if (r == 0) {
                        break;
                    }
                }
            }
            if (best >= 0 && bestD <= r * cell) {
                break;
            }
        }
        return best;
    }

    /**
     * Laufen a und b nebeneinander her? Höchstens max(4 Abstände, 10 %) der Länge
     * jedes Rings darf weiter als {@link #FAR} Abstände vom anderen liegen — spitze
     * Ecken ja, verschwindende Zacken und Zinken nein.
     */
    boolean parallel(Ring a, Ring b) {
        return farLength(a, b) <= Math.max(4 * spacing, 0.1 * a.len)
                && farLength(b, a) <= Math.max(4 * spacing, 0.1 * b.len);
    }

    /** Länge der Teile von a, die weiter als {@link #FAR} Abstände von b liegen (über die Punkte gezählt). */
    private double farLength(Ring a, Ring b) {
        double far2 = Math.pow(FAR * spacing, 2);
        double sum = 0;
        for (int v = 0; v < a.n; v++) {
            double x = a.xs[v];
            double y = a.ys[v];
            int cx = cellCol(x);
            int cy = cellRow(y);
            boolean near = false;
            for (int j = Math.max(0, cy - 1); j <= Math.min(hrows - 1, cy + 1) && !near; j++) {
                for (int i = Math.max(0, cx - 1); i <= Math.min(hcols - 1, cx + 1) && !near; i++) {
                    for (int e = cellFrom(i, j), end = cellTo(i, j); e < end; e++) {
                        if (entRing[e] == b.id) {
                            int u = entVert[e];
                            double dx = b.xs[u] - x;
                            double dy = b.ys[u] - y;
                            if (dx * dx + dy * dy <= far2) {
                                near = true;
                                break;
                            }
                        }
                    }
                }
            }
            if (!near) {
                sum += 0.5 * (a.cum[v + 1] - a.cum[v]) + 0.5 * (a.cum[v == 0 ? a.n : v] - a.cum[v == 0 ? a.n - 1 : v - 1]);
            }
        }
        return sum;
    }

    // ------------------------------------------------------------------ Graph und Baum

    /** Kanten sammeln, Teile verbinden, minimalen Spannbaum wählen. */
    private void connect(Cancel cancel) {
        int nr = rings.length;
        EdgeList all = new EdgeList();
        double near = NEAR * spacing;
        double far = FAR * spacing;
        double far2 = far * far;
        double[] bestD = new double[nr];
        int[] bestVi = new int[nr];
        int[] bestVj = new int[nr];
        Arrays.fill(bestD, Double.MAX_VALUE);
        int[] touched = new int[nr];
        for (Ring ri : rings) {
            if (ri.hasGaps()) {
                continue;
            }
            int nt = 0;
            for (int vi = 0; vi < ri.n; vi++) {
                double x = ri.xs[vi];
                double y = ri.ys[vi];
                int cx = cellCol(x);
                int cy = cellRow(y);
                for (int j = Math.max(0, cy - 1); j <= Math.min(hrows - 1, cy + 1); j++) {
                    for (int i = Math.max(0, cx - 1); i <= Math.min(hcols - 1, cx + 1); i++) {
                        for (int e = cellFrom(i, j), end = cellTo(i, j); e < end; e++) {
                            int rj = entRing[e];
                            Ring o = rings[rj];
                            if (rj == ri.id || !related(ri, o)) {
                                continue;
                            }
                            int vj = entVert[e];
                            double dx = o.xs[vj] - x;
                            double dy = o.ys[vj] - y;
                            double d2 = dx * dx + dy * dy;
                            if (d2 <= far2 && d2 < bestD[rj]) {
                                if (bestD[rj] == Double.MAX_VALUE) {
                                    touched[nt++] = rj;
                                }
                                bestD[rj] = d2;
                                bestVi[rj] = vi;
                                bestVj[rj] = vj;
                            }
                        }
                    }
                }
            }
            Arrays.sort(touched, 0, nt);
            for (int t = 0; t < nt; t++) {
                int rj = touched[t];
                double d = Math.sqrt(bestD[rj]);
                boolean same = rings[rj].level == ri.level && rings[rj].extra == ri.extra;
                double wgt = same ? d + SAME_PENALTY : d <= near ? d : d + FAR_PENALTY;
                all.add(ri.id, bestVi[rj], rj, bestVj[rj], same ? SAME : LEVEL, wgt);
                bestD[rj] = Double.MAX_VALUE;
            }
            cancel.check();
        }
        UnionFind uf = new UnionFind(Math.max(1, nr));
        for (int e = 0; e < all.size; e++) {
            uf.union(all.a[e], all.b[e]);
        }
        if (parts(uf) > 1) {
            addTravelEdges(uf, all, cancel);
        }
        int[] chosen = Mst.kruskal(nr, Arrays.copyOf(all.a, all.size), Arrays.copyOf(all.b, all.size),
                Arrays.copyOf(all.w, all.size));
        int m = chosen.length;
        eA = new int[m];
        eB = new int[m];
        eVa = new int[m];
        eVb = new int[m];
        eType = new byte[m];
        ePath = new Polyline[m];
        for (int k = 0; k < m; k++) {
            int e = chosen[k];
            eA[k] = all.a[e];
            eB[k] = all.b[e];
            eVa[k] = all.va[e];
            eVb[k] = all.vb[e];
            eType[k] = all.type[e];
            if (eType[k] == TRAVEL) {
                travelEdges++;
                ePath[k] = way(all.pa[e], all.pb[e], rings[eA[k]], eVa[k], rings[eB[k]], eVb[k]);
            }
        }
        travelPred = null;
        attachCutLines();
    }

    /**
     * Darf zwischen a und b eine Kante liegen? Ringe: Nachbarniveau (von innen
     * gesucht) oder gleiches Niveau. Ganze Gratlinien: zu Ringen ihres Niveaus k und
     * k+1 und zu Gratlinien gleichen Niveaus. Zerschnittene Gratlinien nie.
     */
    private static boolean related(Ring a, Ring b) {
        if (b.hasGaps()) {
            return false;
        }
        if (!a.extra) {
            return !b.extra && (b.level == a.level - 1 || (b.level == a.level && b.id > a.id));
        }
        return b.extra ? b.level == a.level && b.id > a.id : b.level == a.level || b.level == a.level + 1;
    }

    /** Anzahl getrennter Teile unter den Ringen ohne Lücken. */
    private int parts(UnionFind uf) {
        int count = 0;
        boolean[] seen = new boolean[rings.length];
        for (Ring r : rings) {
            int root = uf.find(r.id);
            if (!r.hasGaps() && !seen[root]) {
                seen[root] = true;
                count++;
            }
        }
        return count;
    }

    /** Zerschnittene Gratlinien als Blätter an den nächsten Ring ihres Niveaus hängen. */
    private void attachCutLines() {
        EdgeList add = new EdgeList();
        for (Ring x : rings) {
            if (!x.hasGaps()) {
                continue;
            }
            int bestRing = -1;
            int bestV = 0;
            int bestXv = 0;
            double bestD = Double.MAX_VALUE;
            for (int v = 0; v < x.n; v++) {
                if (!x.vertexKept(v)) {
                    continue;
                }
                int cx = cellCol(x.xs[v]);
                int cy = cellRow(x.ys[v]);
                for (int j = Math.max(0, cy - 1); j <= Math.min(hrows - 1, cy + 1); j++) {
                    for (int i = Math.max(0, cx - 1); i <= Math.min(hcols - 1, cx + 1); i++) {
                        for (int e = cellFrom(i, j), end = cellTo(i, j); e < end; e++) {
                            Ring o = rings[entRing[e]];
                            if (o.extra || o.level != x.level) {
                                continue;
                            }
                            int ov = entVert[e];
                            double d = Math.hypot(o.xs[ov] - x.xs[v], o.ys[ov] - x.ys[v]);
                            if (d < bestD) {
                                bestD = d;
                                bestRing = o.id;
                                bestV = ov;
                                bestXv = v;
                            }
                        }
                    }
                }
            }
            if (bestRing >= 0) {
                add.add(bestRing, bestV, x.id, bestXv, LEVEL, bestD);
            }
        }
        int m = eA.length;
        eA = Arrays.copyOf(eA, m + add.size);
        eB = Arrays.copyOf(eB, m + add.size);
        eVa = Arrays.copyOf(eVa, m + add.size);
        eVb = Arrays.copyOf(eVb, m + add.size);
        eType = Arrays.copyOf(eType, m + add.size);
        ePath = Arrays.copyOf(ePath, m + add.size);
        for (int k = 0; k < add.size; k++) {
            eA[m + k] = add.a[k];
            eB[m + k] = add.b[k];
            eVa[m + k] = add.va[k];
            eVb[m + k] = add.vb[k];
            eType[m + k] = LEVEL;
        }
    }

    /**
     * Verbindet getrennte Teile des Ringgraphen: Mehrquellen-Dijkstra über die
     * Pixel der Fläche von allen Ringpunkten aus; wo sich zwei Teile berühren,
     * entsteht eine Kandidatenkante mit der geodätischen Länge. Der Spannbaum nimmt
     * davon nur die nötigen, kürzesten.
     */
    private void addTravelEdges(UnionFind uf, EdgeList all, Cancel cancel) {
        Grid g = region.grid;
        int w = g.w;
        int h = g.h;
        float[] dist = new float[w * h];
        Arrays.fill(dist, Float.POSITIVE_INFINITY);
        int[] srcRing = new int[w * h];
        int[] srcVert = new int[w * h];
        int[] pred = new int[w * h];
        Arrays.fill(pred, -1);
        travelPred = pred;
        LongHeap heap = new LongHeap();
        for (Ring r : rings) {
            if (r.hasGaps()) {
                continue;
            }
            for (int v = 0; v < r.n; v++) {
                int i = g.col(r.xs[v]);
                int j = g.row(r.ys[v]);
                if (!g.inside(i, j)) {
                    continue;
                }
                int p = j * w + i;
                if (dist[p] > 0) {
                    dist[p] = 0;
                    srcRing[p] = r.id;
                    srcVert[p] = v;
                    heap.push(0f, p);
                }
            }
        }
        boolean[] mask = region.mask;
        final float diag = (float) Math.sqrt(2);
        int steps = 0;
        while (!heap.isEmpty()) {
            long top = heap.pop();
            int p = (int) top;
            float d = Float.intBitsToFloat((int) (top >>> 32));
            if (d > dist[p]) {
                continue;
            }
            if ((++steps & 0xFFFF) == 0) {
                cancel.check();
            }
            int pi = p % w;
            int pj = p / w;
            for (int dj = -1; dj <= 1; dj++) {
                for (int di = -1; di <= 1; di++) {
                    int qi = pi + di;
                    int qj = pj + dj;
                    if ((di | dj) == 0 || qi < 0 || qj < 0 || qi >= w || qj >= h) {
                        continue;
                    }
                    int q = qj * w + qi;
                    if (!mask[q]) {
                        continue;
                    }
                    float nd = d + (di != 0 && dj != 0 ? diag : 1f);
                    if (nd < dist[q]) {
                        dist[q] = nd;
                        srcRing[q] = srcRing[p];
                        srcVert[q] = srcVert[p];
                        pred[q] = p;
                        heap.push(nd, q);
                    }
                }
            }
        }
        Map<Long, Integer> pairs = new HashMap<>();
        EdgeList cand = new EdgeList();
        int[][] nb = {{1, 0}, {0, 1}, {1, 1}, {-1, 1}};
        for (int pj = 0; pj < h; pj++) {
            for (int pi = 0; pi < w; pi++) {
                int p = pj * w + pi;
                if (dist[p] == Float.POSITIVE_INFINITY) {
                    continue;
                }
                int cp = uf.find(srcRing[p]);
                for (int[] o : nb) {
                    int qi = pi + o[0];
                    int qj = pj + o[1];
                    if (qi < 0 || qi >= w || qj >= h) {
                        continue;
                    }
                    int q = qj * w + qi;
                    if (dist[q] == Float.POSITIVE_INFINITY) {
                        continue;
                    }
                    int cq = uf.find(srcRing[q]);
                    if (cp == cq) {
                        continue;
                    }
                    double c = (dist[p] + dist[q] + (o[0] != 0 && o[1] != 0 ? diag : 1f)) * g.mmPerPx();
                    long key = ((long) Math.min(cp, cq) << 32) | Math.max(cp, cq);
                    Integer k = pairs.get(key);
                    if (k == null) {
                        pairs.put(key, cand.size);
                        cand.add(srcRing[p], srcVert[p], srcRing[q], srcVert[q], TRAVEL, TRAVEL_PENALTY + c);
                        cand.pixels(cand.size - 1, p, q);
                    } else if (TRAVEL_PENALTY + c < cand.w[k]) {
                        cand.set(k, srcRing[p], srcVert[p], srcRing[q], srcVert[q], TRAVEL_PENALTY + c);
                        cand.pixels(k, p, q);
                    }
                }
            }
        }
        for (int e = 0; e < cand.size; e++) {
            all.add(cand.a[e], cand.va[e], cand.b[e], cand.vb[e], TRAVEL, cand.w[e]);
            all.pixels(all.size - 1, cand.pa[e], cand.pb[e]);
        }
    }

    /**
     * Weg eines Verbindungswegs durch die Fläche: vom Punkt va auf Ring a über die Pixel
     * der Suche bis zum Treffpunkt pa|pb und weiter zum Punkt vb auf Ring b. Er bleibt in
     * der Fläche — die Engstelle, die er durchquert, wird mit ihm gestickt.
     */
    private Polyline way(int pa, int pb, Ring a, int va, Ring b, int vb) {
        Grid g = region.grid;
        int[] pred = travelPred;
        List<Integer> left = new ArrayList<>();
        for (int x = pa; x >= 0; x = pred[x]) {
            left.add(x);
        }
        Polyline out = new Polyline(left.size() + 8);
        out.add(a.xs[va], a.ys[va]);
        for (int k = left.size() - 1; k >= 0; k--) {
            int x = left.get(k);
            addDistinct(out, g.cx(x % g.w), g.cy(x / g.w));
        }
        for (int x = pb; x >= 0; x = pred[x]) {
            addDistinct(out, g.cx(x % g.w), g.cy(x / g.w));
        }
        addDistinct(out, b.xs[vb], b.ys[vb]);
        return out;
    }

    private static void addDistinct(Polyline p, double x, double y) {
        if (p.isEmpty() || Math.abs(p.lastX() - x) > 1e-9 || Math.abs(p.lastY() - y) > 1e-9) {
            p.add(x, y);
        }
    }

    /**
     * Weg des Verbindungswegs von den Eltern zu {@code child} ({@link #isTravel}), als
     * neuer Linienzug; null, wenn die Kante keinen hat.
     */
    Polyline travelPath(int child) {
        int e = parentEdge[child];
        if (ePath[e] == null) {
            return null;
        }
        Polyline p = ePath[e].copy();
        if (eA[e] == child) {
            p.reverse();
        }
        return p;
    }

    /**
     * Wurzelt den Baum in {@code root}. Liegen Ringe in Teilen, die auch geodätisch
     * nicht erreichbar waren (sollte bei einer zusammenhängenden Fläche nicht
     * vorkommen), bleiben sie ohne Eltern und werden nicht besucht.
     */
    void rootAt(int root) {
        int nr = rings.length;
        int[] parent = new int[nr];
        parentEdge = new int[nr];
        Arrays.fill(parent, -2);
        Arrays.fill(parentEdge, -1);
        int[] deg = new int[nr];
        for (int e = 0; e < eA.length; e++) {
            deg[eA[e]]++;
            deg[eB[e]]++;
        }
        int[][] adj = new int[nr][];
        for (int r = 0; r < nr; r++) {
            adj[r] = new int[deg[r]];
        }
        int[] fill = new int[nr];
        for (int e = 0; e < eA.length; e++) {
            adj[eA[e]][fill[eA[e]]++] = e;
            adj[eB[e]][fill[eB[e]]++] = e;
        }
        children = new int[nr][];
        int[] queue = new int[nr];
        int head = 0;
        int tail = 0;
        parent[root] = -1;
        queue[tail++] = root;
        while (head < tail) {
            int r = queue[head++];
            int nc = 0;
            int[] kids = new int[adj[r].length];
            for (int e : adj[r]) {
                int o = eA[e] == r ? eB[e] : eA[e];
                if (parent[o] == -2) {
                    parent[o] = r;
                    parentEdge[o] = e;
                    kids[nc++] = o;
                    queue[tail++] = o;
                }
            }
            children[r] = Arrays.copyOf(kids, nc);
        }
        for (int r = 0; r < nr; r++) {
            if (children[r] == null) {
                children[r] = new int[0];
            }
        }
    }

    int[] children(int ring) {
        return children[ring];
    }

    /** Ist die Kante von den Eltern zu {@code child} ein Verbindungsweg (kein Ringabstand)? */
    boolean isTravel(int child) {
        return eType[parentEdge[child]] == TRAVEL;
    }

    /** Punktindex auf {@code child} an der Kante zu seinen Eltern. */
    int vertexOnChild(int child) {
        int e = parentEdge[child];
        return eA[e] == child ? eVa[e] : eVb[e];
    }

    /** Punktindex auf den Eltern an der Kante zu {@code child}. */
    int vertexOnParent(int child) {
        int e = parentEdge[child];
        return eA[e] == child ? eVb[e] : eVa[e];
    }

    /** Kantenliste mit wachsenden Feldern. */
    private static final class EdgeList {
        int[] a = new int[64];
        int[] va = new int[64];
        int[] b = new int[64];
        int[] vb = new int[64];
        byte[] type = new byte[64];
        double[] w = new double[64];
        /** Treppunkt der Verbindungswege: Pixel auf der Seite von a und von b (sonst −1). */
        int[] pa = new int[64];
        int[] pb = new int[64];
        int size;

        void add(int ra, int pa, int rb, int pb, byte t, double weight) {
            if (size == a.length) {
                int c = size * 2;
                a = Arrays.copyOf(a, c);
                va = Arrays.copyOf(va, c);
                b = Arrays.copyOf(b, c);
                vb = Arrays.copyOf(vb, c);
                type = Arrays.copyOf(type, c);
                w = Arrays.copyOf(w, c);
                this.pa = Arrays.copyOf(this.pa, c);
                this.pb = Arrays.copyOf(this.pb, c);
            }
            this.pa[size] = -1;
            this.pb[size] = -1;
            type[size] = t;
            set(size++, ra, pa, rb, pb, weight);
        }

        void pixels(int k, int pixA, int pixB) {
            pa[k] = pixA;
            pb[k] = pixB;
        }

        void set(int k, int ra, int pa, int rb, int pb, double weight) {
            a[k] = ra;
            va[k] = pa;
            b[k] = rb;
            vb[k] = pb;
            w[k] = weight;
        }
    }

    /** Minimum-Heap auf {@code long}: obere 32 Bit = nichtnegativer float-Schlüssel, untere = Pixel. */
    private static final class LongHeap {
        private long[] h = new long[1024];
        private int n;

        boolean isEmpty() {
            return n == 0;
        }

        void push(float key, int value) {
            if (n == h.length) {
                h = Arrays.copyOf(h, n * 2);
            }
            long x = ((long) Float.floatToIntBits(key) << 32) | (value & 0xFFFFFFFFL);
            int i = n++;
            while (i > 0) {
                int p = (i - 1) >>> 1;
                if (h[p] <= x) {
                    break;
                }
                h[i] = h[p];
                i = p;
            }
            h[i] = x;
        }

        long pop() {
            long top = h[0];
            long x = h[--n];
            int i = 0;
            while (true) {
                int c = 2 * i + 1;
                if (c >= n) {
                    break;
                }
                if (c + 1 < n && h[c + 1] < h[c]) {
                    c++;
                }
                if (h[c] >= x) {
                    break;
                }
                h[i] = h[c];
                i = c;
            }
            h[i] = x;
            return top;
        }
    }
}
