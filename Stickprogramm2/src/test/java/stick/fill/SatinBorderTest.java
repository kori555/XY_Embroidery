package stick.fill;

import stick.testkit.TestFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Satinrand: Band der Breite outlineWidthMm innen am Rand — Deckung des Bandes,
 * Maschinengrenze, Kurzstiche, Lage der Schienen, Löcher und die Flächen des Logos.
 */
public class SatinBorderTest {

    private static final Grid GRID = new Grid(600, 500, SatinKit.PPM);

    private static Map<String, SatinKit.Shape> shapes() {
        Map<String, SatinKit.Shape> m = new LinkedHashMap<>();
        m.put("scheibe", (x, y) -> Math.hypot(x - 30, y - 25) <= 18);
        m.put("rechteck", SatinKit.rect(8, 8, 52, 42));
        m.put("dreieck", (x, y) -> y <= 44 && y >= 6 + Math.abs(x - 30) * 1.8);
        m.put("ring", (x, y) -> {
            double r = Math.hypot(x - 30, y - 25);
            return r <= 20 && r >= 8;
        });
        m.put("schmal", SatinKit.rect(8, 22, 52, 24.5));
        return m;
    }

    public void testBandGates() {
        for (double w : new double[]{1.0, 1.5, 3.0}) {
            for (Map.Entry<String, SatinKit.Shape> e : shapes().entrySet()) {
                SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(e.getValue(), GRID), GRID);
                LayerStyle st = new LayerStyle();
                st.outlineWidthMm = w;
                StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, null, null);
                SatinKit.Metrics m = SatinKit.measure(p, sc, SatinImageProbe.band(sc, w));
                String what = e.getKey() + " " + w + " mm: " + m;
                Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, "Tschebyschew " + what);
                Check.atLeast(0.98, m.coverage, "Deckung des Bandes " + what);
                Check.equal(0, m.shortStitches, "Kurzstiche " + what);
                Check.near(0.4, m.spacingMedian, 0.03, "Schienenabstand " + what);
            }
        }
    }

    /** Außenschiene knapp innen am Rand, Innenschiene bei der Bandbreite (Rechteckmitte). */
    public void testRailsOnBandEdges() {
        SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(SatinKit.rect(8, 8, 52, 42), GRID), GRID);
        LayerStyle st = new LayerStyle();
        st.outlineWidthMm = 2;
        StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, null, null);
        double outer = 0;
        double inner = Double.MAX_VALUE;
        int n = 0;
        for (int i = 0; i < p.size(); i++) {
            // Nur die obere Kante fern der Ecken.
            if (p.kind(i) == Kind.SATIN && p.x(i) > 15 && p.x(i) < 45 && p.y(i) < 12) {
                outer = Math.max(outer, 8 - p.y(i));
                inner = Math.min(inner, 8 - p.y(i));
                n++;
            }
        }
        Check.atLeast(100, n, "Einstiche an der Oberkante");
        Check.atMost(0.15, outer, "Außenschiene höchstens Zugausgleich außerhalb");
        Check.atMost(-1.9, inner, "Innenschiene bei der Bandbreite");
        Check.atLeast(-2.25, inner, "Innenschiene nicht tiefer als Band + Zugausgleich");
    }

    /** Mit Unterlage läuft zuerst ein Mittellauf um jedes Band, verdeckt vom Satin. */
    public void testCentreWalkHidden() {
        SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(shapes().get("ring"), GRID), GRID);
        LayerStyle st = new LayerStyle();
        st.underlay = UnderlayType.EDGE;
        double[] start = {30, 11};
        StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, start, null);
        Check.near(0, Geo.dist(p.x(0), p.y(0), start[0], start[1]), 1e-9, "erster Punkt = Start");
        SatinKit.Metrics m = SatinKit.measure(p, sc, SatinImageProbe.band(sc, st.outlineWidthMm));
        Check.atLeast(2 * Math.PI * 8, p.length(Kind.TRAVEL), "Mittellauf um beide Ränder");
        // Nur der Weg zwischen den beiden Rändern bleibt sichtbar (hier ohne Füllung darunter).
        Check.atMost(14, m.timeClass[1] + m.timeClass[2], "sichtbare Verbindung " + m);
    }

    /** Schmaler als zwei Bänder: Die Bänder beider Seiten treffen sich am Grat und decken alles. */
    public void testNarrowerThanTwoBands() {
        SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(SatinKit.stroke(0.8, Polyline.of(10, 25, 50, 25)),
                GRID), GRID);
        LayerStyle st = new LayerStyle();
        st.outlineWidthMm = 2;
        StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, null, null);
        SatinKit.Metrics m = SatinKit.measure(p, sc, null);
        Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, "Tschebyschew " + m);
        Check.atLeast(0.98, m.coverage, "ganzer Strich gedeckt " + m);
        Check.equal(0, m.shortStitches, "Kurzstiche " + m);
    }

    /** Die vier Flächen des Logos bei 100 mm mit 1,5-mm-Rand. */
    public void testLogoLayers() throws Exception {
        Path file = TestFiles.sample("logo.png");
        if (!Files.exists(file)) {
            System.out.println("  (logo.png fehlt — übersprungen)");
            return;
        }
        Settings s = new Settings();
        s.widthMm = 100;
        Analysis an = Analyzer.analyze(ImageLoader.load(file), s, Cancel.NEVER, Progress.NONE);
        LabelMap lm = an.labels;
        int[] rgb = new int[lm.count()];
        for (int l = 0; l < rgb.length; l++) {
            rgb[l] = lm.rgb(l);
        }
        for (int l = 0; l < lm.count(); l++) {
            boolean[] mask = lm.mask(l);
            Labeling lab = Labeling.of(mask, lm.w, lm.h, true);
            SatinKit.Scene sc = new SatinKit.Scene(mask, lm.grid, lm.labels.clone(), lm.count(), l, rgb,
                    SatinKit.largest(lab));
            LayerStyle st = new LayerStyle();
            st.outlineWidthMm = 1.5;
            long t0 = System.nanoTime();
            StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, null, null);
            SatinKit.Metrics m = SatinKit.measure(p, sc, SatinImageProbe.band(sc, 1.5));
            m.millis = (System.nanoTime() - t0) / 1_000_000;
            System.out.println("  Logo Ebene " + l + ": " + m);
            Check.atMost(sc.ctx.maxStepMm() + 1e-9, m.maxCheb, "Tschebyschew Ebene " + l);
            Check.atLeast(0.99, m.coverage, "Deckung Ebene " + l);
            Check.equal(0, m.shortStitches, "Kurzstiche Ebene " + l);
        }
    }

    /**
     * Spitze V-Formen in schmalen Flächen: Die Mittellinie liegt tiefer als w/2; Eckfenster
     * und Gehrung nach der vollen Breite stachen 0,45–0,64 mm über die Spitze hinaus.
     */
    public void testSharpTipsStayInside() {
        double[][] cases = {{4, 30, 5, 0.2}, {6, 45, 8, 0.3}, {4, 30, 2, 0.2}};
        for (double[] c : cases) {
            double a = Math.toRadians(c[1]);
            double b = a - Math.atan2(20, 30);
            Polyline v = Polyline.of(10, 40, 30, 10, 30 + 25 * Math.sin(b), 10 + 25 * Math.cos(b));
            SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(SatinKit.stroke(c[0], v), GRID), GRID);
            LayerStyle st = new LayerStyle();
            st.outlineWidthMm = c[2];
            st.pullCompMm = c[3];
            StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, null, null);
            double worst = 0;
            for (int i = 0; i < p.size(); i++) {
                if (p.kind(i) == Kind.SATIN) {
                    worst = Math.max(worst, -sc.region.sdfAt(p.x(i), p.y(i)));
                }
            }
            Check.atMost(0.25, worst, "V " + c[0] + " mm / " + c[1] + "° Rand " + c[2] + " mm: Einstich außerhalb");
        }
    }

    /**
     * Breite Fläche mit angehängten Haarlinien: Der Median (und damit die Tiefe der
     * Mittellinie) sinkt, das Band muss auf der Scheibe trotzdem die volle Breite erreichen.
     */
    public void testFullWidthBesideHairLines() {
        for (int lines : new int[]{0, 2}) {
            SatinKit.Shape[] parts = new SatinKit.Shape[1 + lines];
            parts[0] = (x, y) -> Math.hypot(x - 20, y - 25) <= 10;
            for (int k = 0; k < lines; k++) {
                double yy = 5 + 40.0 * k / Math.max(1, lines - 1);
                parts[1 + k] = SatinKit.stroke(0.6, Polyline.of(20, 25, 58, yy));
            }
            SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(SatinKit.union(parts), GRID), GRID);
            for (double w : new double[]{1.5, 3.0}) {
                LayerStyle st = new LayerStyle();
                st.outlineWidthMm = w;
                StitchPath p = new SatinBorder().generate(sc.region, st, sc.ctx, null, null);
                double deepest = 0;
                for (int i = 0; i < p.size(); i++) {
                    if (p.kind(i) == Kind.SATIN && p.x(i) < 15) {
                        deepest = Math.max(deepest, sc.region.sdfAt(p.x(i), p.y(i)));
                    }
                }
                Check.atLeast(w - 0.05, deepest, lines + " Haarlinien, Rand " + w + " mm: Tiefe des Bandes");
            }
        }
    }
}
