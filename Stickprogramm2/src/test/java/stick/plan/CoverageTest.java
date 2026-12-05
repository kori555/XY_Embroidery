package stick.plan;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import stick.image.LabelMap;
import stick.raster.Grid;
import stick.settings.FillType;
import stick.settings.LayerOverride;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.testkit.Check;

/**
 * Abdeckung auf einem 6 × 4 mm großen Raster (10 px/mm): Schwarz ist ein Rechteck 3 × 2 mm
 * (600 px, Pixelmitten x 0,05…2,95, y 0,05…1,95), Rot eine 1 px dünne Linie 4 mm lang
 * (Pixelmitten y 3,05, x 0,05…3,95).
 */
public class CoverageTest {

    public void testFullRowsAndHalfLine() {
        List<Coverage.Layer> r = Coverage.check(plan(true, 2.0), labels(false), null);
        Check.equal(2, r.size(), "zwei Farben");
        Coverage.Layer black = r.get(0);
        Check.equal(0, black.layer(), "Schwarz ist Ebene 0");
        Check.equal(600, black.areaPixels(), "Fläche");
        Check.equal(600, black.areaCovered(), "Reihen im Abstand 0,4 decken alles");
        Check.equal(0, black.linePixels(), "keine Linie");
        Coverage.Layer red = r.get(1);
        Check.equal(40, red.linePixels(), "die dünne Linie ist ihr eigenes Skelett");
        // Laufstich 0…2 mm: getroffen sind Pixelmitten bis 2,0 + 0,3 = 2,3 mm, also 0,05…2,25.
        Check.equal(23, red.lineCovered(), "Linie halb getroffen");
        Check.near(0.575, red.fraction(), 1e-12, "Anteil Linie");
        List<String> w = Coverage.warnings(r);
        Check.equal(1, w.size(), "eine Warnung: " + w);
        Check.isTrue(w.get(0).contains("Rot") && w.get(0).contains("57,5 %"), w.get(0));
    }

    public void testMissingRowLeavesGap() {
        List<Coverage.Layer> r = Coverage.check(plan(false, 4.0), labels(false), null);
        Coverage.Layer black = r.get(0);
        // Ohne Reihe y = 1,0 liegen die Pixelzeilen 0,95 und 1,05 je 0,35 mm von den Nachbarreihen.
        Check.equal(540, black.areaCovered(), "zwei Pixelzeilen frei");
        Check.near(0.9, black.fraction(), 1e-12, "Anteil");
        Check.equal(40, r.get(1).lineCovered(), "Linie ganz getroffen");
        List<String> w = Coverage.warnings(r);
        Check.equal(List.of("Farbe „Schwarz“: nur 90,0 % der Fläche sind bestickt — dort scheint der Stoff durch."),
                w, "Warnung");
    }

    public void testIslandWithoutThread() {
        List<Coverage.Layer> r = Coverage.check(plan(true, 4.0), labels(true), null);
        Coverage.Layer black = r.get(0);
        Check.equal(625, black.areaPixels(), "Rechteck + Quadrat 5 × 5 px");
        Check.equal(600, black.areaCovered(), "das Quadrat hat keinen Faden");
    }

