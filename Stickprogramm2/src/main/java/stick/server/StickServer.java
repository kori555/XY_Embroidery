package stick.server;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.plan.DesignPlanner;
import stick.plan.Plan;
import stick.settings.Settings;
import stick.settings.Workspace;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Der lokale Webserver der Oberfläche: statische Dateien aus {@code web/} im Programmpaket und
 * die JSON-Schnittstelle unter {@code /api/}.
 *
 * <p>Sicherheit (der Server kann Dateien schreiben und läuft neben dem Browser des Nutzers):
 * gebunden nur an 127.0.0.1; jede Anfrage muss als {@code Host} genau {@code 127.0.0.1:<port>}
 * oder {@code localhost:<port>} tragen (gegen DNS-Rebinding); ein mitgeschickter {@code Origin}
 * muss dazu passen; jedes POST/DELETE braucht die Kopfzeile {@code X-Stick: 1} — fremde Seiten
 * können sie nur mit einer CORS-Vorabfrage senden, und die beantwortet dieser Server nie.
 * Schickt der Browser {@code Sec-Fetch-Site}, nimmt {@code /api/} nur {@code same-origin} und
 * {@code none} an (auch GET, etwa ein fremdes {@code <img src>}).</p>
 *
 * <p>Fehler: {@code {"error": "<deutscher Text>", "code": "<Kennung>"}}, Kennungen in
 * {@link Http} (etwa {@code noImage}, {@code imageGone}, {@code invalidSettings}, {@code cancelled},
 * {@code plannerMissing}, {@code outOfMemory}).</p>
 *
 * <p>Lebensdauer: Die Seite meldet sich alle 30 s ({@code /api/heartbeat}). Nach
 * {@code /api/bye} (Seite geschlossen) endet der Server, wenn binnen 90 s kein neues
 * Lebenszeichen kommt — länger als ein Herzschlag-Abstand eines verdeckten Fensters (Chrome
 * weckt dessen Zeitgeber nur einmal je Minute), damit ein zweites offenes Fenster ihn am Leben
 * hält —, und nach 180 s Stille ohnehin; außer mit {@link Options#stay}. Beim Ende laufen alle
 * Threads des Servers aus, bevor {@link #awaitExit} zurückkehrt.</p>
 *
 * <p>Mehrere Fenster: jedes nennt bei Analyse, Plan und Export sein Bild ({@code imageId});
 * siehe {@link Session}.</p>
 */
public final class StickServer {

    public static final String VERSION = "3.0";
    public static final int DEFAULT_PORT = 8421;
    public static final int LAST_PORT = 8440;

    /** Der Planer als Funktion — austauschbar, damit Abbruch und Export ohne echten Planer prüfbar sind. */
    @FunctionalInterface
    public interface PlanFunction {
        Plan plan(Analysis analysis, Settings settings, Cancel cancel, Progress progress);
    }

    /** Die Bildanalyse als Funktion — austauschbar, damit Abbruch und gemeinsames Rechnen prüfbar sind. */
    @FunctionalInterface
    public interface AnalyzeFunction {
        Analysis analyze(BufferedImage image, Settings settings, Cancel cancel, Progress progress);
    }

    /** Startoptionen. */
    public static final class Options {
        /** Erster Port, der probiert wird; 0 = irgendein freier. */
        public int port = DEFAULT_PORT;
        /** Letzter Port, falls die vorigen belegt sind. */
        public int lastPort = LAST_PORT;
        /** Nie von selbst beenden (Entwicklung, Tests). */
        public boolean stay;
        /** Ordner für Profile und gesicherte Einstellungen. */
        public Path dataDir = Paths.get(System.getProperty("user.home"), ".stickprogramm");
        /** Vorgeschlagener Exportordner. */
        public Path exportFolder = defaultExportFolder();
        public PlanFunction planner = DesignPlanner::plan;
        public AnalyzeFunction analyzer = Analyzer::analyze;
        /** Zeigt eine gespeicherte Datei im Dateimanager. */
        public Consumer<Path> revealer = Os::reveal;
        public long heartbeatTimeoutMs = 180_000;
        /**
         * Nach dem Abschied einer Seite: länger als der Herzschlag-Abstand eines verdeckten
         * Fensters (30 s, von Chrome auf die volle Minute gedrosselt) samt Reserve.
         */
        public long byeGraceMs = 90_000;
    }

    private static final int BACKLOG = 32;
    /** So lange wartet das Ende je Thread-Gruppe auf deren Auslaufen. */
    private static final long STOP_WAIT_MS = 3000;
    /** Genug für Plan + Export + Analyse + Fortschritt + Herzschlag gleichzeitig (überholte geben sofort frei). */
    private static final int HTTP_THREADS = 8;
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]*");
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8",
            "mjs", "text/javascript; charset=utf-8",
            "json", Http.JSON,
            "svg", "image/svg+xml",
            "png", "image/png",
            "ico", "image/x-icon",
            "woff2", "font/woff2",
            "txt", "text/plain; charset=utf-8");

    private final Options options;
    private final HttpServer http;
    private final int port;
    private final Set<String> hosts;
    private final ExecutorService pool;
    private final ScheduledExecutorService timer;
    private final Session session;
    private final Planning planning;
    private final Api api;
    private final ProfileApi profiles;
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final CountDownLatch stopped = new CountDownLatch(1);
    /** Zeitpunkte (ms, monoton) des letzten Herzschlags und des Abschieds; −1 = noch keiner. */
    private volatile long lastBeat = -1;
    private volatile long byeAt = -1;

    private StickServer(Options options, HttpServer http) {
        this.options = options;
        this.http = http;
        this.port = http.getAddress().getPort();
        this.hosts = Set.of("127.0.0.1:" + port, "localhost:" + port);
        this.pool = Executors.newFixedThreadPool(HTTP_THREADS, daemon("stick-http"));
        this.timer = Executors.newSingleThreadScheduledExecutor(daemon("stick-wache"));
        this.session = new Session(options.dataDir, options.analyzer);
        this.planning = new Planning(session, options.planner);
        this.api = new Api(session, planning, options);
        this.profiles = new ProfileApi(session);
    }

    /** Bindet, startet und überwacht den Server. */
    public static StickServer start(Options options) throws IOException {
        StickServer s = new StickServer(options, bind(options));
        s.http.createContext("/", s::handle);
        s.http.setExecutor(s.pool);
        s.http.start();
        long period = Math.max(10, Math.min(1000, Math.min(options.byeGraceMs, options.heartbeatTimeoutMs) / 4));
        s.timer.scheduleAtFixedRate(s::watch, period, period, TimeUnit.MILLISECONDS);
        return s;
    }

    public int port() {
        return port;
    }

    public String url() {
        return "http://127.0.0.1:" + port + "/";
    }

    /** Beendet den Server (mehrfach aufrufbar); laufende Planung wird abgebrochen. */
    public void stop() {
        shutdown(null);
    }

    /** Wartet, bis der Server beendet ist (durch {@link #stop}, {@code /api/quit} oder die Wache). */
    public void awaitExit() throws InterruptedException {
        stopped.await();
    }

    /** @return {@code true}, wenn der Server binnen {@code ms} beendet war */
    public boolean awaitExit(long ms) throws InterruptedException {
        return stopped.await(ms, TimeUnit.MILLISECONDS);
    }

    /**
     * Sucht ein schon laufendes Stickprogramm im Standard-Portbereich, damit ein zweiter Start
     * nur ein Fenster öffnet statt eines zweiten Servers.
     *
     * @return dessen Adresse oder {@code null}
     */
    public static String findRunning() {
        return findRunning(DEFAULT_PORT, LAST_PORT);
    }

    /**
     * Wie {@link #findRunning()}, für die Ports {@code first}…{@code last}. Jeder Port wird
     * gefragt — auch hinter einem freien: das laufende Programm kann auf einen späteren
     * ausgewichen sein, als der frühere noch belegt war. Ein freier Port kostet unter 1 ms.
     */
    public static String findRunning(int first, int last) {
        for (int p = first; p <= last; p++) {
            try (Socket sock = new Socket()) {
                sock.connect(new InetSocketAddress(loopback(), p), 300);
                sock.setSoTimeout(2000);
                OutputStream out = sock.getOutputStream();
                out.write(("GET /api/info HTTP/1.1\r\nHost: 127.0.0.1:" + p + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                String reply = new String(sock.getInputStream().readNBytes(1 << 16), StandardCharsets.UTF_8);
                if (reply.startsWith("HTTP/1.1 200") && reply.contains("\"app\":\"Stickprogramm\"")) {
                    return "http://127.0.0.1:" + p + "/";
                }
            } catch (IOException e) {
                // Frei oder belegt von etwas anderem: weitersuchen.
            }
        }
        return null;
    }

    /**
     * Vorschlag für den Exportordner: „Stickdateien“ im Arbeitsordner neben Programm und
     * Backend ({@link Workspace#root()}), sonst unter Dokumente.
     */
    static Path defaultExportFolder() {
        Path root = Workspace.root();
        if (root != null) {
            return root.resolve("Stickdateien");
        }
        Path home = Paths.get(System.getProperty("user.home"));
        Path docs = home.resolve("Documents");
        return (Files.isDirectory(docs) ? docs : home).resolve("Stickdateien");
    }

    /**
     * Prozentkodierung für Kopfzeilen (RFC 5987): alles außer Buchstaben, Ziffern und
     * {@code -._~}; lesbar mit {@code decodeURIComponent}.
     */
    static String percentEncode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || "-._~".indexOf(c) >= 0) {
                sb.append((char) c);
            } else {
                sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- Intern

    private static HttpServer bind(Options o) throws IOException {
        if (o.port == 0) {
            return HttpServer.create(new InetSocketAddress(loopback(), 0), BACKLOG);
        }
        int last = Math.max(o.port, o.lastPort);
        for (int p = o.port; p <= last; p++) {
            try {
                return HttpServer.create(new InetSocketAddress(loopback(), p), BACKLOG);
            } catch (BindException e) {
                // belegt: nächster
            }
        }
        throw new IOException(o.port == last
                ? "Port " + o.port + " ist belegt — läuft das Programm schon?"
                : "Kein freier Port zwischen " + o.port + " und " + last + " — läuft das Programm schon?");
    }

    private static InetAddress loopback() throws IOException {
        return InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
    }

    private static ThreadFactory daemon(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    private void handle(HttpExchange ex) {
        try {
            Headers h = ex.getResponseHeaders();
            h.set("Cache-Control", "no-store");
            h.set("X-Content-Type-Options", "nosniff");
            h.set("X-Frame-Options", "DENY");
            h.set("Referrer-Policy", "no-referrer");
            String denied = denied(ex);
            if (denied != null) {
                Http.json(ex, 403, Http.error(Http.FORBIDDEN, denied));
            } else {
                route(ex);
            }
        } catch (Http.Failure f) {
            reply(ex, f.status, f.body());
        } catch (Cancel.CancelledException e) {
            Map<String, Object> body = Http.error(Http.CANCELLED, "Durch eine neuere Anfrage ersetzt.");
            body.put("cancelled", true);
            reply(ex, 409, body);
        } catch (UnsupportedOperationException e) {
            // Platzhalter anderer Programmteile (Planer im Aufbau).
            Map<String, Object> body = Http.error(Http.PLANNER_MISSING, "Planer noch nicht verfügbar");
            body.put("detail", String.valueOf(e.getMessage()));
            reply(ex, 503, body);
        } catch (IllegalArgumentException e) {
            reply(ex, 400, Http.error(Http.BAD_REQUEST, String.valueOf(e.getMessage())));
        } catch (IOException e) {
            reply(ex, 500, Http.error(Http.IO_ERROR, String.valueOf(e.getMessage())));
        } catch (OutOfMemoryError e) {
            reply(ex, 500, Http.error(Http.OUT_OF_MEMORY, "Zu wenig Arbeitsspeicher für dieses Muster — bitte "
                    + "kleiner einstellen oder weniger Farben wählen."));
        } catch (Exception e) {
            System.err.println("Interner Fehler bei " + ex.getRequestMethod() + " " + ex.getRequestURI() + ":");
            e.printStackTrace();
            reply(ex, 500, Http.error(Http.INTERNAL, "Interner Fehler: "
                    + (e.getMessage() != null ? e.getMessage() : e)));
        } finally {
            ex.close();
        }
    }

    /** Fehlerantwort — nur, wenn noch keine Kopfzeilen gesendet sind (sonst ist die Verbindung verloren). */
    private static void reply(HttpExchange ex, int status, Map<String, Object> body) {
        if (ex.getResponseCode() != -1) {
            return;
        }
        try {
            Http.json(ex, status, body);
        } catch (IOException e) {
            // Gegenstelle weg — nichts mehr zu tun.
        }
    }

    /** Grund der Ablehnung, oder {@code null}. */
    private String denied(HttpExchange ex) {
        Headers in = ex.getRequestHeaders();
        String host = in.getFirst("Host");
        if (host == null || !hosts.contains(host.toLowerCase(Locale.ROOT))) {
            return "Zugriff nur über " + url();
        }
        String origin = in.getFirst("Origin");
        if (origin != null && !origin.equalsIgnoreCase("http://" + host)) {
            return "Anfragen fremder Seiten sind nicht erlaubt.";
        }
        String site = in.getFirst("Sec-Fetch-Site");
        if (site != null && ex.getRequestURI().getRawPath().startsWith("/api/")
                && !site.equals("same-origin") && !site.equals("none")) {
            return "Anfragen fremder Seiten sind nicht erlaubt.";
        }
        String m = ex.getRequestMethod();
        if ((m.equals("POST") || m.equals("DELETE")) && !"1".equals(in.getFirst("X-Stick"))) {
            return "Anfrage ohne die Kennung „X-Stick“ abgelehnt.";
        }
        return null;
    }

    private void route(HttpExchange ex) throws Exception {
        String path = ex.getRequestURI().getRawPath();
        if (!path.startsWith("/api/")) {
            need(ex, "GET");
            serveStatic(ex, path);
            return;
        }
        String r = path.substring("/api/".length());
        Object out = switch (r) {
            case "info" -> on(ex, "GET", api::info);
            case "progress" -> on(ex, "GET", api::progress);
            case "image" -> on(ex, "POST", () -> api.image(ex));
            case "analyze" -> on(ex, "POST", () -> api.analyze(ex));
            case "plan" -> on(ex, "POST", () -> api.plan(ex));
            case "export" -> on(ex, "POST", () -> api.export(ex));
            case "reveal" -> on(ex, "POST", () -> api.reveal(ex));
            case "stitchfile" -> on(ex, "POST", () -> api.stitchFile(ex));
            case "state" -> switch (ex.getRequestMethod()) {
                case "GET" -> profiles.state();
                case "POST" -> profiles.saveState(ex);
                default -> throw notAllowed(ex, "GET, POST");
            };
            case "profiles" -> on(ex, "GET", profiles::list);
            case "profile-import" -> on(ex, "POST", () -> profiles.importFile(ex));
            // Alte Adresse des Imports: nur ein Hochladen (mit X-Filename) ist der Import, alles
            // andere meint das Profil namens „import“.
            case "profiles/import" -> ex.getRequestMethod().equals("POST")
                    && ex.getRequestHeaders().containsKey("X-Filename")
                    ? profiles.importFile(ex) : profile(ex, "import");
            case "heartbeat" -> on(ex, "POST", this::heartbeat);
            case "bye" -> on(ex, "POST", this::bye);
            case "quit" -> on(ex, "POST", this::quit);
            default -> {
                if (!r.startsWith("profiles/")) {
                    throw new Http.Failure(404, Http.NOT_FOUND, "Unbekannte Adresse „" + path + "“.");
                }
                yield profile(ex, r.substring("profiles/".length()));
            }
        };
        if (out != null) {
            Http.json(ex, 200, out);
        }
    }

    /** Ein Endpunkt: liefert den JSON-Wert der Antwort oder {@code null}, wenn er selbst geantwortet hat. */
    @FunctionalInterface
    private interface Endpoint {
        Object call() throws Exception;
    }

    private static Object on(HttpExchange ex, String method, Endpoint e) throws Exception {
        need(ex, method);
        return e.call();
    }

    private Object profile(HttpExchange ex, String rawName) throws IOException {
        String name = Http.decode(rawName);
        if (name == null || name.isBlank()) {
            throw new Http.Failure(400, Http.BAD_PROFILE, "Ungültiger Profilname.");
        }
        return switch (ex.getRequestMethod()) {
            case "GET" -> {
                profiles.load(ex, name);
                yield null;
            }
            case "POST" -> profiles.save(ex, name);
            case "DELETE" -> profiles.delete(name);
            default -> throw notAllowed(ex, "GET, POST, DELETE");
        };
    }

    /** Wirft 405, wenn die Anfrage eine andere Methode hat. */
    private static void need(HttpExchange ex, String method) {
        if (!ex.getRequestMethod().equals(method)) {
            throw notAllowed(ex, method);
        }
    }

    private static Http.Failure notAllowed(HttpExchange ex, String allowed) {
        ex.getResponseHeaders().set("Allow", allowed);
        return new Http.Failure(405, Http.METHOD_NOT_ALLOWED, "Methode " + ex.getRequestMethod()
                + " ist hier nicht erlaubt.");
    }

    // -------------------------------------------------------- Statische Dateien

    private void serveStatic(HttpExchange ex, String rawPath) throws IOException {
        String rel = resourcePath(rawPath);
        byte[] data = rel == null ? null : resource("web/" + rel);
        if (data == null) {
            Http.send(ex, 404, TYPES.get("html"), ("<!doctype html><meta charset=utf-8><title>Nicht gefunden</title>"
                    + "<p>Diese Datei gibt es nicht im Programmpaket.").getBytes(StandardCharsets.UTF_8));
            return;
        }
        Http.send(ex, 200, TYPES.get(extension(rel)), data);
    }

    /**
     * Relativer Pfad unter {@code web/}, oder {@code null} für alles Verdächtige: jedes Segment
     * beginnt mit Buchstabe, Ziffer, „_“ oder „-“ (also kein „..“ und keine versteckte Datei),
     * nur bekannte Endungen, keine leeren Segmente.
     */
    static String resourcePath(String rawPath) {
        String decoded = Http.decode(rawPath);
        if (decoded == null || !decoded.startsWith("/")) {
            return null;
        }
        String rel = decoded.equals("/") ? "index.html" : decoded.substring(1);
        for (String seg : rel.split("/", -1)) {
            if (!SEGMENT.matcher(seg).matches()) {
                return null;
            }
        }
        return TYPES.containsKey(extension(rel)) ? rel : null;
    }

    private static String extension(String rel) {
        int dot = rel.lastIndexOf('.');
        return dot < 0 ? "" : rel.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = StickServer.class.getClassLoader().getResourceAsStream(name)) {
            return in == null ? null : in.readAllBytes();
        }
    }

    // ------------------------------------------------------------ Lebensdauer

    private Object heartbeat() {
        lastBeat = now();
        byeAt = -1;
        return Map.of("ok", true);
    }

    private Object bye() {
        byeAt = now();
        return Map.of("ok", true);
    }

    /** Antwortet noch, dann endet der Server kurz danach. */
    private Object quit() {
        timer.schedule(() -> shutdown("Stickprogramm wurde über die Oberfläche beendet."), 100, TimeUnit.MILLISECONDS);
        return Map.of("ok", true);
    }

    private void watch() {
        if (options.stay) {
            return;
        }
        long t = now();
        long bye = byeAt;
        long beat = lastBeat;
        if (bye >= 0 && t - bye >= options.byeGraceMs) {
            shutdown("Das Fenster wurde geschlossen — Stickprogramm beendet sich.");
        } else if (beat >= 0 && t - beat >= options.heartbeatTimeoutMs) {
            shutdown("Die Oberfläche meldet sich nicht mehr — Stickprogramm beendet sich.");
        }
    }

    private void shutdown(String reason) {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        if (reason != null) {
            System.out.println(reason);
        }
        // Eigener Thread: stop() wartet auf laufende Anfragen, auch auf die, die hierher geführt hat.
        Thread t = new Thread(() -> {
            planning.close();
            session.close();
            http.stop(1);
            pool.shutdownNow();
            timer.shutdownNow();
            try {
                // Erst melden, wenn nichts mehr läuft: kein Thread überlebt das Ende.
                planning.awaitClosed(STOP_WAIT_MS);
                session.awaitClosed(STOP_WAIT_MS);
                pool.awaitTermination(STOP_WAIT_MS, TimeUnit.MILLISECONDS);
                timer.awaitTermination(STOP_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            stopped.countDown();
        }, "stick-ende");
        t.start();
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }
}
