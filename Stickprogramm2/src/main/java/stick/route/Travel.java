package stick.route;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.settings.Machine;
import stick.stitch.Running;
import stick.stitch.StitchPath;

/**
 * Plant Verbindungswege: den günstigsten Faden von a nach b nach den aktuellen
 * Kosten des {@link CostGrid}, geglättet und in Stiche zerlegt.
 *
 * <p>Kurze Wege (unter 2 mm), deren gerade Linie nur durch Zellen führt, die nicht
 * teurer sind als die beiden Endzellen, bleiben gerade. Sonst A* im Fenster um a und
 * b, dann: Abkürzen (eine Sehne ersetzt Zwischenpunkte, wenn sie insgesamt nicht
 * teurer ist und durch keine teurere Zelle führt als das ersetzte Stück — das
 * beseitigt die Treppen und 45°-Knicke des 8er-Rasters, ohne Ecken genähter Reihen
 * anzuschneiden), Vereinfachen (RDP 0,25 mm) und Glätten (Chaikin ×2). Beide letzten
 * Schritte werden nachgeprüft: Kosten sie mehr als 10 % über dem abgekürzten Weg
 * oder berühren sie eine teurere Zellart als dieser, bleibt die vorige Stufe. Die
 * Endpunkte sind exakt a und b.</p>
 *
 * <p>Der Verbindungsfaden selbst wird nicht als genäht markiert: Er liegt unter
 * späteren Reihen und soll deren Wegplanung nicht versperren.</p>
 */
public final class Travel {

    /** Bis zu dieser Länge darf ein Weg gerade bleiben, wenn er keine teureren Zellen kreuzt. */
    public static final double STRAIGHT_MM = 2.0;
    /** Toleranz der RDP-Vereinfachung des Zellwegs (eine Zelle). */
    public static final double SIMPLIFY_MM = 0.25;
    public static final int SMOOTH_ITERATIONS = 2;
    /** Vereinfachen und Glätten dürfen die Wegkosten höchstens um diesen Faktor erhöhen. */
    public static final double SMOOTH_MAX_COST_RATIO = 1.10;
    /** So weit darf ein Verbindungsstich vom geplanten Weg abweichen (halbe Fadenbreite). */
    public static final double STITCH_TOL_MM = 0.2;

    private final CostGrid grid;
    private final Machine machine;
    private final AStar astar;

    public Travel(CostGrid grid, Machine machine) {
        this.grid = grid;
        this.machine = machine;
        this.astar = new AStar(grid);
    }

    public CostGrid grid() {
        return grid;
    }

    /** Günstigster Weg von a nach b (mm), beginnend exakt in a und endend exakt in b. */
    public Polyline route(double ax, double ay, double bx, double by) {
        int ka = grid.index(ax, ay);
        int kb = grid.index(bx, by);
        if (ka == kb || (Geo.dist(ax, ay, bx, by) < STRAIGHT_MM
                && grid.maxFactor(ax, ay, bx, by) <= Math.max(grid.factorAt(ka), grid.factorAt(kb)))) {
            return Polyline.of(ax, ay, bx, by);
        }
        int cols = grid.cols();
        int[] cells = astar.find(ka % cols, ka / cols, kb % cols, kb / cols);
        Polyline raw = new Polyline(cells.length + 2);
        raw.add(ax, ay);
        for (int i = 1; i < cells.length - 1; i++) {
            raw.add(grid.centerX(cells[i] % cols), grid.centerY(cells[i] / cols));
        }
        raw.add(bx, by);
        Polyline cut = shortcut(raw);
        double budget = SMOOTH_MAX_COST_RATIO * grid.pathCost(cut);
        double worst = maxFactor(cut);
        Polyline simple = Geo.rdp(cut, SIMPLIFY_MM);
        if (!acceptable(simple, budget, worst)) {
            simple = cut;
        }
        if (simple.size() <= 2) {
            return simple;
        }
        Polyline smooth = Geo.chaikin(simple, SMOOTH_ITERATIONS);
        return acceptable(smooth, budget, worst) ? smooth : simple;
    }

