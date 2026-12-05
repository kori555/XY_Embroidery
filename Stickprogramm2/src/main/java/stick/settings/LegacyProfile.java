package stick.settings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Import der Profile des Vorgängers ({@code .stickprofil}, {@link Properties}-Format).
 *
 * <p>Übernommen wird, was im neuen Modell ein Gegenstück hat; Werte laufen durch dieselben
 * Grenzen wie beim Laden von JSON (geklemmt mit Warnung). Schalter der alten Wegoptimierung
 * haben keins — die neue Planung verbindet immer unter späteren Stichen — und werden mit
 * einer Warnung übergangen.</p>
 */
public final class LegacyProfile {

    public static final String EXTENSION = "stickprofil";

    /** Arbeitsauflösung des Vorgängers: 10 Pixel je mm, ein Pixel also 0,01 mm². */
    private static final double OLD_PX_PER_MM2 = 100;

    /** Alte Schlüssel → Feld im neuen Modell, wenn die Werte gleich gemeint sind. */
    private static final Map<String, String> SETTINGS_MAP = Map.ofEntries(
            Map.entry("groesse.breiteMm", "widthMm"),
            Map.entry("groesse.hoeheMm", "heightMm"),
            Map.entry("groesse.seitenverhaeltnisHalten", "keepAspect"),
            Map.entry("groesse.randAbschneiden", "trimBorder"),
            Map.entry("groesse.formatfuellung", "fit"),
            Map.entry("farben.modus", "colorMode"),
            Map.entry("farben.anzahl", "colorCount"),
            Map.entry("farben.schwellwertAutomatisch", "autoThreshold"),
            Map.entry("farben.schwellwert", "threshold"),
            Map.entry("farben.hellStattDunkel", "invert"),
            Map.entry("farben.hintergrundEntfernen", "removeBackground"),
            Map.entry("farben.hintergrundToleranz", "backgroundTolerance"),
            Map.entry("farben.hintergrundfarbe", "backgroundRgb"));

    private static final Map<String, String> STYLE_MAP = Map.of(
            "fuellung.winkel", "angleDeg",
            "fuellung.winkel2", "angle2Deg",
            "fuellung.linienabstandMm", "spacingMm",
            "unterlage.art", "underlay",
            "unterlage.einzugMm", "underlayInsetMm",
            "unterlage.linienabstandMm", "underlaySpacingMm",
            "unterlage.winkelversatz", "underlayAngleOffsetDeg");

    private static final Map<String, String> MACHINE_MAP = Map.of(
            "stiche.mindestMm", "minStitchMm",
            "stiche.vernaehen", "ties",
            "stiche.vernaehLaengeMm", "tieMm",
            "rahmen.breiteMm", "hoopWidthMm",
            "rahmen.hoeheMm", "hoopHeightMm");

    /** Alte Füllmuster → neue Sticharten. */
    private static final Map<String, FillType> HATCH = Map.of(
            "parallel", FillType.TATAMI,
            "cross", FillType.CROSS,
            "concentric", FillType.CONCENTRIC,
            "spiral", FillType.SPIRAL,
            "perlin", FillType.NOISE,
            "spine", FillType.CENTERLINE);

    /** Hier gesondert behandelt (Umrechnung oder Zusammenspiel mehrerer Schlüssel). */
    private static final Set<String> SPECIAL = Set.of(
            "fuellung.muster", "stiche.laengeMm", "kontur.an", "kontur.stil", "kontur.staerkeMm",
            "aufraeumen.minFleckPx");

    /** Ohne Gegenstück: PEmbroider-Wegoptimierung, Stichstreuung, feste Vernäh-Anzahl. */
    private static final Set<String> DROPPED = Set.of(
            "stiche.streuungMm", "stiche.vernaehAnzahl",
            "wege.vorsortieren", "wege.kurzeSpruengeVerbinden", "wege.verbindenBisMm", "wege.ueberNahtFuehren",
            "wege.ueberNahtBisMm", "wege.nachbessern", "wege.zeitbudgetMs", "wege.spruengeAlsLaufstich",
            "wege.laufstichBisMm");

    private LegacyProfile() {
    }

