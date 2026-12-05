package stick.fill;

import stick.raster.Grid;
import stick.raster.Morph;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.settings.OutlineType;

import java.util.ArrayList;
import java.util.List;

/**
 * Welche Generator-Klasse welche Stichart stickt, und wie „Automatisch" entscheidet.
 *
 * <p>Jeder Aufruf liefert eine neue Instanz: Generatoren dürfen sich Rechenfelder
 * merken, und eine abgebrochene Planung kann noch laufen, während die nächste schon
 * beginnt — geteilte Instanzen wären dann nicht threadsicher.</p>
 */
public final class Fills {

    /**
     * Mindestverhältnis Fläche / größte Breite², ab dem eine schmale Fläche als
     * „länglich" gilt (Strich der Länge L und Breite w: L/w). Eine Kreisscheibe hat
     * π/4 ≈ 0,8, ein Strich dreimal so lang wie breit 3.
     */
    public static final double ELONGATED = 3.0;
    /** Faktor, um den eine Strichbreite von der Schwelle abweichen muss, um eigen entschieden zu werden. */
    public static final double LINE_HYSTERESIS = 1.5;
    /** Halbe Breite des Bands um die Mittellinie, das ein Laufstich darauf abdeckt (mm). */
    public static final double LINE_BAND_MM = 0.15;
    /**
     * Breite des Randbands, das eine Kontur abdeckt (mm): Ihr Faden läuft
     * {@link OutlineRun#INSET_MM} innerhalb des Rands, halbe Fadenbreite nach innen,
     * dazu 0,05 mm Reserve für die Stichsehnen.
     */
    public static final double OUTLINE_BAND_MM = OutlineRun.INSET_MM + FillContext.THREAD_MM / 2 + 0.05;

    private Fills() {
    }

    /** Generator für eine konkrete Stichart (nicht AUTO, nicht NONE). */
    public static FillGenerator generatorFor(FillType type) {
        return switch (type) {
            case TATAMI, CROSS, WAVE, ZIGZAG, NOISE -> new TatamiFill();
            case CONCENTRIC -> new ContourFill();
            case SPIRAL -> new SpiralFill();
            case SATIN -> new SatinFill();
            case CENTERLINE -> new CenterlineFill();
            case OUTLINE -> new OutlineRun();
            case AUTO, NONE -> throw new IllegalArgumentException(
                    "Für „" + type.label + "“ gibt es keinen Generator — vorher auflösen bzw. überspringen.");
        };
    }

    /**
     * Löst {@link FillType#AUTO} für eine Fläche auf; andere Typen kommen unverändert zurück.
     *
     * <p>Regel: typische Strichbreite (Median auf dem Skelett) unter
     * {@link LayerStyle#centerlineMaxWidthMm} → Mittellinie; sind auch die breiten
     * Stellen (90 % der Skelettpunkte) schmaler als {@link LayerStyle#satinMaxWidthMm}
     * und ist die Fläche länglich → Satin; sonst Tatami. Median und 90-%-Wert statt der
     * Maximalbreite, weil Kreuzungen und Kleckse an Linien die größte Breite weit über
     * die Strichstärke heben — ein breiter Körper mit schmalen Ausläufern hat aber ein
     * hohes 90-%-Maß und bleibt Tatami.</p>
     */
    public static FillType resolveAuto(Region region, LayerStyle style) {
        if (style.fill != FillType.AUTO) {
            return style.fill;
        }
        if (region.medianWidthMm < style.centerlineMaxWidthMm) {
            return FillType.CENTERLINE;
        }
        double w = Math.max(region.p90WidthMm, 1e-6);
        if (region.p90WidthMm <= style.satinMaxWidthMm && region.areaMm2 / (w * w) > ELONGATED) {
            return FillType.SATIN;
        }
        return FillType.TATAMI;
    }

