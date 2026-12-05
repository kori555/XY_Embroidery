package stick.settings;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import stick.testkit.Check;

public class LegacyProfileTest {

    public LegacyProfileTest() {
    }

    /** Ein Profil, wie es die alte Oberfläche gespeichert hat (alle Schlüssel, Properties-Format). */
    private static Properties typicalOldProfile() {
        Properties p = new Properties();
        String[][] entries = {
            {"groesse.breiteMm", "120.0"}, {"groesse.hoeheMm", "80.0"}, {"groesse.seitenverhaeltnisHalten", "false"},
            {"groesse.randAbschneiden", "true"}, {"groesse.formatfuellung", "cover"},
            {"farben.modus", "mono"}, {"farben.anzahl", "4"}, {"farben.schwellwertAutomatisch", "false"},
            {"farben.schwellwert", "140"}, {"farben.hellStattDunkel", "true"}, {"farben.hintergrundEntfernen", "true"},
            {"farben.hintergrundToleranz", "25"}, {"farben.hintergrundfarbe", "#FFFFFF"},
            {"fuellung.muster", "spine"}, {"fuellung.winkel", "30.0"}, {"fuellung.winkel2", "120.0"},
            {"fuellung.linienabstandMm", "0.5"},
            {"unterlage.art", "edge"}, {"unterlage.einzugMm", "1.0"}, {"unterlage.linienabstandMm", "2.5"},
            {"unterlage.winkelversatz", "90.0"},
            {"stiche.laengeMm", "5.0"}, {"stiche.mindestMm", "0.5"}, {"stiche.streuungMm", "0.0"},
            {"stiche.vernaehen", "false"}, {"stiche.vernaehLaengeMm", "0.8"}, {"stiche.vernaehAnzahl", "3"},
            {"kontur.an", "true"}, {"kontur.staerkeMm", "0.8"}, {"kontur.stil", "perpendicular"},
            {"aufraeumen.minFleckPx", "20"},
            {"wege.vorsortieren", "true"}, {"wege.kurzeSpruengeVerbinden", "true"}, {"wege.verbindenBisMm", "1.0"},
            {"wege.ueberNahtFuehren", "true"}, {"wege.ueberNahtBisMm", "30.0"}, {"wege.nachbessern", "true"},
            {"wege.zeitbudgetMs", "3000"}, {"wege.spruengeAlsLaufstich", "false"}, {"wege.laufstichBisMm", "15.0"},
            {"rahmen.breiteMm", "130.0"}, {"rahmen.hoeheMm", "80.0"},
            {"fenster.breite", "1200"},
        };
        for (String[] e : entries) {
            p.setProperty(e[0], e[1]);
        }
        return p;
    }

    private static Path write(Path dir, Properties p) throws IOException {
        Path f = dir.resolve("alt." + LegacyProfile.EXTENSION);
        try (OutputStream out = Files.newOutputStream(f)) {
            p.store(out, "Einstellungsprofil PNG-zu-Stickdatei. Zeilen mit # werden ueberlesen.");
        }
        return f;
    }

