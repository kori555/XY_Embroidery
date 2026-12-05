package stick.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import stick.testkit.Check;

public class JsonTest {

    public JsonTest() {
    }

    public void testPrimitives() {
        Check.equal(Boolean.TRUE, Json.parse("true"), "true");
        Check.equal(Boolean.FALSE, Json.parse(" false "), "false");
        Check.equal(null, Json.parse("null"), "null");
        Check.equal(12L, Json.parse("12"), "ganze Zahl als Long");
        Check.equal(0L, Json.parse("-0"), "-0");
        Check.equal(-7L, Json.parse("-7"), "negativ");
        Check.equal(1500.0, Json.parse("1.5e3"), "Exponent");
        Check.equal(-0.025, Json.parse("-2.5E-2"), "negativer Exponent");
        Check.equal(3.0, Json.parse("3E+0"), "Exponent mit Plus");
        Check.equal(0.5, Json.parse("0.5"), "Bruch");
        Check.equal(Long.MAX_VALUE, Json.parse("9223372036854775807"), "größtes long");
        Check.equal(Long.MIN_VALUE, Json.parse("-9223372036854775808"), "kleinstes long");
        Check.equal(9.223372036854775808E18, Json.parse("9223372036854775808"), "zu groß für long → Double");
        Check.equal("Grüße", Json.parse((char) 0xFEFF + "\"Grüße\""), "Byte-Order-Mark überspringen");
    }

    public void testStringEscapes() {
        Check.equal("a\"b\\c/d\b\f\n\r\t", Json.parse("\"a\\\"b\\\\c\\/d\\b\\f\\n\\r\\t\""), "Escapes");
        Check.equal("ü€", Json.parse("\"\\u00fc\\u20AC\""), "Unicode-Escapes");
        Check.equal("😀", Json.parse("\"\\ud83d\\ude00\""), "Ersatzpaar");
        Check.equal("", Json.parse("\"\""), "leerer Text");
        Check.equal("Ä ö ß", Json.parse("\"Ä ö ß\""), "Umlaute roh");
    }

    public void testNestedKeepsOrder() {
        Object v = Json.parse("{\"z\": [1, {\"b\": null, \"a\": [true, []]}], \"a\": {}, \"m\": -1.25}");
        Check.isTrue(v instanceof LinkedHashMap, "Objekt als LinkedHashMap");
        Map<?, ?> m = (Map<?, ?>) v;
        Check.equal(List.of("z", "a", "m"), new ArrayList<>(m.keySet()), "Reihenfolge der Schlüssel");
        List<?> z = (List<?>) m.get("z");
        Check.equal(1L, z.get(0), "erstes Element");
        Map<?, ?> inner = (Map<?, ?>) z.get(1);
        Check.isTrue(inner.containsKey("b") && inner.get("b") == null, "null-Wert bleibt als Schlüssel");
        Check.equal(Arrays.asList(true, List.of()), inner.get("a"), "Feld in Feld");
        Check.equal(Map.of(), m.get("a"), "leeres Objekt");
        Check.equal(-1.25, m.get("m"), "Zahl");
        Check.equal(2L, ((Map<?, ?>) Json.parse("{\"k\":1,\"k\":2}")).get("k"), "doppelter Schlüssel: letzter gewinnt");
    }

    public void testErrorPositions() {
        expectError("{\n  \"a\": 1,\n  \"b\" 2\n}", 3, 7, "„:“");
        expectError("[1, 2,]", 1, 7, "Komma vor „]“");
        expectError("{\"a\": 1,}", 1, 9, "Komma vor „}“");
        expectError("\"abc", 1, 1, "schließendes Anführungszeichen");
        expectError("\"a\\qb\"", 1, 3, "Escape-Sequenz „\\q“");
        expectError("\"a\\u12G4\"", 1, 7, "Hex-Ziffern");
        expectError("01", 1, 2, "führende Nullen");
        expectError("1.", 1, 3, "Dezimalpunkt");
        expectError("1e", 1, 3, "Exponenten");
        expectError("-", 1, 2, "Ziffer");
        expectError("tru", 1, 1, "„true“");
        expectError("", 1, 1, "unerwartetes Ende");
        expectError("   ", 1, 4, "unerwartetes Ende");
        expectError("{} x", 1, 4, "nach dem Ende");
        expectError("[1 2]", 1, 4, "„,“ oder „]“");
        expectError("{\"a\" : 1 \"b\": 2}", 1, 10, "„,“ oder „}“");
        expectError("{1: 2}", 1, 2, "Schlüssel in Anführungszeichen");
        expectError("\"a\nb\"", 1, 3, "Zeichen U+000A");
        expectError("1e999", 1, 1, "zu groß");
        expectError("[\n\n  @]", 3, 3, "„@“");
        expectError("[" + "[".repeat(600), 1, 513, "verschachtelt");
        Json.ParseException e = Check.throwsAny(Json.ParseException.class, () -> Json.parseObject("[1]"), "Objekt");
        Check.isTrue(e.getMessage().contains("Objekt"), "parseObject verlangt Objekt: " + e.getMessage());
    }

