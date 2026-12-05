package stick.server;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import stick.util.Json;

/**
 * Kleine Hilfen rund um {@link HttpExchange}: Körper begrenzt lesen, JSON antworten,
 * Fehler als Ausnahme durchreichen.
 */
final class Http {

    static final String JSON = "application/json; charset=utf-8";
    /** Obergrenze für JSON-Anfragen; Einstellungen sind wenige Kilobyte. */
    static final int MAX_JSON = 8 << 20;

    private Http() {
    }

    // Maschinenlesbare Fehlerkennungen („code“ neben dem deutschen „error“-Text).
    static final String BAD_REQUEST = "badRequest";
    static final String BAD_JSON = "badJson";
    static final String INVALID_SETTINGS = "invalidSettings";
    static final String NO_IMAGE = "noImage";
    /** Die genannte Bild-Kennung ist nicht (mehr) im Speicher — die Seite lädt das Bild neu hoch. */
    static final String IMAGE_GONE = "imageGone";
    static final String EMPTY_FILE = "emptyFile";
    static final String BAD_IMAGE = "badImage";
    static final String BAD_STITCH_FILE = "badStitchFile";
    static final String TOO_LARGE = "tooLarge";
    static final String CANCELLED = "cancelled";
    static final String PLANNER_MISSING = "plannerMissing";
    static final String BAD_FORMAT = "badFormat";
    static final String BAD_FILE_NAME = "badFileName";
    static final String BAD_FOLDER = "badFolder";
    static final String FILE_EXISTS = "fileExists";
    static final String NOT_WRITTEN = "notWritten";
    static final String FILE_GONE = "fileGone";
    static final String BAD_PROFILE = "badProfile";
    static final String PROFILE_NOT_FOUND = "profileNotFound";
    static final String FORBIDDEN = "forbidden";
    static final String NOT_FOUND = "notFound";
    static final String METHOD_NOT_ALLOWED = "methodNotAllowed";
    static final String IO_ERROR = "ioError";
    static final String OUT_OF_MEMORY = "outOfMemory";
    static final String INTERNAL = "internal";

    /**
     * Ein Fehler, der als {@code {"error": …, "code": …}} mit Status beim Nutzer ankommen soll.
     * Ohne Stack-Trace: er beschreibt eine Eingabe, keinen Programmfehler.
     */
    static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;
        final String code;
        final transient Map<String, Object> extra;

        Failure(int status, String code, String message) {
            this(status, code, message, Map.of());
        }

        Failure(int status, String code, String message, Map<String, Object> extra) {
            super(message, null, false, false);
            this.status = status;
            this.code = code;
            this.extra = extra;
        }

        Map<String, Object> body() {
            Map<String, Object> m = error(code, getMessage());
            m.putAll(extra);
            return m;
        }
    }

    /** Fehlerkörper {@code {"error": message, "code": code}} in fester Reihenfolge. */
    static Map<String, Object> error(String code, String message) {
        return obj("error", message, "code", code);
    }

    /** Liest den Körper, höchstens {@code max} Bytes (sonst 413, möglichst ohne ihn zu lesen). */
    static byte[] body(HttpExchange ex, int max) throws IOException {
        String len = ex.getRequestHeaders().getFirst("Content-Length");
        if (len != null && parseLength(len) > max) {
            throw tooLarge(max);
        }
        try (InputStream in = ex.getRequestBody()) {
            byte[] data = in.readNBytes(max + 1);
            if (data.length > max) {
                throw tooLarge(max);
            }
            return data;
        }
    }

    private static long parseLength(String v) {
        try {
            return Long.parseLong(v.strip());
        } catch (NumberFormatException e) {
            throw new Failure(400, BAD_REQUEST, "Ungültige Längenangabe der Anfrage.");
        }
    }

    private static Failure tooLarge(int max) {
        return new Failure(413, TOO_LARGE, "Die Datei ist zu groß (höchstens " + (max >> 20) + " MB).");
    }

    /** JSON-Objekt aus dem Körper; ein leerer Körper ist ein leeres Objekt. */
    static Map<String, Object> jsonBody(HttpExchange ex) throws IOException {
        byte[] b = body(ex, MAX_JSON);
        if (b.length == 0) {
            return new LinkedHashMap<>();
        }
        try {
            return Json.parseObject(new String(b, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new Failure(400, BAD_JSON, e.getMessage());
        }
    }

    static void json(HttpExchange ex, int status, Object value) throws IOException {
        send(ex, status, JSON, Json.write(value, false).getBytes(StandardCharsets.UTF_8));
    }

    static void send(HttpExchange ex, int status, String type, byte[] data) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, data.length == 0 ? -1 : data.length);
        if (data.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(data);
            }
        }
    }

    /** Kopfzeile {@code X-Filename} (URL-kodiert, wie {@code encodeURIComponent} sie schickt). */
    static String fileName(HttpExchange ex) {
        String raw = ex.getRequestHeaders().getFirst("X-Filename");
        String name = raw == null ? "" : decode(raw);
        if (name == null) {
            throw new Failure(400, BAD_FILE_NAME, "Ungültiger Dateiname.");
        }
        // Nur der letzte Teil zählt: ein Browser schickt nie einen Pfad, ein Skript vielleicht.
        return name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).strip();
    }

    /** Wert eines Parameters der Adresse ({@code ?name=wert}), sonst {@code null}. */
    static String query(HttpExchange ex, String name) {
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) {
            return null;
        }
        for (String part : q.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) {
                String v = decode(part.substring(eq + 1));
                return v == null || v.isBlank() ? null : v.strip();
            }
        }
        return null;
    }

    /** Prozent-Dekodierung (UTF-8) ohne die „+ = Leerzeichen“-Regel von Formularen; {@code null} bei Unsinn. */
    static String decode(String raw) {
        try {
            return URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * JSON-Objekt mit fester Schlüsselreihenfolge ({@code Map.of} ordnet je Programmlauf anders an):
     * abwechselnd Schlüssel und Wert.
     */
    static Map<String, Object> obj(Object... keyValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    /** Text-Feld aus einem JSON-Objekt, oder {@code fallback}. */
    static String string(Map<String, Object> m, String key, String fallback) {
        return m.get(key) instanceof String s ? s : fallback;
    }

    static boolean flag(Map<String, Object> m, String key) {
        return Boolean.TRUE.equals(m.get(key));
    }
}
