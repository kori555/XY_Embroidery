package stick.fill;

import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.route.CostGrid;
import stick.route.Travel;
import stick.settings.LayerStyle;
import stick.settings.Machine;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Cancel;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Prüfflächen, Kostenraster und Kennzahlen für die Ring- und Spiralfüllung (nur Tests).
 */
final class ContourKit {

    static final double PPM = 10;

    private ContourKit() {
    }

    /** Eine Fläche samt Umgebung, wie sie der Planer übergibt. */
    static final class Case {
        final String name;
        final Region region;
        final FillContext ctx;

        Case(String name, Region region, FillContext ctx) {
            this.name = name;
            this.region = region;
            this.ctx = ctx;
        }
    }

    /** Kennzahlen eines Laufs (SPEC-B). */
    static final class Metrics {
        String name;
        int points;
        double threadMm;
        double maxCheb;
        int shortStitches;
        double coverage;
        long ms;
        RingPath.Stats stats;
        StitchPath path;

        String row() {
            RingPath.Stats s = stats;
            return String.format(Locale.ROOT,
                    "| %-22s | %6d | %8.0f | %3d/%3d | %4d/%.2f/%d | %4.2f | %3d | %5.1f/%4.1f/%4.1f/%4.1f | %6.2f %% | %5d |",
                    name, points, threadMm, s.rings, s.pockets, s.connectors, s.connectorMaxMm,
                    s.connectorsOver2, maxCheb, shortStitches, s.travelMm, s.travelHiddenMm, s.travelOnTopMm,
                    s.travelBareMm, 100 * coverage, ms);
        }
    }

    /** Die Gütekriterien aus SPEC-B §B2 für die Prüfformen. */
    static void checkGates(Metrics m, Case c) {
        String n = m.name + ": ";
        stick.testkit.Check.atMost(c.ctx.maxStepMm() + 1e-9, m.maxCheb, n + "größte Bewegung");
        stick.testkit.Check.atLeast(0.99, m.coverage, n + "Deckung");
        stick.testkit.Check.equal(0, m.stats.connectorsOver2, n + "Verbindungen länger als zwei Reihen");
        stick.testkit.Check.atMost(0.05 * m.stats.travelMm + 1e-9, m.stats.travelOnTopMm, n + "Weg obenauf");
        stick.testkit.Check.atMost(1e-9, m.stats.travelBareMm, n + "Weg auf Stoff");
        stick.testkit.Check.equal(0, m.shortStitches, n + "Stiche unter Mindestlänge");
    }

    /** Randpunkt oben links als Start (wie ein Brückenende). */
    static double[] corner(Case c) {
        var loop = c.region.loops().get(0);
        int best = 0;
        for (int i = 1; i < loop.size(); i++) {
            if (loop.x(i) + loop.y(i) < loop.x(best) + loop.y(best)) {
                best = i;
            }
        }
        return new double[]{loop.x(best), loop.y(best)};
    }

    static String header() {
        return "| Fall | Punkte | Faden mm | Ringe/Spiralen | Verbindungen n/max mm/>2·Abstand | max Cheb mm "
                + "| Stiche <0,3 | Weg mm gesamt/verdeckt/obenauf/blank | Deckung | ms |\n"
                + "|---|---|---|---|---|---|---|---|---|---|";
    }

    // ------------------------------------------------------------------ Formen

    static Grid grid(double wMm, double hMm) {
        return new Grid((int) Math.round(wMm * PPM), (int) Math.round(hMm * PPM), PPM);
    }

