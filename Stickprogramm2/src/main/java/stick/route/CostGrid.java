package stick.route;

import java.util.Arrays;

import stick.geom.Polyline;
import stick.raster.Grid;
import stick.stitch.StitchPath;

/**
 * Wegkosten für Verbindungsfaden über das ganze Muster.
 *
 * <p>Ein grobes Raster (Zellgröße {@link #cellMm()}, Voreinstellung 0,25 mm) über
 * der Arbeitsfläche. Jede Zelle weiß, welcher Farbebene sie gehört, ob sie am Rand
 * einer Fläche liegt und ob dort schon Faden liegt. Daraus ergibt sich, was ein
 * Millimeter Verbindungsfaden durch diese Zelle „kostet": wenig, wenn später noch
 * darübergestickt wird (verdeckt), viel auf fertiger Naht und am meisten auf
 * blankem Stoff.</p>
 *
 * <p>Kostenfaktoren je mm (benannte Konstanten, siehe SPEC §6):
 * eigene, noch offene, deckend gefüllte Fläche 1 (am Rand ×2); spätere deckende
 * Farbe 1,5 (×2, wenn diese deutlich heller ist); eigene, nicht deckende Fläche 4;
 * auf eigener fertiger Naht 6; auf fremder fertiger Naht 12; blanker Stoff 20.
 * Wo später noch Naht darüberkommt, zählt schon liegender Faden nicht: früherer
 * Faden in der eigenen Fläche (Überlappungsstreifen) kostet wie deren Rand, jeder
 * Faden in einer späteren deckenden Farbe wie diese.</p>
 *
 * <p>„Genäht" wird in zwei Bitmengen geführt: irgendwann genäht und von der aktuellen
 * Ebene genäht. Wechselt die aktuelle Ebene, zählt alles Bisherige als fremde Naht.</p>
 *
 * <p>Nicht threadsicher: eine Instanz gehört genau einer Planung.</p>
 */
public final class CostGrid {

    /** Eigene, noch offene, deckende Fläche: Die Verbindung verschwindet unter den eigenen Reihen. */
    public static final double OWN_UNSEWN = 1.0;
    /** Aufschlag in der Randzone der eigenen Fläche — dort schaut Faden leicht heraus. */
    public static final double EDGE = 2.0;
    /** Spätere deckende Farbe: verdeckt, aber erst nach dem Farbwechsel. */
    public static final double LATER = 1.5;
    /** Aufschlag, wenn die spätere Farbe deutlich heller ist: dunkler Faden scheint durch. */
    public static final double LIGHTER = 2.0;
    /** Eigene, nicht deckende Fläche (Linie, Kontur): nur teilweise überdeckt. */
    public static final double OWN_LINE = 4.0;
    /** Auf schon genähtem Faden der eigenen Farbe. */
    public static final double ON_TOP_OWN = 6.0;
    /** Auf schon genähtem Faden einer anderen Farbe. */
    public static final double ON_TOP_OTHER = 12.0;
    /** Blanker Stoff oder eine frühere, nicht deckende Ebene. */
    public static final double BARE = 20.0;
    /** Kleinster vorkommender Faktor — Maßstab der A*-Heuristik. */
    public static final double MIN_FACTOR = OWN_UNSEWN;
    /** Breite der Randzone. */
    public static final double EDGE_MM = 0.3;
    /** Ab diesem Helligkeitsunterschied ΔL* gilt eine spätere Farbe als deutlich heller. */
    public static final double LIGHTER_DELTA_L = 35;
    /** Höchstzahl der Zellen; größere Muster bekommen gröbere Zellen. */
    public static final int MAX_CELLS = 4_000_000;

    /** Klassen für {@link #classify}. */
    private static final byte HIDDEN = 0;
    private static final byte ON_TOP = 1;
    private static final byte BARE_FABRIC = 2;
    /** Zellzustände: offen, offen am Rand, von der aktuellen Ebene genäht, früher genäht. */
    private static final int OPEN = 0;
    private static final int OPEN_EDGE = 1;
    private static final int SEWN_OWN = 2;
    private static final int SEWN_OTHER = 3;
    private static final int STATES = 4;

