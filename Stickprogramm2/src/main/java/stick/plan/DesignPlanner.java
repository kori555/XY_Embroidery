package stick.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import stick.fill.FillContext;
import stick.fill.Fills;
import stick.fill.Region;
import stick.image.Analysis;
import stick.image.LabelMap;
import stick.raster.Edt;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.raster.Morph;
import stick.route.CostGrid;
import stick.route.Travel;
import stick.settings.FillType;
import stick.settings.LayerOverride;
import stick.settings.LayerStyle;
import stick.settings.Machine;
import stick.settings.Settings;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Plant das ganze Muster: Farbebenen in Stickreihenfolge, je Ebene die Inseln mit
 * ihren Brücken, Füllungen, Vernähstichen, Farbwechseln und Schneide-Pausen.
 *
 * <ol>
 *   <li>Wirksame Ebenen: je Analysefarbe ihre Abweichung (Farbe als Schlüssel) —
 *       gestickt?, Position, Garnfarbe, Name, Stil. Reihenfolge: ausdrücklich
 *       gesetzte Positionen zuerst, dann nach Fläche absteigend (größte zuerst =
 *       zuunterst). „Nicht sticken" und abgeschaltete Farben fallen weg.</li>
 *   <li>Überlappung: Jede Ebene wächst um {@code overlapMm} in die Pixel später
 *       gestickter Ebenen hinein (nie in den Stoff) — sonst blitzen an den
 *       Farbgrenzen Lücken durch, weil der Stoff beim Sticken zieht.</li>
 *   <li>Kostenraster über das ganze Muster. Eigentümer eines Pixels bleibt seine
 *       Analysefarbe: Im Überlappungsstreifen gehört es der späteren Farbe, dort
 *       dürfen Verbindungen der früheren verschwinden.</li>
 *   <li>Je Ebene {@link LayerPlanner}; ihr Ausgang ist der Punkt, der der nächsten
 *       Farbe am nächsten liegt, damit die Fahrt nach dem Farbwechsel kurz bleibt.</li>
 *   <li>{@link PlanBuilder} setzt Pausen und Vernähstiche, {@link Safety} prüft
 *       zuletzt auf dem 0,1-mm-Raster der Datei.</li>
 * </ol>
 */
public final class DesignPlanner {

    /** Zellgröße des Kostenrasters (mm). */
    public static final double CELL_MM = 0.25;
    /** Kleinere Inseln werden nicht gestickt (mm²) — darunter bleibt nicht einmal ein Vernähstich. */
    public static final double MIN_REGION_MM2 = 0.05;
    /** Anteil des Fortschritts für das Zerlegen in Inseln; der Rest verteilt sich nach Fläche. */
    private static final double REGIONS_SHARE = 0.1;

    /** Eine Farbebene, wie sie gestickt wird. */
    private record Layer(int label, LayerStyle style, int threadRgb, String name, int order) {
    }

    /**
     * Die Inseln aller Ebenen (je Ebene in Stickreihenfolge): erweiterte Maske, Inseln,
     * aufgelöste Stichart je Insel, deckt die Ebene?, Zahl der ausgelassenen Winzlinge.
     */
    private record Islands(boolean[][] ext, List<List<Region>> regions, List<FillType[]> types, boolean[] covers,
                           int tiny) {
    }

    private DesignPlanner() {
    }

    public static Plan plan(Analysis analysis, Settings settings, Cancel cancel, Progress progress) {
        return plan(analysis.labels, settings, cancel, progress);
    }

    public static Plan plan(LabelMap labels, Settings settings, Cancel cancel, Progress progress) {
        return plan(labels, settings, cancel, progress, PlanFills.STANDARD);
    }

