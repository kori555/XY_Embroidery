package stick.server;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import stick.util.Json;

/** Was je Betriebssystem anders geht: Oberfläche öffnen, Datei im Dateimanager zeigen. */
public final class Os {

    private static final String OS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    /** Größe des App-Fensters: für 1440 × 900 entworfen. */
    private static final String WINDOW = "--window-size=1440,900";

    private Os() {
    }

    static boolean isMac() {
        return OS.contains("mac");
    }

    static boolean isWindows() {
        return OS.contains("win");
    }

    /**
     * Öffnet die Oberfläche im <b>Standardbrowser</b> des Nutzers als <b>normalen Tab</b> —
     * genauso wie das Startskript das Dashboard des Stick-Backends öffnet ({@code open url}).
     *
     * <p>Früher bei Chromium-Browsern (Brave, Chrome, …) als eigenes App-Fenster
     * ({@code --app=}); das ist bewusst abgeschaltet ({@link #openMacAppWindow} wird nicht
     * mehr aufgerufen). Nie als neue Browser-Instanz ({@code open -n}): Die stellt beim
     * Start die alten Tabs wieder her — darunter gern ein altes Dashboard des
     * Stick-Backends, das dann doppelt am Backend hängt.</p>
     */
    public static void openApp(String url) throws IOException {
        if (isMac()) {
            if (!runAndWait("open", url)) {
                throw new IOException("„open " + url + "“ ist fehlgeschlagen");
            }
        } else if (isWindows()) {
            browse(url);
        } else {
            start("xdg-open", url);
        }
    }

    /** Browser (Bundle-Kennung, klein geschrieben), die ein App-Fenster mit {@code --app} öffnen können. */
    private static final Set<String> CHROMIUM = Set.of(
            "com.brave.browser", "com.brave.browser.beta", "com.brave.browser.nightly",
            "com.google.chrome", "com.google.chrome.beta", "com.google.chrome.canary",
            "com.microsoft.edgemac", "com.microsoft.edgemac.beta",
            "com.vivaldi.vivaldi", "org.chromium.chromium");

    /**
     * Standardbrowser als App-Fenster, wenn er Chromium-basiert ist. Läuft er schon, nimmt
     * seine laufende Instanz den Aufruf seines Programms entgegen und öffnet nur das
     * Fenster; läuft er nicht, startet ihn {@code open -a} (ohne {@code -n}) mit dem
     * Fenster. {@code false}, wenn das nicht geht — dann öffnet {@code open} einen Tab.
     */
    private static boolean openMacAppWindow(String url) {
        try {
            String id = macDefaultBrowser();
            if (id == null || !CHROMIUM.contains(id.toLowerCase(Locale.ROOT))) {
                return false;
            }
            String app = output("osascript", "-e", "POSIX path of (path to application id \"" + id + "\")");
            String exe = app == null ? null
                    : output("defaults", "read", Paths.get(app, "Contents", "Info").toString(), "CFBundleExecutable");
            if (app == null || exe == null) {
                return false;
            }
            Path bin = Paths.get(app, "Contents", "MacOS", exe);
            if (!Files.isExecutable(bin)) {
                return false;
            }
            if (runAndWait("pgrep", "-f", bin.toString())) {
                return runAndWait(bin.toString(), "--app=" + url, WINDOW);
            }
            return runAndWait("open", "-a", app, "--args", "--app=" + url, WINDOW);
        } catch (IOException e) {
            return false;
        }
    }

    /** Bundle-Kennung des Standardbrowsers laut LaunchServices, {@code null} = Safari/unbekannt. */
    private static String macDefaultBrowser() throws IOException {
        Path plist = Paths.get(System.getProperty("user.home"), "Library", "Preferences",
                "com.apple.LaunchServices", "com.apple.launchservices.secure.plist");
        if (!Files.isRegularFile(plist)) {
            return null;
        }
        String json = output("plutil", "-convert", "json", "-o", "-", plist.toString());
        return json == null ? null : defaultBrowserFromHandlers(json);
    }

    /**
     * Liest aus den LaunchServices-Zuordnungen (als JSON) das Programm für {@code https},
     * ersatzweise {@code http}.
     */
    static String defaultBrowserFromHandlers(String json) {
        Object root;
        try {
            root = Json.parse(json);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!(root instanceof Map<?, ?> map) || !(map.get("LSHandlers") instanceof List<?> handlers)) {
            return null;
        }
        String http = null;
        for (Object h : handlers) {
            if (h instanceof Map<?, ?> m && m.get("LSHandlerRoleAll") instanceof String role) {
                Object scheme = m.get("LSHandlerURLScheme");
                if ("https".equals(scheme)) {
                    return role;
                }
                if ("http".equals(scheme)) {
                    http = role;
                }
            }
        }
        return http;
    }

    /** Zeigt die Datei markiert im Finder/Explorer (Linux: öffnet ihren Ordner). */
    public static void reveal(Path file) {
        try {
            if (isMac()) {
                start("open", "-R", file.toString());
            } else if (isWindows()) {
                start("explorer", "/select,", file.toString());
            } else {
                start("xdg-open", file.getParent().toString());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Der Dateimanager ließ sich nicht öffnen: " + e.getMessage(), e);
        }
    }

    /** Standardbrowser; ohne Grafik (headless) über die Windows-Dateizuordnung. */
    private static void browse(String url) throws IOException {
        if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()
                && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI.create(url));
        } else {
            start("rundll32", "url.dll,FileProtocolHandler", url);
        }
    }

    private static void start(String... cmd) throws IOException {
        new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    /** Standardausgabe eines kurzen Befehls ohne Zeilenende, {@code null} bei Fehler oder Zeitüberschreitung. */
    private static String output(String... cmd) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        byte[] out = p.getInputStream().readAllBytes();
        try {
            if (!p.waitFor(10, TimeUnit.SECONDS) || p.exitValue() != 0) {
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        String s = new String(out, StandardCharsets.UTF_8).strip();
        return s.isEmpty() ? null : s;
    }

    /** Für {@code open}, das sofort zurückkehrt: Erfolg am Rückgabewert erkennen. */
    private static boolean runAndWait(String... cmd) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
