package stick.server;

import com.sun.net.httpserver.HttpExchange;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import stick.image.ImageLoader;
import stick.io.DstCheck;
import stick.io.DstOptions;
import stick.io.Exporter;
import stick.plan.Plan;
import stick.settings.Hoops;
import stick.settings.Settings;
import stick.settings.SettingsJson;
import stick.util.Cancel;
import stick.util.Json;
import stick.util.Progress;

/**
 * Die Endpunkte rund um Bild, Analyse, Planung, Export und Stickdatei-Ansicht. Jede Methode
 * liefert den JSON-Wert der Antwort oder {@code null}, wenn sie selbst geantwortet hat.
 */
final class Api {

    static final int MAX_IMAGE = 64 << 20;
    static final int MAX_STITCH_FILE = 32 << 20;
    /** Kantenlänge des Vorschaubilds in der Seitenleiste. */
    private static final int THUMB_PX = 480;
    private static final int MAX_FILE_NAME = 200;
    /** Gerätenamen unter Windows — mit jeder Endung verboten. */
    private static final Pattern RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");

    private final Session session;
    private final Planning planning;
    private final StickServer.Options options;
    /** Je Bild die laufenden Analyse-Anfragen. */
    private final Map<String, List<AnalyzeRequest>> analyzing = new HashMap<>();
    /** Prüfen, ob es die Zieldatei schon gibt, und Schreiben gehören zusammen (siehe save). */
    private final Object writeLock = new Object();

    private record AnalyzeRequest(String key, Cancel cancel) {
    }

    Api(Session session, Planning planning, StickServer.Options options) {
        this.session = session;
        this.planning = planning;
        this.options = options;
    }

    // ------------------------------------------------------------------ Info

    Object info() {
        List<String> warnings = new ArrayList<>();
        return Payloads.info(StickServer.VERSION, Hoops.available(warnings), options.exportFolder.toString(),
                warnings);
    }

    Object progress() {
        Planning.Status s = planning.status();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", s.running());
        m.put("fraction", s.fraction());
        m.put("message", s.message());
        return m;
    }

    // -------------------------------------------------------- Bild und Plan

    Object image(HttpExchange ex) throws IOException {
        byte[] data = Http.body(ex, MAX_IMAGE);
        String name = Http.fileName(ex);
        if (name.isEmpty()) {
            name = "Bild";
        }
        if (data.length == 0) {
            throw new Http.Failure(400, Http.EMPTY_FILE, "Die Datei „" + name + "“ ist leer.");
        }
        String id = contentId(data);
        Session.Image known = session.find(id);
        Session.Image img;
        if (known != null) {
            img = new Session.Image(id, name, known.image(), known.hasAlpha(), known.thumb());
        } else {
            BufferedImage bi;
            try {
                bi = ImageLoader.load(data, name);
            } catch (IOException e) {
                throw new Http.Failure(400, Http.BAD_IMAGE, e.getMessage());
            }
            img = new Session.Image(id, name, bi, Images.hasAlpha(bi),
                    Images.dataUrl(Images.thumbnail(bi, THUMB_PX)));
        }
        session.addImage(img);
        return Payloads.image(img);
    }

    /**
     * Eine neuere Analyse-Anfrage zum selben Bild mit anderem Schlüssel bricht die älteren ab
     * (die Seite hat sie dann schon verworfen); gleiche teilen sich die Rechnung.
     */
    Object analyze(HttpExchange ex) throws IOException {
        Map<String, Object> body = Http.jsonBody(ex);
        List<String> warnings = new ArrayList<>();
        Settings s = settings(body, warnings);
        Session.Image img = session.image(imageId(body));
        // Kein setLastSettings: Die Seite lädt Bilder mit den Einstellungen der vorhandenen
        // Analyse nach (ensureImages) — die können älter sein als der Stand der Seite (Tempo,
        // Stichart gehören nicht zum Analyse-Schlüssel). plan() und /api/state halten ihn fest.
        AnalyzeRequest mine = new AnalyzeRequest(Session.analysisKey(s), new Cancel());
        synchronized (analyzing) {
            List<AnalyzeRequest> list = analyzing.computeIfAbsent(img.id(), k -> new ArrayList<>());
            for (AnalyzeRequest r : list) {
                if (!r.key().equals(mine.key())) {
                    r.cancel().cancel();
                }
            }
            list.removeIf(r -> r.cancel().isCancelled());
            list.add(mine);
        }
        Session.Lookup lookup;
        try {
            lookup = session.analysis(img, s, mine.cancel(), Progress.NONE);
        } finally {
            synchronized (analyzing) {
                List<AnalyzeRequest> list = analyzing.get(img.id());
                if (list != null && list.remove(mine) && list.isEmpty()) {
                    analyzing.remove(img.id());
                }
            }
        }
        Map<String, Object> m = Payloads.analysis(lookup, s, !Boolean.FALSE.equals(body.get("images")));
        putWarnings(m, warnings);
        return m;
    }

