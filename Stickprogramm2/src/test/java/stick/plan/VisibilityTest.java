package stick.plan;

import java.util.List;
import stick.stitch.Kind;
import stick.testkit.Check;

public class VisibilityTest {

    private static final double EPS = 1e-6;

    public void testDemoTravelHiddenOnTop() {
        Visibility.Result r = Visibility.classify(StatsFixtures.demo());
        Check.near(2.15, r.mm(Kind.TRAVEL, Visibility.HIDDEN), EPS, "Verbindung verdeckt");
        Check.near(2.85, r.mm(Kind.TRAVEL, Visibility.ON_TOP), EPS, "Verbindung obenauf");
        Check.near(0, r.mm(Kind.TRAVEL, Visibility.BARE), EPS, "Verbindung blank");
        Check.near(5.0, r.totalMm(Kind.TRAVEL), EPS, "Verbindung gesamt");
    }

    public void testDemoBridgeHiddenByLaterColour() {
        Visibility.Result r = Visibility.classify(StatsFixtures.demo());
        Check.near(3.0, r.mm(Kind.BRIDGE, Visibility.HIDDEN), EPS, "Brücke verdeckt (Anschluss, B, Rot)");
        Check.near(0, r.mm(Kind.BRIDGE, Visibility.ON_TOP), EPS, "Brücke obenauf");
        Check.near(1.0, r.mm(Kind.BRIDGE, Visibility.BARE), EPS, "Brücke blank");
        Check.near(2.15 + 3.0, r.hiddenMm(), EPS, "verdeckt gesamt");
        Check.near(2.85, r.onTopMm(), EPS, "obenauf gesamt");
        Check.near(1.0, r.bareMm(), EPS, "blank gesamt");
        // Das längste sichtbare Stück: 2,7 mm zurück auf Reihe 1 plus 0,15 mm am Anfang des Abstiegs.
        Check.near(2.85, r.longestVisibleMm(), EPS, "längstes sichtbares Stück");
    }

    public void testPauseTravelSeparate() {
        Plan plan = StatsFixtures.demo();
        double[] afterTrim = new double[3];
        Visibility.Result r = Visibility.classify(plan.stitches, (entry, ax, ay, bx, by, cls) -> {
            if (entry == 21) {
                afterTrim[cls] += Math.hypot(bx - ax, by - ay);
            }
        });
        Check.near(20 + StatsFixtures.colorChangeJumpMm(), r.totalMm(Kind.PAUSE_TRAVEL), EPS, "Pausenfahrt gesamt");
        // Anschluss an Insel B (0,25) und Anfang von Insel C (0,25) verdeckt, dazwischen Stoff.
        Check.near(0.5, afterTrim[Visibility.HIDDEN], EPS, "Sprung nach Schnitt verdeckt");
        Check.near(0, afterTrim[Visibility.ON_TOP], EPS, "Sprung nach Schnitt obenauf");
        Check.near(19.5, afterTrim[Visibility.BARE], EPS, "Sprung nach Schnitt blank");
        Check.near(5.15, r.hiddenMm(), EPS, "Pausenfahrten zählen nicht bei TRAVEL/BRIDGE");
    }

    public void testSinkPiecesAddUp() {
        Plan plan = StatsFixtures.demo();
        double[] sum = new double[3];
        int[] pieces = new int[1];
        Visibility.Result r = Visibility.classify(plan.stitches, (entry, ax, ay, bx, by, cls) -> {
            if (plan.stitches.kind(entry) != Kind.PAUSE_TRAVEL) {
                sum[cls] += Math.hypot(bx - ax, by - ay);
                pieces[0]++;
            }
        });
        Check.near(r.hiddenMm(), sum[Visibility.HIDDEN], EPS, "Stücke verdeckt");
        Check.near(r.onTopMm(), sum[Visibility.ON_TOP], EPS, "Stücke obenauf");
        Check.near(r.bareMm(), sum[Visibility.BARE], EPS, "Stücke blank");
        // travel1: verdeckt|obenauf, travel2: obenauf|verdeckt, je Brückenstich verdeckt|blank|verdeckt.
        Check.equal(2 + 2 + 3 + 3, pieces[0], "Stückzahl");
    }

