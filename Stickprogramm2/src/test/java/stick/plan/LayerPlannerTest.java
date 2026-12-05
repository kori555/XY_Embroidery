package stick.plan;

import static stick.plan.PlannerFixtures.disc;
import static stick.plan.PlannerFixtures.labels;
import static stick.plan.PlannerFixtures.union;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import stick.fill.FillGenerator;
import stick.image.LabelMap;
import stick.settings.FillType;
import stick.settings.OutlineType;
import stick.settings.Settings;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;
import stick.util.Cancel;
import stick.util.Progress;

public class LayerPlannerTest {

    private static final int RED = 0xC02020;
    private static final int BLUE = 0x2040C0;

    private static long key(StitchList l, int a, int b) {
        long ax = Math.round(l.x(a) * 10);
        long ay = Math.round(l.y(a) * 10);
        long bx = Math.round(l.x(b) * 10);
        long by = Math.round(l.y(b) * 10);
        return (((ax * 4096 + ay) * 4096 + bx) * 4096) + by;
    }

    public void testStarReturnsOverSameStitches() {
        // Mitte und drei Trabanten je 6 mm entfernt: ein Trabant liegt nicht auf dem Rückgrat.
        LabelMap lm = labels(60, 50, new int[]{RED},
                union(disc(30, 30, 5), disc(16, 30, 3), disc(44, 30, 3), disc(30, 16, 3)));
        Plan p = PlannerTest.plan(lm, new Settings());
        StitchList l = p.stitches;
        Check.equal(0, PlannerTest.count(l, StitchList.TRIM), "alles genäht");
        Map<Long, Integer> forward = new HashMap<>();
        int segments = 0;
        for (int i = 1; i < l.size(); i++) {
            if (l.kind(i) == Kind.BRIDGE && l.isNeedle(i - 1)) {
                forward.merge(key(l, i - 1, i), 1, Integer::sum);
                segments++;
            }
        }
        int doubled = 0;
        for (Map.Entry<Long, Integer> e : forward.entrySet()) {
            Check.equal(1, e.getValue(), "keine Brückenstrecke zweimal in derselben Richtung");
        }
        for (int i = 1; i < l.size(); i++) {
            if (l.kind(i) == Kind.BRIDGE && l.isNeedle(i - 1) && forward.containsKey(key(l, i, i - 1))) {
                doubled++;
            }
        }
        Check.atLeast(4, doubled, "eine Brücke hin und auf denselben Einstichen zurück");
        tiesOnStitchedArea(l, lm);
        Check.isTrue(doubled % 2 == 0, "Hin- und Rückweg paarweise");
        Check.atMost(segments - 4, doubled, "Rückgrat-Brücken nur einmal");
    }

    /** Jeder Vernähstich liegt auf einer gestickten Fläche (höchstens 0,2 mm daneben), nie auf blankem Stoff. */
    static void tiesOnStitchedArea(StitchList l, LabelMap lm) {
        for (int i = 0; i < l.size(); i++) {
            if (l.kind(i) != Kind.TIE) {
                continue;
            }
            boolean owned = false;
            for (int dj = -2; dj <= 2 && !owned; dj++) {
                for (int di = -2; di <= 2 && !owned; di++) {
                    int c = lm.grid.col(l.x(i)) + di;
                    int r = lm.grid.row(l.y(i)) + dj;
                    owned = lm.grid.inside(c, r) && lm.labels[lm.grid.index(c, r)] >= 0;
                }
            }
            Check.isTrue(owned, "Vernähstich " + i + " auf blankem Stoff");
        }
    }

    public void testNothingGeneratedGivesEmptyPlan() {
        LabelMap lm = labels(40, 20, new int[]{RED}, union(disc(10, 10, 5), disc(30, 10, 5)));
        PlanFills none = new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                return (region, style, ctx, start, end) -> new StitchPath();
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                return null;
            }

