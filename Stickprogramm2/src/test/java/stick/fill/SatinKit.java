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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;

import stick.geom.Geo;
import stick.geom.Polyline;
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
 * Prüfformen, Umgebung, Messungen und Bilder für die Satin-Tests (kein Test).
 */
final class SatinKit {

    static final double PPM = 10;
    /** Ein Flächenpixel gilt als gedeckt, wenn Satinfaden so nah liegt (SPEC B). */
    static final double COVER_MM = 0.25;
    static final String PNG_DIR = TestFiles.debugDir("satin.png", "satin").toString();

    private SatinKit() {
    }

    /** Form in mm-Koordinaten. */
    @FunctionalInterface
    interface Shape {
        boolean in(double x, double y);
    }

    /** Strich der Breite w entlang eines Linienzugs (runde Enden). */
    static Shape stroke(double w, Polyline p) {
        double r2 = 0.25 * w * w;
        return (x, y) -> {
            for (int i = 1; i < p.size(); i++) {
                if (Geo.distSqToSegment(x, y, p.x(i - 1), p.y(i - 1), p.x(i), p.y(i)) <= r2) {
                    return true;
                }
            }
            return p.size() == 1 && Geo.dist(x, y, p.x(0), p.y(0)) <= 0.5 * w;
        };
    }

