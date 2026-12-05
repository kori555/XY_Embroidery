package stick.settings;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.ObjDoubleConsumer;
import java.util.function.ObjLongConsumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToLongFunction;

/**
 * Tabelle aller Einstellungsfelder: JSON-Schlüssel, deutscher Name, Einheit, Grenzen, Zugriff.
 *
 * <p>JSON-Ausgabe, tolerantes Laden (Klemmen + Warnung), {@link Settings#validate()} und der
 * Import alter Profile lesen dieselbe Tabelle — Schlüssel, Grenzen und Meldungstexte
 * können so nicht auseinanderlaufen. Die Reihenfolge der Tabelle ist die Reihenfolge in
 * den gespeicherten Dateien.</p>
 */
final class Schema {

    private static final String MM = "mm";
    /** Winkel dürfen eine volle Drehung in beide Richtungen haben; mehr ist sicher ein Tippfehler. */
    private static final double ANGLE = 360;
    private static final int MAX_TEXT = 80;
    /** Kleinster Wert für „Längster Stich“ (außer 0 = automatisch). */
    static final double MIN_MAX_STITCH_MM = 1.0;

    private Schema() {
    }

    // ------------------------------------------------------------- Tabellen

    static final List<Field<Settings>> SETTINGS = List.of(
            num("widthMm", "Breite", MM, Settings.MIN_MM, Settings.MAX_MM, s -> s.widthMm, (s, v) -> s.widthMm = v),
            num("heightMm", "Höhe", MM, Settings.MIN_MM, Settings.MAX_MM, s -> s.heightMm, (s, v) -> s.heightMm = v),
            bool("keepAspect", "Seitenverhältnis halten", s -> s.keepAspect, (s, v) -> s.keepAspect = v),
            bool("trimBorder", "Leeren Rand abschneiden", s -> s.trimBorder, (s, v) -> s.trimBorder = v),
            choice("fit", "Einpassung", FitMode.values(), m -> m.key, s -> s.fit, (s, v) -> s.fit = v),
            choice("colorMode", "Farbmodus", ColorMode.values(), m -> m.key,
                    s -> s.colorMode, (s, v) -> s.colorMode = v),
            integer("colorCount", "Farbanzahl", "", 2, 12, s -> s.colorCount, (s, v) -> s.colorCount = (int) v),
            bool("autoThreshold", "Schwelle automatisch", s -> s.autoThreshold, (s, v) -> s.autoThreshold = v),
            integer("threshold", "Schwelle", "", 0, 255, s -> s.threshold, (s, v) -> s.threshold = (int) v),
            bool("invert", "Hell statt dunkel sticken", s -> s.invert, (s, v) -> s.invert = v),
            bool("removeBackground", "Hintergrund entfernen",
                    s -> s.removeBackground, (s, v) -> s.removeBackground = v),
            color("backgroundRgb", "Hintergrundfarbe", true, s -> s.backgroundRgb, (s, v) -> s.backgroundRgb = v),
            num("backgroundTolerance", "Hintergrundtoleranz", "ΔE", 0, 100,
                    s -> s.backgroundTolerance, (s, v) -> s.backgroundTolerance = v),
            num("minAreaMm2", "Kleinste Fläche", "mm²", 0, 50, s -> s.minAreaMm2, (s, v) -> s.minAreaMm2 = v),
            num("minWidthMm", "Schmalster Saum", MM, 0, 2, s -> s.minWidthMm, (s, v) -> s.minWidthMm = v),
            num("overlapMm", "Überlappung", MM, 0, 2, s -> s.overlapMm, (s, v) -> s.overlapMm = v));

