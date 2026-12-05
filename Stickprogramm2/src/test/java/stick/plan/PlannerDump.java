package stick.plan;

import static stick.plan.PlannerFixtures.disc;
import static stick.plan.PlannerFixtures.labels;
import static stick.plan.PlannerFixtures.rect;
import static stick.plan.PlannerFixtures.ring;
import static stick.plan.PlannerFixtures.union;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.io.DstCheck;
import stick.io.DstOptions;
import stick.io.DstWriter;
import stick.io.PngRenderer;
import stick.io.RenderOptions;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Kein Test: schreibt für Sichtprüfung und das pyembroidery-Skript DST + PNG
 * (Verbindungen hervorgehoben) der Testfälle und optional echter Bilder.
 *
 * <pre>PlannerDump &lt;ausgabeordner&gt; [bild.png breiteMm ...]</pre>
 * <p>Mit gesetzter Umgebungsvariable {@code B5_REAL} die echten Generatoren, soweit fertig.</p>
 */
public final class PlannerDump {

    private PlannerDump() {
    }

    public static void main(String[] args) throws IOException {
        Path out = Paths.get(args[0]);
        Files.createDirectories(out);
        int red = 0xC02020;
        int blue = 0x2040C0;
        int gold = 0xE0B000;
        dump(out, "ring", labels(60, 60, new int[]{red, blue}, ring(30, 30, 10, 18), disc(30, 30, 10)),
                new Settings());
        dump(out, "three", labels(50, 30, new int[]{red}, union(disc(10, 15, 5), disc(25, 15, 5), disc(40, 15, 5))),
                new Settings());
        dump(out, "far", labels(80, 20, new int[]{red}, union(disc(10, 10, 5), disc(60, 10, 5))), new Settings());
        dump(out, "later", labels(44, 30, new int[]{red, blue}, union(disc(10, 15, 5), disc(34, 15, 5)),
                rect(15.5, 12, 28.5, 18)), new Settings());
        dump(out, "star", labels(60, 50, new int[]{red},
                union(disc(30, 30, 5), disc(16, 30, 3), disc(44, 30, 3), disc(30, 16, 3))), new Settings());
        dump(out, "islands", PlannerBench.islands(3, 50, 120, 80), new Settings());
        dump(out, "mixed", labels(80, 60, new int[]{red, blue, gold},
                union(disc(12, 12, 6), disc(30, 14, 4), disc(60, 12, 7), disc(70, 45, 5), disc(15, 48, 6)),
                union(rect(18, 10, 24, 50), rect(40, 30, 64, 36)),
                union(ring(40, 48, 4, 7), disc(40, 20, 3))), new Settings());
        for (int i = 1; i + 1 < args.length; i += 2) {
            Path img = Paths.get(args[i]);
            Settings s = new Settings();
            s.widthMm = Double.parseDouble(args[i + 1]);
            Analysis a = Analyzer.analyze(ImageLoader.load(img), s, Cancel.NEVER, Progress.NONE);
            String name = img.getFileName().toString().replaceFirst("\\.[^.]+$", "");
            dump(out, name, a.labels, s);
        }
    }

