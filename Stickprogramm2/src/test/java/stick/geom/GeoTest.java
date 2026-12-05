package stick.geom;

import stick.testkit.Check;

public class GeoTest {

    public void testDistances() {
        Check.near(5, Geo.dist(0, 0, 3, 4), 1e-12, "euklidisch");
        Check.near(4, Geo.cheb(0, 0, 3, -4), 1e-12, "Tschebyschew");
        Check.near(1, Geo.distToSegment(1, 1, 0, 0, 2, 0), 1e-12, "Lot auf Strecke");
        Check.near(Math.sqrt(2), Geo.distToSegment(3, 1, 0, 0, 2, 0), 1e-12, "hinter dem Ende");
    }

    public void testRdpKeepsCornerAndEnds() {
        Polyline p = new Polyline();
        for (int i = 0; i <= 100; i++) {
            p.add(i * 0.1, 0.01 * Math.sin(i));
        }
        for (int i = 1; i <= 100; i++) {
            p.add(10 + 0.01 * Math.cos(i), i * 0.1);
        }
        Polyline s = Geo.rdp(p, 0.05);
        Check.equal(3, s.size(), "Ecke und Enden bleiben");
        Check.near(10, s.x(1), 0.02, "Ecke x");
        Check.near(p.lastY(), s.lastY(), 0, "Endpunkt exakt");
    }

    public void testRdpClosedSquare() {
        Polyline sq = Geo.densify(square(4), 0.1);
        Check.isTrue(sq.closed, "densify erhält geschlossen");
        Polyline s = Geo.rdp(sq, 0.01);
        Check.isTrue(s.closed, "bleibt geschlossen");
        Check.equal(4, s.size(), "vier Ecken");
    }

    public void testRdpLongInputIsIterative() {
        Polyline p = new Polyline(400_001);
        for (int i = 0; i <= 400_000; i++) {
            p.add(i * 0.001, Math.sin(i * 0.37) * 0.5);
        }
        Polyline s = Geo.rdp(p, 1e-6);
        Check.atLeast(1000, s.size(), "zackiger Zug bleibt fein");
    }

    public void testChaikinKeepsEndpoints() {
        Polyline p = Polyline.of(0, 0, 5, 0, 5, 5);
        Polyline c = Geo.chaikin(p, 2);
        Check.near(0, c.x(0), 0, "Start x");
        Check.near(5, c.lastY(), 0, "Ende y");
        Check.isTrue(c.length() < p.length(), "Ecke abgeschnitten");
        Polyline closed = Geo.chaikin(square(4), 1);
        Check.isTrue(closed.closed, "geschlossen bleibt geschlossen");
        Check.equal(8, closed.size(), "zwei Punkte je Kante");
    }

    public void testResampleEven() {
        Polyline r = Geo.resampleEven(Polyline.of(0, 0, 10, 0), 3);
        Check.equal(5, r.size(), "ceil(10/3) = 4 Stücke");
        for (int i = 1; i < r.size(); i++) {
            Check.near(2.5, r.x(i) - r.x(i - 1), 1e-12, "gleich lang");
        }
        Polyline c = Geo.resampleEven(square(4), 3);
        Check.equal(7, c.size(), "Umfang 16 → 6 Stücke");
        Check.near(0, Geo.dist(c.x(0), c.y(0), c.lastX(), c.lastY()), 1e-12, "zurück am Start");
    }

    public void testPointAtNearestSlice() {
        Polyline sq = square(4);
        double[] cum = Geo.arcLengths(sq);
        Check.equal(5, cum.length, "Schlusskante zählt mit");
        Check.near(16, cum[4], 1e-12, "Umfang");
        double[] q = new double[2];
        Geo.pointAt(sq, cum, 14, q);
        Check.near(0, q[0], 1e-12, "auf der Schlusskante x");
        Check.near(2, q[1], 1e-12, "auf der Schlusskante y");
        double[] n = Geo.nearest(sq, 2, -1);
        Check.near(2, n[2], 1e-12, "Bogenlänge der Projektion");
        Check.near(1, n[3], 1e-12, "Abstand");
        Polyline s = Geo.slice(sq, cum, 14, 18);
        Check.near(4, s.length(), 1e-9, "Stück über den Startpunkt");
        Check.near(0, s.x(0), 1e-12, "beginnt bei s = 14");
        Check.near(2, s.lastX(), 1e-12, "endet bei s = 2");
    }

    public void testIntersectionAreaContains() {
        Check.isTrue(Geo.segmentsIntersect(0, 0, 2, 2, 0, 2, 2, 0), "Kreuzung");
        Check.isFalse(Geo.segmentsIntersect(0, 0, 1, 0, 0, 1, 1, 1), "parallel");
        Check.isTrue(Geo.segmentsIntersect(0, 0, 2, 0, 1, 0, 3, 0), "kollinear überlappend");
        Polyline sq = square(4);
        Check.isTrue(Geo.intersects(sq, 2, 2, 2, 10), "verlässt das Quadrat");
        Check.isFalse(Geo.intersects(sq, 1, 1, 3, 3), "ganz innen");
        Check.near(16, Geo.signedArea(sq), 1e-12, "im Bild im Uhrzeigersinn positiv");
        Check.isTrue(Geo.contains(sq, 1, 3), "innen");
        Check.isFalse(Geo.contains(sq, 5, 1), "außen");
    }

    /** Quadrat (0,0)–(s,s), auf dem Bildschirm im Uhrzeigersinn, geschlossen. */
    static Polyline square(double s) {
        Polyline p = Polyline.of(0, 0, s, 0, s, s, 0, s);
        p.closed = true;
        return p;
    }
}
