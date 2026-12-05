package stick.fill;

import java.util.Locale;

import stick.geom.Polyline;
import stick.raster.Grid;
import stick.route.Travel;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;
import stick.util.Cancel;

public class TatamiFillTest {

    /** Deckung der Fläche durch Füllfaden (SPEC B1). */
    private static final double MIN_COVERAGE = 0.995;
    /**
     * Verbindungsfaden obenauf, ohne die unvermeidlichen Enden (siehe
     * {@link TatamiStats#STUB_MM}): höchstens 5 % der Verbindungslänge — oder 1,5 mm, wo
     * der offene Weg die Verbindungen so kurz gemacht hat, dass 5 % weniger als eine
     * Stichlänge wären.
     */
    private static final double ON_TOP_SHARE = 0.05;
    private static final double ON_TOP_ABS_MM = 1.5;
    /** Verbindung auf blankem Stoff ohne die Enden: nur Ecken, die ein Verbindungsstich schneidet. */
    private static final double BARE_BODY_MM = 1.5;

    private static final class Run {
        StitchPath path;
        TatamiStats stats = new TatamiStats();
        TatamiFixtures.Metrics m;
        long ms;
    }

    private static Run run(TatamiFixtures.Scene sc, LayerStyle st, double[] start, double[] end) {
        Run r = new Run();
        long t0 = System.nanoTime();
        r.path = new TatamiFill().generate(sc.region, st, sc.ctx, start, end, r.stats);
        r.ms = (System.nanoTime() - t0) / 1_000_000;
        r.m = TatamiFixtures.measure(r.path, sc.grid, sc.mask, Kind.FILL, sc.machine.minStitchMm);
        return r;
    }

    private static LayerStyle style(FillType t, double angle) {
        LayerStyle st = new LayerStyle();
        st.fill = t;
        st.angleDeg = angle;
        return st;
    }

    private static void gates(String name, TatamiFixtures.Scene sc, Run r) {
        gates(name, sc, r, ON_TOP_ABS_MM, BARE_BODY_MM);
    }

    private static void gates(String name, TatamiFixtures.Scene sc, Run r, double onTopAbs, double bareBody) {
        System.out.printf(Locale.ROOT, "  %-14s %s | %s | %d ms%n", name, r.m, r.stats, r.ms);
        Check.atMost(sc.ctx.maxStepMm() + 1e-9, r.m.maxCheb, name + ": größte Bewegung");
        Check.atLeast(MIN_COVERAGE, r.m.coverage, name + ": Deckung");
        Check.equal(0, r.m.shortStitches - r.m.shortTurns, name + ": Stiche unter der Mindestlänge außer Wenden");
        Check.atMost(Math.max(ON_TOP_SHARE * r.stats.travelMm, onTopAbs), r.stats.bodyOnTopMm,
                name + ": Verbindung obenauf (ohne Enden)");
        Check.atMost(bareBody, r.stats.bodyBareMm, name + ": Verbindung auf Stoff (ohne Enden)");
        for (int i = 0; i < r.path.size(); i++) {
            byte k = r.path.kind(i);
            Check.isTrue(k == Kind.FILL || k == Kind.TRAVEL, name + ": nur Füllung und Verbindung");
        }
    }

    public void testGatesOnSpecShapes() {
        for (String shape : TatamiFixtures.shapes().keySet()) {
            for (double angle : new double[]{0, 45, 90}) {
                TatamiFixtures.Scene sc = TatamiFixtures.scene(shape);
                double[] b = sc.region.bounds;
                Run r = run(sc, style(FillType.TATAMI, angle), new double[]{b[0], b[1]}, new double[]{b[2], b[3]});
                gates(shape + "_" + (int) angle, sc, r);
            }
        }
    }

