package stick.fill;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Handlauf (kein Test): ein Generator auf den Inseln einer Farbe eines echten Bildes, je
 * Insel Breiten, Stiche, Deckung, Überstand und Verbindungen; auf Wunsch ein Bild je Insel.
 * Aufruf: {@code MAIN=stick.fill.FillProbe ARGS="ausgabe bild.png breiteMm stichart ebene [n] [bild]"}.
 */
public final class FillProbe {

    private FillProbe() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Path file = Path.of(args[1]);
        Settings s = new Settings();
        s.widthMm = Double.parseDouble(args[2]);
        FillType type = FillType.fromKey(args[3]);
        int layer = Integer.parseInt(args[4]);
        int count = args.length > 5 ? Integer.parseInt(args[5]) : 5;
        boolean draw = args.length > 6;
        Files.createDirectories(out);
        Analysis an = Analyzer.analyze(ImageLoader.load(file), s, Cancel.NEVER, Progress.NONE);
        LabelMap lm = an.labels;
        Grid g = lm.grid;
        int[] rgb = new int[lm.count()];
        for (int l = 0; l < rgb.length; l++) {
            rgb[l] = lm.rgb(l);
        }
        boolean[] mask = lm.mask(layer);
        Labeling lab = Labeling.of(mask, g.w, g.h, true);
        List<Integer> comps = new ArrayList<>();
        for (int c = 0; c < lab.count; c++) {
            comps.add(c);
        }
        comps.sort((a, b) -> Integer.compare(lab.area[b], lab.area[a]));
        LayerStyle st = new LayerStyle();
        st.fill = type;
        FillGenerator gen = Fills.generatorFor(type);
        String base = file.getFileName().toString().replace(".png", "");
        for (int k = 0; k < Math.min(count, comps.size()); k++) {
            SatinKit.Scene sc = new SatinKit.Scene(mask, g, lm.labels.clone(), lm.count(), layer, rgb, comps.get(k));
            Region r = sc.region;
            // -Drepeat=n: n Läufe auf frischem Kostenraster, gemeldet wird der schnellste (Zeitmessung).
            int repeat = Integer.getInteger("repeat", 1);
            StitchPath p = null;
            double ms = Double.MAX_VALUE;
            for (int rep = 0; rep < repeat; rep++) {
                SatinKit.Scene fresh = rep == 0 ? sc : new SatinKit.Scene(mask, g, lm.labels.clone(), lm.count(), layer,
                        rgb, comps.get(k));
                long t0 = System.nanoTime();
                p = gen.generate(fresh.region, st, fresh.ctx, null, null);
                ms = Math.min(ms, (System.nanoTime() - t0) / 1e6);
            }
            double[] m = metrics(p, r, st.pullCompMm);
            System.out.printf(Locale.ROOT, "%s e%d i%d: %.1f mm², Median %.2f, p90 %.2f, max %.2f, sdfmax %.2f mm | "
                            + "%d Punkte, Faden %.0f mm, Verbindung %.1f mm, Deckung %.2f %%, Überstand max %.2f mm "
                            + "(%.1f mm Faden > 0,3), %.0f ms%n", base, layer, k, r.areaMm2, r.medianWidthMm,
                    r.p90WidthMm, r.maxWidthMm, r.sdf.max(), p.size(), p.length(), m[0], 100 * m[1], m[2], m[3], ms);
            if (draw) {
                draw(p, r, out.resolve(String.format(Locale.ROOT, "%s-%s-e%d-i%d.png", base, type.key, layer, k)));
            }
        }
    }

    /** {Verbindung mm, Deckung (Pixelmitten ≤ 0,3 mm von Motivfaden), Überstand max, Faden > 0,3 mm draußen}. */
    static double[] metrics(StitchPath p, Region r, double pull) {
        return metrics(p, r, pull, new boolean[r.grid.size()]);
    }

    /** Wie {@link #metrics(StitchPath, Region, double)}; {@code hit} erhält die gedeckten Pixel. */
    static double[] metrics(StitchPath p, Region r, double pull, boolean[] hit) {
        Grid g = r.grid;
        double conn = 0;
        double spillMax = 0;
        double spill = 0;
        for (int i = 0; i < p.size(); i++) {
            boolean motif = !Kind.isConnector(p.kind(i)) && p.kind(i) != Kind.TIE;
            if (motif) {
                spillMax = Math.max(spillMax, -r.sdf.sample(p.x(i), p.y(i)) - pull);
            }
            if (i == 0) {
                continue;
            }
            double ax = p.x(i - 1);
            double ay = p.y(i - 1);
            double bx = p.x(i);
            double by = p.y(i);
            double len = Math.hypot(bx - ax, by - ay);
            if (!motif) {
                conn += len;
                continue;
            }
            int n = Math.max(1, (int) Math.ceil(len / 0.05));
            for (int k = 0; k < n; k++) {
                double t = (k + 0.5) / n;
                if (-r.sdf.sample(ax + t * (bx - ax), ay + t * (by - ay)) - pull > 0.3) {
                    spill += len / n;
                }
            }
            double rad = 0.3;
            int i0 = Math.max(0, g.col(Math.min(ax, bx) - rad));
            int i1 = Math.min(g.w - 1, g.col(Math.max(ax, bx) + rad));
            int j0 = Math.max(0, g.row(Math.min(ay, by) - rad));
            int j1 = Math.min(g.h - 1, g.row(Math.max(ay, by) + rad));
            double dx = bx - ax;
            double dy = by - ay;
            double l2 = Math.max(1e-12, dx * dx + dy * dy);
            for (int j = j0; j <= j1; j++) {
                for (int ii = i0; ii <= i1; ii++) {
                    double px = g.cx(ii) - ax;
                    double py = g.cy(j) - ay;
                    double t = Math.max(0, Math.min(1, (px * dx + py * dy) / l2));
                    double ex = px - t * dx;
                    double ey = py - t * dy;
                    if (ex * ex + ey * ey <= rad * rad) {
                        hit[j * g.w + ii] = true;
                    }
                }
            }
        }
        int all = 0;
        int cov = 0;
        for (int q = 0; q < hit.length; q++) {
            if (r.mask[q]) {
                all++;
                cov += hit[q] ? 1 : 0;
            }
        }
        return new double[]{conn, all == 0 ? 1 : cov / (double) all, Math.max(0, spillMax), spill};
    }

    /** Maske grau, Motivfaden dunkel, Verbindungen rot, Einstiche als Punkte; 30 px/mm. */
    static void draw(StitchPath p, Region r, Path file) throws Exception {
        Grid g = r.grid;
        double ppm = Math.min(30, 3000.0 / Math.max(g.w, g.h) * g.ppm);
        int w = (int) Math.ceil(g.w / g.ppm * ppm);
        int h = (int) Math.ceil(g.h / g.ppm * ppm);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gr = img.createGraphics();
        gr.setColor(Color.WHITE);
        gr.fillRect(0, 0, w, h);
        gr.setColor(new Color(0xD8D8E8));
        double s = ppm / g.ppm;
        boolean[] hit = new boolean[g.size()];
        metrics(p, r, 0, hit);
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (r.mask[j * g.w + i]) {
                    // Ungedeckte Pixel orange.
                    gr.setColor(hit[j * g.w + i] ? new Color(0xD8D8E8) : new Color(0xFF9020));
                    gr.fillRect((int) (i * s), (int) (j * s), (int) Math.ceil(s), (int) Math.ceil(s));
                }
            }
        }
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.scale(ppm, ppm);
        gr.translate(-g.x0, -g.y0);
        Line2D.Double line = new Line2D.Double();
        BasicStroke thread = new BasicStroke(0.12f);
        for (int i = 1; i < p.size(); i++) {
            boolean conn = Kind.isConnector(p.kind(i));
            gr.setColor(conn ? new Color(220, 30, 30) : new Color(20, 40, 90, 170));
            gr.setStroke(thread);
            line.setLine(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
            gr.draw(line);
        }
        gr.setColor(new Color(0, 150, 0));
        for (int i = 0; i < p.size(); i++) {
            gr.fill(new java.awt.geom.Ellipse2D.Double(p.x(i) - 0.05, p.y(i) - 0.05, 0.1, 0.1));
        }
        gr.dispose();
        ImageIO.write(img, "png", file.toFile());
    }
}
