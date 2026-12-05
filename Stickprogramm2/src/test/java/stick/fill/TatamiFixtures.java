package stick.fill;

import stick.testkit.TestFiles;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;

import stick.io.PngRenderer;
import stick.io.RenderOptions;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.route.CostGrid;
import stick.route.Travel;
import stick.settings.Machine;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.util.Cancel;

/**
 * Prüfflächen, Umgebung und Messungen für die Tatami- und Unterlagen-Tests (kein Test).
 */
final class TatamiFixtures {

    static final double PPM = 10;
    /** Abstand, innerhalb dessen ein Flächenpixel als vom Faden gedeckt gilt (SPEC B). */
    static final double COVER_MM = 0.25;
    static final String PNG_DIR = TestFiles.debugDir("tatami.png", "tatami").toString();

    private TatamiFixtures() {
    }

    /** Form in mm-Koordinaten. */
    @FunctionalInterface
    interface Shape {
        boolean in(double x, double y);
    }

    static Shape disc(double cx, double cy, double r) {
        return (x, y) -> Math.hypot(x - cx, y - cy) <= r;
    }

    static Shape rect(double x0, double y0, double x1, double y1) {
        return (x, y) -> x >= x0 && x < x1 && y >= y0 && y < y1;
    }

    static Shape union(Shape... s) {
        return (x, y) -> {
            for (Shape t : s) {
                if (t.in(x, y)) {
                    return true;
                }
            }
            return false;
        };
    }

    static Shape minus(Shape a, Shape b) {
        return (x, y) -> a.in(x, y) && !b.in(x, y);
    }

    /** Die Prüfformen der SPEC auf 60 × 60 mm (Hantel 80 × 40 mm), Name → Form. */
    static Map<String, Shape> shapes() {
        Map<String, Shape> m = new LinkedHashMap<>();
        m.put("disc", disc(30, 30, 20));
        m.put("donut", minus(disc(30, 30, 20), disc(30, 30, 8)));
        m.put("U", minus(rect(10, 10, 50, 50), rect(22, 5, 38, 40)));
        m.put("comb", comb());
        m.put("dumbbell", union(disc(15, 20, 11), disc(65, 20, 11), rect(15, 17, 65, 23)));
        return m;
    }

    /** Kamm: Rücken unten, sechs Zähne 4 mm breit, 4 mm Lücke. */
    static Shape comb() {
        Shape[] parts = new Shape[7];
        parts[0] = rect(6, 44, 54, 52);
        for (int t = 0; t < 6; t++) {
            double x0 = 6 + t * 8.8;
            parts[t + 1] = rect(x0, 10, x0 + 4, 44);
        }
        return union(parts);
    }

    static Grid gridFor(String name) {
        return name.equals("dumbbell") ? new Grid(800, 400, PPM) : new Grid(600, 600, PPM);
    }

