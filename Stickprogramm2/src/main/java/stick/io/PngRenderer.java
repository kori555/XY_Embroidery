package stick.io;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import javax.imageio.ImageIO;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;

/**
 * Zeichnet einen Plan wie gestickt: 0,4 mm breiter Faden in Stickreihenfolge,
 * jeder Stich mit dunklerem Rand, Garnfarbe und schmalem Glanz. Der Kern endet
 * kurz vor den Einstichen, so bleiben die einzelnen Stiche erkennbar.
 *
 * <p>Ab weniger als 2,5 Pixel Fadenbreite (Vorschaubilder) wird je Farbblock nur
 * ein Linienzug gezeichnet — die Schattierung wäre dort unsichtbar, kostet aber
 * die meiste Zeit.</p>
 */
public final class PngRenderer {

    public static final double THREAD_MM = 0.4;
    /** Obergrenze der Bildfläche; darüber reicht der Speicher nicht zuverlässig. */
    public static final long MAX_PIXELS = 64_000_000L;
    private static final double DETAIL_PX = 2.5;
    private static final Color CONNECTOR = new Color(0xE6007E);
    private static final Color JUMP = new Color(0x707070);
    private static final Color NEEDLE = new Color(0x30, 0x30, 0x30, 0xB0);

    private PngRenderer() {
    }