    static final List<Field<Machine>> MACHINE = List.of(
            integer("spm", "Stichgeschwindigkeit", "Stiche/min", 100, 1500, m -> m.spm, (m, v) -> m.spm = (int) v),
            num("safety", "Sicherheitsanteil", "", 0.5, 1, m -> m.safety, (m, v) -> m.safety = v),
            num("travelStepMm", "Stichlänge der Verbindungen", MM, 0.5, 3.5,
                    m -> m.travelStepMm, (m, v) -> m.travelStepMm = v),
            num("minStitchMm", "Kürzester Stich", MM, 0.1, 1, m -> m.minStitchMm, (m, v) -> m.minStitchMm = v),
            bool("ties", "Vernähen", m -> m.ties, (m, v) -> m.ties = v),
            num("tieMm", "Länge der Vernähstiche", MM, 0.3, 2, m -> m.tieMm, (m, v) -> m.tieMm = v),
            num("maxBridgeMm", "Längste sichtbare Brücke", MM, 0, 200, m -> m.maxBridgeMm, (m, v) -> m.maxBridgeMm = v),
            num("maxStitchMm", "Längster Stich", MM, 0, 12, m -> m.maxStitchMm, (m, v) -> m.maxStitchMm = v),
            text("hoopName", "Rahmen", m -> m.hoopName, (m, v) -> m.hoopName = v),
            num("hoopWidthMm", "Rahmenbreite", MM, 20, 1000, m -> m.hoopWidthMm, (m, v) -> m.hoopWidthMm = v),
            num("hoopHeightMm", "Rahmenhöhe", MM, 20, 1000, m -> m.hoopHeightMm, (m, v) -> m.hoopHeightMm = v),
            num("hoopCornerMm", "Eckenradius des Rahmens", MM, 0, 500,
                    m -> m.hoopCornerMm, (m, v) -> m.hoopCornerMm = v));

    static final List<Field<LayerStyle>> STYLE = List.of(
            choice("fill", "Stichart", FillType.values(), t -> t.key, s -> s.fill, (s, v) -> s.fill = v),
            num("angleDeg", "Winkel", "°", -ANGLE, ANGLE, s -> s.angleDeg, (s, v) -> s.angleDeg = v),
            num("angle2Deg", "Zweiter Winkel", "°", -ANGLE, ANGLE, s -> s.angle2Deg, (s, v) -> s.angle2Deg = v),
            num("spacingMm", "Reihenabstand", MM, 0.15, 5, s -> s.spacingMm, (s, v) -> s.spacingMm = v),
            num("stitchMm", "Stichlänge", MM, 0.8, 12, s -> s.stitchMm, (s, v) -> s.stitchMm = v),
            integer("stagger", "Versatz der Einstiche", "Reihen", 1, 8, s -> s.stagger, (s, v) -> s.stagger = (int) v),
            num("pullCompMm", "Zugausgleich", MM, 0, 1, s -> s.pullCompMm, (s, v) -> s.pullCompMm = v),
            num("waveAmpMm", "Wellenausschlag", MM, 0, 10, s -> s.waveAmpMm, (s, v) -> s.waveAmpMm = v),
            num("waveLengthMm", "Wellenlänge", MM, 1, 100, s -> s.waveLengthMm, (s, v) -> s.waveLengthMm = v),
            num("noiseScaleMm", "Strukturgröße", MM, 1, 100, s -> s.noiseScaleMm, (s, v) -> s.noiseScaleMm = v),
            num("noiseAmpMm", "Stärke der Verbiegung", MM, 0, 10, s -> s.noiseAmpMm, (s, v) -> s.noiseAmpMm = v),
            integer("seed", "Startwert", "", Long.MIN_VALUE, Long.MAX_VALUE, s -> s.seed, (s, v) -> s.seed = v),
            choice("underlay", "Unterlage", UnderlayType.values(), t -> t.key,
                    s -> s.underlay, (s, v) -> s.underlay = v),
            num("underlayInsetMm", "Einzug der Unterlage", MM, 0, 3,
                    s -> s.underlayInsetMm, (s, v) -> s.underlayInsetMm = v),
            num("underlaySpacingMm", "Reihenabstand der Unterlage", MM, 0.8, 10,
                    s -> s.underlaySpacingMm, (s, v) -> s.underlaySpacingMm = v),
            num("underlayAngleOffsetDeg", "Winkel der Unterlage", "°", -ANGLE, ANGLE,
                    s -> s.underlayAngleOffsetDeg, (s, v) -> s.underlayAngleOffsetDeg = v),
            choice("outline", "Rand", OutlineType.values(), t -> t.key, s -> s.outline, (s, v) -> s.outline = v),
            num("outlineWidthMm", "Breite des Satinrands", MM, 0.5, 6,
                    s -> s.outlineWidthMm, (s, v) -> s.outlineWidthMm = v),
            num("runStitchMm", "Laufstichlänge", MM, 0.8, 5, s -> s.runStitchMm, (s, v) -> s.runStitchMm = v),
            odd("runRepeats", "Laufstich-Wiederholungen", 1, 5, s -> s.runRepeats, (s, v) -> s.runRepeats = (int) v),
            num("satinSpacingMm", "Abstand der Satinstiche", MM, 0.2, 1.5,
                    s -> s.satinSpacingMm, (s, v) -> s.satinSpacingMm = v),
            num("centerlineMaxWidthMm", "Automatik: Mittellinie bis Breite", MM, 0, 5,
                    s -> s.centerlineMaxWidthMm, (s, v) -> s.centerlineMaxWidthMm = v),
            num("satinMaxWidthMm", "Automatik: Satin bis Breite", MM, 0, 12,
                    s -> s.satinMaxWidthMm, (s, v) -> s.satinMaxWidthMm = v));

