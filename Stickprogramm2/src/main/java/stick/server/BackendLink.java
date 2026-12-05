package stick.server;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import stick.io.DstOptions;
import stick.io.Exporter;
import stick.plan.Plan;
import stick.util.Json;

/**
 * Legt einen exportierten Entwurf zusätzlich als gespeichertes Muster im Stick-Backend ab
 * (Haken „im Stickbackend als Muster speichern“ im Export-Dialog).
 *
 * <p>Übertragen wird immer die <b>DST-Fassung desselben Plans</b>: bei einem DST-Export genau
 * die gespeicherte Datei, bei jedem anderen Format (PES, SVG, PNG …) eine aus demselben Plan
 * geschriebene DST. Das Backend legt sie mit seinem normalen Lader ab — dasselbe Ergebnis wie
 * „Datei laden“ + „Speichern“ dort, nur ohne den Umweg.</p>
 *
 * <p>Wirft nie: Läuft das Backend nicht, ist die Datei trotzdem gespeichert; das Ergebnis sagt
 * dann nur, dass die Übernahme nicht geklappt hat.</p>
 */
final class BackendLink {

    /** Adresse des Stick-Backends (fest, siehe sticken-starten.command). */
    static final String BACKEND_URL = "http://127.0.0.1:8420";

    private BackendLink() {
    }

    /**
     * @param plan      der exportierte Plan
     * @param written   die gespeicherte Datei
     * @param name      Name des Musters im Backend (Dateiname ohne Endung)
     * @param overwrite ein gleichnamiges Backend-Muster ersetzen — nur, wenn auch die Datei
     *                  bewusst ersetzt wurde; sonst legt das Backend „Name (2)“ an
     * @return {@code ok}, bei Erfolg {@code name}, sonst {@code message}
     */
    static Map<String, Object> savePattern(Plan plan, Path written, String name, boolean overwrite) {
        Map<String, Object> out = new LinkedHashMap<>();
        Path tmpDir = null;
        try {
            byte[] dst;
            if (written.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".dst")) {
                dst = Files.readAllBytes(written);
            } else {
                tmpDir = Files.createTempDirectory("stick-backend-");
                Path tmp = tmpDir.resolve(name.isBlank() ? "muster.dst" : name + ".dst");
                Exporter.write(plan, tmp, DstOptions.defaults(), null);
                dst = Files.readAllBytes(tmp);
            }
            String query = "name=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                    + "&ext=dst&overwrite=" + overwrite;
            HttpRequest req = HttpRequest.newBuilder(URI.create(BACKEND_URL + "/api/patterns/import?" + query))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(dst))
                    .build();
            // HTTP/1.1 ausdrücklich: sonst versucht der Client ein HTTP/2-Upgrade, das der
            // Server des Backends (uvicorn) mit 400 ablehnt.
            HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(3)).build();
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Object parsed = parse(res.body());
            if (res.statusCode() == 200 && parsed instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("ok"))) {
                out.put("ok", true);
                out.put("name", String.valueOf(m.get("name")));
            } else {
                String detail = parsed instanceof Map<?, ?> m && m.get("detail") instanceof String d ? d
                        : "Antwort " + res.statusCode();
                out.put("ok", false);
                out.put("message", "Das Stick-Backend hat das Muster nicht übernommen: " + detail);
            }
        } catch (ConnectException | HttpTimeoutException e) {
            out.put("ok", false);
            out.put("message", "Das Stick-Backend läuft nicht (" + BACKEND_URL
                    + ") — die Datei ist gespeichert, im Backend aber nicht als Muster angelegt.");
        } catch (IOException e) {
            out.put("ok", false);
            out.put("message", "Übernahme ins Stick-Backend fehlgeschlagen: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.put("ok", false);
            out.put("message", "Übernahme ins Stick-Backend abgebrochen.");
        } finally {
            if (tmpDir != null) {
                deleteQuietly(tmpDir);
            }
        }
        return out;
    }

    private static Object parse(String body) {
        try {
            return Json.parse(body);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void deleteQuietly(Path dir) {
        try (var files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                Files.deleteIfExists(f);
            }
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // Temp-Ordner: räumt das System notfalls selbst auf.
        }
    }
}