    Object plan(HttpExchange ex) throws Exception {
        Map<String, Object> body = Http.jsonBody(ex);
        List<String> warnings = new ArrayList<>();
        Settings s = settings(body, warnings);
        Session.Image img = session.image(imageId(body));
        session.setLastSettings(img, s);
        Session.PlanResult r = planning.run(img, s, false, client(body));
        Map<String, Object> m = Payloads.plan(r, s);
        putWarnings(m, warnings);
        return m;
    }

    /**
     * Prüft eine Stickdatei für die Maschine der Seite: {@code ?settings=} (JSON, mindestens
     * {@code machine}) aus dem Fenster, das die Datei öffnet; ohne Angabe die zuletzt
     * gesendeten Einstellungen (Skripte, ältere Seiten).
     */
    Object stitchFile(HttpExchange ex) throws IOException {
        byte[] data = Http.body(ex, MAX_STITCH_FILE);
        String name = Http.fileName(ex);
        String raw = Http.query(ex, "settings");
        Settings s;
        if (raw == null) {
            s = session.lastSettings();
        } else {
            Object json;
            try {
                json = Json.parse(raw);
            } catch (IllegalArgumentException e) {
                throw new Http.Failure(400, Http.INVALID_SETTINGS, "„settings“: " + e.getMessage());
            }
            s = settings(Map.of("settings", json), new ArrayList<>());
        }
        return StitchFileView.build(data, name.isEmpty() ? "Datei.dst" : name, s.machine);
    }

    // ---------------------------------------------------------------- Export

    Object export(HttpExchange ex) throws Exception {
        Map<String, Object> body = Http.jsonBody(ex);
        Settings s = settings(body, new ArrayList<>());
        Session.Image img = session.image(imageId(body));
        Exporter.Format format = format(Http.string(body, "format", Exporter.defaultFormat().extension()));
        String fileName = exportName(Http.string(body, "fileName", ""), img.name(), format);
        String mode = Http.string(body, "mode", "save");
        if (!mode.equals("save") && !mode.equals("download")) {
            throw new Http.Failure(400, Http.BAD_REQUEST, "Unbekannte Exportart „" + mode + "“ (erlaubt: save, download).");
        }
        Path target = null;
        if (mode.equals("save")) {
            Path dir = folder(Http.string(body, "folder", options.exportFolder.toString()));
            checkFolder(dir, options.exportFolder);
            target = dir.resolve(fileName);
            // Früh fragen, nicht erst nach der Planung — save prüft unmittelbar vor dem Schreiben noch einmal.
            refuseExisting(target, Http.flag(body, "overwrite"));
        }
        // Gleiche Einstellungen wie die Vorschau: deren Plan (fertig oder noch in Arbeit).
        Plan plan = planning.run(img, s, true).plan();
        if (target == null) {
            download(ex, plan, fileName, format);
            return null;
        }
        boolean overwrite = Http.flag(body, "overwrite");
        Map<String, Object> result = save(plan, target, format, s, overwrite);
        if (Http.flag(body, "toBackend")) {
            // Zusätzlich als Muster im Stick-Backend ablegen — erst nach dem Speichern und
            // außerhalb der Schreibsperre; die Datei ist gespeichert, egal wie das ausgeht.
            String name = fileName.replaceFirst("\\.[^.]+$", "");
            result.put("backend", BackendLink.savePattern(plan, target, name, overwrite));
        }
        return result;
    }

