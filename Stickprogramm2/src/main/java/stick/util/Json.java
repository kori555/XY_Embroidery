package stick.util;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Kleines JSON nach RFC 8259 — Lesen und Schreiben ohne Fremdbibliothek.
 *
 * <p>Abbildung: Objekt ↔ {@link LinkedHashMap} (die Reihenfolge der Schlüssel bleibt,
 * damit gespeicherte Dateien stabil und lesbar sind), Feld ↔ {@link ArrayList},
 * Text ↔ {@link String}, {@code true/false} ↔ {@link Boolean}, {@code null} ↔ {@code null}.
 * Zahlen ohne Bruchteil und Exponent, die in ein {@code long} passen, werden {@link Long},
 * alle anderen {@link Double}. Wer Zahlen liest, nimmt deshalb {@link Number}.</p>
 *
 * <p>Doppelte Schlüssel: der letzte gewinnt (wie in JavaScript).</p>
 */
public final class Json {

    /** Tiefer verschachtelte Daten werden abgelehnt, statt den Aufrufstapel zu sprengen. */
    private static final int MAX_DEPTH = 512;

    private Json() {
    }

    /** Fehler beim Lesen, mit Zeile und Spalte (beide ab 1) der Fundstelle. */
    public static final class ParseException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final int line;
        private final int column;

        ParseException(String detail, int line, int column) {
            super("Ungültiges JSON in Zeile " + line + ", Spalte " + column + ": " + detail);
            this.line = line;
            this.column = column;
        }

        public int line() {
            return line;
        }