    static Plan plan(LabelMap labels, Settings s, Cancel cancel, Progress progress, PlanFills fills) {
        Machine machine = s.machine;
        Grid grid = labels.grid;
        List<Layer> layers = effectiveLayers(labels, s);
        int[] rank = new int[labels.count()];
        Arrays.fill(rank, -1);
        for (int k = 0; k < layers.size(); k++) {
            rank[layers.get(k).label] = k;
        }
        Islands is = islands(labels, layers, rank, s.overlapMm, cancel, progress);
        boolean[][] ext = is.ext;
        int[] owner = owners(labels, rank);
        narrowLines(owner, is, grid);
        CostGrid cost = new CostGrid(grid, owner, labels.count(), CELL_MM);
        for (int k = 0; k < layers.size(); k++) {
            cost.setLayerInfo(layers.get(k).label, k, is.covers[k], layers.get(k).threadRgb);
        }
        Travel travel = new Travel(cost, machine);
        IslandGraph graph = new IslandGraph(cost);
        PlanBuilder builder = new PlanBuilder(machine, cost);
        List<String> notes = new ArrayList<>();
        double total = 0;
        for (Layer layer : layers) {
            total += labels.pixels(layer.label);
        }
        double done = REGIONS_SHARE;
        for (int k = 0; k < layers.size(); k++) {
            cancel.check();
            Layer layer = layers.get(k);
            double share = (1 - REGIONS_SHARE) * labels.pixels(layer.label) / total;
            builder.beginLayer(new Plan.Thread(layer.threadRgb, layer.name, layer.label));
            int[] next = k + 1 < layers.size() ? nearestOf(ext[k + 1], ext[k], grid) : null;
            ext[k] = null;
            FillContext ctx = new FillContext(machine, cost, travel, cancel, layer.label);
            LayerPlanner lp = new LayerPlanner(layer.label, layer.name, layer.style, is.regions.get(k),
                    is.types.get(k), ctx, graph, grid, fills);
            lp.plan(builder, next, progress.sub(done, done + share));
            done += share;
            if (lp.pauses() > 0) {
                notes.add(String.format(Locale.GERMANY,
                        "Farbe %s: %d Schneide-Pause%s — dort bliebe eine Verbindung auf mehr als %.0f mm "
                                + "sichtbar (auf dem Stoff oder auf schon Gesticktem); anhalten, Faden abschneiden, "
                                + "weitersticken.",
                        layer.name, lp.pauses(), lp.pauses() == 1 ? "" : "n", machine.maxBridgeMm));
            }
            if (lp.coarseClusters() > 0) {
                notes.add(String.format(Locale.GERMANY,
                        "Farbe %s: %d durch Schneide-Pausen getrennte Teile — ihre Reihenfolge ist nur grob "
                                + "geplant (bei so vielen Teilen dauerte die genaue Planung zu lange). Eine größere "
                                + "„Kleinste Fläche“ oder „Längste sichtbare Brücke“ ergibt weniger Teile.",
                        layer.name, lp.coarseClusters()));
            }
        }
        Safety.Result safe = Safety.apply(builder.finish(), machine);
        Plan plan = new Plan(safe.stitches(), builder.threads());
        if (is.tiny > 0) {
            plan.notes.add(String.format(Locale.GERMANY, "%d winzige Fläche%s unter %.2f mm² nicht gestickt.",
                    is.tiny, is.tiny == 1 ? "" : "n", MIN_REGION_MM2));
        }
        plan.notes.addAll(notes);
        if (safe.splitMoves() > 0) {
            plan.notes.add(String.format(Locale.GERMANY,
                    "%d Stiche waren länger als die Maschinengrenze von %.1f mm und wurden geteilt.", safe.splitMoves(),
                    machine.maxStepUnits() / 10.0));
        }
        if (layers.isEmpty()) {
            plan.warnings.add("Nichts zu sticken: Keine Farbe ist zum Sticken eingestellt.");
        } else if (plan.isEmpty()) {
            plan.warnings.add("Nichts zu sticken: Aus den Farbflächen entstehen keine Stiche (zu klein oder zu schmal).");
        }
        cancel.check();
        progress.report(1, "Kennzahlen werden berechnet …");
        Stats.compute(plan, s, labels);
        progress.report(1, "Fertig");
        return plan;
    }

