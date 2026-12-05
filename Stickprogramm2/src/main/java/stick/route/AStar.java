package stick.route;

import java.util.Arrays;

/**
 * A* auf dem {@link CostGrid}: 8 Nachbarn, Schrittkosten = Schrittlänge × Mittel der
 * Faktoren beider Zellen, Oktil-Heuristik × kleinster Faktor (zulässig, weil kein
 * Faktor darunter liegt).
 *
 * <p>Gesucht wird in einem Fenster um a und b (Rand 4 mm + 25 % des Abstands). Da
 * jede Zelle passierbar ist, gibt es im Fenster immer einen Weg. Das Fenster wird
 * verdoppelt, wenn der Weg seinen Rand berührt (draußen liegt vermutlich ein
 * billigerer Umweg), und höchstens {@link #MAX_WIDEN}-mal, wenn der Weg mehr kostet,
 * als jeder Weg über das Fenster hinaus mindestens kosten müsste — etwa wenn eine
 * genähte Reihe quer durchs ganze Fenster läuft und der Umweg um ihr Ende herum
 * außerhalb liegt. Unbegrenzt darf diese zweite Regel nicht greifen: Über blankem
 * Stoff (Faktor 20) scheitert die Schranke fast immer, und die Suche liefe dann
 * jedes Mal über das ganze Raster. Der Weg ist also optimal im letzten Fenster, nicht
 * zwingend im ganzen Raster.</p>
 *
 * <p>Die Suchfelder werden einmal je Raster angelegt und über Generationsmarken
 * wiederverwendet: Die Planung ruft die Suche tausendfach auf, ein Löschen der
 * Felder je Aufruf kostete mehr als die Suche selbst.</p>
 */
public final class AStar {

    /** Fensterrand um a und b. */
    public static final double MARGIN_MM = 4.0;
    /** Zusätzlicher Fensterrand als Anteil des Abstands a–b. */
    public static final double MARGIN_SHARE = 0.25;
    /**
     * So oft wird das Fenster höchstens verdoppelt, nur weil draußen ein billigerer Weg
     * liegen könnte. Gemessen (800 × 600 Zellen): Eine Verdopplung findet den Umweg um
     * quer liegende genähte Reihen und kostet in der Fläche 0,25 → 0,47 ms je Weg; eine
     * zweite brachte bei Wegen in der Fläche und bei Brücken nichts mehr, verdoppelte
     * aber deren Zeit noch einmal.
     */
    public static final int MAX_WIDEN = 1;

    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DY = {0, 0, 1, -1, 1, -1, 1, -1};
    private static final double SQRT2 = Math.sqrt(2);

    private final CostGrid grid;
    private final int cols;
    private final int rows;
    private final double[] dist;
    /** 2·gen: offen (dist gültig), 2·gen + 1: abgeschlossen; alles andere: unbesucht. */
    private final int[] stamp;
    /** Richtung (Index in DX/DY), aus der die Zelle erreicht wurde. */
    private final byte[] from;
    private int gen;

    /** Indexversatz und halbe Schrittlänge (mm) je Richtung. */
    private final int[] delta = new int[8];
    private final double[] halfStep = new double[8];

    private int[] heapCell = new int[1024];
    private double[] heapF = new double[1024];
    private double[] heapG = new double[1024];
    private int heapSize;

    private double lastCost;

    public AStar(CostGrid grid) {
        this.grid = grid;
        this.cols = grid.cols();
        this.rows = grid.rows();
        int cells = cols * rows;
        this.dist = new double[cells];
        this.stamp = new int[cells];
        this.from = new byte[cells];
        for (int d = 0; d < 8; d++) {
            delta[d] = DY[d] * cols + DX[d];
            halfStep[d] = 0.5 * grid.cellMm() * (d < 4 ? 1 : SQRT2);
        }
    }

