package stick.fill;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.stitch.StitchPath;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Handlauf für Satin auf echten Bildern (kein Test): Bildanalyse, dann Satin bzw.
 * Satinrand auf den größten Flächen einer Farbebene, messen und zeichnen.
 * Aufruf: {@code MAIN=stick.fill.SatinImageProbe ARGS="bild.png breiteMm fill|border ebene|alle [n] [breiteRand]"}.
 */
public final class SatinImageProbe {

    private SatinImageProbe() {
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        Settings s = new Settings();
        s.widthMm = Double.parseDouble(args[1]);
        boolean border = args[2].equals("border");
        String which = args[3];
        int regions = args.length > 4 ? Integer.parseInt(args[4]) : 3;
        Analysis an = Analyzer.analyze(ImageLoader.load(file), s, Cancel.NEVER, Progress.NONE);
        LabelMap lm = an.labels;
        Grid g = lm.grid;
        String base = file.getFileName().toString().replace(".png", "");
        System.out.printf(Locale.ROOT, "%s: %d×%d px, %d Ebenen%n", base, g.w, g.h, lm.count());
        for (int l = 0; l < lm.count(); l++) {
            System.out.printf(Locale.ROOT, "  Ebene %d: #%06X, %.0f mm², %d Inseln%n", l, lm.rgb(l), lm.areaMm2(l),
                    lm.islands(l));
        }
        int[] owner = lm.labels.clone();
        int[] rgb = new int[lm.count()];
        for (int l = 0; l < rgb.length; l++) {
            rgb[l] = lm.rgb(l);
        }
        for (int l = 0; l < lm.count(); l++) {
            if (!which.equals("alle") && Integer.parseInt(which) != l) {
                continue;
            }
            boolean[] mask = lm.mask(l);
            Labeling lab = Labeling.of(mask, g.w, g.h, true);
            List<Integer> comps = new ArrayList<>();
            for (int c = 0; c < lab.count; c++) {
                comps.add(c);
            }
            comps.sort((a, b) -> Integer.compare(lab.area[b], lab.area[a]));
            for (int k = 0; k < Math.min(regions, comps.size()); k++) {
                int c = comps.get(k);
                SatinKit.Scene sc = new SatinKit.Scene(mask, g, owner, lm.count(), l, rgb, c);
                LayerStyle st = new LayerStyle();
                if (args.length > 5) {
                    st.outlineWidthMm = Double.parseDouble(args[5]);
                }
                long t0 = System.nanoTime();
                StitchPath p = border ? new SatinBorder().generate(sc.region, st, sc.ctx, null, null)
                        : new SatinFill().generate(sc.region, st, sc.ctx, null, null);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                boolean[] cover = border ? band(sc, Math.max(0.5, st.outlineWidthMm)) : null;
                SatinKit.Metrics m = SatinKit.measure(p, sc, cover);
                m.millis = ms;
                String name = String.format(Locale.ROOT, "%s-%s-e%d-i%d", base, border ? "rand" : "fill", l, k);
                System.out.printf(Locale.ROOT, "%s (%.0f mm², Median %.2f mm): %s%n", name, sc.region.areaMm2,
                        sc.region.medianWidthMm, m);
                double[] b = sc.region.bounds;
                double[] crop = {b[0] - 1, b[1] - 1, b[2] + 1, b[3] + 1};
                double ppm = Math.min(20, 2400 / Math.max(crop[2] - crop[0], crop[3] - crop[1]));
                SatinKit.renderDebug(p, sc, name, ppm, crop);
                SatinKit.renderThread(p, rgb[l], name + "-faden", ppm, null, false);
                if (System.getProperty("zoom") != null) {
                    String[] z = System.getProperty("zoom").split(";");
                    for (int zi = 0; zi < z.length; zi++) {
                        String[] f = z[zi].split(",");
                        double zx = Double.parseDouble(f[0]);
                        double zy = Double.parseDouble(f[1]);
                        double zr = Double.parseDouble(f[2]);
                        double[] box = {zx - zr, zy - zr, zx + zr, zy + zr};
                        SatinKit.renderDebug(p, sc, name + "-z" + zi, 800 / (2 * zr), box, net(sc));
                        SatinKit.renderThread(p, rgb[l], name + "-z" + zi + "-faden", 600 / (2 * zr), box, true);
                    }
                }
                if (System.getProperty("tiles") != null) {
                    int t = Integer.parseInt(System.getProperty("tiles"));
                    double tw = (crop[2] - crop[0]) / t;
                    double th = (crop[3] - crop[1]) / t;
                    for (int ty = 0; ty < t; ty++) {
                        for (int tx = 0; tx < t; tx++) {
                            double[] box = {crop[0] + tx * tw, crop[1] + ty * th, crop[0] + (tx + 1) * tw,
                                    crop[1] + (ty + 1) * th};
                            String tn = name + "-t" + ty + tx;
                            SatinKit.renderDebug(p, sc, tn, 40, box);
                            SatinKit.renderThread(p, rgb[l], tn + "-faden", 30, box, true);
                        }
                    }
                }
            }
        }
    }

    /** Das Skelettnetz, wie SatinFill es aufbaut (ohne Start/Ende-Teilung), als Linien. */
    static List<stick.geom.Polyline> net(SatinKit.Scene sc) {
        SatinNet n = SatinNet.of(sc.region, Math.max(0.5, 0.9 * sc.region.medianWidthMm));
        List<stick.geom.Polyline> out = new ArrayList<>();
        for (SatinNet.Edge e : n.edges) {
            out.add(e.line);
        }
        return out;
    }

    /** Pixel des Randbands (0 ≤ sdf ≤ Breite) der Fläche, auf dem vollen Raster. */
    static boolean[] band(SatinKit.Scene sc, double w) {
        Grid g = sc.grid;
        boolean[] out = new boolean[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                int p = j * g.w + i;
                if (sc.mask[p]) {
                    double d = sc.region.sdfAt(g.cx(i), g.cy(j));
                    out[p] = d <= w;
                }
            }
        }
        return out;
    }
}
