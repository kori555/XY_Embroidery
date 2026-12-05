package stick.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.IntStream;
import stick.image.LabelMap;
import stick.raster.Edt;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.raster.SkelGraph;
import stick.raster.Skeleton;
import stick.settings.FillType;
import stick.settings.LayerOverride;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.stitch.Kind;

/**
 * Deckt der Faden jeder Farbe ihre Fläche? Nachrechnung auf dem Raster der Bildanalyse.
 *
 * <p>Je gestickter Farbebene und je Insel (8er-Komponente ihrer Maske aus der
 * {@link LabelMap}) eine von zwei Prüfungen:</p>
 * <ul>
 *   <li><b>Fläche</b> (deckende Sticharten): Anteil der Pixel, deren Mitte höchstens
 *       {@link #RADIUS_MM} von einem FILL- oder SATIN-Stich dieser Farbe entfernt ist.</li>
 *   <li><b>Linie</b> (Mittellinie): Anteil der Skelettpixel, die so nah an einem RUN-Stich
 *       dieser Farbe liegen — eine Linie gilt als getroffen, wenn der Laufstich ihrer Mitte
 *       folgt, nicht wenn er ihre ganze Breite füllt. Sporne des Pixelskeletts, die nur aus
 *       Treppenstufen des Randes entstehen, zählen nicht: wie für die Mittellinie (SPEC B3)
 *       fallen Endäste kürzer als max({@link #SPUR_MIN_MM}, {@link #SPUR_WIDTHS} · mittlere
 *       Strichbreite) weg.</li>
 * </ul>
 * <p>Welche Prüfung eine Insel bekommt, sagt ihre Stichart: „Mittellinie“ → Linie, deckende
 * Arten → Fläche. Bei „Automatisch“ (oder ohne Einstellungen) entscheidet der Faden selbst:
 * mehr RUN- als FILL/SATIN-Faden in der Insel → Linie, sonst Fläche. „Nur Kontur“ und „Nicht
 * sticken“ werden nicht geprüft. Gemessen wird gegen die Originalmaske (ohne die Überlappung
 * in spätere Farben): Das ist, was von der Farbe sichtbar bleiben soll.</p>
 *
 * <p>Die Gegenrichtung prüft {@link #spill}: Motivfaden, der über die Fläche hinausragt
 * (dann wird das Muster größer als gezeichnet).</p>
 */
public final class Coverage {

    /** Abstand, bis zu dem ein Pixel als bedeckt gilt: Fadenradius plus etwas Spiel. */
    public static final double RADIUS_MM = 0.3;
    /** Darunter warnt die Planung. */
    public static final double WARN_BELOW = 0.97;
    /** Kürzester Endast des Skeletts, der als Teil der Linie zählt (mm) … */
    public static final double SPUR_MIN_MM = 0.8;
    /** … oder so viele mittlere Strichbreiten, wenn das mehr ist. */
    public static final double SPUR_WIDTHS = 1.5;

    /** Ergebnis einer Farbebene: geprüfte und getroffene Pixel je Prüfungsart. */
    public record Layer(int layer, String name, int areaPixels, int areaCovered, int linePixels,
                        int lineCovered) {

        /** Gesamtanteil (1, wenn nichts zu prüfen war). */
        public double fraction() {
            int all = areaPixels + linePixels;
            return all == 0 ? 1 : (areaCovered + lineCovered) / (double) all;
        }

        public double areaFraction() {
            return areaPixels == 0 ? 1 : areaCovered / (double) areaPixels;
        }

        public double lineFraction() {
            return linePixels == 0 ? 1 : lineCovered / (double) linePixels;
        }
    }

    /**
     * Überstand einer Farbe ({@link CoverageSpill}): {@code spillMm} Motivfaden liegt weiter
     * als {@link CoverageSpill#TOLERANCE_MM} außerhalb der erlaubten Fläche, der weiteste
     * Einstich {@code maxSpillMm} außerhalb (bei {@code worstX}/{@code worstY}, NaN ohne
     * Einstich).
     */
    public record Spill(int layer, String name, double spillMm, double maxSpillMm, double worstX,
                        double worstY) {
    }

    /** Ab diesem Überstand eines Einstichs (mm) warnt die Planung. */
    public static final double SPILL_WARN_MM = 0.5;

    private Coverage() {
    }

