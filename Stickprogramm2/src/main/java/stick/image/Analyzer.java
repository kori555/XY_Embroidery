package stick.image;

import stick.settings.ColorMode;
import stick.settings.Settings;
import stick.util.Cancel;
import stick.util.Progress;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bildanalyse in einem Aufruf: Original → Farbflächen im Arbeitsraster.
 *
 * <p>Reihenfolge: Hintergrund, Farbmodus und Zuschnitt am Original ({@link Prepare}), Farbzerlegung
 * in Originalauflösung ({@link Quantizer}), Übertragen der <b>Beschriftung</b> aufs
 * Arbeitsraster ({@link Resample}), Aufräumen ({@link Cleanup}). Ist das, was danach gestickt wird,
 * deutlich kleiner als der Ausschnitt, wird enger zugeschnitten und neu übertragen — Breite und Höhe
 * sind die Größe des Gestickten.</p>
 */
public final class Analyzer {

    /** Höchstzahl der Neuzuschnitte nach dem Aufräumen. */
    static final int MAX_RETRIM = 2;

    private Analyzer() {
    }

    public static Analysis analyze(BufferedImage original, Settings s, Cancel cancel, Progress progress) {
        progress.report(0, "Bild wird vorbereitet …");
        Prepared p = Prepare.prepare(original, s, cancel);

        progress.report(0.3, "Farben werden bestimmt …");
        Quantizer.Result q = Quantizer.run(p, s.colorCount, cancel);

        int[] lab;
        Cleanup.Stats st;
        boolean retrimmed = false;
        for (int round = 0; ; round++) {
            if (round == 0) {
                progress.report(0.6, "Farbflächen werden aufs Arbeitsraster übertragen …");
            }
            double[] placement = {p.sx, p.sy, p.ox, p.oy};
            lab = Resample.labels(q.labels, q.w, q.h, q.count, p.grid.w, p.grid.h, placement, cancel);
            if (round == 0) {
                progress.report(0.75, "Flecken und Säume werden aufgeräumt …");
            }
            st = Cleanup.run(lab, p.grid.w, p.grid.h, p.grid.ppm, s.minAreaMm2, s.minWidthMm, cancel);
            // Der Zuschnitt am Original zählt Flecken mit, die erst bei der endgültigen Größe unter die
            // Mindestfläche fallen: Dann folgt er dem, was wirklich gestickt wird (höchstens zweimal).
            Rectangle tighter = s.trimBorder && round < MAX_RETRIM ? Prepare.stitchedTrim(p, lab) : null;
            if (tighter == null) {
                break;
            }
            q = q.crop(p.trim, tighter);
            p = Prepare.retrim(original, p, tighter, s);
            retrimmed = true;
        }

        List<String> notes = new ArrayList<>(p.notes);
        if (q.rampColors > 0) {
            notes.add(q.rampColors == 1
                    ? "Kantenglättung: 1 Zwischenfarbe aufgelöst, ihre Pixel gehören zur näheren Nachbarfarbe."
                    : "Kantenglättung: " + q.rampColors + " Zwischenfarben aufgelöst, ihre Pixel gehören zur"
                    + " jeweils näheren Nachbarfarbe.");
        }
        if (retrimmed) {
            notes.add("Zuschnitt nach dem Aufräumen angepasst: Was zu klein zum Sticken ist (etwa ein Fleck weit"
                    + " außerhalb), zählt nicht zur Größe des Motivs.");
        }
        cleanupNotes(st, s, notes);
        LabelMap labels = LabelMap.of(p.grid, lab, q.rgb);
        if (labels.count() == 0) {
            notes.add("Nach der Analyse bleibt nichts zu sticken — Hintergrund, Schwelle oder Farbmodus prüfen.");
        } else if (p.modeUsed == ColorMode.MULTI && labels.count() < s.colorCount) {
            notes.add(String.format(Locale.GERMANY, "Das Motiv hat nur %s (verlangt: %d).",
                    count(labels.count(), "deutlich verschiedene Farbe", "deutlich verschiedene Farben"),
                    s.colorCount));
        }
        progress.report(1, "Bildanalyse fertig.");
        return new Analysis(p, labels, q, st, notes);
    }

    private static void cleanupNotes(Cleanup.Stats st, Settings s, List<String> notes) {
        if (st.seams > 0) {
            notes.add("Kantenglättung: " + count(st.seams, "Saum", "Säume") + " der Nachbarfarbe zugeschlagen.");
        }
        if (st.specks > 0) {
            String bg = st.specksToBackground > 0 ? ", " + st.specksToBackground + " davon dem Hintergrund" : "";
            notes.add(String.format(Locale.GERMANY, "%s (unter %.1f mm²) der Nachbarfläche zugeschlagen%s.",
                    count(st.specks, "kleiner Fleck", "kleine Flecken"), s.minAreaMm2, bg));
        }
        if (st.holes > 0) {
            notes.add(String.format(Locale.GERMANY, "%s (unter %.1f mm²) gefüllt.",
                    count(st.holes, "kleines Loch", "kleine Löcher"), s.minAreaMm2));
        }
    }

    private static String count(int n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }
}
