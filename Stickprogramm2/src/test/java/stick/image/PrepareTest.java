package stick.image;

import stick.settings.ColorMode;
import stick.settings.FitMode;
import stick.settings.Settings;
import stick.testkit.Check;
import stick.util.Cancel;

import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.SplittableRandom;

public class PrepareTest {

    private static final int WHITE = 0xFFFFFFFF;

    /**
     * Der alte Fehler: Ein freigestelltes Logo, das seinen Bildrahmen berührt, verlor nach dem
     * Randzuschnitt seine Hauptfarbe (sie wurde am beschnittenen Rand als Hintergrund erkannt).
     */
    public void testTransparentLogoTouchingBoundsKeepsMainColor() {
        BufferedImage img = ImageFixtures.canvas(600, 400, 0);
        ImageFixtures.fill(img, new RoundRectangle2D.Double(0, 0, 600, 400, 80, 80), 0xFF1F4E79);
        ImageFixtures.fill(img, new Ellipse2D.Double(200, 100, 200, 200), 0xFFE8A33D);
        for (boolean trim : new boolean[]{true, false}) {
            Settings s = ImageFixtures.settings(100);
            s.trimBorder = trim;
            Analysis a = ImageFixtures.analyze(img, s);
            Check.isTrue(a.transparentBackground, "transparent");
            Check.equal(null, a.backgroundRgb, "keine Hintergrundfarbe");
            Check.equal(2, a.labels.count(), "zwei Farben, Zuschnitt " + trim);
            Check.isTrue(ColorUtil.dist(ColorUtil.lab(a.labels.rgb(0)), ColorUtil.lab(0x1F4E79)) < 5,
                    "Blau ist die größte Ebene: " + ColorUtil.hex(a.labels.rgb(0)));
            Check.atLeast(0.9, a.labels.stitchedPixels() / (double) a.grid.size(), "fast alles gestickt");
        }
    }

    public void testUniformBorderDetected() {
        BufferedImage img = ImageFixtures.canvas(400, 300, WHITE);
        ImageFixtures.fill(img, new Ellipse2D.Double(100, 50, 200, 200), 0xFF000000);
        Analysis a = ImageFixtures.analyze(img, ImageFixtures.settings(100));
        Check.equal(0xFFFFFF, a.backgroundRgb, "weiß erkannt");
        Check.isTrue(a.notes.stream().anyMatch(n -> n.contains("am Bildrand erkannt")), "Hinweis");
    }

