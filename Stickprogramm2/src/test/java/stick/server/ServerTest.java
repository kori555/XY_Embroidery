package stick.server;

import stick.testkit.TestFiles;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;
import stick.image.Analyzer;
import stick.io.DstCheck;
import stick.io.DstWriter;
import stick.io.Exporter;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.settings.FillType;
import stick.settings.Machine;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.util.Cancel;
import stick.util.Json;
import stick.testkit.Check;

/**
 * Startet den Server im Prozess auf einem freien Port und spricht jeden Endpunkt über HTTP an.
 * Profile, Sicherungen und Exporte landen in einem Temp-Ordner, der danach gelöscht wird.
 */
public final class ServerTest {

    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final List<Path> revealed = new ArrayList<>();
    private StickServer server;
    private Path dir;

    // ------------------------------------------------------------ Grundlagen

    public void testInfoStaticAndErrors() throws Exception {
        start(o -> { });
        try {
            HttpResponse<byte[]> info = get("/api/info");
            Check.equal(200, info.statusCode(), "info");
            Check.equal("no-store", info.headers().firstValue("Cache-Control").orElse(""), "kein Caching");
            Map<String, Object> m = json(info);
            Check.equal("Stickprogramm", m.get("app"), "Name");
            Check.equal(FillType.values().length, ((List<?>) m.get("fillTypes")).size(), "alle Sticharten");
            Check.isTrue(!((List<?>) m.get("hoops")).isEmpty(), "Rahmen");
            Check.equal("dst", ((Map<?, ?>) ((List<?>) m.get("formats")).get(0)).get("ext"), "DST zuerst");
            Check.equal(dir.resolve("export").toString(), m.get("exportFolder"), "Exportordner");
            Check.isTrue(m.get("defaults") instanceof Map, "Voreinstellungen");

            Check.equal(false, json(get("/api/progress")).get("running"), "nichts läuft");

            HttpResponse<byte[]> index = get("/");
            Check.isTrue(index.statusCode() == 200 || index.statusCode() == 404, "Startseite: " + index.statusCode());
            Check.isTrue(index.headers().firstValue("Content-Type").orElse("").startsWith("text/html"), "HTML");

            HttpResponse<byte[]> unknown = get("/api/gibtsnicht");
            Check.equal(404, unknown.statusCode(), "unbekannter Endpunkt");
            Check.equal("notFound", json(unknown).get("code"), "Kennung unbekannter Endpunkt");
            HttpResponse<byte[]> wrong = post("/api/info", Map.of());
            Check.equal(405, wrong.statusCode(), "falsche Methode");
            Check.equal("GET", wrong.headers().firstValue("Allow").orElse(""), "Allow");
            Check.equal("methodNotAllowed", json(wrong).get("code"), "Kennung falsche Methode");

            HttpResponse<byte[]> noImage = post("/api/analyze", Map.of());
            Check.equal(400, noImage.statusCode(), "ohne Bild");
            Check.isTrue(String.valueOf(json(noImage).get("error")).contains("kein Bild"), "Meldung ohne Bild");
            Check.equal("noImage", json(noImage).get("code"), "Kennung ohne Bild");
            Check.equal("noImage", json(post("/api/plan", Map.of())).get("code"), "Plan ohne Bild");
            Check.equal("noImage", json(post("/api/export", Map.of())).get("code"), "Export ohne Bild");
            HttpResponse<byte[]> broken = send("POST", "/api/plan", "{".getBytes(StandardCharsets.UTF_8), "X-Stick", "1");
            Check.equal(400, broken.statusCode(), "kaputtes JSON");
            Check.equal("badJson", json(broken).get("code"), "Kennung kaputtes JSON");
            HttpResponse<byte[]> notObject = post("/api/analyze", Map.of("settings", "abc"));
            Check.equal(400, notObject.statusCode(), "settings kein Objekt");
            Check.equal("invalidSettings", json(notObject).get("code"), "Kennung ungültige Einstellungen");
            Check.equal("invalidSettings", json(post("/api/profiles/x", Map.of("settings", List.of()))).get("code"),
                    "Kennung beim Profil");
        } finally {
            stop();
        }
    }

    public void testSecurity() throws Exception {
        start(o -> { });
        try {
            int p = server.port();
            Check.equal(200, raw("GET /api/info", "127.0.0.1:" + p), "richtiger Host");
            Check.equal(200, raw("GET /api/info", "localhost:" + p), "localhost");
            Check.equal(403, raw("GET /api/info", "evil.example:" + p), "fremder Host (DNS-Rebinding)");
            Check.equal(403, raw("GET /api/info", "127.0.0.1:" + (p + 1)), "falscher Port im Host");
            Check.equal(403, raw("GET /api/info", null), "ohne Host");
            Check.equal(403, raw("GET /api/info", "127.0.0.1:" + p, "Origin: http://evil.example"), "fremder Origin");
            Check.equal(200, raw("GET /api/info", "127.0.0.1:" + p, "Origin: http://127.0.0.1:" + p), "eigener Origin");
            Check.equal(405, raw("OPTIONS /api/plan", "127.0.0.1:" + p, "Origin: http://127.0.0.1:" + p,
                    "Access-Control-Request-Method: POST"), "keine Antwort auf Vorabfragen");

            // Fetch-Metadaten: /api/ nur von der eigenen Seite oder direkt aufgerufen.
            Check.equal(403, raw("GET /api/state", "127.0.0.1:" + p, "Sec-Fetch-Site: cross-site"), "cross-site");
            Check.equal(403, raw("GET /api/state", "127.0.0.1:" + p, "Sec-Fetch-Site: same-site"), "same-site");
            Check.equal(200, raw("GET /api/state", "127.0.0.1:" + p, "Sec-Fetch-Site: same-origin"), "same-origin");
            Check.equal(200, raw("GET /api/info", "127.0.0.1:" + p, "Sec-Fetch-Site: none"), "direkt aufgerufen");
            Check.isTrue(raw("GET /", "127.0.0.1:" + p, "Sec-Fetch-Site: cross-site") != 403,
                    "Startseite darf verlinkt werden");

            HttpResponse<byte[]> noHeader = send("POST", "/api/heartbeat", new byte[0]);
            Check.equal(403, noHeader.statusCode(), "POST ohne X-Stick");
            Check.equal("forbidden", json(noHeader).get("code"), "Kennung abgewiesen");
            Check.equal(403, send("POST", "/api/heartbeat", new byte[0], "X-Stick", "0").statusCode(),
                    "X-Stick falsch");
            Check.equal(403, send("DELETE", "/api/profiles/x", null).statusCode(), "DELETE ohne X-Stick");
            Check.equal(200, send("POST", "/api/heartbeat", new byte[0], "X-Stick", "1").statusCode(), "mit X-Stick");

            for (String path : List.of("/../../etc/passwd", "/%2e%2e/%2e%2e/etc/passwd", "/..%2f..%2fetc%2fhosts",
                    "/web/../stick/server/StickServer.class", "/stick/server/Http.class", "/.hidden.css",
                    "/a//b.css", "/%00.html", "/index.html%2f..%2f..%2fx.css")) {
                Check.equal(404, raw("GET " + path, "127.0.0.1:" + p), "Pfad " + path);
            }
        } finally {
            stop();
        }
    }

    public void testResourcePath() {
        Check.equal("index.html", StickServer.resourcePath("/"), "Startseite");
        Check.equal("app.js", StickServer.resourcePath("/app.js"), "Skript");
        Check.equal("js/view.mjs", StickServer.resourcePath("/js/view.mjs"), "Unterordner");
        for (String bad : List.of("/../x.css", "/%2e%2e/x.css", "/a/../x.css", "/.x.css", "/x.class", "/x",
                "//x.css", "/x.css/", "/%zz.css", "x.css")) {
            Check.equal(null, StickServer.resourcePath(bad), "abgelehnt: " + bad);
        }
    }

    // ------------------------------------------------------ Bild und Analyse