    /** Felder einer Ebenen-Abweichung außer {@code rgb} (Schlüssel) und {@code style} (verschachtelt). */
    static final List<Field<LayerOverride>> OVERRIDE = List.of(
            bool("enabled", "Sticken", o -> o.enabled, (o, v) -> o.enabled = v),
            integer("order", "Position in der Reihenfolge", "", -1, 999, o -> o.order, (o, v) -> o.order = (int) v),
            color("threadRgb", "Garnfarbe", true,
                    o -> o.threadRgb < 0 ? null : o.threadRgb, (o, v) -> o.threadRgb = v == null ? -1 : v),
            text("name", "Name", o -> o.name, (o, v) -> o.name = v));

    // ------------------------------------------------------------- Prüfung

    /** Fehler, die eine Umwandlung verhindern; leer = in Ordnung. */
    static List<String> validate(Settings s) {
        List<String> e = new ArrayList<>();
        check(SETTINGS, s, "", e);
        if (s.machine == null) {
            e.add("Die Maschinendaten fehlen.");
        } else {
            Machine m = s.machine;
            check(MACHINE, m, "Maschine: ", e);
            if (m.maxStitchMm > 0 && m.maxStitchMm < MIN_MAX_STITCH_MM) {
                e.add("Maschine: Längster Stich muss 0 (automatisch) oder mindestens "
                        + fmt(MIN_MAX_STITCH_MM, MM) + " sein.");
            }
            double half = Math.min(m.hoopWidthMm, m.hoopHeightMm) / 2;
            if (m.hoopCornerMm > half) {
                e.add("Maschine: Der Eckenradius des Rahmens (" + fmt(m.hoopCornerMm, MM)
                        + ") darf höchstens die halbe kürzere Rahmenseite sein (" + fmt(half, MM) + ").");
            }
        }
        if (s.style == null) {
            e.add("Der Standardstil fehlt.");
        } else {
            check(STYLE, s.style, "Stil: ", e);
        }
        if (s.layers == null) {
            e.add("Die Liste der Ebenen fehlt.");
            return e;
        }
        Set<Integer> seen = new HashSet<>();
        for (LayerOverride o : s.layers) {
            if (o == null) {
                e.add("Die Liste der Ebenen enthält einen leeren Eintrag.");
                continue;
            }
            String prefix = "Ebene " + hex(o.rgb) + ": ";
            if (o.rgb < 0 || o.rgb > 0xFFFFFF) {
                e.add(prefix + "Die Analysefarbe muss eine Farbe #RRGGBB sein.");
            }
            if (!seen.add(o.rgb & 0xFFFFFF)) {
                e.add(prefix + "Die Farbe ist mehrfach eingetragen — nur der erste Eintrag wirkt.");
            }
            check(OVERRIDE, o, prefix, e);
            if (o.style != null) {
                check(STYLE, o.style, prefix, e);
            }
        }
        return e;
    }