    /**
     * Eigenes Prüfbild: Farbflächen blass, Füllung in Garnfarbe, TRAVEL magenta,
     * BRIDGE dick grün, Sprünge gestrichelt grau, Schnitt rotes Kreuz, Farbwechsel blauer Kreis.
     */
    static BufferedImage kinds(Plan p, LabelMap lm, double ppm) {
        int w = (int) Math.ceil(lm.grid.widthMm() * ppm);
        int h = (int) Math.ceil(lm.grid.heightMm() * ppm);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        BufferedImage prev = lm.preview();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.18f));
        g.drawImage(prev, 0, 0, w, h, null);
        g.setComposite(AlphaComposite.SrcOver);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(ppm, ppm);
        StitchList l = p.stitches;
        int block = 0;
        Stroke thin = new BasicStroke(0.15f);
        Stroke bridge = new BasicStroke(0.5f);
        Stroke dash = new BasicStroke(0.25f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{1f, 1f}, 0);
        for (int i = 1; i < l.size(); i++) {
            byte c = l.cmd(i);
            if (c == StitchList.COLOR_CHANGE) {
                block++;
                g.setColor(Color.BLUE);
                g.setStroke(new BasicStroke(0.4f));
                g.draw(new java.awt.geom.Ellipse2D.Double(l.x(i) - 1.5, l.y(i) - 1.5, 3, 3));
                continue;
            }
            if (c == StitchList.TRIM) {
                g.setColor(Color.RED);
                g.setStroke(new BasicStroke(0.4f));
                g.draw(new Line2D.Double(l.x(i) - 1.5, l.y(i) - 1.5, l.x(i) + 1.5, l.y(i) + 1.5));
                g.draw(new Line2D.Double(l.x(i) - 1.5, l.y(i) + 1.5, l.x(i) + 1.5, l.y(i) - 1.5));
                continue;
            }
            if (!l.isNeedle(i) || !l.isNeedle(i - 1) && l.cmd(i - 1) != StitchList.COLOR_CHANGE
                    && l.cmd(i - 1) != StitchList.TRIM) {
                continue;
            }
            int j = l.isNeedle(i - 1) ? i - 1 : i - 2;
            Line2D.Double seg = new Line2D.Double(l.x(j), l.y(j), l.x(i), l.y(i));
            byte k = l.kind(i);
            if (c == StitchList.JUMP || k == Kind.PAUSE_TRAVEL) {
                g.setColor(Color.GRAY);
                g.setStroke(dash);
            } else if (k == Kind.BRIDGE) {
                g.setColor(new Color(0, 150, 60));
                g.setStroke(bridge);
            } else if (k == Kind.TRAVEL) {
                g.setColor(Color.MAGENTA);
                g.setStroke(thin);
            } else if (k == Kind.TIE) {
                g.setColor(Color.BLACK);
                g.setStroke(new BasicStroke(0.3f));
            } else {
                g.setColor(new Color(p.threads.get(Math.min(block, p.threads.size() - 1)).rgb));
                g.setStroke(thin);
            }
            g.draw(seg);
        }
        g.dispose();
        return img;
    }

    /**
     * Erwartung für das pyembroidery-Skript: erste Zeile Grenze (Einheiten), dann je
     * Pause „T|C x y" in Einheiten relativ zum DST-Ursprung (Mitte der Einstiche, wie
     * der Schreiber ihn legt), y nach unten wie pyembroidery intern.
     */
    static String expectations(StitchList l, int limit) {
        long x0 = Long.MAX_VALUE;
        long y0 = Long.MAX_VALUE;
        long x1 = Long.MIN_VALUE;
        long y1 = Long.MIN_VALUE;
        for (int i = 0; i < l.size(); i++) {
            if (l.isNeedle(i)) {
                x0 = Math.min(x0, Math.round(l.x(i) * 10));
                y0 = Math.min(y0, Math.round(l.y(i) * 10));
                x1 = Math.max(x1, Math.round(l.x(i) * 10));
                y1 = Math.max(y1, Math.round(l.y(i) * 10));
            }
        }
        long ox = Math.round((x0 + (double) x1) / 2.0);
        long oy = Math.round((y0 + (double) y1) / 2.0);
        StringBuilder sb = new StringBuilder().append(limit).append('\n');
        for (int i = 0; i < l.size(); i++) {
            if (l.cmd(i) == StitchList.TRIM || l.cmd(i) == StitchList.COLOR_CHANGE) {
                sb.append(l.cmd(i) == StitchList.TRIM ? 'T' : 'C').append(' ')
                        .append(Math.round(l.x(i) * 10) - ox).append(' ')
                        .append(Math.round(l.y(i) * 10) - oy).append('\n');
            }
        }
        return sb.toString();
    }

    static void dump(Path out, String name, LabelMap lm, Settings s) throws IOException {
        long[] fillNs = new long[1];
        long t0 = System.nanoTime();
        PlanFills gens = System.getenv("B5_REAL") != null ? PlannerFixtures.realOrRows() : PlannerFixtures.rows();
        Plan p = DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE, PlannerFixtures.timed(gens, fillNs));
        long total = System.nanoTime() - t0;
        Path dst = out.resolve(name + ".dst");
        DstWriter.write(p, dst, DstOptions.defaults());
        RenderOptions ro = RenderOptions.defaults();
        ro.highlightConnectors = true;
        double ppm = Math.min(12, 3000 / Math.max(lm.grid.widthMm(), lm.grid.heightMm()));
        Files.write(out.resolve(name + ".png"), PngRenderer.png(PngRenderer.render(p, ppm, ro)));
        Files.write(out.resolve(name + "-kinds.png"), PngRenderer.png(kinds(p, lm, ppm)));
        DstCheck.Report r = DstCheck.analyze(dst, s.machine);
        StitchList l = p.stitches;
        Files.writeString(out.resolve(name + ".expect"), expectations(l, s.machine.maxStepUnits()));
        System.out.printf(Locale.ROOT,
                "%-12s layers=%d needles=%d trims=%d cc=%d bridge=%.1fmm travel=%.1fmm pauseTravel=%.1fmm "
                        + "maxMove=%d plan=%.0fms (fill %.0fms) check=%s%n",
                name, p.threads.size(), l.needleCount(), r.trims, r.colorChanges,
                PlannerTest.kindLength(l, Kind.BRIDGE), PlannerTest.kindLength(l, Kind.TRAVEL),
                PlannerTest.kindLength(l, Kind.PAUSE_TRAVEL), r.maxMoveUnits, total / 1e6, fillNs[0] / 1e6,
                r.problems.isEmpty() ? "ok" : r.problems);
        for (String n : p.notes) {
            System.out.println("    " + n);
        }
    }
}
