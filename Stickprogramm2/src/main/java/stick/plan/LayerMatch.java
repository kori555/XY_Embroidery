package stick.plan;

import stick.image.ColorUtil;
import stick.image.LabelMap;
import stick.settings.LayerOverride;
import stick.settings.LayerStyle;
import stick.settings.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordnet die Einstellungen einzelner Ebenen ({@link LayerOverride}) den Farbebenen einer
 * Analyse zu.
 *
 * <p>Schlüssel ist die Analysefarbe. Die verschiebt sich aber um ein paar Stufen, sobald
 * sich Größe, Farbanzahl oder Toleranz ändern — dann gingen ausgeschaltete Ebenen,
 * Garnfarben, Namen, Reihenfolge und eigene Stile stillschweigend verloren. Deshalb
 * gilt: erst exakte Farbgleichheit, dann die nächste noch freie Abweichung bis
 * {@link #MATCH_DE}; jede Abweichung gehört höchstens einer Ebene.</p>
 */
public final class LayerMatch {

    /** Größter Farbabstand ΔE (Lab), bei dem eine Abweichung ihrer Ebene noch folgt. */
    public static final double MATCH_DE = 12;

    private LayerMatch() {
    }

    /** Je Ebene der Analyse die zugeordnete Abweichung oder {@code null}. */
    public static LayerOverride[] match(Settings s, LabelMap labels) {
        int[] rgb = new int[labels.count()];
        for (int l = 0; l < rgb.length; l++) {
            rgb[l] = labels.rgb(l);
        }
        return match(s, rgb);
    }

    /** Wie {@link #match(Settings, LabelMap)} für eine Liste von Ebenenfarben. */
    public static LayerOverride[] match(Settings s, int[] layerRgb) {
        LayerOverride[] out = new LayerOverride[layerRgb.length];
        List<LayerOverride> overrides = s.layers;
        if (overrides.isEmpty() || layerRgb.length == 0) {
            return out;
        }
        // Alle Paare unter der Schwelle, sortiert nach Abstand, dann Ebene, dann Liste:
        // gierig zuordnen ergibt bei gleichen Eingaben immer dasselbe.
        List<double[]> pairs = new ArrayList<>();
        double[][] labLayer = new double[layerRgb.length][];
        for (int l = 0; l < layerRgb.length; l++) {
            labLayer[l] = ColorUtil.lab(layerRgb[l] & 0xFFFFFF);
        }
        for (int o = 0; o < overrides.size(); o++) {
            int orgb = overrides.get(o).rgb & 0xFFFFFF;
            double[] lab = ColorUtil.lab(orgb);
            for (int l = 0; l < layerRgb.length; l++) {
                double d = orgb == (layerRgb[l] & 0xFFFFFF) ? 0 : ColorUtil.dist(lab, labLayer[l]);
                if (d <= MATCH_DE) {
                    pairs.add(new double[]{d, l, o});
                }
            }
        }
        pairs.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0])
                : a[1] != b[1] ? Double.compare(a[1], b[1]) : Double.compare(a[2], b[2]));
        boolean[] used = new boolean[overrides.size()];
        for (double[] p : pairs) {
            int l = (int) p[1];
            int o = (int) p[2];
            if (out[l] == null && !used[o]) {
                out[l] = overrides.get(o);
                used[o] = true;
            }
        }
        return out;
    }

    /** Wirksamer Stil einer Ebene mit dieser (evtl. fehlenden) Abweichung. */
    public static LayerStyle style(Settings s, LayerOverride o) {
        return o != null && o.style != null ? o.style : s.style;
    }
}
