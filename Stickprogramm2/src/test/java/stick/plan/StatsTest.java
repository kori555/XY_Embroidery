package stick.plan;

import java.util.List;
import java.util.Map;
import stick.settings.Machine;
import stick.stitch.Kind;
import stick.testkit.Check;

public class StatsTest {

    public void testDemoCounts() {
        Plan plan = StatsFixtures.demo();
        Map<String, Object> st = Stats.compute(plan, new Machine(), null);
        Check.isTrue(st == plan.stats, "füllt plan.stats");
        Check.equal(24, st.get("needles"), "Einstiche");
        Check.equal(21, st.get("stitchRecords"), "STITCH");
        Check.equal(3, st.get("jumpRecords"), "JUMP: Anfang + 2 gekurbelt");
        Check.equal(1, st.get("trims"), "Schnitte");
        Check.equal(1, st.get("colorChanges"), "Farbwechsel");
        double jump = StatsFixtures.colorChangeJumpMm();
        // A: 3 + 5 (Verbindung) + 5 Reihen à 3 + 4 Wenden à 0,4; Brücke 4; B: 9,8; Sprung 20; C: 3.
        double black = 3 + 5 + 16.6 + 4 + 9.8 + 20 + 3;
        Check.near(round1(black + jump + 2), num(st, "threadMm"), 1e-9, "Faden gesamt");
        Check.equal(List.of(round1(black), round1(jump + 2)), st.get("threadMmPerThread"), "Faden je Farbe");
        Check.equal(List.of(22, 2), st.get("needlesPerThread"), "Einstiche je Farbe");
        Check.equal(1, st.get("bridgesCount"), "eine Brücke aus zwei Stichen");
        Check.equal(30, st.get("maxMoveUnits"), "längste Bewegung (Reihe 3 mm, gekurbelte nicht)");
        Check.near(3.0, num(st, "maxMoveMm"), 0, "längste Bewegung mm");
        Check.equal(35, st.get("maxStepUnits"), "Grenze bei 600/min");
        Check.equal(0, st.get("movesOverLimit"), "zu lang");
        Check.equal(0, st.get("unpausedJumps"), "Sprünge ohne Pause");
        Check.equal(2, st.get("handJumps"), "gekurbelt");
        Check.equal(0, st.get("shortStitches"), "kurz");
        Check.equal(0, st.get("zeroStitches"), "Länge 0");
        Check.equal(2L, st.get("estimatedSeconds"), "24 Einstiche bei 600/min");
        Check.near(33.0, num(st, "designWidthMm"), 0, "Breite");
        Check.near(2.0, num(st, "designHeightMm"), 0, "Höhe");
        Check.equal(List.of(0.0, 0.0, 33.0, 2.0), st.get("bbox"), "Begrenzung");
        Check.equal(true, st.get("fitsHoop"), "passt");
    }

