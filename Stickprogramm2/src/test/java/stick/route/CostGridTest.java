package stick.route;

import java.util.SplittableRandom;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.Grid;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class CostGridTest {

    private static final int DARK = 0x202020;
    private static final int DARK2 = 0x303030;
    private static final int LIGHT = 0xF0F0F0;

    /** 20 × 10 mm bei 10 px/mm: Ebene 0 links (x 2–10, y 2–8), Ebene 1 rechts (x 10–18), sonst Stoff. */
    static CostGrid twoLayers() {
        Grid g = new Grid(200, 100, 10);
        int[] owner = new int[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                owner[g.index(i, j)] = y < 2 || y >= 8 || x < 2 || x >= 18 ? -1 : x < 10 ? 0 : 1;
            }
        }
        CostGrid c = new CostGrid(g, owner, 2, 0.25);
        c.setLayerInfo(0, 0, true, DARK);
        c.setLayerInfo(1, 1, true, DARK2);
        c.setCurrent(0);
        return c;
    }

    private static double factorAt(CostGrid c, double x, double y) {
        int[] k = c.cellOf(x, y);
        return c.factor(k[0], k[1]);
    }

    public void testFactors() {
        CostGrid c = twoLayers();
        Check.equal(80, c.cols(), "Spalten");
        Check.equal(40, c.rows(), "Zeilen");
        Check.near(CostGrid.OWN_UNSEWN, factorAt(c, 6, 5), 0, "eigene offene Fläche");
        Check.near(CostGrid.OWN_UNSEWN * CostGrid.EDGE, factorAt(c, 2.1, 5), 0, "eigener Rand");
        Check.near(CostGrid.LATER, factorAt(c, 14, 5), 0, "spätere deckende Ebene");
        Check.near(CostGrid.BARE, factorAt(c, 1, 1), 0, "Stoff");
        c.setLayerInfo(1, 1, true, LIGHT);
        Check.near(CostGrid.LATER * CostGrid.LIGHTER, factorAt(c, 14, 5), 0, "spätere, viel hellere Ebene");
        c.setLayerInfo(1, 1, false, DARK2);
        Check.near(CostGrid.BARE, factorAt(c, 14, 5), 0, "spätere Linie deckt nicht");
        c.setLayerInfo(0, 0, false, DARK);
        Check.near(CostGrid.OWN_LINE, factorAt(c, 6, 5), 0, "eigene, nicht deckende Ebene");
    }

    public void testClassifyTwoLayers() {
        CostGrid c = twoLayers();
        double[] own = c.classify(Polyline.of(4, 5, 8, 5));
        Check.near(4, own[0], 1e-9, "in eigener Fläche verdeckt");
        Check.near(0, own[1] + own[2], 1e-9, "nichts sichtbar");
        double[] later = c.classify(Polyline.of(12, 5, 16, 5));
        Check.near(4, later[0], 1e-9, "unter späterer Ebene verdeckt");
        double[] bare = c.classify(Polyline.of(0.5, 1, 19.5, 1));
        Check.near(19, bare[2], 1e-9, "Stoff");
        Check.near(19, bare[3], 1e-9, "längste blanke Strecke");
        double[] mixed = c.classify(Polyline.of(6, 5, 6, 9.5, 14, 9.5, 14, 5));
        Check.near(11, mixed[2], 0.26, "blanker Bogen");
        Check.near(11, mixed[3], 0.26, "zusammenhängend");
        Check.near(17, mixed[0] + mixed[1] + mixed[2], 1e-9, "Summe = Länge");

        c.markSewn(Polyline.of(4, 3, 8, 3), 0.4);
        Check.isTrue(c.isSewn(c.cellOf(6, 3)[0], c.cellOf(6, 3)[1]), "markiert");
        Check.isFalse(c.isSewn(c.cellOf(6, 3.5)[0], c.cellOf(6, 3.5)[1]), "0,5 mm daneben frei");
        Check.near(CostGrid.ON_TOP_OWN, factorAt(c, 6, 3), 0, "auf eigener Naht");
        double[] top = c.classify(Polyline.of(5, 3, 7, 3));
        Check.near(2, top[1], 1e-9, "obenauf");

        c.setCurrent(1);
        Check.near(CostGrid.ON_TOP_OTHER, factorAt(c, 6, 3), 0, "auf fremder Naht");
        Check.near(CostGrid.ON_TOP_OTHER, factorAt(c, 6, 6), 0, "frühere deckende Ebene gilt als genäht");
        Check.near(CostGrid.OWN_UNSEWN, factorAt(c, 14, 5), 0, "jetzt eigene Fläche");
        double[] earlier = c.classify(Polyline.of(4, 6, 8, 6));
        Check.near(4, earlier[1], 1e-9, "frühere Ebene: obenauf");
    }

    /** Fünfter Wert: sichtbar ist Stoff und fertige fremde Farbe, nicht die eigene oder eine spätere deckende. */
    public void testVisibleRunCountsEarlierColours() {
        CostGrid c = twoLayers();
        c.setCurrent(1);
        double[] over = c.classify(Polyline.of(14, 5, 4, 5));
        Check.near(0, over[3], 1e-9, "kein Stoff");
        Check.near(6, over[4], 1e-9, "6 mm über der fertigen Ebene 0 sichtbar");
        double[] on = c.classify(Polyline.of(14, 5, 0.5, 5));
        Check.near(1.5, on[3], 1e-9, "1,5 mm Stoff");
        Check.near(9.5, on[4], 1e-9, "fremde Farbe (8 mm) und Stoff zusammenhängend");
        Check.isTrue(c.visibleAt(c.cellOf(6, 5)[0], c.cellOf(6, 5)[1]), "frühere Farbe sichtbar");
        Check.isFalse(c.visibleAt(c.cellOf(14, 5)[0], c.cellOf(14, 5)[1]), "eigene Fläche verdeckt");
        Check.isTrue(c.visibleAt(c.cellOf(1, 1)[0], c.cellOf(1, 1)[1]), "Stoff sichtbar");

        c.setCurrent(0);
        double[] under = c.classify(Polyline.of(4, 5, 16, 5));
        Check.near(0, under[4], 1e-9, "unter der späteren Ebene 1 verdeckt");
        Check.isTrue(c.coveredLater(c.cellOf(14, 5)[0], c.cellOf(14, 5)[1]), "Ebene 1 kommt später");
        Check.isFalse(c.coveredLater(c.cellOf(6, 5)[0], c.cellOf(6, 5)[1]), "eigene Ebene zählt nicht");
        Check.isFalse(c.coveredLater(c.cellOf(1, 1)[0], c.cellOf(1, 1)[1]), "Stoff zählt nicht");
        // Hängt nicht am Genäht-Zustand: Eigener Faden auf dem Stoff macht ihn nicht unsichtbar.
        c.markSewn(Polyline.of(1, 1, 19, 1), 0.4);
        double[] sewn = c.classify(Polyline.of(0.5, 1, 19.5, 1));
        Check.near(19, sewn[4], 1e-9, "auf eigenem Faden über Stoff: sichtbar");
        Check.atMost(0.5, sewn[3], "als Stoff zählt nur der ungenähte Rest an den Enden");
        c.setLayerInfo(1, 1, false, DARK2);
        Check.near(6, c.classify(Polyline.of(4, 5, 16, 5))[4], 1e-9, "spätere Linienebene deckt nicht");
    }

    /** Faden, über den später noch genäht wird, zählt nicht als „obenauf". */
    public void testThreadCoveredLaterStaysCheap() {
        CostGrid c = twoLayers();
        // Ebene 0 näht in die spätere Ebene 1 hinein (Überlappung) und darüber.
        c.markSewn(Polyline.of(10.5, 3, 10.5, 7), 0.4);
        Check.near(CostGrid.LATER, factorAt(c, 10.5, 5), 0, "eigener Faden unter späterer Farbe");
        Check.near(4, c.classify(Polyline.of(10.5, 3, 10.5, 7))[0], 1e-9, "verdeckt");
        c.setCurrent(1);
        Check.near(CostGrid.OWN_UNSEWN * CostGrid.EDGE, factorAt(c, 10.5, 5), 0,
                "früherer Faden in der eigenen, noch offenen Fläche");
        Check.near(4, c.classify(Polyline.of(10.5, 3, 10.5, 7))[0], 1e-9, "die eigene Naht deckt ihn");
        c.markSewn(Polyline.of(10.5, 3, 10.5, 7), 0.4);
        Check.near(CostGrid.ON_TOP_OWN, factorAt(c, 10.5, 5), 0, "nach der eigenen Naht: obenauf");
    }

    public void testSaveRestore() {
        CostGrid c = twoLayers();
        long[] empty = c.saveSewn();
        c.markSewn(Polyline.of(4, 3, 8, 7), 0.4);
        long[] marked = c.saveSewn();
        c.restoreSewn(empty);
        Check.isFalse(c.isSewn(c.cellOf(6, 5)[0], c.cellOf(6, 5)[1]), "zurückgesetzt");
        c.restoreSewn(marked);
        Check.near(CostGrid.ON_TOP_OWN, factorAt(c, 6, 5), 0, "wiederhergestellt samt eigener Naht");
    }

    /** Die Kapsel-Rasterung muss genau die Zellen treffen, deren Mitte näher als r an der Strecke liegt. */
    public void testMarkSewnMatchesBruteForce() {
        CostGrid c = twoLayers();
        long[] empty = c.saveSewn();
        SplittableRandom rnd = new SplittableRandom(3);
        double width = 0.4;
        double r = width / 2 + c.cellMm() / 2;
        for (int t = 0; t < 300; t++) {
            double ax = rnd.nextDouble(-1, 21);
            double ay = rnd.nextDouble(-1, 11);
            double bx = t % 5 == 0 ? ax : rnd.nextDouble(-1, 21);
            double by = t % 7 == 0 ? ay : rnd.nextDouble(-1, 11);
            c.restoreSewn(empty);
            StitchPath p = new StitchPath();
            p.add(ax, ay, Kind.FILL);
            p.add(bx, by, Kind.FILL);
            c.markSewn(p, 0, 2, width);
            for (int cy = 0; cy < c.rows(); cy++) {
                for (int cx = 0; cx < c.cols(); cx++) {
                    double[] m = c.centerOf(cx, cy);
                    double d = Geo.distToSegment(m[0], m[1], ax, ay, bx, by);
                    if (d < r - 1e-9) {
                        Check.isTrue(c.isSewn(cx, cy), "Zelle " + cx + "/" + cy + " fehlt, Versuch " + t);
                    } else if (d > r + 1e-9) {
                        Check.isFalse(c.isSewn(cx, cy), "Zelle " + cx + "/" + cy + " zu viel, Versuch " + t);
                    }
                }
            }
        }
    }

    /**
     * Eine Zelle, deren Mitte Stoff ist und die nur über ein Randpixel einer späteren deckenden
     * Ebene gehört, wird nicht sicher überstickt: Faden dort bleibt sichtbar.
     */
    public void testEdgePixelOfLaterLayerDoesNotHide() {
        Grid g = new Grid(200, 100, 10);
        int[] owner = new int[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                // Ebene 1 beginnt bei x = 10,4: Die Zelle x 10,25…10,5 hat Stoff in der Mitte.
                owner[g.index(i, j)] = y < 2 || y >= 8 || x < 2 || x >= 18 ? -1 : x < 10 ? 0 : x < 10.4 ? -1 : 1;
            }
        }
        CostGrid c = new CostGrid(g, owner, 2, 0.25);
        c.setLayerInfo(0, 0, true, DARK);
        c.setLayerInfo(1, 1, true, DARK2);
        c.setCurrent(0);
        int[] edge = c.cellOf(10.3, 5);
        Check.equal(1, c.ownerAt(edge[0], edge[1]), "Randpixel: Zelle gehört Ebene 1");
        Check.isFalse(c.coveredLater(edge[0], edge[1]), "Randzelle nicht sicher überstickt");
        Check.isTrue(c.coveredLater(c.cellOf(14, 5)[0], c.cellOf(14, 5)[1]), "Innen überstickt");
        Check.near(4, c.classify(Polyline.of(10.3, 3, 10.3, 7))[4], 1e-9, "Faden auf der Randzelle sichtbar");
        Check.near(0, c.classify(Polyline.of(14, 3, 14, 7))[4], 1e-9, "innen verdeckt");
    }

    public void testThinLineKeepsOwner() {
        // 1 px dünne Linie in Pixelzeile 2 (y 0,2–0,3 mm): keine Zellmitte trifft sie.
        Grid g = new Grid(100, 20, 10);
        int[] owner = new int[g.size()];
        java.util.Arrays.fill(owner, -1);
        for (int i = 0; i < g.w; i++) {
            owner[g.index(i, 2)] = 0;
        }
        CostGrid c = new CostGrid(g, owner, 1, 0.25);
        for (int cx = 0; cx < c.cols(); cx++) {
            Check.equal(0, c.ownerAt(cx, 1), "Linie bleibt im Raster, Spalte " + cx);
            Check.equal(-1, c.ownerAt(cx, 3), "Stoff daneben");
        }
    }

    public void testHugeDesignGrowsCells() {
        Grid g = new Grid(2000, 1500, 1.0);
        CostGrid c = new CostGrid(g, new int[g.size()], 1, 0.25);
        Check.atMost(CostGrid.MAX_CELLS, (double) c.cols() * c.rows(), "Zellzahl begrenzt");
        Check.atLeast(0.25, c.cellMm(), "Zellen vergröbert");
        Check.atLeast(2000, c.cols() * c.cellMm(), "deckt die Breite");
        Check.atLeast(1500, c.rows() * c.cellMm(), "deckt die Höhe");
    }

    public void testPathCostIsLengthTimesFactor() {
        CostGrid c = twoLayers();
        Check.near(4 * CostGrid.OWN_UNSEWN, c.pathCost(Polyline.of(4, 5, 8, 5)), 1e-9, "eigene Fläche");
        Check.near(2 * CostGrid.LATER, c.pathCost(Polyline.of(13, 5, 15, 5)), 1e-9, "spätere Ebene");
        Check.near(1 * CostGrid.BARE, c.pathCost(Polyline.of(0.3, 0.5, 0.3, 1.5)), 1e-9, "Stoff");
    }
}