    /**
     * Günstigster Zellweg von (acx, acy) nach (bcx, bcy), beide Enden eingeschlossen,
     * als Zellindizes {@code cy · cols + cx}.
     */
    public int[] find(int acx, int acy, int bcx, int bcy) {
        int span = Math.max(Math.abs(bcx - acx), Math.abs(bcy - acy));
        int margin = (int) Math.ceil(MARGIN_MM / grid.cellMm() + MARGIN_SHARE * span);
        int widened = 0;
        while (true) {
            int wx0 = Math.max(0, Math.min(acx, bcx) - margin);
            int wy0 = Math.max(0, Math.min(acy, bcy) - margin);
            int wx1 = Math.min(cols - 1, Math.max(acx, bcx) + margin);
            int wy1 = Math.min(rows - 1, Math.max(acy, bcy) + margin);
            int[] path = search(acx, acy, bcx, bcy, wx0, wy0, wx1, wy1);
            boolean whole = wx0 == 0 && wy0 == 0 && wx1 == cols - 1 && wy1 == rows - 1;
            if (whole) {
                return path;
            }
            if (!touchesWindow(path, wx0, wy0, wx1, wy1)) {
                if (widened >= MAX_WIDEN || lastCost <= exitBound(bcx, bcy, wx0, wy0, wx1, wy1) + 1e-9) {
                    return path;
                }
                widened++;
            }
            margin *= 2;
        }
    }

    /** Kosten (mm × Faktor) des zuletzt gefundenen Wegs. */
    public double lastCost() {
        return lastCost;
    }

    private int[] search(int acx, int acy, int bcx, int bcy, int wx0, int wy0, int wx1, int wy1) {
        nextGeneration();
        int open = 2 * gen;
        int closed = open + 1;
        float[] fac = grid.cellFactors();
        double hScale = grid.cellMm() * CostGrid.MIN_FACTOR;
        int start = acy * cols + acx;
        int goal = bcy * cols + bcx;
        heapSize = 0;
        dist[start] = 0;
        stamp[start] = open;
        push(start, heuristic(acx, acy, bcx, bcy, hScale), 0);
        while (heapSize > 0) {
            int k = pop();
            if (stamp[k] == closed) {
                continue;
            }
            stamp[k] = closed;
            if (k == goal) {
                break;
            }
            int cy = k / cols;
            int cx = k - cy * cols;
            boolean inner = cx > wx0 && cx < wx1 && cy > wy0 && cy < wy1;
            double fk = fac[k];
            double gk = dist[k];
            for (int d = 0; d < 8; d++) {
                int nx = cx + DX[d];
                int ny = cy + DY[d];
                if (!inner && (nx < wx0 || ny < wy0 || nx > wx1 || ny > wy1)) {
                    continue;
                }
                int nk = k + delta[d];
                int s = stamp[nk];
                if (s == closed) {
                    continue;
                }
                double ng = gk + halfStep[d] * (fk + fac[nk]);
                if (s != open || ng < dist[nk]) {
                    dist[nk] = ng;
                    stamp[nk] = open;
                    from[nk] = (byte) d;
                    push(nk, ng + heuristic(nx, ny, bcx, bcy, hScale), ng);
                }
            }
        }
        lastCost = dist[goal];
        int len = 1;
        for (int k = goal; k != start; len++) {
            k -= delta[from[k]];
        }
        int[] path = new int[len];
        int k = goal;
        for (int i = len - 1; i >= 0; i--) {
            path[i] = k;
            if (k != start) {
                k -= delta[from[k]];
            }
        }
        return path;
    }

    private static double heuristic(int x, int y, int bx, int by, double scale) {
        return scale * octile(Math.abs(x - bx), Math.abs(y - by));
    }

