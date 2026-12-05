package stick.plan;

import java.util.Arrays;
import stick.stitch.Kind;

/**
 * Wie viel Verbindungsfaden bleibt sichtbar? Unabhängige Nachrechnung aus der fertigen
 * Stichfolge — ohne die Buchführung der Planung, damit sich deren Fehler hier zeigen.
 *
 * <p>Zeitraster: 0,1-mm-Zellen, deren Mittelpunkte auf dem 0,1-mm-Raster der Stickdatei
 * liegen. Jeder Nahtstich (alles außer TRAVEL, BRIDGE, PAUSE_TRAVEL) stempelt die Zellen,
 * die sein 0,4 mm breiter Faden bedeckt (Mittelpunkt höchstens 0,2 mm vom Stich), mit seinem
 * Index in der Stichfolge — der späteste Stich gewinnt. Danach wird jede Verbindung alle
 * 0,05 mm abgetastet; ein Tastpunkt ist</p>
 * <ul>
 *   <li><b>verdeckt</b>, wenn später noch Naht über seine Zelle läuft (eigene Reihen, die
 *       noch kommen, oder eine spätere Farbe),</li>
 *   <li><b>obenauf</b>, wenn dort nur früher genäht wurde — der Faden liegt sichtbar auf
 *       fertiger Stickerei,</li>
 *   <li><b>blank</b>, wenn dort nie genäht wird — der Faden liegt auf dem Stoff.</li>
 * </ul>
 * <p>Ausnahme Anschluss: Eine Verbindung beginnt im Einstich der Naht, aus der sie kommt, und
 * liegt auf den ersten {@link #JUNCTION_MM} im Faden dieser Naht. Dieses Stück wäre sonst
 * bei jeder Verbindung „obenauf“, obwohl man es vom Nahtende nicht unterscheiden kann; es
 * zählt als verdeckt. Blanker Stoff bleibt blank.</p>
 *
 * <p>Ausnahme Sprenkel: Sichtbare Stücke bis {@link #SPECK_MM} (eine Fadenbreite), die in
 * derselben Verbindungskette beidseits verdeckt sind, zählen als verdeckt. Das Runden der
 * Einstiche auf 0,1 mm verschiebt 0,4 mm auseinanderliegende Reihen um bis zu 0,07 mm; das
 * Raster sieht dazwischen 0,1–0,2 mm breite Lücken, die der Faden in Wirklichkeit schließt.
 * Gemessen am Logo waren das 17 von 19 mm vermeintlich blanker Verbindungen.</p>
 *
 * <p>Gezählt wird je Art (TRAVEL, BRIDGE, PAUSE_TRAVEL). Die Fahrt nach einer Pause wird
 * später abgeschnitten; sie steht deshalb getrennt und fließt nicht in
 * {@link Result#hiddenMm()}, {@link Result#onTopMm()}, {@link Result#bareMm()} ein.</p>
 */
public final class Visibility {

    public static final int HIDDEN = 0;
    public static final int ON_TOP = 1;
    public static final int BARE = 2;

    /** Zellgröße des Zeitrasters (mm); wird nur bei riesigen Mustern gröber. */
    public static final double CELL_MM = 0.1;
    /** Halbe Fadenbreite: so weit deckt ein Stich seitlich ab. */
    public static final double THREAD_RADIUS_MM = 0.2;
    /** Anschlussstück am Beginn einer Verbindung: Fadenradius plus eine Zelle Rasterfehler. */
    public static final double JUNCTION_MM = THREAD_RADIUS_MM + CELL_MM;
    /** Längste Lücke in der Deckung, die als verdeckt gilt: eine Fadenbreite. */
    public static final double SPECK_MM = 2 * THREAD_RADIUS_MM;
    /** Abstand der Tastpunkte entlang einer Verbindung: halbe Zelle, keine Zelle wird übersprungen. */
    private static final double STEP_MM = CELL_MM / 2;
    private static final double MARGIN_MM = 1.0;
    /** Obergrenze des Zeitrasters (4 Byte je Zelle); darüber werden die Zellen gröber. */
    private static final long MAX_CELLS = 16_000_000L;

    /** Empfängt die Verbindungen stückweise mit ihrer Klasse — für Prüfbilder. */
    @FunctionalInterface
    public interface PieceSink {
        /** Stück der Verbindung, die im Eintrag {@code entry} endet, von a nach b. */
        void piece(int entry, double ax, double ay, double bx, double by, int cls);
    }

    /** Verbindungsfaden in mm je Art und Klasse. */
    public static final class Result {
        private final double[] mm = new double[Kind.COUNT * 3];
        private double longestVisibleMm;

        /** mm der Art {@code kind} in der Klasse {@link #HIDDEN}, {@link #ON_TOP} oder {@link #BARE}. */
        public double mm(byte kind, int cls) {
            return mm[kind * 3 + cls];
        }

