package stick.fill;

import java.util.List;

import stick.geom.Geo;
import stick.geom.Polyline;

/**
 * Räumlicher Index über die Umrisse einer Fläche für {@link OutlineRun}: nächster Stützpunkt
 * und kleinster Abstand zu den noch offenen Umrissen.
 *
 * <p>Ohne Index sucht jede Anfrage alle Punkte aller Umrisse ab — bei einer Fläche mit
 * Tausenden Löchern und Dreifachstich-Kontur quadratisch viele Rechnungen (Minuten statt
 * Sekunden). Hier liegen Stützpunkte und Strecken in einem gleichmäßigen Zellraster; gesucht
 * wird ringweise um die Zelle des Anfragepunkts, bis kein unbesuchter Ring näher liegen kann.
 * Die Ergebnisse sind genau die der vollständigen Suche: dieselbe Rechnung je Strecke wie
 * {@link Geo#nearest}, derselbe Gleichstand-Entscheid (kleinere Umrissnummer, dann kleinerer
 * Punkt). Erledigte Umrisse werden beim Durchsuchen aus ihren Zellen geräumt.</p>
 */
final class LoopIndex {

    /** Einträge je Zelle, auf die die Zellgröße zielt. */
    private static final double ITEMS_PER_CELL = 8;
    private static final double MIN_CELL_MM = 0.25;
    private static final int MAX_CELLS = 1 << 22;
    /** Sicherheitsabstand gegen Rundung beim Abbruch der Ringsuche (mm). */
    private static final double EPS = 1e-9;

    private final List<Polyline> loops;
    private final boolean[] dead;
    private int alive;
    /** Kein Umriss vor diesem ist noch offen. */
    private int firstAlive;
    private final double x0;
    private final double y0;
    private final double cell;
    private final int cols;
    private final int rows;
    /** Stützpunkte je Zelle: (Umriss &lt;&lt; 32) | Punkt, Zelle c in [vStart[c], vStart[c] + vCount[c]). */
    private final int[] vStart;
    private final int[] vCount;
    private final long[] vItems;
    /** Strecken je Zelle: (Umriss &lt;&lt; 32) | Strecke i (Punkt i → i + 1), −1 = nur Punkt 0. */
    private final int[] sStart;
    private final int[] sCount;
    private final long[] sItems;

    LoopIndex(List<Polyline> loops) {
        this.loops = loops;
        this.dead = new boolean[loops.size()];
        this.alive = loops.size();
        double bx0 = Double.MAX_VALUE;
        double by0 = Double.MAX_VALUE;
        double bx1 = -Double.MAX_VALUE;
        double by1 = -Double.MAX_VALUE;
        long points = 0;
        for (Polyline p : loops) {
            for (int i = 0; i < p.size(); i++) {
                bx0 = Math.min(bx0, p.x(i));
                by0 = Math.min(by0, p.y(i));
                bx1 = Math.max(bx1, p.x(i));
                by1 = Math.max(by1, p.y(i));
            }
            points += p.size();
        }
        if (points == 0) {
            bx0 = by0 = bx1 = by1 = 0;
        }
        double w = Math.max(bx1 - bx0, MIN_CELL_MM);
        double h = Math.max(by1 - by0, MIN_CELL_MM);
        double c = Math.max(MIN_CELL_MM, Math.sqrt(w * h * ITEMS_PER_CELL / Math.max(1, points)));
        while ((Math.floor(w / c) + 1) * (Math.floor(h / c) + 1) > MAX_CELLS) {
            c *= 1.5;
        }
        this.cell = c;
        this.x0 = bx0;
        this.y0 = by0;
        this.cols = (int) Math.floor(w / c) + 1;
        this.rows = (int) Math.floor(h / c) + 1;
        int cells = cols * rows;

        vCount = new int[cells];
        sCount = new int[cells];
        for (int l = 0; l < loops.size(); l++) {
            Polyline p = loops.get(l);
            for (int i = 0; i < p.size(); i++) {
                vCount[cellOf(p.x(i), p.y(i))]++;
            }
            forSegmentCells(p, l, sCount, null, null);
        }
        vStart = starts(vCount);
        sStart = starts(sCount);
        vItems = new long[vStart[cells - 1] + vCount[cells - 1]];
        sItems = new long[sStart[cells - 1] + sCount[cells - 1]];
        int[] vFill = new int[cells];
        int[] sFill = new int[cells];
        for (int l = 0; l < loops.size(); l++) {
            Polyline p = loops.get(l);
            for (int i = 0; i < p.size(); i++) {
                int k = cellOf(p.x(i), p.y(i));
                vItems[vStart[k] + vFill[k]++] = item(l, i);
            }
            forSegmentCells(p, l, null, sFill, sItems);
        }
    }

