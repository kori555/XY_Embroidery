package stick.plan;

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
import stick.fill.FillGenerator;
import stick.fill.Fills;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.io.PngRenderer;
import stick.io.RenderOptions;
import stick.settings.FillType;
import stick.settings.OutlineType;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Handlauf (kein Test): Wer legt den sichtbaren Verbindungsfaden — die Füllungen oder die
 * Planung? Plant wie {@link DesignPlanner}, markiert aber die Wege, die die Generatoren
 * selbst legen, als PAUSE_TRAVEL; {@link Visibility} zählt sie dann getrennt („pause“),
 * TRAVEL bleibt für die Wege der Planung. Schreibt ein Sichtbarkeitsbild (Generatorwege
 * blau) und die längsten sichtbaren Generatorwege mit Lage.
 * Aufruf: {@code MAIN=stick.plan.CoverageProbe ARGS="ausgabe bild.png breiteMm [stichart] [rand]"}.
 */
public final class CoverageProbe {

    private CoverageProbe() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Path img = Path.of(args[1]);
        Settings s = new Settings();
        s.widthMm = Double.parseDouble(args[2]);
        s.keepAspect = true;
        if (args.length > 3 && !args[3].equals("-")) {
            s.style.fill = FillType.fromKey(args[3]);
        }
        if (args.length > 4) {
            s.style.outline = OutlineType.fromKey(args[4]);
        }
        Files.createDirectories(out);
        Analysis a = Analyzer.analyze(ImageLoader.load(img), s, Cancel.NEVER, Progress.NONE);
        PlanFills marked = new PlanFills() {
            @Override
            public FillGenerator fill(FillType type) {
                return wrap(Fills.generatorFor(type));
            }

            @Override
            public FillGenerator outline(OutlineType type) {
                FillGenerator g = Fills.outlineFor(type);
                return g == null ? null : wrap(g);
            }

            @Override
            public FillGenerator underlay() {
                return wrap(Fills.underlay());
            }
        };
        long t0 = System.nanoTime();
        Plan plan = DesignPlanner.plan(a.labels, s, Cancel.NEVER, Progress.NONE, marked);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Visibility.Result vis = Visibility.classify(plan);
        String name = img.getFileName().toString().replace(".png", "") + "_" + (args.length > 3 ? args[3] : "auto")
                + "_" + Math.round(s.widthMm);
        System.out.printf(Locale.ROOT, "%s: %d ms; Planung TRAVEL verdeckt/obenauf/Stoff %.1f/%.1f/%.1f, "
                        + "BRIDGE %.1f/%.1f/%.1f; Generatorwege %.1f/%.1f/%.1f mm%n", name, ms,
                vis.mm(Kind.TRAVEL, 0), vis.mm(Kind.TRAVEL, 1), vis.mm(Kind.TRAVEL, 2),
                vis.mm(Kind.BRIDGE, 0), vis.mm(Kind.BRIDGE, 1), vis.mm(Kind.BRIDGE, 2),
                vis.mm(Kind.PAUSE_TRAVEL, 0), vis.mm(Kind.PAUSE_TRAVEL, 1), vis.mm(Kind.PAUSE_TRAVEL, 2));
        // Sichtbare Generatorwege je Eintrag aufsummieren.
        StitchList st = plan.stitches;
        double[] visible = new double[st.size()];
        int[] cls = new int[st.size()];
        Visibility.classify(st, (entry, ax, ay, bx, by, c) -> {
            boolean all = Boolean.getBoolean("all");
            if (c != Visibility.HIDDEN && (all || st.kind(entry) == Kind.PAUSE_TRAVEL) && st.cmd(entry) == StitchList.STITCH) {
                visible[entry] += Math.hypot(bx - ax, by - ay);
                cls[entry] = Math.max(cls[entry], c);
            }
        });
        List<double[]> runs = new ArrayList<>();
        for (int i = 0; i < st.size(); ) {
            if (visible[i] <= 0) {
                i++;
                continue;
            }
            int j = i;
            double sum = 0;
            int c = 0;
            while (j < st.size() && visible[j] > 0) {
                sum += visible[j];
                c = Math.max(c, cls[j]);
                j++;
            }
            runs.add(new double[]{sum, i, j, c});
            i = j;
        }
        runs.sort((p, q) -> Double.compare(q[0], p[0]));
        for (int k = 0; k < Math.min(15, runs.size()); k++) {
            double[] r = runs.get(k);
            int i = (int) r[1];
            int j = (int) r[2] - 1;
            System.out.printf(Locale.ROOT, "  %.1f mm %s, Ebene %d, Einträge %d–%d, (%.1f, %.1f) → (%.1f, %.1f), "
                            + "Art %s, davor %s%n", r[0], r[3] == Visibility.BARE ? "auf Stoff" : "obenauf", st.layer(i), i, j,
                    st.x(i - 1), st.y(i - 1), st.x(j), st.y(j), Kind.key(st.kind(i)), Kind.key(st.kind(Math.max(0, i - 2))));
        }
        String dump = System.getProperty("dump");
        if (dump != null) {
            int from = Integer.parseInt(dump.split("-")[0]);
            int to = Integer.parseInt(dump.split("-")[1]);
            for (int i = Math.max(0, from); i <= Math.min(st.size() - 1, to); i++) {
                System.out.printf(Locale.ROOT, "    %d %s %.2f %.2f Ebene %d%n", i, Kind.key(st.kind(i)), st.x(i), st.y(i),
                        st.layer(i));
            }
        }
        render(plan, out.resolve(name + "-wege.png"));
        String zoom = System.getProperty("zoom");
        if (zoom != null) {
            String[] z = zoom.split(",");
            zoom(plan, a, Double.parseDouble(z[0]), Double.parseDouble(z[1]), out.resolve(name + "-zoom.png"));
        }
    }

    /** 6 × 6 mm um (cx, cy) bei 40 px/mm: Farbflächen hell, Stiche mit Einstichen, (cx, cy) als Kreuz. */
    private static void zoom(Plan plan, Analysis a, double cx, double cy, Path file) throws Exception {
        double ppm = 40;
        double half = 3;
        int size = (int) (2 * half * ppm);
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        stick.image.LabelMap lm = a.labels;
        stick.raster.Grid g = lm.grid;
        for (int py = 0; py < size; py++) {
            for (int px = 0; px < size; px++) {
                double x = cx - half + (px + 0.5) / ppm;
                double y = cy - half + (py + 0.5) / ppm;
                int i = g.col(x);
                int j = g.row(y);
                int rgb = 0xFFFFFF;
                if (g.inside(i, j) && lm.labels[j * g.w + i] >= 0) {
                    int c = lm.rgb(lm.labels[j * g.w + i]);
                    rgb = (((c >> 16 & 255) + 255) / 2 << 16) | (((c >> 8 & 255) + 255) / 2 << 8) | ((c & 255) + 255) / 2;
                }
                img.setRGB(px, py, rgb);
            }
        }
        Graphics2D gr = img.createGraphics();
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.scale(ppm, ppm);
        gr.translate(half - cx, half - cy);
        gr.setStroke(new BasicStroke(0.03f));
        StitchList st = plan.stitches;
        Line2D.Double line = new Line2D.Double();
        for (int i = 1; i < st.size(); i++) {
            if (!st.isNeedle(i) || !st.isNeedle(i - 1)) {
                continue;
            }
            int c = plan.threads.isEmpty() ? 0 : a.labels.rgb(st.layer(i));
            gr.setColor(Kind.isConnector(st.kind(i)) ? Color.RED : new Color(c).darker());
            line.setLine(st.x(i - 1), st.y(i - 1), st.x(i), st.y(i));
            gr.draw(line);
            gr.fill(new java.awt.geom.Ellipse2D.Double(st.x(i) - 0.04, st.y(i) - 0.04, 0.08, 0.08));
        }
        gr.setColor(Color.MAGENTA);
        gr.draw(new Line2D.Double(cx - 0.2, cy - 0.2, cx + 0.2, cy + 0.2));
        gr.draw(new Line2D.Double(cx - 0.2, cy + 0.2, cx + 0.2, cy - 0.2));
        gr.dispose();
        ImageIO.write(img, "png", file.toFile());
    }

    private static FillGenerator wrap(FillGenerator g) {
        return (region, style, ctx, start, end) -> {
            StitchPath p = g.generate(region, style, ctx, start, end);
            for (int i = 0; p != null && i < p.size(); i++) {
                if (p.kind(i) == Kind.TRAVEL) {
                    p.setKind(i, Kind.PAUSE_TRAVEL);
                }
            }
            return p;
        };
    }

    /** Stickbild aufgehellt; sichtbare Generatorwege blau, sichtbare Planungswege rot, verdeckte grün. */
    private static void render(Plan plan, Path file) throws Exception {
        double[] b = plan.stitches.bounds();
        RenderOptions opts = RenderOptions.defaults();
        double ppm = Math.min(10, 4000 / (Math.max(b[2] - b[0], b[3] - b[1]) + 2 * opts.marginMm));
        BufferedImage img = PngRenderer.render(plan, ppm, opts);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(255, 255, 255, 150));
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(ppm, ppm);
        g.translate(opts.marginMm - b[0], opts.marginMm - b[1]);
        float px = (float) (1 / ppm);
        BasicStroke thin = new BasicStroke(Math.max(0.15f, 1.2f * px));
        BasicStroke thick = new BasicStroke(Math.max(0.35f, 2.5f * px), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        Line2D.Double line = new Line2D.Double();
        StitchList st = plan.stitches;
        Visibility.classify(st, (entry, ax, ay, bx, by, c) -> {
            boolean gen = st.kind(entry) == Kind.PAUSE_TRAVEL;
            line.setLine(ax, ay, bx, by);
            g.setStroke(c == Visibility.HIDDEN ? thin : thick);
            g.setColor(c == Visibility.HIDDEN ? new Color(0x1A, 0x9E, 0x3F, 150)
                    : gen ? new Color(0x2050D0) : new Color(0xE01020));
            g.draw(line);
        });
        g.dispose();
        ImageIO.write(img, "png", file.toFile());
    }
}
