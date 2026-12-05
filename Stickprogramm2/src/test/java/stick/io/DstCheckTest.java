package stick.io;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import stick.plan.StitchList;
import stick.settings.Machine;
import stick.stitch.Kind;
import stick.testkit.Check;

public class DstCheckTest {

    public DstCheckTest() {
    }

    private static DstCheck.Report check(StitchList s, Machine m) {
        return DstCheck.analyze(DstReader.decode(DstWriter.encode(s, "t", false)), m);
    }

    private static boolean mentions(List<String> problems, String text) {
        return problems.stream().anyMatch(p -> p.contains(text));
    }

    /** Ein sauber geplantes Muster mit zwei Schneide-Pausen: keine Probleme, Pausen-Fahrten von Hand. */
    public void testCleanPlanHasNoProblems() {
        DstCheck.Report r = check(IoFixtures.roundtripPlans().get("trimjump").stitches, new Machine());
        Check.equal(List.of(), r.problems, "Probleme");
        Check.equal(2, r.trims, "zwei Schnitte");
        Check.equal(0, r.colorChanges, "keine Farbwechsel");
        Check.equal(6, r.handMoves, "je 35 mm = 3 Sprünge nach den beiden Schnitten");
        Check.atMost(35, r.maxMoveUnits, "längste Bewegung");
        Check.isTrue(r.hasEnd, "END");
        Check.near(r.needles * 0.1, r.seconds, 1e-9, "Zeit bei 600/min");
    }

    public void testColorChangesCountedAndTravelAfterThemIsHandMove() {
        DstCheck.Report r = check(IoFixtures.roundtripPlans().get("colors2").stitches, new Machine());
        Check.equal(2, r.colorChanges, "Farbwechsel");
        Check.equal(0, r.trims, "keine Schnitte");
        Check.equal(List.of(), r.problems, "Probleme");
        Check.equal(3, r.handMoves, "25 mm nach dem ersten Farbwechsel = 3 Sprünge");
    }

    public void testUnintendedTrimIsReported() {
        DstCheck.Report r = DstCheck.analyze(DstReader.decode(DstWriter.encode(
                RoundtripDump.checkOnlyPlans().get("unpaused3").stitches, "u", false)), new Machine());
        Check.isTrue(mentions(r.problems, "Ungewollte Schneide-Pause bei Datensatz 3"), "gemeldet: " + r.problems);
        DstCheck.Report two = check(RoundtripDump.checkOnlyPlans().get("unpaused2").stitches, new Machine());
        Check.isFalse(mentions(two.problems, "Schnitt"), "2 Sprünge sind kein Schnitt: " + two.problems);
        Check.isTrue(mentions(two.problems, "länger als erlaubt"), "aber 5-mm-Sprünge mit voller Geschwindigkeit");
    }