    /**
     * Zerlegt jede Ebene (erweiterte Maske, 8er-Nachbarschaft) in Inseln und löst
     * „Automatisch" für die Inseln der Ebene gemeinsam auf ({@link Fills#resolveLayer}).
     * Eine Ebene deckt, sobald eine ihrer Inseln deckend gestickt wird — nur reine
     * Linienebenen verstecken keine Verbindungen.
     */
    private static Islands islands(LabelMap labels, List<Layer> layers, int[] rank, double overlapMm, Cancel cancel,
                                   Progress progress) {
        progress.report(0, "Farbflächen werden zerlegt …");
        Grid grid = labels.grid;
        double px2 = grid.mmPerPx() * grid.mmPerPx();
        boolean[][] ext = new boolean[layers.size()][];
        List<List<Region>> regions = new ArrayList<>();
        List<FillType[]> types = new ArrayList<>();
        boolean[] covers = new boolean[layers.size()];
        int tiny = 0;
        for (int k = 0; k < layers.size(); k++) {
            cancel.check();
            Layer layer = layers.get(k);
            ext[k] = extendedMask(labels, layer.label, rank, overlapMm);
            List<Region> rs = new ArrayList<>();
            Labeling lab = Labeling.of(ext[k], grid.w, grid.h, true);
            for (int c = 0; c < lab.count; c++) {
                if (lab.area[c] * px2 < MIN_REGION_MM2) {
                    tiny++;
                    continue;
                }
                rs.add(Region.of(layer.label, rs.size(), ext[k], grid, lab, c));
            }
            FillType[] ts = Fills.resolveLayer(rs, layer.style);
            for (FillType t : ts) {
                covers[k] |= t.covers;
            }
            regions.add(rs);
            types.add(ts);
            progress.report(REGIONS_SHARE * (k + 1) / layers.size(), "Farbflächen werden zerlegt …");
        }
        return new Islands(ext, regions, types, covers, tiny);
    }

    /** Ebenen in Stickreihenfolge: ausdrückliche Positionen zuerst, dann nach Fläche (= Beschriftung). */
    private static List<Layer> effectiveLayers(LabelMap labels, Settings s) {
        List<Layer> list = new ArrayList<>();
        LayerOverride[] matched = LayerMatch.match(s, labels);
        for (int l = 0; l < labels.count(); l++) {
            int rgb = labels.rgb(l);
            LayerOverride o = matched[l];
            LayerStyle style = LayerMatch.style(s, o);
            if ((o != null && !o.enabled) || style.fill == FillType.NONE) {
                continue;
            }
            int thread = o != null && o.threadRgb >= 0 ? o.threadRgb & 0xFFFFFF : rgb;
            String name = o != null && o.name != null && !o.name.isBlank()
                    ? o.name.trim() : String.format("#%06X", thread);
            list.add(new Layer(l, style, thread, name, o != null && o.order >= 0 ? o.order : Integer.MAX_VALUE));
        }
        list.sort(Comparator.comparingInt(Layer::order).thenComparingInt(Layer::label));
        return list;
    }

    /**
     * Maske der Ebene, um {@code overlapMm} in später gestickte Ebenen hinein erweitert.
     * Gerechnet wird nur im Begrenzungsrechteck der Ebene plus Radius (exakt, weil
     * nichts weiter wachsen kann): Eine Distanztransformation über das ganze Bild kostete
     * sonst für jede noch so kleine Farbe so viel wie für die größte.
     */
    private static boolean[] extendedMask(LabelMap labels, int label, int[] rank, double overlapMm) {
        boolean[] mask = labels.mask(label);
        double radius = overlapMm * labels.grid.ppm;
        int w = labels.w;
        int[] box = box(mask, null, w, labels.h, (int) Math.ceil(radius) + 1);
        if (!(radius > 0) || box == null) {
            return mask;
        }
        int cw = box[2] - box[0] + 1;
        int ch = box[3] - box[1] + 1;
        boolean[] crop = new boolean[cw * ch];
        boolean[] later = new boolean[cw * ch];
        int own = rank[label];
        for (int j = 0; j < ch; j++) {
            for (int i = 0; i < cw; i++) {
                int p = (box[1] + j) * w + box[0] + i;
                int l = labels.labels[p];
                crop[j * cw + i] = mask[p];
                later[j * cw + i] = l >= 0 && rank[l] > own;
            }
        }
        boolean[] grown = Morph.dilateInto(crop, later, cw, ch, radius);
        for (int j = 0; j < ch; j++) {
            for (int i = 0; i < cw; i++) {
                mask[(box[1] + j) * w + box[0] + i] = grown[j * cw + i];
            }
        }
        return mask;
    }

    /** Eigentümer je Pixel: die Analysefarbe, sofern sie gestickt wird, sonst Stoff (−1). */
    private static int[] owners(LabelMap labels, int[] rank) {
        int[] owner = labels.labels.clone();
        for (int p = 0; p < owner.length; p++) {
            if (owner[p] >= 0 && rank[owner[p]] < 0) {
                owner[p] = -1;
            }
        }
        return owner;
    }