    /** Kreisbogen um (cx, cy) mit Radius r von a0 bis a1 (Grad, im Uhrzeigersinn auf dem Bildschirm). */
    static Polyline arc(double cx, double cy, double r, double a0, double a1) {
        int n = Math.max(8, (int) Math.ceil(Math.abs(a1 - a0) / 2));
        Polyline p = new Polyline(n + 1);
        for (int i = 0; i <= n; i++) {
            double a = Math.toRadians(a0 + (a1 - a0) * i / n);
            p.add(cx + r * Math.cos(a), cy + r * Math.sin(a));
        }
        return p;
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

    /** Die Strichformen der SPEC in Breite w auf 60 × 50 mm. */
    static Map<String, Shape> strokes(double w) {
        Map<String, Shape> m = new LinkedHashMap<>();
        m.put("gerade", stroke(w, Polyline.of(8, 25, 52, 25)));
        m.put("gerade-schraeg", stroke(w, Polyline.of(10, 42, 50, 10)));
        m.put("rechteck", rect(8, 25 - 0.5 * w, 52, 25 + 0.5 * w));
        m.put("bogen", stroke(w, arc(30, 40, 20, 190, 350)));
        Polyline wave = new Polyline(89);
        for (int i = 0; i <= 88; i++) {
            double x = 8 + 0.5 * i;
            wave.add(x, 25 + 12 * Math.sin(Math.PI * (x - 8) / 22));
        }
        m.put("s-kurve", stroke(w, wave));
        m.put("y", union(stroke(w, Polyline.of(30, 26, 30, 6)), stroke(w, Polyline.of(30, 26, 13, 44)),
                stroke(w, Polyline.of(30, 26, 47, 44))));
        m.put("plus", union(stroke(w, Polyline.of(8, 25, 52, 25)), stroke(w, Polyline.of(30, 4, 30, 46))));
        m.put("A", union(stroke(w, Polyline.of(14, 46, 30, 5, 46, 46)), stroke(w, Polyline.of(20, 32, 40, 32))));
        m.put("S", stroke(w, letterS()));
        m.put("ring", union((x, y) -> {
            double r = Math.hypot(x - 30, y - 25);
            return r >= 15 - 0.5 * w && r <= 15 + 0.5 * w;
        }));
        return m;
    }

    /** Ein Buchstabe S aus zwei Dreiviertelbögen. */
    static Polyline letterS() {
        Polyline p = arc(30, 16, 10, -30, -270);
        p.addAll(arc(30, 36, 10, -90, 150), true);
        return p;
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
        final int[] owner;
        final int layers;
        final int layer;
        final int[] rgb;
        final Machine machine = new Machine();
        final FillContext ctx;

        Scene(boolean[] layerMask, Grid grid) {
            this(layerMask, grid, owners(layerMask), 1, 0, new int[]{0x2040A0}, -1);
        }

        /**
         * @param owner     Eigentümer je Pixel (Ebene oder −1)
         * @param component Komponente der Ebenenmaske, −1 = größte
         */
        Scene(boolean[] layerMask, Grid grid, int[] owner, int layers, int layer, int[] rgb, int component) {
            this.grid = grid;
            this.owner = owner;
            this.layers = layers;
            this.layer = layer;
            this.rgb = rgb;
            Labeling lab = Labeling.of(layerMask, grid.w, grid.h, true);
            int c = component >= 0 ? component : largest(lab);
            this.region = Region.of(layer, c, layerMask, grid, lab, c);
            this.mask = new boolean[grid.size()];
            for (int p = 0; p < mask.length; p++) {
                mask[p] = layerMask[p] && lab.labels[p] == c;
            }
            this.cost = newCost();
            this.ctx = new FillContext(machine, cost, new Travel(cost, machine), Cancel.NEVER, layer);
        }

        CostGrid newCost() {
            CostGrid cg = new CostGrid(grid, owner, layers, 0.25);
            for (int l = 0; l < layers; l++) {
                cg.setLayerInfo(l, l, true, rgb[l]);
            }
            cg.setCurrent(layer);
            return cg;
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

    // ------------------------------------------------------------------ Messen

    /** Messwerte eines Pfads. */
    static final class Metrics {
        int points;
        double threadMm;
        double satinMm;
        double travelMm;
        /** Verbindungsfaden nach Kostenraster zur Stichzeit: {verdeckt, obenauf, blank}. */
        final double[] costClass = new double[3];
        /** Verbindungsfaden nach Zeitraster (später Satin darüber?): {verdeckt, obenauf, blank}. */
        final double[] timeClass = new double[3];
        double maxCheb;
        int shortStitches;
        double coverage;
        /** Median und 90-%-Quantil des Abstands aufeinanderfolgender Einstiche derselben Schiene. */
        double spacingMedian;
        double spacing90;
        long millis;

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "Punkte %d, Faden %.0f (Satin %.0f) mm, Verb. %.1f mm"
                            + " [Kosten %.1f/%.1f/%.1f, Zeit %.1f/%.1f/%.1f], Tscheb. %.2f, kurz %d,"
                            + " Deckung %.2f %%, Abstand %.3f/%.3f, %d ms",
                    points, threadMm, satinMm, travelMm, costClass[0], costClass[1], costClass[2],
                    timeClass[0], timeClass[1], timeClass[2], maxCheb, shortStitches, 100 * coverage,
                    spacingMedian, spacing90, millis);
        }
    }

    /**
     * @param cover Pixel, deren Deckung zählt (null = Maske der Fläche = Satinsäule;
     *              sonst Satinrand: nur die Außenschiene liegt am Rand)
     */
    static Metrics measure(StitchPath p, Scene sc, boolean[] cover) {
        Metrics m = new Metrics();
        m.points = p.size();
        m.threadMm = p.length();
        m.satinMm = p.length(Kind.SATIN);
        double min = sc.machine.minStitchMm;
        for (int i = 1; i < p.size(); i++) {
            double c = Geo.cheb(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
            m.maxCheb = Math.max(m.maxCheb, c);
            double len = Geo.dist(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
            if (len < min - 1e-9) {
                m.shortStitches++;
            }
            if (Kind.isConnector(p.kind(i))) {
                m.travelMm += len;
            }
        }
        replayCost(p, sc, m);
        timeRaster(p, sc, cover != null ? cover : sc.mask, m);
        spacing(p, sc, m, cover != null);
        return m;
    }

    /** Spielt den Pfad auf einem frischen Kostenraster nach: Verbindungen vor dem Markieren klassifizieren. */
    private static void replayCost(StitchPath p, Scene sc, Metrics m) {
        CostGrid cg = sc.newCost();
        for (int i = 1; i < p.size(); i++) {
            Polyline seg = Polyline.of(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i));
            byte k = p.kind(i);
            if (Kind.isConnector(k)) {
                double[] c = cg.classify(seg);
                m.costClass[0] += c[0];
                m.costClass[1] += c[1];
                m.costClass[2] += c[2];
            } else if (k == Kind.SATIN || k == Kind.FILL || k == Kind.RUN) {
                cg.markSewn(seg, 0.4);
            }
        }
    }

    /**
     * Zeitraster: je Pixel der erste und letzte Satinstich, der es deckt. Ein
     * Verbindungsstück ist verdeckt, wenn später Satin darüberliegt, obenauf, wenn nur
     * früherer Satin darunter liegt, sonst blank. Außerdem die Deckung der Fläche.
     */
    private static void timeRaster(StitchPath p, Scene sc, boolean[] cover, Metrics m) {
        Grid g = sc.grid;
        int[] last = new int[g.size()];
        java.util.Arrays.fill(last, -1);
        double r = COVER_MM;
        for (int i = 1; i < p.size(); i++) {
            if (p.kind(i) != Kind.SATIN) {
                continue;
            }
            double ax = p.x(i - 1);
            double ay = p.y(i - 1);
            double bx = p.x(i);
            double by = p.y(i);
            int i0 = Math.max(0, g.col(Math.min(ax, bx) - r));
            int i1 = Math.min(g.w - 1, g.col(Math.max(ax, bx) + r));
            int j0 = Math.max(0, g.row(Math.min(ay, by) - r));
            int j1 = Math.min(g.h - 1, g.row(Math.max(ay, by) + r));
            for (int j = j0; j <= j1; j++) {
                for (int q = i0; q <= i1; q++) {
                    if (Geo.distSqToSegment(g.cx(q), g.cy(j), ax, ay, bx, by) <= r * r) {
                        last[j * g.w + q] = i;
                    }
                }
            }
        }
        int total = 0;
        int covered = 0;
        for (int k = 0; k < cover.length; k++) {
            if (cover[k]) {
                total++;
                if (last[k] >= 0) {
                    covered++;
                }
            }
        }
        m.coverage = total == 0 ? 1 : (double) covered / total;
        if (System.getProperty("satin.holes") != null) {
            boolean[] hole = new boolean[cover.length];
            for (int k = 0; k < cover.length; k++) {
                hole[k] = cover[k] && last[k] < 0;
            }
            Labeling lab = Labeling.of(hole, g.w, g.h, true);
            for (int c = 0; c < lab.count; c++) {
                double area = lab.area[c] / (g.ppm * g.ppm);
                if (area >= 0.2) {
                    System.out.printf(Locale.ROOT, "  Lücke %.2f mm² bei (%.1f, %.1f)%n", area,
                            g.cx((lab.minX[c] + lab.maxX[c]) / 2), g.cy((lab.minY[c] + lab.maxY[c]) / 2));
                }
            }
        }
        for (int i = 1; i < p.size(); i++) {
            if (!Kind.isConnector(p.kind(i))) {
                continue;
            }
            double ax = p.x(i - 1);
            double ay = p.y(i - 1);
            double len = Geo.dist(ax, ay, p.x(i), p.y(i));
            int n = Math.max(1, (int) Math.ceil(len / 0.05));
            for (int k = 0; k < n; k++) {
                double t = (k + 0.5) / n;
                int ci = g.col(ax + t * (p.x(i) - ax));
                int cj = g.row(ay + t * (p.y(i) - ay));
                int cls = 2;
                if (g.inside(ci, cj)) {
                    int l = last[cj * g.w + ci];
                    cls = l > i ? 0 : l >= 0 ? 1 : 2;
                }
                m.timeClass[cls] += len / n;
                if (cls > 0 && System.getProperty("satin.visible") != null && k == 0) {
                    System.out.printf(Locale.ROOT, "  sichtbar %s bei (%.2f, %.2f), Punkt %d, Stich %.2f mm%n",
                            cls == 1 ? "obenauf" : "blank", p.x(i), p.y(i), i, len);
                }
            }
        }
    }

    /**
     * Schienenabstand der schneller laufenden (äußeren) Schiene: Gezählt werden nur
     * Einstiche am Flächenrand (höchstens 0,3 mm entfernt, also keine Teilungspunkte).
     * Säule: Die Randpunkte wechseln Seite um Seite, je Sprossenpaar zählt der größere
     * der beiden Abstände auf derselben Seite. Satinrand ({@code oneRail}): nur die
     * Außenschiene liegt am Rand, aufeinanderfolgende Randpunkte sind Nachbarn.
     * Sprünge über 1,5 mm (Wechsel zwischen Säulen) zählen nicht.
     */
    private static void spacing(StitchPath p, Scene sc, Metrics m, boolean oneRail) {
        List<double[]> rail = new ArrayList<>();
        List<Double> d = new ArrayList<>();
        for (int i = 0; i < p.size(); i++) {
            if (p.kind(i) != Kind.SATIN) {
                rail.clear();
                continue;
            }
            if (Math.abs(sc.region.sdfAt(p.x(i), p.y(i))) > 0.3) {
                continue;
            }
            rail.add(new double[]{p.x(i), p.y(i)});
            int n = rail.size();
            double gap;
            if (oneRail) {
                gap = n >= 2 ? dist(rail.get(n - 2), rail.get(n - 1)) : -1;
            } else {
                gap = n >= 4 ? Math.max(dist(rail.get(n - 4), rail.get(n - 2)), dist(rail.get(n - 3), rail.get(n - 1)))
                        : -1;
            }
            if (gap >= 0 && gap < 1.5) {
                d.add(gap);
            }
        }
        if (d.isEmpty()) {
            return;
        }
        d.sort(null);
        m.spacingMedian = d.get(d.size() / 2);
        m.spacing90 = d.get((int) (0.9 * (d.size() - 1)));
    }

    private static double dist(double[] a, double[] b) {
        return Geo.dist(a[0], a[1], b[0], b[1]);
    }

    // ------------------------------------------------------------------- Bilder

    /**
     * Arbeitsbild: Fläche hellgrau, Faden als dünne Linien nach Art (Satin dunkelblau,
     * Verbindung magenta, Brücke orange), Einstiche als Punkte.
     */
    static void renderDebug(StitchPath p, Scene sc, String name, double pxPerMm, double[] crop) {
        renderDebug(p, sc, name, pxPerMm, crop, null);
    }

    /** Wie oben, zusätzlich {@code overlay} (etwa das Skelettnetz) grün. */
    static void renderDebug(StitchPath p, Scene sc, String name, double pxPerMm, double[] crop,
                            List<Polyline> overlay) {
        Grid g = sc.grid;
        double x0 = crop != null ? crop[0] : g.x0;
        double y0 = crop != null ? crop[1] : g.y0;
        double x1 = crop != null ? crop[2] : g.x0 + g.widthMm();
        double y1 = crop != null ? crop[3] : g.y0 + g.heightMm();
        int w = (int) Math.ceil((x1 - x0) * pxPerMm);
        int h = (int) Math.ceil((y1 - y0) * pxPerMm);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D gr = img.createGraphics();
        gr.setColor(Color.WHITE);
        gr.fillRect(0, 0, w, h);
        gr.setColor(new Color(0xD8D8D8));
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (sc.mask[j * g.w + i]) {
                    int px = (int) Math.floor((g.x0 + i / g.ppm - x0) * pxPerMm);
                    int py = (int) Math.floor((g.y0 + j / g.ppm - y0) * pxPerMm);
                    int s = (int) Math.ceil(pxPerMm / g.ppm);
                    gr.fillRect(px, py, s, s);
                }
            }
        }
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        gr.setStroke(new BasicStroke((float) Math.max(1.0, pxPerMm * 0.06)));
        for (int i = 1; i < p.size(); i++) {
            gr.setColor(color(p.kind(i)));
            gr.draw(new Line2D.Double((p.x(i - 1) - x0) * pxPerMm, (p.y(i - 1) - y0) * pxPerMm,
                    (p.x(i) - x0) * pxPerMm, (p.y(i) - y0) * pxPerMm));
        }
        if (pxPerMm >= 15) {
            gr.setColor(new Color(0x202020));
            double r = Math.max(1.0, pxPerMm * 0.05);
            for (int i = 0; i < p.size(); i++) {
                gr.fill(new java.awt.geom.Ellipse2D.Double((p.x(i) - x0) * pxPerMm - r,
                        (p.y(i) - y0) * pxPerMm - r, 2 * r, 2 * r));
            }
        }
        if (overlay != null) {
            gr.setColor(new Color(0x00B050));
            gr.setStroke(new BasicStroke((float) Math.max(1.0, pxPerMm * 0.04)));
            for (Polyline q : overlay) {
                for (int i = 1; i < q.size(); i++) {
                    gr.draw(new Line2D.Double((q.x(i - 1) - x0) * pxPerMm, (q.y(i - 1) - y0) * pxPerMm,
                            (q.x(i) - x0) * pxPerMm, (q.y(i) - y0) * pxPerMm));
                }
                gr.fill(new java.awt.geom.Ellipse2D.Double((q.x(0) - x0) * pxPerMm - 4, (q.y(0) - y0) * pxPerMm - 4, 8, 8));
                gr.fill(new java.awt.geom.Ellipse2D.Double((q.lastX() - x0) * pxPerMm - 4, (q.lastY() - y0) * pxPerMm - 4, 8, 8));
            }
        }
        if (!p.isEmpty()) {
            gr.setColor(new Color(0x00A000));
            gr.fillOval((int) ((p.x(0) - x0) * pxPerMm) - 5, (int) ((p.y(0) - y0) * pxPerMm) - 5, 10, 10);
            gr.setColor(new Color(0xD00000));
            gr.fillOval((int) ((p.lastX() - x0) * pxPerMm) - 5, (int) ((p.lastY() - y0) * pxPerMm) - 5, 10, 10);
        }
        gr.dispose();
        write(img, name + ".png");
    }

