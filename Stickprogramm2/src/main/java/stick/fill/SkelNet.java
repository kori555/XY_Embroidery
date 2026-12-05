package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.SkelGraph;
import stick.route.UnionFind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Das Mittelliniennetz einer Fläche: Knoten (Enden, Verzweigungen) und Kanten als
 * Linienzüge in mm, jede Kante von ihrem Knoten {@code a} zu ihrem Knoten {@code b}
 * (Schleifen: {@code a == b}, erster und letzter Punkt gleich).
 *
 * <p>{@link #of} baut es aus dem Pixelskelett ({@link SkelGraph}) und bereitet es
 * zum Sticken auf, jeweils weil das rohe Skelett sonst sichtbar falsch näht:</p>
 * <ul>
 *   <li>Sporne kappen (Skelett-Artefakte an Ecken und Enden);</li>
 *   <li>dicht beieinanderliegende Verzweigungen und flache Kreuzungen zu einem
 *       Knoten zusammenlegen — zwei sich kreuzende Striche ergeben im Skelett oft zwei
 *       Gabeln mit einem Steg, für den geraden Durchstich müssen alle vier Arme an
 *       einem Knoten hängen;</li>
 *   <li>Verzweigungen auf die Gerade ihrer geraden Armpaare rücken (sonst Delle im
 *       Balken eines T);</li>
 *   <li>freie Enden bis kurz vor das Strichende verlängern (das Skelett endet eine
 *       halbe Strichbreite zu früh);</li>
 *   <li>jede Kante glätten und vereinfachen (die Pixeltreppe ergäbe zackige Stiche);</li>
 *   <li>Mini-Schleifen um Nadelstichlöcher entfernen und Kanten unter dem
 *       Mindeststich zusammenziehen.</li>
 * </ul>
 *
 * <p>{@link #stitched} ersetzt jede Kante durch ihre Laufstich-Einstiche. Beide
 * Formen teilen sich die Knotenstruktur; {@link #split} und {@link #components}
 * arbeiten auf beiden.</p>
 */
final class SkelNet {

    /** Zwei Verzweigungen, deren Verbindung höchstens so lang ist (mindestens), werden ein Knoten. */
    private static final double JOIN_MIN_MM = 0.3;
    /** … bzw. höchstens so viele Strichbreiten am Knoten. */
    private static final double JOIN_WIDTHS = 1.0;
    /** Flache Kreuzungen werden bis zu dieser Steglänge (in Strichbreiten) erkannt. */
    private static final double CROSS_MAX_WIDTHS = 8;
    /** Kürzere Schleifen an einem Knoten mit weiteren Kanten fallen weg. */
    private static final double LOOP_MIN_MM = 1.0;
    /** Arme einer Verzweigung werden frühestens so weit vom Knoten gemessen … */
    private static final double RELAX_MIN_MM = 0.3;
    /** … und höchstens auf diesem Anteil ihrer Länge gekürzt. */
    private static final double RELAX_MAX_SHARE = 0.4;
    /** Über diese Länge wird die Richtung eines Arms beim Zurechtrücken gemessen. */
    private static final double RELAX_DIR_MM = 1.0;
    /** Zwei Arme setzen sich gerade fort, wenn ihre Richtungen so entgegengesetzt sind (cos ≤ −0,8). */
    private static final double RELAX_STRAIGHT = 0.8;
    /** Eine zurechtgerückte Verzweigung muss mindestens so tief im Strich liegen (mm, sdf). */
    private static final double JUNCTION_INSIDE_MM = 0.0;
    /** Dämpfung zur alten Knotenlage hin (macht das Gleichungssystem bei nur einer Geraden lösbar). */
    private static final double RELAX_DAMPING = 1e-3;
    /** Prüfabstand der neuen Anschlusssehnen einer zurechtgerückten Verzweigung (mm). */
    private static final double CHORD_STEP_MM = 0.05;
    /** Halbe Fadenbreite: So weit innen muss ein verlängertes Ende noch liegen. */
    private static final double THREAD_HALF_MM = 0.2;
    /** Schrittweite beim Verlängern freier Enden. */
    private static final double EXTEND_STEP_MM = 0.05;
    /** Über diese Bogenlänge wird die Richtung eines freien Endes gemessen. */
    private static final double END_DIR_MM = 0.5;
    /** Abtastabstand zum Glätten. */
    private static final double SMOOTH_STEP_MM = 0.1;
    /** Halbe Fensterbreite des gleitenden Mittels (zwei Durchgänge ≈ Dreiecksfenster ±0,5 mm). */
    private static final double SMOOTH_HALF_MM = 0.25;
    /** Toleranz der Vereinfachung nach dem Glätten. */
    private static final double SIMPLIFY_MM = 0.05;

    int nodes;
    double[] nodeX;
    double[] nodeY;
    final List<Polyline> edges = new ArrayList<>();
    int[] edgeA = new int[8];
    int[] edgeB = new int[8];

    private SkelNet(int nodeCapacity) {
        nodeX = new double[Math.max(4, nodeCapacity)];
        nodeY = new double[nodeX.length];
    }

    /**
     * Mittelliniennetz der Fläche.
     *
     * @param pruneMm   Endkanten (Sporne) kürzer als dies fallen weg
     * @param minEdgeMm kürzere Kanten werden zu einem Knoten zusammengezogen (Mindeststich)
     */
    static SkelNet of(Region r, double pruneMm, double minEdgeMm) {
        SkelGraph sg = r.skeletonGraph(pruneMm);
        double[] width = new double[sg.nodes.size()];
        SkelNet net = join(sg, width);
        net.relaxJunctions(width, r);
        net.extendEnds(r);
        net.smoothEdges();
        net.dropShortLoops();
        return net.contractShortEdges(minEdgeMm);
    }

    int edgeCount() {
        return edges.size();
    }

    double length(int e) {
        return edges.get(e).length();
    }

    double totalLength() {
        double s = 0;
        for (Polyline p : edges) {
            s += p.length();
        }
        return s;
    }

    int addNode(double x, double y) {
        if (nodes == nodeX.length) {
            nodeX = Arrays.copyOf(nodeX, nodes * 2);
            nodeY = Arrays.copyOf(nodeY, nodes * 2);
        }
        nodeX[nodes] = x;
        nodeY[nodes] = y;
        return nodes++;
    }

    void addEdge(int a, int b, Polyline p) {
        int e = edges.size();
        if (e == edgeA.length) {
            edgeA = Arrays.copyOf(edgeA, e * 2);
            edgeB = Arrays.copyOf(edgeB, e * 2);
        }
        edgeA[e] = a;
        edgeB[e] = b;
        edges.add(p);
    }

    /**
     * Übernimmt den gekappten Skelettgraphen und legt dabei Verzweigungen zusammen,
     * die nur ein kurzer Stummel trennt (kürzeste zuerst; ein Knotenhaufen wächst
     * nur, solange seine Schwerpunkte nah beieinanderliegen, damit ein wirres
     * Skelett nicht zu einem Punkt zusammenfällt). Längere Stummel werden nur
     * zusammengezogen, wenn sie eine flache Kreuzung sind ({@link #isCrossing}).
     * Die zusammengezogenen Kanten fallen weg, die übrigen enden im Schwerpunkt
     * ihres Haufens.
     *
     * @param width erhält je neuem Knoten die größte Strichbreite seiner Mitglieder
     */
    private static SkelNet join(SkelGraph sg, double[] width) {
        int n = sg.nodes.size();
        UnionFind uf = new UnionFind(n);
        double[] sx = new double[n];
        double[] sy = new double[n];
        int[] cnt = new int[n];
        for (SkelGraph.Node v : sg.nodes) {
            sx[v.index] = v.x;
            sy[v.index] = v.y;
            cnt[v.index] = 1;
        }
        boolean[] joined = new boolean[sg.edges.size()];
        List<SkelGraph.Edge> order = new ArrayList<>(sg.edges);
        order.sort((p, q) -> p.lengthMm != q.lengthMm ? Double.compare(p.lengthMm, q.lengthMm)
                : Integer.compare(p.index, q.index));
        for (SkelGraph.Edge e : order) {
            if (e.isLoop() || e.a.degree() < 3 || e.b.degree() < 3) {
                continue;
            }
            double limit = Math.max(JOIN_MIN_MM, JOIN_WIDTHS * Math.max(e.a.widthMm, e.b.widthMm));
            if (e.lengthMm > limit && isCrossing(e)) {
                limit = e.lengthMm + limit;
            }
            int ra = uf.find(e.a.index);
            int rb = uf.find(e.b.index);
            if (e.lengthMm > limit || ra == rb
                    || Geo.dist(sx[ra] / cnt[ra], sy[ra] / cnt[ra], sx[rb] / cnt[rb], sy[rb] / cnt[rb]) > limit) {
                continue;
            }
            uf.union(ra, rb);
            joined[e.index] = true;
            int root = uf.find(ra);
            int other = root == ra ? rb : ra;
            sx[root] += sx[other];
            sy[root] += sy[other];
            cnt[root] += cnt[other];
        }
        SkelNet net = new SkelNet(uf.sets());
        int[] id = new int[n];
        Arrays.fill(id, -1);
        for (int v = 0; v < n; v++) {
            int root = uf.find(v);
            if (id[root] < 0) {
                id[root] = net.addNode(sx[root] / cnt[root], sy[root] / cnt[root]);
            }
            id[v] = id[root];
            width[id[v]] = Math.max(width[id[v]], sg.nodes.get(v).widthMm);
        }
        for (SkelGraph.Edge e : sg.edges) {
            int a = id[e.a.index];
            int b = id[e.b.index];
            if (joined[e.index]) {
                continue;
            }
            Polyline p = e.path.copy();
            p.set(0, net.nodeX[a], net.nodeY[a]);
            p.set(p.size() - 1, net.nodeX[b], net.nodeY[b]);
            net.addEdge(a, b, p);
        }
        return net;
    }

    /**
     * Ist der Stummel e zwischen zwei Dreifach-Verzweigungen die Mitte einer flachen
     * Kreuzung? Zwei Striche, die sich unter spitzem Winkel kreuzen, verschmelzen auf
     * einer Strecke von etwa Strichbreite / tan(Winkel/2) — das Skelett macht daraus
     * ein „H": zwei Gabeln mit einem Steg. Kreuzung heißt: Je ein Arm jeder Gabel
     * setzt den anderen geradlinig fort (entgegengesetzte Richtung, und die Gerade
     * des einen trifft den anderen bis auf eine Strichbreite), und das für beide
     * Paare. Eine Leiter (zwei parallele Holme mit Sprosse) besteht den seitlichen
     * Test nicht.
     */
    private static boolean isCrossing(SkelGraph.Edge e) {
        double w = Math.max(e.a.widthMm, e.b.widthMm);
        if (e.a.degree() != 3 || e.b.degree() != 3 || e.lengthMm > CROSS_MAX_WIDTHS * w) {
            return false;
        }
        double[] a = armsBeside(e, e.a, w);
        double[] b = armsBeside(e, e.b, w);
        if (a == null || b == null) {
            return false;
        }
        return (continues(a, 0, b, 0, w) && continues(a, 4, b, 4, w))
                || (continues(a, 0, b, 4, w) && continues(a, 4, b, 0, w));
    }

    /**
     * Die beiden anderen Arme am Knoten n (außer e): je {x, y, dx, dy} — Punkt ab
     * etwa einer Strichbreite Abstand und Richtung vom Knoten weg; null bei Schleifen.
     */
    private static double[] armsBeside(SkelGraph.Edge e, SkelGraph.Node n, double w) {
        double[] out = new double[8];
        int k = 0;
        double[] q = new double[2];
        for (SkelGraph.Edge f : n.edges) {
            if (f == e) {
                continue;
            }
            if (f.isLoop()) {
                return null;
            }
            Polyline p = f.path;
            double[] cum = Geo.arcLengths(p);
            double total = cum[cum.length - 1];
            double s0 = Math.min(w, RELAX_MAX_SHARE * total);
            double s1 = Math.min(total, s0 + RELAX_DIR_MM);
            boolean fromB = f.b == n;
            Geo.pointAt(p, cum, fromB ? total - s0 : s0, q);
            out[k] = q[0];
            out[k + 1] = q[1];
            Geo.pointAt(p, cum, fromB ? total - s1 : s1, q);
            double len = Math.hypot(q[0] - out[k], q[1] - out[k + 1]);
            if (len < 1e-9) {
                return null;
            }
            out[k + 2] = (q[0] - out[k]) / len;
            out[k + 3] = (q[1] - out[k + 1]) / len;
            k += 4;
        }
        return k == 8 ? out : null;
    }

    /** Setzt Arm j von b den Arm i von a geradlinig fort (bis auf die seitliche Toleranz w)? */
    private static boolean continues(double[] a, int i, double[] b, int j, double w) {
        double dot = a[i + 2] * b[j + 2] + a[i + 3] * b[j + 3];
        double lateral = Math.abs((b[j] - a[i]) * a[i + 3] - (b[j + 1] - a[i + 1]) * a[i + 2]);
        return dot <= -RELAX_STRAIGHT && lateral <= w;
    }

    /**
     * Rückt jede Verzweigung auf die Gerade ihrer geradesten Armpaare. Das Skelett
     * legt Verzweigungspixel in den Schwerpunkt des Zwickels — bei einem T etwa eine
     * halbe Strichbreite unter den Balken, und der Balken bekäme dort eine Delle.
     * Gemessen wird jeder Arm erst ab etwa einer Strichbreite Abstand, wo das
     * Skelett wieder mittig liegt; näher liegende Stützpunkte der Arme fallen weg
     * (das Glätten verbindet danach knickfrei). Mehrere gerade Paare (Kreuzung):
     * Schnittpunkt im Sinne kleinster Quadrate. Läge er außerhalb der Fläche oder liefe
     * eine der neuen Anschlusssehnen über den Stoff, bleibt die Verzweigung, wo sie ist.
     */
    private void relaxJunctions(double[] width, Region r) {
        int m = edges.size();
        int[] deg = new int[nodes];
        for (int e = 0; e < m; e++) {
            deg[edgeA[e]]++;
            deg[edgeB[e]]++;
        }
        List<List<Integer>> ends = new ArrayList<>(nodes);
        for (int v = 0; v < nodes; v++) {
            ends.add(new ArrayList<>(deg[v]));
        }
        for (int e = 0; e < m; e++) {
            ends.get(edgeA[e]).add(2 * e);
            ends.get(edgeB[e]).add(2 * e + 1);
        }
        double[] q = new double[2];
        for (int v = 0; v < nodes; v++) {
            List<Integer> arms = ends.get(v);
            int d = arms.size();
            if (d < 3) {
                continue;
            }
            double reach = Math.max(RELAX_MIN_MM, width[v]);
            double[] px = new double[d];
            double[] py = new double[d];
            double[] dx = new double[d];
            double[] dy = new double[d];
            double[] cut = new double[d];
            for (int k = 0; k < d; k++) {
                int end = arms.get(k);
                Polyline p = edges.get(end >> 1);
                double[] cum = Geo.arcLengths(p);
                double total = cum[cum.length - 1];
                cut[k] = Math.min(reach, RELAX_MAX_SHARE * total);
                double s1 = Math.min(total * (1 - RELAX_MAX_SHARE), cut[k] + RELAX_DIR_MM);
                boolean fromB = (end & 1) != 0;
                Geo.pointAt(p, cum, fromB ? total - cut[k] : cut[k], q);
                px[k] = q[0];
                py[k] = q[1];
                Geo.pointAt(p, cum, fromB ? total - s1 : s1, q);
                double len = Math.hypot(q[0] - px[k], q[1] - py[k]);
                if (len > 1e-9) {
                    dx[k] = (q[0] - px[k]) / len;
                    dy[k] = (q[1] - py[k]) / len;
                }
            }
            // Normalgleichungen der Geraden (n·x = c), leicht zur alten Lage hin gedämpft.
            double ox = nodeX[v];
            double oy = nodeY[v];
            double a11 = RELAX_DAMPING;
            double a12 = 0;
            double a22 = RELAX_DAMPING;
            double b1 = RELAX_DAMPING * ox;
            double b2 = RELAX_DAMPING * oy;
            boolean[] used = new boolean[d];
            int lines = 0;
            while (true) {
                int bi = -1;
                int bj = -1;
                double best = -RELAX_STRAIGHT;
                for (int i = 0; i < d; i++) {
                    for (int j = i + 1; j < d; j++) {
                        double dot = dx[i] * dx[j] + dy[i] * dy[j];
                        if (!used[i] && !used[j] && dot <= best) {
                            best = dot;
                            bi = i;
                            bj = j;
                        }
                    }
                }
                if (bi < 0) {
                    break;
                }
                used[bi] = true;
                used[bj] = true;
                double lx = px[bj] - px[bi];
                double ly = py[bj] - py[bi];
                double ll = Math.hypot(lx, ly);
                if (ll < 1e-9) {
                    continue;
                }
                double nx = -ly / ll;
                double ny = lx / ll;
                double c = nx * px[bi] + ny * py[bi];
                a11 += nx * nx;
                a12 += nx * ny;
                a22 += ny * ny;
                b1 += nx * c;
                b2 += ny * c;
                lines++;
            }
            if (lines == 0) {
                continue;
            }
            double det = a11 * a22 - a12 * a12;
            double x = (a22 * b1 - a12 * b2) / det;
            double y = (a11 * b2 - a12 * b1) / det;
            if (Geo.dist(x, y, ox, oy) > reach || r.sdfAt(x, y) < JUNCTION_INSIDE_MM) {
                // Zu weit, oder außerhalb des Strichs: Wo sich Arme in einem Zwickel treffen,
                // läge der Schnittpunkt ihrer Geraden neben der Fläche (auf fremder Farbe).
                continue;
            }
            if (!chordsInside(arms, cut, x, y, r)) {
                // Ein Arm würde vom neuen Knoten aus gerade über den Stoff abkürzen — etwa
                // wenn eine dünne Linie aus einem breiten Fleck kommt und die Reichweite
                // (Breite des Flecks) einen großen Teil des Arms abschneidet.
                continue;
            }
            nodeX[v] = x;
            nodeY[v] = y;
            for (int k = 0; k < d; k++) {
                int end = arms.get(k);
                Polyline p = edges.get(end >> 1);
                boolean fromB = (end & 1) != 0;
                if (fromB) {
                    p.reverse();
                }
                p = trimStart(p, cut[k], x, y);
                if (fromB) {
                    p.reverse();
                }
                edges.set(end >> 1, p);
            }
        }
    }

    /**
     * Bleibt jede neue Anschlusssehne — vom Knoten (x, y) zum ersten Stützpunkt, den
     * {@link #trimStart} vom Arm behält — in der Fläche (sdf ≥ 0, alle
     * {@link #CHORD_STEP_MM} geprüft)?
     */
    private boolean chordsInside(List<Integer> arms, double[] cut, double x, double y, Region r) {
        for (int k = 0; k < arms.size(); k++) {
            int end = arms.get(k);
            Polyline p = edges.get(end >> 1);
            double[] cum = Geo.arcLengths(p);
            double total = cum[cum.length - 1];
            boolean fromB = (end & 1) != 0;
            int n = p.size();
            double kx = p.x(fromB ? 0 : n - 1);
            double ky = p.y(fromB ? 0 : n - 1);
            for (int i0 = 1; i0 < n; i0++) {
                int i = fromB ? n - 1 - i0 : i0;
                double s = fromB ? total - cum[i] : cum[i];
                if (s > cut[k]) {
                    kx = p.x(i);
                    ky = p.y(i);
                    break;
                }
            }
            int steps = Math.max(1, (int) Math.ceil(Geo.dist(x, y, kx, ky) / CHORD_STEP_MM));
            for (int j = 0; j <= steps; j++) {
                double t = (double) j / steps;
                if (r.sdfAt(x + t * (kx - x), y + t * (ky - y)) < 0) {
                    return false;
                }
            }
        }
        return true;
    }

    /** {@code p} ohne die Stützpunkte vor Bogenlänge {@code s}, beginnend in (x, y). */
    private static Polyline trimStart(Polyline p, double s, double x, double y) {
        double[] cum = Geo.arcLengths(p);
        Polyline out = new Polyline(p.size());
        out.add(x, y);
        for (int i = 1; i < p.size(); i++) {
            if (cum[i] > s || i == p.size() - 1) {
                out.add(p.x(i), p.y(i));
            }
        }
        return out;
    }

    /**
     * Entfernt Schleifen unter {@link #LOOP_MIN_MM} (nach dem Glätten gemessen) an
     * Knoten mit weiteren Kanten: Das Skelett legt sie um Nadelstichlöcher der
     * Maske — um ein Loch, das schmaler als der Faden ist, lässt sich nicht
     * herumsticken. Eine Schleife allein (ein Ring) bleibt immer.
     */
    private void dropShortLoops() {
        int[] deg = new int[nodes];
        for (int e = 0; e < edges.size(); e++) {
            deg[edgeA[e]]++;
            deg[edgeB[e]]++;
        }
        int k = 0;
        for (int e = 0; e < edges.size(); e++) {
            Polyline p = edges.get(e);
            if (edgeA[e] == edgeB[e] && deg[edgeA[e]] > 2 && p.length() < LOOP_MIN_MM) {
                deg[edgeA[e]] -= 2;
                continue;
            }
            edges.set(k, p);
            edgeA[k] = edgeA[e];
            edgeB[k] = edgeB[e];
            k++;
        }
        edges.subList(k, edges.size()).clear();
    }

    /**
     * Zieht Kanten unter {@code minMm} zu einem Knoten zusammen: Zwischen zwei nahen
     * Knoten ergäben sie einen einzelnen Stich unter der Mindestlänge, der den Faden
     * verknotet (im Rauschen gedrängter Verzweigungen hundertfach). Ein Haufen wächst
     * nur, solange seine Schwerpunkte näher als {@code minMm} bleiben — eine Kette
     * kurzer Kanten fällt so nicht auf einen Punkt zusammen. Dabei entstehende
     * Mini-Schleifen fallen weg; übrig gebliebene Knoten ohne Kanten bleiben (ein
     * Netz aus einer einzigen kurzen Kante wird zum Punkt, der als Heftstich endet).
     */
    private SkelNet contractShortEdges(double minMm) {
        UnionFind uf = new UnionFind(nodes);
        double[] sx = Arrays.copyOf(nodeX, nodes);
        double[] sy = Arrays.copyOf(nodeY, nodes);
        int[] cnt = new int[nodes];
        Arrays.fill(cnt, 1);
        boolean[] gone = new boolean[edges.size()];
        for (int e = 0; e < edges.size(); e++) {
            int ra = uf.find(edgeA[e]);
            int rb = uf.find(edgeB[e]);
            if (edgeA[e] == edgeB[e] || edges.get(e).length() >= minMm || ra == rb
                    || Geo.dist(sx[ra] / cnt[ra], sy[ra] / cnt[ra], sx[rb] / cnt[rb], sy[rb] / cnt[rb]) >= minMm) {
                continue;
            }
            uf.union(ra, rb);
            gone[e] = true;
            int root = uf.find(ra);
            int other = root == ra ? rb : ra;
            sx[root] += sx[other];
            sy[root] += sy[other];
            cnt[root] += cnt[other];
        }
        SkelNet out = new SkelNet(uf.sets());
        int[] id = new int[nodes];
        Arrays.fill(id, -1);
        for (int v = 0; v < nodes; v++) {
            int root = uf.find(v);
            if (id[root] < 0) {
                id[root] = out.addNode(sx[root] / cnt[root], sy[root] / cnt[root]);
            }
            id[v] = id[root];
        }
        for (int e = 0; e < edges.size(); e++) {
            int a = id[edgeA[e]];
            int b = id[edgeB[e]];
            Polyline p = edges.get(e);
            if (gone[e] || (a == b && edgeA[e] != edgeB[e] && p.length() < LOOP_MIN_MM)) {
                continue;
            }
            p.set(0, out.nodeX[a], out.nodeY[a]);
            p.set(p.size() - 1, out.nodeX[b], out.nodeY[b]);
            out.addEdge(a, b, p);
        }
        return out;
    }

    /**
     * Verlängert jedes freie Ende (Knoten vom Grad 1) in seiner Laufrichtung, solange
     * der Faden noch ganz im Strich liegt (Randabstand ≥ halbe Fadenbreite): Das
     * Skelett hört eine halbe Strichbreite vor dem Strichende auf, bei breiten
     * Strichen bliebe sonst das Ende ungestickt.
     */
    private void extendEnds(Region r) {
        int[] deg = new int[nodes];
        for (int e = 0; e < edges.size(); e++) {
            deg[edgeA[e]]++;
            deg[edgeB[e]]++;
        }
        for (int e = 0; e < edges.size(); e++) {
            Polyline p = edges.get(e);
            if (p.size() < 2 || edgeA[e] == edgeB[e]) {
                continue;
            }
            if (deg[edgeB[e]] == 1) {
                extend(r, p, edgeB[e]);
            }
            if (deg[edgeA[e]] == 1) {
                p.reverse();
                extend(r, p, edgeA[e]);
                p.reverse();
            }
        }
    }

    /** Verlängert das Ende von {@code p} (dort liegt Knoten {@code node}). */
    private void extend(Region r, Polyline p, int node) {
        double[] cum = Geo.arcLengths(p);
        double total = cum[cum.length - 1];
        if (total <= 0) {
            return;
        }
        double[] q = new double[2];
        Geo.pointAt(p, cum, Math.max(0, total - END_DIR_MM), q);
        double ex = p.lastX();
        double ey = p.lastY();
        double dx = ex - q[0];
        double dy = ey - q[1];
        double d = Math.hypot(dx, dy);
        if (d < 1e-9) {
            return;
        }
        dx /= d;
        dy /= d;
        double maxExt = Math.max(0, r.sdfAt(ex, ey));
        double ext = 0;
        while (ext + EXTEND_STEP_MM <= maxExt
                && r.sdfAt(ex + (ext + EXTEND_STEP_MM) * dx, ey + (ext + EXTEND_STEP_MM) * dy) >= THREAD_HALF_MM) {
            ext += EXTEND_STEP_MM;
        }
        if (ext > 0) {
            p.add(ex + ext * dx, ey + ext * dy);
            nodeX[node] = p.lastX();
            nodeY[node] = p.lastY();
        }
    }

    /**
     * Glättet jede Kante (gleichmäßig abgetastet, zweimal gleitendes Mittel) und
     * vereinfacht sie. Offene Kanten behalten ihre Endpunkte — dort hängen die
     * Nachbarkanten; nahe den Enden schrumpft das Fenster symmetrisch. Eine reine
     * Schleife (einzige Kante ihres Knotens) wird ringsum geglättet, ihr Knoten
     * wandert mit.
     */
    private void smoothEdges() {
        int[] deg = new int[nodes];
        for (int e = 0; e < edges.size(); e++) {
            deg[edgeA[e]]++;
            deg[edgeB[e]]++;
        }
        for (int e = 0; e < edges.size(); e++) {
            Polyline p = edges.get(e);
            boolean ring = edgeA[e] == edgeB[e] && deg[edgeA[e]] == 2;
            Polyline s = ring ? smoothRing(p) : smoothOpen(p);
            edges.set(e, s);
            if (ring) {
                nodeX[edgeA[e]] = s.x(0);
                nodeY[edgeA[e]] = s.y(0);
            }
        }
    }

    private static Polyline smoothOpen(Polyline p) {
        if (p.size() < 3) {
            return p.copy();
        }
        Polyline even = Geo.resampleEven(p, SMOOTH_STEP_MM);
        int n = even.size();
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = even.x(i);
            ys[i] = even.y(i);
        }
        int k = halfWindow(even.length() / Math.max(1, n - 1));
        for (int pass = 0; pass < 2; pass++) {
            boxOpen(xs, k);
            boxOpen(ys, k);
        }
        Polyline s = new Polyline(n);
        for (int i = 0; i < n; i++) {
            s.add(xs[i], ys[i]);
        }
        return Geo.rdp(s, SIMPLIFY_MM);
    }

    /** Ring (erster = letzter Punkt): ringsum glätten; Ergebnis wieder mit erstem = letztem Punkt. */
    private static Polyline smoothRing(Polyline p) {
        Polyline ring = new Polyline(p.size());
        for (int i = 0; i < p.size() - 1; i++) {
            ring.add(p.x(i), p.y(i));
        }
        ring.closed = true;
        if (ring.size() < 3) {
            return p.copy();
        }
        Polyline even = Geo.resampleEven(ring, SMOOTH_STEP_MM);
        int n = even.size() - 1;
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = even.x(i);
            ys[i] = even.y(i);
        }
        int k = Math.min(halfWindow(ring.length() / n), (n - 1) / 2);
        for (int pass = 0; pass < 2; pass++) {
            boxRing(xs, k);
            boxRing(ys, k);
        }
        Polyline s = new Polyline(n);
        for (int i = 0; i < n; i++) {
            s.add(xs[i], ys[i]);
        }
        s.closed = true;
        Polyline simple = Geo.rdp(s, SIMPLIFY_MM);
        Polyline out = new Polyline(simple.size() + 1);
        out.addAll(simple, false);
        out.add(simple.x(0), simple.y(0));
        return out;
    }

    private static int halfWindow(double step) {
        return Math.max(1, (int) Math.round(SMOOTH_HALF_MM / Math.max(1e-9, step)));
    }

    /** Gleitendes Mittel ±k, an den Enden symmetrisch verkürzt (Endpunkte bleiben). */
    private static void boxOpen(double[] v, int k) {
        int n = v.length;
        double[] prefix = new double[n + 1];
        for (int i = 0; i < n; i++) {
            prefix[i + 1] = prefix[i] + v[i];
        }
        for (int i = 0; i < n; i++) {
            int r = Math.min(k, Math.min(i, n - 1 - i));
            v[i] = (prefix[i + r + 1] - prefix[i - r]) / (2 * r + 1);
        }
    }

    private static void boxRing(double[] v, int k) {
        int n = v.length;
        double[] src = v.clone();
        double sum = 0;
        for (int d = -k; d <= k; d++) {
            sum += src[Math.floorMod(d, n)];
        }
        for (int i = 0; i < n; i++) {
            v[i] = sum / (2 * k + 1);
            sum += src[Math.floorMod(i + k + 1, n)] - src[Math.floorMod(i - k, n)];
        }
    }

    /**
     * Dasselbe Netz, jede Kante als Laufstich-Einstiche (erster und letzter Punkt =
     * ihre Knoten). Jede Kante wird genau einmal gestochen; wird sie später doppelt
     * genäht, trifft der zweite Durchgang dieselben Löcher ({@link CenterlineStitch}).
     */
    SkelNet stitched(double stitchMm, double tolMm, double maxStepMm, double minStitchMm) {
        SkelNet out = new SkelNet(nodes);
        for (int v = 0; v < nodes; v++) {
            out.addNode(nodeX[v], nodeY[v]);
        }
        for (int e = 0; e < edges.size(); e++) {
            out.addEdge(edgeA[e], edgeB[e], CenterlineStitch.run(edges.get(e), stitchMm, tolMm, maxStepMm, minStitchMm));
        }
        return out;
    }

    /**
     * Teilt Kante {@code e} am Stützpunkt {@code k} (0 &lt; k &lt; letzter) in zwei Kanten
     * mit einem neuen Knoten dort. Die erste Hälfte bleibt unter dem Index e.
     *
     * @return der neue Knoten
     */
    int split(int e, int k) {
        Polyline p = edges.get(e);
        Polyline first = new Polyline(k + 1);
        Polyline second = new Polyline(p.size() - k);
        for (int i = 0; i <= k; i++) {
            first.add(p.x(i), p.y(i));
        }
        for (int i = k; i < p.size(); i++) {
            second.add(p.x(i), p.y(i));
        }
        int v = addNode(p.x(k), p.y(k));
        int b = edgeB[e];
        edges.set(e, first);
        edgeB[e] = v;
        addEdge(v, b, second);
        return v;
    }

    /**
     * Knoten am Stützpunkt, der (x, y) am nächsten liegt; liegt er mitten in einer
     * Kante, wird sie dort geteilt. Ohne Kanten: der nächste Knoten.
     */
    int nodeNearest(double x, double y) {
        int bestE = -1;
        int bestK = -1;
        double bd = Double.MAX_VALUE;
        for (int e = 0; e < edges.size(); e++) {
            Polyline p = edges.get(e);
            for (int k = 0; k < p.size(); k++) {
                double d = (p.x(k) - x) * (p.x(k) - x) + (p.y(k) - y) * (p.y(k) - y);
                if (d < bd) {
                    bd = d;
                    bestE = e;
                    bestK = k;
                }
            }
        }
        if (bestE < 0) {
            int best = 0;
            for (int v = 1; v < nodes; v++) {
                if (Geo.dist(nodeX[v], nodeY[v], x, y) < Geo.dist(nodeX[best], nodeY[best], x, y)) {
                    best = v;
                }
            }
            return best;
        }
        int last = edges.get(bestE).size() - 1;
        if (bestK == 0) {
            return edgeA[bestE];
        }
        if (bestK == last) {
            return edgeB[bestE];
        }
        return split(bestE, bestK);
    }

    /** Kleinster Abstand eines Stützpunkts oder Knotens zu (x, y). */
    double distanceTo(double x, double y) {
        double bd = Double.MAX_VALUE;
        for (int v = 0; v < nodes; v++) {
            bd = Math.min(bd, Geo.dist(nodeX[v], nodeY[v], x, y));
        }
        for (Polyline p : edges) {
            for (int k = 0; k < p.size(); k++) {
                bd = Math.min(bd, Geo.dist(p.x(k), p.y(k), x, y));
            }
        }
        return bd;
    }

    /** Zusammenhangskomponenten als eigene Netze (Knoten neu nummeriert), in Knotenreihenfolge. */
    List<SkelNet> components() {
        UnionFind uf = new UnionFind(nodes);
        for (int e = 0; e < edges.size(); e++) {
            uf.union(edgeA[e], edgeB[e]);
        }
        int[] comp = new int[nodes];
        int[] local = new int[nodes];
        List<SkelNet> out = new ArrayList<>();
        int[] compOfRoot = new int[nodes];
        Arrays.fill(compOfRoot, -1);
        for (int v = 0; v < nodes; v++) {
            int root = uf.find(v);
            if (compOfRoot[root] < 0) {
                compOfRoot[root] = out.size();
                out.add(new SkelNet(4));
            }
            comp[v] = compOfRoot[root];
            local[v] = out.get(comp[v]).addNode(nodeX[v], nodeY[v]);
        }
        for (int e = 0; e < edges.size(); e++) {
            out.get(comp[edgeA[e]]).addEdge(local[edgeA[e]], local[edgeB[e]], edges.get(e));
        }
        return out;
    }

    /**
     * Richtung jeder Kante an ihren beiden Enden, jeweils vom Knoten in die Kante
     * hinein, gemessen bis zur Bogenlänge {@code armMm} (bei kürzeren Kanten bis zum
     * anderen Ende): {@code dir[4e..4e+3]} = (ax, ay, bx, by), Einheitsvektoren.
     */
    double[] armDirections(double armMm) {
        double[] dir = new double[4 * edges.size()];
        double[] q = new double[2];
        for (int e = 0; e < edges.size(); e++) {
            Polyline p = edges.get(e);
            double[] cum = Geo.arcLengths(p);
            double total = cum[cum.length - 1];
            double s = Math.min(armMm, total);
            if (edgeA[e] == edgeB[e]) {
                s = Math.min(armMm, total / 3);
            }
            Geo.pointAt(p, cum, s, q);
            unit(q[0] - p.x(0), q[1] - p.y(0), dir, 4 * e);
            Geo.pointAt(p, cum, total - s, q);
            unit(q[0] - p.lastX(), q[1] - p.lastY(), dir, 4 * e + 2);
        }
        return dir;
    }

    private static void unit(double dx, double dy, double[] out, int at) {
        double d = Math.hypot(dx, dy);
        if (d > 1e-12) {
            out[at] = dx / d;
            out[at + 1] = dy / d;
        }
    }
}