    /**
     * Nicht deckende Flächen (Mittellinie, Kontur) gehören im Kostenraster nur noch mit
     * dem Band der Ebene, das ihre Naht wirklich abdeckt ({@link Fills#stitchedBand});
     * der Rest ihrer Pixel zählt als Stoff.
     *
     * <p>Eine Mittellinie deckt nur die Fadenbreite in der Mitte des Strichs, eine
     * Kontur nur den Rand. Eine Verbindung, die irgendwo durch die Fläche läuft, bliebe
     * neben der Naht sichtbar — gemessen bei der Strichzeichnung: Brücken, die die
     * Planung für verdeckt hielt, lagen 0,3–0,5 mm neben der Linie auf dem Stoff; bei
     * „Nur Kontur" liefe die Fahrt von der Außenkontur zu einem Loch quer über die leere
     * Fläche. Mit dem Band folgt die Wegsuche genau der späteren (oder schon gestickten)
     * Naht.</p>
     */
    private static void narrowLines(int[] owner, Islands is, Grid full) {
        for (int k = 0; k < is.regions.size(); k++) {
            List<Region> rs = is.regions.get(k);
            FillType[] ts = is.types.get(k);
            for (int r = 0; r < rs.size(); r++) {
                Region reg = rs.get(r);
                boolean[] band = Fills.stitchedBand(reg, ts[r]);
                if (band == null) {
                    continue;
                }
                Grid g = reg.grid;
                int i0 = (int) Math.round((g.x0 - full.x0) * full.ppm);
                int j0 = (int) Math.round((g.y0 - full.y0) * full.ppm);
                for (int j = 0; j < g.h; j++) {
                    for (int i = 0; i < g.w; i++) {
                        int p = j * g.w + i;
                        int q = (j0 + j) * full.w + i0 + i;
                        if (reg.mask[p] && !band[p] && owner[q] == reg.layer) {
                            owner[q] = -1;
                        }
                    }
                }
            }
        }
    }

    /**
     * Je Pixel der Index des nächsten Pixels von {@code next} (Merkmalstransformation
     * ihres Komplements) — nur im gemeinsamen Begrenzungsrechteck beider Masken, sonst −1.
     * Gefragt wird nur an Pixeln von {@code current}, und die nächsten Pixel von
     * {@code next} liegen im Rechteck: Das Ergebnis ist exakt, kostet aber nur so viel
     * wie das Rechteck.
     */
    private static int[] nearestOf(boolean[] next, boolean[] current, Grid grid) {
        int w = grid.w;
        int[] box = box(next, current, w, grid.h, 0);
        int cw = box[2] - box[0] + 1;
        int ch = box[3] - box[1] + 1;
        boolean[] outside = new boolean[cw * ch];
        for (int j = 0; j < ch; j++) {
            for (int i = 0; i < cw; i++) {
                outside[j * cw + i] = !next[(box[1] + j) * w + box[0] + i];
            }
        }
        int[] f = Edt.nearestBackground(outside, cw, ch);
        int[] out = new int[grid.size()];
        Arrays.fill(out, -1);
        for (int j = 0; j < ch; j++) {
            for (int i = 0; i < cw; i++) {
                int q = f[j * cw + i];
                if (q >= 0) {
                    out[(box[1] + j) * w + box[0] + i] = (box[1] + q / cw) * w + box[0] + q % cw;
                }
            }
        }
        return out;
    }

    /**
     * Begrenzungsrechteck {i0, j0, i1, j1} (einschließlich) der gesetzten Pixel von
     * {@code a} und {@code b} (darf null sein), um {@code margin} Pixel erweitert und
     * ins Bild geklemmt; {@code null}, wenn keines gesetzt ist.
     */
    private static int[] box(boolean[] a, boolean[] b, int w, int h, int margin) {
        int i0 = w;
        int j0 = h;
        int i1 = -1;
        int j1 = -1;
        for (int j = 0, p = 0; j < h; j++) {
            for (int i = 0; i < w; i++, p++) {
                if (a[p] || (b != null && b[p])) {
                    i0 = Math.min(i0, i);
                    i1 = Math.max(i1, i);
                    j0 = Math.min(j0, j);
                    j1 = j;
                }
            }
        }
        if (i1 < 0) {
            return null;
        }
        return new int[]{Math.max(0, i0 - margin), Math.max(0, j0 - margin),
                Math.min(w - 1, i1 + margin), Math.min(h - 1, j1 + margin)};
    }
}