    public void testDemoConnectorsAndPauses() {
        Plan plan = StatsFixtures.demo();
        Map<String, Object> st = Stats.compute(plan, new Machine(), null);
        Map<?, ?> c = (Map<?, ?>) st.get("connectorMm");
        // Gerundet auf 0,1 mm; x,x5-Werte dürfen je nach Summierungsrest auf- oder abrunden.
        Check.near(5.15, num(c, "hidden"), 0.051, "verdeckt");
        Check.near(2.85, num(c, "onTop"), 0.051, "obenauf");
        Check.near(1.0, num(c, "bare"), 1e-9, "blank");
        Check.near(5.0, num(c, "travel"), 1e-9, "TRAVEL");
        Check.near(4.0, num(c, "bridge"), 1e-9, "BRIDGE");
        Check.near(round1(20 + StatsFixtures.colorChangeJumpMm()), num(c, "pause"), 1e-9, "Pausenfahrten");
        Check.near(2.85, num(c, "longestVisible"), 0.051, "längstes sichtbares Stück");
        Map<?, ?> bridge = (Map<?, ?>) ((Map<?, ?>) st.get("connectorDetailMm")).get("bridge");
        Check.near(3.0, num(bridge, "hidden"), 1e-9, "Brücke verdeckt");
        List<?> pauses = (List<?>) st.get("pauses");
        Check.equal(2, pauses.size(), "zwei Pausen");
        Map<?, ?> trim = (Map<?, ?>) pauses.get(0);
        Check.equal(20, trim.get("index"), "Schnitt: Eintrag");
        Check.equal("schnitt", trim.get("type"), "Schnitt: Art");
        Check.near(38.4, num(trim, "atMm"), 1e-9, "Schnitt: Faden bis dahin");
        Check.equal(20, trim.get("needleIndex"), "Schnitt: Einstiche davor");
        Map<?, ?> cc = (Map<?, ?>) pauses.get(1);
        Check.equal("farbwechsel", cc.get("type"), "Farbwechsel: Art");
        Check.near(61.4, num(cc, "atMm"), 1e-9, "Farbwechsel: Faden bis dahin");
        Check.equal(22, cc.get("needleIndex"), "Farbwechsel: Einstiche davor");
        Check.isTrue(plan.warnings.isEmpty(), "keine Warnung: " + plan.warnings);
        Check.isTrue(plan.notes.stream().anyMatch(n -> n.contains("auf schon gestickten Flächen")),
                "Hinweis obenauf: " + plan.notes);
    }

