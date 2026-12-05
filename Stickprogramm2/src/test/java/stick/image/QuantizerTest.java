package stick.image;

import stick.settings.ColorMode;
import stick.settings.Settings;
import stick.testkit.Check;

import java.awt.Polygon;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;

public class QuantizerTest {

    /** Kantenglättung zwischen zwei Farben (und zum Grund) wird keine eigene Farbe. */
    public void testAntiAliasRampResolved() {
        BufferedImage img = ImageFixtures.canvas(400, 300, 0xFFFFFFFF);
        ImageFixtures.fill(img, new Rectangle2D.Double(20, 20, 360, 260), 0xFFD02020);
        ImageFixtures.fill(img, new Polygon(new int[]{40, 360, 360}, new int[]{260, 40, 260}, 3), 0xFF2040D0);
        Settings s = ImageFixtures.settings(100);
        s.colorMode = ColorMode.MULTI;
        s.colorCount = 4;
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(2, a.labels.count(), "rot und blau, keine Zwischenfarbe");
        Check.equal(0, a.cleanup.seams, "keine Säume übrig");
    }

    /**
     * Dünne helle Linien auf dunklem Stoff, deren Farbe zufällig zwischen Stoff und einem hellen
     * Fleck liegt, sind Motiv — kein Übergang (sie grenzen nicht an den hellen Fleck).
     */
    public void testThinLinesBetweenGroundAndHighlightSurvive() {
        int ground = 0xFF213146;
        int beige = 0xFFE6D5C0;
        int line = 0xFF000000 | mid(ground, beige);
        double[] t = new double[1];
        Check.atMost(Quantizer.RAMP, ColorUtil.segDist(ColorUtil.lab(line & 0xFFFFFF), 0,
                ColorUtil.lab(ground & 0xFFFFFF), 0, ColorUtil.lab(beige & 0xFFFFFF), 0, t),
                "Voraussetzung: Linienfarbe liegt auf der Strecke");
        BufferedImage img = ImageFixtures.canvas(400, 400, ground);
        for (int k = 40; k < 360; k += 20) {
            ImageFixtures.fill(img, new Rectangle2D.Double(40, k, 200, 2), line);
            ImageFixtures.fill(img, new Rectangle2D.Double(k * 0.6 + 16, 40, 2, 320), line);
        }
        ImageFixtures.fill(img, new Rectangle2D.Double(300, 300, 40, 40), beige);
        Settings s = ImageFixtures.settings(100);
        s.colorMode = ColorMode.MULTI;
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(2, a.labels.count(), "Linien und Fleck");
        Check.equal(0, a.rampColors, "keine Übergangsfarbe");
    }

    private static int mid(int a, int b) {
        int r = (((a >> 16) & 0xFF) + ((b >> 16) & 0xFF)) / 2;
        int g = (((a >> 8) & 0xFF) + ((b >> 8) & 0xFF)) / 2;
        int bl = ((a & 0xFF) + (b & 0xFF)) / 2;
        return (r << 16) | (g << 8) | bl;
    }

    public void testKMeansFindsAllDistinctColours() {
        double[] pts = {10, 0, 0, 90, 0, 0, 50, 60, 0, 50, -60, 40};
        double[] w = {1000, 1000, 1, 1};
        KMeans km = KMeans.run(pts, w, 4, Quantizer.RESTARTS, Quantizer.SEED);
        Check.equal(4, km.k, "vier Cluster");
        boolean[] seen = new boolean[4];
        for (int a : km.assign) {
            seen[a] = true;
        }
        for (boolean b : seen) {
            Check.isTrue(b, "kein Cluster leer");
        }
        Check.near(0, km.inertia, 1e-9, "jeder Punkt ist ein Zentrum");
        KMeans again = KMeans.run(pts, w, 4, Quantizer.RESTARTS, Quantizer.SEED);
        Check.isTrue(java.util.Arrays.equals(km.centers, again.centers), "deterministisch");
        Check.equal(2, KMeans.run(new double[]{1, 2, 3, 4, 5, 6}, new double[]{1, 1}, 5, 2, 1).k,
                "nicht mehr Cluster als Punkte");
    }

    /** Die Garnfarbe von Strichzeichnungen ist die Tinte, nicht das Grau der Kantenglättung. */
    public void testLineArtColourIsInk() {
        BufferedImage img = ImageFixtures.image("strichzeichnung.png");
        if (img == null) {
            return;
        }
        Analysis a = ImageFixtures.analyze(img, ImageFixtures.settings(100));
        Check.atMost(30, ColorUtil.luma(a.labels.rgb(0)), "schwarz: " + ColorUtil.hex(a.labels.rgb(0)));
    }

    /**
     * Zwei Cluster mit derselben Garnfarbe (k-Means trennt manchmal einen Farbton nach seinen
     * Randpixeln) werden eine Beschriftung — Ebenen-Einstellungen hängen an der Farbe.
     */
    public void testSameYarnColourIsOneLabel() {
        int green = 0xFF60771E;
        int dark = 0xFF250827;
        // Beschriftung 0 und 2 haben dieselben Pixelfarben, 1 ist verschieden, −1 bleibt.
        int[] argb = {green, green, dark, dark, green, green, 0xFFFFFFFF};
        int[] labels = {0, 0, 1, 1, 2, 2, -1};
        int[] rgb = Quantizer.uniquePalette(argb, labels, 3);
        Check.equal(2, rgb.length, "zwei Farben");
        Check.equal(0x60771E, rgb[0], "grün");
        Check.equal(0x250827, rgb[1], "dunkel");
        Check.isTrue(java.util.Arrays.equals(new int[]{0, 0, 1, 1, 0, 0, -1}, labels),
                java.util.Arrays.toString(labels));
        int[] distinct = {0, 1, 1};
        Check.equal(2, Quantizer.uniquePalette(new int[]{green, dark, dark}, distinct, 2).length, "nichts zu tun");
    }
}