    /** Anzahl der noch offenen Umrisse. */
    int remaining() {
        return alive;
    }

    /** Kleinste noch offene Umrissnummer (−1, wenn keiner mehr offen ist). */
    int first() {
        while (firstAlive < dead.length && dead[firstAlive]) {
            firstAlive++;
        }
        return firstAlive < dead.length ? firstAlive : -1;
    }

    /** Markiert den Umriss als erledigt. */
    void remove(int loop) {
        if (!dead[loop]) {
            dead[loop] = true;
            alive--;
        }
    }

    /**
     * Nächster Stützpunkt eines offenen Umrisses: {Umriss, Punkt} — bei gleichem Abstand der
     * kleinere Umriss, dann der kleinere Punkt; {@code null}, wenn keiner mehr offen ist.
     */
    int[] nearestVertex(double x, double y) {
        if (alive == 0) {
            return null;
        }
        int cx = floorCell(x - x0);
        int cy = floorCell(y - y0);
        double bestD = Double.MAX_VALUE;
        long best = -1;
        int[] ring = new int[4];
        for (int r = firstRing(cx, cy); r <= lastRing(cx, cy); r++) {
            if (best >= 0 && bestD + EPS < (r - 1) * cell) {
                break;
            }
            ringBounds(cx, cy, r, ring);
            for (int j = ring[2]; j <= ring[3]; j++) {
                // Oberste und unterste Zeile des Rings ganz, dazwischen nur die beiden Randspalten.
                boolean edgeRow = Math.abs(j - cy) == r;
                int last = edgeRow ? ring[1] : cx + r < cols ? cx + r : cx - r;
                for (int i = edgeRow ? ring[0] : cx - r >= 0 ? cx - r : cx + r; i <= last;
                     i += edgeRow ? 1 : 2 * r) {
                    int k = j * cols + i;
                    int end = vStart[k] + vCount[k];
                    for (int q = vStart[k]; q < end; ) {
                        long it = vItems[q];
                        int l = (int) (it >>> 32);
                        if (dead[l]) {
                            vItems[q] = vItems[--end];
                            vItems[end] = it;
                            vCount[k]--;
                            continue;
                        }
                        int v = (int) it;
                        Polyline p = loops.get(l);
                        double d = Geo.dist(x, y, p.x(v), p.y(v));
                        if (best < 0 || d < bestD || (d == bestD && it < best)) {
                            bestD = d;
                            best = it;
                        }
                        q++;
                    }
                }
            }
        }
        return best < 0 ? null : new int[]{(int) (best >>> 32), (int) best};
    }

    /**
     * Kleinster Abstand von (x, y) zu einem offenen Umriss — genau
     * {@code min(Geo.nearest(umriss, x, y)[3])} über alle offenen Umrisse;
     * {@link Double#MAX_VALUE}, wenn keiner mehr offen ist.
     */
    double gap(double x, double y) {
        return alive == 0 ? Double.MAX_VALUE : nearestSegment(x, y)[0];
    }

    /**
     * Der offene Umriss mit dem kleinsten Abstand {@code Geo.nearest(umriss, x, y)[3]}, bei
     * Gleichstand der kleinere; −1, wenn keiner mehr offen ist.
     */
    int nearestLoop(double x, double y) {
        return alive == 0 ? -1 : (int) nearestSegment(x, y)[1];
    }

    /** {Abstand, Umriss} des nächsten offenen Umrisses über seine Strecken (Gleichstand: kleinerer Umriss). */
    private double[] nearestSegment(double x, double y) {
        int cx = floorCell(x - x0);
        int cy = floorCell(y - y0);
        double best = Double.MAX_VALUE;
        int bestLoop = -1;
        int[] ring = new int[4];
        for (int r = firstRing(cx, cy); r <= lastRing(cx, cy); r++) {
            if (bestLoop >= 0 && best + EPS < (r - 1) * cell) {
                break;
            }
            ringBounds(cx, cy, r, ring);
            for (int j = ring[2]; j <= ring[3]; j++) {
                // Oberste und unterste Zeile des Rings ganz, dazwischen nur die beiden Randspalten.
                boolean edgeRow = Math.abs(j - cy) == r;
                int last = edgeRow ? ring[1] : cx + r < cols ? cx + r : cx - r;
                for (int i = edgeRow ? ring[0] : cx - r >= 0 ? cx - r : cx + r; i <= last;
                     i += edgeRow ? 1 : 2 * r) {
                    int k = j * cols + i;
                    int end = sStart[k] + sCount[k];
                    for (int q = sStart[k]; q < end; ) {
                        long it = sItems[q];
                        int l = (int) (it >>> 32);
                        if (dead[l]) {
                            sItems[q] = sItems[--end];
                            sItems[end] = it;
                            sCount[k]--;
                            continue;
                        }
                        // Wurzel je Strecke: min(√a, √b) = √min(a, b), und Gleichstände zählen wie bei
                        // Geo.nearest erst nach dem Wurzelziehen.
                        double d = Math.sqrt(distSq(loops.get(l), (int) it, x, y));
                        if (bestLoop < 0 || d < best || (d == best && l < bestLoop)) {
                            best = d;
                            bestLoop = l;
                        }
                        q++;
                    }
                }
            }
        }
        return new double[]{best, bestLoop};
    }

