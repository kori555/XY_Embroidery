package stick.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Einstellungen ↔ JSON-Baum (für {@link stick.util.Json}).
 *
 * <p>Die Schlüssel sind die Java-Feldnamen, Aufzählungen stehen als ihr {@code key},
 * Farben als „#RRGGBB“, eine automatische Farbe als „auto“. Geschrieben wird immer
 * vollständig; beim Lesen ist alles tolerant: Unbekanntes wird gemeldet und übergangen,
 * Fehlendes behält seinen Wert, Falsches wird ignoriert und Werte außerhalb der Grenzen
 * werden geklemmt — jeweils mit einer deutschen Warnung. So lässt sich auch eine Datei
 * einer neueren oder älteren Version und jeder von Hand bearbeitete Stand laden.</p>
 */
public final class SettingsJson {

    /** Formatstand der Dateien; 1 und 2 waren die Properties-Profile der Vorgänger. */
    public static final int FORMAT_VERSION = 3;
    static final String VERSION_KEY = "formatVersion";

    private static final Set<String> SETTINGS_KEYS =
            Schema.keys(Schema.SETTINGS, VERSION_KEY, "machine", "style", "layers");
    private static final Set<String> MACHINE_KEYS = Schema.keys(Schema.MACHINE);
    private static final Set<String> STYLE_KEYS = Schema.keys(Schema.STYLE);
    private static final Set<String> OVERRIDE_KEYS = Schema.keys(Schema.OVERRIDE, "rgb", "style");

    private SettingsJson() {
    }

    // -------------------------------------------------------------- Schreiben

    /** Alle Felder, mit {@code formatVersion} vorneweg. */
    public static Map<String, Object> toJson(Settings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(VERSION_KEY, FORMAT_VERSION);
        Schema.write(Schema.SETTINGS, s, m);
        m.put("machine", machineToJson(s.machine));
        m.put("style", styleToJson(s.style));
        List<Object> layers = new ArrayList<>(s.layers.size());
        for (LayerOverride o : s.layers) {
            layers.add(overrideToJson(o));
        }
        m.put("layers", layers);
        return m;
    }

    public static Map<String, Object> machineToJson(Machine m) {
        Map<String, Object> out = new LinkedHashMap<>();
        Schema.write(Schema.MACHINE, m, out);
        return out;
    }

    public static Map<String, Object> styleToJson(LayerStyle st) {
        Map<String, Object> out = new LinkedHashMap<>();
        Schema.write(Schema.STYLE, st, out);
        return out;
    }

    private static Map<String, Object> overrideToJson(LayerOverride o) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rgb", Schema.hex(o.rgb));
        Schema.write(Schema.OVERRIDE, o, out);
        out.put("style", o.style == null ? null : styleToJson(o.style));
        return out;
    }

    // ----------------------------------------------------------------- Lesen

    /** Neue Einstellungen: Voreinstellungen, darüber was im JSON steht. */
    public static Settings fromJson(Map<?, ?> json, List<String> warnings) {
        Settings s = new Settings();
        apply(json, s, warnings);
        return s;
    }

    /**
     * Überträgt die im JSON vorhandenen Werte auf {@code target}; alles andere bleibt.
     * {@code machine} und {@code style} werden feldweise ergänzt, {@code layers} ersetzt die
     * Liste als Ganzes. Stil-Felder, die bei einer Ebene fehlen, kommen aus dem Standardstil.
     */
    public static void apply(Map<?, ?> json, Settings target, List<String> warnings) {
        checkVersion(json, warnings);
        Schema.warnUnknown(json, SETTINGS_KEYS, "", warnings);
        Schema.read(Schema.SETTINGS, json, target, "", warnings);
        Map<?, ?> m = object(json, "machine", "machine", warnings);
        if (m != null) {
            applyMachine(m, target.machine, "machine.", warnings);
        }
        Map<?, ?> st = object(json, "style", "style", warnings);
        if (st != null) {
            applyStyle(st, target.style, "style.", warnings);
        }
        if (json.containsKey("layers")) {
            target.layers = readLayers(json.get("layers"), target.style, warnings);
        }
    }

    public static Machine machineFromJson(Map<?, ?> json, List<String> warnings) {
        Machine m = new Machine();
        applyMachine(json, m, "", warnings);
        return m;
    }

    public static LayerStyle styleFromJson(Map<?, ?> json, List<String> warnings) {
        LayerStyle st = new LayerStyle();
        applyStyle(json, st, "", warnings);
        return st;
    }

    private static void applyMachine(Map<?, ?> json, Machine target, String prefix, List<String> warnings) {
        Schema.warnUnknown(json, MACHINE_KEYS, prefix, warnings);
        Schema.read(Schema.MACHINE, json, target, prefix, warnings);
    }

    private static void applyStyle(Map<?, ?> json, LayerStyle target, String prefix, List<String> warnings) {
        Schema.warnUnknown(json, STYLE_KEYS, prefix, warnings);
        Schema.read(Schema.STYLE, json, target, prefix, warnings);
    }

    private static List<LayerOverride> readLayers(Object v, LayerStyle defaults, List<String> warnings) {
        List<LayerOverride> out = new ArrayList<>();
        if (!(v instanceof List<?> list)) {
            warnings.add("„layers“: Liste erwartet — die Ebenen-Einstellungen werden ignoriert.");
            return out;
        }
        for (int i = 0; i < list.size(); i++) {
            String path = "layers[" + i + "]";
            if (!(list.get(i) instanceof Map<?, ?> json)) {
                warnings.add("„" + path + "“: Objekt erwartet — übersprungen.");
                continue;
            }
            Integer rgb = Schema.parseColor(json.get("rgb"));
            if (rgb == null) {
                warnings.add("„" + path + "“: ohne gültige Farbe „rgb“ keiner Ebene zuzuordnen — übersprungen.");
                continue;
            }
            LayerOverride o = new LayerOverride();
            o.rgb = rgb;
            Schema.warnUnknown(json, OVERRIDE_KEYS, path + ".", warnings);
            Schema.read(Schema.OVERRIDE, json, o, path + ".", warnings);
            Object st = json.get("style");
            if (st instanceof Map<?, ?> stJson) {
                o.style = defaults.copy();
                applyStyle(stJson, o.style, path + ".style.", warnings);
            } else if (st != null) {
                warnings.add("„" + path + ".style“: Objekt oder null erwartet — Standardstil bleibt.");
            }
            out.add(o);
        }
        return out;
    }

    private static Map<?, ?> object(Map<?, ?> json, String key, String path, List<String> warnings) {
        if (!json.containsKey(key)) {
            return null;
        }
        if (json.get(key) instanceof Map<?, ?> m) {
            return m;
        }
        warnings.add("„" + path + "“: Objekt erwartet — wird ignoriert.");
        return null;
    }

    /** Neuere Formate lassen sich meist trotzdem lesen; der Nutzer soll nur wissen, warum etwas fehlt. */
    static void checkVersion(Map<?, ?> json, List<String> warnings) {
        if (!json.containsKey(VERSION_KEY)) {
            return;
        }
        double v = json.get(VERSION_KEY) instanceof Number n ? n.doubleValue() : Double.NaN;
        if (!(v >= 1) || v != Math.rint(v)) {
            warnings.add("„" + VERSION_KEY + "“: ganze Zahl erwartet — wird ignoriert.");
        } else if (v > FORMAT_VERSION) {
            warnings.add("Die Einstellungen stammen aus einer neueren Programmversion (Format " + (long) v
                    + ") — was diese Version nicht kennt, wird ignoriert.");
        }
    }
}