    /**
     * Eine dünne Linieninsel, durch die der Laufstich nur mit Sehnen läuft, deren Mitten
     * außerhalb liegen: Sie gehört trotzdem zur Linienprüfung (früher: „0,0 % der Fläche“).
     */
    public void testIslandCrossedOnlyByRunChords() {
        Grid g = new Grid(60, 40, 10);
        int[] lab = new int[g.size()];
        Arrays.fill(lab, -1);
        for (int i = 0; i < 40; i++) {
            lab[30 * 60 + i] = 0;                       // Linie y 3,05, x 0,05…3,95
        }
        for (int j = 0; j < 20; j++) {
            lab[j * 60 + 50] = 0;                       // Insel x 5,05, y 0,05…1,95
        }
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 3.05, Kind.PAUSE_TRAVEL, 0);
        for (int x = 1; x <= 4; x++) {
            s.stitch(x, 3.05, Kind.RUN, 0);
        }
        s.stitch(5.05, 0.2, Kind.RUN, 0);                // Mitte (4,5; 1,6): Stoff
        s.stitch(5.05, 3.9, Kind.RUN, 0);                // Mitte (5,05; 2,05): Stoff, quert die Insel
        s.add(StitchList.END, 5.05, 3.9, Kind.PAUSE_TRAVEL, 0);
        Plan plan = new Plan(s, List.of(new Plan.Thread(StatsFixtures.BLACK, "Schwarz", 0)));
        Coverage.Layer r = Coverage.check(plan, LabelMap.of(g, lab, new int[]{StatsFixtures.BLACK}), null).get(0);
        Check.equal(0, r.areaPixels(), "keine Fläche geprüft");
        Check.equal(r.linePixels(), r.lineCovered(), "beide Linien getroffen");
        Check.equal(List.of(), Coverage.warnings(List.of(r)), "keine Warnung");
    }

    public void testSettingsDecideTheCheck() {
        Settings s = new Settings();
        s.style.fill = FillType.TATAMI;
        LayerOverride red = new LayerOverride();
        red.rgb = StatsFixtures.RED;
        red.style = s.style.copy();
        red.style.fill = FillType.OUTLINE;
        s.layers.add(red);
        List<Coverage.Layer> r = Coverage.check(plan(true, 2.0), labels(false), s);
        Check.equal(1, r.size(), "„Nur Kontur“ wird nicht geprüft");
        red.style.fill = FillType.CENTERLINE;
        r = Coverage.check(plan(true, 2.0), labels(false), s);
        Check.equal(23, r.get(1).lineCovered(), "Mittellinie → Linienprüfung");
        s.style.fill = FillType.CENTERLINE;
        r = Coverage.check(plan(true, 2.0), labels(false), s);
        Check.equal(0, r.get(0).areaPixels(), "Stichart schlägt Faden: Schwarz als Linie geprüft");
        Check.isTrue(r.get(0).linePixels() > 0, "Skelett des Rechtecks");
    }

    public void testShortSpurIsNotPartOfTheLine() {
        // 3 px breiter Balken (y 3,05…3,25) mit einem 0,5 mm hohen, 1 px breiten Höcker in der Mitte:
        // sein Skelettast (≈ 0,6 mm) liegt bis 0,6 mm neben dem Laufstich, ist aber kürzer als 0,8 mm.
        Grid g = new Grid(60, 40, 10);
        int[] lab = new int[g.size()];
        Arrays.fill(lab, -1);
        for (int j = 30; j <= 32; j++) {
            for (int i = 0; i < 40; i++) {
                lab[j * 60 + i] = 0;
            }
        }
        for (int j = 25; j < 30; j++) {
            lab[j * 60 + 20] = 0;
        }
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 3.15, Kind.PAUSE_TRAVEL, 0);
        for (int x = 1; x <= 4; x++) {
            s.stitch(x, 3.15, Kind.RUN, 0);
        }
        Plan plan = new Plan(s, List.of(new Plan.Thread(StatsFixtures.BLACK, "Schwarz", 0)));
        Coverage.Layer r = Coverage.check(plan, LabelMap.of(g, lab, new int[]{StatsFixtures.BLACK}), null).get(0);
        Check.isTrue(r.linePixels() >= 30 && r.linePixels() <= 40, "nur die Mittellinie: " + r.linePixels());
        Check.equal(r.linePixels(), r.lineCovered(), "ganz getroffen");
    }

    public void testStatsAddsCoverage() {
        Plan plan = plan(true, 2.0);
        Map<String, Object> st = Stats.compute(plan, new Settings(), labels(false));
        List<?> cov = (List<?>) st.get("coverage");
        Check.equal(2, cov.size(), "je Farbe ein Eintrag");
        Map<?, ?> red = (Map<?, ?>) cov.get(1);
        Check.equal("Rot", red.get("name"), "Name");
        Check.near(0.575, ((Number) red.get("lineFraction")).doubleValue(), 1e-12, "Linie");
        Check.near(0.575, ((Number) st.get("coverageMin")).doubleValue(), 1e-12, "Minimum");
        Check.isTrue(plan.warnings.stream().anyMatch(w -> w.contains("Laufstich trifft nur 57,5 %")),
                "Warnung im Plan: " + plan.warnings);
    }

    /**
     * Schwarz: Reihen y = 0,2 … 1,8 (Abstand 0,4) über x 0…3, ohne die Reihe y = 1,0 wenn
     * {@code allRows} falsch ist (dann eine Verbindung an ihrer Stelle). Rot: Laufstich auf der
     * Linie von x = 0 bis {@code runTo}.
     */
    private static Plan plan(boolean allRows, double runTo) {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0.2, Kind.PAUSE_TRAVEL, 0);
        s.stitch(3, 0.2, Kind.FILL, 0);
        s.stitch(3, 0.6, Kind.FILL, 0);
        s.stitch(0, 0.6, Kind.FILL, 0);
        if (allRows) {
            s.stitch(0, 1.0, Kind.FILL, 0);
            s.stitch(3, 1.0, Kind.FILL, 0);
            s.stitch(3, 1.4, Kind.FILL, 0);
            s.stitch(0, 1.4, Kind.FILL, 0);
            s.stitch(0, 1.8, Kind.FILL, 0);
            s.stitch(3, 1.8, Kind.FILL, 0);
        } else {
            s.stitch(0, 1.4, Kind.TRAVEL, 0);
            s.stitch(3, 1.4, Kind.FILL, 0);
            s.stitch(3, 1.8, Kind.FILL, 0);
            s.stitch(0, 1.8, Kind.FILL, 0);
        }
        s.add(StitchList.COLOR_CHANGE, s.x(s.size() - 1), s.y(s.size() - 1), Kind.PAUSE_TRAVEL, 1);
        s.add(StitchList.JUMP, 0, 3.05, Kind.PAUSE_TRAVEL, 1);
        for (double x = 1; x <= runTo + 1e-9; x += 1) {
            s.stitch(x, 3.05, Kind.RUN, 1);
        }
        s.add(StitchList.END, runTo, 3.05, Kind.PAUSE_TRAVEL, 1);
        return new Plan(s, List.of(new Plan.Thread(StatsFixtures.BLACK, "Schwarz", 0),
                new Plan.Thread(StatsFixtures.RED, "Rot", 1)));
    }

    /** Rechteck (Schwarz), Linie (Rot), optional ein fadenloses schwarzes Quadrat bei x 5…5,5. */
    private static LabelMap labels(boolean extraSquare) {
        Grid g = new Grid(60, 40, 10);
        int[] lab = new int[g.size()];
        Arrays.fill(lab, -1);
        for (int j = 0; j < 20; j++) {
            for (int i = 0; i < 30; i++) {
                lab[j * 60 + i] = 0;
            }
        }
        for (int i = 0; i < 40; i++) {
            lab[30 * 60 + i] = 1;
        }
        if (extraSquare) {
            for (int j = 0; j < 5; j++) {
                for (int i = 50; i < 55; i++) {
                    lab[j * 60 + i] = 0;
                }
            }
        }
        return LabelMap.of(g, lab, new int[]{StatsFixtures.BLACK, StatsFixtures.RED});
    }
}
