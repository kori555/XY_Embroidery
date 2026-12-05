package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.FloatField;
import stick.raster.Grid;
import stick.raster.SkelGraph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Das Skelett einer schmalen Fläche, aufbereitet als Gerüst für Satinsäulen.
 *
 * <p>Jede Kante trägt eine geglättete Mittellinie (Stützpunkte etwa alle
 * {@link #STEP_MM}), die Referenzbreite je Stützpunkt und die Spanne, über die ihre
 * Säule reicht. Aufbereitet wird, weil das rohe Pixelskelett sonst sichtbar falsch
 * näht:</p>
 * <ul>
 *   <li>Sporne (Ecken, Randrauschen) fallen weg; dicht benachbarte Verzweigungen
 *       werden ein Knoten — zwei sich kreuzende Striche ergeben im Skelett oft zwei
 *       Gabeln mit einem Steg dazwischen.</li>
 *   <li>Freie Enden werden bis kurz vor den Strichrand verlängert: Das Skelett endet
 *       eine halbe Strichbreite zu früh, die Säule soll den ganzen Strich decken.</li>
 *   <li>In der Verzweigungszone läuft die Mittellinie gerade auf den Knoten zu, und
 *       die Referenzbreite ist die des Arms dahinter: Dort ist die Fläche breiter als
 *       jeder Arm, die Sprossen würden sonst in die Nachbararme ausfransen.</li>
 *   <li>An jeder Verzweigung laufen die beiden am geradesten fortgesetzten Arme als
 *       Säule durch ({@link #THROUGH}); alle anderen enden knapp innerhalb dieser Säule
 *       ({@link #STOP}). Alle Säulen bis zum Knoten führten zu einem Fadenknäuel, alle
 *       davor enden ließe die Mitte frei. Der Knoten rückt dazu auf die Achse des
 *       durchlaufenden Paars — das Ausdünnen zieht ihn zum abzweigenden Arm hin.</li>
 * </ul>
 *
 * <p>Ausgangspunkt ist derselbe Skelettgraph wie beim Mittelliniennetz
 * ({@link Region#skeletonGraph}, Skelett und Abstände der Fläche zwischengespeichert). Die
 * Aufbereitung selbst bleibt getrennt von {@link SkelNet}: Satin braucht Verzweigungszonen,
 * durchlaufende Armpaare und Referenzbreiten, die Mittellinie flache Kreuzungen, Knoten auf
 * geraden Armpaaren und Kanten über dem Mindeststich — mit anderen Schwellen; eine
 * gemeinsame Fassung änderte die Stiche beider.</p>
 *
 * <p>{@link #classify} legt Arten, Partner und Spannen fest und läuft nach jedem
 * Teilen oder Verschmelzen erneut; die Geometrie (Lage der Verzweigungen) ändert sie
 * nur beim ersten Mal, damit alle Läufe dasselbe Gerüst sehen.</p>
 */
final class SatinNet {

    /** Ende an einem Strichende: Die Säule läuft bis an den Rand. */
    static final byte TERMINAL = 0;
    /** Ende an einem Knoten, durch den die Säule mit ihrem Partnerarm weiterläuft. */
    static final byte THROUGH = 1;
    /** Ende an einem Knoten, an dem die Säule vor der durchlaufenden Säule endet. */
    static final byte STOP = 2;

    /** Stützpunktabstand der Mittellinien. */
    static final double STEP_MM = 0.1;
    /** Schleifen an Verzweigungen unter dieser Länge umrunden nur ein Nadelloch. */
    private static final double LOOP_MIN_MM = 1.0;
    /** … oder unter so vielen Strichbreiten. */
    private static final double LOOP_WIDTHS = 1.5;
    /** Verzweigungen, deren Verbindung kürzer ist als dies … */
    private static final double JOIN_MIN_MM = 0.3;
    /** … oder als so viele Knotenbreiten, werden ein Knoten. */
    private static final double JOIN_WIDTHS = 0.6;
    /** Radius der Verzweigungszone: Knotenbreite × dies + {@link #ZONE_MM}. */
    private static final double ZONE_WIDTHS = 0.6;
    private static final double ZONE_MM = 0.2;
    /** Ein freies Ende wird verlängert, bis die Mitte so nah am Rand liegt. */
    private static final double END_SDF_MM = 0.1;
    /** Glättung der Mittellinie: halbe Fensterbreite = Strichbreite × dies, geklemmt. */
    private static final double SMOOTH_WIDTHS = 0.4;
    private static final double SMOOTH_MIN_MM = 0.15;
    private static final double SMOOTH_MAX_MM = 1.0;
    /** Halbe Fensterbreite der Glättung der Referenzbreite. */
    private static final double WIDTH_SMOOTH_MM = 0.5;
    /** So weit taucht eine endende Säule unter die durchlaufende (gegen Lücken). */
    private static final double OVERLAP_MM = 0.25;
    /**
     * Die Schnittkante liegt so viel vor der Stelle, an der die erste Sprosse ganz in
     * der durchlaufenden Säule liegt — sonst fiele gerade diese Sprosse genau auf die
     * Kante und wäre numerisch mal da, mal nicht.
     */
    private static final double CLIP_SLACK_MM = 0.05;
    /** Ein durchlaufendes Paar gilt als gerade, wenn seine Richtungen so entgegengesetzt sind (cos ≤ −dies). */
    private static final double STRAIGHT_COS = 0.82;
    /** Unter diesem Sinus zwischen Arm und durchlaufender Säule wird nicht beschnitten. */
    private static final double CLIP_MIN_SIN = 0.5;
    /** Zuschlag zur Reichweite der Schnittkante. */
    private static final double CLIP_REACH_MM = 0.5;
    /** Ab diesem Sinus zwischen den Achsen gilt ein durchlaufendes Paar als geknickt. */
    private static final double BENT_SIN = 0.3;
    /** Bis zu so vielen Strichbreiten hinter der Verzweigungszone gilt ein Arm als verzweigungsnah. */
    private static final double JUNCTION_WIDTHS = 1.5;

    /** Eine Kante mit ihrer Säulengeometrie. */
    static final class Edge {
        int a;
        int b;
        /** Geglättete Mittellinie von Knoten a nach Knoten b (offen). */
        Polyline line;
        double[] cum;
        /** Referenzbreite je Stützpunkt von {@link #line} in mm. */
        double[] width;
        /** Säulenspanne auf {@link #line}: {Anfang, Ende} als Bogenlänge. */
        final double[] span = new double[2];
        /** Anschlussart je Ende (a, b). */
        final byte[] type = new byte[2];
        /** Partnerarm ({@code Kante·2 + Ende}) an einem durchlaufenden Ende, sonst −1. */
        final int[] partner = {-1, -1};
        /**
         * Je Ende die Bogenlänge ab dem Knoten, die als Verzweigungsnähe gilt (Zone plus
         * {@link #JUNCTION_WIDTHS} Breiten); 0 an freien Enden und Grad-2-Knoten.
         */
        final double[] junction = new double[2];
        /** Je Ende der Radius der Verzweigungszone (0 an freien Enden und Grad-2-Knoten). */
        final double[] zoneR = new double[2];
        /**
         * Je Ende die Bogenlänge ab dem Knoten, ab der die Linie wieder das unverbogene
         * Skelett ist (nach dem Zurechtrücken der Verzweigung); 0 = noch nicht gerückt.
         */
        final double[] axisFrom = new double[2];
        /**
         * Je endendem Ende die Halbebene {p : (p − P)·M ≥ 0} als {Px, Py, Mx, My, Reichweite}: jenseits
         * der Kante der durchlaufenden Säule (abzüglich der Überlappung). Die Sprossen
         * werden daran beschnitten — ein schräg ankommender Arm endet so schräg entlang
         * dieser Kante, statt mit ganzen Sprossen weit in (oder auf) sie zu reichen. Die
         * Reichweite (Bogenlänge ab dem Knoten) begrenzt, für welche Sprossen sie gilt.
         */
        final double[][] stopClip = new double[2][];

        double length() {
            return cum[cum.length - 1];
        }

        boolean loop() {
            return a == b;
        }

        int node(int end) {
            return end == 0 ? a : b;
        }

        /** Bogenlänge des Knotens an diesem Ende. */
        double nodeArc(int end) {
            return end == 0 ? 0 : length();
        }

        /** Referenzbreite bei Bogenlänge s (geklemmt). */
        double widthAt(double s) {
            return SatinColumn.interpolate(cum, width, s);
        }

        /** Wo die Achse eines Arms an diesem Ende gemessen wird (Bogenlänge ab dem Knoten). */
        double axisStart(int end) {
            return axisFrom[end] > 0 ? axisFrom[end] : zoneR[end];
        }

        /** Breite am Knotenende (ohne Aufweitung der Verzweigung). */
        double endWidth(int end) {
            return end == 0 ? width[0] : width[width.length - 1];
        }
    }

    final FloatField sdf;
    /** Sind die Verzweigungen schon auf ihre Achsen gelegt? */
    private boolean relocated;
    int nodes;
    double[] nx = new double[16];
    double[] ny = new double[16];
    /** Breite am Knoten (Inkreisdurchmesser) in mm. */
    double[] nw = new double[16];
    final List<Edge> edges = new ArrayList<>();

    private SatinNet(FloatField sdf) {
        this.sdf = sdf;
    }

    /**
     * Baut das Gerüst einer Fläche.
     *
     * @param pruneMm Sporne unter dieser Länge fallen weg
     */
    static SatinNet of(Region r, double pruneMm) {
        SatinNet net = new SatinNet(r.sdf);
        Raw raw = new Raw(r.skeletonGraph(pruneMm), r.sdf);
        raw.dropTinyLoops();
        raw.contract();
        raw.dropTinyLoops();
        raw.mergeDegreeTwo();
        if (raw.edges.isEmpty()) {
            net.axisEdge(r);
        } else {
            net.build(raw);
        }
        net.classify();
        return net;
    }

    // ------------------------------------------------------------------ Aufbau

    /** Übernimmt Knoten und Kanten des Rohgraphen, mit Zonen, Verlängerung und Glättung. */
    private void build(Raw raw) {
        int[] map = new int[raw.n];
        Arrays.fill(map, -1);
        int[] deg = raw.degrees();
        for (int i = 0; i < raw.n; i++) {
            if (!raw.dead[i] && deg[i] > 0) {
                map[i] = addNode(raw.x[i], raw.y[i], raw.w[i]);
            }
        }
        for (RawEdge re : raw.edges) {
            Edge e = shape(re, map[re.a], map[re.b], deg[re.a], deg[re.b], raw);
            edges.add(e);
        }
    }

    private int addNode(double x, double y, double w) {
        if (nodes == nx.length) {
            int cap = nodes * 2;
            nx = Arrays.copyOf(nx, cap);
            ny = Arrays.copyOf(ny, cap);
            nw = Arrays.copyOf(nw, cap);
        }
        nx[nodes] = x;
        ny[nodes] = y;
        nw[nodes] = w;
        return nodes++;
    }

    private double zone(double nodeWidth) {
        return ZONE_WIDTHS * nodeWidth + ZONE_MM;
    }

    /**
     * Mittellinie einer Kante: Verzweigungszonen gerade zum Knoten, freie Enden bis
     * an den Rand verlängert, gleichmäßig abgetastet und geglättet.
     */
    private Edge shape(RawEdge re, int a, int b, int degA, int degB, Raw raw) {
        Polyline p = re.p;
        int n = p.size();
        double[] cr = Geo.arcLengths(p);
        double zrA = degA >= 3 ? zone(raw.w[re.a]) : 0;
        double zrB = degB >= 3 ? zone(raw.w[re.b]) : 0;
        int i0 = 0;
        while (zrA > 0 && i0 < n - 1 && Geo.dist(p.x(i0), p.y(i0), raw.x[re.a], raw.y[re.a]) < zrA) {
            i0++;
        }
        int i1 = n - 1;
        while (zrB > 0 && i1 > 0 && Geo.dist(p.x(i1), p.y(i1), raw.x[re.b], raw.y[re.b]) < zrB) {
            i1--;
        }
        boolean core = i1 > i0 && cr[i1] - cr[i0] > 1e-6;
        Polyline pre = new Polyline(n + 4);
        if (degA == 1) {
            extend(pre, p, cr, true, re.w[0]);
        }
        if (!core || zrA > 0 || degA != 1) {
            pre.add(raw.x[re.a], raw.y[re.a]);
        }
        int coreFrom = -1;
        int coreTo = -1;
        if (core) {
            for (int k = i0; k <= i1; k++) {
                if (k == 0 && degA != 1 && zrA == 0) {
                    continue;
                }
                if (k == i0) {
                    coreFrom = pre.size();
                }
                addDistinct(pre, p.x(k), p.y(k));
                coreTo = pre.size() - 1;
            }
            if (coreFrom < 0) {
                coreFrom = 0;
            }
        }
        if (!core || zrB > 0) {
            addDistinct(pre, raw.x[re.b], raw.y[re.b]);
        }
        if (degB == 1) {
            extend(pre, p, cr, false, re.w[n - 1]);
        }
        if (pre.size() < 2) {
            addDistinct(pre, pre.x(0) + 1e-3, pre.y(0));
        }
        double[] cp = Geo.arcLengths(pre);
        double lenPre = cp[cp.length - 1];
        int pieces = Math.max(1, (int) Math.ceil(lenPre / STEP_MM - 1e-9));
        Polyline q = Geo.resampleEven(pre, lenPre / pieces);
        double[] width = new double[q.size()];
        double median = median(re.w);
        for (int k = 0; k < width.length; k++) {
            double t = lenPre * k / Math.max(1, width.length - 1);
            if (!core) {
                width[k] = median;
                continue;
            }
            double c0 = cp[coreFrom];
            double c1 = cp[coreTo];
            double f = c1 > c0 ? Math.max(0, Math.min(1, (t - c0) / (c1 - c0))) : 0;
            width[k] = SatinColumn.interpolate(cr, re.w, cr[i0] + f * (cr[i1] - cr[i0]));
        }
        boxSmooth(width, (int) Math.round(WIDTH_SMOOTH_MM / STEP_MM), false, 1);
        double half = Math.max(SMOOTH_MIN_MM, Math.min(SMOOTH_MAX_MM, SMOOTH_WIDTHS * median(width)));
        boolean ring = a == b && degA == 2;
        Polyline line = smoothLine(q, (int) Math.round(half / STEP_MM), ring);
        Edge e = new Edge();
        e.a = a;
        e.b = b;
        e.line = line;
        e.cum = Geo.arcLengths(line);
        e.width = width;
        if (degA == 1 || ring) {
            nx[a] = line.x(0);
            ny[a] = line.y(0);
        }
        if (degB == 1) {
            nx[b] = line.lastX();
            ny[b] = line.lastY();
        }
        return e;
    }

    /**
     * Verlängert ein freies Ende geradeaus, bis die Mitte weniger als
     * {@link #END_SDF_MM} vom Rand entfernt ist. Am Anfang wird der neue Endpunkt
     * vorangestellt ({@code atStart}), sonst angehängt.
     */
    private void extend(Polyline pre, Polyline p, double[] cr, boolean atStart, double endWidth) {
        double len = cr[cr.length - 1];
        double reach = Math.min(len, Math.max(0.5, 0.5 * endWidth));
        double[] tip = new double[2];
        double[] in = new double[2];
        if (atStart) {
            tip[0] = p.x(0);
            tip[1] = p.y(0);
            Geo.pointAt(p, cr, reach, in);
        } else {
            tip[0] = p.lastX();
            tip[1] = p.lastY();
            Geo.pointAt(p, cr, len - reach, in);
        }
        double dx = tip[0] - in[0];
        double dy = tip[1] - in[1];
        double dl = Math.hypot(dx, dy);
        if (dl < 1e-9) {
            if (!atStart) {
                addDistinct(pre, tip[0], tip[1]);
            }
            return;
        }
        dx /= dl;
        dy /= dl;
        double max = 2 * endWidth + 1;
        double t = SatinColumn.walkDown(sdf, tip[0], tip[1], dx, dy, END_SDF_MM, max);
        if (atStart) {
            if (t > 0.02) {
                pre.add(tip[0] + t * dx, tip[1] + t * dy);
            }
        } else {
            addDistinct(pre, tip[0], tip[1]);
            if (t > 0.02) {
                pre.add(tip[0] + t * dx, tip[1] + t * dy);
            }
        }
    }

    /**
     * Fläche ohne Skelettkante (Punkt, Klecks): eine Säule längs der Hauptachse der
     * Maske, von Rand zu Rand.
     */
    private void axisEdge(Region r) {
        Grid g = r.grid;
        double sx = 0;
        double sy = 0;
        int cnt = 0;
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (r.mask[j * g.w + i]) {
                    sx += g.cx(i);
                    sy += g.cy(j);
                    cnt++;
                }
            }
        }
        if (cnt == 0) {
            return;
        }
        double mx = sx / cnt;
        double my = sy / cnt;
        double cxx = 0;
        double cyy = 0;
        double cxy = 0;
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (r.mask[j * g.w + i]) {
                    double dx = g.cx(i) - mx;
                    double dy = g.cy(j) - my;
                    cxx += dx * dx;
                    cyy += dy * dy;
                    cxy += dx * dy;
                }
            }
        }
        double angle = 0.5 * Math.atan2(2 * cxy, cxx - cyy);
        double dx = Math.cos(angle);
        double dy = Math.sin(angle);
        double t1 = SatinColumn.walkDown(sdf, mx, my, dx, dy, END_SDF_MM, 1e3);
        double t0 = SatinColumn.walkDown(sdf, mx, my, -dx, -dy, END_SDF_MM, 1e3);
        if (t0 + t1 < STEP_MM) {
            t0 = STEP_MM;
            t1 = STEP_MM;
        }
        Polyline pre = Polyline.of(mx - t0 * dx, my - t0 * dy, mx + t1 * dx, my + t1 * dy);
        double len = t0 + t1;
        Polyline line = Geo.resampleEven(pre, len / Math.max(1, Math.ceil(len / STEP_MM)));
        Edge e = new Edge();
        e.a = addNode(line.x(0), line.y(0), 0);
        e.b = addNode(line.lastX(), line.lastY(), 0);
        e.line = line;
        e.cum = Geo.arcLengths(line);
        e.width = new double[line.size()];
        Arrays.fill(e.width, Math.max(2 * sdf.sample(mx, my), STEP_MM));
        edges.add(e);
    }

    // ----------------------------------------------------- Anschlüsse und Spannen

    /**
     * Legt je Knoten die Anschlussarten, Partner und Säulenspannen fest. Muss nach
     * jedem Teilen oder Verschmelzen neu laufen (Kantennummern ändern sich).
     */
    void classify() {
        List<List<Integer>> arms = arms();
        for (Edge e : edges) {
            e.partner[0] = -1;
            e.partner[1] = -1;
            e.type[0] = TERMINAL;
            e.type[1] = TERMINAL;
            e.junction[0] = 0;
            e.junction[1] = 0;
            e.zoneR[0] = 0;
            e.zoneR[1] = 0;
            e.stopClip[0] = null;
            e.stopClip[1] = null;
        }
        // Erst alle Verzweigungen auf die Achse ihres durchlaufenden Paars legen (ändert
        // Linienlängen), dann Arten und Spannen auf den fertigen Linien bestimmen. Nur
        // einmal: Weitere Aufrufe (nach dem Teilen) sollen dieselbe Geometrie sehen.
        for (int v = 0; v < nodes && !relocated; v++) {
            List<Integer> list = arms.get(v);
            if (list.size() > 2) {
                int[] pair = bestPair(list, v);
                relocate(v, list, list.get(pair[0]), list.get(pair[1]));
            }
        }
        relocated = true;
        for (Edge e : edges) {
            e.span[0] = 0;
            e.span[1] = e.length();
        }
        for (int v = 0; v < nodes; v++) {
            List<Integer> list = arms.get(v);
            int deg = list.size();
            if (deg < 2) {
                continue;
            }
            int[] pair = deg > 2 ? bestPair(list, v) : new int[]{0, 1};
            int pi = list.get(pair[0]);
            int pj = list.get(pair[1]);
            setType(pi, THROUGH, pj);
            setType(pj, THROUGH, pi);
            if (deg == 2) {
                continue;
            }
            double hwT = 0.5 * Math.max(armWidth(pi), armWidth(pj));
            Polyline li = armPiece(pi, zone(nw[v]) + 3 * hwT + 1);
            Polyline lj = armPiece(pj, zone(nw[v]) + 3 * hwT + 1);
            for (int k = 0; k < deg; k++) {
                int arm = list.get(k);
                Edge e = edges.get(arm >> 1);
                e.junction[arm & 1] = zone(nw[v]) + JUNCTION_WIDTHS * e.endWidth(arm & 1);
                if (k == pair[0] || k == pair[1]) {
                    continue;
                }
                setType(arm, STOP, -1);
                e.stopClip[arm & 1] = stopClip(v, pi, pj, arm, hwT);
                double d = stopDistance(arm, direction(arm), li, lj, hwT);
                if ((arm & 1) == 0) {
                    e.span[0] = d;
                } else {
                    e.span[1] = e.length() - d;
                }
            }
        }
    }

    /**
     * Halbebene für einen endenden Arm: parallel zur durchlaufenden Säule durch v
     * (Richtung aus beiden Achsen gemittelt), um die halbe Säulenbreite abzüglich
     * {@link #OVERLAP_MM} zum Arm hin versetzt.
     */
    private double[] stopClip(int v, int pi, int pj, int arm, double hwT) {
        double[] di = direction(pi);
        double[] dj = direction(pj);
        if (di[0] * dj[0] + di[1] * dj[1] > -STRAIGHT_COS) {
            // Geknicktes Paar (Y): Seine Kante ist keine Gerade, eine Halbebene schnitte
            // Stücke ab, die sonst niemand deckt. Dann nur der Überlappungsstart.
            return null;
        }
        double tx = di[0] - dj[0];
        double ty = di[1] - dj[1];
        double tl = Math.hypot(tx, ty);
        double[] u = direction(arm);
        if (tl < 1e-9) {
            return null;
        }
        tx /= tl;
        ty /= tl;
        double along = u[0] * tx + u[1] * ty;
        double mx = u[0] - along * tx;
        double my = u[1] - along * ty;
        double ml = Math.hypot(mx, my);
        if (ml < CLIP_MIN_SIN) {
            // Ein Arm, der fast parallel zur durchlaufenden Säule abgeht, kreuzt deren Kante
            // nicht — die Halbebene schnitte ihn der Länge nach.
            return null;
        }
        mx /= ml;
        my /= ml;
        double off = hwT - OVERLAP_MM - CLIP_SLACK_MM;
        // Wirksam nur bis dorthin, wo der Arm die Kante ganz überquert hat.
        double reach = (hwT + 0.5 * armWidth(arm)) / ml + CLIP_REACH_MM;
        return new double[]{nx[v] + off * mx, ny[v] + off * my, mx, my, reach};
    }

    /** Das am geradesten fortgesetzte Armpaar einer Verzweigung (Indizes in {@code list}). */
    private int[] bestPair(List<Integer> list, int v) {
        int deg = list.size();
        double[][] dir = new double[deg][];
        for (int k = 0; k < deg; k++) {
            int arm = list.get(k);
            edges.get(arm >> 1).zoneR[arm & 1] = zone(nw[v]);
            dir[k] = direction(arm);
        }
        int[] pair = {0, 1};
        double best = Double.MAX_VALUE;
        for (int i = 0; i < deg; i++) {
            for (int j = i + 1; j < deg; j++) {
                double dot = dir[i][0] * dir[j][0] + dir[i][1] * dir[j][1];
                if (dot < best - 1e-12) {
                    best = dot;
                    pair[0] = i;
                    pair[1] = j;
                }
            }
        }
        return pair;
    }

    /**
     * Legt Verzweigung v auf die Achse ihres durchlaufenden Paars und führt alle Arme
     * vom Zonenrand gerade dorthin. Das Ausdünnen zieht den Knoten zum abzweigenden
     * Arm hin; blieben die Linien darauf gerichtet, knickte die durchlaufende Säule
     * am Knoten, und ihr Außenrand bekäme eine Kerbe.
     */
    private void relocate(int v, List<Integer> list, int pi, int pj) {
        double[] ai = axis(pi);
        double[] aj = axis(pj);
        double[] qi = project(nx[v], ny[v], ai);
        double[] qj = project(nx[v], ny[v], aj);
        double jx = 0.5 * (qi[0] + qj[0]);
        double jy = 0.5 * (qi[1] + qj[1]);
        double cross = ai[2] * aj[3] - ai[3] * aj[2];
        if (Math.abs(cross) > BENT_SIN) {
            // Deutlich geknicktes Paar: Die Achsen schneiden sich im Knick.
            double t = ((aj[0] - ai[0]) * aj[3] - (aj[1] - ai[1]) * aj[2]) / cross;
            double xx = ai[0] + t * ai[2];
            double xy = ai[1] + t * ai[3];
            if (Geo.dist(xx, xy, nx[v], ny[v]) < zone(nw[v])) {
                jx = xx;
                jy = xy;
            }
        }
        nx[v] = jx;
        ny[v] = jy;
        for (int arm : list) {
            reroot(edges.get(arm >> 1), arm & 1, jx, jy);
        }
    }

    private static double[] project(double x, double y, double[] axis) {
        double t = (x - axis[0]) * axis[2] + (y - axis[1]) * axis[3];
        return new double[]{axis[0] + t * axis[2], axis[1] + t * axis[3]};
    }

    /** Ersetzt das Stück eines Arms in der Verzweigungszone durch eine Gerade vom Zonenrand zu (jx, jy). */
    private static void reroot(Edge e, int end, double jx, double jy) {
        double len = e.length();
        double cut = Math.min(e.zoneR[end], 0.5 * len);
        Polyline keep = end == 0 ? Geo.slice(e.line, e.cum, cut, len) : Geo.slice(e.line, e.cum, 0, len - cut);
        double[] kc = Geo.arcLengths(keep);
        double kx = end == 0 ? keep.x(0) : keep.lastX();
        double ky = end == 0 ? keep.y(0) : keep.lastY();
        int pieces = Math.max(1, (int) Math.ceil(Geo.dist(jx, jy, kx, ky) / STEP_MM));
        Polyline line = new Polyline(keep.size() + pieces + 1);
        double[] width = new double[keep.size() + pieces];
        int n = 0;
        if (end == 0) {
            for (int k = 0; k < pieces; k++) {
                double t = (double) k / pieces;
                line.add(jx + t * (kx - jx), jy + t * (ky - jy));
                width[n++] = e.widthAt(cut);
            }
            for (int k = 0; k < keep.size(); k++) {
                line.add(keep.x(k), keep.y(k));
                width[n++] = e.widthAt(cut + kc[k]);
            }
        } else {
            for (int k = 0; k < keep.size(); k++) {
                line.add(keep.x(k), keep.y(k));
                width[n++] = e.widthAt(kc[k]);
            }
            for (int k = 1; k <= pieces; k++) {
                double t = (double) k / pieces;
                line.add(kx + t * (jx - kx), ky + t * (jy - ky));
                width[n++] = e.widthAt(len - cut);
            }
        }
        e.line = line;
        e.cum = Geo.arcLengths(line);
        e.width = Arrays.copyOf(width, n);
        e.axisFrom[end] = Geo.dist(jx, jy, kx, ky);
    }

    /**
     * Wie weit ein endender Arm vom Knoten weg beginnt: bis dorthin liegt jede seiner
     * Sprossen (halbe Breite zu beiden Seiten) noch um {@link #OVERLAP_MM} innerhalb
     * der durchlaufenden Säule, deren Mittellinie {@code li} ∪ {@code lj} ist. Geprüft
     * an der echten Geometrie statt mit einer Geradenformel, weil das durchlaufende
     * Paar am Knoten knicken kann (Y).
     */
    private double stopDistance(int arm, double[] u, Polyline li, Polyline lj, double hwT) {
        Edge e = edges.get(arm >> 1);
        double len = e.length();
        double hw = 0.5 * e.endWidth(arm & 1);
        double limit = hwT - OVERLAP_MM;
        double[] c = new double[2];
        double step = 0.5 * STEP_MM;
        for (double d = 0; d <= len; d += step) {
            Geo.pointAt(e.line, e.cum, (arm & 1) == 0 ? d : len - d, c);
            for (int side = -1; side <= 1; side += 2) {
                double qx = c[0] - side * hw * u[1];
                double qy = c[1] + side * hw * u[0];
                if (!within(li, qx, qy, limit) && !within(lj, qx, qy, limit)) {
                    return Math.max(0, d - step);
                }
            }
        }
        return len;
    }

    /**
     * Liegt (x, y) höchstens {@code limit} vom Linienzug entfernt? Gemessen wie
     * {@link Geo#nearest}, aber mit Abbruch beim ersten Treffer — {@link #stopDistance}
     * fragt das je 0,05 mm Arm für zwei Seiten und zwei Linien.
     */
    private static boolean within(Polyline p, double x, double y, double limit) {
        int n = p.size();
        if (n == 0) {
            return false;
        }
        double d0 = Geo.dist(x, y, p.x(0), p.y(0));
        double bestSq = d0 * d0;
        if (Math.sqrt(bestSq) <= limit) {
            return true;
        }
        int segs = p.closed && n > 1 ? n : n - 1;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            double ax = p.x(i);
            double ay = p.y(i);
            double bx = p.x(j);
            double by = p.y(j);
            double t = Geo.projectOnSegment(x, y, ax, ay, bx, by);
            double qx = ax + t * (bx - ax);
            double qy = ay + t * (by - ay);
            double d2 = (qx - x) * (qx - x) + (qy - y) * (qy - y);
            if (d2 < bestSq) {
                bestSq = d2;
                if (Math.sqrt(bestSq) <= limit) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Das knotennahe Stück eines Arms bis zur Bogenlänge {@code reach}, vom Knoten weg. */
    private Polyline armPiece(int arm, double reach) {
        Edge e = edges.get(arm >> 1);
        double len = e.length();
        double r = Math.min(len, reach);
        return (arm & 1) == 0 ? Geo.slice(e.line, e.cum, 0, r) : Geo.slice(e.line, e.cum, len - r, len);
    }

    private void setType(int arm, byte type, int partner) {
        Edge e = edges.get(arm >> 1);
        e.type[arm & 1] = type;
        e.partner[arm & 1] = partner;
    }

    private double armWidth(int arm) {
        return edges.get(arm >> 1).endWidth(arm & 1);
    }

    /** Arme je Knoten ({@code Kante·2 + Ende}); eine Schleife zählt zweimal. */
    List<List<Integer>> arms() {
        List<List<Integer>> arms = new ArrayList<>(nodes);
        for (int v = 0; v < nodes; v++) {
            arms.add(new ArrayList<>(4));
        }
        for (int i = 0; i < edges.size(); i++) {
            Edge e = edges.get(i);
            arms.get(e.a).add(2 * i);
            arms.get(e.b).add(2 * i + 1);
        }
        return arms;
    }

    /**
     * Achse eines Arms vom Knoten weg, gemessen hinter der Verzweigungszone — im
     * Knoten selbst ist das Skelett verbogen, und der Knoten liegt oft etwas neben der
     * Achse des Arms: {Ursprung x, y (am Zonenrand), Richtung x, y}.
     */
    double[] axis(int arm) {
        Edge e = edges.get(arm >> 1);
        int end = arm & 1;
        double len = e.length();
        double s2 = Math.min(len, e.axisStart(end) + Math.max(0.5, e.endWidth(end)));
        double s1 = Math.max(0, Math.min(e.axisStart(end), s2 - 0.5));
        double[] p1 = new double[2];
        double[] p2 = new double[2];
        Geo.pointAt(e.line, e.cum, end == 0 ? s1 : len - s1, p1);
        Geo.pointAt(e.line, e.cum, end == 0 ? s2 : len - s2, p2);
        double dx = p2[0] - p1[0];
        double dy = p2[1] - p1[1];
        double l = Math.hypot(dx, dy);
        return l > 1e-9 ? new double[]{p1[0], p1[1], dx / l, dy / l} : new double[]{p1[0], p1[1], 1, 0};
    }

    /** Richtung eines Arms vom Knoten weg (siehe {@link #axis}). */
    double[] direction(int arm) {
        double[] a = axis(arm);
        return new double[]{a[2], a[3]};
    }

    // ------------------------------------------------------ Teilen, Verschmelzen

    /**
     * Knoten für einen Punkt: der nächste Knoten, wenn der nächste Skelettpunkt in
     * seiner Nähe oder in einer Verzweigung liegt, sonst ein neuer Knoten, der die
     * Kante dort teilt. −1, wenn es keine Kante gibt.
     */
    int place(double x, double y) {
        int best = -1;
        double[] hit = null;
        for (int i = 0; i < edges.size(); i++) {
            double[] h = Geo.nearest(edges.get(i).line, x, y);
            if (hit == null || h[3] < hit[3]) {
                hit = h;
                best = i;
            }
        }
        if (best < 0) {
            return -1;
        }
        Edge e = edges.get(best);
        double s = hit[2];
        double len = e.length();
        double snap = Math.max(0.5, 0.5 * e.widthAt(s));
        double lo = Math.max(e.span[0], Math.min(snap, 0.5 * len));
        double hi = Math.min(e.span[1], Math.max(len - snap, 0.5 * len));
        if (s <= lo || hi <= lo) {
            return s <= 0.5 * len || e.loop() ? e.a : e.b;
        }
        if (s >= hi) {
            return e.b;
        }
        return split(best, s);
    }

    /** Teilt Kante i bei Bogenlänge s; der neue Knoten hat Grad 2. */
    private int split(int i, double s) {
        Edge e = edges.get(i);
        double[] p = new double[2];
        Geo.pointAt(e.line, e.cum, s, p);
        int m = addNode(p[0], p[1], e.widthAt(s));
        Edge e1 = part(e, 0, s, e.a, m);
        Edge e2 = part(e, s, e.length(), m, e.b);
        edges.set(i, e1);
        edges.add(e2);
        return m;
    }

    private static Edge part(Edge e, double s0, double s1, int a, int b) {
        Polyline line = Geo.slice(e.line, e.cum, s0, s1);
        Edge r = new Edge();
        r.a = a;
        r.b = b;
        r.line = line;
        r.cum = Geo.arcLengths(line);
        r.width = new double[line.size()];
        for (int k = 0; k < line.size(); k++) {
            r.width[k] = e.widthAt(s0 + r.cum[k]);
        }
        r.axisFrom[0] = s0 <= 0 ? e.axisFrom[0] : 0;
        r.axisFrom[1] = s1 >= e.length() ? e.axisFrom[1] : 0;
        return r;
    }

    /**
     * Verschmilzt Knoten vom Grad 2 mit zwei verschiedenen Kanten, außer den
     * geschützten — nach dem Teilen eines reinen Rings bleibt so eine einzige
     * Schleife, die in einem Zug gestickt werden kann.
     */
    void mergeDegreeTwo(int keep1, int keep2) {
        boolean changed = true;
        while (changed) {
            changed = false;
            List<List<Integer>> arms = arms();
            for (int v = 0; v < nodes; v++) {
                List<Integer> list = arms.get(v);
                if (v == keep1 || v == keep2 || list.size() != 2 || (list.get(0) >> 1) == (list.get(1) >> 1)) {
                    continue;
                }
                merge(list.get(0), list.get(1));
                changed = true;
                break;
            }
        }
    }

    private void merge(int armIn, int armOut) {
        Edge e1 = oriented(edges.get(armIn >> 1), (armIn & 1) == 1);
        Edge e2 = oriented(edges.get(armOut >> 1), (armOut & 1) == 0);
        Polyline line = new Polyline(e1.line.size() + e2.line.size());
        line.addAll(e1.line, false);
        line.addAll(e2.line, true);
        double[] width = new double[line.size()];
        System.arraycopy(e1.width, 0, width, 0, e1.width.length);
        System.arraycopy(e2.width, 1, width, e1.width.length, e2.width.length - 1);
        Edge m = new Edge();
        m.a = e1.a;
        m.b = e2.b;
        m.line = line;
        m.cum = Geo.arcLengths(line);
        m.width = width;
        m.axisFrom[0] = e1.axisFrom[0];
        m.axisFrom[1] = e2.axisFrom[1];
        int hi = Math.max(armIn >> 1, armOut >> 1);
        int lo = Math.min(armIn >> 1, armOut >> 1);
        edges.remove(hi);
        edges.set(lo, m);
    }

    /** Die Kante so gerichtet, dass sie am gegebenen Ende beginnt bzw. endet. */
    private static Edge oriented(Edge e, boolean keep) {
        if (keep) {
            return e;
        }
        Edge r = new Edge();
        r.a = e.b;
        r.b = e.a;
        r.line = e.line.copy();
        r.line.reverse();
        r.cum = Geo.arcLengths(r.line);
        r.width = new double[e.width.length];
        for (int k = 0; k < r.width.length; k++) {
            r.width[k] = e.width[r.width.length - 1 - k];
        }
        r.axisFrom[0] = e.axisFrom[1];
        r.axisFrom[1] = e.axisFrom[0];
        return r;
    }

    // ------------------------------------------------------------------ Helfer

    private static void addDistinct(Polyline p, double x, double y) {
        if (p.isEmpty() || Math.abs(p.lastX() - x) > 1e-9 || Math.abs(p.lastY() - y) > 1e-9) {
            p.add(x, y);
        }
    }

    private static double median(double[] v) {
        double[] c = v.clone();
        Arrays.sort(c);
        return c[c.length / 2];
    }

    /**
     * Gleitendes Mittel über ±k Stützpunkte, {@code passes}-mal. Offene Folgen: das
     * Fenster schrumpft zu den Enden hin, die Endwerte bleiben. Ringe
     * ({@code ring}): der letzte Wert wiederholt den ersten und wird mitgeführt.
     */
    private static void boxSmooth(double[] v, int k, boolean ring, int passes) {
        int n = v.length;
        if (k <= 0 || n < 3) {
            return;
        }
        double[] tmp = new double[n];
        for (int pass = 0; pass < passes; pass++) {
            if (ring) {
                int m = n - 1;
                int kk = Math.min(k, (m - 1) / 2);
                for (int i = 0; i < m; i++) {
                    double s = 0;
                    for (int j = -kk; j <= kk; j++) {
                        s += v[Math.floorMod(i + j, m)];
                    }
                    tmp[i] = s / (2 * kk + 1);
                }
                tmp[m] = tmp[0];
            } else {
                for (int i = 0; i < n; i++) {
                    int kk = Math.min(k, Math.min(i, n - 1 - i));
                    double s = 0;
                    for (int j = -kk; j <= kk; j++) {
                        s += v[i + j];
                    }
                    tmp[i] = s / (2 * kk + 1);
                }
            }
            System.arraycopy(tmp, 0, v, 0, n);
        }
    }

    /**
     * Gleitendes Mittel (zwei Durchgänge, ±k Stützpunkte) über einen Linienzug. Ringe
     * ({@code ring}) werden offen mit wiederholtem Anfangspunkt übergeben.
     */
    static Polyline smoothLine(Polyline q, int k, boolean ring) {
        int n = q.size();
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = q.x(i);
            ys[i] = q.y(i);
        }
        boxSmooth(xs, k, ring, 2);
        boxSmooth(ys, k, ring, 2);
        Polyline out = new Polyline(n);
        for (int i = 0; i < n; i++) {
            out.add(xs[i], ys[i]);
        }
        return out;
    }

    // --------------------------------------------------------------- Rohgraph

    /** Skelettgraph zum Aufräumen: Knoten mit Löschmarke, Kanten als Pixelketten. */
    private static final class Raw {
        int n;
        double[] x;
        double[] y;
        double[] w;
        boolean[] dead;
        final List<RawEdge> edges = new ArrayList<>();

        Raw(SkelGraph sg, FloatField sdf) {
            n = sg.nodes.size();
            x = new double[n];
            y = new double[n];
            w = new double[n];
            dead = new boolean[n];
            for (SkelGraph.Node node : sg.nodes) {
                x[node.index] = node.x;
                y[node.index] = node.y;
                w[node.index] = Math.max(node.widthMm, 2 * sdf.sample(node.x, node.y));
            }
            for (SkelGraph.Edge e : sg.edges) {
                RawEdge re = new RawEdge();
                re.a = e.a.index;
                re.b = e.b.index;
                re.p = e.path.copy();
                re.w = new double[re.p.size()];
                for (int k = 0; k < re.w.length; k++) {
                    re.w[k] = Math.max(0, 2 * sdf.sample(re.p.x(k), re.p.y(k)));
                }
                edges.add(re);
            }
        }

        int[] degrees() {
            int[] deg = new int[n];
            for (RawEdge e : edges) {
                deg[e.a]++;
                deg[e.b]++;
            }
            return deg;
        }

        /** Entfernt Schleifen um Nadellöcher an Knoten, die noch weitere Kanten haben. */
        void dropTinyLoops() {
            int[] deg = degrees();
            edges.removeIf(e -> e.a == e.b && deg[e.a] > 2
                    && e.length() < Math.max(LOOP_MIN_MM, LOOP_WIDTHS * w[e.a]));
        }

        /** Legt dicht benachbarte Verzweigungen zusammen, die kürzeste Verbindung zuerst. */
        void contract() {
            while (true) {
                int[] deg = degrees();
                RawEdge best = null;
                double bestLen = Double.MAX_VALUE;
                for (RawEdge e : edges) {
                    if (e.a == e.b || deg[e.a] < 3 || deg[e.b] < 3) {
                        continue;
                    }
                    double len = e.length();
                    double lim = Math.max(JOIN_MIN_MM, JOIN_WIDTHS * Math.max(w[e.a], w[e.b]));
                    if (len < lim && len < bestLen) {
                        best = e;
                        bestLen = len;
                    }
                }
                if (best == null) {
                    return;
                }
                double[] mid = new double[2];
                double[] cum = Geo.arcLengths(best.p);
                Geo.pointAt(best.p, cum, 0.5 * cum[cum.length - 1], mid);
                int keep = best.a;
                int gone = best.b;
                edges.remove(best);
                for (RawEdge e : edges) {
                    if (e.a == gone) {
                        e.a = keep;
                    }
                    if (e.b == gone) {
                        e.b = keep;
                    }
                }
                for (RawEdge e : edges) {
                    if (e.a == keep) {
                        e.moveStart(mid[0], mid[1]);
                    }
                    if (e.b == keep) {
                        e.moveEnd(mid[0], mid[1]);
                    }
                }
                x[keep] = mid[0];
                y[keep] = mid[1];
                w[keep] = Math.max(w[keep], w[gone]);
                dead[gone] = true;
            }
        }

        /** Knoten vom Grad 2 mit zwei verschiedenen Kanten: die Kanten werden eine. */
        void mergeDegreeTwo() {
            boolean changed = true;
            while (changed) {
                changed = false;
                int[] deg = degrees();
                for (int v = 0; v < n && !changed; v++) {
                    if (dead[v] || deg[v] != 2) {
                        continue;
                    }
                    RawEdge e1 = null;
                    RawEdge e2 = null;
                    for (RawEdge e : edges) {
                        if (e.a == v || e.b == v) {
                            if (e1 == null) {
                                e1 = e;
                            } else {
                                e2 = e;
                            }
                        }
                    }
                    if (e1 == null || e2 == null || e1.a == e1.b) {
                        continue;
                    }
                    if (e1.b != v) {
                        e1.reverse();
                    }
                    if (e2.a != v) {
                        e2.reverse();
                    }
                    e1.p.addAll(e2.p, true);
                    e1.len = -1;
                    double[] wd = Arrays.copyOf(e1.w, e1.w.length + e2.w.length - 1);
                    System.arraycopy(e2.w, 1, wd, e1.w.length, e2.w.length - 1);
                    e1.w = wd;
                    e1.b = e2.b;
                    edges.remove(e2);
                    dead[v] = true;
                    changed = true;
                }
            }
        }
    }

    private static final class RawEdge {
        int a;
        int b;
        Polyline p;
        double[] w;
        /** Länge von {@link #p}, zwischengespeichert (−1 = neu messen) — contract() fragt sie je Runde ab. */
        double len = -1;

        double length() {
            if (len < 0) {
                len = p.length();
            }
            return len;
        }

        void moveStart(double x, double y) {
            if (Geo.dist(p.x(0), p.y(0), x, y) > 1e-9) {
                Polyline q = new Polyline(p.size() + 1);
                q.add(x, y);
                q.addAll(p, false);
                p = q;
                len = -1;
                double[] wd = new double[w.length + 1];
                wd[0] = w[0];
                System.arraycopy(w, 0, wd, 1, w.length);
                w = wd;
            }
        }

        void moveEnd(double x, double y) {
            if (Geo.dist(p.lastX(), p.lastY(), x, y) > 1e-9) {
                p.add(x, y);
                len = -1;
                w = Arrays.copyOf(w, w.length + 1);
                w[w.length - 1] = w[w.length - 2];
            }
        }

        void reverse() {
            p.reverse();
            len = -1;
            for (int i = 0, j = w.length - 1; i < j; i++, j--) {
                double t = w[i];
                w[i] = w[j];
                w[j] = t;
            }
            int t = a;
            a = b;
            b = t;
        }
    }
}
