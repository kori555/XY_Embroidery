package stick.plan;

import stick.settings.Machine;
import stick.stitch.Kind;
import stick.testkit.Check;

public class SafetyTest {

    private static StitchList list(double[][] rows) {
        StitchList l = new StitchList();
        for (double[] r : rows) {
            l.add((byte) r[0], r[1], r[2], (byte) r[3], 0);
        }
        return l;
    }

    private static final double S = StitchList.STITCH;
    private static final double J = StitchList.JUMP;
    private static final double F = Kind.FILL;
    private static final double T = Kind.TIE;

    public void testSplitsLongStitchOnGrid() {
        Machine m = new Machine();
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 10.04, 0.01, F}, {S, 11, 0, F}});
        Safety.Result r = Safety.apply(in, m);
        Check.equal(1, r.splitMoves(), "ein Stich geteilt");
        StitchList out = r.stitches();
        Check.equal(5, out.size(), "100 Einheiten → 3 Stücke");
        for (int i = 1; i < out.size(); i++) {
            long dx = Math.round(out.x(i) * 10) - Math.round(out.x(i - 1) * 10);
            Check.atMost(m.maxStepUnits(), Math.abs(dx), "Stück ≤ Grenze");
            Check.near(Math.round(out.x(i) * 10) / 10.0, out.x(i), 1e-12, "auf dem 0,1-mm-Raster");
        }
    }

    public void testJumpsAndPausesUntouched() {
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 1, 0, F}, {StitchList.TRIM, 1, 0, F},
                {J, 50, 0, Kind.PAUSE_TRAVEL}, {S, 51, 0, F}, {StitchList.COLOR_CHANGE, 51, 0, F},
                {J, 90, 40, Kind.PAUSE_TRAVEL}, {S, 91, 40, F}, {StitchList.END, 91, 40, F}});
        Safety.Result r = Safety.apply(in, new Machine());
        StitchList out = r.stitches();
        Check.equal(0, r.splitMoves(), "Sprünge werden nie geteilt");
        Check.equal(in.size(), out.size(), "nichts entfernt");
        for (int i = 0; i < in.size(); i++) {
            Check.equal(in.cmd(i), out.cmd(i), "Befehl " + i);
        }
    }

    public void testDuplicatesDroppedExceptTiesAndTrimAnchor() {
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 1, 0, F}, {S, 1.02, 0, F}, {S, 2, 0, F},
                {S, 2.8, 0, T}, {S, 2, 0, T}, {S, 2, 0, T}, {S, 2, 0, F}, {StitchList.TRIM, 2, 0, F},
                {StitchList.END, 2, 0, F}});
        Safety.Result r = Safety.apply(in, new Machine());
        StitchList out = r.stitches();
        Check.equal(1, r.removedDuplicates(), "nur der Füllpunkt auf gleicher Stelle");
        Check.equal(StitchList.STITCH, out.cmd(out.size() - 3), "Stich vor dem Schnitt bleibt");
        Check.equal(StitchList.TRIM, out.cmd(out.size() - 2), "Schnitt bleibt");
        int ties = 0;
        for (int i = 0; i < out.size(); i++) {
            ties += out.kind(i) == Kind.TIE ? 1 : 0;
        }
        Check.equal(3, ties, "Vernähstiche bleiben, auch doppelte");
    }

    public void testMergesShortButKeepsTurnsAndTies() {
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 2, 0, F}, {S, 2.1, 0, F}, {S, 4, 0, F},
                {S, 4.2, 0, F}, {S, 2, 0.4, F}, {S, 2.2, 0.4, T}, {S, 4, 0.4, F}, {StitchList.END, 4, 0.4, F}});
        Safety.Result r = Safety.apply(in, new Machine());
        StitchList out = r.stitches();
        Check.equal(1, r.mergedShort(), "ein kurzer Stich verschmolzen");
        Check.equal(8, out.size(), "2,1 fällt weg");
        // Die Wende bei 4,2 bleibt; sie ist der Rand des Musters, also rückt der Punkt davor
        // (4 → 3,9), bis der Stich 0,3 mm lang ist.
        Check.near(3.9, out.x(2), 1e-12, "direkt 2 → 3,9");
        Check.near(4.2, out.x(3), 1e-12, "Wende (Richtungswechsel) bleibt am Rand");
        Check.equal(1, r.lengthenedShort(), "ein Stich verlängert");
        Check.equal(Kind.TIE, out.kind(5), "Vernähstich bleibt");
        Check.near(2.2, out.x(5), 1e-12, "Vernähstich unverschoben");
    }

    public void testLengthensShortStitchAfterTieButNeverMovesTies() {
        // Vernähen am Anfang, dann ein 0,2 mm kurzer erster Stich: Er wird verlängert, die
        // Vernähstiche und ihr Ankerpunkt bleiben.
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 0.8, 0, T}, {S, 0, 0, T}, {S, 0.8, 0, T},
                {S, 0, 0, T}, {S, 0.2, 0, F}, {S, 3.6, 0, F}, {StitchList.END, 3.6, 0, F}});
        Safety.Result r = Safety.apply(in, new Machine());
        StitchList out = r.stitches();
        Check.equal(1, r.lengthenedShort(), "ein Stich verlängert");
        Check.near(0.3, out.x(5), 1e-12, "um 0,1 mm verschoben");
        for (int i = 0; i < 5; i++) {
            Check.near(in.x(i), out.x(i), 1e-12, "Vernähen unverändert " + i);
        }
        // Liegt der kurze Stich zwischen zwei Ankerpunkten (Vernähen, Schnitt, Vernähen),
        // bleibt er, wie er ist.
        StitchList anchors = list(new double[][]{{J, 0, 0, F}, {S, 0.8, 0, T}, {S, 0, 0, T}, {S, 0.8, 0, T},
                {S, 0, 0, T}, {StitchList.TRIM, 0, 0, F}, {S, 0.2, 0, Kind.PAUSE_TRAVEL}, {S, 1.0, 0, T},
                {S, 0.2, 0, T}, {S, 1.0, 0, T}, {S, 0.2, 0, T}, {S, 2.2, 0, F}, {StitchList.END, 2.2, 0, F}});
        Safety.Result a = Safety.apply(anchors, new Machine());
        Check.equal(0, a.lengthenedShort(), "Anker der Vernähfolge bleibt");
        Check.near(0.2, a.stitches().x(6), 1e-12, "Anker unverschoben");
    }

    public void testLengthenNeverGrowsTheDesign() {
        // Kurze Wende ganz rechts: Sie darf nicht über x = 5 hinausrücken.
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 2.5, 0, F}, {S, 5, 0, F}, {S, 5, 0.2, F},
                {S, 2.5, 0.1, F}, {S, 0, 0.4, F}, {StitchList.END, 0, 0.4, F}});
        Safety.Result r = Safety.apply(in, new Machine());
        StitchList out = r.stitches();
        Check.equal(1, r.lengthenedShort(), "verlängert");
        double[] b = out.bounds();
        Check.near(5, b[2], 1e-12, "rechter Rand bleibt");
        Check.near(0, b[1], 1e-12, "oberer Rand bleibt");
        Check.near(0.4, b[3], 1e-12, "unterer Rand bleibt");
    }

    public void testLengthenRespectsLimitAndNeighbours() {
        Machine m = new Machine();
        double lim = m.maxStepUnits() / 10.0;
        // Kurzer Stich 0,2 mm, der nächste Stich genau an der Grenze: nur quer oder zurück ist Platz.
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 3, 0, F}, {S, 3.2, 0, F}, {S, 3.2 + lim, 0, F},
                {StitchList.END, 3.2 + lim, 0, F}});
        Safety.Result r = Safety.apply(in, m);
        StitchList out = r.stitches();
        long maxMove = 0;
        for (int i = 1; i < out.size() - 1; i++) {
            long dx = Math.abs(Math.round(out.x(i) * 10) - Math.round(out.x(i - 1) * 10));
            long dy = Math.abs(Math.round(out.y(i) * 10) - Math.round(out.y(i - 1) * 10));
            maxMove = Math.max(maxMove, Math.max(dx, dy));
            Check.atLeast(m.minStitchMm - 1e-9, Math.hypot(out.x(i) - out.x(i - 1), out.y(i) - out.y(i - 1)),
                    "kein kurzer Stich mehr, Bewegung " + i);
        }
        Check.atMost(m.maxStepUnits(), maxMove, "Grenze eingehalten");
        Check.equal(1, r.lengthenedShort(), "verlängert");
    }

    public void testMergeRespectsLimit() {
        StitchList in = list(new double[][]{{J, 0, 0, F}, {S, 3.0, 0, F}, {S, 3.1, 0, F}, {S, 6.6, 0, F}});
        Safety.Result r = Safety.apply(in, new Machine());
        Check.equal(0, r.mergedShort(), "zusammen zu lang: bleibt");
    }
}
