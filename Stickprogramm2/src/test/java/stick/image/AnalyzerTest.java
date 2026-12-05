package stick.image;

import stick.settings.ColorMode;
import stick.settings.Settings;
import stick.testkit.Check;
import stick.util.Cancel;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Locale;

/** Die Beispielbilder von Anfang bis Ende: Modus, Ebenen, Linientreue, keine Lücken, Tempo. */
public class AnalyzerTest {

    private record Case(String file, double widthMm, ColorMode mode, int minLayers, int maxLayers) {
    }

    private static final Case[] CASES = {
        new Case("logo.png", 100, ColorMode.MULTI, 4, 4),
        new Case("transparenz.png", 120, ColorMode.MULTI, 2, 2),
        new Case("strichzeichnung.png", 100, ColorMode.MONO, 1, 1),
        new Case("dose-linien.png", 150, ColorMode.MONO, 1, 1),
        new Case("silhouette.png", 80, ColorMode.MONO, 1, 1),
        new Case("weiss-auf-dunkel.png", 100, ColorMode.MONO, 1, 1),
        new Case("verlauf.png", 100, ColorMode.MULTI, 3, 4),
        new Case("drache.png", 150, ColorMode.MULTI, 2, 3),
    };

    public void testSampleModesAndLayers() {
        for (Case c : CASES) {
            BufferedImage img = ImageFixtures.image(c.file);
            if (img == null) {
                continue;
            }
            Analysis a = ImageFixtures.analyze(img, ImageFixtures.settings(c.widthMm));
            Check.equal(c.mode, a.modeUsed, c.file + ": Modus");
            Check.equal(c.mode, a.suggestedMode, c.file + ": Vorschlag");
            Check.isTrue(a.labels.count() >= c.minLayers && a.labels.count() <= c.maxLayers,
                    c.file + ": Ebenen " + a.labels.count());
            Check.near(c.widthMm, a.widthMm, 1e-9, c.file + ": Breite");
            Check.near(a.widthMm, a.grid.widthMm(), 0.1, c.file + ": Raster passt zur Breite");
        }
    }

    public void testWhiteOnDarkStitchesTheWhiteGraphic() {
        BufferedImage img = ImageFixtures.image("weiss-auf-dunkel.png");
        if (img == null) {
            return;
        }
        Analysis a = ImageFixtures.analyze(img, ImageFixtures.settings(100));
        Check.atLeast(230, ColorUtil.luma(a.labels.rgb(0)), "Weiß gestickt");
        Check.isTrue(a.backgroundRgb != null && ColorUtil.luma(a.backgroundRgb) < 40, "dunkler Grund erkannt");
    }

    /** Strichzeichnung: Die Linien sind mindestens zu 95 % da, verglichen mit einer schlichten Schwelle. */
    public void testLineArtCoverage() {
        for (String f : new String[]{"strichzeichnung.png", "dose-linien.png"}) {
            for (ColorMode mode : new ColorMode[]{ColorMode.AUTO, ColorMode.MULTI}) {
                BufferedImage img = ImageFixtures.image(f);
                if (img == null) {
                    continue;
                }
                Settings s = ImageFixtures.settings(120);
                s.colorMode = mode;
                Analysis a = ImageFixtures.analyze(img, s);
                Check.equal(1, a.labels.count(), f + " " + mode + ": eine Ebene");
                int[] px = a.working.getRGB(0, 0, a.grid.w, a.grid.h, null, 0, a.grid.w);
                long dark = 0;
                long covered = 0;
                for (int p = 0; p < px.length; p++) {
                    if (ColorUtil.opaque(px[p]) && ColorUtil.luma(px[p]) < 128) {
                        dark++;
                        if (a.labels.labels[p] >= 0) {
                            covered++;
                        }
                    }
                }
                double cov = covered / (double) dark;
                double ratio = a.labels.stitchedPixels() / (double) dark;
                System.out.printf(Locale.ROOT, "   %s %s: Abdeckung %.4f, Fläche/Schwelle %.3f%n", f, mode, cov, ratio);
                Check.atLeast(0.95, cov, f + " " + mode + ": Linien erhalten");
                Check.atMost(1.3, ratio, f + " " + mode + ": nicht verdickt");
            }
        }
    }

