package stick.settings;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import stick.testkit.Check;
import stick.util.Json;

public class SettingsJsonTest {

    public SettingsJsonTest() {
    }

    /** Jedes öffentliche Feld muss im JSON stehen — sonst ginge ein neues Feld beim Speichern verloren. */
    public void testJsonCoversEveryField() {
        Settings s = SettingsFixture.allChanged();
        Map<String, Object> json = SettingsJson.toJson(s);
        Set<String> expected = new LinkedHashSet<>(SettingsFixture.fieldNames(Settings.class));
        expected.add("formatVersion");
        Check.equal(expected, json.keySet(), "Schlüssel der Einstellungen");
        Check.equal(Set.copyOf(SettingsFixture.fieldNames(Machine.class)),
                Set.copyOf(SettingsJson.machineToJson(s.machine).keySet()), "Schlüssel der Maschine");
        Check.equal(Set.copyOf(SettingsFixture.fieldNames(LayerStyle.class)),
                Set.copyOf(SettingsJson.styleToJson(s.style).keySet()), "Schlüssel des Stils");
        Map<?, ?> layer = (Map<?, ?>) ((List<?>) json.get("layers")).get(0);
        Check.equal(Set.copyOf(SettingsFixture.fieldNames(LayerOverride.class)), Set.copyOf(layer.keySet()),
                "Schlüssel einer Ebene");
        Check.equal(3, json.get("formatVersion"), "Formatversion");
    }

    /** Der Prüfling selbst: jedes Feld der Vorlage ist wirklich geändert (sonst beweist der Rundlauf wenig). */
    public void testFixtureChangesEveryField() {
        Settings s = SettingsFixture.allChanged();
        List<String> diff = SettingsFixture.differences(new Settings(), s);
        for (String f : SettingsFixture.fieldNames(Settings.class)) {
            if (!f.equals("machine") && !f.equals("style")) {
                Check.isTrue(diff.stream().anyMatch(d -> d.startsWith("." + f)), "Feld " + f + " geändert");
            }
        }
        for (String f : SettingsFixture.fieldNames(Machine.class)) {
            Check.isTrue(diff.stream().anyMatch(d -> d.startsWith(".machine." + f + " ")), "Maschine." + f + " geändert");
        }
        for (String f : SettingsFixture.fieldNames(LayerStyle.class)) {
            Check.isTrue(diff.stream().anyMatch(d -> d.startsWith(".style." + f + " ")), "Stil." + f + " geändert");
        }
        LayerOverride a = s.layers.get(0);
        List<String> layerDiff = SettingsFixture.differences(new LayerOverride(), a);
        for (String f : SettingsFixture.fieldNames(LayerOverride.class)) {
            Check.isTrue(layerDiff.stream().anyMatch(d -> d.startsWith("." + f)), "Ebene." + f + " geändert");
        }
    }

    public void testRoundTripIsLossless() {
        for (Settings s : List.of(new Settings(), SettingsFixture.allChanged())) {
            String text = Json.write(SettingsJson.toJson(s), true);
            List<String> warnings = new ArrayList<>();
            Settings back = SettingsJson.fromJson(Json.parseObject(text), warnings);
            Check.equal(List.of(), warnings, "keine Warnungen");
            Check.equal(List.of(), SettingsFixture.differences(s, back), "Rundlauf verlustfrei");
            Check.equal(text, Json.write(SettingsJson.toJson(back), true), "gleicher Text nach Rundlauf");
            // Auch ohne Umweg über Text (Integer statt Long, Double statt Long).
            Check.equal(List.of(), SettingsFixture.differences(s, SettingsJson.fromJson(SettingsJson.toJson(s), warnings)),
                    "Rundlauf im Speicher");
            Check.equal(List.of(), warnings, "keine Warnungen im Speicher");
        }
    }

    public void testFormatOfValues() {
        Settings s = SettingsFixture.allChanged();
        Map<String, Object> json = SettingsJson.toJson(s);
        Check.equal("#12AB34", json.get("backgroundRgb"), "Farbe als #RRGGBB");
        Check.equal("cover", json.get("fit"), "Aufzählung als Schlüssel");
        Check.equal("multi", json.get("colorMode"), "Farbmodus als Schlüssel");
        Check.equal("auto", SettingsJson.toJson(new Settings()).get("backgroundRgb"), "automatischer Hintergrund");
        Map<?, ?> b = (Map<?, ?>) ((List<?>) json.get("layers")).get(1);
        Check.equal("#0000FF", b.get("rgb"), "Ebenenfarbe");
        Check.equal("auto", b.get("threadRgb"), "Garnfarbe automatisch");
        Check.isTrue(b.containsKey("style") && b.get("style") == null, "kein eigener Stil = null");
        String text = Json.write(json, true);
        Check.isTrue(text.contains("\"widthMm\": 123.4"), "Zahl lesbar");
        Check.isTrue(text.contains("\"colorCount\": 7,"), "ganze Zahl ohne .0");
    }

    public void testMissingKeysKeepDefaults() {
        List<String> warnings = new ArrayList<>();
        Settings s = SettingsJson.fromJson(Map.of(), warnings);
        Check.equal(List.of(), SettingsFixture.differences(new Settings(), s), "leeres JSON = Voreinstellungen");
        Check.equal(List.of(), warnings, "keine Warnungen");
    }