    /**
     * Überstand je gestickter Farbe, in Stickreihenfolge. Erlaubt ist die Fläche der Farbe,
     * um {@code overlapMm} in später gestickte Farben erweitert (wie die Planung, nie in den
     * Stoff), dazu ringsum ihr Zugausgleich {@code pullCompMm}.
     *
     * @param settings Überlappung und Zugausgleich; {@code null} = Voreinstellungen
     */
    public static List<Spill> spill(Plan plan, LabelMap labels, Settings settings) {
        Settings s = settings != null ? settings : new Settings();
        LayerOverride[] matched = LayerMatch.match(s, labels);
        List<Integer> order = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Plan.Thread t : plan.threads) {
            if (t.layer >= 0 && t.layer < labels.count() && !order.contains(t.layer)) {
                order.add(t.layer);
                names.add(t.name != null && !t.name.isBlank() ? t.name : t.hex());
            }
        }
        List<Spill> out = new ArrayList<>();
        if (order.isEmpty()) {
            return out;
        }
        CoverageSpill cs = new CoverageSpill(labels);
        for (int k = 0; k < order.size(); k++) {
            int layer = order.get(k);
            boolean[] later = new boolean[labels.count()];
            for (int m = k + 1; m < order.size(); m++) {
                later[order.get(m)] = true;
            }
            LayerStyle style = LayerMatch.style(s, matched[layer]);
            CoverageSpill.Result r = cs.measure(plan.stitches, layer, later, s.overlapMm, style.pullCompMm);
            out.add(new Spill(layer, names.get(k), r.spillMm(), r.maxSpillMm(), r.worstX(), r.worstY()));
        }
        return out;
    }

    /** Deutsche Warnungen für Farben, deren Einstiche mehr als {@link #SPILL_WARN_MM} überstehen. */
    public static List<String> spillWarnings(List<Spill> layers) {
        List<String> out = new ArrayList<>();
        for (Spill l : layers) {
            if (l.maxSpillMm > SPILL_WARN_MM) {
                out.add(String.format(Locale.GERMANY, "Farbe „%s“: Stiche ragen bis %.1f mm über die Fläche hinaus "
                        + "(%.0f mm Faden) — dort wird das Muster größer als gezeichnet.", l.name, l.maxSpillMm,
                        l.spillMm));
            }
        }
        return out;
    }

    /**
     * Prüft jede Farbebene des Plans, in Stickreihenfolge.
     *
     * @param settings Sticharten je Farbe; {@code null} = allein am Faden entscheiden
     */
    public static List<Layer> check(Plan plan, LabelMap labels, Settings settings) {
        LayerOverride[] matched = settings != null ? LayerMatch.match(settings, labels) : null;
        Set<Integer> seen = new HashSet<>();
        List<Plan.Thread> todo = new ArrayList<>();
        List<LayerStyle> styles = new ArrayList<>();
        for (Plan.Thread t : plan.threads) {
            if (!seen.add(t.layer) || t.layer < 0 || t.layer >= labels.count()) {
                continue;
            }
            LayerStyle style = settings != null ? LayerMatch.style(settings, matched[t.layer]) : null;
            if (style != null && (style.fill == FillType.OUTLINE || style.fill == FillType.NONE)) {
                continue;
            }
            todo.add(t);
            styles.add(style);
        }
        // Die Farben sind unabhängig: nebeneinander prüfen, Ergebnis in Stickreihenfolge.
        Layer[] res = new Layer[todo.size()];
        IntStream.range(0, todo.size()).parallel().forEach(k -> {
            Plan.Thread t = todo.get(k);
            String name = t.name != null && !t.name.isBlank() ? t.name : t.hex();
            res[k] = checkLayer(plan, labels, t.layer, name, styles.get(k));
        });
        List<Layer> out = new ArrayList<>();
        for (Layer r : res) {
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    /** Deutsche Warnungen für Ebenen unter {@link #WARN_BELOW}. */
    public static List<String> warnings(List<Layer> layers) {
        List<String> out = new ArrayList<>();
        for (Layer l : layers) {
            if (l.areaPixels > 0 && l.areaFraction() < WARN_BELOW) {
                out.add(String.format(Locale.GERMANY, "Farbe „%s“: nur %.1f %% der Fläche sind bestickt — "
                        + "dort scheint der Stoff durch.", l.name, 100 * l.areaFraction()));
            }
            if (l.linePixels > 0 && l.lineFraction() < WARN_BELOW) {
                out.add(String.format(Locale.GERMANY, "Farbe „%s“: der Laufstich trifft nur %.1f %% der Linien — "
                        + "Teile der Zeichnung fehlen.", l.name, 100 * l.lineFraction()));
            }
        }
        return out;
    }

    /** Prüft eine Ebene im Begrenzungsrechteck ihrer Maske; {@code null}, wenn sie leer ist. */
    private static Layer checkLayer(Plan plan, LabelMap labels, int layer, String name, LayerStyle style) {
        Grid g = labels.grid;
        int[] box = box(labels, layer);
        if (box == null) {
            return null;
        }
        int cw = box[2] - box[0] + 1;
        int ch = box[3] - box[1] + 1;
        boolean[] mask = new boolean[cw * ch];
        for (int j = 0; j < ch; j++) {
            for (int i = 0; i < cw; i++) {
                mask[j * cw + i] = labels.labels[(box[1] + j) * g.w + box[0] + i] == layer;
            }
        }
        CoverageRaster crop = new CoverageRaster(g.x0 + box[0] / g.ppm, g.y0 + box[1] / g.ppm, 1 / g.ppm, cw, ch);
        Labeling lab = Labeling.of(mask, cw, ch, true);
        boolean[] areaHit = new boolean[cw * ch];
        boolean[] lineHit = new boolean[cw * ch];
        double[] areaMm = new double[lab.count];
        double[] runMm = new double[lab.count];
        stampThread(plan.stitches, layer, crop, lab, areaHit, lineHit, areaMm, runMm);
        // Inseln ohne zugeordneten Faden (keine Stichmitte liegt in ihnen — etwa ein dünner
        // Strich, den die Sehnen eines Laufstichs abkürzen): nach den getroffenen Pixeln entscheiden.
        int[] areaPx = new int[lab.count];
        int[] runPx = new int[lab.count];
        for (int p = 0; p < mask.length; p++) {
            if (mask[p]) {
                areaPx[lab.labels[p]] += areaHit[p] ? 1 : 0;
                runPx[lab.labels[p]] += lineHit[p] ? 1 : 0;
            }
        }
        boolean[] line = new boolean[lab.count];
        boolean anyLine = false;
        for (int c = 0; c < lab.count; c++) {
            line[c] = areaMm[c] == 0 && runMm[c] == 0 ? isLine(style, areaPx[c], runPx[c])
                    : isLine(style, areaMm[c], runMm[c]);
            anyLine |= line[c];
        }
        boolean[] skel = anyLine ? lineSkeleton(mask, lab, line,
                new Grid(cw, ch, g.ppm, crop.x0, crop.y0)) : null;
        int[] n = new int[4];
        for (int p = 0; p < mask.length; p++) {
            if (!mask[p]) {
                continue;
            }
            if (!line[lab.labels[p]]) {
                n[0]++;
                n[1] += areaHit[p] ? 1 : 0;
            } else if (skel[p]) {
                n[2]++;
                n[3] += lineHit[p] ? 1 : 0;
            }
        }
        return new Layer(layer, name, n[0], n[1], n[2], n[3]);
    }

    /**
     * Die Pixel, die ein Laufstich treffen muss: Skelett der Linieninseln ohne Sporne
     * (Pixel der verbleibenden Kettenpunkte und einzelner Knoten).
     */
    private static boolean[] lineSkeleton(boolean[] mask, Labeling lab, boolean[] line, Grid g) {
        // Abstand und Skelett nur im Begrenzungsrechteck der Linieninseln (1 px Rand genügt,
        // beide behandeln das Äußere als Hintergrund): Linien sind oft klein neben großen Flächen.
        int i0 = g.w;
        int j0 = g.h;
        int i1 = -1;
        int j1 = -1;
        for (int c = 0; c < lab.count; c++) {
            if (line[c]) {
                i0 = Math.min(i0, lab.minX[c]);
                j0 = Math.min(j0, lab.minY[c]);
                i1 = Math.max(i1, lab.maxX[c]);
                j1 = Math.max(j1, lab.maxY[c]);
            }
        }
        i0 = Math.max(0, i0 - 1);
        j0 = Math.max(0, j0 - 1);
        i1 = Math.min(g.w - 1, i1 + 1);
        j1 = Math.min(g.h - 1, j1 + 1);
        int w = i1 - i0 + 1;
        int h = j1 - j0 + 1;
        Grid sub = g.crop(i0, j0, w, h);
        boolean[] lines = new boolean[w * h];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int p = (j0 + j) * g.w + i0 + i;
                lines[j * w + i] = mask[p] && line[lab.labels[p]];
            }
        }
        float[] edt = Edt.distanceToBackground(lines, w, h);
        boolean[] skel = Skeleton.thin(lines, w, h);
        SkelGraph graph = SkelGraph.build(skel, edt, sub);
        graph.prune(Math.max(SPUR_MIN_MM, SPUR_WIDTHS * medianWidthMm(skel, edt, sub)));
        boolean[] required = new boolean[mask.length];
        for (SkelGraph.Edge e : graph.edges) {
            for (int k = 0; k < e.path.size(); k++) {
                mark(required, g, e.path.x(k), e.path.y(k));
            }
        }
        for (SkelGraph.Node n : graph.nodes) {
            mark(required, g, n.x, n.y);
        }
        return required;
    }

    private static void mark(boolean[] required, Grid g, double x, double y) {
        int i = g.col(x);
        int j = g.row(y);
        if (g.inside(i, j)) {
            required[g.index(i, j)] = true;
        }
    }

    /** Mittlere Strichbreite am Skelett: 2·(edt − 0,5 px), wie {@link SkelGraph} und {@code Region}. */
    private static double medianWidthMm(boolean[] skel, float[] edt, Grid g) {
        int n = 0;
        for (boolean b : skel) {
            n += b ? 1 : 0;
        }
        if (n == 0) {
            return 0;
        }
        float[] widths = new float[n];
        for (int p = 0, k = 0; p < skel.length; p++) {
            if (skel[p]) {
                widths[k++] = (float) (2 * (edt[p] - 0.5) / g.ppm);
            }
        }
        Arrays.sort(widths);
        return widths[n / 2];
    }

    /** Linie oder Fläche? Die Stichart entscheidet; bei „Automatisch“ der Faden in der Insel. */
    private static boolean isLine(LayerStyle style, double areaMm, double runMm) {
        if (style != null && style.fill == FillType.CENTERLINE) {
            return true;
        }
        if (style != null && style.fill != FillType.AUTO) {
            return false;
        }
        return runMm > areaMm;
    }

    /**
     * Stempelt die FILL/SATIN- und die RUN-Stiche der Ebene als Kapseln und misst je Insel,
     * wie viel Faden welcher Art in ihr liegt (Stichmitte in der Insel).
     */
    private static void stampThread(StitchList s, int layer, CoverageRaster crop, Labeling lab, boolean[] areaHit,
                                    boolean[] lineHit, double[] areaMm, double[] runMm) {
        Mark area = new Mark(areaHit, crop.w);
        Mark run = new Mark(lineHit, crop.w);
        int prev = -1;
        for (int i = 0; i < s.size(); i++) {
            if (!s.isNeedle(i)) {
                continue;
            }
            byte k = s.kind(i);
            boolean isArea = k == Kind.FILL || k == Kind.SATIN;
            if (prev >= 0 && s.cmd(i) == StitchList.STITCH && s.layer(i) == layer && (isArea || k == Kind.RUN)) {
                double ax = s.x(prev);
                double ay = s.y(prev);
                double bx = s.x(i);
                double by = s.y(i);
                crop.capsule(ax, ay, bx, by, RADIUS_MM, isArea ? area : run);
                int c = crop.index((ax + bx) / 2, (ay + by) / 2);
                if (c >= 0 && lab.labels[c] >= 0) {
                    (isArea ? areaMm : runMm)[lab.labels[c]] += Math.hypot(bx - ax, by - ay);
                }
            }
            prev = i;
        }
    }

    /** Begrenzungsrechteck {i0, j0, i1, j1} der Pixel einer Ebene, {@code null} wenn leer. */
    private static int[] box(LabelMap labels, int layer) {
        int i0 = labels.w;
        int j0 = labels.h;
        int i1 = -1;
        int j1 = -1;
        for (int j = 0, p = 0; j < labels.h; j++) {
            for (int i = 0; i < labels.w; i++, p++) {
                if (labels.labels[p] == layer) {
                    i0 = Math.min(i0, i);
                    i1 = Math.max(i1, i);
                    j0 = Math.min(j0, j);
                    j1 = j;
                }
            }
        }
        return i1 < 0 ? null : new int[]{i0, j0, i1, j1};
    }

    /** Markiert getroffene Zellen. */
    private static final class Mark implements CoverageRaster.Spans {
        private final boolean[] hit;
        private final int w;

        Mark(boolean[] hit, int w) {
            this.hit = hit;
            this.w = w;
        }

        @Override
        public void span(int row, int i0, int i1) {
            Arrays.fill(hit, row * w + i0, row * w + i1 + 1, true);
        }
    }
}