    /** 409 „fileExists“, wenn es die Datei gibt und Überschreiben nicht bestätigt ist. */
    private static void refuseExisting(Path target, boolean overwrite) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !overwrite) {
            throw new Http.Failure(409, Http.FILE_EXISTS, "Die Datei „" + target.getFileName()
                    + "“ gibt es dort schon.", Http.obj("exists", true, "path", target.toString()));
        }
    }

    /**
     * Schreibt und prüft unter {@link #writeLock}: Während ein Export plant, kann ein anderer
     * dieselbe Datei schon geschrieben haben — ohne bestätigtes Überschreiben ersetzte der
     * spätere sie sonst still (die Prüfung in export lag vor der Planung).
     */
    private Map<String, Object> save(Plan plan, Path target, Exporter.Format format, Settings s, boolean overwrite)
            throws IOException {
        try {
            Files.createDirectories(target.getParent());
        } catch (IOException e) {
            throw new IOException("Der Ordner „" + target.getParent() + "“ lässt sich nicht anlegen: "
                    + e.getMessage(), e);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> notes;
        List<String> problems = List.of();
        synchronized (writeLock) {
            refuseExisting(target, overwrite);
            notes = Exporter.write(plan, target, DstOptions.defaults(), null);
            session.markWritten(target);
            m.put("path", target.toString());
            m.put("fileName", target.getFileName().toString());
            m.put("bytes", Files.size(target));
            if (format.extension().equals("dst")) {
                DstCheck.Report r = DstCheck.analyze(target, s.machine);
                problems = r.problems;
                m.put("check", Http.obj("needles", r.needles, "trims", r.trims, "colorChanges", r.colorChanges,
                        "maxMoveMm", r.maxMoveUnits / 10.0, "widthMm", r.widthMm, "heightMm", r.heightMm));
            }
        }
        m.put("problems", problems);
        m.put("notes", notes);
        return m;
    }

    /**
     * Schreibt in einen eigenen Temp-Ordner unter dem gewünschten Namen — Schreiber nehmen den
     * Musternamen im Dateikopf (DST, PES) aus dem Dateinamen.
     */
    private static void download(HttpExchange ex, Plan plan, String fileName, Exporter.Format format)
            throws IOException {
        Path dir = Files.createTempDirectory("stick-export-");
        Path file = dir.resolve(fileName);
        try {
            Exporter.write(plan, file, DstOptions.defaults(), null);
            byte[] data = Files.readAllBytes(file);
            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + asciiName(fileName)
                    + "\"; filename*=UTF-8''" + StickServer.percentEncode(fileName));
            Http.send(ex, 200, contentType(format), data);
        } finally {
            deleteQuietly(file, dir);
        }
    }

    /**
     * Räumt Temp-Dateien auf, ohne den eigentlichen Fehler zu überdecken: jedes Löschen für sich,
     * ein Fehler dabei nur als Hinweis im Protokoll.
     */
    static void deleteQuietly(Path... paths) {
        for (Path p : paths) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                System.err.println("Hinweis: „" + p + "“ ließ sich nicht löschen (" + e.getMessage() + ").");
            }
        }
    }

    Object reveal(HttpExchange ex) throws IOException {
        Map<String, Object> body = Http.jsonBody(ex);
        Path p;
        try {
            p = Paths.get(Http.string(body, "path", ""));
        } catch (InvalidPathException e) {
            throw new Http.Failure(400, Http.BAD_REQUEST, "Ungültiger Pfad.");
        }
        if (!p.isAbsolute() || !session.wasWritten(p)) {
            throw new Http.Failure(403, Http.NOT_WRITTEN, "Zeigen lassen sich nur Dateien, die das Programm in "
                    + "dieser Sitzung gespeichert hat.");
        }
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
            throw new Http.Failure(404, Http.FILE_GONE, "Die Datei „" + p.getFileName() + "“ gibt es nicht mehr.");
        }
        options.revealer.accept(p);
        return Map.of("ok", true);
    }

    // ---------------------------------------------------------------- Hilfen

    /** Einstellungen aus {@code body.settings}; fehlen sie, gelten die Voreinstellungen. */
    static Settings settings(Map<String, Object> body, List<String> warnings) {
        Object raw = body.get("settings");
        if (raw == null) {
            return new Settings();
        }
        if (!(raw instanceof Map<?, ?> json)) {
            throw new Http.Failure(400, Http.INVALID_SETTINGS, "„settings“ muss ein Objekt sein.");
        }
        Settings s = SettingsJson.fromJson(json, warnings);
        List<String> errors = s.validate();
        if (!errors.isEmpty()) {
            throw new Http.Failure(400, Http.INVALID_SETTINGS, "Ungültige Einstellungen: " + String.join(" ", errors),
                    Map.of("errors", errors));
        }
        return s;
    }

    /** Kennung des anfragenden Fensters ({@code body.client}, frei gewählt) oder {@code null}. */
    static String client(Map<String, Object> body) {
        String c = Http.string(body, "client", null);
        return c == null || c.isBlank() ? null : c;
    }

    /** Kennung des Bilds, das die Seite zeigt ({@code body.imageId}); {@code null} = das zuletzt geladene. */
    static String imageId(Map<String, Object> body) {
        Object v = body.get("imageId");
        if (v == null || v instanceof String str && str.isBlank()) {
            return null;
        }
        if (!(v instanceof String id)) {
            throw new Http.Failure(400, Http.BAD_REQUEST, "„imageId“ muss ein Text sein.");
        }
        return id.strip();
    }

    /** Hinweise zu geklemmten oder unbekannten Einstellungen — für die Fehlersuche in der Oberfläche. */
    private static void putWarnings(Map<String, Object> m, List<String> warnings) {
        if (!warnings.isEmpty()) {
            m.put("settingsWarnings", warnings);
        }
    }

    /** Inhalts-Hash als Bild-Kennung: gleiche Bytes, gleiche Analyse. */
    private static String contentId(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            return HexFormat.of().formatHex(d, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt in dieser Java-Laufzeit", e);
        }
    }

    private static Exporter.Format format(String ext) {
        String e = ext.strip().toLowerCase(Locale.ROOT);
        for (Exporter.Format f : Exporter.FORMATS) {
            if (f.extension().equals(e)) {
                return f;
            }
        }
        throw new Http.Failure(400, Http.BAD_FORMAT, "Unbekanntes Format „" + ext + "“. Möglich sind: "
                + Exporter.supportedExtensions() + ".");
    }

    /**
     * Dateiname für den Export: ohne Ordneranteil, mit der Endung des Formats (eine andere
     * bekannte Endung wird ersetzt); leer = Bildname.
     */
    static String exportName(String requested, String imageName, Exporter.Format format) {
        String n = requested.strip();
        if (n.isEmpty()) {
            int dot = imageName.lastIndexOf('.');
            n = (dot > 0 ? imageName.substring(0, dot) : imageName).strip();
            if (n.isEmpty() || n.startsWith(".") || RESERVED.matcher(n).matches()) {
                n = "stickmuster";
            }
        }
        if (n.indexOf('/') >= 0 || n.indexOf('\\') >= 0) {
            throw new Http.Failure(400, Http.BAD_FILE_NAME, "Der Dateiname darf keinen Ordner enthalten — den Ordner "
                    + "bitte im Feld "
                    + "„Ordner“ angeben.");
        }
        if (n.chars().anyMatch(c -> c < 0x20 || ":*?\"<>|".indexOf(c) >= 0)) {
            throw new Http.Failure(400, Http.BAD_FILE_NAME, "Der Dateiname enthält unerlaubte Zeichen (: * ? \" < > |).");
        }
        if (n.startsWith(".")) {
            throw new Http.Failure(400, Http.BAD_FILE_NAME, "Der Dateiname darf nicht mit einem Punkt beginnen.");
        }
        if (RESERVED.matcher(n).matches()) {
            throw new Http.Failure(400, Http.BAD_FILE_NAME, "„" + n + "“ ist unter Windows ein Gerätename und als "
                    + "Dateiname nicht erlaubt.");
        }
        Exporter.Format has = Exporter.formatFor(Paths.get(n));
        if (has != format) {
            if (has != null) {
                n = n.substring(0, n.lastIndexOf('.'));
            }
            n = n + "." + format.extension();
        }
        if (n.length() > MAX_FILE_NAME) {
            throw new Http.Failure(400, Http.BAD_FILE_NAME, "Der Dateiname ist zu lang (höchstens " + MAX_FILE_NAME
                    + " Zeichen).");
        }
        return n;
    }

    /** Zielordner: absolut, „~“ = Benutzerordner. */
    static Path folder(String raw) {
        String f = raw.strip();
        if (f.isEmpty()) {
            throw new Http.Failure(400, Http.BAD_FOLDER, "Bitte einen Ordner angeben.");
        }
        if (f.equals("~") || f.startsWith("~/") || f.startsWith("~\\")) {
            f = System.getProperty("user.home") + f.substring(1);
        }
        Path p;
        try {
            p = Paths.get(f);
        } catch (InvalidPathException e) {
            throw new Http.Failure(400, Http.BAD_FOLDER, "Ungültiger Ordner „" + raw + "“.");
        }
        if (!p.isAbsolute()) {
            throw new Http.Failure(400, Http.BAD_FOLDER, "Bitte den vollständigen Pfad des Ordners angeben, z. B. „"
                    + Paths.get(System.getProperty("user.home"), "Stickdateien") + "“.");
        }
        for (Path seg : p) {
            if (seg.toString().equals("..")) {
                throw new Http.Failure(400, Http.BAD_FOLDER, "Der Ordner darf kein „..“ enthalten — bitte den "
                        + "Ordner direkt angeben.");
            }
        }
        return p.normalize();
    }

    /**
     * Darf in {@code dir} gespeichert werden? Ein vorhandener Ordner immer (auch ein USB-Stick);
     * einen neuen legt das Programm nur im Benutzerordner oder im voreingestellten Exportordner
     * an — ein Tippfehler soll keine Ordnerketten an beliebigen Stellen erzeugen. Verknüpfungen
     * werden dafür aufgelöst.
     */
    static void checkFolder(Path dir, Path exportFolder) {
        if (Files.isDirectory(dir)) {
            return;
        }
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new Http.Failure(400, Http.BAD_FOLDER, "„" + dir + "“ ist kein Ordner.");
        }
        Path home = Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize();
        Path real = realPath(dir);
        for (Path root : List.of(home, exportFolder.toAbsolutePath().normalize())) {
            if (real.startsWith(realPath(root))) {
                return;
            }
        }
        throw new Http.Failure(400, Http.BAD_FOLDER, "Den Ordner „" + dir + "“ gibt es nicht. Neue Ordner legt das "
                + "Programm nur innerhalb von „" + home + "“ an — bitte einen vorhandenen Ordner wählen.");
    }

    /** Der Pfad mit aufgelösten Verknüpfungen: der nächste vorhandene Vorfahr echt, der Rest angehängt. */
    static Path realPath(Path p) {
        Path existing = p;
        Deque<Path> rest = new ArrayDeque<>();
        while (existing != null && !Files.exists(existing)) {
            rest.push(existing.getFileName());
            existing = existing.getParent();
        }
        if (existing == null) {
            return p;
        }
        Path out;
        try {
            out = existing.toRealPath();
        } catch (IOException e) {
            out = existing;
        }
        while (!rest.isEmpty()) {
            out = out.resolve(rest.pop());
        }
        return out;
    }

    private static String contentType(Exporter.Format f) {
        return switch (f.extension()) {
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            default -> "application/octet-stream";
        };
    }

    /** Ersatzname für alte Browser, die {@code filename*} nicht kennen. */
    private static String asciiName(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            sb.append(c >= 0x20 && c < 0x7F && c != '"' && c != '\\' ? c : '_');
        }
        return sb.toString();
    }
}