    private boolean acceptable(Polyline p, double budget, double worstFactor) {
        return grid.pathCost(p) <= budget && maxFactor(p) <= worstFactor;
    }

    private double maxFactor(Polyline p) {
        double m = 0;
        for (int i = 1; i < p.size(); i++) {
            m = Math.max(m, grid.maxFactor(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i)));
        }
        return m;
    }

    /**
     * Zerlegt einen Weg in Stiche von höchstens {@link Machine#travelStepMm} (und
     * höchstens der Maschinengrenze), gleich lang je Wegstück, und hängt sie an
     * {@code out} an. Anders als reines Umverteilen auf gleiche Bogenstücke sticht
     * das auf scharfe Ecken und weicht nie mehr als {@link #STITCH_TOL_MM} vom Weg ab
     * — sonst schnitte ein Stich die Ecke ab, um die der Weg eine teure Zelle umgeht.
     * Mit {@code skipFirst} wird der Startpunkt nicht erneut eingestochen (er ist
     * meist der letzte Punkt von {@code out}).
     */
    public void stitch(Polyline route, byte kind, StitchPath out, boolean skipFirst) {
        double step = Math.min(machine.travelStepMm, machine.maxStepMm());
        Running.stitch(route, step, STITCH_TOL_MM, machine.maxStepMm(), kind, out, skipFirst);
    }

    /**
     * {@link #route} und {@link #stitch} in einem: fährt vom letzten Punkt von
     * {@code out} nach (bx, by). Ist {@code out} leer, wird nur (bx, by) eingestochen.
     *
     * @return der gefahrene Weg
     */
    public Polyline travelTo(StitchPath out, double bx, double by, byte kind) {
        if (out.isEmpty()) {
            out.add(bx, by, kind);
            return Polyline.of(bx, by);
        }
        Polyline r = route(out.lastX(), out.lastY(), bx, by);
        stitch(r, kind, out, true);
        return r;
    }

    /**
     * Ersetzt Stützpunktfolgen durch eine Sehne, wo diese nicht teurer ist als der
     * Zug, den sie ersetzt, und durch keine teurere Zelle führt als er. Die Summe
     * kann dadurch nur sinken. Die weiteste solche Sehne wird galoppierend
     * (Reichweite 2, 4, 8, …) und dann durch Halbieren gesucht: Auf gleichmäßiger
     * Fläche wird so aus dem Oktilweg mit wenigen Versuchen die gerade Linie, und
     * hinter einem Hindernis endet die Suche früh.
     */
    private Polyline shortcut(Polyline p) {
        int n = p.size();
        if (n <= 2) {
            return p;
        }
        double[] prefix = new double[n];
        double[] segMax = new double[n - 1];
        for (int i = 1; i < n; i++) {
            prefix[i] = prefix[i - 1] + grid.segmentCost(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
            segMax[i - 1] = grid.maxFactor(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
        }
        Polyline out = new Polyline();
        out.add(p.x(0), p.y(0));
        int i = 0;
        while (i < n - 1) {
            int ok = i + 1;
            int bad = n;
            for (int reach = 2; ok < n - 1; reach *= 2) {
                int j = Math.min(n - 1, i + reach);
                if (!chordFits(p, prefix, segMax, i, j)) {
                    bad = j;
                    break;
                }
                ok = j;
            }
            while (bad - ok > 1) {
                int mid = (ok + bad) >>> 1;
                if (chordFits(p, prefix, segMax, i, mid)) {
                    ok = mid;
                } else {
                    bad = mid;
                }
            }
            out.add(p.x(ok), p.y(ok));
            i = ok;
        }
        return out;
    }

    /** Darf die Sehne i→j den Zug von i nach j ersetzen? */
    private boolean chordFits(Polyline p, double[] prefix, double[] segMax, int i, int j) {
        double worst = 0;
        for (int k = i; k < j; k++) {
            worst = Math.max(worst, segMax[k]);
        }
        return grid.maxFactor(p.x(i), p.y(i), p.x(j), p.y(j)) <= worst
                && grid.segmentCost(p.x(i), p.y(i), p.x(j), p.y(j)) <= prefix[j] - prefix[i] + 1e-9;
    }
}