    static void disc(boolean[] m, Grid g, double cx, double cy, double r, boolean value) {
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (Math.hypot(g.cx(i) - cx, g.cy(j) - cy) <= r) {
                    m[j * g.w + i] = value;
                }
            }
        }
    }

    static void rect(boolean[] m, Grid g, double x0, double y0, double x1, double y1, boolean value) {
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                if (x >= x0 && x <= x1 && y >= y0 && y <= y1) {
                    m[j * g.w + i] = value;
                }
            }
        }
    }

    static Case disc() {
        Grid g = grid(40, 40);
        boolean[] m = new boolean[g.size()];
        disc(m, g, 20, 20, 15, true);
        return synthetic("Scheibe Ø30", g, m);
    }

    static Case donut() {
        Grid g = grid(40, 40);
        boolean[] m = new boolean[g.size()];
        disc(m, g, 20, 20, 15, true);
        disc(m, g, 20, 20, 6, false);
        return synthetic("Ring Ø30/12", g, m);
    }

    static Case ushape() {
        Grid g = grid(40, 40);
        boolean[] m = new boolean[g.size()];
        rect(m, g, 5, 5, 13, 35, true);
        rect(m, g, 27, 5, 35, 35, true);
        rect(m, g, 5, 27, 35, 35, true);
        return synthetic("U 30×30, Arm 8", g, m);
    }

    static Case comb() {
        Grid g = grid(50, 30);
        boolean[] m = new boolean[g.size()];
        rect(m, g, 4, 20, 46, 26, true);
        for (int t = 0; t < 6; t++) {
            double x = 5 + t * 7;
            rect(m, g, x, 4, x + 4, 21, true);
        }
        return synthetic("Kamm 6 Zinken", g, m);
    }

    static Case dumbbell() {
        Grid g = grid(50, 30);
        boolean[] m = new boolean[g.size()];
        disc(m, g, 12, 15, 8, true);
        disc(m, g, 38, 15, 8, true);
        rect(m, g, 12, 13, 38, 17, true);
        return synthetic("Hantel", g, m);
    }

    static Case line(double widthMm) {
        Grid g = grid(30, 20);
        boolean[] m = new boolean[g.size()];
        // leicht schräge Linie, damit Pixeltreppen entstehen
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                double d = Math.abs((y - 10) - 0.2 * (x - 15)) / Math.hypot(1, 0.2);
                if (x >= 4 && x <= 26 && d <= widthMm / 2) {
                    m[j * g.w + i] = true;
                }
            }
        }
        return synthetic(String.format(Locale.ROOT, "Linie %.1f mm", widthMm), g, m);
    }

    static Case plus() {
        Grid g = grid(30, 30);
        boolean[] m = new boolean[g.size()];
        rect(m, g, 5, 12, 25, 18, true);
        rect(m, g, 12, 5, 18, 25, true);
        return synthetic("Plus", g, m);
    }

    /** Zwei Scheiben, verbunden durch einen Steg schmaler als eine Reihe (0,3 mm). */
    static Case neck() {
        Grid g = grid(40, 20);
        boolean[] m = new boolean[g.size()];
        disc(m, g, 10, 10, 6, true);
        disc(m, g, 30, 10, 6, true);
        rect(m, g, 15, 9.86, 25, 10.14, true);
        return synthetic("Scheiben mit Steg", g, m);
    }

    /** Großer Kreis für die Laufzeit (Ø 100 mm). */
    static Case bigDisc() {
        Grid g = grid(104, 104);
        boolean[] m = new boolean[g.size()];
        disc(m, g, 52, 52, 50, true);
        return synthetic("Scheibe Ø100", g, m);
    }

    static Case touchingBorder() {
        Grid g = grid(20, 20);
        boolean[] m = new boolean[g.size()];
        rect(m, g, 0, 0, 12, 20, true);
        return synthetic("Am Rasterrand", g, m);
    }

    /** Größte Komponente der Maske als Fläche; Kostenraster mit Eigentümer 0 innen, −1 außen. */
    static Case synthetic(String name, Grid g, boolean[] mask) {
        Labeling lab = Labeling.of(mask, g.w, g.h, true);
        int comp = largest(lab);
        Region r = Region.of(0, 0, mask, g, lab, comp);
        int[] owner = new int[g.size()];
        for (int p = 0; p < owner.length; p++) {
            owner[p] = mask[p] ? 0 : -1;
        }
        CostGrid cost = new CostGrid(g, owner, 1, 0.25);
        cost.setLayerInfo(0, 0, true, 0x2050A0);
        cost.setCurrent(0);
        Machine machine = new Machine();
        return new Case(name, r, new FillContext(machine, cost, new Travel(cost, machine), Cancel.NEVER, 0));
    }

    static int largest(Labeling lab) {
        int best = 0;
        for (int c = 1; c < lab.count; c++) {
            if (lab.area[c] > lab.area[best]) {
                best = c;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ echte Bilder

    /** Analysiert ein Musterbild in der Breite {@code widthMm}. */
    static Analysis analyze(Path file, double widthMm) throws IOException {
        Settings s = new Settings();
        s.widthMm = widthMm;
        return Analyzer.analyze(ImageLoader.load(file), s, Cancel.NEVER, (f, msg) -> { });
    }

    /** Größte Insel der Farbe {@code layer}; Ebenen in Flächenreihenfolge, alle deckend. */
    static Case layerCase(String name, Analysis a, int layer) {
        LabelMap lm = a.labels;
        boolean[] mask = lm.mask(layer);
        Labeling lab = Labeling.of(mask, lm.w, lm.h, true);
        Region r = Region.of(layer, 0, mask, lm.grid, lab, largest(lab));
        CostGrid cost = new CostGrid(lm.grid, lm.labels, lm.count(), 0.25);
        for (int l = 0; l < lm.count(); l++) {
            cost.setLayerInfo(l, l, true, lm.rgb(l));
        }
        cost.setCurrent(layer);
        Machine machine = new Machine();
        return new Case(name, r, new FillContext(machine, cost, new Travel(cost, machine), Cancel.NEVER, layer));
    }

    // ------------------------------------------------------------------ Messen

    static Metrics measure(Case c, boolean spiral, double[] start, double[] end, LayerStyle style) {
        long t0 = System.nanoTime();
        RingPath.Result res = RingPath.run(c.region, style, c.ctx, start, end, spiral);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Metrics m = new Metrics();
        m.name = c.name;
        m.path = res.path;
        m.stats = res.stats;
        m.ms = ms;
        StitchPath p = res.path;
        m.points = p.size();
        m.threadMm = p.length();
        m.maxCheb = p.maxChebyshev();
        for (int i = 1; i < p.size(); i++) {
            if (Math.hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1)) < c.ctx.minStitchMm() - 1e-9) {
                m.shortStitches++;
            }
        }
        m.coverage = coverage(c.region, p, 0.25);
        return m;
    }

    /** Anteil der Flächenpixel, deren Mitte höchstens {@code radius} von einem FILL-Stich liegt. */
    static double coverage(Region r, StitchPath p, double radius) {
        boolean[] hit = covered(r, p, radius);
        int in = 0;
        int cov = 0;
        for (int q = 0; q < hit.length; q++) {
            if (r.mask[q]) {
                in++;
                cov += hit[q] ? 1 : 0;
            }
        }
        return in == 0 ? 1 : (double) cov / in;
    }

    /** Flächenpixel, deren Mitte höchstens {@code radius} von einem FILL-Stich liegt. */
    static boolean[] covered(Region r, StitchPath p, double radius) {
        Grid g = r.grid;
        boolean[] hit = new boolean[g.size()];
        double r2 = radius * radius;
        for (int k = 1; k < p.size(); k++) {
            if (p.kind(k) != Kind.FILL) {
                continue;
            }
            double ax = p.x(k - 1);
            double ay = p.y(k - 1);
            double bx = p.x(k);
            double by = p.y(k);
            int i0 = Math.max(0, g.col(Math.min(ax, bx) - radius));
            int i1 = Math.min(g.w - 1, g.col(Math.max(ax, bx) + radius));
            int j0 = Math.max(0, g.row(Math.min(ay, by) - radius));
            int j1 = Math.min(g.h - 1, g.row(Math.max(ay, by) + radius));
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) {
                    int q = j * g.w + i;
                    if (!hit[q] && r.mask[q]
                            && stick.geom.Geo.distSqToSegment(g.cx(i), g.cy(j), ax, ay, bx, by) <= r2) {
                        hit[q] = true;
                    }
                }
            }
        }
        return hit;
    }

    // ------------------------------------------------------------------ Bilder

    /**
     * Zwei Ansichten nebeneinander: links der Faden in echter Breite (Füllung
     * dunkelblau, Verbindung magenta, Brücke orange), rechts dünn in Stickreihenfolge
     * eingefärbt (blau → rot), Verbindungen magenta.
     */
    static void render(Case c, StitchPath p, Path file, double ppm) throws IOException {
        Region r = c.region;
        double[] b = r.bounds;
        double m = 1.0;
        double x0 = b[0] - m;
        double y0 = b[1] - m;
        int w = (int) Math.ceil((b[2] - b[0] + 2 * m) * ppm);
        int h = (int) Math.ceil((b[3] - b[1] + 2 * m) * ppm);
        BufferedImage img = new BufferedImage(2 * w + 10, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gr = img.createGraphics();
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.setColor(Color.WHITE);
        gr.fillRect(0, 0, img.getWidth(), h);
        Grid g = r.grid;
        boolean[] hit = covered(r, p, 0.25);
        Color cream = new Color(0xFF, 0xE8, 0xC8);
        Color miss = new Color(0xFF, 0x30, 0x30);
        for (int side = 0; side < 2; side++) {
            int off = side * (w + 10);
            for (int j = 0; j < g.h; j++) {
                for (int i = 0; i < g.w; i++) {
                    if (r.mask[j * g.w + i]) {
                        gr.setColor(hit[j * g.w + i] ? cream : miss);
                        int px = off + (int) Math.floor((g.x0 + i / g.ppm - x0) * ppm);
                        int py = (int) Math.floor((g.y0 + j / g.ppm - y0) * ppm);
                        gr.fillRect(px, py, (int) Math.ceil(ppm / g.ppm), (int) Math.ceil(ppm / g.ppm));
                    }
                }
            }
        }
        BasicStroke thick = new BasicStroke((float) (0.4 * ppm), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        BasicStroke thin = new BasicStroke(1f);
        int n = p.size();
        for (int k = 1; k < n; k++) {
            byte kind = p.kind(k);
            Line2D.Double seg = new Line2D.Double((p.x(k - 1) - x0) * ppm, (p.y(k - 1) - y0) * ppm,
                    (p.x(k) - x0) * ppm, (p.y(k) - y0) * ppm);
            gr.setStroke(thick);
            gr.setColor(kindColor(kind, 200));
            gr.draw(seg);
        }
        gr.translate(w + 10, 0);
        for (int k = 1; k < n; k++) {
            byte kind = p.kind(k);
            Line2D.Double seg = new Line2D.Double((p.x(k - 1) - x0) * ppm, (p.y(k - 1) - y0) * ppm,
                    (p.x(k) - x0) * ppm, (p.y(k) - y0) * ppm);
            gr.setStroke(kind == Kind.FILL ? thin : new BasicStroke(2f));
            gr.setColor(kind == Kind.FILL ? Color.getHSBColor((float) (0.66 * (1 - (double) k / n)), 0.9f, 0.8f)
                    : kindColor(kind, 255));
            gr.draw(seg);
        }
        if (n > 0) {
            gr.setColor(new Color(0, 160, 0));
            gr.fillOval((int) ((p.x(0) - x0) * ppm) - 4, (int) ((p.y(0) - y0) * ppm) - 4, 8, 8);
            gr.setColor(Color.BLACK);
            gr.drawRect((int) ((p.lastX() - x0) * ppm) - 4, (int) ((p.lastY() - y0) * ppm) - 4, 8, 8);
        }
        gr.dispose();
        Files.createDirectories(file.getParent());
        ImageIO.write(img, "png", file.toFile());
    }

    private static Color kindColor(byte kind, int alpha) {
        return switch (kind) {
            case Kind.TRAVEL -> new Color(230, 0, 200, alpha);
            case Kind.BRIDGE -> new Color(255, 140, 0, alpha);
            default -> new Color(20, 50, 140, alpha);
        };
    }
}
