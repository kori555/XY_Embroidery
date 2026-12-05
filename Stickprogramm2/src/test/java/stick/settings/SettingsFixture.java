package stick.settings;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Testhilfen: Einstellungen mit lauter geänderten Werten und ein feldweiser Vergleich. */
final class SettingsFixture {

    private SettingsFixture() {
    }

    /** Jedes Feld weicht von der Voreinstellung ab und ist trotzdem gültig. */
    static Settings allChanged() {
        Settings s = new Settings();
        s.widthMm = 123.4;
        s.heightMm = 56.7;
        s.keepAspect = false;
        s.trimBorder = false;
        s.fit = FitMode.COVER;
        s.colorMode = ColorMode.MULTI;
        s.colorCount = 7;
        s.autoThreshold = false;
        s.threshold = 99;
        s.invert = true;
        s.removeBackground = false;
        s.backgroundRgb = 0x12AB34;
        s.backgroundTolerance = 33.3;
        s.minAreaMm2 = 1.25;
        s.minWidthMm = 0.45;
        s.overlapMm = 0.55;
        Machine m = s.machine;
        m.spm = 750;
        m.safety = 0.9;
        m.travelStepMm = 1.7;
        m.minStitchMm = 0.35;
        m.ties = false;
        m.tieMm = 0.9;
        m.maxBridgeMm = 12.5;
        m.maxStitchMm = 2.5;
        m.hoopName = "r3";
        m.hoopWidthMm = 130;
        m.hoopHeightMm = 80;
        m.hoopCornerMm = 2.5;
        s.style = changedStyle(FillType.WAVE);
        LayerOverride a = new LayerOverride();
        a.rgb = 0xFF0000;
        a.enabled = false;
        a.order = 2;
        a.threadRgb = 0x00FF00;
        a.name = "Madeira 1147 „rot“";
        a.style = changedStyle(FillType.SATIN);
        a.style.seed = -42;
        LayerOverride b = new LayerOverride();
        b.rgb = 0x0000FF;
        s.layers.add(a);
        s.layers.add(b);
        return s;
    }

    static LayerStyle changedStyle(FillType fill) {
        LayerStyle st = new LayerStyle();
        st.fill = fill;
        st.angleDeg = -30.5;
        st.angle2Deg = 60.25;
        st.spacingMm = 0.37;
        st.stitchMm = 2.7;
        st.stagger = 5;
        st.pullCompMm = 0.33;
        st.waveAmpMm = 2.2;
        st.waveLengthMm = 7.5;
        st.noiseScaleMm = 15.5;
        st.noiseAmpMm = 1.1;
        st.seed = 1234567890123L;
        st.underlay = UnderlayType.BOTH;
        st.underlayInsetMm = 0.7;
        st.underlaySpacingMm = 2.5;
        st.underlayAngleOffsetDeg = 45;
        st.outline = OutlineType.TRIPLE;
        st.outlineWidthMm = 2.25;
        st.runStitchMm = 2.4;
        st.runRepeats = 3;
        st.satinSpacingMm = 0.45;
        st.centerlineMaxWidthMm = 1.5;
        st.satinMaxWidthMm = 4.5;
        return st;
    }

    /** Öffentliche Instanzfelder einer Klasse — dieselben, die JSON abdecken muss. */
    static List<String> fieldNames(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Field f : type.getFields()) {
            if (!Modifier.isStatic(f.getModifiers())) {
                names.add(f.getName());
            }
        }
        return names;
    }

    /** Felder, in denen sich a und b unterscheiden (rekursiv, mit Pfad); leer = gleich. */
    static List<String> differences(Object a, Object b) {
        List<String> out = new ArrayList<>();
        compare(a, b, "", out);
        return out;
    }

    private static void compare(Object a, Object b, String path, List<String> out) {
        if (a == null || b == null) {
            if (a != b) {
                out.add(path);
            }
            return;
        }
        if (a instanceof List<?> la && b instanceof List<?> lb) {
            if (la.size() != lb.size()) {
                out.add(path + ".size");
                return;
            }
            for (int i = 0; i < la.size(); i++) {
                compare(la.get(i), lb.get(i), path + "[" + i + "]", out);
            }
            return;
        }
        if (!a.getClass().getName().startsWith("stick.settings.") || a.getClass().isEnum()) {
            if (!Objects.equals(a, b)) {
                out.add(path + " (" + a + " ≠ " + b + ")");
            }
            return;
        }
        try {
            for (Field f : a.getClass().getFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    compare(f.get(a), f.get(b), path + "." + f.getName(), out);
                }
            }
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    static Path tempDir() throws IOException {
        return Files.createTempDirectory("stick-settings-test");
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
