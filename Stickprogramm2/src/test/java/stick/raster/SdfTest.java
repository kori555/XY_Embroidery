package stick.raster;

import stick.geom.Polyline;
import stick.testkit.Check;

import java.util.List;

public class SdfTest {

    /** Kreisscheibe: alle Pixel, deren Mitte höchstens r mm vom Mittelpunkt liegt. */
    static boolean[] disc(Grid g, double cx, double cy, double r) {
        boolean[] m = new boolean[g.size()];
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                m[j * g.w + i] = Math.hypot(g.cx(i) - cx, g.cy(j) - cy) <= r;
            }
        }
        return m;
    }

    public void testDiscZeroCrossingAndSign() {
        Grid g = new Grid(140, 130, 10, 3, -2);
        double cx = 3 + 7.03;
        double cy = -2 + 6.41;
        double r = 5.0;
        boolean[] m = disc(g, cx, cy, r);
        FloatField f = Sdf.of(m, g, 0.7);
        for (int p = 0; p < m.length; p++) {
            double d = Math.hypot(g.cx(p % g.w) - cx, g.cy(p / g.w) - cy);
            if (d < r - 0.15) {
                Check.isTrue(f.v[p] > 0, "innen positiv");
            } else if (d > r + 0.15) {
                Check.isTrue(f.v[p] < 0, "außen negativ");
            }
        }
        List<Polyline> loops = MarchingSquares.contours(f, 0);
        Check.equal(1, loops.size(), "ein Umriss");
        double worst = 0;
        for (int k = 0; k < loops.get(0).size(); k++) {
            double rad = Math.hypot(loops.get(0).x(k) - cx, loops.get(0).y(k) - cy);
            worst = Math.max(worst, Math.abs(rad - r));
        }
        Check.atMost(0.05, worst, "Radius der Nulllinie");
        System.out.printf("       Scheibe r=5 mm: größte Radiusabweichung der Nulllinie %.4f mm%n", worst);
        // Die Kegelspitze in der Mitte flachen Pixelraster und Glättung um knapp 0,1 mm ab.
        Check.near(r, f.sample(cx, cy), 0.2, "Wert in der Mitte ≈ Radius");
        Check.near(-2.0, f.sample(cx + r + 2, cy), 0.08, "Wert 2 mm außerhalb");
    }

    public void testUnsmoothedValuesOnPixelEdges() {
        Grid g = new Grid(10, 10, 10);
        boolean[] m = new boolean[100];
        for (int j = 3; j < 7; j++) {
            for (int i = 2; i < 8; i++) {
                m[j * 10 + i] = true;
            }
        }
        FloatField f = Sdf.of(m, g, 0);
        Check.near(0.05, f.get(2, 4), 1e-6, "Randpixel innen: halbe Pixelbreite");
        Check.near(-0.05, f.get(1, 4), 1e-6, "Randpixel außen");
        Check.near(0.15, f.get(3, 4), 1e-6, "zweite Reihe");
        Check.near(0.0, f.sample(0.2, 0.45), 1e-6, "Null auf der Pixelkante");
    }

    public void testBorderAndDegenerateMasks() {
        Grid g = new Grid(6, 4, 10);
        boolean[] full = new boolean[24];
        java.util.Arrays.fill(full, true);
        FloatField f = Sdf.of(full, g, 0.7);
        for (float v : f.v) {
            Check.isTrue(v > 0, "volle Maske innen");
        }
        FloatField e = Sdf.of(new boolean[24], g, 0.7);
        for (float v : e.v) {
            Check.isTrue(v < 0 && Float.isFinite(v), "leere Maske endlich negativ");
        }
    }
}
