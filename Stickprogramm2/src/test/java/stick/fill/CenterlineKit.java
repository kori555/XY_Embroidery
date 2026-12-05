package stick.fill;

import stick.testkit.TestFiles;
import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.Edt;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.raster.Skeleton;
import stick.route.CostGrid;
import stick.route.Travel;
import stick.settings.Machine;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Cancel;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Prüfumgebung für Mittellinie und Kontur: Formen zeichnen, Flächen bauen, Kennzahlen
 * messen und Nadelwege als PNG zeichnen (kein Test, von den Tests benutzt).
 */
final class CenterlineKit {

    static final Path OUT = TestFiles.debugDir("stick.b3.out", "centerline");

    final Machine machine = new Machine();
    final Grid grid;
    final boolean[] mask;
    final Labeling lab;
    final CostGrid cost;
    final FillContext ctx;

    CenterlineKit(Grid grid, boolean[] mask) {
        this.grid = grid;
        this.mask = mask;
        this.lab = Labeling.of(mask, grid.w, grid.h, true);
        int[] owner = new int[mask.length];
        for (int p = 0; p < owner.length; p++) {
            owner[p] = mask[p] ? 0 : -1;
        }
        cost = new CostGrid(grid, owner, 1, 0.25);
        cost.setLayerInfo(0, 0, false, 0x000000);
        cost.setCurrent(0);
        ctx = new FillContext(machine, cost, new Travel(cost, machine), Cancel.NEVER, 0);
    }

    Region region(int component) {
        return Region.of(0, component, mask, grid, lab, component);
    }

    /** Die größte Fläche. */
    Region largest() {
        int best = 0;
        for (int c = 1; c < lab.count; c++) {
            if (lab.area[c] > lab.area[best]) {
                best = c;
            }
        }
        return region(best);
    }

    // ------------------------------------------------------------ Formen

