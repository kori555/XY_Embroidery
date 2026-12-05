package stick.settings;

import java.util.List;
import stick.testkit.Check;

public class SettingsValidateTest {

    public SettingsValidateTest() {
    }

    public void testDefaultsAreValid() {
        Check.equal(List.of(), new Settings().validate(), "Voreinstellungen gültig");
        Check.equal(List.of(), new Settings().warnings(), "Voreinstellungen ohne Hinweise");
        Check.equal(List.of(), SettingsFixture.allChanged().validate(), "geänderte Vorlage gültig");
    }

    public void testRangeErrors() {
        Settings s = new Settings();
        s.widthMm = 3;
        s.heightMm = 1200;
        s.colorCount = 13;
        s.threshold = -1;
        s.backgroundTolerance = 101;
        s.minAreaMm2 = 60;
        s.overlapMm = 3;
        s.backgroundRgb = 0x1000000;
        Machine m = s.machine;
        m.spm = 50;
        m.safety = 1.2;
        m.travelStepMm = 4;
        m.minStitchMm = 0.05;
        m.tieMm = 3;
        m.maxBridgeMm = 250;
        m.hoopWidthMm = 10;
        m.hoopName = null;
        LayerStyle st = s.style;
        st.spacingMm = 0.1;
        st.stitchMm = 13;
        st.stagger = 0;
        st.pullCompMm = 1.5;
        st.underlayInsetMm = 4;
        st.underlaySpacingMm = 0.5;
        st.outlineWidthMm = 7;
        st.runStitchMm = 6;
        st.runRepeats = 2;
        st.satinSpacingMm = 2;
        st.angleDeg = Double.NaN;
        st.fill = null;
        List<String> e = s.validate();
        String[] expected = {
            "Breite muss zwischen 5 und 1000 mm liegen (ist 3 mm).",
            "Höhe muss zwischen 5 und 1000 mm liegen (ist 1200 mm).",
            "Farbanzahl muss zwischen 2 und 12 sein (ist 13).",
            "Schwelle muss zwischen 0 und 255 sein (ist -1).",
            "Hintergrundtoleranz muss zwischen 0 und 100 ΔE liegen (ist 101 ΔE).",
            "Kleinste Fläche muss zwischen 0 und 50 mm² liegen (ist 60 mm²).",
            "Überlappung muss zwischen 0 und 2 mm liegen (ist 3 mm).",
            "Hintergrundfarbe muss eine Farbe #RRGGBB sein.",
            "Maschine: Stichgeschwindigkeit muss zwischen 100 und 1500 Stiche/min sein (ist 50 Stiche/min).",
            "Maschine: Sicherheitsanteil muss zwischen 0,5 und 1 liegen (ist 1,2).",
            "Maschine: Stichlänge der Verbindungen muss zwischen 0,5 und 3,5 mm liegen (ist 4 mm).",
            "Maschine: Kürzester Stich muss zwischen 0,1 und 1 mm liegen (ist 0,05 mm).",
            "Maschine: Länge der Vernähstiche muss zwischen 0,3 und 2 mm liegen (ist 3 mm).",
            "Maschine: Längste sichtbare Brücke muss zwischen 0 und 200 mm liegen (ist 250 mm).",
            "Maschine: Rahmen fehlt.",
            "Maschine: Rahmenbreite muss zwischen 20 und 1000 mm liegen (ist 10 mm).",
            "Maschine: Der Eckenradius des Rahmens (15 mm) darf höchstens die halbe kürzere Rahmenseite sein (5 mm).",
            "Stil: Stichart fehlt.",
            "Stil: Winkel muss zwischen -360 und 360° liegen (ist keine Zahl).",
            "Stil: Reihenabstand muss zwischen 0,15 und 5 mm liegen (ist 0,1 mm).",
            "Stil: Stichlänge muss zwischen 0,8 und 12 mm liegen (ist 13 mm).",
            "Stil: Versatz der Einstiche muss zwischen 1 und 8 Reihen sein (ist 0 Reihen).",
            "Stil: Zugausgleich muss zwischen 0 und 1 mm liegen (ist 1,5 mm).",
            "Stil: Einzug der Unterlage muss zwischen 0 und 3 mm liegen (ist 4 mm).",
            "Stil: Reihenabstand der Unterlage muss zwischen 0,8 und 10 mm liegen (ist 0,5 mm).",
            "Stil: Breite des Satinrands muss zwischen 0,5 und 6 mm liegen (ist 7 mm).",
            "Stil: Laufstichlänge muss zwischen 0,8 und 5 mm liegen (ist 6 mm).",
            "Stil: Laufstich-Wiederholungen muss 1, 3 oder 5 sein (ist 2).",
            "Stil: Abstand der Satinstiche muss zwischen 0,2 und 1,5 mm liegen (ist 2 mm).",
        };
        for (String x : expected) {
            Check.isTrue(e.contains(x), "Fehler fehlt: " + x + "\n in " + e);
        }
        Check.equal(expected.length, e.size(), "Anzahl Fehler " + e);
    }

