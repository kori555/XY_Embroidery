package stick.fill;

import stick.testkit.TestFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.route.CostGrid;
import stick.route.Travel;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Satinsäulen: Gütekriterien der SPEC B4 auf Strichen von 1, 2, 3 und 5 mm, Start/Ende,
 * Sonderfälle und der gelbe Rand des Drachens.
 */
public class SatinFillTest {

    private static final double[] WIDTHS = {1, 2, 3, 5};
    private static final Grid GRID = new Grid(600, 500, SatinKit.PPM);

    private static StitchPath sew(SatinKit.Scene sc, double[] start, double[] end) {
        return new SatinFill().generate(sc.region, new LayerStyle(), sc.ctx, start, end);
    }

    /** „Längster Stich“ 2 mm: breite Satinsäulen werden geteilt, kein Stich wird länger. */
    public void testMaxStitchSplitsWideSatin() {
        for (Map.Entry<String, SatinKit.Shape> e : SatinKit.strokes(5).entrySet()) {
            SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(e.getValue(), GRID), GRID);
            sc.machine.maxStitchMm = 2;
            StitchPath p = sew(sc, null, null);
            SatinKit.Metrics m = SatinKit.measure(p, sc, null);
            String what = e.getKey() + " 5 mm: " + m;
            Check.atMost(1.9 + 1e-9, m.maxCheb, "Tschebyschew " + what);
            Check.atLeast(0.98, m.coverage, "Deckung " + what);
        }
    }

    /** SPEC B4: keine Bewegung über der Grenze, Deckung ≥ 98 %, Abstand ≈ satinSpacing, kein Verbindungsfaden sichtbar. */
    public void testStrokeGates() {
        for (double w : WIDTHS) {
            for (Map.Entry<String, SatinKit.Shape> e : SatinKit.strokes(w).entrySet()) {
                SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(e.getValue(), GRID), GRID);
                StitchPath p = sew(sc, null, null);
                SatinKit.Metrics m = SatinKit.measure(p, sc, null);
                String what = String.format(Locale.ROOT, "%s %.0f mm: %s", e.getKey(), w, m);
                Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, "Tschebyschew " + what);
                Check.atLeast(0.98, m.coverage, "Deckung " + what);
                Check.equal(0, m.shortStitches, "Kurzstiche " + what);
                Check.near(0.4, m.spacingMedian, 0.02, "Schienenabstand " + what);
                if (!e.getKey().equals("y") && !e.getKey().equals("plus") && !e.getKey().equals("A")) {
                    // An Gehrung und Schnittkante liegt nur eine Schiene am Rand, das Maß greift dort nicht.
                    Check.atMost(0.45, m.spacing90, "Schienenabstand 90 % " + what);
                }
                Check.atMost(0.05, m.timeClass[1] + m.timeClass[2], "sichtbare Verbindung " + what);
                Check.atMost(0.05, m.costClass[2], "Verbindung auf Stoff " + what);
            }
        }
    }

    /** Ein gerader Strich von Ende zu Ende: eine einzige Säule, kein Mittellauf. */
    public void testSinglePassWhenStartAndEndAtTips() {
        SatinKit.Scene sc = stroke(2, Polyline.of(10, 25, 50, 25));
        StitchPath p = sew(sc, new double[]{9.5, 25}, new double[]{50.5, 25});
        Check.atMost(1.0, p.length(Kind.TRAVEL), "Verbindung bei Start und Ende an den Spitzen");
        Check.atMost(1.5, Geo.dist(p.lastX(), p.lastY(), 50.5, 25), "Ende nahe am gewünschten Ende");
    }

    /** Start mitten im Strich: erster Punkt genau dort, Ende nahe am Wunsch, Mittellauf versteckt. */
    public void testStartInsideAndEnd() {
        SatinKit.Scene sc = stroke(3, Polyline.of(10, 25, 50, 25));
        double[] start = {30, 25.8};
        StitchPath p = sew(sc, start, new double[]{10, 25});
        Check.near(0, Geo.dist(p.x(0), p.y(0), start[0], start[1]), 1e-9, "erster Punkt = Start");
        Check.atMost(2.0, Geo.dist(p.lastX(), p.lastY(), 10, 25), "Ende nahe am Wunsch");
        SatinKit.Metrics m = SatinKit.measure(p, sc, null);
        Check.atMost(0.05, m.timeClass[1] + m.timeClass[2], "Mittellauf verdeckt: " + m);
        Check.atLeast(0.98, m.coverage, "Deckung " + m);
    }

    /** Ein Ring ohne Ende wird in einem Zug gestickt, ohne Mittellauf. */
    public void testRingInOnePass() {
        SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(SatinKit.strokes(2).get("ring"), GRID), GRID);
        StitchPath p = sew(sc, new double[]{45, 25}, null);
        // Nur der Weg vom Startpunkt auf die erste Schiene.
        Check.atMost(1.5, p.length(Kind.TRAVEL), "Ring ohne Mittellauf");
        Check.atLeast(0.99, SatinKit.measure(p, sc, null).coverage, "Ring gedeckt");
    }

    /** Querstiche stehen senkrecht auf einem geraden Strich (Rückstich um halben Abstand schräg). */
    public void testRungsPerpendicular() {
        SatinKit.Scene sc = stroke(2, Polyline.of(10, 25, 50, 25));
        StitchPath p = sew(sc, null, null);
        int checked = 0;
        for (int i = 1; i < p.size(); i++) {
            boolean inner = p.x(i) > 14 && p.x(i) < 46 && p.x(i - 1) > 14 && p.x(i - 1) < 46;
            if (inner && p.kind(i) == Kind.SATIN) {
                Check.atMost(0.45, Math.abs(p.x(i) - p.x(i - 1)), "Querstich schief bei " + i);
                Check.atLeast(1.9, Math.abs(p.y(i) - p.y(i - 1)), "Querstich zu kurz bei " + i);
                checked++;
            }
        }
        Check.atLeast(100, checked, "geprüfte Querstiche");
    }

    /** Nur die Satinstiche werden als genäht gemeldet, der Mittellauf nicht. */
    public void testMarksSatinSewn() {
        SatinKit.Scene sc = stroke(2, Polyline.of(10, 25, 50, 25));
        sew(sc, null, null);
        CostGrid cg = sc.cost;
        Check.isTrue(cg.isSewn(cg.cellX(30), cg.cellY(25)), "Mitte genäht");
        Check.isTrue(cg.isSewn(cg.cellX(30), cg.cellY(25.8)), "Rand genäht");
        Check.isFalse(cg.isSewn(cg.cellX(30), cg.cellY(28)), "Stoff daneben frei");
    }

    /** Sonderfälle: 1-px-Linie, kleiner Punkt, Strich am Rasterrand — gültige Pfade. */
    public void testDegenerateShapes() {
        Grid g = new Grid(200, 120, SatinKit.PPM);
        boolean[] line = new boolean[g.size()];
        for (int i = 20; i < 180; i++) {
            line[60 * g.w + i] = true;
        }
        checkValid(new SatinKit.Scene(line, g), "1-px-Linie", 0.9);
        checkValid(new SatinKit.Scene(SatinKit.raster(SatinKit.stroke(1, Polyline.of(10, 6, 10, 6)), g), g),
                "Punkt 1 mm", 0.9);
        checkValid(new SatinKit.Scene(SatinKit.raster(SatinKit.rect(0, 0, 20, 3), g), g), "am Rand", 0.98);
    }

    private static void checkValid(SatinKit.Scene sc, String what, double coverage) {
        StitchPath p = sew(sc, null, null);
        Check.isTrue(p.size() >= 2, what + ": Stiche vorhanden");
        SatinKit.Metrics m = SatinKit.measure(p, sc, null);
        Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, what + ": Tschebyschew");
        Check.equal(0, m.shortStitches, what + ": Kurzstiche");
        Check.atLeast(coverage, m.coverage, what + ": Deckung " + m);
    }

    /**
     * Große Scheibe (große Verzweigungszone) mit einem Haken-Arm, der am Rand entlang läuft und
     * dann einbiegt: Die gerade verlängerte Achse des endenden Arms lief über den Rand hinaus,
     * die Säule lag bis 11 mm weit auf dem Stoff. Jetzt endet die Achse am Rand.
     */
    public void testStoppingArmStaysInside() {
        Grid g = new Grid(800, 600, SatinKit.PPM);
        for (double[] c : new double[][]{{3, 45}, {2, 35}, {3, 40}}) {
            double gap = c[0];
            double hookX = c[1];
            boolean[] mask = new boolean[g.size()];
            double yb = 32 - 18 - gap;
            for (int j = 0; j < g.h; j++) {
                for (int i = 0; i < g.w; i++) {
                    double x = g.cx(i);
                    double y = g.cy(j);
                    boolean disc = Math.hypot(x - 40, y - 32) <= 18;
                    boolean cross = Math.abs(y - 32) <= 0.7 && x >= 2 && x <= 78;
                    boolean hook = (Math.abs(y - yb) <= 0.7 && x >= 2 && x <= hookX + 0.7)
                            || (Math.abs(x - hookX) <= 0.7 && y >= yb && y <= 32);
                    mask[j * g.w + i] = disc || cross || hook;
                }
            }
            SatinKit.Scene sc = new SatinKit.Scene(mask, g);
            StitchPath p = sew(sc, null, null);
            double worst = 0;
            for (int i = 0; i < p.size(); i++) {
                if (p.kind(i) == Kind.SATIN) {
                    worst = Math.max(worst, -sc.region.sdfAt(p.x(i), p.y(i)));
                }
            }
            SatinKit.Metrics m = SatinKit.measure(p, sc, null);
            String what = String.format(Locale.ROOT, "Haken %.0f/%.0f: %s", gap, hookX, m);
            Check.atMost(0.3, worst, "Satin außerhalb (mm) " + what);
            Check.atLeast(0.95, m.coverage, "Deckung " + what);
            Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, "Tschebyschew " + what);
        }
    }

    /** Gleiche Eingabe, gleicher Pfad. */
    public void testDeterministic() {
        SatinKit.Shape a = SatinKit.strokes(3).get("A");
        StitchPath p = sew(new SatinKit.Scene(SatinKit.raster(a, GRID), GRID), new double[]{20, 30}, null);
        StitchPath q = sew(new SatinKit.Scene(SatinKit.raster(a, GRID), GRID), new double[]{20, 30}, null);
        Check.equal(p.size(), q.size(), "Punktzahl");
        for (int i = 0; i < p.size(); i++) {
            Check.isTrue(p.x(i) == q.x(i) && p.y(i) == q.y(i) && p.kind(i) == q.kind(i), "Punkt " + i);
        }
    }

    public void testCancel() {
        SatinKit.Scene sc = stroke(2, Polyline.of(10, 25, 50, 25));
        Cancel c = new Cancel();
        c.cancel();
        FillContext ctx = new FillContext(sc.machine, sc.cost, new Travel(sc.cost, sc.machine), c, 0);
        Check.throwsAny(Cancel.CancelledException.class,
                () -> new SatinFill().generate(sc.region, new LayerStyle(), ctx, null, null), "Abbruch");
    }

    /** Der gelbe Rand des Drachens bei 120 mm — das typische Satinband mit Stacheln und Klecksen. */
    public void testDragonRim() throws Exception {
        Path file = TestFiles.sample("drache.png");
        if (!Files.exists(file)) {
            System.out.println("  (drache.png fehlt — übersprungen)");
            return;
        }
        Settings s = new Settings();
        s.widthMm = 120;
        Analysis an = Analyzer.analyze(ImageLoader.load(file), s, Cancel.NEVER, Progress.NONE);
        LabelMap lm = an.labels;
        int yellow = -1;
        for (int l = 0; l < lm.count(); l++) {
            int rgb = lm.rgb(l);
            if (((rgb >> 16) & 255) > 200 && ((rgb >> 8) & 255) > 150 && yellow < 0) {
                yellow = l;
            }
        }
        Check.isTrue(yellow >= 0, "gelbe Ebene gefunden");
        int[] rgb = new int[lm.count()];
        for (int l = 0; l < rgb.length; l++) {
            rgb[l] = lm.rgb(l);
        }
        SatinKit.Scene sc = new SatinKit.Scene(lm.mask(yellow), lm.grid, lm.labels.clone(), lm.count(), yellow, rgb,
                -1);
        long t0 = System.nanoTime();
        StitchPath p = new SatinFill().generate(sc.region, new LayerStyle(), sc.ctx, null, null);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        SatinKit.Metrics m = SatinKit.measure(p, sc, null);
        m.millis = ms;
        System.out.println("  Drachenrand: " + m);
        Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, "Tschebyschew");
        Check.atLeast(0.98, m.coverage, "Deckung");
        Check.atMost(0.03 * m.travelMm, m.timeClass[1] + m.timeClass[2], "sichtbare Verbindung");
        Check.atMost(0.005 * p.size(), m.shortStitches, "Kurzstiche");
        Check.atMost(3000, ms, "Laufzeit");
    }

    private static SatinKit.Scene stroke(double w, Polyline p) {
        return new SatinKit.Scene(SatinKit.raster(SatinKit.stroke(w, p), GRID), GRID);
    }
}
