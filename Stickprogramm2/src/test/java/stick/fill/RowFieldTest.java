package stick.fill;

import stick.testkit.Check;

public class RowFieldTest {

    private static final double S = 0.4;

    public void testAngleConvention() {
        RowField h = RowField.linear(0, S);
        Check.near(5.0, h.phi(12, 5), 1e-12, "0°: φ = y, Reihen waagerecht");
        RowField v = RowField.linear(90, S);
        Check.near(7.0, v.phi(7, 3), 1e-12, "90°: φ = x, Reihen senkrecht");
        RowField d = RowField.linear(45, S);
        // Längs der Reihe bleibt φ gleich; 45° steigt auf dem Bildschirm nach rechts (y nimmt ab).
        Check.near(d.phi(10, 10), d.phi(11, 9), 1e-12, "45°: Reihe steigt nach rechts");
        Check.isTrue(Math.abs(d.phi(10, 10) - d.phi(11, 11)) > 1, "45°: quer dazu ändert sich φ");
    }

    public void testLinearLevelsGlobal() {
        RowField f = RowField.linear(30, S);
        for (int k = -5; k <= 5; k++) {
            double v = f.rowV(k, 3.7, Double.NaN);
            Check.near((k + 0.5) * S, v, 1e-12, "Reihe k liegt bei (k + ½)·Abstand vom Ursprung");
            Check.near((k + 0.5) * S, f.phi(f.x(3.7, v), f.y(3.7, v)), 1e-9, "φ auf der Reihe");
        }
    }

    public void testWaveClampAndGradient() {
        RowField wild = RowField.wave(0, S, 5, 10, false);
        Check.isTrue(wild.amplitude() < 5, "zu große Welle wird begrenzt");
        Check.near(10 * Math.sqrt(Math.pow(RowField.GRAD_MAX / RowField.GRAD_MIN, 2) - 1) / (2 * Math.PI),
                wild.amplitude(), 1e-9, "Grenze: |∇φ|-Verhältnis 1,25/0,8");
        gradientWithin(wild, "Welle");
        RowField mild = RowField.wave(20, S, 1.0, 10, false);
        Check.near(1.0, mild.amplitude(), 1e-12, "kleine Welle bleibt");
        gradientWithin(mild, "milde Welle");
        RowField zz = RowField.wave(0, S, 3, 10, true);
        Check.near(3.0, zz.amplitude(), 1e-12, "flacher Zickzack wird nicht begrenzt");
        gradientWithin(zz, "Zickzack");
        RowField steep = RowField.wave(0, S, 5, 2, true);
        Check.near(RowField.ZIGZAG_MAX_SLOPE * 2 / 4, steep.amplitude(), 1e-12, "steiler Zickzack: 4A/λ ≤ 3");
        // Spalten liegen längs der Reihe höchstens STEP_MM auseinander, auch in steilen Flanken.
        Check.atMost(RowField.STEP_MM + 1e-9, steep.columnStep() * Math.hypot(1, RowField.ZIGZAG_MAX_SLOPE),
                "Spaltenabstand längs der Zickzack-Reihe");
    }

    public void testNoiseGradientAndDeterminism() {
        RowField a = RowField.noise(15, S, 2.5, 12, 7);
        RowField b = RowField.noise(15, S, 2.5, 12, 7);
        RowField c = RowField.noise(15, S, 2.5, 12, 8);
        Check.near(a.phi(33.3, 21.1), b.phi(33.3, 21.1), 0, "gleicher Startwert, gleiches Feld");
        Check.isTrue(Math.abs(a.phi(33.3, 21.1) - c.phi(33.3, 21.1)) > 1e-6, "anderer Startwert, anderes Feld");
        gradientWithin(a, "Fluss");
        RowField strong = RowField.noise(0, S, 10, 2, 3);
        Check.isTrue(strong.amplitude() < 10, "zu starke Verbiegung wird begrenzt");
        gradientWithin(strong, "starker Fluss");
    }

    public void testNoiseRowsSolveLevel() {
        RowField f = RowField.noise(40, S, 2.5, 12, 1);
        for (int k = -60; k <= 60; k += 7) {
            double prev = Double.NaN;
            for (double u = -20; u <= 20; u += 0.5) {
                double v = f.rowV(k, u, prev);
                prev = v;
                Check.near((k + 0.5) * S, f.phi(f.x(u, v), f.y(u, v)), 2e-5, "Reihe liegt auf ihrem Niveau");
            }
        }
    }

    public void testWaveRowsAreTranslates() {
        RowField f = RowField.wave(0, S, 1.2, 8, false);
        double d0 = f.rowV(3, 1.3, Double.NaN) - f.rowV(2, 1.3, Double.NaN);
        double d1 = f.rowV(3, 5.9, Double.NaN) - f.rowV(2, 5.9, Double.NaN);
        Check.near(d0, d1, 1e-12, "Wellenreihen sind in v verschobene Kopien");
        Check.near(0.0, f.columnStep() * Math.round(4 / f.columnStep()) - 4, 1e-9,
                "halbe Periode ist ein Vielfaches des Spaltenabstands");
    }

    /** |∇φ| (numerisch) in [0,8; 1,25] und ∂φ/∂v &gt; 0 auf einem 60-mm-Feld. */
    private static void gradientWithin(RowField f, String what) {
        double h = 1e-4;
        double min = Double.MAX_VALUE;
        double max = 0;
        double minDv = Double.MAX_VALUE;
        for (double y = 0.13; y < 60; y += 0.37) {
            for (double x = 0.11; x < 60; x += 0.37) {
                double gx = (f.phi(x + h, y) - f.phi(x - h, y)) / (2 * h);
                double gy = (f.phi(x, y + h) - f.phi(x, y - h)) / (2 * h);
                double g = Math.hypot(gx, gy);
                min = Math.min(min, g);
                max = Math.max(max, g);
                minDv = Math.min(minDv, gx * f.nx + gy * f.ny);
            }
        }
        Check.atLeast(RowField.GRAD_MIN - 0.02, min, what + ": |∇φ| min");
        Check.atMost(RowField.GRAD_MAX + 0.02, max, what + ": |∇φ| max");
        Check.isTrue(minDv > 0, what + ": φ steigt quer zu den Reihen überall (" + minDv + ")");
    }
}
