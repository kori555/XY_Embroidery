package stick.fill;

import java.util.Locale;
import java.util.Map;

import stick.raster.Grid;
import stick.settings.LayerStyle;
import stick.stitch.StitchPath;

/**
 * Handlauf für Satin: alle Strichformen in allen Breiten messen und zeichnen
 * (kein Test). Aufruf: {@code MAIN=stick.fill.SatinProbe ARGS="[breite …]"}.
 */
public final class SatinProbe {

    /** Ausschnitte (Mitte x, y) für Nahaufnahmen der Verzweigungen. */
    private static final Map<String, double[]> ZOOM = Map.of(
            "y", new double[]{30, 26},
            "plus", new double[]{30, 25},
            "A", new double[]{30, 7, 23, 32, 37, 32, 41.5, 28.5},
            "S", new double[]{30, 26},
            "bogen", new double[]{11, 37},
            "rechteck", new double[]{9, 25});

    private SatinProbe() {
    }

    public static void main(String[] args) {
        double[] widths = args.length == 0 ? new double[]{1, 2, 3, 5} : new double[args.length];
        for (int i = 0; i < args.length; i++) {
            widths[i] = Double.parseDouble(args[i]);
        }
        Grid g = new Grid(600, 500, SatinKit.PPM);
        for (double w : widths) {
            for (Map.Entry<String, SatinKit.Shape> e : SatinKit.strokes(w).entrySet()) {
                SatinKit.Scene sc = new SatinKit.Scene(SatinKit.raster(e.getValue(), g), g);
                LayerStyle st = new LayerStyle();
                long t0 = System.nanoTime();
                StitchPath p = new SatinFill().generate(sc.region, st, sc.ctx, null, null);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                SatinKit.Metrics m = SatinKit.measure(p, sc, null);
                m.millis = ms;
                String name = String.format(Locale.ROOT, "fill-%s-%.0fmm", e.getKey(), w);
                System.out.println(name + ": " + m);
                SatinKit.renderDebug(p, sc, name, 20, null);
                SatinKit.renderThread(p, 0x1A2E8C, name + "-faden", 20);
                double[] z = ZOOM.get(e.getKey());
                for (int k = 0; z != null && k + 1 < z.length; k += 2) {
                    double r = 2 + 1.2 * w;
                    double[] box = {z[k] - r, z[k + 1] - r, z[k] + r, z[k + 1] + r};
                    SatinKit.renderDebug(p, sc, name + "-zoom" + k / 2, 80, box);
                    SatinKit.renderThread(p, 0x1A2E8C, name + "-zoom" + k / 2 + "-faden", 60, box, false);
                }
            }
        }
    }
}