    public void testTypicalProfile() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Settings base = new Settings();
            base.machine.spm = 600;
            base.layers.add(new LayerOverride());
            List<String> w = new ArrayList<>();
            Settings s = LegacyProfile.importFile(write(dir, typicalOldProfile()), base, w);
            Check.near(120, s.widthMm, 0, "Breite");
            Check.near(80, s.heightMm, 0, "Höhe");
            Check.isFalse(s.keepAspect, "Seitenverhältnis");
            Check.equal(FitMode.COVER, s.fit, "Einpassung");
            Check.equal(ColorMode.MONO, s.colorMode, "einfarbig");
            Check.isFalse(s.autoThreshold, "Schwelle von Hand");
            Check.equal(140, s.threshold, "Schwelle");
            Check.isTrue(s.invert, "invertiert");
            Check.near(25, s.backgroundTolerance, 0, "Toleranz");
            Check.equal(0xFFFFFF, s.backgroundRgb, "Hintergrundfarbe");
            Check.equal(FillType.CENTERLINE, s.style.fill, "spine → Mittellinie");
            Check.near(30, s.style.angleDeg, 0, "Winkel");
            Check.near(120, s.style.angle2Deg, 0, "Winkel 2");
            Check.near(0.5, s.style.spacingMm, 0, "Abstand");
            Check.equal(UnderlayType.EDGE, s.style.underlay, "Unterlage");
            Check.near(1.0, s.style.underlayInsetMm, 0, "Einzug");
            Check.near(2.5, s.style.underlaySpacingMm, 0, "Unterlagenabstand");
            Check.near(3.4, s.style.stitchMm, 1e-12, "Stichlänge auf die Maschine gekürzt");
            Check.near(3.4, s.style.runStitchMm, 1e-12, "Laufstich der Mittellinie aus der alten Stichlänge");
            Check.near(0.5, s.machine.minStitchMm, 0, "kürzester Stich");
            Check.isFalse(s.machine.ties, "Vernähen aus");
            Check.near(0.8, s.machine.tieMm, 0, "Vernählänge");
            Check.equal(OutlineType.SATIN, s.style.outline, "quer gestellte Kontur → Satin");
            Check.near(0.8, s.style.outlineWidthMm, 0, "Konturbreite");
            Check.near(0.2, s.minAreaMm2, 1e-12, "20 px → 0,2 mm²");
            Check.equal("r3", s.machine.hoopName, "Rahmen erkannt");
            Check.near(130, s.machine.hoopWidthMm, 0, "Rahmenbreite");
            Check.near(0, s.machine.hoopCornerMm, 0, "Ecken r3");
            Check.equal(1, s.layers.size(), "Ebenen der Basis bleiben");
            Check.equal(List.of(), s.validate(), "Ergebnis gültig");
            Check.equal(5, w.size(), "Warnungen: " + w);
            Check.equal("„stiche.laengeMm“: 5 mm ist länger als der größte Stich der Maschine, verwendet wird 3,4 mm.",
                    w.get(1), "Stichlänge");
            Check.equal("Unbekannter Eintrag „fenster.breite“ wird ignoriert.", w.get(0), "unbekannter Schlüssel");
            Check.isTrue(w.get(2).startsWith("Feste Hintergrundfarbe #FFFFFF"), w.get(2));
            Check.isTrue(w.get(3).startsWith("Vernähen war im alten Profil aus"), w.get(3));
            Check.isTrue(w.get(4).startsWith("Nicht übernommen") && w.get(4).contains("wege.zeitbudgetMs")
                    && w.get(4).contains("stiche.vernaehAnzahl") && w.get(4).contains("stiche.streuungMm"), w.get(4));
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testFillAndOutlineMapping() throws IOException {
        String[][] hatch = {{"parallel", "TATAMI"}, {"cross", "CROSS"}, {"concentric", "CONCENTRIC"},
            {"spiral", "SPIRAL"}, {"perlin", "NOISE"}, {"spine", "CENTERLINE"}};
        String[][] outline = {{"tangent", "RUN"}, {"perpendicular", "SATIN"}, {"satin", "SATIN"}};
        Path dir = SettingsFixture.tempDir();
        try {
            for (String[] h : hatch) {
                Properties p = new Properties();
                p.setProperty("fuellung.muster", h[0]);
                List<String> w = new ArrayList<>();
                Settings s = LegacyProfile.importFile(write(dir, p), new Settings(), w);
                Check.equal(FillType.valueOf(h[1]), s.style.fill, "Muster " + h[0]);
                Check.equal(List.of(), w, "keine Warnungen bei " + h[0]);
            }
            for (String[] o : outline) {
                Properties p = new Properties();
                p.setProperty("kontur.an", "true");
                p.setProperty("kontur.stil", o[0]);
                Settings s = LegacyProfile.importFile(write(dir, p), new Settings(), new ArrayList<>());
                Check.equal(OutlineType.valueOf(o[1]), s.style.outline, "Kontur " + o[0]);
            }
            Properties off = new Properties();
            off.setProperty("kontur.an", "false");
            off.setProperty("kontur.stil", "satin");
            Settings base = new Settings();
            base.style.outline = OutlineType.TRIPLE;
            Check.equal(OutlineType.NONE, LegacyProfile.importFile(write(dir, off), base, new ArrayList<>()).style.outline,
                    "Kontur aus");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testBadValuesAndBaseKept() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Properties p = new Properties();
            p.setProperty("groesse.breiteMm", "abc");
            p.setProperty("farben.anzahl", "20");
            p.setProperty("farben.hellStattDunkel", "ja");
            p.setProperty("fuellung.muster", "wirbel");
            p.setProperty("rahmen.breiteMm", "100.0");
            p.setProperty("rahmen.hoeheMm", "100.0");
            Settings base = SettingsFixture.allChanged();
            List<String> w = new ArrayList<>();
            Settings s = LegacyProfile.importFile(write(dir, p), base, w);
            Check.near(base.widthMm, s.widthMm, 0, "unlesbare Breite ignoriert");
            Check.equal(12, s.colorCount, "Farbanzahl geklemmt");
            Check.equal(base.invert, s.invert, "„ja“ ignoriert");
            Check.equal(base.style.fill, s.style.fill, "unbekanntes Muster ignoriert");
            Check.equal(Hoops.CUSTOM, s.machine.hoopName, "unbekannter Rahmen → eigene Größe");
            Check.near(0, s.machine.hoopCornerMm, 0, "eigene Größe ohne Ecken");
            Check.equal(base.machine.spm, s.machine.spm, "Maschine der Basis bleibt");
            Check.equal(4, w.size(), "Warnungen: " + w);
            Check.isTrue(w.stream().anyMatch(x -> x.startsWith("„groesse.breiteMm“ (Breite): Zahl erwartet")), "Breite: " + w);
            Check.isTrue(w.stream().anyMatch(x -> x.contains("„wirbel“")), "Muster: " + w);
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testEmptyAndMissingFile() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Path empty = dir.resolve("leer.stickprofil");
            Files.writeString(empty, "# nur ein Kommentar\n");
            IOException e = expectIo(() -> LegacyProfile.importFile(empty, new Settings(), new ArrayList<>()));
            Check.equal("„leer.stickprofil“ enthält keine Einstellungen.", e.getMessage(), "leere Datei");
            Path bad = dir.resolve("kaputt.stickprofil");
            Files.writeString(bad, "a=\\u12\n");
            expectIo(() -> LegacyProfile.importFile(bad, new Settings(), new ArrayList<>()));
            expectIo(() -> LegacyProfile.importFile(dir.resolve("fehlt.stickprofil"), new Settings(), new ArrayList<>()));
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    private interface IoAction {
        void run() throws IOException;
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
