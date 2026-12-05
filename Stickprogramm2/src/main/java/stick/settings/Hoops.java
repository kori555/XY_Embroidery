package stick.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import stick.util.Json;

/**
 * Die Rahmen, zwischen denen der Nutzer wählt.
 *
 * <p>Eingebaut sind die echten Rahmen aus dem Näh-Backend, der volle Verfahrweg der
 * Maschine und „Eigene Größe“. Die Rahmenliste des Backends ({@code hoops.json}) wird nur
 * gelesen, nie geschrieben: sie gehört dem Backend, und dessen Maße sind maßgeblich.</p>
 */
public final class Hoops {

    public static final String CUSTOM = "Eigene Größe";

    private static final List<Hoop> BUILT_IN = List.of(
            new Hoop("R1 mit backup", 190, 130, 15),
            new Hoop("r3", 130, 80, 0),
            // Verfahrweg laut Backend (limit_x/y_steps) — ohne Rahmen, nur als Obergrenze.
            new Hoop("Maschine: voller Verfahrweg", 288, 303, 0),
            new Hoop(CUSTOM, 100, 100, 0));

    /** Lage der Rahmenliste im Ordner „sticken“, der Programm und Backend nebeneinander enthält. */
    private static final Path BACKEND_FILE = Paths.get("embroidery_backend", "stitchhost", "data", "hoops.json");

    /** Beim Vergleich von Rahmenmaßen: Rundung aus cm-Angaben und alten Profilen. */
    private static final double SIZE_TOLERANCE_MM = 0.5;

    private Hoops() {
    }

    /** Eingebaute Rahmen, „Eigene Größe“ zuletzt. */
    public static List<Hoop> builtIn() {
        return BUILT_IN;
    }

    /**
     * Die Rahmenliste des Backends im Arbeitsordner ({@link Workspace#root()}), sonst neben
     * dem Arbeitsverzeichnis ({@code ../embroidery_backend/…}), sonst im üblichen
     * Arbeitsordner {@link Workspace#USUAL}.
     */
    public static Path defaultBackendFile() {
        Path root = Workspace.root();
        if (root != null && Files.isRegularFile(root.resolve(BACKEND_FILE))) {
            return root.resolve(BACKEND_FILE);
        }
        Path besideCwd = Paths.get(System.getProperty("user.dir")).toAbsolutePath().getParent();
        if (besideCwd != null && Files.isRegularFile(besideCwd.resolve(BACKEND_FILE))) {
            return besideCwd.resolve(BACKEND_FILE);
        }
        return (root != null ? root : Workspace.USUAL).resolve(BACKEND_FILE);
    }

    /** Eingebaute Rahmen, ergänzt und korrigiert um die Rahmenliste des Backends. */
    public static List<Hoop> available(List<String> warnings) {
        return merge(loadBackendHoops(defaultBackendFile(), warnings));
    }

    /**
     * Liest {@code hoops.json} des Backends (Felder {@code name, width_cm, height_cm,
     * corner_radius_cm}). Fehlt die Datei, ist die Liste leer; kaputte Einträge werden mit
     * Warnung übersprungen.
     */
    public static List<Hoop> loadBackendHoops(Path file, List<String> warnings) {
        List<Hoop> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        Object root;
        try {
            root = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException e) {
            warnings.add("Die Rahmenliste „" + file + "“ ist nicht lesbar: " + e.getMessage());
            return out;
        }
        if (!(root instanceof List<?> list)) {
            warnings.add("Die Rahmenliste „" + file + "“ enthält keine Liste.");
            return out;
        }
        for (int i = 0; i < list.size(); i++) {
            Hoop h = list.get(i) instanceof Map<?, ?> m ? parse(m) : null;
            if (h == null) {
                warnings.add("Rahmenliste, Eintrag " + (i + 1) + ": ungültig — übersprungen.");
            } else {
                out.add(h);
            }
        }
        return out;
    }

    /**
     * Backend-Rahmen zuerst (sie ersetzen gleichnamige eingebaute), dann die übrigen
     * eingebauten, „Eigene Größe“ immer zuletzt.
     */
    public static List<Hoop> merge(List<Hoop> backend) {
        List<Hoop> out = new ArrayList<>();
        for (Hoop h : backend) {
            if (!h.isCustom() && find(out, h.name()) == null) {
                out.add(h);
            }
        }
        for (Hoop h : BUILT_IN) {
            if (find(out, h.name()) == null) {
                out.add(h);
            }
        }
        return out;
    }

    /** Eingebauter Rahmen mit diesen Innenmaßen (auch gedreht), sonst {@code null}. */
    public static Hoop matchSize(double widthMm, double heightMm) {
        for (Hoop h : BUILT_IN) {
            if (!h.isCustom() && (same(h.widthMm(), widthMm) && same(h.heightMm(), heightMm)
                    || same(h.widthMm(), heightMm) && same(h.heightMm(), widthMm))) {
                return h;
            }
        }
        return null;
    }

    private static boolean same(double a, double b) {
        return Math.abs(a - b) <= SIZE_TOLERANCE_MM;
    }

    private static Hoop find(List<Hoop> hoops, String name) {
        for (Hoop h : hoops) {
            if (h.name().equalsIgnoreCase(name)) {
                return h;
            }
        }
        return null;
    }

    /**
     * Ein Eintrag aus cm; ungültig (→ {@code null}) sind fehlende Namen und Maße außerhalb
     * 20–1000 mm. Der Eckenradius wird auf die halbe kürzere Seite begrenzt (mehr ist geometrisch
     * unmöglich).
     */
    private static Hoop parse(Map<?, ?> m) {
        if (!(m.get("name") instanceof String name) || name.isBlank()) {
            return null;
        }
        double w = mm(m.get("width_cm"));
        double h = mm(m.get("height_cm"));
        double r = m.containsKey("corner_radius_cm") ? mm(m.get("corner_radius_cm")) : 0;
        if (!(w >= 20 && w <= 1000 && h >= 20 && h <= 1000 && r >= 0)) {
            return null;
        }
        return new Hoop(name.strip(), w, h, Math.min(r, Math.min(w, h) / 2));
    }

    /** cm → mm auf 0,1 mm gerundet, damit 1,1 cm nicht als 11,000000000000002 mm erscheint. */
    private static double mm(Object cm) {
        return cm instanceof Number n ? Math.round(n.doubleValue() * 100) / 10.0 : Double.NaN;
    }
}