    /**
     * Untere Schranke für jeden Weg a→b, der das Fenster verlässt. Er tut das über
     * eine Randzelle e: Bis e kostet er mindestens deren Abstand g(e) im Fenster,
     * danach mindestens Oktil(e, b an der Außenlinie gespiegelt) × Zelle × kleinster
     * Faktor. Es genügen die abgeschlossenen Randzellen: Für alle anderen gilt bei
     * konsistenter Heuristik schon g + h ≥ Wegkosten, über sie wird es nicht billiger.
     * Seiten am Rasterrand zählen nicht — dort gibt es kein Draußen.
     */
    private double exitBound(int bx, int by, int wx0, int wy0, int wx1, int wy1) {
        int closed = 2 * gen + 1;
        double scale = grid.cellMm() * CostGrid.MIN_FACTOR;
        double best = Double.POSITIVE_INFINITY;
        for (int y = wy0; y <= wy1; y++) {
            int k0 = y * cols + wx0;
            if (wx0 > 0 && stamp[k0] == closed) {
                best = Math.min(best, dist[k0] + scale * octile(bx - wx0 + 2, Math.abs(y - by)));
            }
            int k1 = y * cols + wx1;
            if (wx1 < cols - 1 && stamp[k1] == closed) {
                best = Math.min(best, dist[k1] + scale * octile(wx1 + 2 - bx, Math.abs(y - by)));
            }
        }
        for (int x = wx0; x <= wx1; x++) {
            int k0 = wy0 * cols + x;
            if (wy0 > 0 && stamp[k0] == closed) {
                best = Math.min(best, dist[k0] + scale * octile(Math.abs(x - bx), by - wy0 + 2));
            }
            int k1 = wy1 * cols + x;
            if (wy1 < rows - 1 && stamp[k1] == closed) {
                best = Math.min(best, dist[k1] + scale * octile(Math.abs(x - bx), wy1 + 2 - by));
            }
        }
        return best;
    }

    private static double octile(int dx, int dy) {
        return Math.max(dx, dy) + (SQRT2 - 1) * Math.min(dx, dy);
    }

    private boolean touchesWindow(int[] path, int wx0, int wy0, int wx1, int wy1) {
        for (int k : path) {
            int x = k % cols;
            int y = k / cols;
            if ((x == wx0 && wx0 > 0) || (y == wy0 && wy0 > 0) || (x == wx1 && wx1 < cols - 1)
                    || (y == wy1 && wy1 < rows - 1)) {
                return true;
            }
        }
        return false;
    }

    private void nextGeneration() {
        if (gen >= Integer.MAX_VALUE / 2 - 1) {
            Arrays.fill(stamp, 0);
            gen = 0;
        }
        gen++;
    }

    // ------------------------------------------------------------------ Binärheap
    // Schlüssel f aufsteigend, bei Gleichstand größeres g zuerst (näher am Ziel):
    // Auf gleichmäßiger Fläche haben sonst sehr viele Zellen dasselbe f.
    // Einträge werden nicht umsortiert, sondern neu eingefügt; veraltete überspringt
    // die Suche beim Entnehmen (Zelle schon abgeschlossen).

    private boolean before(double f, double g, int j) {
        return f < heapF[j] || (f == heapF[j] && g > heapG[j]);
    }

    private void push(int cellIndex, double f, double g) {
        if (heapSize == heapCell.length) {
            int cap = heapSize * 2;
            heapCell = Arrays.copyOf(heapCell, cap);
            heapF = Arrays.copyOf(heapF, cap);
            heapG = Arrays.copyOf(heapG, cap);
        }
        int i = heapSize++;
        while (i > 0) {
            int p = (i - 1) >>> 1;
            if (!before(f, g, p)) {
                break;
            }
            heapCell[i] = heapCell[p];
            heapF[i] = heapF[p];
            heapG[i] = heapG[p];
            i = p;
        }
        heapCell[i] = cellIndex;
        heapF[i] = f;
        heapG[i] = g;
    }

    private int pop() {
        int top = heapCell[0];
        int n = --heapSize;
        if (n > 0) {
            int cell = heapCell[n];
            double f = heapF[n];
            double g = heapG[n];
            int i = 0;
            while (true) {
                int m = 2 * i + 1;
                if (m >= n) {
                    break;
                }
                if (m + 1 < n && before(heapF[m + 1], heapG[m + 1], m)) {
                    m++;
                }
                // Platz n hält noch das umgesetzte letzte Element.
                if (!before(heapF[m], heapG[m], n)) {
                    break;
                }
                heapCell[i] = heapCell[m];
                heapF[i] = heapF[m];
                heapG[i] = heapG[m];
                i = m;
            }
            heapCell[i] = cell;
            heapF[i] = f;
            heapG[i] = g;
        }
        return top;
    }
}
