package stick.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;

/**
 * Schreibt die Testpläne in allen Formaten nach {@code args[0]} und dazu
 * {@code expect.json} mit der Java-Sicht (Einträge, Datensätze, Farbcodes, gelesene
 * Backend-Sicht). {@code roundtrip.py} liest die Dateien mit pyembroidery und vergleicht.
 */
public final class RoundtripDump {

    /** Fester Zeitstempel im JEF-Kopf, damit pyembroidery byte-gleich nachschreiben kann. */
    static final LocalDateTime JEF_DATE = LocalDateTime.of(2026, 9, 24, 12, 0, 0);

    private RoundtripDump() {
    }

    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Map<String, Plan> plans = IoFixtures.roundtripPlans();
        Map<String, Plan> checkOnly = checkOnlyPlans();
        StringBuilder json = new StringBuilder("{\n");
        boolean first = true;
        for (Map.Entry<String, Plan> e : plans.entrySet()) {
            first = dumpPlan(json, dir, e.getKey(), e.getValue(), true, first);
        }
        for (Map.Entry<String, Plan> e : checkOnly.entrySet()) {
            first = dumpPlan(json, dir, e.getKey(), e.getValue(), false, first);
        }
        json.append("\n}\n");
        Files.writeString(dir.resolve("expect.json"), json, StandardCharsets.UTF_8);
        System.out.println("geschrieben: " + (plans.size() + checkOnly.size()) + " Pläne nach " + dir);
    }

    private static boolean dumpPlan(StringBuilder json, Path dir, String name, Plan p, boolean allFormats,
                                    boolean first) throws IOException {
        Files.write(dir.resolve(name + ".dst"), DstWriter.encode(p.stitches, name, false));
        if (allFormats) {
            Files.write(dir.resolve(name + ".exp"), ExpWriter.encode(p.stitches));
            Files.write(dir.resolve(name + ".pes"), PesWriter.encode(p, name));
            Files.write(dir.resolve(name + ".jef"), JefWriter.encode(p, JEF_DATE));
            SvgWriter.write(p, dir.resolve(name + ".svg"));
            RenderOptions ro = RenderOptions.defaults();
            ro.highlightConnectors = true;
            Files.write(dir.resolve(name + ".png"), PngRenderer.png(PngRenderer.render(p, 12, ro)));
        }
        if (!first) {
            json.append(",\n");
        }
        json.append('"').append(name).append("\": {\"allFormats\": ").append(allFormats);
        json.append(", \"threads\": [");
        for (int i = 0; i < p.threads.size(); i++) {
            json.append(i > 0 ? ", " : "").append(p.threads.get(i).rgb);
        }
        json.append("],\n  \"entries\": ");
        entries(json, p.stitches);
        json.append(",\n  \"records\": {");
        records(json, "dst", Records.of(p.stitches, DstWriter.MAX_RECORD, false, "DST"));
        if (allFormats) {
            json.append(", ");
            records(json, "exp", Records.of(p.stitches, ExpWriter.MAX_RECORD, true, "EXP"));
            json.append(", ");
            Records pes = Records.of(p.stitches, PesWriter.MAX_RECORD, true, "PES");
            records(json, "pes", pes);
            json.append(", ");
            records(json, "jef", Records.of(p.stitches, JefWriter.MAX_RECORD, true, "JEF"));
            int[] rgb = ThreadPalette.blockColors(p, pes.blockCount());
            json.append("},\n  \"pecCodes\": ");
            ints(json, ThreadPalette.unique(rgb, ThreadPalette.PEC));
            json.append(", \"jefCodes\": ");
            ints(json, ThreadPalette.nonRepeating(rgb, ThreadPalette.JEF));
        } else {
            json.append('}');
        }
        DstReader.Result read = DstReader.decode(DstWriter.encode(p.stitches, name, false));
        json.append(",\n  \"javaView\": ");
        entries(json, DstReader.interpolateTrims(read.stitches, 3).stitches());
        json.append(",\n  \"javaHeader\": {");
        boolean f = true;
        for (Map.Entry<String, String> h : read.header.entrySet()) {
            json.append(f ? "" : ", ").append('"').append(h.getKey()).append("\": \"").append(h.getValue())
                    .append('"');
            f = false;
        }
        json.append("}}");
        return false;
    }

    private static void entries(StringBuilder json, StitchList s) {
        json.append('[');
        for (int i = 0; i < s.size(); i++) {
            json.append(i > 0 ? ", " : "").append('[').append(s.cmd(i)).append(", ")
                    .append(Records.units(s.x(i))).append(", ").append(Records.units(s.y(i))).append(']');
        }
        json.append(']');
    }

    private static void records(StringBuilder json, String key, Records r) {
        json.append('"').append(key).append("\": {\"origin\": [").append(r.originX).append(", ")
                .append(r.originY).append("], \"list\": [");
        for (int i = 0; i < r.size(); i++) {
            json.append(i > 0 ? ", " : "").append('[').append(r.cmd(i)).append(", ").append(r.x(i))
                    .append(", ").append(r.y(i)).append(']');
        }
        json.append("]}");
    }

    private static void ints(StringBuilder json, int[] v) {
        json.append('[');
        for (int i = 0; i < v.length; i++) {
            json.append(i > 0 ? ", " : "").append(v[i]);
        }
        json.append(']');
    }

    /** Absichtlich fehlerhafte DST-Folgen: nur zum Abgleich der Schnitt-Erkennung mit pyembroidery. */
    static Map<String, Plan> checkOnlyPlans() {
        Map<String, Plan> m = new LinkedHashMap<>();
        m.put("unpaused2", jumps(2, false));
        m.put("unpaused3", jumps(3, false));
        m.put("afterColor4", jumps(4, true));
        StitchList z = new StitchList();
        z.stitch(0, 0, Kind.FILL, 0);
        z.stitch(1, 0, Kind.FILL, 0);
        z.add(StitchList.JUMP, 2, 0, Kind.TRAVEL, 0);
        z.add(StitchList.JUMP, 1, 0, Kind.TRAVEL, 0);
        z.stitch(1, 1, Kind.FILL, 0);
        m.put("zeroChain", IoFixtures.plan(z, 0));
        StitchList t = new StitchList();
        t.stitch(0, 0, Kind.FILL, 0);
        t.stitch(1, 0, Kind.FILL, 0);
        t.add(StitchList.TRIM, 1, 0, Kind.FILL, 0);
        t.stitch(1.5, 0, Kind.FILL, 0);
        t.add(StitchList.TRIM, 1.5, 0, Kind.FILL, 0);
        t.add(StitchList.COLOR_CHANGE, 1.5, 0, Kind.FILL, 1);
        t.add(StitchList.JUMP, 30, 0, Kind.PAUSE_TRAVEL, 1);
        t.stitch(30, 1, Kind.FILL, 1);
        m.put("trimNoTravel", IoFixtures.plan(t, 0, 0xFF0000));
        return m;
    }

    /** Stich, dann {@code n} Sprung-Einträge zu je 5 mm, dann Stich; wahlweise nach einem Farbwechsel. */
    private static Plan jumps(int n, boolean afterColor) {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(2, 0, Kind.FILL, 0);
        if (afterColor) {
            s.add(StitchList.COLOR_CHANGE, 2, 0, Kind.FILL, 1);
        }
        for (int i = 1; i <= n; i++) {
            s.add(StitchList.JUMP, 2 + 5 * i, 0, Kind.TRAVEL, afterColor ? 1 : 0);
        }
        s.stitch(2 + 5 * n, 2, Kind.FILL, afterColor ? 1 : 0);
        return afterColor ? IoFixtures.plan(s, 0, 0x00FF00) : IoFixtures.plan(s, 0);
    }
}
