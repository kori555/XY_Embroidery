package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.Grid;
import stick.testkit.Check;

public class SkelNetTest {

    private static CenterlineKit canvas(double wMm, double hMm) {
        Grid g = new Grid((int) Math.round(wMm * 10), (int) Math.round(hMm * 10), 10);
        return new CenterlineKit(g, new boolean[g.size()]);
    }

    private static SkelNet net(CenterlineKit kit) {
        CenterlineKit k = new CenterlineKit(kit.grid, kit.mask);
        Region r = k.largest();
        return SkelNet.of(r, Math.max(CenterlineFill.PRUNE_MIN_MM, CenterlineFill.PRUNE_WIDTHS * r.medianWidthMm), 0.3);
    }

    private static int[] degrees(SkelNet n) {
        int[] deg = new int[n.nodes];
        for (int e = 0; e < n.edgeCount(); e++) {
            deg[n.edgeA[e]]++;
            deg[n.edgeB[e]]++;
        }
        return deg;
    }

    public void testStaircaseBecomesStraight() {
        CenterlineKit kit = canvas(40, 10);
        CenterlineKit.pixelLine(kit.mask, kit.grid, 10, 20, 390, 74);
        SkelNet n = net(kit);
        Check.equal(1, n.edgeCount(), "eine Kante");
        Polyline p = n.edges.get(0);
        double ax = kit.grid.cx(10);
        double ay = kit.grid.cy(20);
        double bx = kit.grid.cx(390);
        double by = kit.grid.cy(74);
        for (int i = 0; i < p.size(); i++) {
            Check.atMost(0.05, Geo.distToSegment(p.x(i), p.y(i), ax, ay, bx, by), "auf der Geraden");
        }
        Check.atMost(6, p.size(), "vereinfacht");
    }

    public void testTeeJunctionSitsOnBar() {
        CenterlineKit kit = canvas(24, 24);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.7, 2, 6, 22, 6);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.7, 12, 6, 12, 22);
        SkelNet n = net(kit);
        int[] deg = degrees(n);
        int junctions = 0;
        for (int v = 0; v < n.nodes; v++) {
            if (deg[v] >= 3) {
                junctions++;
                Check.near(6.0, n.nodeY[v], 0.06, "Verzweigung auf der Balkenmitte");
                Check.near(12.0, n.nodeX[v], 0.1, "Verzweigung über dem Stiel");
            }
        }
        Check.equal(1, junctions, "eine Verzweigung");
    }

    public void testShallowCrossingIsOneNodeAtIntersection() {
        for (int deg : new int[]{15, 25, 45}) {
            CenterlineKit kit = canvas(50, 30);
            double a = Math.toRadians(deg / 2.0);
            double dx = 20 * Math.cos(a);
            double dy = 20 * Math.sin(a);
            CenterlineKit.stroke(kit.mask, kit.grid, 0.5, 25 - dx, 15 - dy, 25 + dx, 15 + dy);
            CenterlineKit.stroke(kit.mask, kit.grid, 0.5, 25 - dx, 15 + dy, 25 + dx, 15 - dy);
            SkelNet n = net(kit);
            int[] d = degrees(n);
            int four = -1;
            for (int v = 0; v < n.nodes; v++) {
                Check.isTrue(d[v] == 1 || d[v] == 4, deg + "°: nur Enden und eine Kreuzung, Grad " + d[v]);
                four = d[v] == 4 ? v : four;
            }
            Check.isTrue(four >= 0, deg + "°: Kreuzung vorhanden");
            // Längs der Winkelhalbierenden wirkt ein seitlicher Fehler e als e / sin(Winkel/2).
            double tol = 0.05 / Math.sin(a);
            Check.atMost(tol, Math.abs(n.nodeX[four] - 25), deg + "°: am Schnittpunkt (längs)");
            Check.atMost(0.05, Math.abs(n.nodeY[four] - 15), deg + "°: am Schnittpunkt (quer)");
        }
    }

    public void testLadderRungIsNoCrossing() {
        CenterlineKit kit = canvas(20, 24);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.6, 8, 2, 8, 22);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.6, 11, 2, 11, 22);
        CenterlineKit.stroke(kit.mask, kit.grid, 0.6, 8, 12, 11, 12);
        SkelNet n = net(kit);
        int[] d = degrees(n);
        int three = 0;
        for (int v = 0; v < n.nodes; v++) {
            three += d[v] == 3 ? 1 : 0;
        }
        Check.equal(2, three, "zwei Verzweigungen, durch die Sprosse verbunden");
    }

    public void testWideStrokeEndsReachTheCap() {
        CenterlineKit kit = canvas(30, 10);
        CenterlineKit.stroke(kit.mask, kit.grid, 1.2, 5, 5, 25, 5);
        SkelNet n = net(kit);
        double minX = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        for (int v = 0; v < n.nodes; v++) {
            minX = Math.min(minX, n.nodeX[v]);
            maxX = Math.max(maxX, n.nodeX[v]);
        }
        // Rundes Ende bei 4,4 bzw. 25,6; der Faden (halbe Breite 0,2) endet innen am Rand.
        Check.atMost(4.9, minX, "linkes Ende verlängert");
        Check.atLeast(25.1, maxX, "rechtes Ende verlängert");
        Check.atLeast(4.5, minX, "nicht über den Rand hinaus");
        Check.atMost(25.5, maxX, "nicht über den Rand hinaus");
    }

    public void testStitchedChainsHaveNoStubs() {
        // Zickzack mit engen Kehren: Die Toleranz zerlegt die Ecken in kurze Stiche.
        Polyline p = new Polyline();
        for (int k = 0; k < 12; k++) {
            p.add(k * 0.8, (k % 2) * 1.5);
            p.add(k * 0.8 + 0.1, (k % 2) * 1.5 + 0.05);
        }
        Polyline s = CenterlineStitch.run(p, 2.0, 0.1, 3.4, 0.3);
        Check.near(0, Geo.dist(s.x(0), s.y(0), p.x(0), p.y(0)), 1e-12, "Anfang exakt");
        Check.near(0, Geo.dist(s.lastX(), s.lastY(), p.lastX(), p.lastY()), 1e-12, "Ende exakt");
        for (int i = 1; i < s.size(); i++) {
            Check.atLeast(0.3, Geo.dist(s.x(i - 1), s.y(i - 1), s.x(i), s.y(i)), "Stich " + i);
            Check.atMost(3.4, Geo.cheb(s.x(i - 1), s.y(i - 1), s.x(i), s.y(i)), "Maschinengrenze");
        }
    }
}
