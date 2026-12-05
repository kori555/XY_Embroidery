package stick.fill;

import stick.raster.Grid;
import stick.raster.Labeling;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.OutlineType;
import stick.testkit.Check;

public class FillsTest {

    /** Rechteck w × h mm (10 px/mm) mit Rand als eine Fläche. */
    private static Region rect(double wMm, double hMm) {
        Grid g = new Grid((int) Math.round(wMm * 10) + 20, (int) Math.round(hMm * 10) + 20, 10);
        boolean[] m = new boolean[g.size()];
        for (int j = 10; j < g.h - 10; j++) {
            for (int i = 10; i < g.w - 10; i++) {
                m[g.index(i, j)] = true;
            }
        }
        Labeling lab = Labeling.of(m, g.w, g.h, true);
        return Region.of(0, 0, m, g, lab, 0);
    }

    private static Region disc(double r) {
        int n = (int) Math.ceil(2 * r * 10) + 20;
        Grid g = new Grid(n, n, 10);
        boolean[] m = new boolean[g.size()];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                m[g.index(i, j)] = Math.hypot(g.cx(i) - n / 20.0, g.cy(j) - n / 20.0) <= r;
            }
        }
        return Region.of(0, 0, m, g, Labeling.of(m, n, n, true), 0);
    }

    public void testAutoRule() {
        LayerStyle auto = new LayerStyle();
        Check.equal(FillType.CENTERLINE, Fills.resolveAuto(rect(30, 0.3), auto), "dünne Linie → Mittellinie");
        Check.equal(FillType.SATIN, Fills.resolveAuto(rect(30, 3), auto), "schmaler langer Streifen → Satin");
        Check.equal(FillType.TATAMI, Fills.resolveAuto(rect(6, 3), auto), "kurzer Stummel → Tatami");
        Check.equal(FillType.TATAMI, Fills.resolveAuto(disc(10), auto), "Scheibe → Tatami");
        Check.equal(FillType.TATAMI, Fills.resolveAuto(rect(40, 8), auto), "breiter Balken → Tatami");
        LayerStyle wave = new LayerStyle();
        wave.fill = FillType.WAVE;
        Check.equal(FillType.WAVE, Fills.resolveAuto(rect(30, 0.3), wave), "feste Stichart bleibt");
    }

    public void testLayerDecidesLinesTogether() {
        LayerStyle auto = new LayerStyle();
        // Striche knapp um die Schwelle: alle gleich, nach der Mehrheit der Fläche.
        double t = auto.centerlineMaxWidthMm;
        java.util.List<Region> near = java.util.List.of(rect(40, t - 0.1), rect(40, t + 0.1), rect(10, t - 0.1));
        FillType[] n = Fills.resolveLayer(near, auto);
        Check.equal(n[0], n[1], "gleich dicke Striche gleich gestickt");
        Check.equal(n[1], n[2], "auch die kurze Insel");
        // Eine deutlich dünnere Haarlinie behält die Mittellinie, ein Balken bleibt Tatami.
        java.util.List<Region> mixed = java.util.List.of(rect(40, 2 * t), rect(40, 2 * t), rect(40, 0.3), rect(40, 8));
        FillType[] m = Fills.resolveLayer(mixed, auto);
        Check.equal(FillType.SATIN, m[0], "breiter Strich Satin");
        Check.equal(FillType.CENTERLINE, m[2], "Haarlinie bleibt Mittellinie");
        Check.equal(FillType.TATAMI, m[3], "Balken bleibt Tatami");
    }

    public void testStitchedBand() {
        Check.isTrue(Fills.stitchedBand(disc(5), FillType.TATAMI) == null, "deckend: ganze Fläche");
        Check.isTrue(Fills.stitchedBand(disc(5), FillType.SATIN) == null, "Satin deckt");
        Region d = disc(5);
        boolean[] band = Fills.stitchedBand(d, FillType.OUTLINE);
        int in = 0;
        int inner = 0;
        for (int p = 0; p < band.length; p++) {
            Check.isFalse(band[p] && !d.mask[p], "Band nur in der Fläche");
            if (!d.mask[p]) {
                continue;
            }
            double sdf = d.sdf.v[p];
            if (sdf <= 0.3) {
                Check.isTrue(band[p], "Randpixel (sdf " + sdf + ") im Konturband");
            }
            if (sdf > Fills.OUTLINE_BAND_MM) {
                Check.isFalse(band[p], "Innenpixel (sdf " + sdf + ") nicht im Konturband");
                inner++;
            }
            in += band[p] ? 1 : 0;
        }
        Check.atLeast(1000, inner, "die Mitte bleibt frei");
        // Ring der Breite ≈ 0,45 mm um r = 5: 2π · 5 · 0,45 mm² ≈ 14 mm² ≈ 1400 px.
        Check.near(2 * Math.PI * 5 * Fills.OUTLINE_BAND_MM * 100, in, 350, "Bandfläche");

        Region line = rect(30, 0.3);
        boolean[] cl = Fills.stitchedBand(line, FillType.CENTERLINE);
        int cnt = 0;
        for (int p = 0; p < cl.length; p++) {
            Check.isFalse(cl[p] && !line.mask[p], "Mittellinienband nur in der Fläche");
            cnt += cl[p] ? 1 : 0;
        }
        Check.atLeast(250, cnt, "Band längs der Linie");
        // Kontur eines Strichs ohne Konturlinie: OutlineRun stickt die Mittellinie, das Band folgt ihr.
        Region thin = rect(30, 0.6);
        boolean[] tb = Fills.stitchedBand(thin, FillType.OUTLINE);
        Check.isTrue(OutlineRun.loops(thin).isEmpty(), "zu dünn für eine Kontur");
        int tc = 0;
        int all = 0;
        for (int p = 0; p < tb.length; p++) {
            tc += tb[p] ? 1 : 0;
            all += thin.mask[p] ? 1 : 0;
        }
        Check.isTrue(tc > 0 && tc < all, "Mittellinienband statt ganzer Fläche");
    }

    public void testTakesUnderlay() {
        Check.isTrue(Fills.takesUnderlay(FillType.TATAMI), "Tatami");
        Check.isTrue(Fills.takesUnderlay(FillType.CROSS), "Kreuz");
        Check.isTrue(Fills.takesUnderlay(FillType.CONCENTRIC), "Konzentrisch");
        Check.isTrue(Fills.takesUnderlay(FillType.SPIRAL), "Spirale");
        Check.isFalse(Fills.takesUnderlay(FillType.SATIN), "Satin stickt seine Mittellinie selbst");
        Check.isFalse(Fills.takesUnderlay(FillType.CENTERLINE), "Mittellinie");
        Check.isFalse(Fills.takesUnderlay(FillType.OUTLINE), "Nur Kontur");
    }

    public void testRegistry() {
        Check.isTrue(Fills.generatorFor(FillType.TATAMI) instanceof TatamiFill, "Tatami");
        Check.isTrue(Fills.generatorFor(FillType.CROSS) instanceof TatamiFill, "Kreuz");
        Check.isTrue(Fills.generatorFor(FillType.NOISE) instanceof TatamiFill, "Fluss");
        Check.isTrue(Fills.generatorFor(FillType.CONCENTRIC) instanceof ContourFill, "Konzentrisch");
        Check.isTrue(Fills.generatorFor(FillType.SPIRAL) instanceof SpiralFill, "Spirale");
        Check.isTrue(Fills.generatorFor(FillType.SATIN) instanceof SatinFill, "Satin");
        Check.isTrue(Fills.generatorFor(FillType.CENTERLINE) instanceof CenterlineFill, "Mittellinie");
        Check.isTrue(Fills.generatorFor(FillType.OUTLINE) instanceof OutlineRun, "Nur Kontur");
        Check.throwsAny(IllegalArgumentException.class, () -> Fills.generatorFor(FillType.AUTO), "AUTO");
        Check.throwsAny(IllegalArgumentException.class, () -> Fills.generatorFor(FillType.NONE), "NONE");
        Check.isTrue(Fills.outlineFor(OutlineType.NONE) == null, "kein Rand");
        Check.isTrue(Fills.outlineFor(OutlineType.RUN) instanceof OutlineRun, "Laufstich-Rand");
        Check.isTrue(Fills.outlineFor(OutlineType.TRIPLE) instanceof OutlineRun, "Dreifach-Rand");
        Check.isTrue(Fills.outlineFor(OutlineType.SATIN) instanceof SatinBorder, "Satinrand");
        Check.isTrue(Fills.underlay() instanceof UnderlayFill, "Unterlage");
        Check.isFalse(Fills.generatorFor(FillType.TATAMI) == Fills.generatorFor(FillType.TATAMI),
                "je Aufruf eine eigene Instanz");
    }
}
