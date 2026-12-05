package stick.settings;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.Collator;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import stick.util.Json;

/**
 * Benannte Profile und die zuletzt benutzten Einstellungen.
 *
 * <p>Ein Profil beschreibt, <em>wie</em> gestickt wird: Maschine, Farbregeln und
 * Standardstil. Bildbezogenes — Größe, Einpassung, eine fest gewählte Hintergrundfarbe
 * und die Abweichungen einzelner Farbebenen — gehört nicht hinein, sonst würde es beim
 * nächsten Bild falsch wirken. Die zuletzt benutzten Einstellungen dagegen werden
 * vollständig gesichert, damit der Nutzer genau dort weitermacht.</p>
 *
 * <p>Ablage unter {@code <basis>/profile/<name>.json} und {@code <basis>/letzte-einstellungen.json},
 * Basis normalerweise {@code ~/.stickprogramm}. Geschrieben wird atomar (temporäre Datei,
 * dann Umbenennen), damit ein Absturz nie eine halbe Datei hinterlässt.</p>
 */
public final class Profiles {

    /** Ein Eintrag der Profilliste. */
    public record Info(String name, boolean builtIn) {
    }

    public static final String LAST_FILE = "letzte-einstellungen.json";
    private static final String DIR = "profile";
    private static final String EXT = ".json";
    private static final int MAX_NAME = 80;

    /** Bildbezogene Schlüssel, die ein Profil nicht speichert. */
    private static final List<String> IMAGE_KEYS =
            List.of("widthMm", "heightMm", "keepAspect", "fit", "backgroundRgb", "layers");

    /** Eingebaute Vorlagen: Änderungen gegenüber den Voreinstellungen, in Listenreihenfolge. */
    private static final Map<String, Consumer<Settings>> BUILT_IN = builtIns();

    private final Path baseDir;

    /** @param baseDir Basisordner; Profile liegen in dessen Unterordner {@code profile} */
    public Profiles(Path baseDir) {
        this.baseDir = baseDir;
    }

    /** Profile im Benutzerordner ({@code ~/.stickprogramm}). */
    public static Profiles inUserHome() {
        return new Profiles(Paths.get(System.getProperty("user.home"), ".stickprogramm"));
    }

    public Path directory() {
        return baseDir.resolve(DIR);
    }

    private static Map<String, Consumer<Settings>> builtIns() {
        Map<String, Consumer<Settings>> m = new LinkedHashMap<>();
        m.put("Strichzeichnung", s -> {
            s.colorMode = ColorMode.MONO;
            s.style.fill = FillType.CENTERLINE;
            s.style.runStitchMm = 2.0;
            s.style.runRepeats = 1;
        });
        m.put("Logo / Flächen", s -> {
            s.colorMode = ColorMode.AUTO;
            s.style.fill = FillType.TATAMI;
            s.style.angleDeg = 45;
            s.style.spacingMm = 0.4;
            s.style.stitchMm = 3.0;
            s.style.underlay = UnderlayType.FILL;
            s.style.pullCompMm = 0.2;
        });
        m.put("Aufnäher mit Satinrand", s -> {
            s.style.fill = FillType.TATAMI;
            s.style.outline = OutlineType.SATIN;
            s.style.outlineWidthMm = 2.0;
            s.style.underlay = UnderlayType.BOTH;
        });
        m.put("Fotomotiv grob", s -> {
            s.colorMode = ColorMode.MULTI;
            s.colorCount = 5;
            s.style.fill = FillType.TATAMI;
            s.style.spacingMm = 0.45;
            s.minAreaMm2 = 2.0;
        });
        return Collections.unmodifiableMap(m);
    }

    /** Die eingebaute Vorlage zu diesem Namen (Groß-/Kleinschreibung egal), sonst {@code null}. */
    private static String builtInName(String name) {
        for (String n : BUILT_IN.keySet()) {
            if (n.equalsIgnoreCase(name)) {
                return n;
            }
        }
        return null;
    }

    public static boolean isBuiltIn(String name) {
        return name != null && builtInName(name.strip()) != null;
    }

    // ------------------------------------------------------------- Liste