    private static void expectError(String text, int line, int column, String fragment) {
        Json.ParseException e = Check.throwsAny(Json.ParseException.class, () -> Json.parse(text), "Fehler bei " + text);
        Check.equal(line, e.line(), "Zeile bei " + text + " (" + e.getMessage() + ")");
        Check.equal(column, e.column(), "Spalte bei " + text + " (" + e.getMessage() + ")");
        Check.isTrue(e.getMessage().contains(fragment), "Meldung zu " + text + " enthält " + fragment + ": " + e.getMessage());
        Check.isTrue(e.getMessage().startsWith("Ungültiges JSON in Zeile " + line + ", Spalte " + column + ": "),
                "Meldungsformat: " + e.getMessage());
    }

    public void testWriteCompactAndPretty() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", 80.0);
        m.put("d", 0.15);
        m.put("i", 3);
        m.put("l", -5L);
        m.put("f", 0.1f);
        m.put("t", "a\"b\\c\n\u0001" + (char) 0x2028 + "ü");
        m.put("b", true);
        m.put("z", null);
        m.put("e", List.of());
        m.put("o", Map.of());
        m.put("x", List.of(1e-5, 1.5e20));
        Check.equal("{\"n\":80,\"d\":0.15,\"i\":3,\"l\":-5,\"f\":0.1,\"t\":\"a\\\"b\\\\c\\n\\u0001\\u2028ü\",\"b\":true,"
                + "\"z\":null,\"e\":[],\"o\":{},\"x\":[1.0E-5,1.5E20]}", Json.write(m, false), "kompakt");
        Map<String, Object> small = new LinkedHashMap<>();
        small.put("a", 1L);
        small.put("b", List.of(true, "x"));
        small.put("c", Map.of("k", 2.5));
        Check.equal("{\n  \"a\": 1,\n  \"b\": [\n    true,\n    \"x\"\n  ],\n  \"c\": {\n    \"k\": 2.5\n  }\n}",
                Json.write(small, true), "eingerückt");
    }

    public void testRoundTrip() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("drittel", 1.0 / 3);
        m.put("summe", 0.1 + 0.2);
        m.put("klein", Double.MIN_VALUE);
        m.put("groß", Double.MAX_VALUE);
        m.put("minusNull", -0.0);
        m.put("text", "Tab\tNeu\nEmoji 😀 „Anführung“ \u0000");
        m.put("liste", new ArrayList<>(List.of(1L, -2L, 3.5, "x", false)));
        Object back = Json.parse(Json.write(m, true));
        Check.equal(m, back, "pretty round trip");
        Check.equal(m, Json.parse(Json.write(m, false)), "compact round trip");
        Check.equal(Json.write(m, true), Json.write(back, true), "stabil geschrieben");
    }

    public void testWriteRejects() {
        Check.throwsAny(IllegalArgumentException.class, () -> Json.write(Double.NaN, false), "NaN");
        Check.throwsAny(IllegalArgumentException.class, () -> Json.write(List.of(Double.POSITIVE_INFINITY), false), "Inf");
        Check.throwsAny(IllegalArgumentException.class, () -> Json.write(new Object(), false), "fremder Typ");
        Check.throwsAny(IllegalArgumentException.class, () -> Json.write(Map.of(1, 2), false), "Zahl als Schlüssel");
        List<Object> loop = new ArrayList<>();
        loop.add(loop);
        Check.throwsAny(IllegalArgumentException.class, () -> Json.write(loop, false), "Kreisbezug");
    }

    /** Große Datei: Rechenzeit messen, damit Profile/Server nie spürbar warten. */
    public void testPerformance() {
        List<Object> rows = new ArrayList<>();
        for (int i = 0; i < 100_000; i++) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", (long) i);
            r.put("x", i * 0.1 + 0.05);
            r.put("name", "Ebene Nr. " + i + " „grün“");
            r.put("on", i % 2 == 0);
            rows.add(r);
        }
        long t0 = System.nanoTime();
        String text = Json.write(rows, true);
        long t1 = System.nanoTime();
        Object back = Json.parse(text);
        long t2 = System.nanoTime();
        Check.equal(rows, back, "große Liste");
        System.out.printf("         Json: %.1f MB schreiben %d ms, lesen %d ms%n", text.length() / 1e6,
                (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000);
        Check.atMost(2000, (t2 - t0) / 1e6, "Zeit für 100 000 Einträge (ms)");
    }
}