    public void testImageAndAnalyze() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        start(o -> { });
        try {
            Map<String, Object> img = json(upload("/api/image", Files.readAllBytes(logo), "logo.png"));
            Check.equal(16, String.valueOf(img.get("imageId")).length(), "Bild-Kennung");
            Check.isTrue(((Number) img.get("widthPx")).intValue() > 0, "Breite");
            Check.isTrue(String.valueOf(img.get("thumb")).startsWith("data:image/png;base64,"), "Vorschaubild");
            Check.isTrue(img.get("hasAlpha") instanceof Boolean, "Transparenz");

            Check.equal(400, upload("/api/image", new byte[0], "leer.png").statusCode(), "leere Datei");
            HttpResponse<byte[]> junk = upload("/api/image", "kein Bild".getBytes(StandardCharsets.UTF_8), "x.png");
            Check.equal(400, junk.statusCode(), "kaputtes Bild");
            Check.isTrue(json(junk).get("error") instanceof String, "Fehlermeldung");
            // Das kaputte Bild ersetzt das gute nicht.
            json(upload("/api/image", Files.readAllBytes(logo), "logo.png"));

            Map<String, Object> settings = Map.of("widthMm", 80);
            long t0 = System.nanoTime();
            HttpResponse<byte[]> first = post("/api/analyze", Map.of("settings", settings));
            long firstMs = (System.nanoTime() - t0) / 1_000_000;
            Check.equal(200, first.statusCode(), "Analyse");
            Map<String, Object> a = json(first);
            Check.near(80, ((Number) ((Map<?, ?>) a.get("canvas")).get("widthMm")).doubleValue(), 0.01, "Breite mm");
            List<?> layers = (List<?>) a.get("layers");
            Check.isTrue(layers.size() >= 2, "Farbebenen: " + layers.size());
            for (Object l : layers) {
                String fill = String.valueOf(((Map<?, ?>) l).get("suggestedFill"));
                Check.isTrue(FillType.fromKey(fill) != FillType.AUTO, "Vorschlag konkret: " + fill);
            }
            Check.isTrue(String.valueOf(a.get("labelsPng")).startsWith("data:image/png;base64,"), "Farbflächen-PNG");
            Check.isTrue(String.valueOf(a.get("workingPng")).startsWith("data:image/png;base64,"), "Arbeitsbild-PNG");
            Check.equal(false, ((Map<?, ?>) a.get("timings")).get("cachedAnalysis"), "erste Analyse gerechnet");

            t0 = System.nanoTime();
            Map<String, Object> again = json(post("/api/analyze", Map.of("settings", settings, "images", false)));
            long againMs = (System.nanoTime() - t0) / 1_000_000;
            Check.equal(true, ((Map<?, ?>) again.get("timings")).get("cachedAnalysis"), "zweite aus dem Speicher");
            Check.isFalse(again.containsKey("labelsPng"), "ohne Bilder auf Wunsch");
            System.out.printf("       logo.png 80 mm: Analyse %d ms (Antwort %d kB), aus Speicher %d ms, Ebenen %s%n",
                    firstMs, first.body().length / 1024, againMs, layers);

            Map<String, Object> state = json(get("/api/state"));
            Check.equal("logo.png", state.get("imageName"), "Bildname in der Sitzung");
            Check.equal(img.get("imageId"), ((Map<?, ?>) state.get("image")).get("imageId"), "Bild in der Sitzung");
        } finally {
            stop();
        }
    }

    /** Solange der Planer fehlt: 503; sobald es ihn gibt: ein gültiger Plan. */
    public void testPlanWithRealPlanner() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        start(o -> { });
        try {
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            HttpResponse<byte[]> r = post("/api/plan", Map.of("settings", Map.of("widthMm", 60)));
            Map<String, Object> m = json(r);
            if (r.statusCode() == 503) {
                Check.equal("Planer noch nicht verfügbar", m.get("error"), "503-Meldung");
                System.out.println("       Planer noch nicht verfügbar → 503 wie vorgesehen");
                return;
            }
            Check.equal(200, r.statusCode(), "Plan: " + m.get("error"));
            int n = ((Number) ((Map<?, ?>) m.get("stitches")).get("n")).intValue();
            Check.isTrue(n > 0, "Stiche");
            Check.isTrue(m.get("stats") instanceof Map, "Kennzahlen");
            System.out.printf("       echter Planer: %d Einträge, Zeiten %s%n", n, m.get("timings"));
        } finally {
            stop();
        }
    }

    // --------------------------------------------------------------- Planung

    public void testPlanCancellation() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        AtomicBoolean sawCancel = new AtomicBoolean();
        start(o -> o.planner = (a, s, c, p) -> {
            if (s.widthMm == 80) {
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < end) {
                    p.report(0.5, "Test läuft");
                    try {
                        c.check();
                    } catch (Cancel.CancelledException e) {
                        sawCancel.set(true);
                        throw e;
                    }
                    sleep(5);
                }
            }
            return TestPlans.squares(0);
        });
        try {
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            CompletableFuture<HttpResponse<byte[]>> slow = client.sendAsync(
                    request("POST", "/api/plan", jsonBytes(Map.of("settings", Map.of("widthMm", 80))), "X-Stick", "1"),
                    HttpResponse.BodyHandlers.ofByteArray());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            Map<String, Object> progress = Map.of();
            while (System.nanoTime() < deadline && !"Test läuft".equals(progress.get("message"))) {
                sleep(10);
                progress = json(get("/api/progress"));
            }
            Check.equal(true, progress.get("running"), "Fortschritt: läuft");
            Check.near(0.1 + 0.9 * 0.5, ((Number) progress.get("fraction")).doubleValue(), 1e-9, "Anteil");

            long t0 = System.nanoTime();
            HttpResponse<byte[]> fresh = post("/api/plan", Map.of("settings", Map.of("widthMm", 81)));
            HttpResponse<byte[]> old = slow.get(10, TimeUnit.SECONDS);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Check.equal(409, old.statusCode(), "alter Auftrag abgebrochen");
            Check.equal(true, json(old).get("cancelled"), "cancelled");
            Check.equal("cancelled", json(old).get("code"), "Kennung abgebrochen");
            Check.equal(200, fresh.statusCode(), "neuer Auftrag");
            Map<String, Object> m = json(fresh);
            checkStitches((Map<?, ?>) m.get("stitches"), TestPlans.squares(0).stitches);
            List<?> threads = (List<?>) m.get("threads");
            Check.equal(2, threads.size(), "zwei Garne");
            // Ein Planer ohne Kennzahlen bekommt sie von Stats — dieselben Schlüssel wie beim echten.
            Map<?, ?> stats = (Map<?, ?>) m.get("stats");
            int needles = TestPlans.squares(0).stitches.needleCount();
            Check.equal(needles, ((Number) stats.get("needles")).intValue(), "Kennzahlen ergänzt");
            Map<?, ?> con = (Map<?, ?>) stats.get("connectorMm");
            Check.isTrue(con.get("hidden") instanceof Number && con.get("bare") instanceof Number,
                    "Sichtbarkeit der Verbindungen: " + con);
            Check.isTrue(stats.get("coverage") instanceof List, "Abdeckung mit der Bildanalyse");
            int sum = 0;
            for (Object t : threads) {
                sum += ((Number) ((Map<?, ?>) t).get("needles")).intValue();
            }
            Check.equal(needles, sum, "Einstiche je Garn aus stats.needlesPerThread");
            Check.isTrue(sawCancel.get(), "der alte Planer hat den Abbruch bemerkt");
            Map<String, Object> after = json(get("/api/progress"));
            Check.equal(false, after.get("running"), "fertig");
            Check.equal("Fertig.", after.get("message"), "Meldung fertig");
            System.out.printf("       Abbruch + neuer Plan: %d ms%n", ms);
        } finally {
            stop();
        }
    }

    /**
     * Ein Fenster wechselt das Bild, während dessen Vorschau noch rechnet: Die neue Vorschau
     * desselben Fensters ({@code client}) verdrängt die alte, auch für ein anderes Bild — früher
     * rechnete der einzige Planungs-Thread das verlassene Bild zu Ende. Ein anderes Fenster
     * bleibt unberührt; ohne Kennung gilt weiter „gleiches Bild“.
     */
    public void testPreviewOfSameWindowSupersedesAcrossImages() throws Exception {
        Path logo = sample("logo.png");
        Path drache = sample("drache.png");
        if (logo == null || drache == null) {
            return;
        }
        Set<Integer> cancelled = ConcurrentHashMap.newKeySet();
        start(o -> o.planner = (a, s, c, p) -> {
            int w = (int) s.widthMm;
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(w >= 90 ? 10_000 : 50);
            while (System.nanoTime() < end) {
                p.report(0.5, "Test " + w);
                try {
                    c.check();
                } catch (Cancel.CancelledException e) {
                    cancelled.add(w);
                    throw e;
                }
                sleep(5);
            }
            return TestPlans.squares(0);
        });
        try {
            String a = String.valueOf(json(upload("/api/image", Files.readAllBytes(logo), "logo.png")).get("imageId"));
            String b = String.valueOf(json(upload("/api/image", Files.readAllBytes(drache), "drache.png")).get("imageId"));

            CompletableFuture<HttpResponse<byte[]>> old = postAsync("/api/plan",
                    Map.of("imageId", a, "client", "fenster-1", "settings", Map.of("widthMm", 90)));
            awaitProgress("Test 90");
            long t0 = System.nanoTime();
            HttpResponse<byte[]> fresh = post("/api/plan",
                    Map.of("imageId", b, "client", "fenster-1", "settings", Map.of("widthMm", 60)));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Check.equal(200, fresh.statusCode(), "neues Bild geplant");
            Check.isTrue(ms < 5000, "wartet nicht auf das verlassene Bild: " + ms + " ms");
            HttpResponse<byte[]> o = old.get(10, TimeUnit.SECONDS);
            Check.equal(409, o.statusCode(), "alte Vorschau desselben Fensters verdrängt");
            Check.equal("cancelled", json(o).get("code"), "Kennung");
            Check.isTrue(cancelled.contains(90), "der verlassene Auftrag hat abgebrochen");

            // Anderes Fenster, anderes Bild: nichts wird verdrängt.
            CompletableFuture<HttpResponse<byte[]>> other = postAsync("/api/plan",
                    Map.of("imageId", a, "client", "fenster-2", "settings", Map.of("widthMm", 91)));
            awaitProgress("Test 91");
            CompletableFuture<HttpResponse<byte[]>> mine = postAsync("/api/plan",
                    Map.of("imageId", b, "client", "fenster-1", "settings", Map.of("widthMm", 61)));
            sleep(200);
            Check.isFalse(other.isDone(), "Vorschau des anderen Fensters läuft weiter");
            Check.isFalse(cancelled.contains(91), "nicht abgebrochen");
            // Dasselbe Bild aus einem dritten Fenster: auch das verdrängt nicht mehr.
            CompletableFuture<HttpResponse<byte[]>> third = postAsync("/api/plan",
                    Map.of("imageId", a, "client", "fenster-3", "settings", Map.of("widthMm", 62)));
            sleep(200);
            Check.isFalse(other.isDone() || cancelled.contains(91), "gleiches Bild, anderes Fenster");
            // Ohne Kennung (Skript) wie bisher: gleiches Bild verdrängt.
            HttpResponse<byte[]> script = post("/api/plan", Map.of("imageId", a, "settings", Map.of("widthMm", 63)));
            Check.equal(200, script.statusCode(), "Skript-Vorschau");
            Check.equal(409, other.get(10, TimeUnit.SECONDS).statusCode(), "ohne Kennung: gleiches Bild verdrängt");
            Check.equal(200, mine.get(10, TimeUnit.SECONDS).statusCode(), "Vorschau Fenster 1");
            Check.equal(409, third.get(10, TimeUnit.SECONDS).statusCode(), "ohne Kennung: auch Fenster 3 verdrängt");
        } finally {
            stop();
        }
    }

    /**
     * Ohne bestätigtes Überschreiben ersetzt ein Export keine Datei, die während seiner Planung
     * entstanden ist (etwa durch einen zweiten Export) — früher lag die Prüfung nur vor der Planung.
     */
    public void testExportRechecksExistingFileBeforeWriting() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        CountDownLatch release = new CountDownLatch(1);
        start(o -> o.planner = (a, s, c, p) -> {
            if (s.widthMm == 77) {
                p.report(0.5, "Test 77");
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return TestPlans.squares(0);
        });
        try {
            String id = String.valueOf(json(upload("/api/image", Files.readAllBytes(logo), "logo.png")).get("imageId"));
            Path folder = dir.resolve("export");
            Map<String, Object> req = Map.of("imageId", id, "settings", Map.of("widthMm", 77), "format", "dst",
                    "mode", "save", "folder", folder.toString(), "fileName", "rennen", "overwrite", false);
            CompletableFuture<HttpResponse<byte[]>> slow = postAsync("/api/export", req);
            awaitProgress("Test 77");
            Files.createDirectories(folder);
            Path target = folder.resolve("rennen.dst");
            Files.writeString(target, "neuer");
            release.countDown();
            HttpResponse<byte[]> r = slow.get(10, TimeUnit.SECONDS);
            Check.equal(409, r.statusCode(), "Datei inzwischen da: Rückfrage statt Ersetzen");
            Check.equal("fileExists", json(r).get("code"), "Kennung");
            Check.equal("neuer", Files.readString(target), "die neuere Datei bleibt");
        } finally {
            release.countDown();
            stop();
        }
    }

    /**
     * Bilder nachladen ({@code /api/analyze} mit den Einstellungen der vorhandenen Analyse) setzt
     * die zuletzt gesendeten Einstellungen nicht zurück — früher kamen nach dem Neuladen etwa ein
     * altes Tempo zurück, und die Prüfung einer DST lief mit dem alten Tempo.
     */
    public void testAnalyzeKeepsLastSettings() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        start(o -> o.planner = (a, s, c, p) -> TestPlans.squares(0));
        try {
            String id = String.valueOf(json(upload("/api/image", Files.readAllBytes(logo), "logo.png")).get("imageId"));
            Map<String, Object> fast = Map.of("widthMm", 60, "machine", Map.of("spm", 1000));
            Check.equal(200, post("/api/plan", Map.of("imageId", id, "settings", fast)).statusCode(), "Plan mit 1000");
            Check.equal(200, post("/api/analyze", Map.of("imageId", id, "settings", Map.of("widthMm", 60),
                    "images", true)).statusCode(), "Bilder nachladen mit älterem Stand");
            Map<?, ?> machine = (Map<?, ?>) ((Map<?, ?>) json(get("/api/state")).get("settings")).get("machine");
            Check.equal(1000, ((Number) machine.get("spm")).intValue(), "Stand behält das Tempo");
        } finally {
            stop();
        }
    }

    /** Ein Programmteil im Aufbau: 503 mit Kennung, das Bild bleibt nutzbar. */
    public void testPlannerMissing() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        start(o -> o.planner = (a, s, c, p) -> {
            throw new UnsupportedOperationException("B9: Testplaner");
        });
        try {
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            HttpResponse<byte[]> r = post("/api/plan", Map.of("settings", Map.of("widthMm", 40)));
            Check.equal(503, r.statusCode(), "503");
            Map<String, Object> m = json(r);
            Check.equal("plannerMissing", m.get("code"), "Kennung");
            Check.equal("B9: Testplaner", m.get("detail"), "was fehlt");
            Check.equal(200, post("/api/analyze", Map.of("settings", Map.of("widthMm", 40))).statusCode(),
                    "Analyse geht weiter");
        } finally {
            stop();
        }
    }

    /**
     * Vorschau und Export mit denselben Einstellungen rechnen einmal, egal wer zuerst kam; eine
     * Vorschau bricht nie einen Export ab, eine neuere Vorschau nur die ältere Vorschau-Anfrage.
     */
    public void testExportAndPreviewShareJobs() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        Map<Integer, AtomicInteger> calls = new ConcurrentHashMap<>();
        Set<Integer> cancelled = ConcurrentHashMap.newKeySet();
        CountDownLatch release = new CountDownLatch(1);
        start(o -> o.planner = (a, s, c, p) -> {
            int w = (int) s.widthMm;
            calls.computeIfAbsent(w, k -> new AtomicInteger()).incrementAndGet();
            // 65 läuft, bis der Test ihn freigibt; die übrigen 400 ms.
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(w == 65 ? 10_000 : 400);
            while (System.nanoTime() < end && !(w == 65 && release.getCount() == 0)) {
                p.report(0.5, "Test " + w);
                try {
                    c.check();
                } catch (Cancel.CancelledException e) {
                    cancelled.add(w);
                    throw e;
                }
                sleep(5);
            }
            return TestPlans.squares(0);
        });
        try {
            String id = String.valueOf(json(upload("/api/image", Files.readAllBytes(logo), "logo.png")).get("imageId"));

            // Vorschau läuft, der Export mit denselben Einstellungen wartet mit.
            CompletableFuture<HttpResponse<byte[]>> preview = postAsync("/api/plan", planBody(id, 61));
            awaitProgress("Test 61");
            HttpResponse<byte[]> export = post("/api/export", exportBody(id, 61));
            Check.equal(200, export.statusCode(), "Export während der Vorschau");
            HttpResponse<byte[]> pv = preview.get(10, TimeUnit.SECONDS);
            Check.equal(200, pv.statusCode(), "Vorschau nicht abgebrochen: " + new String(pv.body(), StandardCharsets.UTF_8));
            Check.equal(id, json(pv).get("imageId"), "Plan nennt sein Bild");
            Check.equal(1, calls.get(61).get(), "einmal gerechnet (Vorschau zuerst)");

            // Export läuft, die Vorschau mit denselben Einstellungen wartet mit.
            CompletableFuture<HttpResponse<byte[]>> exp = postAsync("/api/export", exportBody(id, 62));
            awaitProgress("Test 62");
            Check.equal(200, post("/api/plan", planBody(id, 62)).statusCode(), "Vorschau während des Exports");
            Check.equal(200, exp.get(10, TimeUnit.SECONDS).statusCode(), "Export nicht abgebrochen");
            Check.equal(1, calls.get(62).get(), "einmal gerechnet (Export zuerst)");

            // Export läuft, eine Vorschau mit anderen Einstellungen wartet in der Schlange.
            exp = postAsync("/api/export", exportBody(id, 63));
            awaitProgress("Test 63");
            Check.equal(200, post("/api/plan", planBody(id, 64)).statusCode(), "andere Vorschau");
            Check.equal(200, exp.get(10, TimeUnit.SECONDS).statusCode(), "Export läuft zu Ende");
            Check.isFalse(cancelled.contains(63), "Export nie abgebrochen");

            // Vorschau, Export wartet mit; eine neuere Vorschau verdrängt nur die alte Anfrage.
            preview = postAsync("/api/plan", planBody(id, 65));
            awaitProgress("Test 65");
            exp = postAsync("/api/export", exportBody(id, 65));
            sleep(300);
            CompletableFuture<HttpResponse<byte[]>> newer = postAsync("/api/plan", planBody(id, 66));
            HttpResponse<byte[]> old = preview.get(5, TimeUnit.SECONDS);
            Check.equal(409, old.statusCode(), "ältere Vorschau verdrängt");
            Check.equal("cancelled", json(old).get("code"), "Kennung verdrängt");
            Check.isFalse(exp.isDone(), "Export wartet weiter");
            release.countDown();
            Check.equal(200, exp.get(10, TimeUnit.SECONDS).statusCode(), "Export bekommt den Plan");
            Check.equal(200, newer.get(10, TimeUnit.SECONDS).statusCode(), "neuere Vorschau");
            Check.isFalse(cancelled.contains(65), "Auftrag mit Export nicht abgebrochen");
            Check.equal(1, calls.get(65).get(), "einmal gerechnet");

            // Export nach fertiger Vorschau: deren Plan, kein neuer Lauf.
            Check.equal(200, post("/api/export", exportBody(id, 66)).statusCode(), "Export nach der Vorschau");
            Check.equal(1, calls.get(66).get(), "letzter Plan wiederverwendet");
            Map<String, Object> after = json(get("/api/progress"));
            Check.equal(false, after.get("running"), "nichts läuft mehr");
        } finally {
            release.countDown();
            stop();
        }
    }

    /** Planer oder Analyse ohne Speicher: die eigene Meldung mit Kennung, und der Server rechnet weiter. */
    public void testOutOfMemoryMessage() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        start(o -> {
            o.planner = (a, s, c, p) -> {
                throw new OutOfMemoryError("Java heap space");
            };
            o.analyzer = (img, s, c, p) -> {
                if (s.widthMm == 90) {
                    throw new OutOfMemoryError("Java heap space");
                }
                return Analyzer.analyze(img, s, c, p);
            };
        });
        try {
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            for (Object[] req : List.of(
                    new Object[]{"/api/plan", Map.of("settings", Map.of("widthMm", 60))},
                    new Object[]{"/api/export", Map.of("settings", Map.of("widthMm", 61), "mode", "download")},
                    new Object[]{"/api/analyze", Map.of("settings", Map.of("widthMm", 90))},
                    new Object[]{"/api/plan", Map.of("settings", Map.of("widthMm", 90))})) {
                HttpResponse<byte[]> r = post((String) req[0], req[1]);
                Check.equal(500, r.statusCode(), "Status " + req[0]);
                Map<String, Object> m = json(r);
                Check.equal("outOfMemory", m.get("code"), "Kennung " + req[0] + ": " + m);
                Check.isTrue(String.valueOf(m.get("error")).startsWith("Zu wenig Arbeitsspeicher"), "Meldung " + m);
            }
            Check.equal(200, post("/api/analyze", Map.of("settings", Map.of("widthMm", 91))).statusCode(),
                    "Analyse danach wieder möglich");
        } finally {
            stop();
        }
    }

    // --------------------------------------------------------- Mehrere Fenster

    /**
     * Zwei Fenster mit zwei Bildern: jedes plant und exportiert sein eigenes, auch wenn das andere
     * zuletzt geladen wurde; ohne Kennung gilt das zuletzt geladene, eine unbekannte meldet imageGone.
     */
    public void testTwoWindowsTwoImages() throws Exception {
        Path logo = sample("logo.png");
        Path sil = sample("silhouette.png");
        if (logo == null || sil == null) {
            return;
        }
        start(o -> { });
        try {
            String a = String.valueOf(json(upload("/api/image", Files.readAllBytes(logo), "logo.png")).get("imageId"));
            String b = String.valueOf(json(upload("/api/image", Files.readAllBytes(sil), "silhouette.png"))
                    .get("imageId"));
            Map<String, Object> planA = json(post("/api/plan", Map.of("imageId", a, "settings", Map.of("widthMm", 40))));
            Map<String, Object> planB = json(post("/api/plan", Map.of("imageId", b, "settings", Map.of("widthMm", 40))));
            Check.equal(a, planA.get("imageId"), "Plan von Fenster 1");
            Check.equal(b, planB.get("imageId"), "Plan von Fenster 2");
            double hA = ((Number) ((Map<?, ?>) planA.get("canvas")).get("heightMm")).doubleValue();
            double hB = ((Number) ((Map<?, ?>) planB.get("canvas")).get("heightMm")).doubleValue();
            Check.isTrue(hB > 2 * hA, "verschiedene Motive: " + hA + " / " + hB);
            Map<String, Object> an = json(post("/api/analyze", Map.of("imageId", a, "settings", Map.of("widthMm", 40),
                    "images", false)));
            Check.equal(a, an.get("imageId"), "Analyse von Fenster 1");
            Check.near(hA, ((Number) ((Map<?, ?>) an.get("canvas")).get("heightMm")).doubleValue(), 1e-9,
                    "Analyse des Logos");

            HttpResponse<byte[]> saved = post("/api/export", Map.of("imageId", a, "settings", Map.of("widthMm", 40),
                    "fileName", "logo.dst", "format", "dst", "mode", "save", "folder", dir.resolve("export").toString()));
            Check.equal(200, saved.statusCode(), "Export: " + new String(saved.body(), StandardCharsets.UTF_8));
            Map<?, ?> check = (Map<?, ?>) json(saved).get("check");
            Check.near(hA, ((Number) check.get("heightMm")).doubleValue(), 1.0, "logo.dst enthält das Logo: " + check);

            // Ohne Kennung: das zuletzt geladene Bild (ältere Seiten, Skripte).
            Check.equal(b, json(post("/api/plan", Map.of("settings", Map.of("widthMm", 40)))).get("imageId"),
                    "ohne Kennung");
            Check.equal(b, ((Map<?, ?>) json(get("/api/state")).get("image")).get("imageId"), "Stand: jüngstes Bild");

            for (String path : List.of("/api/analyze", "/api/plan", "/api/export")) {
                HttpResponse<byte[]> gone = post(path, Map.of("imageId", "0123456789abcdef",
                        "settings", Map.of("widthMm", 40), "mode", "download"));
                Check.equal(409, gone.statusCode(), "unbekanntes Bild " + path);
                Check.equal("imageGone", json(gone).get("code"), "Kennung " + path);
            }
            Check.equal("badRequest", json(post("/api/plan", Map.of("imageId", 42))).get("code"), "Kennung keine Zahl");

            // Profile wirken auf den Stand des eigenen Fensters (den die Vorschau festhält; eine
            // Analyse allein nicht — die Seite lädt damit auch Bilder mit älterem Stand nach).
            post("/api/plan", Map.of("imageId", b, "settings", Map.of("widthMm", 70)));
            Check.near(40, ((Number) json(get("/api/profiles/Strichzeichnung?imageId=" + a)).get("widthMm"))
                    .doubleValue(), 1e-9, "Profil in Fenster 1");
            Check.near(70, ((Number) json(get("/api/profiles/Strichzeichnung?imageId=" + b)).get("widthMm"))
                    .doubleValue(), 1e-9, "Profil in Fenster 2");
        } finally {
            stop();
        }
    }

    /** Die letzten vier Bilder bleiben; benutzte zuletzt verdrängt, ein neu geladenes ist wieder da. */
    public void testImageCacheKeepsRecentImages() throws Exception {
        List<Path> files = new ArrayList<>();
        for (String n : List.of("logo.png", "silhouette.png", "strichzeichnung.png", "transparenz.png", "verlauf.png")) {
            Path p = sample(n);
            if (p == null) {
                return;
            }
            files.add(p);
        }
        start(o -> { });
        try {
            List<String> ids = new ArrayList<>();
            for (Path p : files.subList(0, 4)) {
                ids.add(String.valueOf(json(upload("/api/image", Files.readAllBytes(p), p.getFileName().toString()))
                        .get("imageId")));
            }
            Map<String, Object> s = Map.of("widthMm", 30);
            Check.equal(200, post("/api/analyze", Map.of("imageId", ids.get(0), "settings", s, "images", false))
                    .statusCode(), "erstes Bild benutzt");
            ids.add(String.valueOf(json(upload("/api/image", Files.readAllBytes(files.get(4)), "verlauf.png"))
                    .get("imageId")));
            HttpResponse<byte[]> gone = post("/api/analyze", Map.of("imageId", ids.get(1), "settings", s));
            Check.equal("imageGone", json(gone).get("code"), "das am längsten unbenutzte fällt heraus");
            for (int i : new int[]{0, 2, 3, 4}) {
                Check.equal(200, post("/api/analyze", Map.of("imageId", ids.get(i), "settings", s, "images", false))
                        .statusCode(), "Bild " + i + " noch da");
            }
            Check.equal(ids.get(1), json(upload("/api/image", Files.readAllBytes(files.get(1)), "silhouette.png"))
                    .get("imageId"), "neu geladen: dieselbe Kennung");
            Check.equal(200, post("/api/analyze", Map.of("imageId", ids.get(1), "settings", s, "images", false))
                    .statusCode(), "wieder da");
        } finally {
            stop();
        }
    }

    /** Zusammen höchstens {@link Session#MAX_IMAGE_PIXELS}; das jüngste Bild bleibt immer. */
    public void testImagePixelBudget() throws Exception {
        Path d = Files.createTempDirectory("stick-sitzung-");
        Session session = new Session(d, Analyzer::analyze);
        try {
            // 1 Bit je Pixel: 63 Megapixel in 8 MB.
            BufferedImage big = new BufferedImage(7000, 9000, BufferedImage.TYPE_BYTE_BINARY);
            BufferedImage small = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB);
            session.addImage(new Session.Image("a", "a.png", big, false, ""));
            Check.isTrue(session.find("a") != null, "ein Riesenbild allein bleibt");
            session.addImage(new Session.Image("b", "b.png", big, false, ""));
            Check.equal(null, session.find("a"), "zwei Riesenbilder: das ältere fällt heraus");
            for (String id : List.of("c", "d", "e")) {
                session.addImage(new Session.Image(id, id + ".png", small, false, ""));
            }
            Check.isTrue(session.find("b") != null, "vier Bilder passen");
            session.addImage(new Session.Image("f", "f.png", small, false, ""));
            Check.equal(null, session.find("b"), "das fünfte verdrängt das älteste");
            Check.equal("f", session.image().id(), "jüngstes Bild");
            Check.equal("imageGone", Check.throwsAny(Http.Failure.class, () -> session.image("b"), "verdrängt").code,
                    "Kennung verdrängt");
        } finally {
            session.close();
            try (Stream<Path> files = Files.walk(d)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // --------------------------------------------------------------- Analyse

    /**
     * Eine neuere Analyse desselben Bilds bricht die ältere ab (sie gibt ihren Thread sofort frei),
     * gleiche Anfragen und die Planung teilen sich eine Rechnung, und eine laufende Analyse
     * blockiert weder Herzschlag noch Upload noch das Bild eines anderen Fensters.
     */
    public void testAnalyzeSupersededAndShared() throws Exception {
        Path logo = sample("logo.png");
        Path sil = sample("silhouette.png");
        if (logo == null || sil == null) {
            return;
        }
        Map<Integer, AtomicInteger> calls = new ConcurrentHashMap<>();
        Set<Integer> running = ConcurrentHashMap.newKeySet();
        Set<Integer> cancelled = ConcurrentHashMap.newKeySet();
        start(o -> {
            o.planner = (a, s, c, p) -> TestPlans.squares(0);
            o.analyzer = (img, s, c, p) -> {
                int w = (int) s.widthMm;
                calls.computeIfAbsent(w, k -> new AtomicInteger()).incrementAndGet();
                running.add(w);
                // Ab 100 mm läuft die Analyse bis zum Abbruch (höchstens 10 s), 85/86 eine halbe Sekunde.
                long ms = w >= 100 ? 10_000 : w == 85 || w == 86 ? 500 : 0;
                long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms);
                while (System.nanoTime() < end) {
                    p.report(0.5, "Analyse " + w);
                    try {
                        c.check();
                    } catch (Cancel.CancelledException e) {
                        cancelled.add(w);
                        throw e;
                    }
                    sleep(5);
                }
                return Analyzer.analyze(img, s, c, p);
            };
        });
        try {
            String a = String.valueOf(json(upload("/api/image", Files.readAllBytes(logo), "logo.png")).get("imageId"));

            // Eine Salve überholter Anfragen (die Seite ändert die Breite): jede bricht die vorige ab.
            List<CompletableFuture<HttpResponse<byte[]>>> stale = new ArrayList<>();
            for (int w = 101; w <= 110; w++) {
                stale.add(postAsync("/api/analyze", analyzeBody(a, w)));
                int ww = w;
                await(() -> running.contains(ww), "Analyse " + w + " läuft");
            }
            long t0 = System.nanoTime();
            Check.equal(200, post("/api/heartbeat", Map.of()).statusCode(), "Herzschlag");
            String b = String.valueOf(json(upload("/api/image", Files.readAllBytes(sil), "silhouette.png"))
                    .get("imageId"));
            Check.equal(200, post("/api/analyze", analyzeBody(b, 80)).statusCode(), "Analyse im zweiten Fenster");
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Check.atMost(3000, ms, "Herzschlag, Upload und fremdes Bild warten nicht auf die Analyse");
            Check.isFalse(cancelled.contains(110), "das andere Fenster bricht die Analyse nicht ab");
            Check.equal(200, post("/api/analyze", analyzeBody(a, 80)).statusCode(), "aktuelle Analyse");
            for (int i = 0; i < stale.size(); i++) {
                HttpResponse<byte[]> r = stale.get(i).get(5, TimeUnit.SECONDS);
                Check.equal(409, r.statusCode(), "überholt: " + (101 + i));
                Check.equal("cancelled", json(r).get("code"), "Kennung überholt");
                Check.isTrue(cancelled.contains(101 + i), "Rechnung " + (101 + i) + " abgebrochen");
                Check.equal(1, calls.get(101 + i).get(), "einmal gestartet");
            }
            System.out.printf("       10 überholte Analysen, Herzschlag + Upload + zweites Fenster: %d ms%n", ms);

            // Gleiche Anfragen teilen sich eine Rechnung, auch mit der Planung.
            List<CompletableFuture<HttpResponse<byte[]>>> same = List.of(postAsync("/api/analyze", analyzeBody(a, 85)),
                    postAsync("/api/analyze", analyzeBody(a, 85)), postAsync("/api/plan", planBody(a, 85)));
            for (CompletableFuture<HttpResponse<byte[]>> f : same) {
                Check.equal(200, f.get(10, TimeUnit.SECONDS).statusCode(), "gemeinsame Rechnung");
            }
            Check.equal(1, calls.get(85).get(), "einmal gerechnet");

            // Eine Analyse, auf die auch die Planung wartet, läuft weiter, wenn die Seite sie verwirft.
            CompletableFuture<HttpResponse<byte[]>> an = postAsync("/api/analyze", analyzeBody(a, 86));
            await(() -> running.contains(86), "Analyse 86 läuft");
            CompletableFuture<HttpResponse<byte[]>> plan = postAsync("/api/plan", planBody(a, 86));
            awaitProgress("Analyse 86");
            Check.equal(200, post("/api/analyze", analyzeBody(a, 87)).statusCode(), "neuere Analyse");
            Check.equal(409, an.get(5, TimeUnit.SECONDS).statusCode(), "Anfrage der Seite verworfen");
            Check.equal(200, plan.get(10, TimeUnit.SECONDS).statusCode(), "Planung bekommt die Analyse");
            Check.isFalse(cancelled.contains(86), "Rechnung nicht abgebrochen");
            Check.equal(1, calls.get(86).get(), "einmal gerechnet");
        } finally {
            stop();
        }
    }

    // ---------------------------------------------------------------- Export

    public void testExportAndReveal() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        AtomicInteger calls = new AtomicInteger();
        start(o -> o.planner = (a, s, c, p) -> {
            calls.incrementAndGet();
            return TestPlans.squares(0);
        });
        try {
            Check.equal(400, post("/api/export", Map.of()).statusCode(), "Export ohne Bild");
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            Map<String, Object> s = Map.of("widthMm", 60);
            Check.equal(200, post("/api/plan", Map.of("settings", s)).statusCode(), "Plan");
            Check.equal(1, calls.get(), "ein Planerlauf");

            Path folder = dir.resolve("export").resolve("unter ordner");
            Map<String, Object> req = Map.of("settings", s, "format", "dst", "mode", "save",
                    "folder", folder.toString(), "fileName", "");
            HttpResponse<byte[]> saved = post("/api/export", req);
            Check.equal(200, saved.statusCode(), "gespeichert: " + new String(saved.body(), StandardCharsets.UTF_8));
            Map<String, Object> m = json(saved);
            Path file = folder.resolve("logo.dst");
            Check.equal(file.toString(), m.get("path"), "Pfad");
            Check.isTrue(Files.size(file) > 512, "Datei geschrieben");
            Check.equal(Files.size(file), ((Number) m.get("bytes")).longValue(), "Bytes");
            Check.equal(List.of(), m.get("problems"), "DstCheck ohne Probleme");
            Check.equal(1, calls.get(), "letzter Plan wiederverwendet");

            HttpResponse<byte[]> exists = post("/api/export", req);
            Check.equal(409, exists.statusCode(), "nicht überschreiben");
            Check.equal(true, json(exists).get("exists"), "exists");
            Check.equal("fileExists", json(exists).get("code"), "Kennung vorhanden");
            Map<String, Object> over = new HashMap<>(req);
            over.put("overwrite", true);
            Check.equal(200, post("/api/export", over).statusCode(), "überschreiben erlaubt");

            Map<String, Object> other = new HashMap<>(req);
            other.put("settings", Map.of("widthMm", 60, "style", Map.of("angleDeg", 10)));
            other.put("fileName", "anders");
            other.put("format", "png");
            Check.equal(200, post("/api/export", other).statusCode(), "PNG mit anderen Einstellungen");
            Check.isTrue(Files.isRegularFile(folder.resolve("anders.png")), "PNG geschrieben");
            Check.equal(2, calls.get(), "neu geplant, weil die Einstellungen anders sind");

            HttpResponse<byte[]> dl = post("/api/export", Map.of("settings", s, "format", "svg", "mode", "download",
                    "fileName", "Müster.dst"));
            Check.equal(200, dl.statusCode(), "Download");
            String cd = dl.headers().firstValue("Content-Disposition").orElse("");
            Check.isTrue(cd.startsWith("attachment;") && cd.contains("filename*=UTF-8''M%C3%BCster.svg"),
                    "Dateiname im Download: " + cd);
            Check.isTrue(new String(dl.body(), StandardCharsets.UTF_8).contains("<svg"), "SVG-Inhalt");

            Check.equal(200, post("/api/reveal", Map.of("path", file.toString())).statusCode(), "zeigen");
            Check.equal(List.of(file), revealed, "Dateimanager aufgerufen");
            Files.writeString(dir.resolve("fremd.dst"), "x");
            HttpResponse<byte[]> foreign = post("/api/reveal", Map.of("path", dir.resolve("fremd.dst").toString()));
            Check.equal(403, foreign.statusCode(), "fremde Datei nicht zeigen");
            Check.equal("notWritten", json(foreign).get("code"), "Kennung fremd");
            Check.equal(403, post("/api/reveal", Map.of("path", "export/unter ordner/logo.dst")).statusCode(),
                    "relativer Pfad");
            Check.equal(List.of(file), revealed, "nichts Fremdes gezeigt");

            Path home = Paths.get(System.getProperty("user.home"));
            for (Object[] bad : List.of(
                    new Object[]{Map.<String, Object>of("settings", s, "fileName", "../böse"), "badFileName"},
                    new Object[]{Map.<String, Object>of("settings", s, "fileName", "con"), "badFileName"},
                    new Object[]{Map.<String, Object>of("settings", s, "fileName", "LPT1.muster"), "badFileName"},
                    new Object[]{Map.<String, Object>of("settings", s, "folder", "relativ/ordner"), "badFolder"},
                    new Object[]{Map.<String, Object>of("settings", s, "folder", folder + "/../../etc"), "badFolder"},
                    new Object[]{Map.<String, Object>of("settings", s, "folder", file.toString()), "badFolder"},
                    new Object[]{Map.<String, Object>of("settings", s, "format", "xyz"), "badFormat"},
                    new Object[]{Map.<String, Object>of("settings", s, "mode", "fax"), "badRequest"})) {
                HttpResponse<byte[]> r = post("/api/export", bad[0]);
                Check.equal(400, r.statusCode(), "abgelehnt: " + bad[0]);
                Check.equal(bad[1], json(r).get("code"), "Kennung: " + bad[0]);
            }

            // Ein vorhandener Ordner außerhalb des Exportordners ist erlaubt …
            Map<String, Object> outside = new HashMap<>(req);
            outside.put("folder", dir.toString());
            Check.equal(200, post("/api/export", outside).statusCode(), "vorhandener Ordner");
            Check.isTrue(Files.isRegularFile(dir.resolve("logo.dst")), "dort geschrieben");
            // … eine neue Ordnerkette dort nicht (außer im Benutzerordner).
            if (!Api.realPath(dir).startsWith(Api.realPath(home))) {
                Map<String, Object> chain = new HashMap<>(req);
                chain.put("folder", dir.resolve("neu").resolve("tief").toString());
                HttpResponse<byte[]> r = post("/api/export", chain);
                Check.equal(400, r.statusCode(), "neue Ordnerkette außerhalb");
                Check.equal("badFolder", json(r).get("code"), "Kennung Ordnerkette");
                Check.isFalse(Files.exists(dir.resolve("neu")), "nichts angelegt");
            }

            Files.delete(file);
            HttpResponse<byte[]> gone = post("/api/reveal", Map.of("path", file.toString()));
            Check.equal(404, gone.statusCode(), "gelöschte Datei");
            Check.equal("fileGone", json(gone).get("code"), "Kennung gelöscht");
        } finally {
            stop();
        }
    }

    public void testExportNames() {
        Exporter.Format dst = Exporter.FORMATS.get(0);
        Exporter.Format png = Exporter.formatFor(Paths.get("x.png"));
        Check.equal("logo.dst", Api.exportName("", "logo.png", dst), "aus dem Bildnamen");
        Check.equal("logo.dst", Api.exportName(" logo ", "x.png", dst), "Endung ergänzt");
        Check.equal("logo.dst", Api.exportName("logo.pes", "x.png", dst), "falsche Endung ersetzt");
        Check.equal("mein.muster.png", Api.exportName("mein.muster", "x.png", png), "Punkt im Namen");
        Check.equal("stickmuster.dst", Api.exportName("", ".png", dst), "leerer Bildname");
        for (String bad : List.of("a/b", "a\\b", "..", ".versteckt", "a:b", "a*b", "../x", "CON", "nul.dst", "com1",
                "Lpt9.txt")) {
            Check.throwsAny(Http.Failure.class, () -> Api.exportName(bad, "x.png", dst), "abgelehnt: " + bad);
        }
        Check.equal("console.dst", Api.exportName("console", "x.png", dst), "kein Gerätename");
        Check.equal("stickmuster.dst", Api.exportName("", "con.png", dst), "Gerätename als Bildname");
        Check.equal(Paths.get(System.getProperty("user.home"), "Stickdateien"), Api.folder("~/Stickdateien"), "~");
        Check.throwsAny(Http.Failure.class, () -> Api.folder("relativ"), "relativer Ordner");
        Check.throwsAny(Http.Failure.class, () -> Api.folder("  "), "leerer Ordner");
        Check.throwsAny(Http.Failure.class, () -> Api.folder("~/../fremd"), "„..“ im Ordner");
        Check.throwsAny(Http.Failure.class, () -> Api.folder("/tmp/a/../../etc"), "„..“ mitten im Ordner");
    }

    /** Neue Ordner nur im Benutzer- oder Exportordner; Verknüpfungen werden aufgelöst. */
    public void testFolderPolicy() throws Exception {
        Path tmp = Files.createTempDirectory("stick-ordner-");
        try {
            Path home = Paths.get(System.getProperty("user.home"));
            Path export = tmp.resolve("export");
            Api.checkFolder(tmp, export);
            Api.checkFolder(export.resolve("neu").resolve("tief"), export);
            Api.checkFolder(home.resolve("gibt-es-nicht-9f3a").resolve("unter"), export);
            Check.isFalse(Files.exists(home.resolve("gibt-es-nicht-9f3a")), "die Prüfung legt nichts an");
            if (!Api.realPath(tmp).startsWith(Api.realPath(home))) {
                Check.throwsAny(Http.Failure.class, () -> Api.checkFolder(tmp.resolve("x").resolve("y"), export),
                        "neue Kette außerhalb");
                Files.createDirectories(export);
                Path elsewhere = Files.createDirectories(tmp.resolve("woanders"));
                Path link = Files.createSymbolicLink(export.resolve("verknuepfung"), elsewhere);
                Api.checkFolder(link, export);
                Check.throwsAny(Http.Failure.class, () -> Api.checkFolder(link.resolve("neu"), export),
                        "über eine Verknüpfung hinaus");
            }
            Path file = Files.writeString(tmp.resolve("datei.txt"), "x");
            Check.throwsAny(Http.Failure.class, () -> Api.checkFolder(file, export), "Datei statt Ordner");
        } finally {
            try (Stream<Path> files = Files.walk(tmp)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // --------------------------------------------------- Profile und Sitzung

    public void testProfilesAndState() throws Exception {
        start(o -> { });
        try {
            List<?> list = jsonList(get("/api/profiles"));
            Check.equal(4, list.size(), "vier Vorlagen");
            for (Object o : list) {
                Check.equal(true, ((Map<?, ?>) o).get("builtin"), "Vorlage");
            }
            Map<String, Object> mine = Map.of("style", Map.of("fill", "cross", "angleDeg", 30));
            Check.equal(200, post("/api/profiles/Mein%20Profil", Map.of("settings", mine)).statusCode(), "speichern");
            Check.isTrue(jsonList(get("/api/profiles")).contains(Map.of("name", "Mein Profil", "builtin", false)),
                    "in der Liste");

            Check.equal(200, post("/api/state", Map.of("settings", Map.of("widthMm", 123))).statusCode(), "Sicherung");
            Check.isTrue(Files.isRegularFile(dir.resolve("daten").resolve("letzte-einstellungen.json")),
                    "Sicherungsdatei");
            Map<String, Object> loaded = json(get("/api/profiles/Mein%20Profil"));
            Map<?, ?> style = (Map<?, ?>) loaded.get("style");
            Check.equal("cross", style.get("fill"), "Stichart aus dem Profil");
            Check.near(30, ((Number) style.get("angleDeg")).doubleValue(), 1e-9, "Winkel aus dem Profil");
            Check.near(123, ((Number) loaded.get("widthMm")).doubleValue(), 1e-9, "Größe bleibt die aktuelle");
            Check.equal("centerline", ((Map<?, ?>) json(get("/api/profiles/Strichzeichnung")).get("style"))
                    .get("fill"), "Vorlage Strichzeichnung");

            Check.equal(404, get("/api/profiles/Gibtsnicht").statusCode(), "unbekanntes Profil");
            Check.equal(400, send("DELETE", "/api/profiles/Strichzeichnung", null, "X-Stick", "1").statusCode(),
                    "Vorlage nicht löschbar");
            Check.equal(200, send("DELETE", "/api/profiles/Mein%20Profil", null, "X-Stick", "1").statusCode(),
                    "löschen");
            Check.equal(404, send("DELETE", "/api/profiles/Mein%20Profil", null, "X-Stick", "1").statusCode(),
                    "schon gelöscht");
            Check.equal(200, post("/api/profiles/a%2Fb", Map.of("settings", mine)).statusCode(),
                    "Schrägstrich im Namen");

            byte[] legacy = "fuellung.muster=perlin\nfuellung.winkel=30\nwege.vorsortieren=true\n"
                    .getBytes(StandardCharsets.ISO_8859_1);
            Map<String, Object> imp = json(upload("/api/profile-import", legacy, "alt.stickprofil"));
            Check.equal("noise", ((Map<?, ?>) ((Map<?, ?>) imp.get("settings")).get("style")).get("fill"), "alt → neu");
            Check.isFalse(((List<?>) imp.get("warnings")).isEmpty(), "Hinweis auf verworfene Schlüssel");
            byte[] profileJson = Json.write(Map.of("formatVersion", 3, "name", "x",
                    "settings", Map.of("style", Map.of("spacingMm", 0.5))), false).getBytes(StandardCharsets.UTF_8);
            Map<String, Object> imp2 = json(upload("/api/profile-import", profileJson, "x.json"));
            Check.near(0.5, ((Number) ((Map<?, ?>) ((Map<?, ?>) imp2.get("settings")).get("style"))
                    .get("spacingMm")).doubleValue(), 1e-9, "JSON-Profil");
            HttpResponse<byte[]> brokenImport = upload("/api/profile-import", "{".getBytes(StandardCharsets.UTF_8),
                    "x.json");
            Check.equal(400, brokenImport.statusCode(), "kaputtes JSON");
            Check.equal("badProfile", json(brokenImport).get("code"), "Kennung kaputtes Profil");
            // Alte Adresse bleibt für Uploads (mit X-Filename) …
            Map<String, Object> alias = json(upload("/api/profiles/import", legacy, "alt.stickprofil"));
            Check.equal("noise", ((Map<?, ?>) ((Map<?, ?>) alias.get("settings")).get("style")).get("fill"),
                    "alte Import-Adresse");
            // … sonst ist „import“ ein gewöhnlicher Profilname.
            Check.equal(200, post("/api/profiles/import", Map.of("settings", mine)).statusCode(), "Profil „import“");
            Check.isTrue(jsonList(get("/api/profiles")).contains(Map.of("name", "import", "builtin", false)),
                    "„import“ in der Liste");
            Check.equal("cross", ((Map<?, ?>) json(get("/api/profiles/import")).get("style")).get("fill"),
                    "„import“ laden");
            Check.equal(200, send("DELETE", "/api/profiles/import", null, "X-Stick", "1").statusCode(),
                    "„import“ löschen");
            HttpResponse<byte[]> missing = get("/api/profiles/import");
            Check.equal(404, missing.statusCode(), "„import“ gelöscht");
            Check.equal("profileNotFound", json(missing).get("code"), "Kennung Profil fehlt");
            Check.equal("badProfile", json(send("DELETE", "/api/profiles/Strichzeichnung", null, "X-Stick", "1"))
                    .get("code"), "Kennung Vorlage");

            Map<String, Object> state = json(get("/api/state"));
            Check.near(123, ((Number) ((Map<?, ?>) state.get("settings")).get("widthMm")).doubleValue(), 1e-9,
                    "Stand");
            Check.equal(null, state.get("image"), "kein Bild");
        } finally {
            stopServer();
        }
        // Neustart mit demselben Datenordner: der gesicherte Stand kommt von der Platte.
        StickServer.Options o = options();
        server = StickServer.start(o);
        try {
            Map<String, Object> state = json(get("/api/state"));
            Check.near(123, ((Number) ((Map<?, ?>) state.get("settings")).get("widthMm")).doubleValue(), 1e-9,
                    "Stand nach Neustart");
        } finally {
            stop();
        }
    }

    /** Ein zu langer Dateiname beim Import alter Profile: 400 mit Kennung, kein Temp-Ordner bleibt. */
    public void testLegacyImportLongName() throws Exception {
        start(o -> { });
        try {
            Path tmp = Paths.get(System.getProperty("java.io.tmpdir"));
            Set<Path> before = profileTempDirs(tmp);
            byte[] legacy = "fuellung.muster=perlin\n".getBytes(StandardCharsets.ISO_8859_1);
            HttpResponse<byte[]> r = upload("/api/profile-import", legacy, "a".repeat(300) + ".stickprofil");
            Check.equal(400, r.statusCode(), "zu langer Name");
            Check.equal("badFileName", json(r).get("code"), "Kennung zu langer Name");
            // 150 Zeichen, aber 300 Byte: je nach Dateisystem angenommen oder 400 — nie 500.
            HttpResponse<byte[]> wide = upload("/api/profile-import", legacy, "ä".repeat(150) + ".stickprofil");
            Check.isTrue(wide.statusCode() == 200 || wide.statusCode() == 400
                    && "badFileName".equals(json(wide).get("code")), "breite Zeichen: " + wide.statusCode() + " "
                    + new String(wide.body(), StandardCharsets.UTF_8));
            // Fremde Läufe legen dort auch kurz Ordner an; übrig bleiben darf keiner.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            Set<Path> left = profileTempDirs(tmp);
            left.removeAll(before);
            while (!left.isEmpty() && System.nanoTime() < deadline) {
                sleep(50);
                left = profileTempDirs(tmp);
                left.removeAll(before);
            }
            Check.equal(Set.of(), left, "keine Temp-Ordner übrig");
        } finally {
            stop();
        }
    }

    private static Set<Path> profileTempDirs(Path tmp) throws IOException {
        try (Stream<Path> s = Files.list(tmp)) {
            return new HashSet<>(s.filter(p -> p.getFileName().toString().startsWith("stick-profil-")).toList());
        }
    }

    public void testAnalysisKey() {
        Settings a = new Settings();
        Settings b = a.copy();
        b.heightMm = 33;
        b.style.angleDeg = 10;
        b.machine.spm = 500;
        Check.equal(Session.analysisKey(a), Session.analysisKey(b), "Höhe mit festem Seitenverhältnis und Stil egal");
        b.keepAspect = false;
        Check.isFalse(Session.analysisKey(a).equals(Session.analysisKey(b)), "Höhe ohne festes Seitenverhältnis");
        b = a.copy();
        b.colorCount = 5;
        Check.isFalse(Session.analysisKey(a).equals(Session.analysisKey(b)), "Farbanzahl");
        b = a.copy();
        b.style.angleDeg = 10;
        Check.isFalse(Session.settingsKey(a).equals(Session.settingsKey(b)), "Stil im Planschlüssel");
    }

    // -------------------------------------------------------- Stickdatei

    public void testStitchFile() throws Exception {
        Path dst = muster("bullit.dst");
        if (dst == null) {
            return;
        }
        start(o -> { });
        try {
            long t0 = System.nanoTime();
            HttpResponse<byte[]> r = upload("/api/stitchfile", Files.readAllBytes(dst), "bullit.dst");
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Check.equal(200, r.statusCode(), "Stickdatei");
            Map<String, Object> m = json(r);
            Check.equal("file", m.get("source"), "Quelle");
            Map<?, ?> st = (Map<?, ?>) m.get("stitches");
            int n = ((Number) st.get("n")).intValue();
            int[] x = ints(String.valueOf(st.get("x")));
            int[] y = ints(String.valueOf(st.get("y")));
            Check.equal(n, x.length, "x-Länge");
            Check.equal(n, Base64.getDecoder().decode(String.valueOf(st.get("cmd"))).length, "cmd-Länge");
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                minX = Math.min(minX, x[i]);
                minY = Math.min(minY, y[i]);
            }
            Check.equal(20, minX, "2 mm Rand links");
            Check.equal(20, minY, "2 mm Rand oben");
            Map<?, ?> stats = (Map<?, ?>) m.get("stats");
            Check.isTrue(((Number) stats.get("needles")).intValue() > 1000, "Einstiche");
            Check.isTrue(((Map<?, ?>) stats.get("connectorMm")).get("hidden") instanceof Number,
                    "Sichtbarkeit auch für fremde Dateien");
            Check.isTrue(stats.get("needlesPerThread") instanceof List, "Einstiche je Garn");
            Map<?, ?> check = (Map<?, ?>) m.get("check");
            Check.isTrue(check.get("problems") instanceof List, "Prüfergebnis");
            Check.isFalse(((List<?>) m.get("threads")).isEmpty(), "Garne");
            Check.isTrue(((Map<?, ?>) m.get("header")).containsKey("LA"), "Kopf");
            System.out.printf("       bullit.dst: %d Einträge, %s Einstiche, max. Bewegung %s mm, %s Probleme, %d ms%n",
                    n, stats.get("needles"), stats.get("maxMoveMm"), ((List<?>) check.get("problems")).size(), ms);

            Check.equal(400, upload("/api/stitchfile", Files.readAllBytes(dst), "bullit.png").statusCode(),
                    "nur DST");
            Check.equal(400, upload("/api/stitchfile", new byte[10], "kurz.dst").statusCode(), "zu kurz");
        } finally {
            stop();
        }
    }

    /**
     * Eine fremde DST mit einer genähten Brücke (zwei Sprünge, kein Schnitt) über blanken Stoff:
     * dieselben Kennzahlen wie ein Plan, die Brücke als sichtbar erkannt, Prüfung ohne Temp-Datei.
     */
    public void testStitchFileStats() throws Exception {
        StitchList s = new StitchList();
        rows(s, 0, 5, 0, 4.8, 0);
        s.add(StitchList.JUMP, 8, 4.8, Kind.FILL, 0);
        s.add(StitchList.JUMP, 11, 4.8, Kind.FILL, 0);
        rows(s, 11, 16, 4.8, 0, 0);
        s.add(StitchList.COLOR_CHANGE, 16, 0, Kind.FILL, 0);
        rows(s, 16, 20, 0, 4.8, 1);
        s.add(StitchList.END, 20, 4.8, Kind.FILL, 1);
        byte[] data = DstWriter.encode(s, "bruecke", false);
        start(o -> { });
        try {
            HttpResponse<byte[]> r = upload("/api/stitchfile", data, "brücke.dst");
            Check.equal(200, r.statusCode(), "Stickdatei: " + new String(r.body(), StandardCharsets.UTF_8));
            Map<String, Object> m = json(r);
            Map<?, ?> st = (Map<?, ?>) m.get("stats");
            Map<?, ?> con = (Map<?, ?>) st.get("connectorMm");
            Check.near(6.0, ((Number) con.get("bridge")).doubleValue(), 0.05, "Brücke 6 mm");
            double bare = ((Number) con.get("bare")).doubleValue();
            Check.isTrue(bare > 4.5 && bare <= 6.0, "Brücke liegt blank auf dem Stoff: " + con);
            Check.equal(1, ((Number) st.get("bridgesCount")).intValue(), "eine Brücke");
            Check.equal(1, ((Number) st.get("colorChanges")).intValue(), "Farbwechsel");
            List<?> threads = (List<?>) m.get("threads");
            Check.equal(2, threads.size(), "zwei Farbblöcke");
            Check.equal(((List<?>) st.get("needlesPerThread")).get(1), ((Map<?, ?>) threads.get(1)).get("needles"),
                    "Einstiche je Garn aus den Kennzahlen");
            Check.isTrue(((List<?>) m.get("notes")).stream().anyMatch(n -> String.valueOf(n)
                    .startsWith("Sichtbarer Verbindungsfaden")), "Hinweis der Kennzahlen: " + m.get("notes"));
            Check.equal(List.of(), m.get("warnings"), "Grenze und Rahmen meldet die Prüfung");
            Map<?, ?> check = (Map<?, ?>) m.get("check");
            Check.equal(List.of(), check.get("problems"), "Prüfung: 3-mm-Sprünge sind erlaubt");
            Check.equal(DstCheck.analyze(data, new Machine()).needles, ((Number) check.get("needles")).intValue(),
                    "Prüfung wie DstCheck auf den Bytes");
            Check.isTrue(((Map<?, ?>) m.get("timings")).containsKey("statsMs"), "Zeit der Kennzahlen");

            // Die Seite schickt die Maschine ihres Fensters mit: bei 1000 Stichen/min sind 3 mm zu lang.
            String fast = StickServer.percentEncode("{\"machine\":{\"spm\":1000}}");
            HttpResponse<byte[]> f = upload("/api/stitchfile?settings=" + fast, data, "brücke.dst");
            Check.equal(200, f.statusCode(), "mit Maschine: " + new String(f.body(), StandardCharsets.UTF_8));
            List<?> probs = (List<?>) ((Map<?, ?>) json(f).get("check")).get("problems");
            Check.isTrue(!probs.isEmpty() && String.valueOf(probs.get(0)).contains("1000 Stichen/min"),
                    "Prüfung mit dem Tempo des Fensters: " + probs);
            Check.equal(400, upload("/api/stitchfile?settings=kaputt", data, "b.dst").statusCode(),
                    "unlesbare Einstellungen");

            HttpResponse<byte[]> png = upload("/api/stitchfile", data, "bruecke.png");
            Check.equal(400, png.statusCode(), "nur DST");
            Check.equal("badStitchFile", json(png).get("code"), "Kennung");
        } finally {
            stop();
        }
    }

    /** Reihen hin und her von x0 bis x1 zwischen y0 und y1 (0,4 mm Abstand, Stiche ≤ 2,5 mm). */
    private static void rows(StitchList s, double x0, double x1, double y0, double y1, int layer) {
        int n = (int) Math.round(Math.abs(y1 - y0) / 0.4);
        for (int r = 0; r <= n; r++) {
            double y = y0 + (y1 - y0) * r / n;
            double a = r % 2 == 0 ? x0 : x1;
            double b = r % 2 == 0 ? x1 : x0;
            for (int k = 0; k <= 2; k++) {
                s.stitch(a + (b - a) * k / 2, y, Kind.FILL, layer);
            }
        }
    }

    /** 150 000 Stiche (ein großes Muster): Größe und Bauzeit der Planantwort. */
    public void testLargeStitchPayload() {
        StitchList s = new StitchList();
        for (int i = 0; i < 150_000; i++) {
            s.stitch(10 + (i % 300) * 0.4, 10 + (i / 300) * 0.4, Kind.FILL, i / 50_000);
        }
        long t0 = System.nanoTime();
        String json = Json.write(Payloads.stitches(s), false);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Map<?, ?> back = (Map<?, ?>) Json.parse(json);
        int[] x = ints(String.valueOf(back.get("x")));
        Check.equal(150_000, x.length, "alle Stiche");
        Check.equal(1296, x[149_999], "letztes x in 0,1 mm (10 + 299 · 0,4 mm)");
        Check.atMost(3_000_000, json.length(), "unter 3 MB");
        System.out.printf("       150 000 Stiche: %d kB JSON in %d ms%n", json.length() / 1024, ms);
    }

    // ------------------------------------------------------- Lebensdauer

    public void testByeEndsServer() throws Exception {
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        start(o -> {
            o.stay = false;
            o.byeGraceMs = 300;
        });
        try {
            post("/api/heartbeat", Map.of());
            Set<Thread> mine = threadsSince(before);
            post("/api/bye", Map.of());
            Check.isTrue(server.awaitExit(3000), "beendet nach Abschied");
            Check.equal(List.of(), lingering(mine), "keine Threads übrig nach Abschied");
        } finally {
            stop();
        }
    }

    public void testDefaultsKeepSecondWindowAlive() {
        StickServer.Options o = new StickServer.Options();
        // Die Oberfläche meldet sich alle 30 s; ein verdecktes Fenster weckt Chrome aber nur einmal je
        // Minute. Ein zweites Fenster muss den Abschied des ersten trotzdem überbrücken, mit Reserve.
        Check.isTrue(o.byeGraceMs >= 60_000 + 30_000, "Nachfrist länger als ein gedrosselter Herzschlag: "
                + o.byeGraceMs);
        Check.isTrue(o.heartbeatTimeoutMs > o.byeGraceMs, "Stille-Grenze länger als die Nachfrist");
    }

    /** Ein zweiter Start findet das laufende Programm, auch hinter einem freien Port. */
    public void testFindRunning() throws Exception {
        start(o -> { });
        try {
            int p = server.port();
            Check.equal(server.url(), StickServer.findRunning(p, p), "genau dieser Port");
            int from = Math.max(1, p - 3);
            Check.equal(server.url(), StickServer.findRunning(from, p), "hinter freien Ports gefunden");
        } finally {
            stopServer();
        }
        Check.equal(null, StickServer.findRunning(server.port(), server.port()), "beendet: nicht mehr gefunden");
        stop();
    }

    public void testReloadKeepsServer() throws Exception {
        start(o -> {
            o.stay = false;
            o.byeGraceMs = 300;
        });
        try {
            post("/api/heartbeat", Map.of());
            post("/api/bye", Map.of());
            sleep(50);
            post("/api/heartbeat", Map.of());
            Check.isFalse(server.awaitExit(800), "neue Seite hält den Server am Leben");
        } finally {
            stop();
        }
    }

    public void testSilenceEndsServerOnlyAfterFirstContact() throws Exception {
        start(o -> {
            o.stay = false;
            o.heartbeatTimeoutMs = 300;
        });
        try {
            Check.isFalse(server.awaitExit(700), "ohne Seite kein Ende");
            post("/api/heartbeat", Map.of());
            Check.isTrue(server.awaitExit(3000), "nach Stille beendet");
        } finally {
            stop();
        }
    }

    public void testStayAndQuit() throws Exception {
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        start(o -> {
            o.byeGraceMs = 100;
            o.heartbeatTimeoutMs = 100;
        });
        try {
            post("/api/heartbeat", Map.of());
            post("/api/bye", Map.of());
            Check.isFalse(server.awaitExit(600), "--stay: bleibt");
            Set<Thread> mine = threadsSince(before);
            Check.isTrue(mine.stream().anyMatch(t -> t.getName().startsWith("stick-http")), "Server-Threads: " + mine);
            long t0 = System.nanoTime();
            Check.equal(200, post("/api/quit", Map.of()).statusCode(), "quit antwortet");
            Check.isTrue(server.awaitExit(3000), "quit beendet");
            Check.equal(List.of(), lingering(mine), "keine Threads übrig nach quit");
            System.out.printf("       quit → alle Threads beendet: %d ms%n", (System.nanoTime() - t0) / 1_000_000);
        } finally {
            stop();
        }
    }

    /** Auch eine laufende Planung endet mit dem Server. */
    public void testStopDuringPlanningLeavesNoThreads() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        AtomicBoolean running = new AtomicBoolean();
        start(o -> o.planner = (a, s, c, p) -> {
            running.set(true);
            while (true) {
                c.check();
                sleep(5);
            }
        });
        try {
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            CompletableFuture<HttpResponse<byte[]>> plan = client.sendAsync(
                    request("POST", "/api/plan", jsonBytes(Map.of("settings", Map.of("widthMm", 50))), "X-Stick", "1"),
                    HttpResponse.BodyHandlers.ofByteArray());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!running.get() && System.nanoTime() < deadline) {
                sleep(5);
            }
            Check.isTrue(running.get(), "Planung läuft");
            Set<Thread> mine = threadsSince(before);
            post("/api/quit", Map.of());
            Check.isTrue(server.awaitExit(5000), "beendet");
            Check.equal(409, plan.get(5, TimeUnit.SECONDS).statusCode(), "Planung abgebrochen");
            Check.equal(List.of(), lingering(mine), "keine Threads übrig");
        } finally {
            stop();
        }
    }

    /** Auch eine laufende Analyse endet mit dem Server, ihr Thread ebenso. */
    public void testStopDuringAnalysisLeavesNoThreads() throws Exception {
        Path logo = sample("logo.png");
        if (logo == null) {
            return;
        }
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        AtomicBoolean running = new AtomicBoolean();
        start(o -> o.analyzer = (img, s, c, p) -> {
            running.set(true);
            while (true) {
                c.check();
                sleep(5);
            }
        });
        try {
            upload("/api/image", Files.readAllBytes(logo), "logo.png");
            CompletableFuture<HttpResponse<byte[]>> an = postAsync("/api/analyze", Map.of("settings", Map.of()));
            await(running::get, "Analyse läuft");
            Set<Thread> mine = threadsSince(before);
            Check.isTrue(mine.stream().anyMatch(t -> t.getName().equals("stick-analyse")), "Analyse-Thread: " + mine);
            post("/api/quit", Map.of());
            Check.isTrue(server.awaitExit(5000), "beendet");
            Check.equal(409, an.get(5, TimeUnit.SECONDS).statusCode(), "Analyse abgebrochen");
            Check.equal(List.of(), lingering(mine), "keine Threads übrig");
        } finally {
            stop();
        }
    }

    // ---------------------------------------------------------------- Hilfen

    /** Threads, die seit {@code before} entstanden sind (Server, Planung, Wache). */
    private static Set<Thread> threadsSince(Set<Thread> before) {
        Set<Thread> now = new HashSet<>(Thread.getAllStackTraces().keySet());
        now.removeAll(before);
        now.removeIf(t -> t.getName().startsWith("HttpClient") || t.getName().startsWith("ForkJoinPool"));
        return now;
    }

    /**
     * Namen der Threads aus {@code threads}, die kurz nach {@link StickServer#awaitExit} noch
     * leben — das Ende wartet selbst auf seine Threads; nur der Ende-Thread darf noch auslaufen.
     */
    private static List<String> lingering(Set<Thread> threads) throws InterruptedException {
        System.out.println("       Server-Threads: " + threads.stream().map(Thread::getName).sorted().toList());
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
        for (Thread t : threads) {
            t.join(Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
        }
        return threads.stream().filter(Thread::isAlive).map(Thread::getName).sorted().toList();
    }

    private StickServer.Options options() {
        StickServer.Options o = new StickServer.Options();
        o.port = 0;
        o.stay = true;
        o.dataDir = dir.resolve("daten");
        o.exportFolder = dir.resolve("export");
        o.revealer = revealed::add;
        return o;
    }

    private void start(Consumer<StickServer.Options> tweak) throws IOException {
        dir = Files.createTempDirectory("stick-servertest-");
        StickServer.Options o = options();
        tweak.accept(o);
        server = StickServer.start(o);
    }

    private void stop() throws Exception {
        stopServer();
        if (dir != null && Files.exists(dir)) {
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private void stopServer() throws Exception {
        server.stop();
        Check.isTrue(server.awaitExit(5000), "Server beendet");
    }

    private HttpRequest request(String method, String path, byte[] body, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(server.url() + path.substring(1)))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return b.build();
    }

    private HttpResponse<byte[]> send(String method, String path, byte[] body, String... headers) throws Exception {
        return client.send(request(method, path, body, headers), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> get(String path) throws Exception {
        return send("GET", path, null);
    }

    private HttpResponse<byte[]> post(String path, Object json) throws Exception {
        return send("POST", path, jsonBytes(json), "X-Stick", "1", "Content-Type", "application/json");
    }

    private CompletableFuture<HttpResponse<byte[]>> postAsync(String path, Object json) {
        return client.sendAsync(request("POST", path, jsonBytes(json), "X-Stick", "1", "Content-Type",
                "application/json"), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static Map<String, Object> planBody(String imageId, int widthMm) {
        return Map.of("imageId", imageId, "settings", Map.of("widthMm", widthMm));
    }

    private static Map<String, Object> analyzeBody(String imageId, int widthMm) {
        return Map.of("imageId", imageId, "settings", Map.of("widthMm", widthMm), "images", false);
    }

    private static Map<String, Object> exportBody(String imageId, int widthMm) {
        return Map.of("imageId", imageId, "settings", Map.of("widthMm", widthMm), "mode", "download", "format", "dst");
    }

    /** Wartet (höchstens 10 s), bis {@code /api/progress} diese Meldung zeigt. */
    private void awaitProgress(String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Object seen = null;
        while (System.nanoTime() < deadline && !message.equals(seen)) {
            sleep(5);
            seen = json(get("/api/progress")).get("message");
        }
        Check.equal(message, seen, "Fortschritt");
    }

    private static void await(BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            sleep(2);
        }
        Check.isTrue(condition.getAsBoolean(), what);
    }

    private HttpResponse<byte[]> upload(String path, byte[] data, String name) throws Exception {
        return send("POST", path, data, "X-Stick", "1", "X-Filename", StickServer.percentEncode(name));
    }

    private static byte[] jsonBytes(Object json) {
        return Json.write(json, false).getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, Object> json(HttpResponse<byte[]> r) {
        return Json.parseObject(new String(r.body(), StandardCharsets.UTF_8));
    }

    private static List<?> jsonList(HttpResponse<byte[]> r) {
        return (List<?>) Json.parse(new String(r.body(), StandardCharsets.UTF_8));
    }

    /** Anfrage über einen rohen Socket — nur so lassen sich Host und Pfad unverändert senden. */
    private int raw(String requestLine, String host, String... headers) throws IOException {
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            s.setSoTimeout(5000);
            StringBuilder sb = new StringBuilder(requestLine).append(host == null ? " HTTP/1.0\r\n" : " HTTP/1.1\r\n");
            if (host != null) {
                sb.append("Host: ").append(host).append("\r\n");
            }
            for (String h : headers) {
                sb.append(h).append("\r\n");
            }
            sb.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            String reply = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            Check.isFalse(reply.contains("Access-Control-Allow"), "nie CORS-Freigaben");
            return Integer.parseInt(reply.substring(9, 12));
        }
    }

    private static void checkStitches(Map<?, ?> st, StitchList expected) {
        int n = ((Number) st.get("n")).intValue();
        Check.equal(expected.size(), n, "Anzahl Einträge");
        int[] x = ints(String.valueOf(st.get("x")));
        int[] y = ints(String.valueOf(st.get("y")));
        byte[] cmd = Base64.getDecoder().decode(String.valueOf(st.get("cmd")));
        for (int i = 0; i < n; i++) {
            Check.equal((int) Math.round(expected.x(i) * 10), x[i], "x " + i);
            Check.equal((int) Math.round(expected.y(i) * 10), y[i], "y " + i);
            Check.equal(expected.cmd(i), cmd[i], "cmd " + i);
        }
    }

    private static int[] ints(String b64) {
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[b.remaining() / 4];
        for (int i = 0; i < out.length; i++) {
            out[i] = b.getInt();
        }
        return out;
    }

    /** Beispielbild aus {@code samples/} (Arbeitsordner = Projekt), sonst Test mit Hinweis übersprungen. */
    static Path sample(String name) {
        Path p = Paths.get("samples", name);
        if (!Files.isRegularFile(p)) {
            System.out.println("       übersprungen: " + p.toAbsolutePath() + " fehlt");
            return null;
        }
        return p;
    }

    /** Echte Stickdatei aus {@code ../muster_daten} (nur lesen). */
    private static Path muster(String name) {
        Path p = TestFiles.muster(name);
        if (!Files.isRegularFile(p)) {
            System.out.println("       übersprungen: " + name + " fehlt");
            return null;
        }
        return p;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