        public int column() {
            return column;
        }
    }

    /** Liest genau einen JSON-Wert; danach darf nur noch Leerraum folgen. */
    public static Object parse(String text) {
        Reader r = new Reader(text);
        Object v = r.value();
        r.end();
        return v;
    }

    /** Wie {@link #parse}, verlangt aber ein Objekt auf oberster Ebene (Einstellungs- und Profildateien). */
    public static Map<String, Object> parseObject(String text) {
        Reader r = new Reader(text);
        r.skipWs();
        if (r.peek() != '{') {
            throw r.error("ein Objekt „{ … }“ erwartet");
        }
        Map<String, Object> m = r.object();
        r.end();
        return m;
    }

    /**
     * Schreibt einen Wert als JSON. Erlaubt sind {@code null}, {@link String}, {@link Boolean},
     * ganzzahlige Zahlentypen, {@link Double}, {@link Float}, {@link Map} mit Text-Schlüsseln
     * und {@link Collection}. {@code pretty} rückt mit zwei Leerzeichen ein.
     *
     * @throws IllegalArgumentException bei anderen Typen, NaN/Unendlich oder Kreisbezügen
     */
    public static String write(Object value, boolean pretty) {
        Writer w = new Writer(pretty);
        w.value(value, 0);
        return w.sb.toString();
    }

    // ------------------------------------------------------------------ Lesen

    private static final class Reader {
        private final String s;
        private final int len;
        private int pos;
        private int depth;

        Reader(String text) {
            s = text;
            len = text.length();
            // Byte-Order-Mark von Windows-Editoren überspringen, sonst scheitert jede solche Datei.
            pos = len > 0 && text.charAt(0) == 0xFEFF ? 1 : 0;
        }

        /** Nächstes Zeichen oder −1 am Ende. */
        int peek() {
            return pos < len ? s.charAt(pos) : -1;
        }

        void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        void end() {
            skipWs();
            if (pos < len) {
                throw error("unerwartetes " + show(s.charAt(pos)) + " nach dem Ende der Daten");
            }
        }

        Object value() {
            skipWs();
            int c = peek();
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return string();
                case 't':
                    return literal("true", Boolean.TRUE);
                case 'f':
                    return literal("false", Boolean.FALSE);
                case 'n':
                    return literal("null", null);
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return number();
                    }
                    throw error(c < 0 ? "ein Wert erwartet" : "unerwartetes " + show((char) c));
            }
        }

        LinkedHashMap<String, Object> object() {
            enter();
            pos++;
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek() == '}') {
                pos++;
                depth--;
                return map;
            }
            while (true) {
                skipWs();
                if (peek() != '"') {
                    throw error(peek() == '}' ? "Komma vor „}“ ist nicht erlaubt"
                            : "Schlüssel in Anführungszeichen erwartet");
                }
                String key = string();
                skipWs();
                if (peek() != ':') {
                    throw error("„:“ nach dem Schlüssel „" + key + "“ erwartet");
                }
                pos++;
                map.put(key, value());
                skipWs();
                int c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == '}') {
                    pos++;
                    depth--;
                    return map;
                } else {
                    throw error("„,“ oder „}“ erwartet");
                }
            }
        }

        List<Object> array() {
            enter();
            pos++;
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek() == ']') {
                pos++;
                depth--;
                return list;
            }
            while (true) {
                skipWs();
                if (peek() == ']') {
                    throw error("Komma vor „]“ ist nicht erlaubt");
                }
                list.add(value());
                skipWs();
                int c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == ']') {
                    pos++;
                    depth--;
                    return list;
                } else {
                    throw error("„,“ oder „]“ erwartet");
                }
            }
        }

        private void enter() {
            if (++depth > MAX_DEPTH) {
                throw error("zu tief verschachtelt (mehr als " + MAX_DEPTH + " Ebenen)");
            }
        }

        String string() {
            int open = pos++;
            StringBuilder sb = null;
            int chunk = pos;
            while (true) {
                if (pos >= len) {
                    pos = open;
                    throw error("Text ohne schließendes Anführungszeichen");
                }
                char c = s.charAt(pos);
                if (c == '"') {
                    String out = sb == null ? s.substring(chunk, pos) : sb.append(s, chunk, pos).toString();
                    pos++;
                    return out;
                }
                if (c < 0x20) {
                    throw error(show(c) + " im Text muss als Escape-Sequenz stehen (z. B. \\n)");
                }
                if (c != '\\') {
                    pos++;
                    continue;
                }
                if (sb == null) {
                    sb = new StringBuilder();
                }
                sb.append(s, chunk, pos);
                pos++;
                sb.append(escape());
                chunk = pos;
            }
        }

        /**
         * Liest das Zeichen nach einem Backslash; {@code pos} steht danach hinter der Sequenz,
         * bei einem Fehler auf dem Backslash.
         */
        private char escape() {
            int e = peek();
            pos++;
            switch (e) {
                case '"':
                    return '"';
                case '\\':
                    return '\\';
                case '/':
                    return '/';
                case 'b':
                    return '\b';
                case 'f':
                    return '\f';
                case 'n':
                    return '\n';
                case 'r':
                    return '\r';
                case 't':
                    return '\t';
                case 'u':
                    int v = 0;
                    for (int i = 0; i < 4; i++) {
                        int d = pos < len ? Character.digit(s.charAt(pos), 16) : -1;
                        if (d < 0) {
                            throw error("vier Hex-Ziffern nach „\\u“ erwartet");
                        }
                        v = v * 16 + d;
                        pos++;
                    }
                    // Ersatzpaare (Emoji) ergeben sich von selbst aus zwei \\u-Folgen.
                    return (char) v;
                default:
                    pos -= 2;
                    throw error(e < 0 ? "unerwartetes Ende nach „\\“"
                            : "ungültige Escape-Sequenz „\\" + (char) e + "“");
            }
        }

        Object number() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            if (peek() == '0') {
                pos++;
                if (isDigit(peek())) {
                    throw error("führende Nullen sind nicht erlaubt");
                }
            } else if (isDigit(peek())) {
                digits();
            } else {
                throw error("Ziffer erwartet");
            }
            boolean integral = true;
            if (peek() == '.') {
                integral = false;
                pos++;
                if (!isDigit(peek())) {
                    throw error("Ziffer nach dem Dezimalpunkt erwartet");
                }
                digits();
            }
            if (peek() == 'e' || peek() == 'E') {
                integral = false;
                pos++;
                if (peek() == '+' || peek() == '-') {
                    pos++;
                }
                if (!isDigit(peek())) {
                    throw error("Ziffer im Exponenten erwartet");
                }
                digits();
            }
            String t = s.substring(start, pos);
            if (integral) {
                // 18 Zeichen passen immer in long; längere prüft BigInteger (selten).
                if (t.length() <= 18) {
                    return Long.parseLong(t);
                }
                BigInteger b = new BigInteger(t);
                if (b.bitLength() < 64) {
                    return b.longValue();
                }
            }
            double d = Double.parseDouble(t);
            if (Double.isInfinite(d)) {
                pos = start;
                throw error("Zahl zu groß");
            }
            return d;
        }

        private void digits() {
            while (isDigit(peek())) {
                pos++;
            }
        }

        private static boolean isDigit(int c) {
            return c >= '0' && c <= '9';
        }

        private Object literal(String word, Object value) {
            if (!s.startsWith(word, pos)) {
                throw error("unbekanntes Wort — gemeint ist wohl „" + word + "“");
            }
            pos += word.length();
            return value;
        }

        ParseException error(String detail) {
            int line = 1;
            int col = 1;
            int stop = Math.min(pos, len);
            for (int i = 0; i < stop; i++) {
                if (s.charAt(i) == '\n') {
                    line++;
                    col = 1;
                } else {
                    col++;
                }
            }
            if (pos >= len && !detail.startsWith("unerwartetes Ende")) {
                detail = "unerwartetes Ende der Daten, " + detail;
            }
            return new ParseException(detail, line, col);
        }

        private static String show(char c) {
            return c < 0x20 || c == 0x7F ? String.format("Zeichen U+%04X", (int) c) : "Zeichen „" + c + "“";
        }
    }

    // --------------------------------------------------------------- Schreiben

    private static final class Writer {
        final StringBuilder sb = new StringBuilder(256);
        final boolean pretty;

        Writer(boolean pretty) {
            this.pretty = pretty;
        }

        void value(Object v, int level) {
            if (level > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON zu tief verschachtelt — Kreisbezug?");
            }
            switch (v) {
                case null -> sb.append("null");
                case String str -> string(str);
                case Boolean b -> sb.append(b.booleanValue());
                case Long n -> sb.append(n.longValue());
                case Integer n -> sb.append(n.intValue());
                case Short n -> sb.append(n.shortValue());
                case Byte n -> sb.append(n.byteValue());
                case Double d -> number(d);
                // Über den Text, damit 0.1f als 0.1 erscheint und nicht als 0.10000000149011612.
                case Float f -> number(Double.parseDouble(f.toString()));
                case Map<?, ?> m -> object(m, level);
                case Collection<?> c -> array(c, level);
                default -> throw new IllegalArgumentException(
                        "JSON kann den Typ „" + v.getClass().getName() + "“ nicht darstellen");
            }
        }

        private void number(double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("JSON kennt keinen Zahlenwert „" + d + "“");
            }
            // Ganze Werte ohne „.0“ — Profile bleiben so lesbar wie von Hand geschrieben; −0,0 behält
            // sein Vorzeichen, damit der Rundlauf verlustfrei bleibt.
            if (d == Math.rint(d) && Math.abs(d) < 1e15 && !(d == 0 && 1 / d < 0)) {
                sb.append((long) d);
            } else {
                sb.append(d);
            }
        }

        private void object(Map<?, ?> m, int level) {
            if (m.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!(e.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("JSON-Schlüssel müssen Texte sein, nicht „" + e.getKey() + "“");
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                newline(level + 1);
                string(key);
                sb.append(pretty ? ": " : ":");
                value(e.getValue(), level + 1);
            }
            newline(level);
            sb.append('}');
        }

        private void array(Collection<?> c, int level) {
            if (c.isEmpty()) {
                sb.append("[]");
                return;
            }
            sb.append('[');
            boolean first = true;
            for (Object o : c) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                newline(level + 1);
                value(o, level + 1);
            }
            newline(level);
            sb.append(']');
        }

        private void newline(int level) {
            if (pretty) {
                sb.append('\n');
                for (int i = 0; i < level; i++) {
                    sb.append("  ");
                }
            }
        }

        private void string(String str) {
            sb.append('"');
            int chunk = 0;
            for (int i = 0, n = str.length(); i < n; i++) {
                char c = str.charAt(i);
                // U+2028/2029 sind gültiges JSON, brechen aber eingebettetes JavaScript.
                if (c >= 0x20 && c != '"' && c != '\\' && c != 0x2028 && c != 0x2029) {
                    continue;
                }
                sb.append(str, chunk, i);
                chunk = i + 1;
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    default -> sb.append(String.format("\\u%04x", (int) c));
                }
            }
            sb.append(str, chunk, str.length());
            sb.append('"');
        }
    }
}
