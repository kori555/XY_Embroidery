package stick.fill;

import stick.geom.Polyline;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.testkit.Check;

import java.util.List;

public class RegionTest {

    private static void disc(boolean[] m, Grid g, double cx, double cy, double r) {
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                if (Math.hypot(g.cx(i) - cx, g.cy(j) - cy) <= r) {
                    m[j * g.w + i] = true;
                }
            }
        }
    }

    private static int count(boolean[] m) {
        int c = 0;
        for (boolean b : m) {
            c += b ? 1 : 0;
        }
        return c;
    }

    /** Doppelte vorzeichenbehaftete Fläche (x rechts, y unten): Außenränder &gt; 0. */
    private static double area2(Polyline p) {
        double s = 0;
        for (int i = 0, n = p.size(); i < n; i++) {
            int k = (i + 1) % n;
            s += p.x(i) * p.y(k) - p.x(k) * p.y(i);
        }
        return s;
    }

    public void testTwoDiscsStaySeparate() {
        // Die kleine Scheibe liegt im Begrenzungsrechteck der großen, berührt sie aber nicht.
        Grid full = new Grid(220, 200, 10, 2.0, -1.0);
        boolean[] m = new boolean[full.size()];
        double ax = 12;
        double ay = 9;
        disc(m, full, ax, ay, 5);
        disc(m, full, ax + 4.6, ay + 4.6, 1);
        Labeling lab = Labeling.of(m, full.w, full.h, true);
        Check.equal(2, lab.count, "zwei Inseln");
        for (int c = 0; c < 2; c++) {
            Region r = Region.of(3, c, m, full, lab, c);
            Check.equal(3, r.layer, "Ebene");
            Check.equal(c, r.id, "Nummer");
            Check.equal(lab.area[c], count(r.mask), "nur die eigenen Pixel");
            double rad = lab.area[c] > 1000 ? 5 : 1;
            double cx = rad == 5 ? ax : ax + 4.6;
            double cy = rad == 5 ? ay : ay + 4.6;
            Check.near(Math.PI * rad * rad, r.areaMm2, 0.03 * Math.PI * rad * rad, "Fläche");
            Check.equal(1, r.loops().size(), "ein Umriss");
            Polyline loop = r.loops().get(0);
            Check.isTrue(loop.closed && area2(loop) > 0, "geschlossener Außenrand");
            for (int k = 0; k < loop.size(); k++) {
                Check.near(rad, Math.hypot(loop.x(k) - cx, loop.y(k) - cy), 0.06, "Umriss auf dem Kreis");
            }
            // Pixelmitten liegen bis 0,07 mm neben der Kreismitte, dazu die halbe Pixelbreite schräg.
            Check.near(2 * rad, r.maxWidthMm, 0.25, "größte Breite");
            Check.near(2 * rad, r.medianWidthMm, 0.25, "typische Breite");
            Check.near(cx - rad, r.bounds[0], 0.1, "minX");
            Check.near(cy + rad, r.bounds[3], 0.1, "maxY");
            Check.isTrue(r.contains(cx, cy), "Mitte innen");
            Check.near(rad, r.sdfAt(cx, cy), 0.2, "Randabstand in der Mitte");
            Check.isFalse(r.contains(cx + rad + 0.2, cy), "außerhalb");
        }
        Region big = Region.of(0, 0, m, full, lab, lab.area[0] > lab.area[1] ? 0 : 1);
        Check.isFalse(big.contains(ax + 4.6, ay + 4.6), "kleine Scheibe gehört nicht zur großen");
        Check.near(full.x0 + (lab.minX[0] - Region.MARGIN_PX) / 10.0, big.grid.x0, 1e-9, "Ausschnitt global");
    }

    public void testThinLineKeepsWidthAndInside() {
        Grid full = new Grid(100, 60, 10);
        boolean[] m = new boolean[full.size()];
        for (int i = 10; i < 90; i++) {
            m[30 * full.w + i] = true;
            m[(10 + i / 3) * full.w + i] = true;
        }
        Labeling lab = Labeling.of(m, full.w, full.h, true);
        Check.equal(1, lab.count, "eine Insel");
        Region r = Region.of(0, 0, m, full, lab, 0);
        Check.near(0.1, r.medianWidthMm, 1e-6, "1-px-Strich");
        for (int i = 10; i < 90; i++) {
            Check.isTrue(r.contains(full.cx(i), full.cy(30)), "waagerechter Strich innen bei " + i);
            Check.isTrue(r.contains(full.cx(i), full.cy(10 + i / 3)), "schräger Strich innen bei " + i);
        }
        Check.atLeast(1, r.loops().size(), "Umriss vorhanden");
    }

    public void testRingTouchingBorder() {
        Grid full = new Grid(80, 80, 10);
        boolean[] m = new boolean[full.size()];
        for (int j = 0; j < 80; j++) {
            for (int i = 0; i < 80; i++) {
                double d = Math.hypot(full.cx(i) - 3.0, full.cy(j) - 4.0);
                m[j * 80 + i] = d <= 3.5 && d >= 1.5;
            }
        }
        Labeling lab = Labeling.of(m, 80, 80, true);
        Region r = Region.of(1, 0, m, full, lab, 0);
        Check.near(-Region.MARGIN_PX / 10.0, r.grid.x0, 1e-12, "Ausschnitt reicht über den linken Bildrand");
        Check.isFalse(r.mask[r.grid.w * (r.grid.h / 2)], "jenseits der Bildkante keine Maske");
        // Das Distanzfeld fällt an der Bildkante unter null, statt den Innenwert fortzusetzen.
        Check.atMost(-0.05, r.sdfAt(-0.1, 4.0), "außen jenseits der Bildkante");
        Check.atMost(-0.05, r.sdfAt(-2.0, 4.0), "auch weit jenseits");
        Check.isTrue(r.edt() == r.edt(), "Randabstand zwischengespeichert");
        Check.isTrue(r.skeleton() == r.skeleton(), "Skelett zwischengespeichert");
        stick.raster.SkelGraph a = r.skeletonGraph(0.5);
        Check.isTrue(a != r.skeletonGraph(0.5), "Skelettgraph jedes Mal neu (prune verändert ihn)");
        Check.equal(1, a.edges.size(), "der Ring ist eine Schleife");
        Check.equal(2, r.loops().size(), "Außenrand und Loch");
        List<Polyline> loops = r.loops();
        Check.isTrue(area2(loops.get(0)) * area2(loops.get(1)) < 0, "entgegengesetzt umlaufend");
        for (Polyline p : loops) {
            Check.isTrue(p.closed, "geschlossen");
        }
        Check.near(2.0, r.maxWidthMm, 0.15, "Ringbreite");
        Check.near(2.0, r.medianWidthMm, 0.2, "Ringbreite auf dem Skelett");
    }
}