    public void testLongStitchAgainstMachineLimit() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(3.5, 0, Kind.FILL, 0);
        s.stitch(3.5, 3.6, Kind.FILL, 0);
        Machine m = new Machine();
        DstCheck.Report r = check(s, m);
        Check.equal(1, r.movesOverLimit, "3,6 mm > 3,5 mm bei 600/min");
        Check.equal(36, r.maxMoveUnits, "längste Bewegung");
        Check.isTrue(mentions(r.problems, "die erste steht bei Datensatz 3"), "Stelle genannt: " + r.problems);
        m.spm = 500;
        Check.equal(List.of(), check(s, m).problems, "bei 500/min erlaubt (4,27 mm)");
    }

    /** Das Backend legt ≥ 2 Anfangssprünge auf ihr Ziel; die Anfahrt zählt nie gegen die Grenze. */
    public void testLeadingChainIsNotAMove() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.TIE, 0);
        s.stitch(1, 0, Kind.FILL, 0);
        s.stitch(1, 1, Kind.FILL, 0);
        s.add(StitchList.TRIM, 1, 1, Kind.FILL, 0);
        s.add(StitchList.JUMP, 60, 40, Kind.PAUSE_TRAVEL, 0);
        s.stitch(60, 41, Kind.FILL, 0);
        DstCheck.Report r = check(s, new Machine());
        Check.equal(List.of(), r.problems, "Probleme");
        Check.equal(0, r.movesOverLimit, "Anfahrt (3 Sprünge) nicht gezählt");
    }

    public void testMissingEndAndRecordsAfterEnd() {
        byte[] f = DstWriter.encode(IoFixtures.roundtripPlans().get("lines").stitches, "l", false);
        DstCheck.Report cut = DstCheck.analyze(DstReader.decode(Arrays.copyOf(f, f.length - 3)), new Machine());
        Check.isTrue(mentions(cut.problems, "ohne Endbefehl"), "fehlendes END: " + cut.problems);
        DstCheck.Report more = DstCheck.analyze(DstReader.decode(Arrays.copyOf(f, f.length + 3)), new Machine());
        Check.isTrue(mentions(more.problems, "Nach dem Endbefehl"), "Daten nach END: " + more.problems);
    }

    public void testHoopSizeAndRoundedCorners() {
        StitchList wide = new StitchList();
        IoFixtures.run(wide, 0, 0, 200, 0, 3.0, true, Kind.RUN, 0);
        DstCheck.Report r = check(wide, new Machine());
        Check.isTrue(mentions(r.problems, "passt nicht in den Rahmen „R1 mit backup“"), "zu breit: " + r.problems);

        // 188 × 128 mm passt ins Rechteck 190 × 130, aber die Ecke liegt außerhalb des 15-mm-Radius.
        StitchList corner = new StitchList();
        IoFixtures.run(corner, 0, 0, 188, 0, 3.0, true, Kind.RUN, 0);
        IoFixtures.run(corner, 188, 0, 188, 128, 3.0, false, Kind.RUN, 0);
        DstCheck.Report c = check(corner, new Machine());
        Check.isTrue(mentions(c.problems, "abgerundete Ecke"), "Ecke: " + c.problems);
        Check.near(188.0, c.widthMm, 1e-9, "Breite");
        Check.near(128.0, c.heightMm, 1e-9, "Höhe");

        StitchList inside = new StitchList();
        IoFixtures.run(inside, 0, 0, 150, 0, 3.0, true, Kind.RUN, 0);
        IoFixtures.run(inside, 150, 0, 150, 100, 3.0, false, Kind.RUN, 0);
        Check.equal(List.of(), check(inside, new Machine()).problems, "150 × 100 passt");
    }

    /** Bytes, gelesenes Ergebnis und Datei liefern denselben Bericht — ohne Temp-Datei für Hochgeladenes. */
    public void testBytesResultAndFileAgree() throws IOException {
        StitchList s = RoundtripDump.checkOnlyPlans().get("unpaused3").stitches;
        byte[] data = DstWriter.encode(s, "b", false);
        Path f = Files.createTempFile("stick-dstcheck-", ".dst");
        try {
            Files.write(f, data);
            DstCheck.Report file = DstCheck.analyze(f, new Machine());
            DstCheck.Report bytes = DstCheck.analyze(data, new Machine());
            DstCheck.Report raw = DstCheck.analyze(DstReader.decode(data), new Machine());
            for (DstCheck.Report r : List.of(bytes, raw)) {
                Check.equal(file.problems, r.problems, "Probleme");
                Check.equal(file.needles, r.needles, "Einstiche");
                Check.equal(file.trims, r.trims, "Schnitte");
                Check.equal(file.maxMoveUnits, r.maxMoveUnits, "längste Bewegung");
                Check.equal(file.movesOverLimit, r.movesOverLimit, "über der Grenze");
            }
            Check.isFalse(file.problems.isEmpty(), "Fixture hat Probleme");
            Check.equal(file.problems, DstCheck.check(data, new Machine()), "check(byte[])");
        } finally {
            Files.deleteIfExists(f);
        }
    }

    public void testEmptyFile() {
        DstCheck.Report r = check(new StitchList(), new Machine());
        Check.isTrue(mentions(r.problems, "keine Stiche"), "leer: " + r.problems);
    }
}