    /**
     * Löst „Automatisch" für alle Flächen einer Ebene gemeinsam auf.
     *
     * <p>Gleich dicke Striche einer Zeichnung sollen gleich gestickt werden. Liegt ihre
     * Breite nahe an der Schwelle zwischen Mittellinie und Satin, entschiede die Regel
     * je Fläche nach Messrauschen mal so, mal so. Deshalb entscheidet für alle
     * Linienflächen der Ebene die flächengewichtete mittlere Strichbreite; nur Flächen,
     * die um mehr als {@link #LINE_HYSTERESIS} davon abweichen, behalten ihre eigene Wahl.
     * Tatami-Flächen bleiben unberührt.</p>
     */
    public static FillType[] resolveLayer(List<Region> regions, LayerStyle style) {
        FillType[] types = new FillType[regions.size()];
        List<double[]> lines = new ArrayList<>();
        for (int i = 0; i < types.length; i++) {
            Region r = regions.get(i);
            types[i] = resolveAuto(r, style);
            if (style.fill == FillType.AUTO && (types[i] == FillType.CENTERLINE || types[i] == FillType.SATIN)) {
                lines.add(new double[]{r.medianWidthMm, r.areaMm2});
            }
        }
        if (lines.isEmpty()) {
            return types;
        }
        lines.sort((a, b) -> Double.compare(a[0], b[0]));
        double half = 0;
        for (double[] l : lines) {
            half += l[1] / 2;
        }
        double acc = 0;
        double typical = lines.get(lines.size() - 1)[0];
        for (double[] l : lines) {
            acc += l[1];
            if (acc >= half) {
                typical = l[0];
                break;
            }
        }
        double limit = style.centerlineMaxWidthMm;
        FillType common = typical < limit ? FillType.CENTERLINE : FillType.SATIN;
        for (int i = 0; i < types.length; i++) {
            if (types[i] != FillType.CENTERLINE && types[i] != FillType.SATIN) {
                continue;
            }
            double m = regions.get(i).medianWidthMm;
            boolean clearlyThin = m < limit / LINE_HYSTERESIS;
            boolean clearlyWide = m > limit * LINE_HYSTERESIS;
            types[i] = clearlyThin ? FillType.CENTERLINE : clearlyWide ? FillType.SATIN : common;
        }
        return types;
    }

    /** Generator für den Rand, oder {@code null} bei {@link OutlineType#NONE}. */
    public static FillGenerator outlineFor(OutlineType type) {
        return switch (type) {
            case NONE -> null;
            case RUN, TRIPLE -> new OutlineRun();
            case SATIN -> new SatinBorder();
        };
    }

    /** Generator der Unterlage. */
    public static FillGenerator underlay() {
        return new UnderlayFill();
    }

    /**
     * Bekommt diese Stichart eine Unterlage? Nur die flächigen Reihen- und
     * Konturfüllungen: Satin stickt seine Mittellinie selbst voraus, und unter Linien
     * und Konturen gäbe die Tatami-Unterlage nur sichtbare Stiche.
     */
    public static boolean takesUnderlay(FillType type) {
        return type.covers && type != FillType.SATIN;
    }

    /**
     * Die Pixel der Fläche, die die Naht einer nicht deckenden Stichart wirklich
     * abdeckt (Maske auf {@code region.grid}); {@code null} bei deckenden Sticharten —
     * dort deckt die Füllung die ganze Fläche.
     *
     * <ul>
     *   <li>Mittellinie, und Kontur eines Strichs ohne eigene Konturlinie (dort stickt
     *       {@link OutlineRun} die Mittellinie): das Skelett, um {@link #LINE_BAND_MM}
     *       verbreitert.</li>
     *   <li>Kontur: das Randband bis {@link #OUTLINE_BAND_MM} Randabstand, an allen
     *       Rändern, auch um Löcher.</li>
     * </ul>
     * <p>Die Wegplanung zählt nur diese Pixel als von der Ebene verdeckt. Sonst liefe
     * eine Verbindung etwa von der Außenkontur quer über die leere Fläche zu einem Loch
     * und gälte als verdeckt, obwohl sie auf dem Stoff liegt.</p>
     */
    public static boolean[] stitchedBand(Region region, FillType type) {
        if (type.covers) {
            return null;
        }
        Grid g = region.grid;
        if (type == FillType.CENTERLINE || OutlineRun.loops(region).isEmpty()) {
            boolean[] band = Morph.dilate(region.skeleton(), g.w, g.h, LINE_BAND_MM * g.ppm);
            for (int p = 0; p < band.length; p++) {
                band[p] &= region.mask[p];
            }
            return band;
        }
        boolean[] band = new boolean[region.mask.length];
        for (int p = 0; p < band.length; p++) {
            band[p] = region.mask[p] && region.sdf.v[p] <= OUTLINE_BAND_MM;
        }
        return band;
    }
}