    public void testLimitsShortAndUnpausedJumps() {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0, Kind.PAUSE_TRAVEL, 0);
        s.stitch(4.0, 0, Kind.FILL, 0);       // 40 Einheiten > 35
        s.stitch(4.2, 0, Kind.FILL, 0);       // 0,2 mm: zu kurz
        s.stitch(4.2, 0, Kind.FILL, 0);       // Länge 0
        s.stitch(5.0, 0, Kind.TIE, 0);
        s.stitch(5.1, 0, Kind.TIE, 0);        // kurzer Vernähstich zählt nicht
        s.add(StitchList.JUMP, 15.0, 0, Kind.TRAVEL, 0);  // Sprung ohne Pause: 99 Einheiten
        s.stitch(16.0, 0, Kind.FILL, 0);
        s.add(StitchList.END, 16.0, 0, Kind.PAUSE_TRAVEL, 0);
        Plan plan = new Plan(s, List.of(new Plan.Thread(0, "Schwarz", 0)));
        Map<String, Object> st = Stats.compute(plan, new Machine(), null);
        Check.equal(1, st.get("movesOverLimit"), "zu lang");
        Check.equal(99, st.get("maxMoveUnits"), "Sprung ohne Pause zählt mit");
        Check.equal(1, st.get("unpausedJumps"), "Sprung ohne Pause");
        Check.equal(0, st.get("handJumps"), "keiner gekurbelt");
        Check.equal(1, st.get("shortStitches"), "kurz");
        Check.equal(1, st.get("zeroStitches"), "Länge 0");
        Check.isTrue(plan.warnings.stream().anyMatch(w -> w.startsWith("1 Stich ist länger als 3,5 mm")),
                "Warnung zu lang: " + plan.warnings);
        Check.isTrue(plan.warnings.stream().anyMatch(w -> w.startsWith("1 Sprung ohne Pause")),
                "Warnung Sprung: " + plan.warnings);
    }

    /**
     * Ein sichtbares Stück Verbindungsfaden über „Brücken nähen bis“ ist eine Warnung, kein
     * stiller Hinweis (die Planung kann sich bei Randzellen späterer Farben verschätzen).
     */
    public void testOverlongVisibleBridgeWarns() {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0, Kind.PAUSE_TRAVEL, 0);
        for (int x = 1; x <= 3; x++) {
            s.stitch(x, 0, Kind.RUN, 0);
        }
        for (int x = 6; x <= 18; x += 3) {
            s.stitch(x, 0, Kind.BRIDGE, 0);                  // 15 mm über Stoff
        }
        for (int x = 19; x <= 21; x++) {
            s.stitch(x, 0, Kind.RUN, 0);
        }
        s.add(StitchList.END, 21, 0, Kind.PAUSE_TRAVEL, 0);
        Plan plan = new Plan(s, List.of(new Plan.Thread(0, "Schwarz", 0)));
        Machine m = new Machine();
        Stats.compute(plan, m, null);
        Check.isTrue(plan.warnings.stream().anyMatch(w -> w.contains("am Stück sichtbar")
                && w.contains("„Brücken nähen bis“ (10 mm)")), "Warnung: " + plan.warnings);
        Plan relaxed = new Plan(s, List.of(new Plan.Thread(0, "Schwarz", 0)));
        m.maxBridgeMm = 20;
        Stats.compute(relaxed, m, null);
        Check.isTrue(relaxed.warnings.isEmpty(), "unter der Grenze keine Warnung: " + relaxed.warnings);
        Plan off = new Plan(s, List.of(new Plan.Thread(0, "Schwarz", 0)));
        m.maxBridgeMm = 0;
        Stats.compute(off, m, null);
        Check.isTrue(off.warnings.isEmpty(), "0 = keine Grenze: " + off.warnings);
    }

    public void testHoopOverflowAndCorners() {
        Machine m = new Machine();   // 190 × 130 mm, Ecken 15 mm
        Plan wide = line(new double[][]{{0, 0}, {200, 10}});
        Map<String, Object> st = Stats.compute(wide, m, null);
        Check.equal(false, st.get("fitsHoop"), "zu breit");
        Check.near(10.0, num(st, "overflowXmm"), 1e-9, "10 mm zu breit");
        Check.near(0, num(st, "overflowYmm"), 0, "Höhe passt");
        Check.isTrue(wide.warnings.stream().anyMatch(w -> w.contains("größer als der Rahmen")), "Warnung Größe");

        Plan corner = line(new double[][]{{0, 0}, {190, 130}});
        st = Stats.compute(corner, m, null);
        Check.equal(false, st.get("fitsHoop"), "Einstich in der Rahmenecke");
        Check.near(0, num(st, "overflowXmm"), 0, "Breite passt genau");
        Check.isTrue(corner.warnings.stream().anyMatch(w -> w.contains("abgerundeten Ecken")), "Warnung Ecke");

        Plan diamond = line(new double[][]{{95, 0}, {190, 65}, {95, 130}, {0, 65}});
        Check.equal(true, Stats.compute(diamond, m, null).get("fitsHoop"), "Raute passt");
        Check.isTrue(diamond.warnings.isEmpty(), "keine Warnung");
    }

    public void testIdempotent() {
        Plan plan = line(new double[][]{{0, 0}, {200, 10}});
        Stats.compute(plan, new Machine(), null);
        int warnings = plan.warnings.size();
        int keys = plan.stats.size();
        Stats.compute(plan, new Machine(), null);
        Check.equal(warnings, plan.warnings.size(), "keine doppelten Warnungen");
        Check.equal(keys, plan.stats.size(), "gleiche Schlüssel");
    }

    public void testEmptyPlan() {
        Plan plan = new Plan(new StitchList(), List.of());
        Map<String, Object> st = Stats.compute(plan, new Machine(), null);
        Check.equal(0, st.get("needles"), "keine Einstiche");
        Check.equal(List.of(), st.get("bbox"), "keine Begrenzung");
        Check.equal(0L, st.get("estimatedSeconds"), "keine Zeit");
        Check.isTrue(plan.warnings.isEmpty(), "keine Warnung für leeren Plan");
    }

    /** Ein Faden durch die Punkte (erster als Anfangssprung, Rest als lange Stiche — nur für Größe). */
    private static Plan line(double[][] pts) {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, pts[0][0], pts[0][1], Kind.PAUSE_TRAVEL, 0);
        for (int i = 1; i < pts.length; i++) {
            s.add(StitchList.JUMP, pts[i][0], pts[i][1], Kind.PAUSE_TRAVEL, 0);
        }
        return new Plan(s, List.of(new Plan.Thread(0, "Schwarz", 0)));
    }

    private static double num(Map<?, ?> m, String key) {
        return ((Number) m.get(key)).doubleValue();
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