    /**
     * Drache: roter Körper, gelber Rand (und dunkle Kontur), keine Saum-Ebenen; das Aufräumen
     * ändert fast nur Kantenpixel.
     */
    public void testFreisteller() {
        BufferedImage img = ImageFixtures.image("drache.png");
        if (img == null) {
            return;
        }
        Settings s = ImageFixtures.settings(150);
        Analysis a = ImageFixtures.analyze(img, s);
        LabelMap m = a.labels;
        int red = m.rgb(0);
        int yellow = m.rgb(1);
        Check.isTrue(((red >> 16) & 0xFF) > 170 && ((red >> 8) & 0xFF) < 120,
                "größte Ebene rot: " + ColorUtil.hex(red));
        Check.isTrue(((yellow >> 16) & 0xFF) > 190 && ((yellow >> 8) & 0xFF) > 150,
                "zweite gelb: " + ColorUtil.hex(yellow));
        double[] edge = ImageFixtures.edgeShare(m, 1);
        for (int l = 0; l < m.count(); l++) {
            System.out.printf(Locale.ROOT, "   Ebene %d %s: %.1f mm², %.0f %% Randpixel%n", l, ColorUtil.hex(m.rgb(l)),
                    m.areaMm2(l), 100 * edge[l]);
            Check.atMost(0.75, edge[l], "keine Saum-Ebene " + l);
        }
        Stages st = Stages.run(img, s);
        int[] d = Dist.inner(st.before, st.w, st.h);
        long fg = 0;
        long inner = 0;
        for (int p = 0; p < d.length; p++) {
            if (st.before[p] >= 0) {
                fg++;
            }
            if (st.before[p] != st.after[p] && d[p] > 2 * Dist.UNIT) {
                inner++;
            }
        }
        System.out.printf(Locale.ROOT, "   Aufräumen: %d Pixel geändert (%.3f %%), davon abseits der Kanten %.4f %%%n",
                st.stats.changedPixels, 100.0 * st.stats.changedPixels / fg, 100.0 * inner / fg);
        Check.atMost(0.005, inner / (double) fg, "Aufräumen abseits der Kanten");
        Check.atMost(0.01, st.stats.changedPixels / (double) fg, "Aufräumen insgesamt");
    }

    /**
     * Keine Lücken: Ein Pixel, das vor dem Aufräumen gestickt würde, bleibt gestickt — außer es
     * gehörte zu einem Fleck unter der Mindestfläche, der dem Hintergrund zugeschlagen wurde.
     */
    public void testCleanupNeverOpensGaps() {
        for (Case c : CASES) {
            BufferedImage img = ImageFixtures.image(c.file);
            if (img == null) {
                continue;
            }
            Settings s = ImageFixtures.settings(c.widthMm);
            Stages st = Stages.run(img, s);
            Components cc = Components.of(st.before, st.w, st.h);
            double minPx = s.minAreaMm2 * st.ppm * st.ppm;
            for (int p = 0; p < st.before.length; p++) {
                if (st.before[p] >= 0 && st.after[p] < 0) {
                    Check.isTrue(cc.area[cc.id[p]] < minPx, c.file + ": Lücke bei Pixel " + p);
                }
            }
        }
    }

    public void testDeterministic() {
        BufferedImage img = ImageFixtures.image("drache.png");
        if (img == null) {
            return;
        }
        Settings s = ImageFixtures.settings(120);
        Analysis a = ImageFixtures.analyze(img, s);
        Analysis b = ImageFixtures.analyze(img, s);
        Check.isTrue(Arrays.equals(a.labels.labels, b.labels.labels), "gleiche Beschriftung");
        Check.isTrue(Arrays.equals(a.labels.palette(), b.labels.palette()), "gleiche Farben");
        Check.equal(a.notes, b.notes, "gleiche Hinweise");
    }

    /** Ziel: Drache bei 240 mm (≈ 2400 × 1950 Arbeitspixel) unter 1,5 s, warm gemessen. */
    public void testPerformanceFreisteller240() {
        BufferedImage img = ImageFixtures.image("drache.png");
        if (img == null) {
            return;
        }
        Settings s = ImageFixtures.settings(240);
        ImageFixtures.analyze(img, s);
        long best = Long.MAX_VALUE;
        Analysis a = null;
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            a = Analyzer.analyze(img, s, Cancel.NEVER, stick.util.Progress.NONE);
            best = Math.min(best, System.nanoTime() - t0);
        }
        System.out.printf(Locale.ROOT, "   Drache 240 mm, %d × %d: %.0f ms%n", a.grid.w, a.grid.h, best / 1e6);
        Check.atMost(1500, best / 1e6, "Laufzeit (ms)");
    }

    /** Die Stufen einzeln, um vor und nach dem Aufräumen zu vergleichen. */
    private record Stages(int[] before, int[] after, int w, int h, double ppm, Cleanup.Stats stats) {

        static Stages run(BufferedImage img, Settings s) {
            Prepared p = Prepare.prepare(img, s, Cancel.NEVER);
            Quantizer.Result q = Quantizer.run(p, s.colorCount, Cancel.NEVER);
            int[] lab = Resample.labels(q.labels, q.w, q.h, q.count, p.grid.w, p.grid.h,
                    new double[]{p.sx, p.sy, p.ox, p.oy}, Cancel.NEVER);
            int[] before = lab.clone();
            Cleanup.Stats st = Cleanup.run(lab, p.grid.w, p.grid.h, p.grid.ppm, s.minAreaMm2, s.minWidthMm,
                    Cancel.NEVER);
            return new Stages(before, lab, p.grid.w, p.grid.h, p.grid.ppm, st);
        }
    }
}
