package stick.fill;

import stick.testkit.TestFiles;
import java.io.File;
import java.util.Locale;
import java.util.Map;

import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Messtabelle und Bilder für den Bericht (kein Test, {@code MAIN=stick.fill.TatamiReport}):
 * Prüfformen × Winkel 0/45/90, dazu die blaue Ebene von logo.png und der rote Körper
 * von drache.png bei 120 mm, außerdem alle Muster und die Unterlage.
 *
 * <p>Argument: Namensteile, die laufen sollen (etwa {@code disc,logo,pattern,underlay,perf});
 * ohne Argument alles. Bilder nach {@link TatamiFixtures#PNG_DIR}: {@code <fall>.png}
 * (links in Stickreihenfolge, rechts Verbindungen magenta obenauf), {@code _real}
 * (wie gestickt), {@code _time} (Farbe = Stickzeit), {@code _zoom}/{@code _zoomend}
 * (Ausschnitte). {@code -Dtatami.crop=x0,y0,x1,y1} zeichnet zusätzlich einen Ausschnitt,
 * {@code -Dtatami.short=true} listet Stiche unter der Mindestlänge.</p>
 */
public final class TatamiReport {



    private TatamiReport() {
    }

    public static void main(String[] args) throws Exception {
        String only = args.length > 0 ? args[0] : "";
        System.out.println("| Fläche | Winkel | Punkte | Faden mm | Verb. | Verb. mm | verdeckt | obenauf | blank mm |"
                + " ohne Enden: obenauf / blank | max Tscheb. | kurz (Wenden) | Deckung % | ms |");
        System.out.println("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|");
        for (Map.Entry<String, TatamiFixtures.Shape> e : TatamiFixtures.shapes().entrySet()) {
            if (!only.isEmpty() && !only.contains(e.getKey())) {
                continue;
            }
            for (int angle : new int[]{0, 45, 90}) {
                TatamiFixtures.Scene sc = TatamiFixtures.scene(e.getKey());
                LayerStyle st = new LayerStyle();
                st.fill = FillType.TATAMI;
                st.angleDeg = angle;
                run(e.getKey() + "_" + angle, sc, st, 12);
            }
        }
        if (only.isEmpty() || only.contains("pattern")) {
            for (FillType t : new FillType[]{FillType.WAVE, FillType.ZIGZAG, FillType.NOISE, FillType.CROSS}) {
                for (String shape : new String[]{"disc", "donut", "comb"}) {
                    LayerStyle st = new LayerStyle();
                    st.fill = t;
                    st.angleDeg = 30;
                    run(shape + "_" + t.key, TatamiFixtures.scene(shape), st, 12);
                }
            }
        }
        if (only.isEmpty() || only.contains("underlay")) {
            for (String shape : new String[]{"disc", "donut", "U", "comb", "dumbbell"}) {
                underlay(shape);
            }
        }
        if (only.isEmpty() || only.contains("perf")) {
            perf();
        }
        if (only.isEmpty() || only.contains("logo")) {
            image("logo", 0x1F4E79, 120, 0);
            image("logo", 0x1F4E79, 120, 45);
        }
        if (only.isEmpty() || only.contains("drache")) {
            image("drache", 0xC03040, 120, 45);
            image("drache", 0xC03040, 120, 0);
        }
    }

    private static void run(String name, TatamiFixtures.Scene sc, LayerStyle st, double scale) {
        double[] b = sc.region.bounds;
        double[] start = {b[0], b[1]};
        double[] end = {b[2], b[3]};
        TatamiStats stats = new TatamiStats();
        long t0 = System.nanoTime();
        StitchPath p = new TatamiFill().generate(sc.region, st, sc.ctx, start, end, stats);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        TatamiFixtures.Metrics m = TatamiFixtures.measure(p, sc.grid, sc.mask, Kind.FILL, sc.machine.minStitchMm);
        row(name, st.angleDeg, m, stats, ms);
        TatamiFixtures.render(name, p, sc.grid, sc.mask, scale);
        TatamiFixtures.timeline(name + "_time", p, sc.grid, scale);
        double cy = 0.5 * (b[1] + b[3]);
        TatamiFixtures.realistic(name + "_real", p, 0x2B4C7E, scale, null, false);
        TatamiFixtures.realistic(name + "_zoom", p, 0x2B4C7E, 40, new double[]{b[0] - 0.5, cy - 6, b[0] + 16, cy + 6},
                true);
        TatamiFixtures.realistic(name + "_zoomend", p, 0x2B4C7E, 40, new double[]{p.lastX() - 8, p.lastY() - 6,
                p.lastX() + 8, p.lastY() + 6}, true);
        String crop = System.getProperty("tatami.crop");
        if (crop != null) {
            String[] c = crop.split(",");
            double[] r = {Double.parseDouble(c[0]), Double.parseDouble(c[1]), Double.parseDouble(c[2]),
                    Double.parseDouble(c[3])};
            TatamiFixtures.realistic(name + "_crop", p, 0x2B4C7E, 30, r, true);
            TatamiFixtures.realistic(name + "_cropreal", p, 0x2B4C7E, 30, r, false);
        }
        System.out.printf(Locale.ROOT, "   Bereich %.1f/%.1f – %.1f/%.1f mm%n", b[0], b[1], b[2], b[3]);
        if (Boolean.getBoolean("tatami.short")) {
            for (int i = 1; i < p.size(); i++) {
                double len = Math.hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1));
                if (len < sc.machine.minStitchMm) {
                    System.out.printf(Locale.ROOT, "   kurz %d: %.3f mm %s (%s -> %s) at %.2f/%.2f%n", i, len, Kind.key(p.kind(i)),
                            Kind.key(p.kind(i - 1)), i + 1 < p.size() ? Kind.key(p.kind(i + 1)) : "-", p.x(i), p.y(i));
                    for (int j = Math.max(0, i - 3); j < Math.min(p.size(), i + 4); j++) {
                        System.out.printf(Locale.ROOT, "      %d %s %.3f/%.3f%n", j, Kind.key(p.kind(j)), p.x(j), p.y(j));
                    }
                }
            }
        }
    }

    /** 100 × 100 mm Scheibe, 0,4 mm Abstand: Zeit je Aufruf (warm, Median aus 5). */
    private static void perf() {
        Grid g = new Grid(1100, 1100, TatamiFixtures.PPM);
        TatamiFixtures.Scene sc = new TatamiFixtures.Scene(TatamiFixtures.raster(TatamiFixtures.disc(55, 55, 50), g), g);
        for (FillType t : new FillType[]{FillType.TATAMI, FillType.NOISE, FillType.CROSS}) {
            LayerStyle st = new LayerStyle();
            st.fill = t;
            long[] times = new long[7];
            StitchPath p = null;
            long[] clean = sc.cost.saveSewn();
            for (int r = 0; r < times.length; r++) {
                sc.cost.restoreSewn(clean);
                long t0 = System.nanoTime();
                p = new TatamiFill().generate(sc.region, st, sc.ctx, new double[]{5, 55}, new double[]{105, 55});
                times[r] = (System.nanoTime() - t0) / 1_000_000;
            }
            java.util.Arrays.sort(times);
            System.out.printf(Locale.ROOT, "perf %s 100-mm-Scheibe: %d ms (min %d, max %d), %d Punkte%n", t.key, times[3],
                    times[0], times[6], p.size());
        }
    }

    private static void row(String name, double angle, TatamiFixtures.Metrics m, TatamiStats s, long ms) {
        System.out.printf(Locale.ROOT, "| %s | %.0f | %d | %.0f | %d | %.1f | %.1f | %.1f (%.1f %%) | %.2f |"
                        + " %.1f (%.1f %%) / %.2f | %.2f | %d (%d) | %.2f | %d |%n",
                name, angle, m.points, m.threadMm, s.travels, s.travelMm, s.hiddenMm, s.onTopMm,
                100 * s.onTopShare(), s.bareMm, s.bodyOnTopMm, s.travelMm > 0 ? 100 * s.bodyOnTopMm / s.travelMm : 0,
                s.bodyBareMm, m.maxCheb, m.shortStitches, m.shortTurns, 100 * m.coverage, ms);
    }

    private static void underlay(String shape) {
        TatamiFixtures.Scene sc = TatamiFixtures.scene(shape);
        LayerStyle st = new LayerStyle();
        st.fill = FillType.TATAMI;
        st.underlay = UnderlayType.BOTH;
        double[] b = sc.region.bounds;
        TatamiStats us = new TatamiStats();
        long t0 = System.nanoTime();
        StitchPath u = new UnderlayFill().generate(sc.region, st, sc.ctx, new double[]{b[0], b[1]}, null, us);
        TatamiStats ts = new TatamiStats();
        StitchPath top = new TatamiFill().generate(sc.region, st, sc.ctx, new double[]{u.lastX(), u.lastY()},
                new double[]{b[2], b[3]}, ts);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        TatamiFixtures.Metrics mu = TatamiFixtures.measure(u, sc.grid, sc.mask, Kind.UNDERLAY, sc.machine.minStitchMm);
        row(shape + "_underlay", st.angleDeg + st.underlayAngleOffsetDeg, mu, us, ms);
        StitchPath all = u.copy();
        all.append(top);
        TatamiFixtures.Metrics mt = TatamiFixtures.measure(all, sc.grid, sc.mask, Kind.FILL, sc.machine.minStitchMm);
        row(shape + "_underlay+top", st.angleDeg, mt, ts, ms);
        TatamiFixtures.render(shape + "_underlay", u, sc.grid, sc.mask, 12);
        TatamiFixtures.render(shape + "_underlay_top", all, sc.grid, sc.mask, 12);
    }

    /** Größte Insel der Ebene, deren Farbe {@code rgb} am nächsten liegt; alle Ebenen im Kostenraster. */
    private static void image(String file, int rgb, double widthMm, double angle) throws Exception {
        Settings s = new Settings();
        s.widthMm = widthMm;
        Analysis a = Analyzer.analyze(ImageLoader.load(TestFiles.sample(file + ".png")), s,
                Cancel.NEVER, Progress.NONE);
        LabelMap lm = a.labels;
        int layer = 0;
        double bd = Double.MAX_VALUE;
        for (int l = 0; l < lm.count(); l++) {
            double d = colorDist(lm.rgb(l), rgb);
            if (d < bd) {
                bd = d;
                layer = l;
            }
        }
        int[] colors = new int[lm.count()];
        for (int l = 0; l < colors.length; l++) {
            colors[l] = lm.rgb(l);
        }
        boolean[] mask = lm.mask(layer);
        Grid g = lm.grid;
        Labeling lab = Labeling.of(mask, g.w, g.h, true);
        TatamiFixtures.Scene sc = new TatamiFixtures.Scene(mask, g, lm.labels, lm.count(), layer, colors,
                TatamiFixtures.largest(lab));
        System.out.printf(Locale.ROOT, "%s: Ebene %d (#%06X) von %d, Insel %.0f mm² (%d Inseln), Raster %s%n",
                file, layer, lm.rgb(layer), lm.count(), sc.region.areaMm2, lab.count, g);
        LayerStyle st = new LayerStyle();
        st.fill = FillType.TATAMI;
        st.angleDeg = angle;
        run(file + "_" + (int) angle, sc, st, 8);
        allIslands(file + "_" + (int) angle + "_alle", mask, g, lm, layer, colors, lab, st);
    }

    /** Alle Inseln der Ebene nacheinander auf einem gemeinsamen Kostenraster; Summen. */
    private static void allIslands(String name, boolean[] mask, Grid g, LabelMap lm, int layer, int[] colors,
                                   Labeling lab, LayerStyle st) {
        TatamiStats sum = new TatamiStats();
        TatamiFixtures.Metrics total = new TatamiFixtures.Metrics();
        TatamiFixtures.Scene first = null;
        long ms = 0;
        int islands = 0;
        double covered = 0;
        double area = 0;
        for (int c = 0; c < lab.count; c++) {
            if (lab.area[c] < 5) {
                continue;
            }
            TatamiFixtures.Scene sc = first == null
                    ? new TatamiFixtures.Scene(mask, g, lm.labels, lm.count(), layer, colors, c)
                    : first.withRegion(mask, lab, c);
            if (first == null) {
                first = sc;
            }
            double[] b = sc.region.bounds;
            long t0 = System.nanoTime();
            StitchPath p = new TatamiFill().generate(sc.region, st, sc.ctx, new double[]{b[0], b[1]},
                    new double[]{b[2], b[3]}, sum);
            ms += (System.nanoTime() - t0) / 1_000_000;
            TatamiFixtures.Metrics m = TatamiFixtures.measure(p, sc.grid, sc.mask, Kind.FILL, sc.machine.minStitchMm);
            total.points += m.points;
            total.threadMm += m.threadMm;
            total.maxCheb = Math.max(total.maxCheb, m.maxCheb);
            total.shortStitches += m.shortStitches;
            total.shortTurns += m.shortTurns;
            covered += m.coverage * lab.area[c];
            area += lab.area[c];
            islands++;
        }
        total.coverage = covered / area;
        row(name + " (" + islands + " Inseln)", st.angleDeg, total, sum, ms);
    }

    private static double colorDist(int a, int b) {
        int dr = ((a >> 16) & 255) - ((b >> 16) & 255);
        int dg = ((a >> 8) & 255) - ((b >> 8) & 255);
        int db = (a & 255) - (b & 255);
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }
}
