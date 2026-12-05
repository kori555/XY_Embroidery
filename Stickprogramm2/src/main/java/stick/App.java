package stick;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.Arrays;
import stick.cli.Cli;
import stick.server.Os;
import stick.server.StickServer;

/**
 * Einstieg: ohne Argumente startet der lokale Server und öffnet die Oberfläche im Browser;
 * mit {@code --cli} rechnet dieselbe Pipeline ohne Oberfläche.
 */
public final class App {

    private App() {
    }

    public static void main(String[] args) {
        useUtf8Console();
        if (args.length > 0 && (args[0].equals("--cli") || args[0].equals("-c"))) {
            System.exit(Cli.run(Arrays.copyOfRange(args, 1, args.length)));
        }
        StickServer.Options o = new StickServer.Options();
        boolean browser = true;
        boolean fixedPort = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help", "-h" -> {
                    usage(System.out);
                    System.exit(0);
                }
                case "--no-browser" -> browser = false;
                case "--stay" -> o.stay = true;
                case "--port" -> {
                    o.port = port(args, ++i);
                    o.lastPort = o.port;
                    fixedPort = true;
                }
                case "--data" -> o.dataDir = Paths.get(value(args, ++i, "--data"));
                default -> {
                    usage(System.err);
                    usageError("Unbekannte Option „" + args[i] + "“.");
                }
            }
        }
        System.exit(serve(o, browser, fixedPort));
    }

    private static int serve(StickServer.Options o, boolean browser, boolean fixedPort) {
        // Ein zweiter Start benutzt das laufende Programm (mit --port nur, wenn es dort läuft).
        String running = fixedPort ? StickServer.findRunning(o.port, o.port) : StickServer.findRunning();
        if (running != null) {
            System.out.println("Stickprogramm läuft schon: " + running);
            if (browser) {
                open(running);
            }
            return 0;
        }
        StickServer server;
        try {
            server = StickServer.start(o);
        } catch (IOException e) {
            System.err.println("Fehler: " + e.getMessage());
            return 1;
        }
        System.out.println("Stickprogramm " + StickServer.VERSION + " läuft: " + server.url());
        System.out.println(o.stay ? "Beenden mit Strg+C."
                : "Beendet sich von selbst, wenn das Fenster geschlossen wird (oder mit Strg+C).");
        if (browser) {
            open(server.url());
        }
        try {
            server.awaitExit();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return 0;
    }

    private static void open(String url) {
        try {
            Os.openApp(url);
        } catch (IOException e) {
            System.err.println("Der Browser ließ sich nicht öffnen (" + e.getMessage() + "). Bitte " + url
                    + " von Hand öffnen.");
        }
    }

    private static int port(String[] args, int i) {
        String v = value(args, i, "--port");
        try {
            int p = Integer.parseInt(v);
            if (p > 0 && p < 65536) {
                return p;
            }
        } catch (NumberFormatException e) {
            // unten gemeldet
        }
        return usageError("„--port“ erwartet eine Portnummer (1–65535), nicht „" + v + "“.");
    }

    private static String value(String[] args, int i, String option) {
        if (i >= args.length) {
            usageError("Zu „" + option + "“ fehlt der Wert.");
        }
        return args[i];
    }

    /** Meldet einen falschen Aufruf und beendet mit Rückgabe 2 (kehrt nie zurück). */
    private static int usageError(String message) {
        System.err.println(message);
        System.exit(Cli.USAGE);
        return Cli.USAGE;
    }

    private static void usage(PrintStream out) {
        out.println("Stickprogramm " + StickServer.VERSION + " — Bild in Stickdatei umwandeln");
        out.println();
        out.println("  run.sh                    Oberfläche im Browser öffnen");
        out.println("  run.sh --no-browser       nur den Server starten (Adresse wird angezeigt)");
        out.println("  run.sh --port <n>         genau diesen Port benutzen (sonst "
                + StickServer.DEFAULT_PORT + "–" + StickServer.LAST_PORT + ")");
        out.println("  run.sh --stay             nicht von selbst beenden, wenn das Fenster zu ist");
        out.println("  run.sh --data <ordner>    Profile und Sicherungen dort statt in ~/.stickprogramm");
        out.println("  run.sh --cli --help       Kommandozeile ohne Oberfläche (alle Optionen)");
        out.println();
        out.println("Läuft das Programm schon, öffnet ein zweiter Start nur ein neues Fenster dazu");
        out.println("(mit --no-browser nennt er nur die Adresse). Es beendet sich 90 s, nachdem das");
        out.println("letzte Fenster geschlossen wurde.");
    }

    /**
     * Ausgabe in UTF-8: Windows-Konsolen benutzen sonst ihre alte Codepage, und Umlaute und
     * „ד kommen als Fragezeichen an.
     */
    private static void useUtf8Console() {
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
    }
}
