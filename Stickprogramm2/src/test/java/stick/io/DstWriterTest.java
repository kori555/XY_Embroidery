package stick.io;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;
import stick.testkit.Check;

public class DstWriterTest {

    public DstWriterTest() {
    }

    private static String hex(int[] b) {
        return String.format("%02x%02x%02x", b[0], b[1], b[2]);
    }

    /** Erwartete Bytes aus pyembroidery 1.5.1 {@code DstWriter.encode_record} (x, y mit y nach unten). */
    public void testRecordBytesMatchPyembroidery() {
        Object[][] cases = {
                {0, 0, StitchList.STITCH, "000003"}, {1, 0, StitchList.STITCH, "010003"},
                {-1, 0, StitchList.STITCH, "020003"}, {0, 1, StitchList.STITCH, "400003"},
                {0, -1, StitchList.STITCH, "800003"}, {121, 121, StitchList.STITCH, "555517"},
                {-121, -121, StitchList.STITCH, "aaaa2b"}, {40, -41, StitchList.STITCH, "555523"},
                {13, 14, StitchList.STITCH, "a59103"}, {2, 2, StitchList.JUMP, "824183"},
                {-4, -4, StitchList.JUMP, "828283"}, {121, -60, StitchList.JUMP, "2555a7"},
                {0, 0, StitchList.COLOR_CHANGE, "0000c3"}, {0, 0, StitchList.END, "0000f3"},
                {35, -35, StitchList.STITCH, "662403"}, {-50, 77, StitchList.JUMP, "81859b"}};
        int[] b = new int[3];
        for (Object[] c : cases) {
            DstWriter.encodeRecord((Integer) c[0], (Integer) c[1], (Byte) c[2], b);
            Check.equal(c[3], hex(b), "Datensatz " + c[0] + "," + c[1] + " Befehl " + c[2]);
        }
    }

    public void testEveryDeltaDecodesBack() {
        int[] b = new int[3];
        for (int dx = -121; dx <= 121; dx++) {
            for (int dy = -121; dy <= 121; dy++) {
                DstWriter.encodeRecord(dx, dy, StitchList.STITCH, b);
                int x = DstReader.decode(b[0], b[1], b[2], DstWriter.X_POS, DstWriter.X_NEG);
                int yUp = DstReader.decode(b[0], b[1], b[2], DstWriter.Y_POS, DstWriter.Y_NEG);
                if (x != dx || -yUp != dy || (b[2] & 0x83) != 0x03) {
                    throw new AssertionError("Rundreise " + dx + "," + dy + " → " + x + "," + (-yUp));
                }
            }
        }
    }

    public void testRecordOver121Throws() {
        Check.throwsAny(IllegalStateException.class,
                () -> DstWriter.encodeRecord(122, 0, StitchList.STITCH, new int[3]), "dx 122");
        Check.throwsAny(IllegalStateException.class,
                () -> DstWriter.encodeRecord(0, -122, StitchList.JUMP, new int[3]), "dy −122");
    }

    public void testHeaderLayoutAndExtents() {
        StitchList s = new StitchList();
        s.stitch(10, 10, Kind.FILL, 0);
        s.stitch(13, 10, Kind.FILL, 0);
        s.stitch(13, 12.5, Kind.FILL, 0);
        s.add(StitchList.COLOR_CHANGE, 13, 12.5, Kind.FILL, 1);
        s.stitch(14, 14, Kind.FILL, 1);
        byte[] f = DstWriter.encode(s, "Größe Ärger lang und länger", false);
        String head = new String(f, 0, 125, StandardCharsets.US_ASCII);
        // Mitte der Einstiche: x 100..140 → 120, y 100..140 → 120 (Einheiten).
        // ST zählt Nadel-Datensätze: Anfahrt (landet auf dem ersten Punkt) + 3 Stiche.
        String expected = "LA:Groesse Aerger l\r" + "ST:      4\r" + "CO:  1\r"
                + "+X:   20\r" + "-X:   20\r" + "+Y:   20\r" + "-Y:   20\r"
                + "AX:+   20\r" + "AY:-   20\r" + "MX:+    0\r" + "MY:+    0\r" + "PD:******\r" + "\u001A";
        Check.equal(expected, head, "Kopf");
        for (int i = 125; i < 512; i++) {
            Check.equal((byte) ' ', f[i], "Füllung an " + i);
        }
        // Anfahrt 1 Sprung (−20,−20) = erster Punkt, 2 Stiche, C3, 1 Stich, END.
        Check.equal(512 + 3 * 6, f.length, "Dateilänge");
        Check.equal((byte) 0xF3, f[f.length - 1], "END am Schluss");
    }