            @Override
            public FillGenerator underlay() {
                return fill(null);
            }
        };
        Plan p = DesignPlanner.plan(lm, new Settings(), Cancel.NEVER, Progress.NONE, none);
        Check.isTrue(p.isEmpty(), "keine Einstiche, auch keine einsamen Vernähstiche");
        Check.equal(0, p.threads.size(), "keine Garnfarbe");
        Check.isFalse(p.warnings.isEmpty(), "Warnung");
    }

    public void testExitTowardsNextColourAndEntryNearNeedle() {
        // Rot zuerst (größer); Blau: eine Scheibe 1 mm neben Rot, eine weit weg.
        LabelMap lm = labels(80, 40, new int[]{RED, BLUE}, disc(20, 20, 10),
                union(disc(35, 20, 4), disc(70, 20, 4)));
        Plan p = PlannerTest.plan(lm, new Settings());
        StitchList l = p.stitches;
        int cc = PlannerTest.indexOf(l, StitchList.COLOR_CHANGE, 0);
        Check.near(30, l.x(cc), 1.0, "Rot endet an der Seite zu Blau");
        Check.equal(StitchList.STITCH, l.cmd(cc + 1), "kurze Fahrt nach dem Farbwechsel");
        Check.atMost(31.5, l.x(cc + 1), "Blau beginnt an der nahen Scheibe");
        Check.equal(1, PlannerTest.count(l, StitchList.TRIM), "zur fernen Scheibe: Schnitt");
        tiesOnStitchedArea(l, lm);
    }

    /**
     * Ein Generator, dessen Weg zwischen zwei Reihen {@code outMm} weit über den Stoff
     * ausschert: Reihe, Weg nach rechts hinaus und zurück, zweite Reihe.
     */
    private static PlanFills excursion(double outMm) {
        return new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                return (region, style, ctx, start, end) -> {
                    StitchPath p = new StitchPath();
                    for (double x = 11; x <= 19.01; x += 2) {
                        p.add(x, 14, Kind.FILL);
                    }
                    for (double x = 21; x <= 19 + outMm + 0.01; x += 2) {
                        p.add(x, 14, Kind.TRAVEL);
                    }
                    // Wie bei den echten Generatoren endet der Weg im ersten Punkt der nächsten Reihe.
                    for (double x = 19 + outMm; x >= 18.99; x -= 2) {
                        p.add(x, 16, Kind.TRAVEL);
                    }
                    for (double x = 17; x >= 10.99; x -= 2) {
                        p.add(x, 16, Kind.FILL);
                    }
                    return p;
                };
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                return null;
            }

            @Override
            public FillGenerator underlay() {
                return (region, style, ctx, start, end) -> new StitchPath();
            }
        };
    }

    public void testLongVisibleTravelInsideFillBecomesTrim() {
        LabelMap lm = labels(60, 30, new int[]{RED}, disc(15, 15, 5));
        Settings s = new Settings();
        Plan far = DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE, excursion(8));
        // 2 × 8 mm hinaus und zurück plus 2 mm quer: 18 mm sichtbar am Stück.
        Check.equal(1, PlannerTest.count(far.stitches, StitchList.TRIM), "Schnitt statt 18 mm Weg auf dem Stoff");
        for (int i = 0; i < far.stitches.size(); i++) {
            Check.atMost(20.05, far.stitches.x(i), "der Weg draußen entfällt");
        }
        Check.near(0, PlannerTest.kindLength(far.stitches, Kind.TRAVEL), 1e-9, "kein Weg mehr");
        Check.atMost(s.machine.maxBridgeMm, Visibility.classify(far).longestVisibleMm(), "nichts lang sichtbar");
        tiesOnStitchedArea(far.stitches, lm);
        Plan near = DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE, excursion(4));
        Check.equal(0, PlannerTest.count(near.stitches, StitchList.TRIM), "10 mm und weniger: genäht");
        Check.atLeast(9.9, PlannerTest.kindLength(near.stitches, Kind.TRAVEL), "Weg bleibt");
    }

    public void testUnderlayOnlyUnderRowFills() {
        LabelMap lm = labels(40, 20, new int[]{RED}, disc(20, 10, 6));
        int[] calls = new int[1];
        PlanFills counting = new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                return PlannerFixtures.rows().fill(type);
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                return null;
            }

            @Override
            public FillGenerator underlay() {
                return (region, style, ctx, start, end) -> {
                    calls[0]++;
                    return new StitchPath();
                };
            }
        };
        Map<FillType, Integer> expected = new java.util.EnumMap<>(FillType.class);
        expected.put(FillType.TATAMI, 1);
        expected.put(FillType.CONCENTRIC, 1);
        expected.put(FillType.SATIN, 0);
        expected.put(FillType.CENTERLINE, 0);
        expected.put(FillType.OUTLINE, 0);
        for (Map.Entry<FillType, Integer> e : expected.entrySet()) {
            Settings s = new Settings();
            s.style.fill = e.getKey();
            s.style.underlay = UnderlayType.FILL;
            calls[0] = 0;
            DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE, counting);
            Check.equal(e.getValue().intValue(), calls[0], "Unterlage unter " + e.getKey());
        }
    }

    public void testPlannerOverheadBelowOneSecond() {
        LabelMap lm = PlannerBench.islands(3, 50, 120, 80);
        PlannerBench.measure(lm);
        double[] t = PlannerBench.measure(lm);
        System.out.printf(Locale.ROOT, "       3 Farben × 50 Inseln, 1200 × 800 px: Planung %.0f ms "
                + "(ohne %.0f ms Generatoren)%n", t[0] - t[1], t[1]);
        Check.atMost(1000, t[0] - t[1], "Eigenaufwand der Planung (ms)");
    }

    /**
     * Tausende weit verstreute Pünktchen (jedes eine eigene Gruppe mit Schneide-Pause): Über
     * {@link LayerPlanner#MAX_ORDERED_CLUSTERS} wird die Reihenfolge nur grob geplant, mit Hinweis —
     * vorher wuchs die Abstandstabelle quadratisch (16 000 Pünktchen: 2 GB, 40 s).
     */
    public void testManyScatteredDotsAreOrderedCoarsely() {
        double pitch = 2.0;
        int side = 57;
        LabelMap lm = labels(side * pitch, side * pitch, new int[]{0x303030},
                (x, y) -> x % pitch < 0.4 && y % pitch < 0.4);
        Settings s = new Settings();
        s.machine.maxBridgeMm = 1;
        long t0 = System.nanoTime();
        Plan p = DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE, PlannerFixtures.rows());
        double ms = (System.nanoTime() - t0) / 1e6;
        int trims = PlannerTest.count(p.stitches, StitchList.TRIM);
        System.out.printf(Locale.ROOT, "       %d Pünktchen: %.0f ms, %d Schneide-Pausen%n", side * side, ms, trims);
        Check.equal(side * side - 1, trims, "jedes Pünktchen gestickt, dazwischen je eine Pause");
        Check.isTrue(p.notes.stream().anyMatch(n -> n.contains(side * side + " durch Schneide-Pausen getrennte Teile")),
                "Hinweis: " + p.notes);
        Check.atMost(10_000, ms, "Planung (ms)");
        // Die Kurbelwege folgen der Kurve: im Mittel kaum mehr als der Punktabstand.
        double crank = 0;
        for (int i = 1; i < p.stitches.size(); i++) {
            if (p.stitches.cmd(i) == StitchList.JUMP && p.stitches.kind(i) == Kind.PAUSE_TRAVEL) {
                crank += Math.hypot(p.stitches.x(i) - p.stitches.x(i - 1), p.stitches.y(i) - p.stitches.y(i - 1));
            }
        }
        Check.atMost(1.6 * pitch * trims, crank, "Kurbelweg");
        Settings few = new Settings();
        few.machine.maxBridgeMm = 1;
        LabelMap small = labels(20 * pitch, 20 * pitch, new int[]{0x303030},
                (x, y) -> x % pitch < 0.4 && y % pitch < 0.4);
        Check.isFalse(DesignPlanner.plan(small, few, Cancel.NEVER, Progress.NONE, PlannerFixtures.rows()).notes.stream()
                .anyMatch(n -> n.contains("nur grob geplant")), "400 Teile: genau geplant");
    }

    public void testHilbertOrder() {
        long[] want = {0, 1, 14, 15, 3, 2, 13, 12, 4, 7, 8, 11, 5, 6, 9, 10};
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                Check.equal(want[y * 4 + x], LayerPlanner.hilbert(4, x, y), "Kurvenlage " + x + "," + y);
            }
        }
    }
}