    private final double x0;
    private final double y0;
    private final double cell;
    private final int cols;
    private final int rows;
    private final int layers;
    private final short[] owner;
    private final long[] edge;
    /**
     * Zellen, deren Mitte Stoff ist und die nur über ein Randpixel einer Ebene gehören
     * ({@link #sampleOwners}). Der Faden einer späteren Farbe deckt sie nicht sicher: Ihre
     * Naht liegt bis zu einer halben Zelle neben der Zellmitte.
     */
    private final long[] weak;
    private final long[] sewn;
    private final long[] sewnCur;
    private final int[] order;
    private final boolean[] covers;
    private final double[] lightness;
    /** Faktor und Klasse je (Eigentümer + 1) · STATES + Zustand; neu berechnet bei jeder Ebenenänderung. */
    private final double[] factors;
    private final byte[] classes;
    /** Je Eigentümer + 1: bleibt Faden dort sichtbar ({@link #visibleAt})? */
    private final boolean[] visible;
    /**
     * Faktor je Zelle, aus Tabelle und Zustand vorberechnet: A* liest ihn für jede
     * Nachbarzelle, und ein einzelner Feldzugriff ist dort deutlich schneller als
     * Eigentümer, drei Bitmengen und Tabelle. Nach Tabellenänderungen erst beim
     * nächsten Lesen neu aufgebaut ({@link #stale}), weil die Planung mehrere
     * Ebenen nacheinander einstellt.
     */
    private final float[] cellFactor;
    private boolean stale = true;
    private int current = -1;

    /**
     * @param work   Arbeitsraster der Farbebenen (Pixelraster der LabelMap)
     * @param owner  je Pixel von {@code work}: Index der Farbebene nach dem Überlappen, −1 = Stoff
     * @param layers Anzahl Farbebenen
     * @param cellMm gewünschte Zellgröße; wird vergrößert, falls sonst mehr als 4 Mio. Zellen entstünden
     */
    public CostGrid(Grid work, int[] owner, int layers, double cellMm) {
        if (owner.length != work.size()) {
            throw new IllegalArgumentException("Eigentümerfeld " + owner.length + " passt nicht zu " + work);
        }
        if (layers < 0 || layers >= Short.MAX_VALUE || !(cellMm > 0)) {
            throw new IllegalArgumentException("Ungültige Ebenenzahl " + layers + " oder Zellgröße " + cellMm);
        }
        double wMm = work.widthMm();
        double hMm = work.heightMm();
        double c = cellMm;
        if (Math.ceil(wMm / c) * Math.ceil(hMm / c) > MAX_CELLS) {
            c = Math.sqrt(wMm * hMm / MAX_CELLS);
            while (Math.ceil(wMm / c) * Math.ceil(hMm / c) > MAX_CELLS) {
                c *= 1.01;
            }
        }
        this.cell = c;
        this.x0 = work.x0;
        this.y0 = work.y0;
        this.cols = Math.max(1, (int) Math.ceil(wMm / c));
        this.rows = Math.max(1, (int) Math.ceil(hMm / c));
        this.layers = layers;
        int cells = cols * rows;
        int words = (cells + 63) >>> 6;
        this.owner = new short[cells];
        this.cellFactor = new float[cells];
        this.edge = new long[words];
        this.weak = new long[words];
        this.sewn = new long[words];
        this.sewnCur = new long[words];
        this.order = new int[layers];
        this.covers = new boolean[layers];
        this.lightness = new double[layers];
        Arrays.fill(order, Integer.MAX_VALUE);
        this.factors = new double[(layers + 1) * STATES];
        this.classes = new byte[(layers + 1) * STATES];
        this.visible = new boolean[layers + 1];
        sampleOwners(work, owner);
        markEdges();
        updateTable();
    }

    /** Stickreihenfolge, Deckkraft und Garnfarbe einer Ebene festlegen (vor dem Planen). */
    public void setLayerInfo(int layer, int sewOrder, boolean covers, int threadRgb) {
        order[layer] = sewOrder;
        this.covers[layer] = covers;
        lightness[layer] = lightness(threadRgb);
        updateTable();
    }

