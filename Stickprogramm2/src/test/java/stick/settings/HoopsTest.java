package stick.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import stick.testkit.Check;

public class HoopsTest {

    public HoopsTest() {
    }

    public void testBuiltIn() {
        List<Hoop> b = Hoops.builtIn();
        Check.equal(List.of(new Hoop("R1 mit backup", 190, 130, 15), new Hoop("r3", 130, 80, 0),
                new Hoop("Maschine: voller Verfahrweg", 288, 303, 0), new Hoop("Eigene Größe", 100, 100, 0)), b,
                "eingebaute Rahmen");
        Check.isTrue(b.get(3).isCustom(), "letzter Eintrag ist eigene Größe");
        Check.isFalse(b.get(0).isCustom(), "R1 ist keine eigene Größe");
        Machine m = new Machine();
        Check.equal(b.get(0).name(), m.hoopName, "Voreinstellung der Maschine ist R1");
        Check.near(b.get(0).widthMm(), m.hoopWidthMm, 0, "R1-Breite passt zur Maschine");
        b.get(1).applyTo(m);
        Check.equal("r3", m.hoopName, "übertragen");
        Check.near(80, m.hoopHeightMm, 0, "Höhe übertragen");
    }

    public void testBackendFileParsingAndMerge() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            Path f = dir.resolve("hoops.json");
            Files.writeString(f, """
                    [
                      {"name": "R1 mit backup", "width_cm": 19.5, "height_cm": 13.0, "corner_radius_cm": 1.5},
                      {"name": "neu", "width_cm": 1.1e1, "height_cm": 10, "corner_radius_cm": 8},
                      {"name": "", "width_cm": 10, "height_cm": 10},
                      {"name": "zu klein", "width_cm": 1, "height_cm": 1},
                      {"name": "ohne Ecken", "width_cm": 5.55, "height_cm": 3.3},
                      "x"
                    ]
                    """, StandardCharsets.UTF_8);
            List<String> w = new ArrayList<>();
            List<Hoop> backend = Hoops.loadBackendHoops(f, w);
            Check.equal(List.of(new Hoop("R1 mit backup", 195, 130, 15), new Hoop("neu", 110, 100, 50),
                    new Hoop("ohne Ecken", 55.5, 33, 0)), backend, "gelesene Rahmen (cm → mm, Ecke begrenzt)");
            Check.equal(3, w.size(), "drei ungültige Einträge: " + w);
            List<String> names = Hoops.merge(backend).stream().map(Hoop::name).toList();
            Check.equal(List.of("R1 mit backup", "neu", "ohne Ecken", "r3", "Maschine: voller Verfahrweg", "Eigene Größe"),
                    names, "zusammengeführt, eigene Größe zuletzt");
            Check.near(195, Hoops.merge(backend).get(0).widthMm(), 0, "Backend-Maß gewinnt");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testMissingOrBrokenFile() throws IOException {
        Path dir = SettingsFixture.tempDir();
        try {
            List<String> w = new ArrayList<>();
            Check.equal(List.of(), Hoops.loadBackendHoops(dir.resolve("fehlt.json"), w), "fehlende Datei");
            Check.equal(List.of(), w, "fehlende Datei ohne Warnung");
            Path f = dir.resolve("kaputt.json");
            Files.writeString(f, "[{\"name\": ]", StandardCharsets.UTF_8);
            Check.equal(List.of(), Hoops.loadBackendHoops(f, w), "kaputte Datei");
            Check.equal(1, w.size(), "eine Warnung");
            Check.isTrue(w.get(0).contains("Zeile 1, Spalte 11"), w.get(0));
            Files.writeString(f, "{}", StandardCharsets.UTF_8);
            Hoops.loadBackendHoops(f, w);
            Check.equal(2, w.size(), "Objekt statt Liste");
            Check.equal(Hoops.builtIn(), Hoops.merge(List.of()), "ohne Backend: eingebaute Liste");
        } finally {
            SettingsFixture.deleteTree(dir);
        }
    }

    public void testMatchSize() {
        Check.equal("r3", Hoops.matchSize(130, 80).name(), "r3");
        Check.equal("r3", Hoops.matchSize(80.3, 129.8).name(), "gedreht und gerundet");
        Check.equal("R1 mit backup", Hoops.matchSize(190, 130).name(), "R1");
        Check.equal(null, Hoops.matchSize(100, 100), "eigene Größe wird nicht erkannt");
    }

    /** Die echte Rahmenliste des Backends (nur lesen), falls auf diesem Rechner vorhanden. */
    public void testRealBackendFileIfPresent() {
        Path f = Hoops.defaultBackendFile();
        if (!Files.isRegularFile(f)) {
            System.out.println("         Hoops: " + f + " fehlt — Test übersprungen");
            return;
        }
        List<String> w = new ArrayList<>();
        List<Hoop> all = Hoops.available(w);
        Check.equal(List.of(), w, "keine Warnungen");
        Check.isTrue(all.contains(new Hoop("R1 mit backup", 190, 130, 15)), "R1 aus dem Backend: " + all);
        Check.isTrue(all.contains(new Hoop("r3", 130, 80, 0)), "r3 aus dem Backend: " + all);
        Check.isTrue(all.get(all.size() - 1).isCustom(), "eigene Größe zuletzt");
    }
}
