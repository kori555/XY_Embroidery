package stick.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import stick.testkit.Check;
import stick.util.Json;

public class ProfilesTest {

    private static final List<String> BUILT_IN =
            List.of("Strichzeichnung", "Logo / Flächen", "Aufnäher mit Satinrand", "Fotomotiv grob");

    public ProfilesTest() {
    }

    public void testBuiltInsListedAndValid() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            List<Profiles.Info> list = p.list();
            Check.equal(BUILT_IN, list.stream().map(Profiles.Info::name).toList(), "eingebaute Vorlagen");
            Check.isTrue(list.stream().allMatch(Profiles.Info::builtIn), "als eingebaut markiert");
            Check.isFalse(Files.exists(p.directory()), "Liste legt keinen Ordner an");
            Settings base = SettingsFixture.allChanged();
            for (String name : BUILT_IN) {
                List<String> w = new ArrayList<>();
                Settings s = p.load(name, base, w);
                Check.equal(List.of(), w, "keine Warnungen bei " + name);
                Check.equal(List.of(), s.validate(), "Vorlage gültig: " + name);
                Check.equal(List.of(), SettingsFixture.differences(base.machine, s.machine), "Maschine bleibt bei " + name);
                Check.near(base.widthMm, s.widthMm, 0, "Größe bleibt bei " + name);
                Check.equal(base.backgroundRgb, s.backgroundRgb, "Hintergrund bleibt bei " + name);
                Check.equal(2, s.layers.size(), "Ebenen bleiben bei " + name);
            }
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testBuiltInValues() throws IOException {
        Profiles p = new Profiles(Path.of("gibt-es-nicht"));
        Settings base = SettingsFixture.allChanged();
        List<String> w = new ArrayList<>();
        Settings line = p.load("Strichzeichnung", base, w);
        Check.equal(ColorMode.MONO, line.colorMode, "Strich: einfarbig");
        Check.equal(FillType.CENTERLINE, line.style.fill, "Strich: Mittellinie");
        Check.near(2.0, line.style.runStitchMm, 0, "Strich: Laufstich 2 mm");
        Check.equal(1, line.style.runRepeats, "Strich: einfach");
        Check.near(0.4, line.style.spacingMm, 0, "Strich: übriger Stil auf Voreinstellung");
        Settings logo = p.load("logo / flächen", base, w);
        Check.equal(ColorMode.AUTO, logo.colorMode, "Logo: automatisch");
        Check.equal(FillType.TATAMI, logo.style.fill, "Logo: Tatami");
        Check.near(45, logo.style.angleDeg, 0, "Logo: 45°");
        Check.near(0.4, logo.style.spacingMm, 0, "Logo: Abstand");
        Check.near(3.0, logo.style.stitchMm, 0, "Logo: Stich");
        Check.equal(UnderlayType.FILL, logo.style.underlay, "Logo: Flächenunterlage");
        Check.near(0.2, logo.style.pullCompMm, 0, "Logo: Zugausgleich");
        Settings patch = p.load("Aufnäher mit Satinrand", base, w);
        Check.equal(FillType.TATAMI, patch.style.fill, "Aufnäher: Tatami");
        Check.equal(OutlineType.SATIN, patch.style.outline, "Aufnäher: Satinrand");
        Check.near(2.0, patch.style.outlineWidthMm, 0, "Aufnäher: 2 mm");
        Check.equal(UnderlayType.BOTH, patch.style.underlay, "Aufnäher: Kante + Fläche");
        Settings photo = p.load("Fotomotiv grob", base, w);
        Check.equal(ColorMode.MULTI, photo.colorMode, "Foto: mehrfarbig");
        Check.equal(5, photo.colorCount, "Foto: 5 Farben");
        Check.near(0.45, photo.style.spacingMm, 0, "Foto: Abstand");
        Check.near(2.0, photo.minAreaMm2, 0, "Foto: kleinste Fläche");
        Check.near(0.8, line.minAreaMm2, 0, "Strich: kleinste Fläche Voreinstellung");
        Check.equal(List.of(), w, "keine Warnungen");
    }

    public void testSaveListLoadDelete() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            Settings mine = SettingsFixture.allChanged();
            p.save("  Mein Profil  ", mine);
            p.save("Ärmel-Logo", mine);
            p.save("zebra", new Settings());
            List<String> names = p.list().stream().filter(i -> !i.builtIn()).map(Profiles.Info::name).toList();
            Check.equal(List.of("Ärmel-Logo", "Mein Profil", "zebra"), names, "eigene Profile deutsch sortiert");

