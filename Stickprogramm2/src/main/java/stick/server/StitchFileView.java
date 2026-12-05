package stick.server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import stick.io.DstCheck;
import stick.io.DstReader;
import stick.io.DstWriter;
import stick.plan.Plan;
import stick.plan.Stats;
import stick.plan.StitchList;
import stick.settings.Machine;
import stick.stitch.Kind;

/**
 * Eine vorhandene DST-Datei zum Ansehen: dieselbe Antwortform wie {@code /api/plan}, damit die
 * Oberfläche Vorschau, Ablauf und Kennzahlen unverändert zeigen kann.
 *
 * <p>Gezeigt wird die Sicht des Backends: Schnitte so eingefügt, wie pyembroidery sie beim Lesen
 * erkennt, Sprungketten mit Summe 0 entfernt, die Anfahrt vom Dateiursprung auf ihr Ziel gelegt.
 * Die Datei kennt keine Stichart; Sprünge heißen daher „Brücke“, wenn sie mit voller
 * Geschwindigkeit genäht werden, und „Fahrt nach Pause“, wenn sie nach einem Schnitt oder
 * Farbwechsel von Hand gekurbelt werden.</p>
 */
final class StitchFileView {

    /** Ruhige, gut unterscheidbare Töne: DST speichert keine Garnfarben. */
    private static final int[] PALETTE = {
            0x2F4858, 0xC8553D, 0x3E8E7E, 0xE0A030, 0x6B4E71, 0x4A7FB5, 0x8C5E58, 0x7A8B3A};
    /** Rand um das Muster auf der Arbeitsfläche. */
    private static final double MARGIN_MM = 2.0;
    /** Kleinster sinnvoller Umfang: Kopf und Endbefehl. */
    private static final int MIN_BYTES = DstWriter.HEADER_SIZE + 3;

    private StitchFileView() {
    }

    static Map<String, Object> build(byte[] data, String name, Machine machine) {
        if (!name.toLowerCase(Locale.ROOT).endsWith(".dst")) {
            throw new Http.Failure(400, Http.BAD_STITCH_FILE, "Ansehen lassen sich nur DST-Dateien (.dst).");
        }
        if (data.length < MIN_BYTES) {
            throw new Http.Failure(400, Http.BAD_STITCH_FILE, "„" + name + "“ ist keine vollständige DST-Datei.");
        }
        long t0 = System.nanoTime();
        DstReader.Result raw = DstReader.decode(data);
        DstCheck.Report report = DstCheck.analyze(raw, machine);
        StitchList backendView = DstReader.interpolateTrims(raw.stitches, 3).stitches();
        StitchList shown = relabel(backendView);
        if (shown.needleCount() == 0) {
            throw new Http.Failure(400, Http.BAD_STITCH_FILE, "„" + name + "“ enthält keine Stiche.");
        }
        double[] b = shown.bounds();
        List<Plan.Thread> threads = threads(shown);
        Plan plan = new Plan(shown, threads);
        long t1 = System.nanoTime();
        // Dieselben Kennzahlen wie für einen Plan, auch Sichtbarkeit der genähten Sprünge (als Brücke).
        Stats.compute(plan, machine, null);
        long t2 = System.nanoTime();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "file");
        out.put("fileName", name);
        out.put("canvas", Payloads.canvas(b[2] + MARGIN_MM, b[3] + MARGIN_MM, 10));
        out.put("threads", Payloads.threads(plan));
        out.put("stitches", Payloads.stitches(shown));
        out.put("stats", plan.stats);
        List<String> notes = notes(raw, backendView, threads.size());
        notes.addAll(plan.notes);
        out.put("notes", notes);
        // Grenze und Rahmen meldet die Prüfung („check“) aus Sicht des Backends; Warnungen der
        // Kennzahlen dazu wären doppelt.
        out.put("warnings", List.of());
        out.put("check", checkJson(report));
        out.put("header", new LinkedHashMap<>(raw.header));
        out.put("timings", Http.obj("readMs", (t1 - t0) / 1_000_000, "statsMs", (t2 - t1) / 1_000_000));
        return out;
    }

    /**
     * Arten setzen, Anfahrt vom Ursprung auf ihr Ziel legen und alles so verschieben, dass das
     * Muster mit {@link #MARGIN_MM} Rand bei (0, 0) beginnt (Bildkoordinaten, y nach unten).
     */
    private static StitchList relabel(StitchList v) {
        int n = v.size();
        int lead = 0;
        while (lead < n && v.cmd(lead) == StitchList.JUMP) {
            lead++;
        }
        int from = Math.max(0, lead - 1);
        double[] b = v.slice(from, n).bounds();
        double dx = MARGIN_MM - (Double.isNaN(b[0]) ? 0 : b[0]);
        double dy = MARGIN_MM - (Double.isNaN(b[1]) ? 0 : b[1]);
        StitchList out = new StitchList();
        int block = 0;
        boolean paused = true;
        for (int i = from; i < n; i++) {
            byte c = v.cmd(i);
            byte kind = Kind.FILL;
            if (c == StitchList.JUMP) {
                kind = paused ? Kind.PAUSE_TRAVEL : Kind.BRIDGE;
            } else if (c == StitchList.STITCH) {
                paused = false;
            } else if (c == StitchList.TRIM || c == StitchList.COLOR_CHANGE) {
                paused = true;
            }
            out.add(c, v.x(i) + dx, v.y(i) + dy, kind, block);
            if (c == StitchList.COLOR_CHANGE) {
                block++;
            }
        }
        return out;
    }

    private static List<Plan.Thread> threads(StitchList s) {
        int blocks = 1;
        for (int i = 0; i < s.size(); i++) {
            if (s.cmd(i) == StitchList.COLOR_CHANGE) {
                blocks++;
            }
        }
        List<Plan.Thread> t = new ArrayList<>(blocks);
        for (int k = 0; k < blocks; k++) {
            t.add(new Plan.Thread(PALETTE[k % PALETTE.length], "Farbe " + (k + 1), k));
        }
        return t;
    }

    private static List<String> notes(DstReader.Result raw, StitchList view, int blocks) {
        List<String> notes = new ArrayList<>();
        notes.add(String.format(Locale.GERMANY, "Stickdatei mit %,d Datensätzen und %d %s. DST speichert keine "
                        + "Garnfarben — die Farben der Vorschau sind Platzhalter.",
                raw.stitches.size(), blocks, blocks == 1 ? "Farbe" : "Farben"));
        int trims = 0;
        for (int i = 0; i < view.size(); i++) {
            if (view.cmd(i) == StitchList.TRIM) {
                trims++;
            }
        }
        if (trims > 0) {
            notes.add(String.format(Locale.GERMANY, "Das Backend liest %d Schnitt-%s (angehaltene Maschine, "
                    + "Faden von Hand abschneiden).", trims, trims == 1 ? "Pause" : "Pausen"));
        }
        if (raw.sequinRecords > 0) {
            notes.add(raw.sequinRecords + " Pailletten-Datensätze übergangen.");
        }
        return notes;
    }

    private static Map<String, Object> checkJson(DstCheck.Report r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("problems", r.problems);
        m.put("needles", r.needles);
        m.put("trims", r.trims);
        m.put("colorChanges", r.colorChanges);
        m.put("handMoves", r.handMoves);
        m.put("maxMoveMm", r.maxMoveUnits / 10.0);
        m.put("movesOverLimit", r.movesOverLimit);
        m.put("widthMm", r.widthMm);
        m.put("heightMm", r.heightMm);
        m.put("hasEnd", r.hasEnd);
        m.put("seconds", Math.round(r.seconds));
        return m;
    }
}