    private static Color color(byte kind) {
        return switch (kind) {
            case Kind.SATIN -> new Color(0x1A2E8C);
            case Kind.TRAVEL -> new Color(0xE6007E);
            case Kind.BRIDGE -> new Color(0xFF8C00);
            case Kind.TIE -> new Color(0x00A000);
            default -> new Color(0x606060);
        };
    }

    /** Wie gestickt ({@link PngRenderer}): Garnfarbe, Fadenbreite, Verbindungen hervorgehoben. */
    static void renderThread(StitchPath p, int rgb, String name, double pxPerMm) {
        renderThread(p, rgb, name, pxPerMm, null, true);
    }

    /**
     * @param crop       {x0, y0, x1, y1} in mm oder null
     * @param connectors Verbindungen magenta darüberzeichnen
     */
    static void renderThread(StitchPath p, int rgb, String name, double pxPerMm, double[] crop, boolean connectors) {
        StitchList s = new StitchList();
        boolean gap = false;
        for (int i = 0; i < p.size(); i++) {
            // Bei einem Ausschnitt nur Stiche in dessen Nähe; Lücken werden Sprünge.
            boolean near = crop == null || near(p, i, crop) || (i + 1 < p.size() && near(p, i + 1, crop));
            if (!near) {
                gap = true;
                continue;
            }
            s.add(gap && s.size() > 0 ? StitchList.JUMP : StitchList.STITCH, p.x(i), p.y(i), p.kind(i), 0);
            gap = false;
        }
        Plan plan = new Plan(s, List.of(new Plan.Thread(rgb, "Satin", 0)));
        RenderOptions o = RenderOptions.defaults();
        o.highlightConnectors = connectors;
        BufferedImage img = PngRenderer.render(plan, pxPerMm, o);
        if (crop != null) {
            double[] b = s.bounds();
            int x0 = (int) Math.max(0, (crop[0] - b[0] + o.marginMm) * pxPerMm);
            int y0 = (int) Math.max(0, (crop[1] - b[1] + o.marginMm) * pxPerMm);
            int x1 = (int) Math.min(img.getWidth(), (crop[2] - b[0] + o.marginMm) * pxPerMm);
            int y1 = (int) Math.min(img.getHeight(), (crop[3] - b[1] + o.marginMm) * pxPerMm);
            if (x1 > x0 && y1 > y0) {
                img = img.getSubimage(x0, y0, x1 - x0, y1 - y0);
            }
        }
        write(img, name + ".png");
    }

    private static boolean near(StitchPath p, int i, double[] crop) {
        double m = 2;
        return p.x(i) >= crop[0] - m && p.x(i) <= crop[2] + m && p.y(i) >= crop[1] - m && p.y(i) <= crop[3] + m;
    }

    private static void write(BufferedImage img, String file) {
        try {
            File dir = new File(PNG_DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("Ordner " + dir + " fehlt");
            }
            ImageIO.write(img, "png", new File(dir, file));
        } catch (IOException e) {
            throw new IllegalStateException("Bild " + file + " nicht geschrieben: " + e.getMessage(), e);
        }
    }
}
