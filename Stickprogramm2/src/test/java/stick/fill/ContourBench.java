package stick.fill;

import stick.image.Analysis;
import stick.settings.LayerStyle;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Qualitätstabelle der Ring- und Spiralfüllung auf den Prüfformen und echten
 * Musterbildern, dazu Kontrollbilder. Kein Test (läuft zu lange für jede Runde):
 * {@code MAIN=stick.fill.ContourBench ARGS="<ausgabeordner> [samples-ordner]"}.
 */
public final class ContourBench {

    private ContourBench() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "png");
        Path samples = Path.of(args.length > 1 ? args[1] : "samples");
        boolean real = args.length > 1;
        for (int mode = 0; mode < 2; mode++) {
            boolean spiral = mode == 1;
            System.out.println();
            System.out.println(spiral ? "## Spirale" : "## Konzentrisch");
            System.out.println(ContourKit.header());
            // Jeder Lauf bekommt frische Flächen: das Kostenraster merkt sich Genähtes.
            List<ContourKit.Case> all = new ArrayList<>();
            all.add(ContourKit.disc());
            all.add(ContourKit.donut());
            all.add(ContourKit.ushape());
            all.add(ContourKit.comb());
            all.add(ContourKit.dumbbell());
            all.add(ContourKit.plus());
            all.add(ContourKit.line(0.1));
            all.add(ContourKit.line(0.5));
            all.add(ContourKit.touchingBorder());
            all.add(ContourKit.neck());
            all.add(ContourKit.bigDisc());
            if (real) {
                Analysis logo = ContourKit.analyze(samples.resolve("logo.png"), 100);
                for (int l = 0; l < logo.labels.count(); l++) {
                    all.add(ContourKit.layerCase("logo Ebene " + l, logo, l));
                }
                Analysis dragon = ContourKit.analyze(samples.resolve("drache.png"), 120);
                all.add(ContourKit.layerCase("Drache rot", dragon, redLayer(dragon)));
            }
            for (ContourKit.Case c : all) {
                LayerStyle style = new LayerStyle();
                double[] start = ContourKit.corner(c);
                ContourKit.Metrics m = ContourKit.measure(c, spiral, start, start, style);
                System.out.println(m.row());
                String file = (spiral ? "spiral_" : "contour_") + c.name.replaceAll("[^A-Za-z0-9]+", "_") + ".png";
                double ppm = Math.min(20, 1800 / Math.max(c.region.bounds[2] - c.region.bounds[0], 1));
                ContourKit.render(c, m.path, out.resolve(file), ppm);
            }
        }
    }

    /** Ebene mit dem rötesten Garn. */
    private static int redLayer(Analysis a) {
        int best = 0;
        double bestScore = -1e9;
        for (int l = 0; l < a.labels.count(); l++) {
            int rgb = a.labels.rgb(l);
            double score = ((rgb >> 16) & 0xFF) - 0.5 * (((rgb >> 8) & 0xFF) + (rgb & 0xFF));
            if (score > bestScore) {
                bestScore = score;
                best = l;
            }
        }
        return best;
    }
}