    /** Hinweise, die nichts verhindern: Werte, die die Maschine nur geteilt oder gekürzt nähen kann. */
    static List<String> hints(Settings s) {
        List<String> h = new ArrayList<>();
        Machine m = s.machine;
        if (m == null) {
            return h;
        }
        double max = m.maxStepMm();
        String limit = fmt(max, MM) + (m.stitchLimitSet() ? " laut „Längster Stich“" : " bei " + m.spm + " Stichen/min");
        if (m.travelStepMm > max) {
            h.add("Verbindungen werden mit höchstens " + limit + " genäht statt mit "
                    + fmt(m.travelStepMm, MM) + ".");
        }
        styleHints(s.style, "", max, limit, h);
        if (s.layers != null) {
            for (LayerOverride o : s.layers) {
                if (o != null) {
                    styleHints(o.style, "Ebene " + hex(o.rgb) + ": ", max, limit, h);
                }
            }
        }
        return h;
    }

    private static void styleHints(LayerStyle st, String prefix, double max, String limit, List<String> h) {
        if (st == null) {
            return;
        }
        if (st.stitchMm > max) {
            h.add(prefix + "Die Stichlänge " + fmt(st.stitchMm, MM) + " ist länger als der größte Stich der Maschine ("
                    + limit + ") — längere Stiche werden geteilt.");
        }
        if (st.runStitchMm > max) {
            h.add(prefix + "Die Laufstichlänge " + fmt(st.runStitchMm, MM) + " ist länger als der größte Stich "
                    + "der Maschine (" + limit + ") — längere Stiche werden geteilt.");
        }
    }

    private static <T> void check(List<Field<T>> fields, T o, String prefix, List<String> errors) {
        for (Field<T> f : fields) {
            f.check(o, prefix, errors);
        }
    }

    // ------------------------------------------------------ JSON-Hilfen

    static <T> void write(List<Field<T>> fields, T o, Map<String, Object> out) {
        for (Field<T> f : fields) {
            out.put(f.key, f.write(o));
        }
    }

    /** Übernimmt die vorhandenen Schlüssel; fehlende behalten den bisherigen Wert. */
    static <T> void read(List<Field<T>> fields, Map<?, ?> json, T target, String prefix, List<String> warnings) {
        for (Field<T> f : fields) {
            if (json.containsKey(f.key)) {
                f.read(target, json.get(f.key), prefix + f.key, warnings);
            }
        }
    }

    static <T> Field<T> field(List<Field<T>> fields, String key) {
        for (Field<T> f : fields) {
            if (f.key.equals(key)) {
                return f;
            }
        }
        throw new IllegalArgumentException(key);
    }

    static Set<String> keys(List<? extends Field<?>> fields, String... extra) {
        Set<String> k = new LinkedHashSet<>();
        for (Field<?> f : fields) {
            k.add(f.key);
        }
        k.addAll(List.of(extra));
        return k;
    }

    static void warnUnknown(Map<?, ?> json, Set<String> known, String prefix, List<String> warnings) {
        for (Object k : json.keySet()) {
            if (!known.contains(String.valueOf(k))) {
                warnings.add("Unbekannte Einstellung „" + prefix + k + "“ wird ignoriert.");
            }
        }
    }

    // --------------------------------------------------------------- Farben

