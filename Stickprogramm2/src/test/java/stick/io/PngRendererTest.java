package stick.io;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;
import stick.testkit.Check;

public class PngRendererTest {

    public PngRendererTest() {
    }

    private static int rgb(BufferedImage img, double xMm, double yMm, double[] b, double ppm, double margin) {
        int x = (int) Math.floor((xMm - b[0] + margin) * ppm);
        int y = (int) Math.floor((yMm - b[1] + margin) * ppm);
        return img.getRGB(x, y) & 0xFFFFFF;
    }

    public void testSizeFabricAndThreadColour() {
        StitchList s = new StitchList();
        IoFixtures.run(s, 0, 0, 20, 0, 2.0, true, Kind.FILL, 0);
        Plan p = IoFixtures.plan(s, 0xC01010);
        RenderOptions o = RenderOptions.defaults();
        BufferedImage img = PngRenderer.render(p, 10, o);
        Check.equal(240, img.getWidth(), "(20 + 2·2) mm × 10 px");
        Check.equal(40, img.getHeight(), "(0 + 2·2) mm × 10 px");
        double[] b = s.bounds();
        Check.equal(0xF4F1EA, img.getRGB(1, 1) & 0xFFFFFF, "Stoff");
        int mid = rgb(img, 1.0, 0.0, b, 10, 2);
        Check.isTrue(Math.abs(((mid >> 16) & 0xFF) - 0xC0) < 40 && (mid & 0xFF) < 0x50, "Garnfarbe in der Stichmitte: "
                + Integer.toHexString(mid));
        o.fabricRgb = null;
        BufferedImage clear = PngRenderer.render(p, 10, o);
        Check.equal(0, clear.getRGB(1, 1) >>> 24, "ohne Stoff durchsichtig");
    }

    /** Sprünge sind abgeschnitten (nicht gezeichnet), außer bei hervorgehobenen Verbindungen. */
    public void testJumpsHiddenUnlessHighlighted() {
        Plan p = IoFixtures.roundtripPlans().get("trimjump");
        double[] b = p.stitches.bounds();
        RenderOptions o = RenderOptions.defaults();
        BufferedImage plain = PngRenderer.render(p, 10, o);
        Check.equal(0xF4F1EA, rgb(plain, 30, 3.2, b, 10, 2), "Sprung nicht gezeichnet");
        o.highlightConnectors = true;
        BufferedImage hl = PngRenderer.render(p, 10, o);
        Check.isTrue(rgb(hl, 30, 3.2, b, 10, 2) != 0xF4F1EA, "Sprung gestrichelt sichtbar");
        int c = rgb(hl, 9.99, 0.8, b, 10, 2);
        Check.isTrue(((c >> 16) & 0xFF) > 0xB0 && ((c >> 8) & 0xFF) < 0x40, "Verbindung grell überzeichnet: "
                + Integer.toHexString(c));
    }

    public void testNeedlePointsAndThumbnailScale() {
        Plan p = IoFixtures.roundtripPlans().get("zigzag");
        RenderOptions o = RenderOptions.defaults();
        o.needlePoints = true;
        BufferedImage img = PngRenderer.render(p, 20, o);
        double[] b = p.stitches.bounds();
        int at = rgb(img, 10, 20, b, 20, 2);
        Check.isTrue(((at >> 16) & 0xFF) < 0x60, "dunkler Punkt am Einstich: " + Integer.toHexString(at));
        BufferedImage thumb = PngRenderer.render(p, 2, RenderOptions.defaults());
        Check.equal((int) Math.ceil((b[2] - b[0] + 4) * 2), thumb.getWidth(), "Vorschaubild-Breite");
    }

    public void testRejectsBadScaleAndHugeImages() {
        Plan p = IoFixtures.roundtripPlans().get("lines");
        Check.throwsAny(IllegalArgumentException.class, () -> PngRenderer.render(p, 0, RenderOptions.defaults()),
                "Maßstab 0");
        IllegalArgumentException e = Check.throwsAny(IllegalArgumentException.class,
                () -> PngRenderer.render(p, 200, RenderOptions.defaults()), "zu groß");
        Check.isTrue(e.getMessage().contains("kleineren Maßstab"), e.getMessage());
    }

    public void testPngBytesDecode() throws IOException {
        byte[] png = PngRenderer.png(PngRenderer.render(IoFixtures.roundtripPlans().get("colors2"), 5,
                RenderOptions.defaults()));
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(png));
        Check.isTrue(back != null && back.getWidth() > 0, "PNG lesbar");
    }

    /** 40 000 Füllstiche (100 × 64 mm) bei 10 px/mm und als Vorschaubild. */
    public void testPerformance() {
        StitchList s = new StitchList();
        for (int row = 0; row < 160; row++) {
            double y = row * 0.4;
            for (int k = 0; k < 250; k++) {
                double x = (row % 2 == 0 ? k : 249 - k) * 0.4 + (row % 3) * 0.13;
                s.stitch(x, y, Kind.FILL, 0);
            }
        }
        Plan p = IoFixtures.plan(s, 0x3060C0);
        PngRenderer.render(p, 3, RenderOptions.defaults());
        long t0 = System.nanoTime();
        BufferedImage big = PngRenderer.render(p, 10, RenderOptions.defaults());
        long t1 = System.nanoTime();
        PngRenderer.render(p, 3, RenderOptions.defaults());
        long t2 = System.nanoTime();
        System.out.printf("       PNG 40 000 Stiche: 10 px/mm (%d × %d) %d ms, 3 px/mm %d ms%n", big.getWidth(),
                big.getHeight(), (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000);
        Check.atMost(3000, (t1 - t0) / 1e6, "10 px/mm in ms");
    }
}