    /** Foto mit Stoffstruktur: kein einzelnes Farbfach dominiert, der Lab-Median trotzdem. */
    public void testTexturedBorderDetected() {
        SplittableRandom r = new SplittableRandom(3);
        int w = 400;
        int h = 300;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int g = 120 + r.nextInt(-14, 15);
                int b = 110 + r.nextInt(-14, 15);
                img.setRGB(x, y, 0xFF000000 | (g << 16) | (g << 8) | b);
            }
        }
        ImageFixtures.fill(img, new Ellipse2D.Double(100, 50, 200, 200), 0xFFC03030);
        Settings s = ImageFixtures.settings(100);
        s.trimBorder = false;
        Analysis a = ImageFixtures.analyze(img, s);
        Check.isTrue(a.backgroundRgb != null, "Stoffhintergrund erkannt");
        Check.equal(1, a.labels.count(), "nur der rote Kreis bleibt");
        Check.isTrue(((a.labels.rgb(0) >> 16) & 0xFF) > 150, "rot: " + ColorUtil.hex(a.labels.rgb(0)));
        double disc = Math.PI * 25 * 25; // 200 von 400 px bei 100 mm Breite: Radius 25 mm
        Check.near(disc, a.labels.areaMm2(0), 0.03 * disc, "Kreisfläche");
    }

    public void testNoUniformBorder() {
        int w = 200;
        BufferedImage img = new BufferedImage(w, w, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < w; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, 0xFF000000 | ((x * 255 / w) << 16) | ((y * 255 / w) << 8) | 0x40);
            }
        }
        Analysis a = ImageFixtures.analyze(img, ImageFixtures.settings(80));
        Check.equal(null, a.backgroundRgb, "kein Hintergrund");
        Check.isTrue(a.notes.stream().anyMatch(n -> n.contains("keine einheitliche")), "Hinweis");
        Check.equal(a.grid.size(), a.labels.stitchedPixels(), "alles gestickt");
    }

    /** Vorgegebene Farbe gilt, die Einstellungen werden nie zurückgeschrieben. */
    public void testUserColorAndSettingsUntouched() {
        BufferedImage img = ImageFixtures.canvas(300, 300, 0xFF20A040);
        ImageFixtures.fill(img, new Rectangle2D.Double(100, 120, 100, 60), 0xFFFFFFFF);
        Settings s = ImageFixtures.settings(90);
        s.backgroundRgb = 0x20A040;
        s.colorMode = ColorMode.MULTI;
        Settings before = s.copy();
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(0x20A040, a.backgroundRgb, "vorgegeben");
        Check.equal(1, a.labels.count(), "nur Weiß");
        Check.near(54, a.heightMm, 1e-9, "Höhe folgt dem Motiv (100 × 60 px)");
        Check.equal(before.heightMm, s.heightMm, "Höhe nicht zurückgeschrieben");
        Check.equal(before.threshold, s.threshold, "Schwelle nicht zurückgeschrieben");
        Check.equal(before.backgroundRgb, s.backgroundRgb, "Hintergrund nicht zurückgeschrieben");
        Check.equal(before.colorMode, s.colorMode, "Modus nicht zurückgeschrieben");
    }

    /**
     * Eine von Hand gesetzte Schwelle, die in einem Bild mit Gegensatz kein Pixel trifft,
     * stickt nichts (mit Hinweis) — früher stillschweigend das ganze Motiv.
     */
    public void testManualThresholdMatchingNothing() {
        BufferedImage img = ImageFixtures.canvas(300, 200, WHITE);
        ImageFixtures.fill(img, new Ellipse2D.Double(0, 0, 300, 200), 0xFF969696);
        ImageFixtures.fill(img, new Rectangle2D.Double(100, 70, 100, 60), 0xFF5A5A5A);
        Settings s = ImageFixtures.settings(80);
        s.colorMode = ColorMode.MONO;
        s.autoThreshold = false;
        s.threshold = 100;
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(1, a.labels.count(), "Schwelle 100: nur das dunkle Rechteck");
        Check.equal(new java.awt.Rectangle(100, 70, 100, 60), a.trim, "Ausschnitt = Rechteck");
        s.threshold = 60;
        Analysis b = ImageFixtures.analyze(img, s);
        Check.equal(0, b.labels.count(), "Schwelle 60 trifft nichts");
        Check.isTrue(b.notes.stream().anyMatch(n -> n.contains("nichts zu sticken")), "Hinweis: " + b.notes);
        // Ohne Gegensatz (schwarze Fläche, Hintergrund nicht entfernt) wird weiterhin alles gestickt.
        BufferedImage black = ImageFixtures.canvas(200, 100, 0xFF000000);
        Settings t = ImageFixtures.settings(80);
        t.colorMode = ColorMode.MONO;
        t.autoThreshold = false;
        t.threshold = 128;
        t.removeBackground = false;
        Analysis c = ImageFixtures.analyze(black, t);
        Check.equal(c.grid.size(), c.labels.stitchedPixels(), "ohne Gegensatz: alles gestickt");
        Check.isTrue(c.notes.stream().anyMatch(n -> n.contains("keinen Gegensatz")), "Hinweis: " + c.notes);
    }

    public void testRemoveBackgroundOff() {
        BufferedImage img = ImageFixtures.canvas(200, 100, WHITE);
        ImageFixtures.fill(img, new Rectangle2D.Double(50, 25, 100, 50), 0xFF3050C0);
        Settings s = ImageFixtures.settings(80);
        s.removeBackground = false;
        s.colorMode = ColorMode.MULTI;
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(2, a.labels.count(), "Weiß wird mitgestickt");
        Check.equal(a.grid.size(), a.labels.stitchedPixels(), "alles");
        Check.near(40, a.heightMm, 1e-9, "ohne Hintergrund kein Zuschnitt");
    }

    /** Zuschnitt: Größe meint das Motiv; ein einzelnes Störpixel verhindert ihn nicht. */
    public void testTrimIgnoresStrayPixel() {
        BufferedImage img = ImageFixtures.canvas(1000, 1000, WHITE);
        ImageFixtures.fill(img, new Rectangle2D.Double(400, 450, 200, 100), 0xFF000000);
        img.setRGB(2, 2, 0xFF000000);
        Settings s = ImageFixtures.settings(100);
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(new java.awt.Rectangle(400, 450, 200, 100), a.trim, "Ausschnitt");
        Check.near(50, a.heightMm, 1e-9, "Höhe aus dem Seitenverhältnis des Ausschnitts");
        Check.atLeast(0.99, a.labels.stitchedPixels() / (double) a.grid.size(), "Motiv füllt die Fläche");
        s.trimBorder = false;
        Analysis b = ImageFixtures.analyze(img, s);
        Check.near(100, b.heightMm, 1e-9, "ohne Zuschnitt quadratisch");
    }

    /**
     * Ein Staubfleck (4×4 px), der am Original den Zuschnitt aufspannt, bei 80 mm aber unter der
     * Mindestfläche liegt: Die Breite gilt trotzdem für das, was gestickt wird (vorher 27 mm).
     */
    public void testTrimFollowsWhatIsStitched() {
        BufferedImage img = ImageFixtures.canvas(1000, 1000, WHITE);
        ImageFixtures.fill(img, new Ellipse2D.Double(400, 400, 200, 200), 0xFF000000);
        ImageFixtures.fill(img, new Rectangle2D.Double(10, 10, 4, 4), 0xFF000000);
        Settings s = ImageFixtures.settings(80);
        Analysis a = ImageFixtures.analyze(img, s);
        int[] box = labelledBox(a.labels);
        Check.near(80, (box[2] - box[0] + 1) / a.grid.ppm, 0.8, "gestickte Breite");
        Check.near(80, (box[3] - box[1] + 1) / a.grid.ppm, 0.8, "gestickte Höhe");
        Check.near(80, a.heightMm, 0.5, "Fläche folgt dem Kreis");
        Check.atMost(202, a.trim.width, "Ausschnitt ohne den Fleck: " + a.trim);
        Check.isTrue(a.notes.stream().anyMatch(n -> n.startsWith("Zuschnitt nach dem Aufräumen")),
                "Hinweis: " + a.notes);
        Check.isFalse(a.notes.stream().anyMatch(n -> n.contains("Fleck (unter")),
                "Fleck liegt nicht mehr im Ausschnitt");
        // Ohne Randzuschnitt bleibt das ganze Bild die Fläche.
        s.trimBorder = false;
        Analysis whole = ImageFixtures.analyze(img, s);
        Check.equal(new java.awt.Rectangle(0, 0, 1000, 1000), whole.trim, "kein Zuschnitt");
        // Ein Fleck, der bei dieser Größe gestickt wird, bleibt Teil des Motivs.
        s.trimBorder = true;
        s.minAreaMm2 = 0.01;
        Analysis kept = ImageFixtures.analyze(img, s);
        Check.equal(new java.awt.Rectangle(10, 10, 590, 590), kept.trim, "Fleck gehört dazu");
    }

    private static int[] labelledBox(LabelMap m) {
        int[] b = {m.w, m.h, -1, -1};
        for (int y = 0; y < m.h; y++) {
            for (int x = 0; x < m.w; x++) {
                if (m.labels[y * m.w + x] >= 0) {
                    b[0] = Math.min(b[0], x);
                    b[1] = Math.min(b[1], y);
                    b[2] = Math.max(b[2], x);
                    b[3] = Math.max(b[3], y);
                }
            }
        }
        return b;
    }

    public void testFitModes() {
        BufferedImage img = ImageFixtures.canvas(200, 200, WHITE);
        ImageFixtures.fill(img, new Rectangle2D.Double(0, 0, 200, 200), 0xFF000000);
        Settings s = ImageFixtures.settings(100);
        s.keepAspect = false;
        s.heightMm = 50;
        s.removeBackground = false;
        s.fit = FitMode.CONTAIN;
        Analysis contain = ImageFixtures.analyze(img, s);
        Check.equal(1000, contain.grid.w, "Breite");
        Check.equal(500, contain.grid.h, "Höhe");
        Check.equal(-1, contain.labels.labels[250 * 1000 + 100], "links Rand frei");
        Check.equal(0, contain.labels.labels[250 * 1000 + 500], "Mitte gestickt");
        Check.near(0.5, contain.labels.stitchedPixels() / (double) contain.grid.size(), 0.01, "Einpassen");
        s.fit = FitMode.COVER;
        Check.equal(contain.grid.size(), ImageFixtures.analyze(img, s).labels.stitchedPixels(), "Ausfüllen");
        s.fit = FitMode.STRETCH;
        Check.equal(contain.grid.size(), ImageFixtures.analyze(img, s).labels.stitchedPixels(), "Strecken");
    }

    /** Ein sehr flacher Streifen: Höhe unter 5 mm → Breite wird mitgezogen statt zu stauchen. */
    public void testSizeClampAdjustsWidth() {
        BufferedImage img = ImageFixtures.canvas(2000, 40, WHITE);
        ImageFixtures.fill(img, new Rectangle2D.Double(0, 10, 2000, 20), 0xFF000000);
        Settings s = ImageFixtures.settings(100);
        Analysis a = ImageFixtures.analyze(img, s);
        Check.near(5, a.heightMm, 1e-9, "Mindesthöhe");
        Check.near(500, a.widthMm, 1e-9, "Breite angepasst");
        Check.isTrue(a.notes.stream().anyMatch(n -> n.contains("Breite auf")), "Hinweis");
        Check.atMost(2400, Math.max(a.grid.w, a.grid.h), "Arbeitsraster begrenzt");
    }

    /** Einfarbig: Motiv ist die Seite gegenüber dem Hintergrund; Umkehr kehrt trotzdem um. */
    public void testMonoSideOppositeBackgroundAndInvert() {
        BufferedImage img = ImageFixtures.canvas(300, 300, 0xFF101820);
        ImageFixtures.fill(img, new Ellipse2D.Double(50, 50, 200, 200), 0xFFFFFFFF);
        ImageFixtures.fill(img, new Ellipse2D.Double(120, 120, 60, 60), 0xFF101820);
        Settings s = ImageFixtures.settings(100);
        s.colorMode = ColorMode.MONO;
        Analysis a = ImageFixtures.analyze(img, s);
        Check.equal(1, a.labels.count(), "eine Ebene");
        Check.atLeast(200, ColorUtil.luma(a.labels.rgb(0)), "die weiße Scheibe wird gestickt");
        s.invert = true;
        Analysis inv = ImageFixtures.analyze(img, s);
        Check.atMost(60, ColorUtil.luma(inv.labels.rgb(0)), "umgekehrt: das Dunkle");
        Check.isTrue(inv.notes.stream().anyMatch(n -> n.contains("mitgestickt")), "Hinweis Umkehr");
    }

    public void testOtsu() {
        int[] hist = new int[256];
        hist[0] = 500;
        hist[255] = 500;
        int t = Tones.otsu(hist);
        Check.isTrue(t > 100 && t < 160, "Zweipegel: Mitte, war " + t);
        Check.equal(128, Tones.otsu(new int[256]), "leer");
        int[] one = new int[256];
        one[77] = 10;
        Check.equal(128, Tones.otsu(one), "ein Grauwert");
    }

    public void testUniformAndTransparentImages() {
        Analysis red = ImageFixtures.analyze(ImageFixtures.canvas(50, 50, 0xFFC02020), ImageFixtures.settings(50));
        Check.equal(1, red.labels.count(), "einfarbige Fläche ist selbst das Motiv");
        Check.equal(null, red.backgroundRgb, "kein Hintergrund");
        Check.equal(red.grid.size(), red.labels.stitchedPixels(), "ganz gestickt");
        Analysis t = ImageFixtures.analyze(ImageFixtures.canvas(50, 50, 0), ImageFixtures.settings(50));
        Check.equal(0, t.labels.count(), "transparent: nichts");
        Check.isTrue(t.notes.stream().anyMatch(n -> n.contains("nichts zu sticken")), "Hinweis");
        Analysis one = ImageFixtures.analyze(ImageFixtures.canvas(1, 1, 0xFF000000), ImageFixtures.settings(20));
        Check.equal(1, one.labels.count(), "1×1-Bild");
    }

    public void testCancel() {
        Cancel c = new Cancel();
        c.cancel();
        Check.throwsAny(Cancel.CancelledException.class, () -> Analyzer.analyze(ImageFixtures.canvas(100, 100, WHITE),
                ImageFixtures.settings(50), c, stick.util.Progress.NONE), "Abbruch");
    }

    public void testProgressMonotonic() {
        double[] last = {-1};
        Analyzer.analyze(ImageFixtures.canvas(100, 100, 0xFF000000), ImageFixtures.settings(50), Cancel.NEVER,
                (f, m) -> {
                    Check.atLeast(last[0], f, "Fortschritt steigt");
                    Check.isFalse(m.isEmpty(), "Meldung");
                    last[0] = f;
                });
        Check.near(1, last[0], 1e-9, "endet bei 1");
    }
}