            Settings base = new Settings();
            base.widthMm = 42;
            base.backgroundRgb = 0xFFFFFF;
            base.layers.add(new LayerOverride());
            List<String> w = new ArrayList<>();
            Settings loaded = p.load("Mein Profil", base, w);
            Check.equal(List.of(), w, "keine Warnungen");
            Check.equal(List.of(), SettingsFixture.differences(mine.machine, loaded.machine), "Maschine gespeichert");
            Check.equal(List.of(), SettingsFixture.differences(mine.style, loaded.style), "Stil gespeichert");
            Check.equal(mine.colorMode, loaded.colorMode, "Farbmodus gespeichert");
            Check.equal(mine.colorCount, loaded.colorCount, "Farbanzahl gespeichert");
            Check.near(mine.minAreaMm2, loaded.minAreaMm2, 0, "Aufräumen gespeichert");
            Check.near(42, loaded.widthMm, 0, "Größe nicht im Profil");
            Check.equal(0xFFFFFF, loaded.backgroundRgb, "Hintergrundfarbe nicht im Profil");
            Check.equal(1, loaded.layers.size(), "Ebenen nicht im Profil");
            Check.isTrue(loaded.keepAspect, "Seitenverhältnis nicht im Profil");

            Map<String, Object> file = Json.parseObject(Files.readString(p.directory().resolve("Mein Profil.json")));
            Check.equal("Mein Profil", file.get("name"), "Name in der Datei");
            Check.equal(3L, file.get("formatVersion"), "Formatversion");
            Map<?, ?> settings = (Map<?, ?>) file.get("settings");
            for (String k : List.of("widthMm", "heightMm", "keepAspect", "fit", "backgroundRgb", "layers", "formatVersion")) {
                Check.isFalse(settings.containsKey(k), "nicht im Profil: " + k);
            }
            for (String k : List.of("colorMode", "trimBorder", "removeBackground", "backgroundTolerance", "machine", "style")) {
                Check.isTrue(settings.containsKey(k), "im Profil: " + k);
            }