    static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    /** „#RRGGBB“, „RRGGBB“, „#RGB“ oder eine Zahl 0…0xFFFFFF; sonst {@code null}. */
    static Integer parseColor(Object v) {
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return d == Math.rint(d) && d >= 0 && d <= 0xFFFFFF ? (int) d : null;
        }
        if (!(v instanceof String str)) {
            return null;
        }
        String t = str.strip();
        if (t.startsWith("#")) {
            t = t.substring(1);
        }
        if (t.length() == 3) {
            t = "" + t.charAt(0) + t.charAt(0) + t.charAt(1) + t.charAt(1) + t.charAt(2) + t.charAt(2);
        }
        if (t.length() != 6) {
            return null;
        }
        int rgb = 0;
        for (int i = 0; i < 6; i++) {
            int d = Character.digit(t.charAt(i), 16);
            if (d < 0) {
                return null;
            }
            rgb = rgb * 16 + d;
        }
        return rgb;
    }

    // -------------------------------------------------------------- Texte

    /** Zahl deutsch mit Komma und höchstens drei Nachkommastellen, optional mit Einheit. */
    static String fmt(double v, String unit) {
        if (Double.isNaN(v)) {
            return "keine Zahl";
        }
        if (Double.isInfinite(v)) {
            return v > 0 ? "unendlich" : "minus unendlich";
        }
        String t;
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            t = Long.toString((long) v);
        } else {
            t = BigDecimal.valueOf(v).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                    .replace('.', ',');
        }
        return withUnit(t, unit);
    }

    private static String withUnit(String t, String unit) {
        if (unit.isEmpty()) {
            return t;
        }
        return unit.equals("°") ? t + unit : t + " " + unit;
    }

    private static String describe(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof String s) {
            return "„" + (s.length() > 40 ? s.substring(0, 40) + "…" : s) + "“";
        }
        if (v instanceof Map) {
            return "ein Objekt";
        }
        if (v instanceof List) {
            return "eine Liste";
        }
        return String.valueOf(v);
    }

    // ----------------------------------------------------------- Feldarten

    /** Ein Feld eines Objekts vom Typ T. */
    abstract static class Field<T> {
        final String key;
        final String label;

        Field(String key, String label) {
            this.key = key;
            this.label = label;
        }

        abstract Object write(T o);

        /** Übernimmt einen JSON-Wert; Unpassendes wird geklemmt (mit Warnung) oder ignoriert (mit Warnung). */
        abstract void read(T o, Object v, String path, List<String> warnings);

        /** Hängt eine Fehlermeldung an, wenn der Wert ungültig ist; Wahrheitswerte sind es nie. */
        void check(T o, String prefix, List<String> errors) {
        }

        final void wrongType(String path, String expected, Object v, List<String> warnings) {
            warnings.add("„" + path + "“ (" + label + "): " + expected + " erwartet, gefunden " + describe(v)
                    + " — wird ignoriert.");
        }

        final void adjusted(String path, String was, String now, String why, List<String> warnings) {
            warnings.add("„" + path + "“ (" + label + "): " + was + " " + why + ", verwendet wird " + now + ".");
        }
    }

    private static <T> Field<T> num(String key, String label, String unit, double min, double max,
                                    ToDoubleFunction<T> get, ObjDoubleConsumer<T> set) {
        return new Num<>(key, label, unit, min, max, get, set);
    }

    private static <T> Field<T> integer(String key, String label, String unit, long min, long max,
                                        ToLongFunction<T> get, ObjLongConsumer<T> set) {
        return new Int<>(key, label, unit, min, max, false, get, set);
    }

    private static <T> Field<T> odd(String key, String label, long min, long max,
                                    ToLongFunction<T> get, ObjLongConsumer<T> set) {
        return new Int<>(key, label, "", min, max, true, get, set);
    }

    private static <T> Field<T> bool(String key, String label, Predicate<T> get, BiConsumer<T, Boolean> set) {
        return new Bool<>(key, label, get, set);
    }

    private static <T, E extends Enum<E>> Field<T> choice(String key, String label, E[] values,
                                                          Function<E, String> keyOf,
                                                          Function<T, E> get, BiConsumer<T, E> set) {
        return new Choice<>(key, label, values, keyOf, get, set);
    }

    private static <T> Field<T> color(String key, String label, boolean autoAllowed,
                                      Function<T, Integer> get, BiConsumer<T, Integer> set) {
        return new Color<>(key, label, autoAllowed, get, set);
    }

    private static <T> Field<T> text(String key, String label, Function<T, String> get, BiConsumer<T, String> set) {
        return new Text<>(key, label, get, set);
    }

    /** Zahl aus JSON; Texte wie „2,5“ werden toleriert (Formularfelder, alte Profile). */
    private static Double toDouble(Object v) {
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : null;
        }
        if (v instanceof String s) {
            try {
                double d = Double.parseDouble(s.strip().replace(',', '.'));
                return Double.isFinite(d) ? d : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static final class Num<T> extends Field<T> {
        private final String unit;
        private final double min;
        private final double max;
        private final ToDoubleFunction<T> get;
        private final ObjDoubleConsumer<T> set;

        Num(String key, String label, String unit, double min, double max,
            ToDoubleFunction<T> get, ObjDoubleConsumer<T> set) {
            super(key, label);
            this.unit = unit;
            this.min = min;
            this.max = max;
            this.get = get;
            this.set = set;
        }

        @Override
        Object write(T o) {
            return get.applyAsDouble(o);
        }

        @Override
        void read(T o, Object v, String path, List<String> warnings) {
            Double d = toDouble(v);
            if (d == null) {
                wrongType(path, "Zahl", v, warnings);
                return;
            }
            double c = Math.max(min, Math.min(max, d));
            if (c != d) {
                adjusted(path, fmt(d, unit), fmt(c, unit), "liegt außerhalb von " + range(), warnings);
            }
            set.accept(o, c);
        }

        @Override
        void check(T o, String prefix, List<String> errors) {
            double d = get.applyAsDouble(o);
            if (!(d >= min && d <= max)) {
                errors.add(prefix + label + " muss zwischen " + fmt(min, "") + " und " + fmt(max, unit)
                        + " liegen (ist " + fmt(d, unit) + ").");
            }
        }

        private String range() {
            return fmt(min, "") + "–" + fmt(max, unit);
        }
    }

    private static final class Int<T> extends Field<T> {
        private final String unit;
        private final long min;
        private final long max;
        /** Nur ungerade Werte (Laufstich vor–zurück–vor endet am anderen Ende). */
        private final boolean odd;
        private final ToLongFunction<T> get;
        private final ObjLongConsumer<T> set;

        Int(String key, String label, String unit, long min, long max, boolean odd,
            ToLongFunction<T> get, ObjLongConsumer<T> set) {
            super(key, label);
            this.unit = unit;
            this.min = min;
            this.max = max;
            this.odd = odd;
            this.get = get;
            this.set = set;
        }

        @Override
        Object write(T o) {
            return get.applyAsLong(o);
        }

        @Override
        void read(T o, Object v, String path, List<String> warnings) {
            long r;
            if (v instanceof Long || v instanceof Integer) {
                r = ((Number) v).longValue();
            } else {
                Double d = toDouble(v);
                if (d == null) {
                    wrongType(path, "ganze Zahl", v, warnings);
                    return;
                }
                r = Math.round(d);
                if (d != Math.rint(d)) {
                    adjusted(path, fmt(d, unit), withUnit(Long.toString(r), unit), "ist keine ganze Zahl", warnings);
                }
            }
            long c = Math.max(min, Math.min(max, r));
            if (odd && c % 2 == 0) {
                c = c + 1 <= max ? c + 1 : c - 1;
            }
            if (c != r) {
                adjusted(path, withUnit(Long.toString(r), unit), withUnit(Long.toString(c), unit),
                        odd ? "ist nicht erlaubt (" + allowed() + ")" : "liegt außerhalb von " + min + "–" + max,
                        warnings);
            }
            set.accept(o, c);
        }

        @Override
        void check(T o, String prefix, List<String> errors) {
            long v = get.applyAsLong(o);
            if (v < min || v > max || (odd && v % 2 == 0)) {
                String ok = odd ? allowed() : "zwischen " + min + " und " + withUnit(Long.toString(max), unit);
                errors.add(prefix + label + " muss " + ok + " sein (ist " + withUnit(Long.toString(v), unit) + ").");
            }
        }

        private String allowed() {
            StringBuilder sb = new StringBuilder();
            for (long v = min; v <= max; v += 2) {
                sb.append(sb.isEmpty() ? "" : v + 2 > max ? " oder " : ", ").append(v);
            }
            return sb.toString();
        }
    }

    private static final class Bool<T> extends Field<T> {
        private final Predicate<T> get;
        private final BiConsumer<T, Boolean> set;

        Bool(String key, String label, Predicate<T> get, BiConsumer<T, Boolean> set) {
            super(key, label);
            this.get = get;
            this.set = set;
        }

        @Override
        Object write(T o) {
            return get.test(o);
        }

        @Override
        void read(T o, Object v, String path, List<String> warnings) {
            if (v instanceof Boolean b) {
                set.accept(o, b);
            } else if (v instanceof String s && (s.strip().equalsIgnoreCase("true")
                    || s.strip().equalsIgnoreCase("false"))) {
                set.accept(o, s.strip().equalsIgnoreCase("true"));
            } else {
                wrongType(path, "true oder false", v, warnings);
            }
        }
    }

    private static final class Choice<T, E extends Enum<E>> extends Field<T> {
        private final E[] values;
        private final Function<E, String> keyOf;
        private final Function<T, E> get;
        private final BiConsumer<T, E> set;

        Choice(String key, String label, E[] values, Function<E, String> keyOf,
               Function<T, E> get, BiConsumer<T, E> set) {
            super(key, label);
            this.values = values;
            this.keyOf = keyOf;
            this.get = get;
            this.set = set;
        }

        @Override
        Object write(T o) {
            E e = get.apply(o);
            return e == null ? null : keyOf.apply(e);
        }

        @Override
        void read(T o, Object v, String path, List<String> warnings) {
            if (v instanceof String s) {
                String t = s.strip();
                for (E e : values) {
                    if (keyOf.apply(e).equalsIgnoreCase(t) || e.name().equalsIgnoreCase(t)) {
                        set.accept(o, e);
                        return;
                    }
                }
            }
            StringBuilder keys = new StringBuilder();
            for (E e : values) {
                keys.append(keys.isEmpty() ? "" : ", ").append(keyOf.apply(e));
            }
            wrongType(path, "einer von " + keys, v, warnings);
        }

        @Override
        void check(T o, String prefix, List<String> errors) {
            if (get.apply(o) == null) {
                errors.add(prefix + label + " fehlt.");
            }
        }
    }

    private static final class Color<T> extends Field<T> {
        /** {@code null}/„auto“ erlaubt: Farbe wird aus dem Bild bestimmt. */
        private final boolean autoAllowed;
        private final Function<T, Integer> get;
        private final BiConsumer<T, Integer> set;

        Color(String key, String label, boolean autoAllowed, Function<T, Integer> get, BiConsumer<T, Integer> set) {
            super(key, label);
            this.autoAllowed = autoAllowed;
            this.get = get;
            this.set = set;
        }

        @Override
        Object write(T o) {
            Integer c = get.apply(o);
            return c == null ? "auto" : hex(c);
        }

        @Override
        void read(T o, Object v, String path, List<String> warnings) {
            if (autoAllowed && (v == null || (v instanceof String s && s.strip().equalsIgnoreCase("auto")))) {
                set.accept(o, null);
                return;
            }
            Integer c = parseColor(v);
            if (c == null) {
                wrongType(path, autoAllowed ? "Farbe #RRGGBB oder „auto“" : "Farbe #RRGGBB", v, warnings);
            } else {
                set.accept(o, c);
            }
        }

        @Override
        void check(T o, String prefix, List<String> errors) {
            Integer c = get.apply(o);
            if (c == null ? !autoAllowed : c < 0 || c > 0xFFFFFF) {
                errors.add(prefix + label + " muss eine Farbe #RRGGBB sein.");
            }
        }
    }

    private static final class Text<T> extends Field<T> {
        private final Function<T, String> get;
        private final BiConsumer<T, String> set;

        Text(String key, String label, Function<T, String> get, BiConsumer<T, String> set) {
            super(key, label);
            this.get = get;
            this.set = set;
        }

        @Override
        Object write(T o) {
            return get.apply(o);
        }

        @Override
        void read(T o, Object v, String path, List<String> warnings) {
            if (!(v instanceof String s)) {
                wrongType(path, "Text", v, warnings);
                return;
            }
            if (s.length() > MAX_TEXT) {
                warnings.add("„" + path + "“ (" + label + "): länger als " + MAX_TEXT
                        + " Zeichen, verwendet werden die ersten " + MAX_TEXT + ".");
                s = s.substring(0, MAX_TEXT);
            }
            set.accept(o, s);
        }

        @Override
        void check(T o, String prefix, List<String> errors) {
            String s = get.apply(o);
            if (s == null) {
                errors.add(prefix + label + " fehlt.");
            } else if (s.length() > MAX_TEXT) {
                errors.add(prefix + label + " ist zu lang (höchstens " + MAX_TEXT + " Zeichen).");
            }
        }
    }
}