    public void testTravelOffRowOntoFabric() {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0, Kind.PAUSE_TRAVEL, 0);
        s.stitch(3, 0, Kind.FILL, 0);
        s.stitch(3, 2.0, Kind.TRAVEL, 0);
        s.add(StitchList.END, 3, 2.0, Kind.PAUSE_TRAVEL, 0);
        Visibility.Result r = Visibility.classify(s, null);
        // Zellen y = 0 … 0,2 liegen im Faden der Reihe (Anschluss), der Rest auf Stoff.
        Check.near(0.25, r.hiddenMm(), EPS, "Anschluss");
        Check.near(0, r.onTopMm(), EPS, "obenauf");
        Check.near(1.75, r.bareMm(), EPS, "blank");
        Check.near(1.75, r.longestVisibleMm(), EPS, "längstes Stück");
    }

    public void testLaterRowsHideTravelCompletely() {
        // Verbindung vom Anfang (ohne Naht davor, kein Anschluss) quer durch die Fläche, dann die Reihen.
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0, Kind.PAUSE_TRAVEL, 0);
        s.stitch(2, 2.0, Kind.TRAVEL, 0);
        for (int k = 0; k <= 5; k++) {
            double y = 2.0 - 0.4 * k;
            s.stitch(k % 2 == 0 ? 0 : 3, y, Kind.FILL, 0);
            s.stitch(k % 2 == 0 ? 3 : 0, y, Kind.FILL, 0);
        }
        Visibility.Result r = Visibility.classify(s, null);
        Check.near(Math.hypot(2, 2), r.hiddenMm(), EPS, "ganz verdeckt");
        Check.near(0, r.longestVisibleMm(), EPS, "nichts sichtbar");
    }

    public void testNarrowGapClosedWideGapStays() {
        // Senkrechte Verbindung bei x = 1,5 unter späteren waagrechten Reihen y = 0 … 2,0 (Abstand 0,4).
        // Fehlt Reihe 1,2, bleiben die Zellen y = 1,1…1,3 frei: 0,3 mm, beidseits verdeckt → Sprenkel.
        Visibility.Result narrow = Visibility.classify(travelUnderRows(1.2), null);
        Check.near(2.0, narrow.hiddenMm(), EPS, "schmale Lücke gilt als verdeckt");
        Check.near(0, narrow.longestVisibleMm(), EPS, "nichts sichtbar");
        // Fehlen 1,2 und 1,6, sind es die Zellen 1,1…1,7: 0,7 mm blank.
        Visibility.Result wide = Visibility.classify(travelUnderRows(1.2, 1.6), null);
        Check.near(0.7, wide.bareMm(), EPS, "breite Lücke bleibt blank");
        Check.near(1.3, wide.hiddenMm(), EPS, "Rest verdeckt");
        Check.near(0.7, wide.longestVisibleMm(), EPS, "längstes Stück");
    }

    /** Verbindung (1,5 | 0) → (1,5 | 2), danach Reihen x 0…3 bei y = 0 … 2,0 ohne {@code missing}. */
    private static StitchList travelUnderRows(double... missing) {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 1.5, 0, Kind.PAUSE_TRAVEL, 0);
        s.stitch(1.5, 2.0, Kind.TRAVEL, 0);
        rows:
        for (int k = 0; k <= 5; k++) {
            double y = 0.4 * k;
            for (double m : missing) {
                if (Math.abs(m - y) < 1e-9) {
                    continue rows;
                }
            }
            s.add(StitchList.JUMP, 0, y, Kind.PAUSE_TRAVEL, 0);
            s.stitch(3, y, Kind.FILL, 0);
        }
        return s;
    }

    public void testIndependentOfLayerNumbers() {
        Plan plan = StatsFixtures.demo();
        StitchList same = new StitchList();
        for (int i = 0; i < plan.stitches.size(); i++) {
            same.add(plan.stitches.cmd(i), plan.stitches.x(i), plan.stitches.y(i), plan.stitches.kind(i), 7);
        }
        Visibility.Result a = Visibility.classify(plan);
        Visibility.Result b = Visibility.classify(same, null);
        Check.near(a.hiddenMm(), b.hiddenMm(), 0, "verdeckt");
        Check.near(a.bareMm(), b.bareMm(), 0, "blank");
    }

    public void testEmpty() {
        Visibility.Result r = Visibility.classify(new Plan(new StitchList(), List.of()));
        Check.near(0, r.hiddenMm() + r.onTopMm() + r.bareMm(), 0, "leer");
        StitchList one = new StitchList();
        one.add(StitchList.JUMP, 5, 5, Kind.PAUSE_TRAVEL, 0);
        Check.near(0, Visibility.classify(one, null).totalMm(Kind.PAUSE_TRAVEL), 0, "ein Einstich");
    }

    /** 150 × 150 mm Tatami mit 0,5-mm-Stichen und einer Verbindung je Reihe: ~115 000 Einstiche. */
    public void testPerformance() {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0, Kind.PAUSE_TRAVEL, 0);
        int rows = 375;
        for (int r = 0; r < rows; r++) {
            double y = r * 0.4;
            boolean right = r % 2 == 0;
            for (int k = 1; k <= 300; k++) {
                s.stitch(right ? k * 0.5 : 150 - k * 0.5, y, Kind.FILL, 0);
            }
            if (r + 1 < rows) {
                s.stitch(right ? 148 : 2, y + 0.4, Kind.TRAVEL, 0);
                s.stitch(right ? 150 : 0, y + 0.4, Kind.TRAVEL, 0);
            }
        }
        Visibility.classify(s, null);
        long t0 = System.nanoTime();
        Visibility.Result r = Visibility.classify(s, null);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.printf("  Sichtbarkeit: %d Einstiche, %.0f mm Verbindungen, %d ms%n", s.needleCount(),
                r.totalMm(Kind.TRAVEL), ms);
        Check.atMost(1500, ms, "Laufzeit (ms)");
    }
}