    /** Strich der Breite w (mm) entlang des Linienzugs x0,y0,x1,y1,… mit runden Enden. */
    static void stroke(boolean[] m, Grid g, double w, double... xy) {
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                for (int k = 0; k + 3 < xy.length; k += 2) {
                    if (Geo.distToSegment(g.cx(i), g.cy(j), xy[k], xy[k + 1], xy[k + 2], xy[k + 3]) <= w / 2) {
                        m[j * g.w + i] = true;
                        break;
                    }
                }
            }
        }
    }

    /** Kreisring der Strichbreite w um (cx, cy) mit Mittenradius r. */
    static void ring(boolean[] m, Grid g, double cx, double cy, double r, double w) {
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (Math.abs(Math.hypot(g.cx(i) - cx, g.cy(j) - cy) - r) <= w / 2) {
                    m[j * g.w + i] = true;
                }
            }
        }
    }

    /** 1 px breite 8er-Pixellinie von Pixel (i0, j0) nach (i1, j1). */
    static void pixelLine(boolean[] m, Grid g, int i0, int j0, int i1, int j1) {
        int n = Math.max(Math.abs(i1 - i0), Math.abs(j1 - j0));
        for (int k = 0; k <= n; k++) {
            int i = (int) Math.round(i0 + (i1 - i0) * (double) k / Math.max(1, n));
            int j = (int) Math.round(j0 + (j1 - j0) * (double) k / Math.max(1, n));
            m[j * g.w + i] = true;
        }
    }

    // ------------------------------------------------------------ Kennzahlen

    /** Kennzahlen eines Nadelwegs, wie SPEC-B sie verlangt. */
    static final class Metrics {
        int points;
        double threadMm;
        double runMm;
        /** Genähte Länge ohne Wiederholungen (jede Strecke einmal). */
        double distinctRunMm;
        double travelMm;
        /** Verbindungen zum Zeitpunkt ihres Entstehens: {verdeckt, obenauf, blank}. */
        final double[] travelClass = new double[3];
        double maxCheb;
        int maxChebUnits;
        int shortStitches;
        /** Art, Index und Länge jedes zu kurzen Stichs (zur Fehlersuche). */
        final StringBuilder shortKinds = new StringBuilder();
        int zeroStitches;

        @Override
        public String toString() {
            return String.format(Locale.ROOT,
                    "Punkte %d, Faden %.1f mm, Linie %.1f mm (einfach %.1f, Mehrlänge %.1f %%), Verbindung %.1f mm"
                            + " (verdeckt %.1f / obenauf %.1f / blank %.1f), max. Tschebyschew %.2f mm (%d Einh.),"
                            + " Stiche < min %d %s, Nullstiche %d",
                    points, threadMm, runMm, distinctRunMm, 100 * (runMm / Math.max(1e-9, distinctRunMm) - 1),
                    travelMm, travelClass[0], travelClass[1], travelClass[2], maxCheb, maxChebUnits,
                    shortStitches, shortKinds.toString().trim(), zeroStitches);
        }
    }

    /**
     * Misst einen Weg. Die Verbindungen werden auf einem frischen Kostenraster
     * nachgespielt: genähte Strecken in Reihenfolge markieren, jede Verbindung vor
     * ihrer Markierung einordnen — das entspricht dem Stand beim Erzeugen.
     */
    Metrics measure(StitchPath p) {
        return measure(List.of(p));
    }

    Metrics measure(List<StitchPath> paths) {
        Metrics m = new Metrics();
        int[] owner = new int[mask.length];
        for (int q = 0; q < owner.length; q++) {
            owner[q] = mask[q] ? 0 : -1;
        }
        CostGrid replay = new CostGrid(grid, owner, 1, 0.25);
        replay.setLayerInfo(0, 0, false, 0);
        replay.setCurrent(0);
        Map<String, Integer> seen = new HashMap<>();
        for (StitchPath p : paths) {
            m.points += p.size();
            m.threadMm += p.length();
            m.maxCheb = Math.max(m.maxCheb, p.maxChebyshev());
            Polyline travel = null;
            for (int i = 1; i < p.size(); i++) {
                double ax = p.x(i - 1);
                double ay = p.y(i - 1);
                double bx = p.x(i);
                double by = p.y(i);
                double d = Geo.dist(ax, ay, bx, by);
                int du = (int) Math.max(Math.abs(Math.round(bx * 10) - Math.round(ax * 10)),
                        Math.abs(Math.round(by * 10) - Math.round(ay * 10)));
                m.maxChebUnits = Math.max(m.maxChebUnits, du);
                byte k = p.kind(i);
                if (d < 1e-9) {
                    m.zeroStitches++;
                } else if (d < machine.minStitchMm - 1e-9 && k != Kind.TIE) {
                    m.shortStitches++;
                    m.shortKinds.append(Kind.key(k)).append(String.format(Locale.ROOT, "@%d(%.2f) ", i, d));
                }
                if (Kind.isConnector(k)) {
                    m.travelMm += d;
                    if (travel == null) {
                        travel = Polyline.of(ax, ay);
                    }
                    travel.add(bx, by);
                    continue;
                }
                if (travel != null) {
                    classify(replay, travel, m);
                    travel = null;
                }
                m.runMm += d;
                String key = key(ax, ay, bx, by);
                if (seen.merge(key, 1, Integer::sum) == 1) {
                    m.distinctRunMm += d;
                }
                replay.markSewn(Polyline.of(ax, ay, bx, by), FillContext.THREAD_MM);
            }
            if (travel != null) {
                classify(replay, travel, m);
            }
        }
        return m;
    }

    private static void classify(CostGrid g, Polyline travel, Metrics m) {
        double[] c = g.classify(travel);
        for (int k = 0; k < 3; k++) {
            m.travelClass[k] += c[k];
        }
    }

    /** Schlüssel einer ungerichteten Strecke, auf 1 µm gerundet. */
    static String key(double ax, double ay, double bx, double by) {
        long a1 = Math.round(ax * 1000);
        long a2 = Math.round(ay * 1000);
        long b1 = Math.round(bx * 1000);
        long b2 = Math.round(by * 1000);
        boolean swap = a1 > b1 || (a1 == b1 && a2 > b2);
        return swap ? b1 + "," + b2 + "," + a1 + "," + a2 : a1 + "," + a2 + "," + b1 + "," + b2;
    }

    /**
     * Anteil der Skelettpixel (ungekappt) der Komponente {@code component} (−1: der
     * ganzen Maske), die höchstens {@code radiusMm} von einem genähten Stich (nicht
     * Verbindung) entfernt sind.
     */
    double skeletonCoverage(List<StitchPath> paths, double radiusMm, int component) {
        boolean[] skel = Skeleton.thin(mask, grid.w, grid.h);
        float[] dist = threadDistancePx(paths);
        int n = 0;
        int ok = 0;
        for (int q = 0; q < skel.length; q++) {
            if (skel[q] && (component < 0 || lab.labels[q] == component)) {
                n++;
                ok += dist[q] / grid.ppm <= radiusMm ? 1 : 0;
            }
        }
        return n == 0 ? 1 : ok / (double) n;
    }

    /** Pixel der Maske, die weiter als {@code radiusMm} vom Faden liegen, als Liste {i, j}. */
    List<int[]> uncoveredSkeleton(List<StitchPath> paths, double radiusMm) {
        boolean[] skel = Skeleton.thin(mask, grid.w, grid.h);
        float[] dist = threadDistancePx(paths);
        List<int[]> out = new ArrayList<>();
        for (int q = 0; q < skel.length; q++) {
            if (skel[q] && dist[q] / grid.ppm > radiusMm) {
                out.add(new int[]{q % grid.w, q / grid.w});
            }
        }
        return out;
    }

    /** Abstand jedes Pixels zur nächsten Pixelmitte, die ein genähter Stich trifft (px). */
    private float[] threadDistancePx(List<StitchPath> paths) {
        boolean[] free = new boolean[mask.length];
        java.util.Arrays.fill(free, true);
        for (StitchPath p : paths) {
            for (int i = 1; i < p.size(); i++) {
                if (Kind.isConnector(p.kind(i))) {
                    continue;
                }
                double ax = p.x(i - 1);
                double ay = p.y(i - 1);
                double bx = p.x(i);
                double by = p.y(i);
                int steps = (int) Math.ceil(Geo.dist(ax, ay, bx, by) * grid.ppm * 4) + 1;
                for (int s = 0; s <= steps; s++) {
                    double t = s / (double) steps;
                    int ci = grid.col(ax + t * (bx - ax));
                    int cj = grid.row(ay + t * (by - ay));
                    if (grid.inside(ci, cj)) {
                        free[cj * grid.w + ci] = false;
                    }
                }
            }
        }
        return Edt.distanceToBackground(free, grid.w, grid.h, false);
    }

    // ------------------------------------------------------------ Zeichnen

    /**
     * Zeichnet Maske (hellgrau) und Wege: Linie dunkelblau, zweiter Durchgang
     * derselben Strecke rot, Kontur grün, Verbindung magenta, Brücke orange; ab 15
     * px/mm auch die Einstiche. {@code window} = {x0, y0, x1, y1} in mm oder null.
     */
    static void render(Path file, Grid g, boolean[] mask, List<StitchPath> paths, double pxPerMm, double[] window)
            throws IOException {
        double[] win = window != null ? window : new double[]{g.x0, g.y0, g.x0 + g.widthMm(), g.y0 + g.heightMm()};
        int w = (int) Math.ceil((win[2] - win[0]) * pxPerMm);
        int h = (int) Math.ceil((win[3] - win[1]) * pxPerMm);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gr = img.createGraphics();
        gr.setColor(Color.WHITE);
        gr.fillRect(0, 0, w, h);
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        gr.scale(pxPerMm, pxPerMm);
        gr.translate(-win[0], -win[1]);
        gr.setColor(new Color(0xD8D8D8));
        double px = 1 / g.ppm;
        for (int j = 0; j < g.h; j++) {
            double y = g.y0 + j * px;
            if (y + px < win[1] || y > win[3]) {
                continue;
            }
            for (int i = 0; i < g.w; i++) {
                if (mask[j * g.w + i]) {
                    gr.fill(new java.awt.geom.Rectangle2D.Double(g.x0 + i * px, y, px, px));
                }
            }
        }
        gr.setStroke(new BasicStroke(0.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Map<String, Integer> seen = new HashMap<>();
        Line2D.Double line = new Line2D.Double();
        for (StitchPath p : paths) {
            for (int i = 1; i < p.size(); i++) {
                byte k = p.kind(i);
                Color c = switch (k) {
                    case Kind.TRAVEL -> new Color(0xE6007E);
                    case Kind.BRIDGE -> new Color(0xFF8C00);
                    case Kind.OUTLINE -> new Color(0x1B8A5A);
                    default -> new Color(0x1F3A93);
                };
                if (!Kind.isConnector(k)
                        && seen.merge(key(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i)), 1, Integer::sum) > 1) {
                    c = new Color(0xD62828);
                }
                gr.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 200));
                line.setLine(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
                gr.draw(line);
            }
        }
        if (pxPerMm >= 15) {
            gr.setColor(Color.BLACK);
            double r = 0.07;
            for (StitchPath p : paths) {
                for (int i = 0; i < p.size(); i++) {
                    gr.fill(new Ellipse2D.Double(p.x(i) - r, p.y(i) - r, 2 * r, 2 * r));
                }
            }
            gr.setColor(new Color(0x00A000));
            for (StitchPath p : paths) {
                if (p.size() > 0) {
                    gr.fill(new Ellipse2D.Double(p.x(0) - 0.15, p.y(0) - 0.15, 0.3, 0.3));
                }
            }
        }
        gr.dispose();
        Files.createDirectories(file.getParent());
        ImageIO.write(img, "png", file.toFile());
    }
}
