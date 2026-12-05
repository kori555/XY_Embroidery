package stick.fill;

import stick.raster.Grid;
import stick.raster.Labeling;
import stick.settings.LayerStyle;
import stick.testkit.Check;

import java.util.SplittableRandom;

/** Zufällige Klecks-Formen (fester Startwert) in beiden Arten und mehreren Reihenabständen. */
public class ContourRandomShapesTest {

    public void testRandomBlobsStayWithinMachineLimits() {
        SplittableRandom rnd = new SplittableRandom(20260925L);
        double worstCoverage = 1;
        for (int shape = 0; shape < 12; shape++) {
            Grid g = ContourKit.grid(40, 30);
            boolean[] m = new boolean[g.size()];
            int parts = 2 + rnd.nextInt(5);
            for (int k = 0; k < parts; k++) {
                double x = 8 + rnd.nextDouble() * 24;
                double y = 6 + rnd.nextDouble() * 18;
                if (rnd.nextBoolean()) {
                    ContourKit.disc(m, g, x, y, 1 + rnd.nextDouble() * 6, true);
                } else {
                    ContourKit.rect(m, g, x - 1 - rnd.nextDouble() * 6, y - 0.5 - rnd.nextDouble() * 3,
                            x + 1 + rnd.nextDouble() * 6, y + 0.5 + rnd.nextDouble() * 3, true);
                }
            }
            if (rnd.nextBoolean()) {
                ContourKit.disc(m, g, 8 + rnd.nextDouble() * 24, 6 + rnd.nextDouble() * 18, 0.5 + rnd.nextDouble() * 2, false);
            }
            if (Labeling.of(m, g.w, g.h, true).count == 0) {
                continue;
            }
            for (boolean spiral : new boolean[]{false, true}) {
                LayerStyle st = new LayerStyle();
                st.spacingMm = 0.3 + 0.1 * rnd.nextInt(6);
                ContourKit.Case c = ContourKit.synthetic("Klecks " + shape, g, m);
                double[] s = ContourKit.corner(c);
                ContourKit.Metrics r = ContourKit.measure(c, spiral, s, rnd.nextBoolean() ? s : null, st);
                String n = c.name + (spiral ? " Spirale" : " Ringe") + " Abstand " + st.spacingMm + ": ";
                Check.atMost(c.ctx.maxStepMm() + 1e-9, r.maxCheb, n + "größte Bewegung");
                Check.equal(0, r.shortStitches, n + "Stiche unter Mindestlänge");
                Check.atMost(1e-9, r.stats.travelBareMm, n + "Weg auf Stoff");
                Check.atMost(1.0, Math.hypot(r.path.x(0) - s[0], r.path.y(0) - s[1]), n + "Start");
                if (st.spacingMm <= 0.4) {
                    worstCoverage = Math.min(worstCoverage, r.coverage);
                    Check.atLeast(0.97, r.coverage, n + "Deckung");
                }
            }
        }
        System.out.printf(java.util.Locale.ROOT, "schlechteste Deckung (Abstand ≤ 0,4): %.4f%n", worstCoverage);
    }
}