        /** Alle mm dieser Art. */
        public double totalMm(byte kind) {
            return mm(kind, HIDDEN) + mm(kind, ON_TOP) + mm(kind, BARE);
        }

        /** Verdeckte Verbindungen (TRAVEL + BRIDGE). */
        public double hiddenMm() {
            return mm(Kind.TRAVEL, HIDDEN) + mm(Kind.BRIDGE, HIDDEN);
        }

        /** Sichtbar auf früherer Stickerei (TRAVEL + BRIDGE). */
        public double onTopMm() {
            return mm(Kind.TRAVEL, ON_TOP) + mm(Kind.BRIDGE, ON_TOP);
        }

        /** Sichtbar auf blankem Stoff (TRAVEL + BRIDGE). */
        public double bareMm() {
            return mm(Kind.TRAVEL, BARE) + mm(Kind.BRIDGE, BARE);
        }

        /** Längstes zusammenhängend sichtbares Stück einer Verbindung (TRAVEL/BRIDGE). */
        public double longestVisibleMm() {
            return longestVisibleMm;
        }
    }

    private Visibility() {
    }

    public static Result classify(Plan plan) {
        return classify(plan.stitches, null);
    }

    /** @param sink erhält die klassifizierten Stücke; darf {@code null} sein */
    public static Result classify(StitchList s, PieceSink sink) {
        Result res = new Result();
        double[] b = s.bounds();
        if (Double.isNaN(b[0])) {
            return res;
        }
        CoverageRaster grid = raster(b);
        int[] last = stampSeams(s, grid);
        classifyConnectors(s, grid, last, res, sink);
        return res;
    }

    /**
     * Raster über die Einstiche plus Rand. Die Zellmitten liegen auf Vielfachen der
     * Zellgröße — bei 0,1 mm also genau auf den Rasterpunkten der Datei, unabhängig davon,
     * wo das Muster beginnt.
     */
    private static CoverageRaster raster(double[] b) {
        double cell = CELL_MM;
        double area = (b[2] - b[0] + 2 * MARGIN_MM) * (b[3] - b[1] + 2 * MARGIN_MM);
        if (area / (cell * cell) > MAX_CELLS) {
            cell = CELL_MM * Math.ceil(Math.sqrt(area / MAX_CELLS) / CELL_MM);
        }
        long i0 = (long) Math.floor((b[0] - MARGIN_MM) / cell);
        long j0 = (long) Math.floor((b[1] - MARGIN_MM) / cell);
        int w = (int) ((long) Math.ceil((b[2] + MARGIN_MM) / cell) - i0 + 1);
        int h = (int) ((long) Math.ceil((b[3] + MARGIN_MM) / cell) - j0 + 1);
        return new CoverageRaster((i0 - 0.5) * cell, (j0 - 0.5) * cell, cell, w, h);
    }

    /** Je Zelle der Index des spätesten Nahtstichs, der sie bedeckt (−1: nie). */
    private static int[] stampSeams(StitchList s, CoverageRaster grid) {
        int[] last = new int[grid.w * grid.h];
        Arrays.fill(last, -1);
        Stamp stamp = new Stamp(last, grid.w);
        int prev = -1;
        for (int i = 0; i < s.size(); i++) {
            if (!s.isNeedle(i)) {
                continue;
            }
            if (prev >= 0 && s.cmd(i) == StitchList.STITCH && !Kind.isConnector(s.kind(i))) {
                stamp.time = i;
                grid.capsule(s.x(prev), s.y(prev), s.x(i), s.y(i), THREAD_RADIUS_MM, stamp);
            }
            prev = i;
        }
        return last;
    }

    private static void classifyConnectors(StitchList s, CoverageRaster grid, int[] last, Result res,
                                           PieceSink sink) {
        Chain chain = new Chain();
        int prev = -1;
        boolean prevSeam = false;
        for (int i = 0; i < s.size(); i++) {
            if (!s.isNeedle(i)) {
                continue;
            }
            if (prev >= 0 && Kind.isConnector(s.kind(i))) {
                if (chain.segments == 0) {
                    chain.start(prevSeam, s.x(prev), s.y(prev));
                }
                chain.sample(s, grid, last, prev, i);
            } else {
                chain.flush(s, res, sink);
                prevSeam = prev >= 0 && s.cmd(i) == StitchList.STITCH;
            }
            prev = i;
        }
        chain.flush(s, res, sink);
    }

    /** Meldet das Stück [from/n, to/n] einer Strecke. */
    private static void emit(PieceSink sink, int entry, double ax, double ay, double dx, double dy, int from, int to,
                             int n, int cls) {
        double t0 = (double) from / n;
        double t1 = (double) to / n;
        sink.piece(entry, ax + dx * t0, ay + dy * t0, ax + dx * t1, ay + dy * t1, cls);
    }