    /** Eingebaute Vorlagen in fester Reihenfolge, danach eigene Profile alphabetisch. */
    public List<Info> list() throws IOException {
        List<Info> out = new ArrayList<>();
        for (String n : BUILT_IN.keySet()) {
            out.add(new Info(n, true));
        }
        Path dir = directory();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        List<String> own = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*" + EXT)) {
            for (Path p : files) {
                if (!p.getFileName().toString().startsWith(".") && Files.isRegularFile(p)) {
                    own.add(displayName(p));
                }
            }
        }
        Collator collator = Collator.getInstance(Locale.GERMAN);
        own.sort((a, b) -> {
            int c = collator.compare(a, b);
            return c != 0 ? c : a.compareTo(b);
        });
        for (String n : own) {
            out.add(new Info(n, false));
        }
        return out;
    }

    /**
     * Der gespeicherte Name, wenn er zur Datei passt; sonst der Dateiname — so lässt sich auch
     * eine umbenannte oder beschädigte Datei wieder laden oder löschen.
     */
    private static String displayName(Path p) {
        String file = p.getFileName().toString();
        String stem = Normalizer.normalize(file.substring(0, file.length() - EXT.length()), Normalizer.Form.NFC);
        try {
            if (Json.parseObject(Files.readString(p, StandardCharsets.UTF_8)).get("name") instanceof String n
                    && fileStem(Normalizer.normalize(n.strip(), Normalizer.Form.NFC)).equals(stem)) {
                return n.strip();
            }
        } catch (IOException | IllegalArgumentException e) {
            // Unlesbar: der Dateiname genügt zum Anzeigen; Laden meldet den Fehler dann genau.
        }
        return stem;
    }

    // ------------------------------------------------------ Speichern/Laden

    /**
     * Speichert Maschine, Farbregeln und Standardstil unter diesem Namen (überschreibt ein
     * gleichnamiges Profil).
     *
     * @throws IllegalArgumentException bei leerem, zu langem Namen, dem Namen einer Vorlage oder
     *         einem Namen, der dieselbe Datei wie ein anderes Profil ergäbe („A/B“ und „A_B“)
     */
    public void save(String name, Settings s) throws IOException {
        String n = cleanName(name);
        if (builtInName(n) != null) {
            throw new IllegalArgumentException("„" + n + "“ ist eine eingebaute Vorlage — bitte einen anderen "
                    + "Namen wählen.");
        }
        String other = occupant(n);
        if (other != null) {
            throw new IllegalArgumentException("„" + n + "“ ergäbe dieselbe Datei wie das Profil „" + other
                    + "“ — bitte einen anderen Namen wählen (oder „" + other + "“ zuerst löschen).");
        }
        Map<String, Object> file = new LinkedHashMap<>();
        file.put(SettingsJson.VERSION_KEY, SettingsJson.FORMAT_VERSION);
        file.put("name", n);
        file.put("settings", profileJson(s, true));
        Files.createDirectories(directory());
        writeAtomically(pathOf(n), Json.write(file, true) + "\n");
    }

    /**
     * Wendet ein Profil oder eine Vorlage auf eine Kopie von {@code base} an. Bildbezogene
     * Werte und Ebenen-Abweichungen von {@code base} bleiben; eine Vorlage lässt auch die
     * Maschine unverändert.
     *
     * @param warnings erhält Hinweise auf unbekannte, falsche oder geklemmte Werte
     */
    public Settings load(String name, Settings base, List<String> warnings) throws IOException {
        String n = cleanName(name);
        Settings out = base.copy();
        String preset = builtInName(n);
        if (preset != null) {
            Settings d = new Settings();
            BUILT_IN.get(preset).accept(d);
            SettingsJson.apply(profileJson(d, false), out, warnings);
            return out;
        }
        Path p = pathOf(n);
        if (!Files.isRegularFile(p) || occupant(n) != null) {
            throw new IOException("Das Profil „" + n + "“ gibt es nicht.");
        }
        Map<String, Object> file = readObject(p);
        SettingsJson.checkVersion(file, warnings);
        if (!(file.get("settings") instanceof Map<?, ?> json)) {
            throw new IOException("Das Profil „" + n + "“ enthält keine Einstellungen.");
        }
        SettingsJson.apply(json, out, warnings);
        return out;
    }

    /**
     * Löscht ein eigenes Profil.
     *
     * @return {@code false}, wenn es nicht existierte
     * @throws IllegalArgumentException für eingebaute Vorlagen
     */
    public boolean delete(String name) throws IOException {
        String n = cleanName(name);
        String preset = builtInName(n);
        if (preset != null) {
            throw new IllegalArgumentException("Die eingebaute Vorlage „" + preset + "“ lässt sich nicht löschen.");
        }
        return occupant(n) == null && Files.deleteIfExists(pathOf(n));
    }

    /** Sichert die kompletten Einstellungen (auch Größe, Hintergrund, Ebenen). */
    public void autosave(Settings s) throws IOException {
        Files.createDirectories(baseDir);
        writeAtomically(baseDir.resolve(LAST_FILE), Json.write(SettingsJson.toJson(s), true) + "\n");
    }

    /**
     * Die zuletzt gesicherten Einstellungen; Voreinstellungen, wenn es keine gibt. Eine
     * unlesbare Datei blockiert den Start nicht, sondern ergibt eine Warnung.
     */
    public Settings loadLast(List<String> warnings) {
        Path p = baseDir.resolve(LAST_FILE);
        if (!Files.isRegularFile(p)) {
            return new Settings();
        }
        try {
            return SettingsJson.fromJson(readObject(p), warnings);
        } catch (IOException e) {
            warnings.add("Die zuletzt benutzten Einstellungen ließen sich nicht lesen (" + e.getMessage()
                    + ") — es gelten die Voreinstellungen.");
            return new Settings();
        }
    }

    /** Profilinhalt: alles außer den bildbezogenen Werten, auf Wunsch ohne Maschine. */
    static Map<String, Object> profileJson(Settings s, boolean withMachine) {
        Map<String, Object> m = SettingsJson.toJson(s);
        m.remove(SettingsJson.VERSION_KEY);
        m.keySet().removeAll(IMAGE_KEYS);
        if (!withMachine) {
            m.remove("machine");
        }
        return m;
    }

    // ------------------------------------------------------------ Dateien

    private static String cleanName(String name) {
        String n = name == null ? "" : Normalizer.normalize(name.strip(), Normalizer.Form.NFC);
        if (n.isEmpty()) {
            throw new IllegalArgumentException("Bitte einen Namen für das Profil angeben.");
        }
        if (n.length() > MAX_NAME) {
            throw new IllegalArgumentException("Der Profilname ist zu lang (höchstens " + MAX_NAME + " Zeichen).");
        }
        if (n.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Der Profilname darf keine Steuerzeichen enthalten.");
        }
        return n;
    }

    /**
     * Dateiname ohne Endung: Umlaute und Leerzeichen bleiben, Pfadtrenner und unter Windows
     * verbotene Zeichen werden „_“, führende Punkte auch (keine versteckten Dateien, kein „..“).
     */
    static String fileStem(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        boolean leading = true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean bad = "/\\:*?\"<>|".indexOf(c) >= 0 || Character.isISOControl(c) || (c == '.' && leading);
            leading &= c == '.';
            sb.append(bad ? '_' : c);
        }
        return sb.toString();
    }

    private Path pathOf(String cleanName) {
        return directory().resolve(fileStem(cleanName) + EXT);
    }

    /**
     * Name des <em>anderen</em> Profils, das schon in der Datei zu {@code cleanName} liegt, sonst
     * {@code null}. {@link #fileStem} ist nicht eindeutig („A/B“ und „A_B“ ergeben dieselbe Datei);
     * Groß-/Kleinschreibung zählt nicht, weil viele Dateisysteme sie auch nicht unterscheiden.
     */
    private String occupant(String cleanName) {
        Path p = pathOf(cleanName);
        if (!Files.isRegularFile(p)) {
            return null;
        }
        String stored = displayName(p);
        return stored.equalsIgnoreCase(cleanName) ? null : stored;
    }

    private static Map<String, Object> readObject(Path p) throws IOException {
        String text = Files.readString(p, StandardCharsets.UTF_8);
        try {
            return Json.parseObject(text);
        } catch (Json.ParseException e) {
            throw new IOException("„" + p.getFileName() + "“: " + e.getMessage(), e);
        }
    }

    /** Erst vollständig und auf die Platte geschrieben, dann in einem Schritt umbenannt. */
    private static void writeAtomically(Path target, String content) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), ".speichern-", ".tmp");
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(content.getBytes(StandardCharsets.UTF_8));
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
