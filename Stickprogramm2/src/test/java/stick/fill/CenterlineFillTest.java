package stick.fill;

import stick.testkit.TestFiles;
import stick.geom.Geo;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.raster.Grid;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;
import stick.util.Cancel;
import stick.util.Progress;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class CenterlineFillTest {

    private static final LayerStyle STYLE = new LayerStyle();

    /** Erzeugt, misst, zeichnet und prüft die Grundregeln (Maschinengrenze, Abdeckung, keine Verbindungen). */
    private static StitchPath check(String name, CenterlineKit kit, Region r, double[] start, double[] end)
            throws IOException {
        long t0 = System.nanoTime();
        StitchPath p = new CenterlineFill().generate(r, STYLE, kit.ctx, start, end);
        double ms = (System.nanoTime() - t0) / 1e6;
        CenterlineKit.Metrics m = kit.measure(p);
        double cover = kit.skeletonCoverage(List.of(p), 0.3, r.id);
        System.out.printf(java.util.Locale.ROOT, "  %-14s %s, Skelett abgedeckt %.2f %%, %.1f ms%n",
                name, m, 100 * cover, ms);
        CenterlineKit.render(CenterlineKit.OUT.resolve("cl-" + name + ".png"), kit.grid, kit.mask, List.of(p),
                20, null);
        Check.atMost(kit.ctx.maxStepMm() + 1e-9, m.maxCheb, name + ": Maschinengrenze");
        Check.atMost(kit.machine.maxStepUnits(), m.maxChebUnits, name + ": Grenze auf dem 0,1-mm-Raster");
        Check.equal(0.0, m.travelMm, name + ": keine Verbindung neben der Linie");
        Check.atLeast(1.0, cover, name + ": jedes Skelettpixel ≤ 0,3 mm vom Faden");
        for (int i = 0; i < p.size(); i++) {
            Check.equal(Kind.RUN, p.kind(i), name + ": Art");
        }
        return p;
    }

    private static CenterlineKit canvas(double wMm, double hMm) {
        Grid g = new Grid((int) Math.round(wMm * 10), (int) Math.round(hMm * 10), 10);
        return new CenterlineKit(g, new boolean[g.size()]);
    }

    public void testStraightLinesAllWidths() throws IOException {
        for (double w : new double[]{0.1, 0.3, 0.5, 1.0}) {
            CenterlineKit kit = canvas(30, 12);
            CenterlineKit.stroke(kit.mask, kit.grid, w, 3, 3, 27, 9);
            kit = new CenterlineKit(kit.grid, kit.mask);
            StitchPath p = check("line-" + w, kit, kit.largest(), new double[]{27, 9}, null);
            CenterlineKit.Metrics m = kit.measure(p);
            Check.near(0, m.runMm - m.distinctRunMm, 1e-6, "Linie ohne Doppelnaht");
            Check.atMost(1.0, Geo.dist(p.x(0), p.y(0), 27, 9), "Start am Wunschende");
            Check.atLeast(24.7 - 0.2, m.runMm, "fast ganze Länge gestickt (" + w + " mm)");
        }
    }

    public void testOnePixelDiagonalAndStaircaseAreSmooth() throws IOException {
        CenterlineKit kit = canvas(40, 20);
        CenterlineKit.pixelLine(kit.mask, kit.grid, 20, 20, 380, 60);
        CenterlineKit.pixelLine(kit.mask, kit.grid, 20, 150, 380, 110);
        kit = new CenterlineKit(kit.grid, kit.mask);
        for (int c = 0; c < kit.lab.count; c++) {
            StitchPath p = check("pixel-" + c, kit, kit.region(c), null, null);
            // Flache Pixeltreppe: Die Stiche liegen auf der Geraden, nicht auf den Stufen.
            double ax = p.x(0);
            double ay = p.y(0);
            double bx = p.x(p.size() - 1);
            double by = p.y(p.size() - 1);
            for (int i = 0; i < p.size(); i++) {
                Check.atMost(0.08, Geo.distToSegment(p.x(i), p.y(i), ax, ay, bx, by), "Einstich auf der Geraden");
            }
            Check.atMost(Math.ceil(p.length() / STYLE.runStitchMm) + 2, p.size(),
                    "volle Stichlänge statt kurzer Stiche an den Treppenstufen");
        }
    }

    public void testRingStartsNearStart() throws IOException {
        CenterlineKit kit = canvas(20, 20);
        CenterlineKit.ring(kit.mask, kit.grid, 10, 10, 6, 0.4);
        kit = new CenterlineKit(kit.grid, kit.mask);
        StitchPath p = check("ring", kit, kit.largest(), new double[]{16.3, 10.5}, null);
        Check.atMost(1.0, Geo.dist(p.x(0), p.y(0), 16.3, 10.5), "Start am Wunschpunkt");
        Check.atMost(1e-9, Geo.dist(p.x(0), p.y(0), p.lastX(), p.lastY()), "Ring endet am Start");
        CenterlineKit.Metrics m = kit.measure(p);
        Check.near(0, m.runMm - m.distinctRunMm, 1e-6, "Ring einfach");
    }

    public void testPlusAndTee() throws IOException {
        CenterlineKit kit = canvas(24, 24);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.5, 2, 12, 22, 12);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.5, 12, 2, 12, 22);
        kit = new CenterlineKit(kit.grid, kit.mask);
        StitchPath p = check("plus", kit, kit.largest(), null, null);
        CenterlineKit.Metrics m = kit.measure(p);
        // Vier Arme à ~10 mm: zwei Enden bleiben offen, ein Armpaar wird doppelt genäht.
        Check.near(20, m.runMm - m.distinctRunMm, 1.0, "genau ein Armpaar doppelt");

        CenterlineKit tee = canvas(24, 24);
        CenterlineKit.stroke(tee.mask, tee.grid, 0.3, 2, 6, 22, 6);
        CenterlineKit.stroke(tee.mask, tee.grid, 0.3, 12, 6, 12, 22);
        tee = new CenterlineKit(tee.grid, tee.mask);
        StitchPath q = check("tee", tee, tee.largest(), new double[]{2, 6}, new double[]{22, 6});
        CenterlineKit.Metrics mq = tee.measure(q);
        Check.near(16, mq.runMm - mq.distinctRunMm, 1.0, "Stiel doppelt, Balken einfach");
        Check.atMost(1.0, Geo.dist(q.lastX(), q.lastY(), 22, 6), "Ende am Wunschpunkt");
    }

    public void testFigureEightGoesStraightThroughCrossing() throws IOException {
        CenterlineKit kit = canvas(40, 24);
        double[] xy = new double[2 * 401];
        for (int k = 0; k <= 400; k++) {
            double t = 2 * Math.PI * k / 400;
            xy[2 * k] = 20 + 16 * Math.sin(t);
            xy[2 * k + 1] = 12 + 8 * Math.sin(t) * Math.cos(t);
        }
        CenterlineKit.stroke(kit.mask, kit.grid, 0.4, xy);
        kit = new CenterlineKit(kit.grid, kit.mask);
        StitchPath p = check("eight", kit, kit.largest(), null, null);
        CenterlineKit.Metrics m = kit.measure(p);
        Check.near(0, m.runMm - m.distinctRunMm, 1e-6, "Acht ohne Doppelnaht");
        // An der Kreuzung (20, 12) knickt die Naht nicht ab.
        for (int i = 1; i + 1 < p.size(); i++) {
            if (Geo.dist(p.x(i), p.y(i), 20, 12) < 1.0) {
                double ax = p.x(i) - p.x(i - 1);
                double ay = p.y(i) - p.y(i - 1);
                double bx = p.x(i + 1) - p.x(i);
                double by = p.y(i + 1) - p.y(i);
                double cos = (ax * bx + ay * by) / (Math.hypot(ax, ay) * Math.hypot(bx, by));
                Check.atLeast(Math.cos(Math.toRadians(35)), cos, "gerade durch die Kreuzung");
            }
        }
    }

    public void testShallowCrossingsGoStraight() throws IOException {
        // Zwei lange Striche, die sich unter 20°, 40° und 60° kreuzen; die Enden liegen so, dass
        // kein Arm doppelt genäht werden muss, wenn die Naht an der Kreuzung geradeaus läuft.
        for (int deg : new int[]{20, 40, 60}) {
            CenterlineKit kit = canvas(50, 30);
            double a = Math.toRadians(deg / 2.0);
            double dx = 20 * Math.cos(a);
            double dy = 20 * Math.sin(a);
            CenterlineKit.stroke(kit.mask, kit.grid, 0.6, 25 - dx, 15 - dy, 25 + dx, 15 + dy);
            CenterlineKit.stroke(kit.mask, kit.grid, 0.6, 25 - dx, 15 + dy, 25 + dx, 15 - dy);
            kit = new CenterlineKit(kit.grid, kit.mask);
            StitchPath p = check("x" + deg, kit, kit.largest(), null, null);
            for (int i = 1; i + 1 < p.size(); i++) {
                if (Geo.dist(p.x(i), p.y(i), 25, 15) < 2.5) {
                    double ax = p.x(i) - p.x(i - 1);
                    double ay = p.y(i) - p.y(i - 1);
                    double bx = p.x(i + 1) - p.x(i);
                    double by = p.y(i + 1) - p.y(i);
                    double turn = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1,
                            (ax * bx + ay * by) / (Math.hypot(ax, ay) * Math.hypot(bx, by))))));
                    Check.atMost(15 + (180 - deg), turn, "kein Umweg an der Kreuzung (" + deg + "°)");
                }
            }
        }
    }

    public void testLargeMeshIsFast() throws IOException {
        // Gitter 100 × 70 mm, Linien alle 2 mm: ~1700 Kreuzungen, ~170 offene Enden.
        CenterlineKit kit = canvas(104, 74);
        for (double x = 3; x <= 101; x += 2) {
            CenterlineKit.stroke(kit.mask, kit.grid, 0.3, x, 2, x, 72);
        }
        for (double y = 3; y <= 71; y += 2) {
            CenterlineKit.stroke(kit.mask, kit.grid, 0.3, 2, y, 102, y);
        }
        kit = new CenterlineKit(kit.grid, kit.mask);
        Region r = kit.largest();
        long best = Long.MAX_VALUE;
        StitchPath p = null;
        for (int run = 0; run < 3; run++) {
            long t0 = System.nanoTime();
            p = new CenterlineFill().generate(r, STYLE, kit.ctx, new double[]{2, 2}, null);
            best = Math.min(best, System.nanoTime() - t0);
        }
        CenterlineKit.Metrics m = kit.measure(p);
        System.out.printf(java.util.Locale.ROOT, "  Gitter: %s, Skelett abgedeckt %.2f %%, %.0f ms%n", m,
                100 * kit.skeletonCoverage(List.of(p), 0.3, r.id), best / 1e6);
        Check.atMost(kit.ctx.maxStepMm() + 1e-9, m.maxCheb, "Maschinengrenze");
        Check.atMost(1500, best / 1e6, "Laufzeit (ms)");
        // Jede Linie ist gerade: an keiner Kreuzung darf die Naht ohne Not abbiegen.
        Check.atMost(0.25, m.runMm / m.distinctRunMm - 1, "Mehrlänge");
    }

    public void testTripleRunAndDeterminism() {
        CenterlineKit kit = canvas(30, 30);
        CenterlineKit.ring(kit.mask, kit.grid, 15, 15, 8, 0.4);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.4, 7, 15, 23, 15);
        kit = new CenterlineKit(kit.grid, kit.mask);
        Region r = kit.largest();
        StitchPath single = new CenterlineFill().generate(r, STYLE, kit.ctx, null, null);
        StitchPath again = new CenterlineFill().generate(r, STYLE, kit.ctx, null, null);
        Check.equal(single.size(), again.size(), "deterministisch: Punktzahl");
        for (int i = 0; i < single.size(); i++) {
            Check.isTrue(single.x(i) == again.x(i) && single.y(i) == again.y(i), "deterministisch: Punkt " + i);
        }
        LayerStyle triple = STYLE.copy();
        triple.runRepeats = 3;
        StitchPath t = new CenterlineFill().generate(r, triple, kit.ctx, null, null);
        Check.near(3 * single.length(), t.length(), 1e-6, "Dreifachstich: jeder Stich dreimal");
        Check.atMost(kit.ctx.maxStepMm() + 1e-9, t.maxChebyshev(), "Maschinengrenze");
    }

    public void testStartInsideStrokeAndEnd() {
        CenterlineKit kit = canvas(30, 12);
        CenterlineKit.stroke(kit.mask, kit.grid, 1.0, 3, 6, 27, 6);
        kit = new CenterlineKit(kit.grid, kit.mask);
        // Start am Strichrand mitten auf der Linie, Ende am rechten Ende.
        StitchPath p = new CenterlineFill().generate(kit.largest(), STYLE, kit.ctx, new double[]{12, 6.45},
                new double[]{27, 6});
        Check.atMost(1.0, Geo.dist(p.x(0), p.y(0), 12, 6.45), "Start ≤ 1 mm vom Wunschpunkt");
        Check.atMost(0.5, Geo.dist(p.lastX(), p.lastY(), 27, 6), "Ende am Wunschpunkt");
        CenterlineKit.Metrics m = kit.measure(p);
        // Hin zum linken Ende und zurück: die 9 mm dorthin liegen doppelt.
        Check.near(9, m.runMm - m.distinctRunMm, 1.0, "nur das Stück zum linken Ende doppelt");
    }

    public void testRealLineArtQualityGates() throws IOException {
        Path img = TestFiles.sample("dose-linien.png");
        if (!Files.exists(img)) {
            System.out.println("  (übersprungen: " + img + " fehlt)");
            return;
        }
        Settings s = new Settings();
        s.widthMm = 150;
        Analysis a = Analyzer.analyze(ImageLoader.load(img), s, Cancel.NEVER, Progress.NONE);
        CenterlineKit kit = new CenterlineKit(a.grid, a.labels.mask(0));
        List<StitchPath> paths = new ArrayList<>();
        double[] cur = null;
        long t0 = System.nanoTime();
        for (int c = 0; c < kit.lab.count; c++) {
            StitchPath p = new CenterlineFill().generate(kit.region(c), STYLE, kit.ctx, cur, null);
            paths.add(p);
            cur = new double[]{p.lastX(), p.lastY()};
        }
        double ms = (System.nanoTime() - t0) / 1e6;
        CenterlineKit.Metrics m = kit.measure(paths);
        double cover = kit.skeletonCoverage(paths, 0.3, -1);
        System.out.printf(java.util.Locale.ROOT, "  dose-linien 150 mm: %d Flächen, %s, Skelett abgedeckt %.2f %%,"
                + " %.0f ms%n", kit.lab.count, m, 100 * cover, ms);
        Check.atMost(kit.machine.maxStepUnits(), m.maxChebUnits, "Maschinengrenze");
        Check.equal(0, m.shortStitches, "keine Stiche unter der Mindestlänge");
        Check.equal(0, m.zeroStitches, "keine doppelten Einstiche");
        Check.equal(0.0, m.travelMm, "keine Verbindung innerhalb einer Fläche");
        Check.atLeast(0.995, cover, "Skelettpixel ≤ 0,3 mm vom Faden");
        Check.atMost(0.10, m.runMm / m.distinctRunMm - 1, "Mehrlänge durch Doppelnaht");
    }

    public void testNoisyRegionStaysBounded() {
        // Verrauschtes Foto als Mittellinie: dichtes Zufallsmuster, Tausende Verzweigungen.
        CenterlineKit kit = canvas(60, 60);
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(7);
        for (int q = 0; q < kit.mask.length; q++) {
            kit.mask[q] = rnd.nextDouble() < 0.45;
        }
        kit = new CenterlineKit(kit.grid, kit.mask);
        Region r = kit.largest();
        long t0 = System.nanoTime();
        StitchPath p = new CenterlineFill().generate(r, STYLE, kit.ctx, null, null);
        double ms = (System.nanoTime() - t0) / 1e6;
        CenterlineKit.Metrics m = kit.measure(p);
        System.out.printf(java.util.Locale.ROOT, "  Rauschen: %s, %.0f ms%n", m, ms);
        Check.atMost(kit.ctx.maxStepMm() + 1e-9, m.maxCheb, "Maschinengrenze");
        Check.atMost(10000, ms, "Laufzeit (ms)");
    }

    public void testTinyDotBecomesTack() throws IOException {
        CenterlineKit kit = canvas(6, 6);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.4, 3, 3, 3.05, 3);
        kit = new CenterlineKit(kit.grid, kit.mask);
        StitchPath p = new CenterlineFill().generate(kit.largest(), STYLE, kit.ctx, null, null);
        Check.equal(3, p.size(), "Heftstich: drei Einstiche");
        Check.atLeast(kit.machine.minStitchMm, Geo.dist(p.x(0), p.y(0), p.x(1), p.y(1)), "Stichlänge");
        Check.atMost(0.5, Geo.dist(p.x(0), p.y(0), 3, 3), "in der Mitte");
    }

    /**
     * Dünne Linien aus einem gefüllten Punkt: Das Zurechtrücken der Verzweigung kürzte die
     * Arme um bis zu die Punktbreite und verband gerade über den Stoff (bis 0,46 mm daneben).
     */
    public void testDotWithThinArmsStaysOnShape() {
        Grid g = new Grid(500, 400, 10);
        for (double dot : new double[]{2.5, 4, 6, 10}) {
            double cx = 25;
            double cy = 20;
            double rr = dot / 2;
            SatinKit.Shape s = SatinKit.union(
                    (x, y) -> Math.hypot(x - cx, y - cy) <= rr,
                    SatinKit.stroke(0.5, stick.geom.Polyline.of(cx, cy, cx + rr + 1.0, cy, cx + rr + 1.0, cy + 12)),
                    SatinKit.stroke(0.5, stick.geom.Polyline.of(cx, cy, cx - rr - 1.0, cy, cx - rr - 1.0, cy - 12)),
                    SatinKit.stroke(0.5, stick.geom.Polyline.of(cx, cy, cx, cy - rr - 1.0, cx + 12, cy - rr - 1.0)));
            SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(s, g), g);
            StitchPath p = new CenterlineFill().generate(sc.region, new LayerStyle(), sc.ctx, null, null);
            double worst = 0;
            for (int i = 1; i < p.size(); i++) {
                if (p.kind(i) != Kind.RUN) {
                    continue;
                }
                for (int k = 0; k <= 20; k++) {
                    double t = k / 20.0;
                    worst = Math.max(worst, -sc.region.sdfAt(p.x(i - 1) + t * (p.x(i) - p.x(i - 1)),
                            p.y(i - 1) + t * (p.y(i) - p.y(i - 1))));
                }
            }
            Check.atMost(0.1, worst, "Punkt " + dot + " mm: Laufstich neben der Fläche");
        }
    }
}