    public void testAsymmetricExtentsUseDstUpDirection() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(0, 0.3, Kind.FILL, 0); // y 0..3 → Mitte 1,5 → gerundet 2
        byte[] f = DstWriter.encode(s, "a", false);
        DstReader.Result r = DstReader.decode(f);
        Check.equal("2", r.header.get("+Y"), "+Y = nach oben (Bild oben)");
        Check.equal("1", r.header.get("-Y"), "-Y = nach unten");
        byte[] m = DstWriter.encode(s, "a", true);
        DstReader.Result rm = DstReader.decode(m);
        Check.equal("1", rm.header.get("+Y"), "+Y gespiegelt");
        Check.near(-0.1, rm.stitches.y(rm.stitches.size() - 2), 1e-9, "gespiegelt: letzter Stich");
        Check.near(0.1, r.stitches.y(r.stitches.size() - 2), 1e-9, "letzter Stich");
    }

    public void testLeadingChainEndsExactlyOnFirstPoint() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.TIE, 0);
        s.stitch(1, 0, Kind.FILL, 0);
        s.stitch(1, 1, Kind.FILL, 0);
        s.stitch(60, 40, Kind.FILL, 0); // absichtlich weit: nur für die Ausdehnung
        Check.throwsAny(IllegalStateException.class, () -> DstWriter.encode(s, "x", false), "zu langer Stich");
        StitchList ok = new StitchList();
        ok.stitch(0, 0, Kind.TIE, 0);
        ok.add(StitchList.JUMP, 60, 40, Kind.PAUSE_TRAVEL, 0);
        DstReader.Result r = DstReader.decode(DstWriter.encode(ok, "x", false));
        StitchList rec = r.stitches;
        // Ursprung (30, 20): Anfahrt (−300, −200) → 3 Sprünge, der letzte liegt auf dem ersten Punkt.
        Check.equal(StitchList.JUMP, rec.cmd(0), "erster Datensatz ist ein Sprung");
        Check.equal(StitchList.JUMP, rec.cmd(2), "dritter Datensatz ist ein Sprung");
        Check.near(-30, rec.x(2), 1e-9, "Anfahrt endet auf x");
        Check.near(-20, rec.y(2), 1e-9, "Anfahrt endet auf y");
        Check.equal(StitchList.JUMP, rec.cmd(3), "Weg zum zweiten Punkt: Sprung");
        Check.equal(StitchList.END, rec.cmd(rec.size() - 1), "END");
        Check.equal(3 + 5 + 1, rec.size(), "3 Anfahrt + 5 Sprünge (600/121) + END");
    }

    public void testStitchOfExactly121UnitsIsWritten122Throws() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(12.1, -12.1, Kind.FILL, 0);
        DstReader.Result r = DstReader.decode(DstWriter.encode(s, "x", false));
        Check.equal(StitchList.STITCH, r.stitches.cmd(r.stitches.size() - 2), "121 Einheiten = ein Stich");
        StitchList t = new StitchList();
        t.stitch(0, 0, Kind.FILL, 0);
        t.stitch(12.2, 0, Kind.FILL, 0);
        IllegalStateException e = Check.throwsAny(IllegalStateException.class,
                () -> DstWriter.encode(t, "x", false), "122 Einheiten");
        Check.isTrue(e.getMessage().contains("12,2 mm"), "Meldung nennt die Länge: " + e.getMessage());
    }

    public void testJumpEntriesSplitMinimally() {
        int[][] cases = {{121, 1}, {122, 2}, {242, 2}, {243, 3}, {350, 3}, {0, 0}};
        for (int[] c : cases) {
            StitchList s = new StitchList();
            s.stitch(0, 0, Kind.FILL, 0);
            s.stitch(0.5, 0, Kind.FILL, 0);
            s.add(StitchList.TRIM, 0.5, 0, Kind.FILL, 0);
            s.add(StitchList.JUMP, 0.5, c[0] / 10.0, Kind.PAUSE_TRAVEL, 0);
            s.stitch(1, c[0] / 10.0, Kind.FILL, 0);
            StitchList rec = DstReader.decode(DstWriter.encode(s, "x", false)).stitches;
            int t = 1;
            while (!DstCheck.isTrimTriple(rec, t)) {
                t++;
            }
            Check.equal(StitchList.STITCH, rec.cmd(t - 1), "Dreier direkt nach dem Stich");
            double y0 = rec.y(t + 2);
            double py = y0;
            int k = 0;
            while (rec.cmd(t + 3 + k) == StitchList.JUMP) {
                Check.atMost(12.1 + 1e-9, Math.abs(rec.y(t + 3 + k) - py), "Sprung ≤ 12,1 mm");
                py = rec.y(t + 3 + k);
                k++;
            }
            Check.equal(c[1], k, "Sprung-Datensätze für " + c[0] + " Einheiten");
            Check.near(y0 + c[0] / 10.0, py, 1e-9, "letzter Sprung landet auf dem Ziel");
        }
    }

    public void testTrimTripleFollowsStitchAndReadsAsOneTrim() {
        Plan p = IoFixtures.roundtripPlans().get("trimjump");
        StitchList rec = DstReader.decode(DstWriter.encode(p.stitches, "t", false)).stitches;
        int triples = 0;
        for (int i = 1; i < rec.size(); i++) {
            if (DstCheck.isTrimTriple(rec, i)) {
                triples++;
                Check.equal(StitchList.STITCH, rec.cmd(i - 1), "Dreier direkt nach einem Stich");
            }
        }
        Check.equal(2, triples, "zwei Schnitte");
        StitchList view = DstReader.interpolateTrims(rec, 3).stitches();
        int trims = 0;
        for (int i = 0; i < view.size(); i++) {
            if (view.cmd(i) == StitchList.TRIM) {
                trims++;
                Check.equal(StitchList.STITCH, view.cmd(i - 1), "Schnitt nach Stich");
                Check.equal(StitchList.JUMP, view.cmd(i + 1), "danach die Fahrt");
            }
        }
        Check.equal(2, trims, "zwei TRIM beim Einlesen");
    }

    public void testTrimNotAfterStitchThrows() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.add(StitchList.JUMP, 20, 0, Kind.PAUSE_TRAVEL, 0);
        s.add(StitchList.TRIM, 20, 0, Kind.FILL, 0);
        s.stitch(21, 0, Kind.FILL, 0);
        Check.throwsAny(IllegalStateException.class, () -> DstWriter.encode(s, "x", false), "TRIM nach Sprung");
        StitchList first = new StitchList();
        first.stitch(5, 5, Kind.FILL, 0);
        first.add(StitchList.TRIM, 5, 5, Kind.FILL, 0);
        first.stitch(6, 5, Kind.FILL, 0);
        Check.throwsAny(IllegalStateException.class, () -> DstWriter.encode(first, "x", false),
                "TRIM direkt nach der Anfahrt");
    }

    public void testEndExactlyOnceAtTheEnd() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(1, 0, Kind.FILL, 0);
        byte[] a = DstWriter.encode(s, "x", false);
        s.add(StitchList.END, 1, 0, Kind.FILL, 0);
        byte[] b = DstWriter.encode(s, "x", false);
        Check.isTrue(java.util.Arrays.equals(a, b), "mit und ohne END gleich");
        int ends = 0;
        for (int i = 512; i < a.length; i += 3) {
            ends += (a[i + 2] & 0xFF) == 0xF3 ? 1 : 0;
        }
        Check.equal(1, ends, "genau ein END");
        Check.equal((byte) 0xF3, a[a.length - 1], "END zuletzt");
        s.stitch(2, 0, Kind.FILL, 0);
        Check.throwsAny(IllegalStateException.class, () -> DstWriter.encode(s, "x", false), "Stich nach END");
    }

    public void testColorChangeRecordAndCount() {
        Plan p = IoFixtures.roundtripPlans().get("colors2");
        DstReader.Result r = DstReader.decode(DstWriter.encode(p.stitches, "c", false));
        Check.equal("2", r.header.get("CO"), "CO");
        int cc = 0;
        for (int i = 0; i < r.stitches.size(); i++) {
            cc += r.stitches.cmd(i) == StitchList.COLOR_CHANGE ? 1 : 0;
        }
        Check.equal(2, cc, "zwei C3-Datensätze");
    }

    public void testWriteKeepsNameAndLeavesNoTempFiles() throws IOException {
        Path dir = Files.createTempDirectory("dstw");
        Path f = dir.resolve("Muster.DST");
        Plan p = IoFixtures.roundtripPlans().get("lines");
        DstWriter.write(p, f, DstOptions.defaults());
        try (Stream<Path> files = Files.list(dir)) {
            Check.equal(1L, files.count(), "nur die Zieldatei");
        }
        Check.isTrue(Files.exists(f), "Muster.DST mit großer Endung");
        Check.equal("Muster", DstReader.read(f).header.get("LA"), "Name aus dem Dateinamen");
        byte[] first = Files.readAllBytes(f);
        DstWriter.write(p, f, DstOptions.defaults());
        Check.isTrue(java.util.Arrays.equals(first, Files.readAllBytes(f)), "deterministisch");
    }

    public void testReadOnlyTargetFails() throws IOException {
        Path dir = Files.createTempDirectory("dstro");
        Path f = dir.resolve("x.dst");
        Files.write(f, new byte[]{1, 2, 3});
        Check.isTrue(f.toFile().setWritable(false), "Testdatei schreibgeschützt");
        Plan p = IoFixtures.roundtripPlans().get("lines");
        Check.throwsAny(UncheckedIOException.class, () -> {
            try {
                DstWriter.write(p, f, DstOptions.defaults());
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }, "schreibgeschützt");
        Check.equal(3L, Files.size(f), "alte Datei unverändert");
        try (Stream<Path> files = Files.list(dir)) {
            Check.equal(1L, files.count(), "keine Zwischendatei übrig");
        }
    }

    /** Stichdaten des Plans „limits“ (121/122 Einheiten, zwei Schnitte), von pyembroidery nachgeschrieben. */
    public void testLimitsRecordsMatchPyembroidery() {
        byte[] f = DstWriter.encode(IoFixtures.roundtripPlans().get("limits").stitches, "limits", false);
        String expected = "6a608b29628b050507a0a0235a5a1b824183828283824183050a87050a87908003824183828283"
                + "8241835050935050930000870000870000870040030000f3";
        Check.equal(expected, IoFixtures.hex(f, DstWriter.HEADER_SIZE, f.length), "Stichdaten");
    }

    /** Eine Million Stiche: Kodieren und Zurücklesen müssen weit unter einer Sekunde bleiben. */
    public void testPerformanceMillionStitches() {
        StitchList s = new StitchList();
        for (int i = 0; i < 1_000_000; i++) {
            int row = i / 400;
            int col = row % 2 == 0 ? i % 400 : 399 - i % 400;
            s.stitch(col * 0.3, row * 0.4, Kind.FILL, 0);
        }
        long t0 = System.nanoTime();
        byte[] f = DstWriter.encode(s, "gross", false);
        long t1 = System.nanoTime();
        DstReader.Result r = DstReader.decode(f);
        long t2 = System.nanoTime();
        DstCheck.Report rep = DstCheck.analyze(r, new stick.settings.Machine());
        long t3 = System.nanoTime();
        Check.equal(StitchList.END, r.stitches.cmd(r.stitches.size() - 1), "END");
        int lead = 0;
        while (r.stitches.cmd(lead) == StitchList.JUMP) {
            lead++;
        }
        Check.equal(999_999 + lead, rep.needles, "Einstiche: Anfahrt landet auf dem ersten Punkt");
        System.out.printf("       DST 1 000 000 Stiche: schreiben %d ms, lesen %d ms, prüfen %d ms, %d kB%n",
                (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000, f.length / 1024);
        Check.atMost(2000, (t3 - t0) / 1e6, "Laufzeit in ms");
    }
}
