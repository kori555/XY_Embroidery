package stick.image;

import stick.raster.Grid;
import stick.testkit.Check;

import java.awt.image.BufferedImage;

public class LabelMapTest {

    public void testSortedByAreaAndEmptyDropped() {
        Grid g = new Grid(4, 2, 10);
        int[] lab = {2, 2, 2, 0, -1, 2, 0, -1};
        LabelMap m = LabelMap.of(g, lab, new int[]{0xAA0000, 0x00BB00, 0x0000CC});
        Check.equal(2, m.count(), "leere Farbe 1 fällt weg");
        Check.equal(0x0000CC, m.rgb(0), "größte zuerst");
        Check.equal(4, m.pixels(0), "Pixel 0");
        Check.equal(0xAA0000, m.rgb(1), "zweite");
        Check.equal(0, m.labels[0], "umnummeriert");
        Check.equal(1, m.labels[3], "umnummeriert");
        Check.equal(-1, m.labels[4], "Hintergrund bleibt");
        Check.near(0.04, m.areaMm2(0), 1e-12, "Fläche mm²");
        Check.equal(6, m.stitchedPixels(), "gestickte Pixel");
    }

    public void testMaskAndPreview() {
        Grid g = new Grid(2, 2, 10);
        LabelMap m = LabelMap.of(g, new int[]{0, -1, 1, 0}, new int[]{0x102030, 0x405060});
        boolean[] mask = m.mask(0);
        Check.isTrue(mask[0] && !mask[1] && !mask[2] && mask[3], "Maske");
        BufferedImage pv = m.preview();
        Check.equal(0xFF102030, pv.getRGB(0, 0), "Farbe deckend");
        Check.equal(0, pv.getRGB(1, 0) >>> 24, "Hintergrund transparent");
    }

    public void testIslands() {
        // Diagonal berührende Pixel gehören zu einer Insel (8er-Nachbarschaft).
        int[] lab = {0, -1, 1, -1,
                     -1, 0, -1, 1,
                     0, -1, -1, -1};
        LabelMap m = LabelMap.of(new Grid(4, 3, 10), lab, new int[]{0x111111, 0x222222});
        Check.equal(1, m.islands(0), "Farbe 0: eine Insel");
        Check.equal(1, m.islands(1), "Farbe 1: eine Insel");
        int[] two = {0, -1, 0};
        Check.equal(2, LabelMap.of(new Grid(3, 1, 10), two, new int[]{0x111111}).islands(0), "zwei Inseln");
    }

    public void testTiesKeepOldOrder() {
        LabelMap m = LabelMap.of(new Grid(2, 1, 10), new int[]{1, 0}, new int[]{0x111111, 0x222222});
        Check.equal(0x111111, m.rgb(0), "Gleichstand: alte Reihenfolge");
    }

    public void testRejectsBadInput() {
        Check.throwsAny(IllegalArgumentException.class,
                () -> LabelMap.of(new Grid(2, 1, 10), new int[]{0, 5}, new int[]{0x111111}), "unbekannte Farbe");
        Check.throwsAny(IllegalArgumentException.class,
                () -> LabelMap.of(new Grid(2, 1, 10), new int[]{0}, new int[]{0x111111}), "falsche Größe");
    }
}