    /** Erster Ring (Tschebyschew-Abstand in Zellen) um (cx, cy), der Zellen des Rasters enthält. */
    private int firstRing(int cx, int cy) {
        return Math.max(Math.max(Math.max(0, -cx), cx - (cols - 1)), Math.max(-cy, cy - (rows - 1)));
    }

    /** Letzter Ring um (cx, cy) mit Zellen des Rasters. */
    private int lastRing(int cx, int cy) {
        return Math.max(Math.max(cx, cols - 1 - cx), Math.max(cy, rows - 1 - cy));
    }

    /** Spalten- und Zeilenbereich des Rings r im Raster: {i0, i1, j0, j1}. */
    private void ringBounds(int cx, int cy, int r, int[] out) {
        out[0] = Math.max(0, cx - r);
        out[1] = Math.min(cols - 1, cx + r);
        out[2] = Math.max(0, cy - r);
        out[3] = Math.min(rows - 1, cy + r);
    }

    /** Quadrat des Abstands zu Strecke {@code seg} (−1: zu Punkt 0) — Rechnung wie {@link Geo#nearest}. */
    private static double distSq(Polyline p, int seg, double x, double y) {
        if (seg < 0) {
            double d = Geo.dist(x, y, p.x(0), p.y(0));
            return d * d;
        }
        int j = (seg + 1) % p.size();
        double ax = p.x(seg);
        double ay = p.y(seg);
        double bx = p.x(j);
        double by = p.y(j);
        double t = Geo.projectOnSegment(x, y, ax, ay, bx, by);
        double qx = ax + t * (bx - ax);
        double qy = ay + t * (by - ay);
        return (qx - x) * (qx - x) + (qy - y) * (qy - y);
    }

    /**
     * Trägt Punkt 0 (als Eintrag −1) und jede Strecke des Umrisses in alle Zellen ihres
     * Rechtecks ein: zählend ({@code count}) oder füllend ({@code fill}, {@code items}).
     */
    private void forSegmentCells(Polyline p, int loop, int[] count, int[] fill, long[] items) {
        int n = p.size();
        if (n == 0) {
            return;
        }
        put(cellOf(p.x(0), p.y(0)), item(loop, -1), count, fill, items);
        int segs = p.closed && n > 1 ? n : n - 1;
        for (int s = 0; s < segs; s++) {
            int e = (s + 1) % n;
            int i0 = clampCol(floorCell(Math.min(p.x(s), p.x(e)) - x0));
            int i1 = clampCol(floorCell(Math.max(p.x(s), p.x(e)) - x0));
            int j0 = clampRow(floorCell(Math.min(p.y(s), p.y(e)) - y0));
            int j1 = clampRow(floorCell(Math.max(p.y(s), p.y(e)) - y0));
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) {
                    put(j * cols + i, item(loop, s), count, fill, items);
                }
            }
        }
    }

    private void put(int k, long it, int[] count, int[] fill, long[] items) {
        if (count != null) {
            count[k]++;
        } else {
            items[sStart[k] + fill[k]++] = it;
        }
    }

    private static long item(int loop, int index) {
        return ((long) loop << 32) | (index & 0xFFFFFFFFL);
    }

    private static int[] starts(int[] count) {
        int[] s = new int[count.length];
        for (int k = 1; k < count.length; k++) {
            s[k] = s[k - 1] + count[k - 1];
        }
        return s;
    }

    private int floorCell(double d) {
        double f = Math.floor(d / cell);
        return (int) Math.max(-(1 << 29), Math.min(1 << 29, f));
    }

    private int clampCol(int i) {
        return Math.max(0, Math.min(cols - 1, i));
    }

    private int clampRow(int j) {
        return Math.max(0, Math.min(rows - 1, j));
    }

    private int cellOf(double x, double y) {
        return clampRow(floorCell(y - y0)) * cols + clampCol(floorCell(x - x0));
    }
}