    /**
     * Liest ein altes Profil und wendet es auf eine Kopie von {@code base} an.
     *
     * @param warnings erhält alles, was nicht oder nur angepasst übernommen wurde
     * @throws IOException wenn die Datei fehlt, leer oder keine Properties-Datei ist
     */
    public static Settings importFile(Path file, Settings base, List<String> warnings) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IllegalArgumentException e) {
            throw new IOException("„" + file.getFileName() + "“ ist keine gültige Profildatei: " + e.getMessage(), e);
        }
        if (p.isEmpty()) {
            throw new IOException("„" + file.getFileName() + "“ enthält keine Einstellungen.");
        }
        Settings s = base.copy();
        List<String> dropped = new ArrayList<>();
        // Sortiert, damit die Warnungen immer in derselben Reihenfolge kommen.
        for (String key : new TreeSet<>(p.stringPropertyNames())) {
            String v = p.getProperty(key).strip();
            if (SETTINGS_MAP.containsKey(key)) {
                Schema.field(Schema.SETTINGS, SETTINGS_MAP.get(key)).read(s, v, key, warnings);
            } else if (STYLE_MAP.containsKey(key)) {
                Schema.field(Schema.STYLE, STYLE_MAP.get(key)).read(s.style, v, key, warnings);
            } else if (MACHINE_MAP.containsKey(key)) {
                Schema.field(Schema.MACHINE, MACHINE_MAP.get(key)).read(s.machine, v, key, warnings);
            } else if (DROPPED.contains(key)) {
                dropped.add(key);
            } else if (!SPECIAL.contains(key)) {
                warnings.add("Unbekannter Eintrag „" + key + "“ wird ignoriert.");
            }
        }
        fill(p, s, warnings);
        stitchLength(p, s, warnings);
        outline(p, s, warnings);
        minArea(p, s, warnings);
        hoop(p, s);
        if (s.backgroundRgb != null && p.containsKey("farben.hintergrundfarbe")) {
            warnings.add("Feste Hintergrundfarbe " + Schema.hex(s.backgroundRgb) + " aus dem alten Profil übernommen "
                    + "— für andere Bilder wieder auf „automatisch“ stellen.");
        }
        if (p.containsKey("stiche.vernaehen") && !s.machine.ties) {
            warnings.add("Vernähen war im alten Profil aus — ohne Vernähen kann sich der Faden an Anfang "
                    + "und Ende lösen.");
        }
        if (!dropped.isEmpty()) {
            warnings.add("Nicht übernommen, weil die neue Planung dafür kein Gegenstück hat: "
                    + String.join(", ", dropped) + ".");
        }
        return s;
    }

    private static void fill(Properties p, Settings s, List<String> warnings) {
        String v = p.getProperty("fuellung.muster");
        if (v == null) {
            return;
        }
        FillType t = HATCH.get(v.strip().toLowerCase(Locale.ROOT));
        if (t == null) {
            warnings.add("„fuellung.muster“: unbekanntes Muster „" + v.strip() + "“ — Stichart bleibt „"
                    + s.style.fill.label + "“.");
        } else {
            s.style.fill = t;
        }
    }

    /**
     * Die alte Stichlänge galt für Füllung und Laufstich zugleich; hier höchstens so lang, wie
     * die Maschine in einem Stich fährt.
     */
    private static void stitchLength(Properties p, Settings s, List<String> warnings) {
        String v = p.getProperty("stiche.laengeMm");
        if (v == null) {
            return;
        }
        LayerStyle st = s.style;
        Schema.field(Schema.STYLE, "stitchMm").read(st, v.strip(), "stiche.laengeMm", warnings);
        double max = s.machine.maxStepMm();
        if (st.stitchMm > max) {
            warnings.add("„stiche.laengeMm“: " + Schema.fmt(st.stitchMm, "mm") + " ist länger als der größte Stich der "
                    + "Maschine, verwendet wird " + Schema.fmt(max, "mm") + ".");
            st.stitchMm = max;
        }
        if (st.fill == FillType.CENTERLINE) {
            st.runStitchMm = Math.max(0.8, Math.min(Math.min(5, max), st.stitchMm));
        }
    }

    /** Längs laufende Kontur → Laufstich, quer gestellte oder Satin → Satinrand. */
    private static void outline(Properties p, Settings s, List<String> warnings) {
        String on = p.getProperty("kontur.an");
        if (on == null) {
            return;
        }
        if (!on.strip().equalsIgnoreCase("true")) {
            s.style.outline = OutlineType.NONE;
            return;
        }
        String style = p.getProperty("kontur.stil", "tangent").strip().toLowerCase(Locale.ROOT);
        switch (style) {
            case "perpendicular", "satin" -> {
                s.style.outline = OutlineType.SATIN;
                String w = p.getProperty("kontur.staerkeMm");
                if (w != null) {
                    Schema.field(Schema.STYLE, "outlineWidthMm").read(s.style, w.strip(), "kontur.staerkeMm", warnings);
                }
            }
            case "tangent" -> s.style.outline = OutlineType.RUN;
            default -> {
                warnings.add("„kontur.stil“: unbekannter Stil „" + style + "“ — als Laufstich übernommen.");
                s.style.outline = OutlineType.RUN;
            }
        }
    }

    private static void minArea(Properties p, Settings s, List<String> warnings) {
        String v = p.getProperty("aufraeumen.minFleckPx");
        if (v == null) {
            return;
        }
        Object area;
        try {
            area = Double.parseDouble(v.strip().replace(',', '.')) / OLD_PX_PER_MM2;
        } catch (NumberFormatException e) {
            area = v;
        }
        Schema.field(Schema.SETTINGS, "minAreaMm2").read(s, area, "aufraeumen.minFleckPx", warnings);
    }

    /** Das alte Profil kannte nur Maße; ein passender eingebauter Rahmen liefert Name und Ecken. */
    private static void hoop(Properties p, Settings s) {
        if (!p.containsKey("rahmen.breiteMm") && !p.containsKey("rahmen.hoeheMm")) {
            return;
        }
        Machine m = s.machine;
        Hoop h = Hoops.matchSize(m.hoopWidthMm, m.hoopHeightMm);
        m.hoopName = h == null ? Hoops.CUSTOM : h.name();
        m.hoopCornerMm = h == null ? 0 : h.cornerMm();
    }
}