    public void testLayerErrors() {
        Settings s = new Settings();
        LayerOverride a = new LayerOverride();
        a.rgb = 0xFF0000;
        a.style = new LayerStyle();
        a.style.spacingMm = 9;
        LayerOverride b = new LayerOverride();
        b.rgb = 0xFF0000;
        b.order = -5;
        b.threadRgb = 0x1000000;
        s.layers.add(a);
        s.layers.add(b);
        List<String> e = s.validate();
        Check.equal(List.of(
                "Ebene #FF0000: Reihenabstand muss zwischen 0,15 und 5 mm liegen (ist 9 mm).",
                "Ebene #FF0000: Die Farbe ist mehrfach eingetragen — nur der erste Eintrag wirkt.",
                "Ebene #FF0000: Position in der Reihenfolge muss zwischen -1 und 999 sein (ist -5).",
                "Ebene #FF0000: Garnfarbe muss eine Farbe #RRGGBB sein."), e, "Ebenenfehler");
    }

    public void testRunRepeatsOddValuesValid() {
        for (int r : new int[] {1, 3, 5}) {
            Settings s = new Settings();
            s.style.runRepeats = r;
            Check.equal(List.of(), s.validate(), "Wiederholungen " + r);
        }
    }

    public void testHintsForMachineLimit() {
        Settings s = new Settings();
        s.style.stitchMm = 5;
        Check.equal(List.of("Die Stichlänge 5 mm ist länger als der größte Stich der Maschine (3,4 mm bei 600 Stichen/min)"
                + " — längere Stiche werden geteilt."), s.warnings(), "Hinweis Stichlänge");
        Check.equal(List.of(), s.validate(), "kein Fehler");
        s.style.stitchMm = 3;
        s.machine.spm = 1200;
        LayerOverride o = new LayerOverride();
        o.rgb = 0x00FF00;
        o.style = new LayerStyle();
        o.style.runStitchMm = 1;
        o.style.stitchMm = 1.5;
        s.layers.add(o);
        List<String> h = s.warnings();
        Check.equal(3, h.size(), "Verbindungen, Stil-Stich, Stil-Laufstich: " + h);
        Check.isTrue(h.get(0).startsWith("Verbindungen werden mit höchstens 1,6 mm bei 1200 Stichen/min genäht"),
                "Verbindungen: " + h.get(0));
        Check.isTrue(h.get(2).startsWith("Die Laufstichlänge 2 mm"), "Laufstich: " + h.get(2));
    }

    /** Unter etwa 180 Stichen/min begrenzt der längste DST-Datensatz (12,1 mm), nicht der Rahmen. */
    public void testMaxStepCappedAtFormatRecord() {
        Machine m = new Machine();
        Check.equal(35, m.maxStepUnits(), "600/min: 3,75 mm × 0,95");
        m.spm = 180;
        Check.equal(118, m.maxStepUnits(), "180/min: Maschine");
        for (int spm : new int[] {100, 150, 175}) {
            m.spm = spm;
            Check.equal(Machine.MAX_FORMAT_UNITS, m.maxStepUnits(), spm + "/min: Format");
        }
        m.safety = 1;
        m.spm = 176;
        Check.equal(121, m.maxStepUnits(), "176/min, volle Grenze 127: Format");
        Check.near(12.0, m.maxStepMm(), 1e-12, "Generatoren planen eine Einheit darunter");
    }

    /** „Längster Stich“: es gilt die kleinere Grenze aus Tempo und Einstellung; 0 = nur Tempo. */
    public void testMaxStitchLimit() {
        Machine m = new Machine();
        Check.equal(35, m.maxStepUnits(), "0 = automatisch: wie bisher (600/min)");
        Check.isTrue(!m.stitchLimitSet(), "automatisch: Tempo bestimmt");
        m.maxStitchMm = 2.5;
        Check.equal(25, m.maxStepUnits(), "2,5 mm begrenzt");
        Check.near(2.4, m.maxStepMm(), 1e-12, "Generatoren planen eine Einheit darunter");
        Check.isTrue(m.stitchLimitSet(), "Einstellung bestimmt");
        Check.equal(2.5, m.copy().maxStitchMm, "copy übernimmt den Wert");
        m.maxStitchMm = 8;
        Check.equal(35, m.maxStepUnits(), "nie über das Tempo");
        Check.isTrue(!m.stitchLimitSet(), "Tempo bestimmt");
        Settings s = new Settings();
        s.machine.maxStitchMm = 0.5;
        Check.equal(List.of("Maschine: Längster Stich muss 0 (automatisch) oder mindestens 1 mm sein."), s.validate(), "zu klein");
        s.machine.maxStitchMm = 13;
        Check.equal(List.of("Maschine: Längster Stich muss zwischen 0 und 12 mm liegen (ist 13 mm)."), s.validate(), "zu groß");
        s.machine.maxStitchMm = 2;
        s.style.stitchMm = 3;
        Check.isTrue(s.warnings().contains("Die Stichlänge 3 mm ist länger als der größte Stich der Maschine "
                + "(1,9 mm laut „Längster Stich“) — längere Stiche werden geteilt."), "Hinweis nennt die Einstellung: " + s.warnings());
    }
}