    public static BufferedImage render(Plan plan, double pxPerMm, RenderOptions opts) {
        if (!(pxPerMm > 0)) {
            throw new IllegalArgumentException("Der Maßstab muss größer als 0 Pixel je mm sein.");
        }
        StitchList s = plan.stitches;
        double[] b = s.bounds();
        if (Double.isNaN(b[0])) {
            b = new double[]{0, 0, 0, 0};
        }
        double m = Math.max(0, opts.marginMm);
        int w = Math.max(1, (int) Math.ceil((b[2] - b[0] + 2 * m) * pxPerMm));
        int h = Math.max(1, (int) Math.ceil((b[3] - b[1] + 2 * m) * pxPerMm));
        if ((long) w * h > MAX_PIXELS) {
            throw new IllegalArgumentException(String.format(Locale.GERMANY,
                    "Das Bild wäre %d × %d Pixel groß — bitte einen kleineren Maßstab wählen.", w, h));
        }
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            if (opts.fabricRgb != null) {
                g.setColor(new Color(opts.fabricRgb));
                g.fillRect(0, 0, w, h);
            }
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.scale(pxPerMm, pxPerMm);
            g.translate(m - b[0], m - b[1]);
            if (THREAD_MM * pxPerMm >= DETAIL_PX) {
                drawStitches(g, plan);
            } else {
                drawRuns(g, plan, pxPerMm);
            }
            if (opts.highlightConnectors) {
                drawConnectors(g, s, pxPerMm);
            }
            if (opts.needlePoints) {
                drawNeedles(g, s, pxPerMm);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    /** PNG-Bytes eines Bildes. */
    public static byte[] png(BufferedImage img) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** Jeder Stich einzeln: Rand, Garnfarbe, Glanz. */
    private static void drawStitches(Graphics2D g, Plan plan) {
        StitchList s = plan.stitches;
        BasicStroke edge = new BasicStroke((float) THREAD_MM, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        double bodyW = THREAD_MM * 0.62;
        BasicStroke body = new BasicStroke((float) bodyW, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        BasicStroke shine = new BasicStroke((float) (THREAD_MM * 0.2), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        // Der Kern endet so weit vor dem Einstich, dass der dunkle Rand dort sichtbar bleibt.
        double inset = bodyW / 2 + 0.03;
        Line2D.Double line = new Line2D.Double();
        Color[] shades = shades(plan, 0);
        int block = 0;
        boolean has = false;
        double px = 0;
        double py = 0;
        for (int i = 0; i < s.size(); i++) {
            byte c = s.cmd(i);
            if (c == StitchList.COLOR_CHANGE) {
                shades = shades(plan, ++block);
                continue;
            }
            if (!s.isNeedle(i)) {
                continue;
            }
            double x = s.x(i);
            double y = s.y(i);
            if (has && c == StitchList.STITCH) {
                double len = Math.hypot(x - px, y - py);
                line.setLine(px, py, x, y);
                g.setStroke(edge);
                g.setColor(shades[0]);
                g.draw(line);
                double t = len > 2 * inset ? inset / len : 0.5;
                line.setLine(px + (x - px) * t, py + (y - py) * t, x - (x - px) * t, y - (y - py) * t);
                g.setStroke(body);
                g.setColor(shades[1]);
                g.draw(line);
                g.setStroke(shine);
                g.setColor(shades[2]);
                g.draw(line);
            }
            has = true;
            px = x;
            py = y;
        }
    }

    /** Vorschaubilder: je Farbblock ein Linienzug, mindestens 1 Pixel breit. */
    private static void drawRuns(Graphics2D g, Plan plan, double pxPerMm) {
        StitchList s = plan.stitches;
        g.setStroke(new BasicStroke((float) Math.max(THREAD_MM, 1.0 / pxPerMm), BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND));
        Path2D.Double path = new Path2D.Double();
        int block = 0;
        boolean has = false;
        boolean pen = false;
        double px = 0;
        double py = 0;
        for (int i = 0; i < s.size(); i++) {
            byte c = s.cmd(i);
            if (c == StitchList.COLOR_CHANGE) {
                strokeRun(g, path, plan, block++);
                pen = false;
                continue;
            }
            if (!s.isNeedle(i)) {
                continue;
            }
            double x = s.x(i);
            double y = s.y(i);
            if (has && c == StitchList.STITCH) {
                if (!pen) {
                    path.moveTo(px, py);
                    pen = true;
                }
                path.lineTo(x, y);
            } else {
                pen = false;
            }
            has = true;
            px = x;
            py = y;
        }
        strokeRun(g, path, plan, block);
    }

    private static void strokeRun(Graphics2D g, Path2D.Double path, Plan plan, int block) {
        g.setColor(new Color(threadRgb(plan, block)));
        g.draw(path);
        path.reset();
    }

    private static void drawConnectors(Graphics2D g, StitchList s, double pxPerMm) {
        float px = (float) (1.0 / pxPerMm);
        BasicStroke conn = new BasicStroke(Math.max(0.16f, 1.2f * px), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        BasicStroke jump = new BasicStroke(Math.max(0.12f, px), BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                10f, new float[]{Math.max(0.6f, 4 * px), Math.max(0.4f, 3 * px)}, 0f);
        Line2D.Double line = new Line2D.Double();
        int prev = -1;
        for (int i = 0; i < s.size(); i++) {
            if (!s.isNeedle(i)) {
                continue;
            }
            if (prev >= 0) {
                boolean isJump = s.cmd(i) == StitchList.JUMP;
                if (isJump || Kind.isConnector(s.kind(i))) {
                    line.setLine(s.x(prev), s.y(prev), s.x(i), s.y(i));
                    g.setStroke(isJump ? jump : conn);
                    g.setColor(isJump ? JUMP : CONNECTOR);
                    g.draw(line);
                }
            }
            prev = i;
        }
    }

    private static void drawNeedles(Graphics2D g, StitchList s, double pxPerMm) {
        double r = Math.max(0.06, 0.6 / pxPerMm);
        Ellipse2D.Double dot = new Ellipse2D.Double();
        g.setColor(NEEDLE);
        for (int i = 0; i < s.size(); i++) {
            if (s.isNeedle(i)) {
                dot.setFrame(s.x(i) - r, s.y(i) - r, 2 * r, 2 * r);
                g.fill(dot);
            }
        }
    }

    /** {Rand, Garn, Glanz} eines Farbblocks. */
    private static Color[] shades(Plan plan, int block) {
        int rgb = threadRgb(plan, block);
        return new Color[]{new Color(mix(rgb, 0x000000, 0.45)), new Color(rgb), new Color(mix(rgb, 0xFFFFFF, 0.3))};
    }

    private static int threadRgb(Plan plan, int block) {
        return block < plan.threads.size() ? plan.threads.get(block).rgb : 0x000000;
    }

    /** Mischt {@code a} mit {@code t} Anteil von {@code b}. */
    private static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int gg = (int) Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bb = (int) Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return (r << 16) | (gg << 8) | bb;
    }
}