    /**
     * Muster (nicht Teil der SPEC-Schranken): gleiche Regeln, obenauf und auf Stoff aber
     * bis 3 mm — gekrümmte Reihen treffen den Rand flacher, ihre verlängerten Enden
     * liegen länger außerhalb, und die Verbindungsstiche verlassen sie flach.
     */
    public void testPatternsKeepGates() {
        for (FillType t : new FillType[]{FillType.WAVE, FillType.ZIGZAG, FillType.NOISE, FillType.CROSS}) {
            for (String shape : new String[]{"disc", "donut", "comb"}) {
                TatamiFixtures.Scene sc = TatamiFixtures.scene(shape);
                double[] b = sc.region.bounds;
                Run r = run(sc, style(t, 30), new double[]{b[0], b[1]}, new double[]{b[2], b[3]});
                gates(shape + "_" + t.key, sc, r, 3.0, 3.0);
            }
        }
    }

    /** Stichlänge an (und über) der Maschinengrenze: keine Bewegung darf sie überschreiten. */
    public void testLongStitchesNeverExceedMachineLimit() {
        for (double stitch : new double[]{3.4, 5.0}) {
            for (FillType t : new FillType[]{FillType.TATAMI, FillType.WAVE, FillType.ZIGZAG, FillType.NOISE}) {
                for (String shape : new String[]{"disc", "comb", "donut"}) {
                    for (double angle : new double[]{0, 30, 45, 90}) {
                        TatamiFixtures.Scene sc = TatamiFixtures.scene(shape);
                        LayerStyle st = style(t, angle);
                        st.stitchMm = stitch;
                        double[] b = sc.region.bounds;
                        Run r = run(sc, st, new double[]{b[0], b[1]}, new double[]{b[2], b[3]});
                        Check.atMost(sc.ctx.maxStepMm() + 1e-9, r.m.maxCheb,
                                shape + " " + t.key + " " + angle + "° Stich " + stitch + ": größte Bewegung");
                    }
                }
            }
        }
    }

    /**
     * Steiler Zickzack über einem schmalen Schlitz: Die Reihen wurden nur alle
     * 0,1 mm × √(1 + Steigung²) abgetastet und sprangen über Löcher bis 1,5 mm hinweg.
     */
    public void testSteepZigzagDoesNotCrossNarrowSlot() {
        Grid g = new Grid(500, 500, TatamiFixtures.PPM);
        for (double slot : new double[]{0.6, 1.5}) {
            double ys0 = 24;
            double ys1 = 24 + slot;
            TatamiFixtures.Shape sq = TatamiFixtures.minus(TatamiFixtures.rect(5, 5, 45, 45),
                    TatamiFixtures.rect(10, ys0, 40, ys1));
            for (double[] wave : new double[][]{{5, 2}, {10, 2}, {3, 4}}) {
                TatamiFixtures.Scene sc = new TatamiFixtures.Scene(TatamiFixtures.raster(sq, g), g);
                LayerStyle st = style(FillType.ZIGZAG, 0);
                st.waveAmpMm = wave[0];
                st.waveLengthMm = wave[1];
                StitchPath p = new TatamiFill().generate(sc.region, st, sc.ctx, new double[]{5, 5},
                        new double[]{45, 45});
                double core = Math.min(0.3, slot / 2 - 0.05);
                double inSlot = 0;
                int crossing = 0;
                for (int i = 1; i < p.size(); i++) {
                    if (p.kind(i) != Kind.FILL) {
                        continue;
                    }
                    double x0 = p.x(i - 1);
                    double y0 = p.y(i - 1);
                    double len = Math.hypot(p.x(i) - x0, p.y(i) - y0);
                    int m = Math.max(1, (int) Math.ceil(len / 0.01));
                    boolean above = false;
                    boolean below = false;
                    for (int k = 0; k <= m; k++) {
                        double f = (double) k / m;
                        double x = x0 + f * (p.x(i) - x0);
                        double y = y0 + f * (p.y(i) - y0);
                        if (x > 10.5 && x < 39.5) {
                            inSlot += y > ys0 + core && y < ys1 - core ? len / m : 0;
                            above |= y <= ys0;
                            below |= y >= ys1;
                        }
                    }
                    crossing += above && below ? 1 : 0;
                }
                String what = "Schlitz " + slot + " mm, A " + wave[0] + " / λ " + wave[1];
                Check.equal(0, crossing, what + ": Stiche über den Schlitz");
                Check.atMost(0.5, inSlot, what + ": Faden im Schlitz (mm)");
                TatamiFixtures.Metrics m = TatamiFixtures.measure(p, g, sc.mask, Kind.FILL, sc.machine.minStitchMm);
                Check.atLeast(0.985, m.coverage, what + ": Deckung");
            }
        }
    }