    /**
     * Die Tastpunkte einer Verbindungskette (aufeinanderfolgende Verbindungsstiche zwischen
     * zwei Nähten). Erst die ganze Kette zeigt, ob ein sichtbares Stück beidseits verdeckt ist.
     */
    private static final class Chain {
        private int[] from = new int[16];
        private int[] entry = new int[16];
        /** Erster Tastpunkt je Stich; {@code first[segments]} = Zahl der Tastpunkte. */
        private int[] first = new int[17];
        private int segments;
        private byte[] cls = new byte[1024];
        private double[] step = new double[1024];
        private boolean junction;
        private double jx;
        private double jy;

        void start(boolean afterSeam, double x, double y) {
            junction = afterSeam;
            jx = x;
            jy = y;
        }

        /** Tastet den Verbindungsstich a → b ab und hängt ihn an. */
        void sample(StitchList s, CoverageRaster grid, int[] last, int a, int b) {
            double ax = s.x(a);
            double ay = s.y(a);
            double dx = s.x(b) - ax;
            double dy = s.y(b) - ay;
            double len = Math.hypot(dx, dy);
            int n = Math.max(1, (int) Math.ceil(len / STEP_MM - 1e-9));
            int base = first[segments];
            grow(segments + 1, base + n);
            from[segments] = a;
            entry[segments] = b;
            first[segments + 1] = base + n;
            segments++;
            for (int q = 0; q < n; q++) {
                double t = (q + 0.5) / n;
                double px = ax + dx * t;
                double py = ay + dy * t;
                int c = grid.index(px, py);
                int k = c < 0 || last[c] < 0 ? BARE : last[c] > b ? HIDDEN : ON_TOP;
                if (k == ON_TOP && junction && Math.hypot(px - jx, py - jy) <= JUNCTION_MM) {
                    k = HIDDEN;
                }
                cls[base + q] = (byte) k;
                step[base + q] = len / n;
            }
        }

        /** Schließt Sprenkel, zählt die Kette in {@code res}, meldet die Stücke und leert sich. */
        void flush(StitchList s, Result res, PieceSink sink) {
            if (segments == 0) {
                return;
            }
            closeSpecks();
            double run = 0;
            for (int g = 0; g < segments; g++) {
                byte kind = s.kind(entry[g]);
                boolean counts = kind == Kind.TRAVEL || kind == Kind.BRIDGE;
                int q0 = first[g];
                int q1 = first[g + 1];
                int pieceStart = q0;
                for (int q = q0; q < q1; q++) {
                    res.mm[kind * 3 + cls[q]] += step[q];
                    run = counts && cls[q] != HIDDEN ? run + step[q] : 0;
                    res.longestVisibleMm = Math.max(res.longestVisibleMm, run);
                    if (sink != null && (q + 1 == q1 || cls[q + 1] != cls[q])) {
                        double ax = s.x(from[g]);
                        double ay = s.y(from[g]);
                        emit(sink, entry[g], ax, ay, s.x(entry[g]) - ax, s.y(entry[g]) - ay, pieceStart - q0,
                                q + 1 - q0, q1 - q0, cls[q]);
                        pieceStart = q + 1;
                    }
                }
            }
            segments = 0;
        }

        /**
         * Sichtbare Stücke bis {@link #SPECK_MM}, die beidseits verdeckt sind, gelten als
         * verdeckt: So schmale Lücken in der Deckung (Rundung der Einstiche auf 0,1 mm lässt
         * 0,4-mm-Reihen um bis zu 0,07 mm auseinanderrücken) schließt der Faden selbst.
         */
        private void closeSpecks() {
            int n = first[segments];
            int q = 0;
            while (q < n) {
                if (cls[q] == HIDDEN) {
                    q++;
                    continue;
                }
                int a = q;
                double len = 0;
                while (q < n && cls[q] != HIDDEN) {
                    len += step[q++];
                }
                if (a > 0 && q < n && len <= SPECK_MM + 1e-9) {
                    Arrays.fill(cls, a, q, (byte) HIDDEN);
                }
            }
        }

        private void grow(int segs, int samples) {
            if (segs >= from.length) {
                from = Arrays.copyOf(from, 2 * segs);
                entry = Arrays.copyOf(entry, 2 * segs);
                first = Arrays.copyOf(first, 2 * segs + 1);
            }
            if (samples > cls.length) {
                int cap = Math.max(samples, 2 * cls.length);
                cls = Arrays.copyOf(cls, cap);
                step = Arrays.copyOf(step, cap);
            }
        }
    }

    /** Stempelt Zellzeilen mit dem Index des aktuellen Stichs. */
    private static final class Stamp implements CoverageRaster.Spans {
        private final int[] last;
        private final int w;
        private int time;

        Stamp(int[] last, int w) {
            this.last = last;
            this.w = w;
        }

        @Override
        public void span(int row, int i0, int i1) {
            Arrays.fill(last, row * w + i0, row * w + i1 + 1, time);
        }
    }
}