    /** Die Ebene, die gerade gestickt wird — bestimmt, was „eigen", „später" und „früher" heißt. */
    public void setCurrent(int layer) {
        if (layer != current) {
            Arrays.fill(sewnCur, 0L);
            current = layer;
            updateTable();
        }
    }

    public int current() {
        return current;
    }

    /** Markiert die Strecken [from, to) von {@code p} als genäht (Fadenbreite {@code widthMm}). */
    public void markSewn(StitchPath p, int from, int to, double widthMm) {
        double r = widthMm / 2 + cell / 2;
        if (to - from == 1) {
            markCapsule(p.x(from), p.y(from), p.x(from), p.y(from), r);
        }
        for (int i = from; i + 1 < to; i++) {
            markCapsule(p.x(i), p.y(i), p.x(i + 1), p.y(i + 1), r);
        }
    }

    /** Markiert einen Linienzug als genäht. */
    public void markSewn(Polyline p, double widthMm) {
        int n = p.size();
        double r = widthMm / 2 + cell / 2;
        if (n == 1) {
            markCapsule(p.x(0), p.y(0), p.x(0), p.y(0), r);
        }
        int segs = p.closed && n > 2 ? n : n - 1;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            markCapsule(p.x(i), p.y(i), p.x(j), p.y(j), r);
        }
    }

    /** Kostenfaktor je mm der Zelle (cx, cy) für die aktuelle Ebene. */
    public double factor(int cx, int cy) {
        return factorAt(cy * cols + cx);
    }

    /** Kosten eines Linienzugs (Länge × Faktor, in Schritten von höchstens einer halben Zelle abgetastet). */
    public double pathCost(Polyline p) {
        double sum = 0;
        int n = p.size();
        int segs = p.closed && n > 2 ? n : n - 1;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            sum += segmentCost(p.x(i), p.y(i), p.x(j), p.y(j));
        }
        return sum;
    }

    /**
     * Wo ein Linienzug zum jetzigen Zeitpunkt läge, in mm:
     * {verdeckt (wird später überstickt), obenauf (auf fertiger Naht), blank (Stoff)}.
     * Außerdem als vierter Wert die längste zusammenhängende Strecke auf blankem Stoff
     * und als fünfter die längste zusammenhängend sichtbare: auf Stoff oder auf einer
     * anderen Farbe, die nicht mehr überstickt wird ({@link #visibleAt}). Ein dunkler
     * Faden über fertiger roter Füllung fällt so auf wie einer auf dem Stoff.
     */
    public double[] classify(Polyline p) {
        double[] res = new double[5];
        double run = 0;
        double seen = 0;
        int n = p.size();
        int segs = p.closed && n > 2 ? n : n - 1;
        double step = cell / 2;
        for (int i = 0; i < segs; i++) {
            int j = (i + 1) % n;
            double ax = p.x(i);
            double ay = p.y(i);
            double dx = p.x(j) - ax;
            double dy = p.y(j) - ay;
            double len = Math.hypot(dx, dy);
            int pieces = Math.max(1, (int) Math.ceil(len / step));
            double piece = len / pieces;
            for (int k = 0; k < pieces; k++) {
                double t = (k + 0.5) / pieces;
                int idx = index(ax + t * dx, ay + t * dy);
                byte cls = classes[(owner[idx] + 1) * STATES + state(idx)];
                res[cls] += piece;
                if (cls == BARE_FABRIC) {
                    run += piece;
                    res[3] = Math.max(res[3], run);
                } else {
                    run = 0;
                }
                if (visible[owner[idx] + 1] || weakLater(idx)) {
                    seen += piece;
                    res[4] = Math.max(res[4], seen);
                } else {
                    seen = 0;
                }
            }
        }
        return res;
    }

    /**
     * Bliebe Faden in der Zelle (cx, cy) sichtbar? Ja, außer die Zelle gehört der
     * aktuellen Ebene (ihre Naht deckt ihn oder liegt schon darunter) oder einer später
     * gestickten deckenden Ebene. Hängt nur vom Eigentümer ab, nicht vom Genäht-Zustand:
     * Faden auf früherer Stickerei ist so sichtbar wie auf Stoff.
     */
    public boolean visibleAt(int cx, int cy) {
        return visible[owner[cy * cols + cx] + 1];
    }

    /**
     * Gehört die Zelle (cx, cy) einer später gestickten, deckenden Ebene — wird dort noch
     * übergestickt? Nicht bei Zellen, die nur ein Randpixel dieser Ebene enthalten.
     */
    public boolean coveredLater(int cx, int cy) {
        int k = cy * cols + cx;
        int o = owner[k];
        return o >= 0 && o != current && covers[o] && isLater(o) && (weak[k >>> 6] & (1L << k)) == 0;
    }

    /** Randzelle ({@link #weak}) einer später gestickten deckenden Ebene: dort bleibt Faden sichtbar. */
    private boolean weakLater(int k) {
        int o = owner[k];
        return (weak[k >>> 6] & (1L << k)) != 0 && o >= 0 && o != current && covers[o] && isLater(o);
    }

    public double cellMm() {
        return cell;
    }

    public int cols() {
        return cols;
    }

    public int rows() {
        return rows;
    }

    /** Ebene der Zelle (−1 = Stoff). */
    public int ownerAt(int cx, int cy) {
        return owner[cy * cols + cx];
    }

    /** Liegt der Punkt (mm) im Raster? */
    public boolean contains(double xMm, double yMm) {
        double fx = Math.floor((xMm - x0) / cell);
        double fy = Math.floor((yMm - y0) / cell);
        return fx >= 0 && fx < cols && fy >= 0 && fy < rows;
    }

    /**
     * Ebene am Punkt (mm), ohne zu klemmen: außerhalb des Rasters −1 (Stoff) — anders als
     * {@code ownerAt(cellX(x), cellY(y))}, das dort die Randzelle meldet.
     */
    public int ownerAtMm(double xMm, double yMm) {
        return contains(xMm, yMm) ? ownerAt(cellX(xMm), cellY(yMm)) : -1;
    }

    public boolean isSewn(int cx, int cy) {
        int k = cy * cols + cx;
        return (sewn[k >>> 6] & (1L << k)) != 0;
    }

    /** Zelle, in der der Punkt (mm) liegt, geklemmt ins Raster: {cx, cy}. */
    public int[] cellOf(double xMm, double yMm) {
        return new int[]{cellX(xMm), cellY(yMm)};
    }

    /** Mittelpunkt der Zelle in mm: {x, y}. */
    public double[] centerOf(int cx, int cy) {
        return new double[]{centerX(cx), centerY(cy)};
    }

    /** Spalte der Zelle, in der x (mm) liegt, geklemmt — ohne Objekt, für heiße Schleifen. */
    public int cellX(double xMm) {
        int c = (int) Math.floor((xMm - x0) / cell);
        return c < 0 ? 0 : Math.min(cols - 1, c);
    }

    /** Zeile der Zelle, in der y (mm) liegt, geklemmt. */
    public int cellY(double yMm) {
        int c = (int) Math.floor((yMm - y0) / cell);
        return c < 0 ? 0 : Math.min(rows - 1, c);
    }

    public double centerX(int cx) {
        return x0 + (cx + 0.5) * cell;
    }

    public double centerY(int cy) {
        return y0 + (cy + 0.5) * cell;
    }

    /** Kopie des Genäht-Zustands, um Varianten durchzuspielen. */
    public long[] saveSewn() {
        long[] s = Arrays.copyOf(sewn, 2 * sewn.length);
        System.arraycopy(sewnCur, 0, s, sewn.length, sewnCur.length);
        return s;
    }

    public void restoreSewn(long[] state) {
        if (state.length != 2 * sewn.length) {
            throw new IllegalArgumentException("Zustand passt nicht zu diesem Kostenraster");
        }
        System.arraycopy(state, 0, sewn, 0, sewn.length);
        System.arraycopy(state, sewn.length, sewnCur, 0, sewnCur.length);
        stale = true;
    }

    // ------------------------------------------------------------ paketintern

    /** Faktor der Zelle mit linearem Index k = cy · cols + cx. */
    double factorAt(int k) {
        return cellFactors()[k];
    }

    /** Faktor je Zelle (Index cy · cols + cx), aktuell; nur lesen. */
    float[] cellFactors() {
        if (stale) {
            for (int c = 0; c < cellFactor.length; c++) {
                cellFactor[c] = (float) factors[(owner[c] + 1) * STATES + state(c)];
            }
            stale = false;
        }
        return cellFactor;
    }

    /** Größter Faktor entlang der Strecke ab (abgetastet in halben Zellen, Endpunkte eingeschlossen). */
    double maxFactor(double ax, double ay, double bx, double by) {
        double len = Math.hypot(bx - ax, by - ay);
        int pieces = Math.max(1, (int) Math.ceil(len / (cell / 2)));
        double m = 0;
        for (int k = 0; k <= pieces; k++) {
            double t = (double) k / pieces;
            m = Math.max(m, factorAt(index(ax + t * (bx - ax), ay + t * (by - ay))));
        }
        return m;
    }

    /** Kosten der Strecke ab: Teilstücke von höchstens einer halben Zelle, Faktor in deren Mitte. */
    double segmentCost(double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double len = Math.hypot(dx, dy);
        int pieces = Math.max(1, (int) Math.ceil(len / (cell / 2)));
        double sum = 0;
        for (int k = 0; k < pieces; k++) {
            double t = (k + 0.5) / pieces;
            sum += factorAt(index(ax + t * dx, ay + t * dy));
        }
        return sum * len / pieces;
    }

    int index(double xMm, double yMm) {
        return cellY(yMm) * cols + cellX(xMm);
    }

    // ------------------------------------------------------------------ intern

    private int state(int k) {
        int w = k >>> 6;
        long bit = 1L << k;
        if ((sewn[w] & bit) != 0) {
            return (sewnCur[w] & bit) != 0 ? SEWN_OWN : SEWN_OTHER;
        }
        return (edge[w] & bit) != 0 ? OPEN_EDGE : OPEN;
    }

    /**
     * Eigentümer je Zelle = Eigentümer des Pixels in der Zellmitte. Ist das Stoff,
     * aber ein anderes Pixel der Zelle gehört einer Ebene, gilt die Zelle als deren:
     * Sonst fielen 1–2 px dünne Linien, die keine Zellmitte treffen, aus dem Raster.
     */
    private void sampleOwners(Grid work, int[] px) {
        for (int cy = 0; cy < rows; cy++) {
            int j = clamp(work.row(centerY(cy)), work.h);
            int pj0 = clamp((int) Math.ceil((y0 + cy * cell - work.y0) * work.ppm - 0.5), work.h);
            int pj1 = clamp((int) Math.ceil((y0 + (cy + 1) * cell - work.y0) * work.ppm - 0.5) - 1, work.h);
            for (int cx = 0; cx < cols; cx++) {
                int i = clamp(work.col(centerX(cx)), work.w);
                int o = px[j * work.w + i];
                if (o < 0) {
                    int pi0 = clamp((int) Math.ceil((x0 + cx * cell - work.x0) * work.ppm - 0.5), work.w);
                    int pi1 = clamp((int) Math.ceil((x0 + (cx + 1) * cell - work.x0) * work.ppm - 0.5) - 1, work.w);
                    o = nearestOwned(work, px, i, j, pi0, pi1, pj0, pj1);
                    if (o >= 0) {
                        int k = cy * cols + cx;
                        weak[k >>> 6] |= 1L << k;
                    }
                }
                if (o >= layers) {
                    throw new IllegalArgumentException("Ebene " + o + " im Eigentümerfeld, aber nur " + layers + " Ebenen");
                }
                owner[cy * cols + cx] = (short) Math.max(-1, o);
            }
        }
    }

    /** Ebene des zur Mitte (ci, cj) nächsten Nicht-Stoff-Pixels im Pixelrechteck, sonst −1. */
    private static int nearestOwned(Grid work, int[] px, int ci, int cj, int i0, int i1, int j0, int j1) {
        int best = -1;
        int bestD = Integer.MAX_VALUE;
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                int o = px[j * work.w + i];
                int d = (i - ci) * (i - ci) + (j - cj) * (j - cj);
                if (o >= 0 && d < bestD) {
                    bestD = d;
                    best = o;
                }
            }
        }
        return best;
    }

    /** Randzone: Zellen, deren Mitte höchstens {@link #EDGE_MM} von einer fremden Zelle entfernt ist. */
    private void markEdges() {
        double reach = (EDGE_MM + cell / 2) / cell;
        int r = (int) Math.floor(reach);
        int[] offX = new int[(2 * r + 1) * (2 * r + 1)];
        int[] offY = new int[offX.length];
        int nOff = 0;
        for (int dy = -r; dy <= r; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                if ((dx != 0 || dy != 0) && Math.hypot(dx, dy) <= reach + 1e-9) {
                    offX[nOff] = dx;
                    offY[nOff] = dy;
                    nOff++;
                }
            }
        }
        for (int cy = 0; cy < rows; cy++) {
            for (int cx = 0; cx < cols; cx++) {
                int k = cy * cols + cx;
                int o = owner[k];
                for (int m = 0; m < nOff; m++) {
                    int nx = cx + offX[m];
                    int ny = cy + offY[m];
                    int no = nx < 0 || ny < 0 || nx >= cols || ny >= rows ? -1 : owner[ny * cols + nx];
                    if (no != o) {
                        edge[k >>> 6] |= 1L << k;
                        break;
                    }
                }
            }
        }
    }

    /**
     * Setzt alle Zellen, deren Mitte in der „Kapsel" um die Strecke ab mit Radius r
     * liegt. Je Zellzeile ist der Schnitt mit der (konvexen) Kapsel ein Intervall:
     * Vereinigung der beiden Endkreise und des Bandes längs der Strecke.
     */
    private void markCapsule(double ax, double ay, double bx, double by, double r) {
        int cy0 = Math.max(0, (int) Math.ceil((Math.min(ay, by) - r - y0) / cell - 0.5));
        int cy1 = Math.min(rows - 1, (int) Math.floor((Math.max(ay, by) + r - y0) / cell - 0.5));
        double dx = bx - ax;
        double dy = by - ay;
        double len = Math.hypot(dx, dy);
        double ux = len > 1e-12 ? dx / len : 0;
        double uy = len > 1e-12 ? dy / len : 0;
        for (int cy = cy0; cy <= cy1; cy++) {
            double yc = centerY(cy);
            double lo = Double.POSITIVE_INFINITY;
            double hi = Double.NEGATIVE_INFINITY;
            double ha = yc - ay;
            if (Math.abs(ha) <= r) {
                double w = Math.sqrt(r * r - ha * ha);
                lo = ax - w;
                hi = ax + w;
            }
            double hb = yc - by;
            if (Math.abs(hb) <= r) {
                double w = Math.sqrt(r * r - hb * hb);
                lo = Math.min(lo, bx - w);
                hi = Math.max(hi, bx + w);
            }
            if (len > 1e-12) {
                // Band: Längsanteil ux·(x−ax) + uy·ha ∈ [0, len], Queranteil ux·ha − uy·(x−ax) ∈ [−r, r].
                double bl = Double.NEGATIVE_INFINITY;
                double bh = Double.POSITIVE_INFINITY;
                boolean ok = true;
                if (Math.abs(ux) > 1e-12) {
                    double e1 = (0 - uy * ha) / ux;
                    double e2 = (len - uy * ha) / ux;
                    bl = Math.max(bl, Math.min(e1, e2));
                    bh = Math.min(bh, Math.max(e1, e2));
                } else {
                    ok = uy * ha >= 0 && uy * ha <= len;
                }
                if (Math.abs(uy) > 1e-12) {
                    double e1 = (ux * ha - r) / uy;
                    double e2 = (ux * ha + r) / uy;
                    bl = Math.max(bl, Math.min(e1, e2));
                    bh = Math.min(bh, Math.max(e1, e2));
                } else {
                    ok &= Math.abs(ux * ha) <= r;
                }
                if (ok && bl <= bh) {
                    lo = Math.min(lo, ax + bl);
                    hi = Math.max(hi, ax + bh);
                }
            }
            if (lo > hi) {
                continue;
            }
            int cx0 = Math.max(0, (int) Math.ceil((lo - x0) / cell - 0.5));
            int cx1 = Math.min(cols - 1, (int) Math.floor((hi - x0) / cell - 0.5));
            for (int cx = cx0; cx <= cx1; cx++) {
                int k = cy * cols + cx;
                long bit = 1L << k;
                sewn[k >>> 6] |= bit;
                sewnCur[k >>> 6] |= bit;
                cellFactor[k] = (float) factors[(owner[k] + 1) * STATES + SEWN_OWN];
            }
        }
    }

    private void updateTable() {
        for (int o = -1; o < layers; o++) {
            int row = (o + 1) * STATES;
            double open;
            double openEdge;
            byte cls;
            // Genäht von der aktuellen bzw. einer früheren Ebene: Faktor und Klasse.
            double sewnOwn = ON_TOP_OWN;
            double sewnOther = ON_TOP_OTHER;
            byte clsOwn = ON_TOP;
            byte clsOther = ON_TOP;
            if (o >= 0 && o == current) {
                open = covers[o] ? OWN_UNSEWN : OWN_LINE;
                openEdge = covers[o] ? OWN_UNSEWN * EDGE : OWN_LINE;
                cls = HIDDEN;
                // Früherer Faden in der eigenen Fläche (Überlappungsstreifen am Rand): Die
                // eigene Naht kommt noch darüber.
                sewnOther = openEdge;
                clsOther = HIDDEN;
            } else if (o >= 0 && covers[o] && isLater(o)) {
                boolean lighter = current >= 0 && lightness[o] - lightness[current] > LIGHTER_DELTA_L;
                open = lighter ? LATER * LIGHTER : LATER;
                openEdge = open;
                cls = HIDDEN;
                // Was hier schon liegt, deckt die spätere Farbe mit zu.
                sewnOwn = open;
                sewnOther = open;
                clsOwn = HIDDEN;
                clsOther = HIDDEN;
            } else if (o >= 0 && covers[o]) {
                // Frühere deckende Ebene: dort liegt schon Faden, auch wo keine Reihe markiert wurde.
                open = ON_TOP_OTHER;
                openEdge = ON_TOP_OTHER;
                cls = ON_TOP;
            } else {
                open = BARE;
                openEdge = BARE;
                cls = BARE_FABRIC;
            }
            factors[row + OPEN] = open;
            factors[row + OPEN_EDGE] = openEdge;
            factors[row + SEWN_OWN] = sewnOwn;
            factors[row + SEWN_OTHER] = sewnOther;
            classes[row + OPEN] = cls;
            classes[row + OPEN_EDGE] = cls;
            classes[row + SEWN_OWN] = clsOwn;
            classes[row + SEWN_OTHER] = clsOther;
            visible[o + 1] = o < 0 || (o != current && !(covers[o] && isLater(o)));
        }
        stale = true;
    }

    /** Wird Ebene o nach der aktuellen gestickt? Ohne aktuelle Ebene gilt jede als später. */
    private boolean isLater(int o) {
        if (current < 0) {
            return true;
        }
        return order[o] > order[current] || (order[o] == order[current] && o > current);
    }

    private static int clamp(int v, int size) {
        return v < 0 ? 0 : Math.min(size - 1, v);
    }

    /** Helligkeit L* (CIE Lab, D65) einer sRGB-Farbe 0xRRGGBB. */
    private static double lightness(int rgb) {
        double y = 0.2126 * linear((rgb >> 16) & 0xFF) + 0.7152 * linear((rgb >> 8) & 0xFF)
                + 0.0722 * linear(rgb & 0xFF);
        double f = y > 216.0 / 24389.0 ? Math.cbrt(y) : (24389.0 / 27.0 * y + 16) / 116;
        return 116 * f - 16;
    }

    private static double linear(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }
}