    public void testAutoStyleIsTreatedAsTatami() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        Run r = run(sc, style(FillType.AUTO, 0), null, null);
        Check.atLeast(MIN_COVERAGE, r.m.coverage, "AUTO ergibt gerade Reihen");
    }

    public void testStartInsideIsFirstPoint() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        Run r = run(sc, style(FillType.TATAMI, 45), new double[]{30, 30}, new double[]{50, 30});
        Check.near(30, r.path.x(0), 1e-9, "Anfang x");
        Check.near(30, r.path.y(0), 1e-9, "Anfang y");
        Check.atMost(1.0, Math.hypot(r.path.lastX() - 50, r.path.lastY() - 30), "endet am Reihenende nächst end");
    }

    public void testStartOutsideLandsOnOutline() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("U");
        Run r = run(sc, style(FillType.TATAMI, 0), new double[]{30, 1}, null);
        Check.atMost(0.1, Math.abs(sc.region.sdfAt(r.path.x(0), r.path.y(0))), "erster Punkt auf dem Umriss");
        Check.atMost(12.2, Math.hypot(r.path.x(0) - 30, r.path.y(0) - 1), "und zwar dem nächsten (Ecke eines Arms)");
        Check.atMost(3.0, Math.hypot(r.path.lastX() - r.path.x(0), r.path.lastY() - r.path.y(0)),
                "ohne end endet der Faden nahe dem Anfang");
    }

    public void testDeterministic() {
        LayerStyle st = style(FillType.NOISE, 20);
        TatamiFixtures.Scene a = TatamiFixtures.scene("comb");
        TatamiFixtures.Scene b = TatamiFixtures.scene("comb");
        StitchPath p = new TatamiFill().generate(a.region, st, a.ctx, new double[]{0, 0}, new double[]{60, 60});
        StitchPath q = new TatamiFill().generate(b.region, st, b.ctx, new double[]{0, 0}, new double[]{60, 60});
        Check.equal(p.size(), q.size(), "gleiche Punktzahl");
        for (int i = 0; i < p.size(); i++) {
            Check.isTrue(p.x(i) == q.x(i) && p.y(i) == q.y(i) && p.kind(i) == q.kind(i), "Punkt " + i + " gleich");
        }
    }

    public void testRowsAreMarkedSewnAndTravelIsNot() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        run(sc, style(FillType.TATAMI, 0), null, null);
        double[] cls = sc.cost.classify(Polyline.of(12, 30, 48, 30.1));
        Check.atLeast(0.95 * 36, cls[1], "die Fläche gilt danach als genäht");
    }

    public void testCrossSecondLayerFollowsAngle2() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        LayerStyle st = style(FillType.CROSS, 0);
        st.angle2Deg = 90;
        Run r = run(sc, st, null, null);
        int n = r.path.size();
        int vertical = 0;
        int horizontal = 0;
        for (int i = 1; i < n; i++) {
            double dx = Math.abs(r.path.x(i) - r.path.x(i - 1));
            double dy = Math.abs(r.path.y(i) - r.path.y(i - 1));
            if (r.path.kind(i) != Kind.FILL || Math.hypot(dx, dy) < 2) {
                continue;
            }
            if (i < n / 2) {
                horizontal += dy < 1e-6 ? 1 : 0;
            } else {
                vertical += dx < 1e-6 ? 1 : 0;
            }
        }
        Check.isTrue(horizontal > 300 && vertical > 300, "erst waagerechte, dann senkrechte Reihen");
        Check.atLeast(MIN_COVERAGE, r.m.coverage, "Deckung");
        double[] cls = sc.cost.classify(Polyline.of(12, 30, 48, 30.1));
        Check.atLeast(0.95 * 36, cls[1], "beide Lagen gelten als genäht");
    }

    public void testThinTinyAndBorderRegions() {
        Grid g = new Grid(300, 200, TatamiFixtures.PPM);
        TatamiFixtures.Shape[] shapes = {
                TatamiFixtures.rect(2, 5.0, 25, 5.1),                 // 1-px-Linie
                TatamiFixtures.rect(2, 8, 25, 8.5),                   // 5-px-Linie
                TatamiFixtures.rect(5, 12, 5.3, 12.3),                // 3 × 3 px
                TatamiFixtures.rect(-3, -3, 12, 6),                   // berührt den Bildrand
                (x, y) -> Math.abs(x - 20) < 1.5 && y > 1 && y < 19   // Plus
                        || Math.abs(y - 10) < 1.5 && x > 11 && x < 29,
        };
        for (int s = 0; s < shapes.length; s++) {
            TatamiFixtures.Scene sc = new TatamiFixtures.Scene(TatamiFixtures.raster(shapes[s], g), g);
            for (double angle : new double[]{0, 30, 90}) {
                Run r = run(sc, style(FillType.TATAMI, angle), new double[]{0, 0}, new double[]{30, 20});
                Check.isTrue(r.path.size() >= 2, "Form " + s + ": Faden vorhanden");
                Check.atMost(sc.ctx.maxStepMm() + 1e-9, r.m.maxCheb, "Form " + s + ": größte Bewegung");
                for (int i = 0; i < r.path.size(); i++) {
                    Check.atLeast(-0.45, sc.region.sdfAt(r.path.x(i), r.path.y(i)), "Form " + s + ": Punkt am Rand");
                }
            }
        }
    }

    public void testOutlineFallbackWhenNoRowHits() {
        Grid g = new Grid(100, 100, TatamiFixtures.PPM);
        TatamiFixtures.Scene sc = new TatamiFixtures.Scene(
                TatamiFixtures.raster(TatamiFixtures.rect(1, 3.1, 8, 3.3), g), g);
        Run r = run(sc, style(FillType.TATAMI, 0), null, null);
        Check.isTrue(r.path.size() >= 4, "Umriss als Laufstich");
        Check.near(r.path.x(0), r.path.lastX(), 1e-9, "Umriss geschlossen");
        Check.atLeast(0.9, r.m.coverage, "der Strich ist trotzdem gedeckt");
    }

    public void testCancel() {
        TatamiFixtures.Scene sc = TatamiFixtures.scene("disc");
        Cancel c = new Cancel();
        c.cancel();
        FillContext ctx = new FillContext(sc.machine, sc.cost, new Travel(sc.cost, sc.machine), c, 0);
        Check.throwsAny(Cancel.CancelledException.class,
                () -> new TatamiFill().generate(sc.region, style(FillType.TATAMI, 0), ctx, null, null), "Abbruch");
    }

    public void testPerformance100mmDisc() {
        Grid g = new Grid(1100, 1100, TatamiFixtures.PPM);
        TatamiFixtures.Scene sc = new TatamiFixtures.Scene(TatamiFixtures.raster(TatamiFixtures.disc(55, 55, 50), g), g);
        long[] clean = sc.cost.saveSewn();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            sc.cost.restoreSewn(clean);
            long t0 = System.nanoTime();
            new TatamiFill().generate(sc.region, style(FillType.TATAMI, 45), sc.ctx, new double[]{5, 55},
                    new double[]{105, 55});
            best = Math.min(best, (System.nanoTime() - t0) / 1_000_000);
        }
        System.out.println("  100-mm-Scheibe, 0,4 mm: " + best + " ms (SPEC: < 400 ms)");
        Check.atMost(400, best, "Laufzeit 100-mm-Scheibe");
    }
}
