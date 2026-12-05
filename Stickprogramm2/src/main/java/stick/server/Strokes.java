package stick.server;

import stick.image.LabelMap;
import stick.raster.Edt;
import stick.raster.Labeling;
import stick.settings.FillType;
import stick.settings.LayerStyle;

/**
 * Schätzt je Farbebene, was „Automatisch“ daraus sticken wird — als Hinweis in der Ebenenliste,
 * bevor der Planer gelaufen ist.
 *
 * <p>Strichbreite je Insel = 4 × mittlerer Randabstand: für einen Strich der Breite w sind die
 * Randabstände gleichverteilt in [0, w/2], ihr Mittel ist w/4. Für kompakte Flecken ergibt das
 * etwa zwei Drittel des Durchmessers — sie sind aber ohnehin keine Striche. Ein einziges
 * Distanzfeld für alle Ebenen genügt: gemessen wird zum nächsten Randpixel irgendeiner Farbe,
 * und der Rand der eigenen Insel liegt immer am nächsten. Skelettieren wie in
 * {@link stick.fill.Region} wäre genauer, kostet aber eine Sekunde je großem Bild; die
 * Ebenenliste soll sofort erscheinen.</p>
 */
final class Strokes {

    /** Länglich heißt: mindestens dreimal so lang wie breit (wie die Automatik des Planers). */
    private static final double ELONGATED = 3.0;

    /** Messung je Insel (8-verbunden) und je Ebene; hängt nur von der Analyse ab. */
    record Islands(int[] layer, double[] areaMm2, double[] widthMm, double[] layerWidthMm) {
    }

    private Strokes() {
    }

    static Islands measure(LabelMap lm) {
        int w = lm.w;
        int h = lm.h;
        int[] lab = lm.labels;
        boolean[] inner = new boolean[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = y * w + x;
                int l = lab[p];
                inner[p] = l >= 0 && x > 0 && y > 0 && x < w - 1 && y < h - 1
                        && lab[p - 1] == l && lab[p + 1] == l && lab[p - w] == l && lab[p + w] == l;
            }
        }
        // Randpixel haben Abstand 0 zu sich selbst; ihr Mittelpunkt liegt 0,5 px vor der Kante.
        float[] dist = Edt.distanceToBackground(inner, w, h);
        Labeling comps = Labeling.ofLabels(lab, w, h, true);
        double[] sum = new double[comps.count];
        double[] layerSum = new double[lm.count()];
        for (int p = 0; p < lab.length; p++) {
            if (lab[p] >= 0) {
                double d = dist[p] + 0.5;
                sum[comps.labels[p]] += d;
                layerSum[lab[p]] += d;
            }
        }
        double mmPerPx = lm.grid.mmPerPx();
        int n = 0;
        for (int c = 0; c < comps.count; c++) {
            if (lab[comps.first[c]] >= 0) {
                n++;
            }
        }
        int[] layer = new int[n];
        double[] area = new double[n];
        double[] width = new double[n];
        for (int c = 0, k = 0; c < comps.count; c++) {
            int l = lab[comps.first[c]];
            if (l >= 0) {
                layer[k] = l;
                area[k] = comps.area[c] * mmPerPx * mmPerPx;
                width[k] = 4 * sum[c] / comps.area[c] * mmPerPx;
                k++;
            }
        }
        double[] layerWidth = new double[lm.count()];
        for (int l = 0; l < layerWidth.length; l++) {
            layerWidth[l] = lm.pixels(l) == 0 ? 0 : 4 * layerSum[l] / lm.pixels(l) * mmPerPx;
        }
        return new Islands(layer, area, width, layerWidth);
    }

    /** Fläche (mm²) je Stichart, die „Automatisch“ auf den Inseln einer Ebene wählen dürfte (Index = ordinal). */
    static double[] autoMix(Islands is, int layer, LayerStyle style) {
        double[] mix = new double[FillType.values().length];
        for (int k = 0; k < is.layer().length; k++) {
            if (is.layer()[k] == layer) {
                mix[suggest(is.widthMm()[k], is.areaMm2()[k], style).ordinal()] += is.areaMm2()[k];
            }
        }
        return mix;
    }

    /** Regel der Automatik für eine Insel: dünn → Mittellinie, schmal und länglich → Satin, sonst Tatami. */
    static FillType suggest(double widthMm, double areaMm2, LayerStyle style) {
        if (widthMm < style.centerlineMaxWidthMm) {
            return FillType.CENTERLINE;
        }
        boolean elongated = areaMm2 > ELONGATED * widthMm * widthMm;
        return widthMm < style.satinMaxWidthMm && elongated ? FillType.SATIN : FillType.TATAMI;
    }
}