    static boolean[] raster(Shape s, Grid g) {
        boolean[] m = new boolean[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                m[j * g.w + i] = s.in(g.cx(i), g.cy(j));
            }
        }
        return m;
    }

    /** Fläche (größte Komponente), Kostenraster (Eigentümer 0 innen, −1 außen), Wegplanung, Maschine. */
    static final class Scene {
        final Grid grid;
        final boolean[] mask;
        final Region region;
        final CostGrid cost;
        final Machine machine = new Machine();
        final FillContext ctx;

        Scene(boolean[] layerMask, Grid grid) {
            this(layerMask, grid, owners(layerMask), 1, 0, new int[]{0x303060});
        }

        /**
         * @param owner  Eigentümer je Pixel (Ebene oder −1)
         * @param layer  Ebene der Fläche; ihre Maske ist {@code layerMask}
         * @param rgb    Garnfarbe je Ebene (Reihenfolge = Stickreihenfolge)
         */
        Scene(boolean[] layerMask, Grid grid, int[] owner, int layers, int layer, int[] rgb) {
            this(layerMask, grid, owner, layers, layer, rgb, largest(Labeling.of(layerMask, grid.w, grid.h, true)));
        }

        /** Dieselbe Umgebung (Kostenraster samt Genäht-Zustand) für eine andere Insel. */
        Scene withRegion(boolean[] layerMask, Labeling lab, int component) {
            return new Scene(this, layerMask, lab, component);
        }

        private Scene(Scene base, boolean[] layerMask, Labeling lab, int component) {
            this.grid = base.grid;
            this.region = Region.of(base.region.layer, component, layerMask, grid, lab, component);
            this.mask = new boolean[grid.size()];
            for (int p = 0; p < mask.length; p++) {
                mask[p] = layerMask[p] && lab.labels[p] == component;
            }
            this.cost = base.cost;
            this.ctx = base.ctx;
        }

        Scene(boolean[] layerMask, Grid grid, int[] owner, int layers, int layer, int[] rgb, int component) {
            this.grid = grid;
            Labeling lab = Labeling.of(layerMask, grid.w, grid.h, true);
            this.region = Region.of(layer, component, layerMask, grid, lab, component);
            this.mask = new boolean[grid.size()];
            for (int p = 0; p < mask.length; p++) {
                mask[p] = layerMask[p] && lab.labels[p] == component;
            }
            this.cost = new CostGrid(grid, owner, layers, 0.25);
            for (int l = 0; l < layers; l++) {
                cost.setLayerInfo(l, l, true, rgb[l]);
            }
            cost.setCurrent(layer);
            this.ctx = new FillContext(machine, cost, new Travel(cost, machine), Cancel.NEVER, layer);
        }
    }

    static int[] owners(boolean[] mask) {
        int[] o = new int[mask.length];
        for (int p = 0; p < mask.length; p++) {
            o[p] = mask[p] ? 0 : -1;
        }
        return o;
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

    static Scene scene(String name) {
        Grid g = gridFor(name);
        return new Scene(raster(shapes().get(name), g), g);
    }

    // ------------------------------------------------------------------ Messen

    /** Messwerte eines Pfads. */
    static final class Metrics {
        int points;
        double threadMm;
        double maxCheb;
        int shortStitches;
        int shortTurns;
        double coverage;
        double travelMm;

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "Punkte %d, Faden %.0f mm, Verbindung %.1f mm, max. Tschebyschew %.2f mm,"
                            + " Stiche < min %d (davon Wenden %d), Deckung %.2f %%",
                    points, threadMm, travelMm, maxCheb, shortStitches, shortTurns, 100 * coverage);
        }
    }

    /**
     * @param coverKind Art, deren Faden die Deckung zählt (FILL oder UNDERLAY)
     * @param min       Mindeststichlänge
     */
    static Metrics measure(StitchPath p, Grid g, boolean[] mask, byte coverKind, double min) {
        Metrics m = new Metrics();
        m.points = p.size();
        m.threadMm = p.length();
        m.maxCheb = p.maxChebyshev();
        m.travelMm = p.length(Kind.TRAVEL);
        boolean[] covered = new boolean[g.size()];
        for (int i = 1; i < p.size(); i++) {
            double len = Math.hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1));
            if (len < min - 1e-6 && p.kind(i) != Kind.TIE) {
                m.shortStitches++;
                if (isTurn(p, i)) {
                    m.shortTurns++;
                }
            }
            if (p.kind(i) == coverKind) {
                capsule(covered, g, p.x(i - 1), p.y(i - 1), p.x(i), p.y(i), COVER_MM);
            }
        }
        int in = 0;
        int cov = 0;
        for (int k = 0; k < mask.length; k++) {
            if (mask[k]) {
                in++;
                cov += covered[k] ? 1 : 0;
            }
        }
        m.coverage = in == 0 ? 1 : (double) cov / in;
        return m;
    }

    /** Wende: der Stich knickt gegenüber beiden Nachbarn stark ab (Reihenende). */
    private static boolean isTurn(StitchPath p, int i) {
        if (i < 2 || i + 1 >= p.size()) {
            return true;
        }
        double ax = p.x(i - 1) - p.x(i - 2);
        double ay = p.y(i - 1) - p.y(i - 2);
        double bx = p.x(i) - p.x(i - 1);
        double by = p.y(i) - p.y(i - 1);
        double cx = p.x(i + 1) - p.x(i);
        double cy = p.y(i + 1) - p.y(i);
        return ax * bx + ay * by <= 0 || bx * cx + by * cy <= 0;
    }

    private static void capsule(boolean[] out, Grid g, double ax, double ay, double bx, double by, double r) {
        int i0 = Math.max(0, g.col(Math.min(ax, bx) - r));
        int i1 = Math.min(g.w - 1, g.col(Math.max(ax, bx) + r));
        int j0 = Math.max(0, g.row(Math.min(ay, by) - r));
        int j1 = Math.min(g.h - 1, g.row(Math.max(ay, by) + r));
        double r2 = r * r;
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                if (stick.geom.Geo.distSqToSegment(g.cx(i), g.cy(j), ax, ay, bx, by) <= r2) {
                    out[j * g.w + i] = true;
                }
            }
        }
    }

    // ------------------------------------------------------------------ Bilder

    /**
     * Zwei Ansichten nebeneinander: links der Faden in Stickreihenfolge übereinander
     * gemalt (was man später sieht — verdeckte Verbindungen verschwinden unter späteren
     * Reihen), rechts dieselben Reihen blass mit allen Verbindungen obenauf (magenta).
     */
    static void render(String name, StitchPath p, Grid g, boolean[] mask, double scale) {
        render(name, p, g, mask, scale, null);
    }

    /** Wie oben, aber nur der Ausschnitt {x0, y0, x1, y1} (mm) oder alles bei {@code null}. */
    static void render(String name, StitchPath p, Grid full, boolean[] fullMask, double scale, double[] crop) {
        Grid g = full;
        boolean[] mask = fullMask;
        if (crop != null) {
            int i0 = Math.max(0, full.col(crop[0]));
            int j0 = Math.max(0, full.row(crop[1]));
            int i1 = Math.min(full.w, full.col(crop[2]) + 1);
            int j1 = Math.min(full.h, full.row(crop[3]) + 1);
            g = full.crop(i0, j0, i1 - i0, j1 - j0);
            mask = new boolean[g.size()];
            for (int j = 0; j < g.h; j++) {
                for (int i = 0; i < g.w; i++) {
                    mask[j * g.w + i] = fullMask[(j0 + j) * full.w + i0 + i];
                }
            }
        }
        int w = (int) Math.ceil(g.widthMm() * scale);
        int h = (int) Math.ceil(g.heightMm() * scale);
        BufferedImage img = new BufferedImage(2 * w + 10, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gr = img.createGraphics();
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.setColor(new Color(0xF4F1EA));
        gr.fillRect(0, 0, img.getWidth(), h);
        for (int panel = 0; panel < 2; panel++) {
            int ox = panel * (w + 10);
            gr.setColor(new Color(0xD9D2C0));
            for (int j = 0; j < g.h; j++) {
                for (int i = 0; i < g.w; i++) {
                    if (mask[j * g.w + i]) {
                        gr.fillRect(ox + (int) ((g.cx(i) - g.x0 - 0.05) * scale),
                                (int) ((g.cy(j) - g.y0 - 0.05) * scale),
                                (int) Math.ceil(0.1 * scale), (int) Math.ceil(0.1 * scale));
                    }
                }
            }
            BasicStroke thread = new BasicStroke((float) (0.4 * scale), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
            BasicStroke thin = new BasicStroke((float) Math.max(1, 0.15 * scale), BasicStroke.CAP_ROUND,
                    BasicStroke.JOIN_ROUND);
            for (int pass = 0; pass < (panel == 0 ? 1 : 2); pass++) {
                for (int i = 1; i < p.size(); i++) {
                    byte k = p.kind(i);
                    boolean conn = Kind.isConnector(k);
                    if (panel == 1 && (pass == 0) == conn) {
                        continue;
                    }
                    gr.setColor(color(k, panel == 1 && !conn));
                    gr.setStroke(panel == 1 && conn ? thin : thread);
                    gr.draw(new Line2D.Double(ox + (p.x(i - 1) - g.x0) * scale, (p.y(i - 1) - g.y0) * scale,
                            ox + (p.x(i) - g.x0) * scale, (p.y(i) - g.y0) * scale));
                }
            }
            if (panel == 1 && p.size() > 0) {
                gr.setColor(new Color(0x00A000));
                double r = 0.8 * scale;
                gr.fill(new java.awt.geom.Ellipse2D.Double(ox + (p.x(0) - g.x0) * scale - r,
                        (p.y(0) - g.y0) * scale - r, 2 * r, 2 * r));
                gr.setColor(new Color(0xD00000));
                int n = p.size() - 1;
                gr.fill(new java.awt.geom.Ellipse2D.Double(ox + (p.x(n) - g.x0) * scale - r,
                        (p.y(n) - g.y0) * scale - r, 2 * r, 2 * r));
            }
        }
        gr.dispose();
        try {
            new File(PNG_DIR).mkdirs();
            ImageIO.write(img, "png", new File(PNG_DIR, name + ".png"));
        } catch (IOException e) {
            throw new IllegalStateException("PNG nicht geschrieben: " + e.getMessage(), e);
        }
    }

    /**
     * Stickreihenfolge sichtbar: Faden nach Zeit eingefärbt (blau → grün → gelb → rot),
     * Verbindungen schwarz und dünn obenauf.
     */
    static void timeline(String name, StitchPath p, Grid g, double scale) {
        int w = (int) Math.ceil(g.widthMm() * scale);
        int h = (int) Math.ceil(g.heightMm() * scale);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gr = img.createGraphics();
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.setColor(Color.WHITE);
        gr.fillRect(0, 0, w, h);
        BasicStroke thread = new BasicStroke((float) (0.4 * scale), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        BasicStroke thin = new BasicStroke((float) Math.max(1.5, 0.12 * scale));
        int n = Math.max(1, p.size() - 1);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 1; i < p.size(); i++) {
                boolean conn = Kind.isConnector(p.kind(i));
                if (conn != (pass == 1)) {
                    continue;
                }
                gr.setColor(conn ? Color.BLACK : Color.getHSBColor(0.66f * (1 - (float) i / n), 0.85f, 0.9f));
                gr.setStroke(conn ? thin : thread);
                gr.draw(new Line2D.Double((p.x(i - 1) - g.x0) * scale, (p.y(i - 1) - g.y0) * scale,
                        (p.x(i) - g.x0) * scale, (p.y(i) - g.y0) * scale));
            }
        }
        gr.dispose();
        try {
            new File(PNG_DIR).mkdirs();
            ImageIO.write(img, "png", new File(PNG_DIR, name + ".png"));
        } catch (IOException e) {
            throw new IllegalStateException("PNG nicht geschrieben: " + e.getMessage(), e);
        }
    }

    /**
     * Wie gestickt ({@link PngRenderer}: Faden mit Rand und Glanz in Stickreihenfolge),
     * optional nur der Ausschnitt {x0, y0, x1, y1} (mm); mit {@code highlight} liegen
     * die Verbindungen grell obenauf.
     */
    static void realistic(String name, StitchPath p, int rgb, double ppm, double[] crop, boolean highlight) {
        StitchList sl = new StitchList();
        boolean prevIn = false;
        for (int i = 0; i < p.size(); i++) {
            boolean in = crop == null || (p.x(i) >= crop[0] && p.x(i) <= crop[2] && p.y(i) >= crop[1]
                    && p.y(i) <= crop[3]);
            if (in) {
                sl.add(prevIn ? StitchList.STITCH : StitchList.JUMP, p.x(i), p.y(i), p.kind(i), 0);
            }
            prevIn = in;
        }
        Plan plan = new Plan(sl, List.of(new Plan.Thread(rgb, "Test", 0)));
        RenderOptions o = RenderOptions.defaults();
        o.highlightConnectors = highlight;
        o.marginMm = 0.5;
        try {
            new File(PNG_DIR).mkdirs();
            ImageIO.write(PngRenderer.render(plan, ppm, o), "png", new File(PNG_DIR, name + ".png"));
        } catch (IOException e) {
            throw new IllegalStateException("PNG nicht geschrieben: " + e.getMessage(), e);
        }
    }

    private static Color color(byte kind, boolean faded) {
        Color c = switch (kind) {
            case Kind.FILL -> new Color(0x2B4C7E);
            case Kind.UNDERLAY -> new Color(0x2E8B57);
            case Kind.TRAVEL -> new Color(0xE000E0);
            case Kind.BRIDGE -> new Color(0xFF8C00);
            default -> new Color(0x606060);
        };
        if (!faded) {
            return c;
        }
        return new Color((c.getRed() + 2 * 230) / 3, (c.getGreen() + 2 * 230) / 3, (c.getBlue() + 2 * 230) / 3);
    }
}
