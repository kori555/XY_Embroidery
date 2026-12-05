package stick.fill;

import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.stitch.StitchPath;
import stick.util.Cancel;
import stick.util.Progress;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Messlauf Mittellinie (bzw. Kontur) auf einem echten Bild: alle Flächen der ersten
 * Farbebene, in gieriger Reihenfolge, jede ab dem Ende der vorigen (Brücken nicht
 * gezeichnet). Aufruf: {@code bild.png breiteMm [kontur] [ebene=N] [x0,y0,x1,y1:name …]} —
 * die Fenster (mm) werden zusätzlich vergrößert gezeichnet.
 */
public final class CenterlineProbe {

    private CenterlineProbe() {
    }

    public static void main(String[] args) throws Exception {
        Path img = Path.of(args[0]);
        double widthMm = Double.parseDouble(args[1]);
        List<String> rest = new ArrayList<>(List.of(args).subList(2, args.length));
        boolean outline = rest.remove("kontur");
        int layer = 0;
        for (String r : List.copyOf(rest)) {
            if (r.startsWith("ebene=")) {
                layer = Integer.parseInt(r.substring(6));
                rest.remove(r);
            }
        }
        Settings s = new Settings();
        s.widthMm = widthMm;
        long t0 = System.nanoTime();
        Analysis a = Analyzer.analyze(ImageLoader.load(img), s, Cancel.NEVER, Progress.NONE);
        long t1 = System.nanoTime();
        CenterlineKit kit = new CenterlineKit(a.grid, a.labels.mask(layer));
        String name = img.getFileName().toString().replace(".png", "") + (outline ? "-kontur" : "")
                + (layer > 0 ? "-e" + layer : "");
        System.out.printf(Locale.ROOT, "%s: %.1f × %.1f mm, %d×%d px, Modus %s, %d Ebene(n), Analyse %.0f ms%n",
                name, a.widthMm, a.heightMm, a.grid.w, a.grid.h, a.modeUsed, a.labels.count(), (t1 - t0) / 1e6);
        List<Region> regions = new ArrayList<>();
        for (int c = 0; c < kit.lab.count; c++) {
            regions.add(kit.region(c));
        }
        long t2 = System.nanoTime();
        LayerStyle style = new LayerStyle();
        FillGenerator gen = outline ? new OutlineRun() : new CenterlineFill();
        List<StitchPath> paths = new ArrayList<>();
        double skeletonMm = 0;
        double[] cur = null;
        long genNs = 0;
        long maxNs = 0;
        int small = 0;
        while (!regions.isEmpty()) {
            int best = 0;
            double bd = Double.MAX_VALUE;
            for (int i = 0; i < regions.size(); i++) {
                double[] b = regions.get(i).bounds;
                double d = cur == null ? b[0] + b[1] : Math.hypot(Math.max(0, Math.max(b[0] - cur[0], cur[0] - b[2])),
                        Math.max(0, Math.max(b[1] - cur[1], cur[1] - b[3])));
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            Region r = regions.remove(best);
            skeletonMm += SkelNet.of(r, Math.max(CenterlineFill.PRUNE_MIN_MM,
                    CenterlineFill.PRUNE_WIDTHS * r.medianWidthMm), 0.3).totalLength();
            long g0 = System.nanoTime();
            StitchPath p = gen.generate(r, style, kit.ctx, cur, null);
            genNs += System.nanoTime() - g0;
            maxNs = Math.max(maxNs, System.nanoTime() - g0);
            small += r.areaMm2 < 1 ? 1 : 0;
            paths.add(p);
            cur = new double[]{p.lastX(), p.lastY()};
        }
        long t3 = System.nanoTime();
        CenterlineKit.Metrics m = kit.measure(paths);
        double cover = kit.skeletonCoverage(paths, 0.3, -1);
        System.out.printf(Locale.ROOT, "Flächen %d (davon < 1 mm²: %d), Regionen+Stiche %.0f ms (davon Generator %.0f ms,"
                + " längster %.0f ms)%n", kit.lab.count, small, (t3 - t2) / 1e6, genNs / 1e6, maxNs / 1e6);
        System.out.printf(Locale.ROOT, "Skelettnetz %.1f mm, genäht %.1f mm → Mehrlänge %.1f %% (einfach genäht %.1f mm)%n",
                skeletonMm, m.runMm, 100 * (m.runMm / skeletonMm - 1), m.distinctRunMm);
        System.out.println(m);
        System.out.printf(Locale.ROOT, "Skelettpixel ≤ 0,3 mm vom Faden: %.2f %% (offen bei 0,3/0,4/0,5/0,7 mm: %d/%d/%d/%d)%n",
                100 * cover, kit.uncoveredSkeleton(paths, 0.3).size(), kit.uncoveredSkeleton(paths, 0.4).size(),
                kit.uncoveredSkeleton(paths, 0.5).size(), kit.uncoveredSkeleton(paths, 0.7).size());
        List<int[]> open = kit.uncoveredSkeleton(paths, 0.3);
        for (int[] q : open.subList(0, Math.min(20, open.size()))) {
            System.out.printf(Locale.ROOT, "  offen: (%.1f, %.1f) mm%n", kit.grid.cx(q[0]), kit.grid.cy(q[1]));
        }
        for (StitchPath p : paths) {
            for (int i = 1; i < p.size(); i++) {
                double d = Math.hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1));
                if (d < kit.machine.minStitchMm) {
                    System.out.printf(Locale.ROOT, "  kurz: %.4f mm bei (%.2f, %.2f), Punkt %d/%d%n",
                            d, p.x(i), p.y(i), i, p.size());
                }
            }
        }
        CenterlineKit.render(CenterlineKit.OUT.resolve(name + ".png"), kit.grid, kit.mask, paths, 8, null);
        for (String arg : rest) {
            String[] parts = arg.split(":");
            String[] v = parts[0].split(",");
            double[] win = {Double.parseDouble(v[0]), Double.parseDouble(v[1]), Double.parseDouble(v[2]),
                    Double.parseDouble(v[3])};
            double scale = Math.min(40, 2400 / Math.max(win[2] - win[0], win[3] - win[1]));
            CenterlineKit.render(CenterlineKit.OUT.resolve(name + "-" + parts[1] + ".png"), kit.grid, kit.mask,
                    paths, scale, win);
        }
    }
}
