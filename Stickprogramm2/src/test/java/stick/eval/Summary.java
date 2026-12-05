package stick.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Markdown-Tabellen der Auswertung aus den JSON-Zeilen von {@link EvalMain}. Zahlen mit
 * Dezimalpunkt, damit sich die Tabellen maschinell weiterverarbeiten lassen.
 */
final class Summary {

    private Summary() {
    }

    /** Eine Zeile je Fall: Umfang, Verbindungen, Maschinengrenzen, Abdeckung, Überstand, Zeiten. */
    static String table(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        header(sb, "Fall", "B×H mm", "Farben", "Stiche", "Faden m", "verdeckt mm", "obenauf mm", "Stoff mm",
                "längstes sichtb. mm", "Pausenwege mm", "Brücken", "Schnitte", "Farbw.", "max. Stich mm",
                "> Grenze", "Sprünge o. P.", "kurz", "Abdeckung min %", "Überstand mm", "max. Überstand mm", "Rahmen", "DstCheck", "gleich 2×",
                "Analyse ms", "Plan ms", "Kennz. ms");
        for (Map<String, Object> r : rows) {
            Map<?, ?> t = map(r.get("timings"));
            if (!Boolean.TRUE.equals(r.get("ok"))) {
                row(sb, r.get("case"), "Fehler: " + r.get("error"), "", "", "", "", "", "", "", "", "", "", "", "",
                        "", "", "", "", "", "", "", "", "", num(t.get("analyzeMs"), 0), num(t.get("planMs"), 0), "");
                continue;
            }
            Map<?, ?> st = map(r.get("stats"));
            Map<?, ?> c = map(st.get("connectorMm"));
            List<?> problems = (List<?>) map(r.get("dstCheck")).get("problems");
            row(sb, r.get("case"),
                    num(st.get("designWidthMm"), 1) + "×" + num(st.get("designHeightMm"), 1),
                    ((List<?>) st.get("threadMmPerThread")).size(),
                    st.get("needles"),
                    num(((Number) st.get("threadMm")).doubleValue() / 1000, 2),
                    num(c.get("hidden"), 0), num(c.get("onTop"), 0), num(c.get("bare"), 0),
                    num(c.get("longestVisible"), 1), num(c.get("pause"), 0),
                    st.get("bridgesCount"), st.get("trims"), st.get("colorChanges"),
                    num(st.get("maxMoveMm"), 1), st.get("movesOverLimit"), st.get("unpausedJumps"),
                    st.get("shortStitches"),
                    st.containsKey("coverageMin") ? num(((Number) st.get("coverageMin")).doubleValue() * 100, 1) : "–",
                    num(st.get("spillMm"), 1), num(st.get("maxSpillMm"), 2),
                    Boolean.TRUE.equals(st.get("fitsHoop")) ? "passt" : "zu groß",
                    problems.isEmpty() ? "ok" : problems.size() + " Probleme",
                    !r.containsKey("deterministic") ? "–" : Boolean.TRUE.equals(r.get("deterministic")) ? "ja" : "NEIN",
                    num(t.get("analyzeMs"), 0), num(t.get("planMs"), 0), num(t.get("statsMs"), 0));
        }
        return sb.toString();
    }

    /**
     * Unsere Kennzahlen neben denen von evaldst.py. Gleich sein müssen: STITCH-Datensätze,
     * Farbwechsel, Schnitte (unsere TRIM gegen die Pausen, die das Backend beim Lesen erzeugt —
     * mehr dort hieße ungewollte Pausen) und zu lange STITCH-Bewegungen. Zu lange Sprünge zeigt
     * die Tabelle nur: evaldst liest die Datei roh, sieht unseren Schnitt-Dreier also als
     * gewöhnliche Sprünge und hält die gekurbelten Wege danach für ungewollt.
     */
    static String compare(List<Map<String, Object>> rows, List<Object> py) {
        StringBuilder sb = new StringBuilder();
        header(sb, "Fall", "STITCH wir/py", "JUMP-Datens. wir/py", "Farbw. wir/py", "Schnitte wir/Backend",
                "zu lang wir/py", "Sprünge > Grenze py", "max. Stich mm wir/py", "B×H mm wir/py", "Faden m wir/py",
                "kurz wir/py", "Urteil");
        for (Map<String, Object> r : rows) {
            if (!Boolean.TRUE.equals(r.get("ok"))) {
                continue;
            }
            Map<?, ?> p = find(py, r.get("case") + ".dst");
            if (p == null) {
                row(sb, r.get("case"), "evaldst.py ohne Ergebnis", "", "", "", "", "", "", "", "", "", "");
                continue;
            }
            Map<?, ?> st = map(r.get("stats"));
            List<String> diff = new ArrayList<>();
            String stitches = pair(st.get("stitchRecords"), p.get("stitches"), "STITCH", diff);
            String cc = pair(st.get("colorChanges"), p.get("color_changes"), "Farbwechsel", diff);
            String trims = pair(st.get("trims"), p.get("trims_backend"), "Schnitte", diff);
            String over = pair(st.get("movesOverLimit"), p.get("critical_nopause_stitch"), "zu lang", diff);
            row(sb, r.get("case"), stitches, st.get("jumpRecords") + " / " + p.get("jump_records"), cc, trims, over,
                    p.get("critical_nopause_jump"),
                    num(st.get("maxMoveMm"), 1) + " / " + num(p.get("max_stitch_cheb_mm"), 1),
                    num(st.get("designWidthMm"), 1) + "×" + num(st.get("designHeightMm"), 1) + " / "
                            + num(p.get("width_mm"), 1) + "×" + num(p.get("height_mm"), 1),
                    num(((Number) st.get("threadMm")).doubleValue() / 1000, 2) + " / "
                            + num(((Number) p.get("total_thread_mm")).doubleValue() / 1000, 2),
                    st.get("shortStitches") + " / " + p.get("short_stitches"),
                    diff.isEmpty() ? "gleich" : "ABWEICHUNG: " + String.join(", ", diff));
        }
        return sb.toString();
    }

    private static String pair(Object ours, Object theirs, String name, List<String> diff) {
        long a = ((Number) ours).longValue();
        long b = ((Number) theirs).longValue();
        if (a != b) {
            diff.add(name);
        }
        return a + " / " + b;
    }

    private static Map<?, ?> find(List<Object> py, String file) {
        for (Object o : py) {
            if (o instanceof Map<?, ?> m && file.equals(m.get("file"))) {
                return m;
            }
        }
        return null;
    }

    private static Map<?, ?> map(Object o) {
        return o instanceof Map<?, ?> m ? m : Map.of();
    }

    private static String num(Object v, int decimals) {
        return v instanceof Number n ? String.format(Locale.ROOT, "%." + decimals + "f", n.doubleValue()) : "–";
    }

    private static void header(StringBuilder sb, String... cols) {
        sb.append("| ").append(String.join(" | ", cols)).append(" |\n|");
        sb.append("---|".repeat(cols.length)).append('\n');
    }

    private static void row(StringBuilder sb, Object... cells) {
        sb.append('|');
        for (Object c : cells) {
            sb.append(' ').append(c).append(" |");
        }
        sb.append('\n');
    }
}