    public void testTolerantLoading() {
        String text = """
                {
                  "formatVersion": 4,
                  "widthMm": 3,
                  "colorCount": "7",
                  "threshold": 12.6,
                  "invert": "ja",
                  "fit": "zoom",
                  "colorMode": "MULTI",
                  "backgroundRgb": "#abc",
                  "bogus": 1,
                  "machine": {"spm": 5000, "extra": true, "ties": "false"},
                  "style": {"fill": "satin", "runRepeats": 2, "spacingMm": null, "stitchMm": "2,5"},
                  "layers": [{"rgb": "#FF0000", "threadRgb": "blau", "style": {"fill": "none"}}, {"name": "x"}, 5]
                }
                """;
        List<String> w = new ArrayList<>();
        Settings s = SettingsJson.fromJson(Json.parseObject(text), w);
        Check.near(5, s.widthMm, 0, "Breite auf 5 mm geklemmt");
        Check.equal(7, s.colorCount, "Zahl als Text");
        Check.equal(13, s.threshold, "gerundet");
        Check.isFalse(s.invert, "„ja“ ignoriert");
        Check.equal(FitMode.CONTAIN, s.fit, "unbekannte Einpassung ignoriert");
        Check.equal(ColorMode.MULTI, s.colorMode, "Aufzählung über den Java-Namen");
        Check.equal(0xAABBCC, s.backgroundRgb, "Kurzform #abc");
        Check.equal(1500, s.machine.spm, "Geschwindigkeit geklemmt");
        Check.isFalse(s.machine.ties, "Wahrheitswert als Text");
        Check.equal(FillType.SATIN, s.style.fill, "Stichart");
        Check.equal(3, s.style.runRepeats, "Wiederholungen auf ungerade Zahl");
        Check.near(0.4, s.style.spacingMm, 0, "null ignoriert");
        Check.near(2.5, s.style.stitchMm, 0, "Dezimalkomma");
        Check.equal(1, s.layers.size(), "Ebenen ohne Farbe übersprungen");
        LayerOverride o = s.layers.get(0);
        Check.equal(-1, o.threadRgb, "ungültige Garnfarbe ignoriert");
        Check.equal(FillType.NONE, o.style.fill, "Ebenenstil");
        Check.equal(3, o.style.runRepeats, "fehlende Stilfelder aus dem Standardstil");
        String[] expected = {"Format 4", "„widthMm“ (Breite): 3 mm liegt außerhalb von 5–1000 mm, verwendet wird 5 mm.",
            "„threshold“", "„invert“", "„fit“", "„bogus“", "„machine.spm“", "„machine.extra“", "„style.runRepeats“",
            "„style.spacingMm“", "„layers[0].threadRgb“", "„layers[1]“", "„layers[2]“"};
        Check.equal(expected.length, w.size(), "Anzahl Warnungen " + w);
        for (String e : expected) {
            Check.isTrue(w.stream().anyMatch(x -> x.contains(e)), "Warnung zu " + e + " in " + w);
        }
        Check.isTrue(w.stream().anyMatch(x -> x.contains("contain, cover, stretch")), "mögliche Werte genannt");
    }

    public void testApplyKeepsOtherValues() {
        Settings base = SettingsFixture.allChanged();
        Settings s = base.copy();
        List<String> w = new ArrayList<>();
        SettingsJson.apply(Map.of("style", Map.of("angleDeg", 10L), "machine", Map.of("spm", 800L)), s, w);
        Check.equal(List.of(), w, "keine Warnungen");
        List<String> diff = SettingsFixture.differences(base, s);
        Check.equal(2, diff.size(), "nur zwei Felder geändert: " + diff);
        Check.near(10, s.style.angleDeg, 0, "Winkel");
        Check.equal(800, s.machine.spm, "Geschwindigkeit");
        Check.equal(2, s.layers.size(), "Ebenen bleiben");
    }

    public void testStyleAndMachineHelpers() {
        LayerStyle st = SettingsFixture.changedStyle(FillType.NOISE);
        List<String> w = new ArrayList<>();
        LayerStyle back = SettingsJson.styleFromJson(Json.parseObject(Json.write(SettingsJson.styleToJson(st), false)), w);
        Check.equal(List.of(), SettingsFixture.differences(st, back), "Stil verlustfrei");
        Machine m = SettingsFixture.allChanged().machine;
        Machine mb = SettingsJson.machineFromJson(Json.parseObject(Json.write(SettingsJson.machineToJson(m), false)), w);
        Check.equal(List.of(), SettingsFixture.differences(m, mb), "Maschine verlustfrei");
        Check.equal(List.of(), w, "keine Warnungen");
        SettingsJson.styleFromJson(Map.of("zz", 1L), w);
        Check.equal(List.of("Unbekannte Einstellung „zz“ wird ignoriert."), w, "unbekannter Stil-Schlüssel");
    }

    public void testWrongContainerTypes() {
        List<String> w = new ArrayList<>();
        Settings s = SettingsJson.fromJson(Map.of("machine", 5L, "style", List.of(), "layers", "x",
                "formatVersion", "drei"), w);
        Check.equal(4, w.size(), "vier Warnungen: " + w);
        Check.equal(List.of(), SettingsFixture.differences(new Settings(), s), "Voreinstellungen bleiben");
    }

    /** Große Ebenenliste: Rundlauf bleibt schnell. */
    public void testPerformance() {
        Settings s = SettingsFixture.allChanged();
        s.layers.clear();
        for (int i = 0; i < 12; i++) {
            LayerOverride o = new LayerOverride();
            o.rgb = i * 0x151515;
            o.style = SettingsFixture.changedStyle(FillType.TATAMI);
            s.layers.add(o);
        }
        List<String> w = new ArrayList<>();
        int n = 2000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            SettingsJson.fromJson(Json.parseObject(Json.write(SettingsJson.toJson(s), true)), w);
        }
        double us = (System.nanoTime() - t0) / 1e3 / n;
        System.out.printf("         SettingsJson: Rundlauf mit 12 Ebenen %.0f µs%n", us);
        Check.equal(List.of(), w, "keine Warnungen");
        Check.atMost(5000, us, "µs je Rundlauf");
    }
}