            p.save("Mein Profil", new Settings());
            Check.equal(ColorMode.AUTO, p.load("Mein Profil", mine, w).colorMode, "überschrieben");
            Check.isTrue(p.delete("Mein Profil"), "gelöscht");
            Check.isFalse(p.delete("Mein Profil"), "zweites Löschen: nichts da");
            Check.equal(List.of("Ärmel-Logo", "zebra"),
                    p.list().stream().filter(i -> !i.builtIn()).map(Profiles.Info::name).toList(), "nach dem Löschen");
            IOException missing = expectIo(() -> p.load("Mein Profil", base, w));
            Check.equal("Das Profil „Mein Profil“ gibt es nicht.", missing.getMessage(), "fehlendes Profil");
            try (Stream<Path> files = Files.list(p.directory())) {
                Check.isTrue(files.noneMatch(f -> f.getFileName().toString().endsWith(".tmp")), "keine Reste");
            }
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testBuiltInsProtected() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            IllegalArgumentException del = Check.throwsAny(IllegalArgumentException.class,
                    () -> unchecked(() -> p.delete("Strichzeichnung")), "Vorlage löschen");
            Check.isTrue(del.getMessage().contains("lässt sich nicht löschen"), del.getMessage());
            Check.throwsAny(IllegalArgumentException.class,
                    () -> unchecked(() -> p.save("fotomotiv GROB", new Settings())), "Vorlagenname speichern");
            Check.throwsAny(IllegalArgumentException.class, () -> unchecked(() -> p.save("  ", new Settings())), "leer");
            Check.throwsAny(IllegalArgumentException.class,
                    () -> unchecked(() -> p.save("x".repeat(81), new Settings())), "zu lang");
            Check.throwsAny(IllegalArgumentException.class, () -> unchecked(() -> p.save("a\nb", new Settings())), "Zeilenumbruch");
            Check.isTrue(Profiles.isBuiltIn(" logo / FLÄCHEN "), "isBuiltIn ignoriert Groß/klein");
            Check.isFalse(Profiles.isBuiltIn("Logo"), "Teilname ist keine Vorlage");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testSafeFileNames() throws IOException {
        Check.equal("a_b_ c_d_e_f_g_h_i", Profiles.fileStem("a/b: c\\d*e?f\"g<h>i"), "verbotene Zeichen");
        Check.equal("__x", Profiles.fileStem("..x"), "führende Punkte");
        Check.equal("___etc_passwd", Profiles.fileStem("../etc/passwd"), "kein Ausbruch aus dem Ordner");
        Check.equal("Grüße v1.2", Profiles.fileStem("Grüße v1.2"), "Umlaute und Punkte im Namen bleiben");
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            p.save("../böse/Idee: 1", new Settings());
            try (Stream<Path> files = Files.list(p.directory())) {
                Check.equal(List.of("___böse_Idee_ 1.json"), files.map(f -> f.getFileName().toString()).toList(),
                        "Datei im Profilordner");
            }
            Check.isTrue(p.list().stream().anyMatch(i -> i.name().equals("../böse/Idee: 1")), "Anzeigename bleibt");
            List<String> w = new ArrayList<>();
            p.load("../böse/Idee: 1", new Settings(), w);
            Check.isTrue(p.delete("../böse/Idee: 1"), "löschbar über den Anzeigenamen");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    /** „Jacke 1/2“ und „Jacke 1_2“ ergeben dieselbe Datei: Das zweite Speichern ersetzt das erste nicht. */
    public void testNameCollisionDoesNotOverwrite() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            Settings a = new Settings();
            a.machine.spm = 400;
            p.save("Jacke 1_2", a);
            Settings b = new Settings();
            b.machine.spm = 900;
            IllegalArgumentException e = Check.throwsAny(IllegalArgumentException.class,
                    () -> unchecked(() -> p.save("Jacke 1/2", b)), "Kollision");
            Check.isTrue(e.getMessage().contains("dieselbe Datei wie das Profil „Jacke 1_2“"), e.getMessage());
            List<String> w = new ArrayList<>();
            Check.equal(400, p.load("Jacke 1_2", new Settings(), w).machine.spm, "altes Profil unverändert");
            Check.isTrue(expectIo(() -> p.load("Jacke 1/2", new Settings(), w)).getMessage().contains("gibt es nicht"),
                    "fremder Name lädt nicht das andere Profil");
            Check.isFalse(p.delete("Jacke 1/2"), "fremder Name löscht nicht das andere Profil");
            p.save("Jacke 1_2", b);
            Check.equal(900, p.load("Jacke 1_2", new Settings(), w).machine.spm, "gleicher Name: ersetzt");
            Check.equal(List.of("Jacke 1_2"),
                    p.list().stream().filter(i -> !i.builtIn()).map(Profiles.Info::name).toList(), "ein Profil");
            p.save(".x", a);
            Check.throwsAny(IllegalArgumentException.class, () -> unchecked(() -> p.save("_x", b)), "führender Punkt");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testBrokenProfileFile() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            Files.createDirectories(p.directory());
            Files.writeString(p.directory().resolve("kaputt.json"), "{\"name\": \"kaputt\",\n \"settings\": {,}}",
                    StandardCharsets.UTF_8);
            Files.writeString(p.directory().resolve("teil.json"),
                    "{\"formatVersion\": 3, \"name\": \"teil\", \"settings\": {\"style\": {\"spacingMm\": 0.01}, \"foo\": 1}}",
                    StandardCharsets.UTF_8);
            Check.isTrue(p.list().stream().anyMatch(i -> i.name().equals("kaputt")), "kaputtes Profil gelistet");
            IOException e = expectIo(() -> p.load("kaputt", new Settings(), new ArrayList<>()));
            Check.isTrue(e.getMessage().contains("kaputt.json") && e.getMessage().contains("Zeile 2, Spalte 15"),
                    "Datei und Position: " + e.getMessage());
            List<String> w = new ArrayList<>();
            Settings s = p.load("teil", new Settings(), w);
            Check.near(0.15, s.style.spacingMm, 0, "geklemmt");
            Check.equal(2, w.size(), "Warnungen: " + w);
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testAutosaveKeepsEverything() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            List<String> w = new ArrayList<>();
            Check.equal(List.of(), SettingsFixture.differences(new Settings(), p.loadLast(w)), "ohne Datei: Voreinstellungen");
            Settings s = SettingsFixture.allChanged();
            p.autosave(s);
            Check.equal(List.of(), SettingsFixture.differences(s, p.loadLast(w)), "vollständig wiederhergestellt");
            Check.equal(List.of(), w, "keine Warnungen");
            Check.isTrue(Files.isRegularFile(dir.resolve("letzte-einstellungen.json")), "Dateiname");
            Check.equal(BUILT_IN.size(), p.list().size(), "Autosave ist kein Profil");
            Files.writeString(dir.resolve("letzte-einstellungen.json"), "{", StandardCharsets.UTF_8);
            Settings fallback = p.loadLast(w);
            Check.equal(List.of(), SettingsFixture.differences(new Settings(), fallback), "kaputt: Voreinstellungen");
            Check.equal(1, w.size(), "eine Warnung");
            Check.isTrue(w.get(0).startsWith("Die zuletzt benutzten Einstellungen ließen sich nicht lesen"), w.get(0));
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    /** Speichern/Laden eines Profils: Zeit messen (atomar, mit force). */
    public void testPerformance() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Profiles p = new Profiles(dir);
            Settings s = SettingsFixture.allChanged();
            int n = 50;
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) {
                p.autosave(s);
            }
            long t1 = System.nanoTime();
            List<String> w = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                p.loadLast(w);
            }
            long t2 = System.nanoTime();
            System.out.printf("         Profiles: autosave %.2f ms, loadLast %.2f ms%n", (t1 - t0) / 1e6 / n, (t2 - t1) / 1e6 / n);
            Check.atMost(50, (t1 - t0) / 1e6 / n, "ms je autosave");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    private interface IoAction {
        void run() throws IOException;
    }

    private static void unchecked(IoAction a) {
        try {
            a.run();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static IOException expectIo(IoAction a) {
        try {
            a.run();
        } catch (IOException e) {
            return e;
        }
        throw new AssertionError("IOException erwartet");
    }
}
