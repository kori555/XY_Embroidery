package stick.image;

import stick.testkit.TestFiles;
import stick.settings.Settings;
import stick.util.Cancel;
import stick.util.Progress;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Testbilder (Beispiele aus {@code samples/} und synthetische) für die Bildanalyse-Tests. */
final class ImageFixtures {


    private ImageFixtures() {
    }

    /** Bild aus {@code samples/}; {@code null}, wenn es fehlt (Test wird übersprungen). */
    static BufferedImage image(String name) {
        Path p = TestFiles.sample(name);
        if (Files.isRegularFile(p)) {
            try {
                return ImageLoader.load(p);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        System.out.println("   (übersprungen: Testbild " + name + " fehlt)");
        return null;
    }

    static Settings settings(double widthMm) {
        Settings s = new Settings();
        s.widthMm = widthMm;
        return s;
    }

    static Analysis analyze(BufferedImage img, Settings s) {
        return Analyzer.analyze(img, s, Cancel.NEVER, Progress.NONE);
    }

    /** Leere Fläche in einer Farbe (ARGB). */
    static BufferedImage canvas(int w, int h, int argb) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, argb);
        img.setRGB(0, 0, w, h, px, 0, w);
        return img;
    }

    /** Zeichnet eine Form geglättet (wie echte Grafiken mit Kantenglättung). */
    static void fill(BufferedImage img, Shape shape, int argb) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setComposite(java.awt.AlphaComposite.Src);
        g.setColor(new Color(argb, true));
        g.fill(shape);
        g.dispose();
    }

    static void stroke(BufferedImage img, Shape shape, float width, int argb) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(argb, true));
        g.setStroke(new BasicStroke(width));
        g.draw(shape);
        g.dispose();
    }

    /** Anteil der Pixel einer Beschriftung, die höchstens {@code px} von einer anderen Beschriftung entfernt liegen. */
    static double[] edgeShare(LabelMap m, int px) {
        int[] d = Dist.inner(m.labels, m.w, m.h);
        double[] share = new double[m.count()];
        for (int p = 0; p < d.length; p++) {
            int l = m.labels[p];
            if (l >= 0 && d[p] <= px * Dist.UNIT + 1) {
                share[l]++;
            }
        }
        for (int l = 0; l < share.length; l++) {
            share[l] /= m.pixels(l);
        }
        return share;
    }
}
