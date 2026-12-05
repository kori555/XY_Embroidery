package stick.plan;

import java.util.Locale;
import java.util.SplittableRandom;

import stick.image.LabelMap;
import stick.raster.Grid;
import stick.settings.Settings;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Kein Test: misst den Eigenaufwand der Planung (ohne Zeit in den Generatoren) für
 * {@code farben × inseln} Scheiben (Voreinstellung 120 × 80 mm = 1200 × 800 Pixel).
 *
 * <pre>PlannerBench [farben inseln wiederholungen [breiteMm höheMm]]</pre>
 */
public final class PlannerBench {

    private PlannerBench() {
    }

    public static void main(String[] args) {
        int colours = args.length > 0 ? Integer.parseInt(args[0]) : 3;
        int perColour = args.length > 1 ? Integer.parseInt(args[1]) : 50;
        int runs = args.length > 2 ? Integer.parseInt(args[2]) : 5;
        double w = args.length > 4 ? Double.parseDouble(args[3]) : 120;
        double h = args.length > 4 ? Double.parseDouble(args[4]) : 80;
        LabelMap lm = islands(colours, perColour, w, h);
        for (int r = 0; r < runs; r++) {
            double[] t = measure(lm);
            System.out.printf(Locale.ROOT, "Lauf %d: gesamt %.0f ms, Generatoren %.0f ms, Planung %.0f ms, %d Einstiche%n",
                    r + 1, t[0], t[1], t[0] - t[1], (long) t[2]);
        }
    }

    /** {gesamt ms, davon Generatoren ms, Einstiche}. */
    static double[] measure(LabelMap lm) {
        long[] fill = new long[1];
        long t0 = System.nanoTime();
        Plan p = DesignPlanner.plan(lm, new Settings(), Cancel.NEVER, Progress.NONE, PlannerFixtures.timed(fill));
        long t = System.nanoTime() - t0;
        return new double[]{t / 1e6, fill[0] / 1e6, p.stitches.needleCount()};
    }

    /**
     * Scheiben (Radius 1,5–3,2 mm) auf einem gerüttelten Gitter, Farben reihum — jede
     * Farbe bekommt {@code perColour} Inseln, Nachbarn anderer Farben berühren sich teils.
     */
    static LabelMap islands(int colours, int perColour, double wMm, double hMm) {
        Grid g = new Grid((int) Math.round(wMm * 10), (int) Math.round(hMm * 10), 10);
        int n = colours * perColour;
        int cols = (int) Math.ceil(Math.sqrt(n * wMm / hMm));
        int rows = (int) Math.ceil((double) n / cols);
        double cw = wMm / cols;
        double ch = hMm / rows;
        SplittableRandom rnd = new SplittableRandom(42);
        int[] lab = new int[g.size()];
        java.util.Arrays.fill(lab, -1);
        for (int k = 0; k < n; k++) {
            double cx = (k % cols + 0.5) * cw + (rnd.nextDouble() - 0.5) * cw * 0.3;
            double cy = (k / cols + 0.5) * ch + (rnd.nextDouble() - 0.5) * ch * 0.3;
            double r = 1.5 + rnd.nextDouble() * 1.7;
            int colour = k % colours;
            for (int j = Math.max(0, g.row(cy - r)); j <= Math.min(g.h - 1, g.row(cy + r)); j++) {
                for (int i = Math.max(0, g.col(cx - r)); i <= Math.min(g.w - 1, g.col(cx + r)); i++) {
                    if (Math.hypot(g.cx(i) - cx, g.cy(j) - cy) <= r) {
                        lab[g.index(i, j)] = colour;
                    }
                }
            }
        }
        int[] rgb = new int[colours];
        for (int c = 0; c < colours; c++) {
            rgb[c] = java.awt.Color.HSBtoRGB((float) c / colours, 0.7f, 0.75f) & 0xFFFFFF;
        }
        return LabelMap.of(g, lab, rgb);
    }
}
