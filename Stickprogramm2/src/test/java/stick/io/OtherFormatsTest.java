package stick.io;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;
import stick.testkit.Check;

/**
 * EXP, JEF, PES und die Garnpaletten. Die Referenzen stammen aus pyembroidery 1.5.1,
 * das dieselben Datensätze mit {@code encode=False} schreibt ({@code refbytes.py} im
 * Arbeitsordner von A2); PES mit den zwei dokumentierten Abweichungen.
 */
public class OtherFormatsTest {

    public OtherFormatsTest() {
    }

    private static Plan fixture(String name) {
        return IoFixtures.roundtripPlans().get(name);
    }

    public void testExpBytesMatchPyembroidery() {
        byte[] b = ExpWriter.encode(fixture("colors2").stitches);
        String expected = "8004b9468004b9460000f8000800f8001e001e001e001e001e001e001e001e001e001e00f8000800"
                + "f800080080010000800400ad800400ac800400ad0000f8000800f8000800e200e200e200e200e200e2"
                + "00e200e200e200e2000800f8000800f8008001000014e20800f8000800f8001e001e001e001e001e00"
                + "1e00";
        Check.equal(expected, IoFixtures.hex(b, 0, b.length), "EXP colors2");
    }

    public void testExpCommandsAndLimit() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(1, 0, Kind.FILL, 0);
        s.add(StitchList.TRIM, 1, 0, Kind.FILL, 0);
        s.add(StitchList.JUMP, 5, 0, Kind.PAUSE_TRAVEL, 0);
        s.stitch(5, 1, Kind.FILL, 0);
        // Ursprung (25, 5) Einheiten: Anfahrt (−25,−5), Landestich, Stich (+10,0), Schnitt,
        // Sprung (+40,0), Landestich, Stich (0,+10) — y in der Datei nach oben.
        String expected = "8004e705" + "0000" + "0a00" + "80800700" + "80042800" + "0000" + "00f6";
        byte[] b = ExpWriter.encode(s);
        Check.equal(expected, IoFixtures.hex(b, 0, b.length), "EXP Befehle");
        StitchList far = new StitchList();
        far.stitch(0, 0, Kind.FILL, 0);
        far.stitch(12.8, 0, Kind.FILL, 0);
        Check.throwsAny(IllegalStateException.class, () -> ExpWriter.encode(far), "12,8 mm Stich");
        far.removeLast();
        far.stitch(12.7, 0, Kind.FILL, 0);
        Check.equal(8, ExpWriter.encode(far).length, "12,7 mm ist ein Stich");
    }

    public void testJefBytesMatchPyembroidery() {
        byte[] b = JefWriter.encode(fixture("trimjump"), RoundtripDump.JEF_DATE);
        String expected = "7c00000014000000323032363039323431323030303000000100000039000000030000001d010000"
                + "bf0000001d010000bf00000009010000670100000901000067010000ffffffffffffffffffffffffffff"
                + "ffff9f010000290300009f010000290300009f010000290300009f01000029030000380000000d000000"
                + "8002a4408002a33f8002a4400000f8000800f8001400140014001400140000f014f0f8000800f8000800"
                + "80027500800274008002750000000800f8000800f80014001400140014001400f8000800f8000800800200"
                + "8b8002008c8002008b0000f8000800f8000800ef00ee00ef00ee008010";
        Check.equal(expected, IoFixtures.hex(b, 0, b.length), "JEF trimjump");
    }

    public void testJefHeaderAndPalette() {
        byte[] b = JefWriter.encode(fixture("threads3"), RoundtripDump.JEF_DATE);
        ByteBuffer h = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        Check.equal(0x74 + 3 * 8, h.getInt(0), "Stichdaten-Offset");
        Check.equal(3, h.getInt(24), "Farbanzahl");
        int[] codes = {h.getInt(0x74), h.getInt(0x78), h.getInt(0x7C)};
        Check.equal(0xFFCB00, ThreadPalette.JEF[codes[0]], "Gold");
        Check.equal(0x000000, ThreadPalette.JEF[codes[1]], "Fast-Schwarz → Schwarz");
        Check.equal(0x33200A, ThreadPalette.JEF[codes[2]], "Schwarz direkt danach → zweitnächster Eintrag");
        Check.equal(0x0D, h.getInt(0x80), "Füllwert");
        Check.equal((byte) 0x80, b[b.length - 2], "Ende 80");
        Check.equal((byte) 0x10, b[b.length - 1], "Ende 10");
        Check.equal(1, JefWriter.hoop(499, 499), "50 × 50");
        Check.equal(3, JefWriter.hoop(500, 100), "126 × 110");
        Check.equal(2, JefWriter.hoop(1260, 100), "140 × 200");
        Check.equal(4, JefWriter.hoop(1400, 1999), "200 × 200");
        Check.equal(0, JefWriter.hoop(2000, 10), "zu groß → 110 × 110");
    }

    /**
     * Schnitt mit kurzer Fahrt danach (kleine „max. Brücke“): Die Fahrt ist ein Stich oder
     * gar keine Bewegung, also keine Sprungkette über 3 mm — früher ging der Schnitt beim
     * Einlesen (pyembroidery) verloren. Jetzt steht dort ein Umweg, der ihn zurückbringt.
     */
    public void testJefKeepsTrimsBeforeShortTravel() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(2, 0, Kind.FILL, 0);
        s.add(StitchList.TRIM, 2, 0, Kind.FILL, 0);
        s.stitch(3.5, 0, Kind.FILL, 0); // Fahrt als kurzer Stich
        s.stitch(5, 0, Kind.FILL, 0);
        s.add(StitchList.TRIM, 5, 0, Kind.FILL, 0);
        s.stitch(5, 1, Kind.FILL, 0); // ohne Fahrt weiter (Abstand 0 → kein Eintrag) …
        s.stitch(7, 1, Kind.FILL, 0);
        s.add(StitchList.TRIM, 7, 1, Kind.FILL, 0);
        s.add(StitchList.JUMP, 7, 1.5, Kind.PAUSE_TRAVEL, 0); // kurze Sprungkette
        s.stitch(7, 3, Kind.FILL, 0);
        s.add(StitchList.TRIM, 7, 3, Kind.FILL, 0);
        s.add(StitchList.JUMP, 20, 3, Kind.PAUSE_TRAVEL, 0); // lange Fahrt: kein Umweg nötig
        s.stitch(20, 5, Kind.FILL, 0);
        s.add(StitchList.END, 20, 5, Kind.FILL, 0);
        byte[] b = JefWriter.encode(IoFixtures.plan(s, 0x000000), RoundtripDump.JEF_DATE);
        int[] read = readJefLikePyembroidery(b);
        Check.equal(4, read[0], "alle 4 Schnitte kommen beim Einlesen zurück");
        // Ursprung = Mitte der Einstiche (10 | 2,5 mm): letzter Stich (20 | 5) → (100 | 25) Einheiten.
        Check.equal(100, read[1], "Umwege heben sich auf: letzter Stich an seiner Stelle (x)");
        Check.equal(25, read[2], "Umwege heben sich auf: letzter Stich an seiner Stelle (y)");
        // Ohne Schnitt kein Umweg: die Bytes von trimjump (lange Fahrten) bleiben gleich,
        // siehe testJefBytesMatchPyembroidery.
    }

    /**
     * Liest JEF-Stichdaten wie pyembroidery {@code read_jef_stitches} mit
     * {@code interpolate_trims(None, 30, clipping=True)}; liefert {Schnitte, x, y des letzten
     * Stichs} (Einheiten relativ zum Ursprung, y nach unten).
     */
    private static int[] readJefLikePyembroidery(byte[] b) {
        int i = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
        int trims = 0;
        boolean trimmed = true;
        boolean jumping = false;
        int jx = 0;
        int jy = 0;
        int x = 0;
        int y = 0;
        int lastStitchX = 0;
        int lastStitchY = 0;
        while (i + 1 < b.length) {
            if ((b[i] & 0xFF) != 0x80) {
                x += b[i];
                y -= b[i + 1];
                lastStitchX = x;
                lastStitchY = y;
                trimmed = false;
                jumping = false;
                i += 2;
                continue;
            }
            int ctrl = b[i + 1] & 0xFF;
            if (ctrl == 0x10) {
                break;
            }
            int dx = b[i + 2];
            int dy = -b[i + 3];
            i += 4;
            if (ctrl == 0x01) {
                trimmed = true;
                jumping = false;
            } else if (ctrl == 0x02) {
                if (!jumping) {
                    jx = 0;
                    jy = 0;
                    jumping = true;
                }
                jx += dx;
                jy += dy;
                x += dx;
                y += dy;
                if (!trimmed && (Math.abs(jx) > 30 || Math.abs(jy) > 30)) {
                    trims++;
                    trimmed = true;
                }
            }
        }
        return new int[]{trims, lastStitchX, lastStitchY};
    }

    public void testPesMatchesPyembroideryWithDocumentedDeviations() throws NoSuchAlgorithmException {
        Check.equal("aebe639b47897fc9e1664b6d638f9bb2b908bdc2d52486a971382fba7bc74b24",
                sha256(PesWriter.encode(fixture("threads3"), "threads3")), "PES threads3");
        Check.equal("7c554c15fd29ff19801ed8f3aa3ce3453499cecd4ad8135ebc8405bd7a4cb088",
                sha256(PesWriter.encode(fixture("trimjump"), "trimjump")), "PES trimjump");
    }

    private static String sha256(byte[] b) throws NoSuchAlgorithmException {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        return IoFixtures.hex(d, 0, d.length);
    }

    public void testPecBlankIconMatchesPyembroidery() {
        String expected = "000000000000" + "f0ffffffff0f" + "080000000010" + "040000000020"
                + "020000000040".repeat(30) + "040000000020" + "080000000010" + "f0ffffffff0f" + "000000000000";
        byte[] icon = PesWriter.blankIcon();
        Check.equal(expected, IoFixtures.hex(icon, 0, icon.length), "leeres 48 × 38-Bild wie PecGraphics.blank");
    }

    /** Schnittmarke nur am ersten Sprung nach TRIM; Anfahrt und Farbwechsel-Wege sind reine Sprünge. */
    public void testPecTrimFlagOnlyAfterTrim() {
        int[] flags = pecJumpFlags(PesWriter.encode(fixture("trimjump"), "t"));
        // Anfahrt, Schnitt 1 (1 Datensatz, 35 mm passen in ±2047), Schnitt 2 (3 Einträge).
        Check.equal("J T T J J", flagString(flags), "Sprungmarken trimjump");
        Check.equal("J J J J", flagString(pecJumpFlags(PesWriter.encode(fixture("colors2"), "c"))),
                "Sprünge nach Farbwechsel ohne Schnitt");
    }

    private static String flagString(int[] flags) {
        StringBuilder sb = new StringBuilder();
        for (int f : flags) {
            sb.append(sb.length() > 0 ? " " : "").append(f == 0x20 ? "T" : "J");
        }
        return sb.toString();
    }

    /** Liest die Langform-Sprünge des PEC-Stichblocks wie pyembroidery read_pec_stitches. */
    private static int[] pecJumpFlags(byte[] pes) {
        int pec = ByteBuffer.wrap(pes).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
        int i = pec + 528;
        int[] out = new int[64];
        int n = 0;
        while (true) {
            int v1 = pes[i] & 0xFF;
            int v2 = pes[i + 1] & 0xFF;
            if (v1 == 0xFF && v2 == 0x00) {
                break;
            }
            if (v1 == 0xFE && v2 == 0xB0) {
                i += 3;
                continue;
            }
            int flag = 0;
            if ((v1 & 0x80) != 0) {
                flag |= v1 & 0x30;
                i += 2;
            } else {
                i += 1;
            }
            int w = pes[i] & 0xFF;
            if ((w & 0x80) != 0) {
                flag |= w & 0x30;
                i += 2;
            } else {
                i += 1;
            }
            if (flag != 0) {
                out[n++] = (flag & 0x10) != 0 ? 0x10 : 0x20;
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    public void testPecColourCodesAreUnique() {
        int[] codes = ThreadPalette.unique(new int[]{0xFFD700, 0x0A0A0A, 0x000000, 0x0A0A0A}, ThreadPalette.PEC);
        Check.equal(0x000000, ThreadPalette.PEC[codes[2]], "Schwarz bekommt Schwarz, obwohl Fast-Schwarz zuerst kommt");
        Check.isTrue(codes[1] != codes[2], "zwei Garne, zwei Einträge");
        Check.equal(codes[1], codes[3], "gleiche Farbe, gleicher Eintrag");
        int[] many = new int[70];
        for (int i = 0; i < many.length; i++) {
            many[i] = (i * 37 % 256) << 16 | (i * 91 % 256) << 8 | (i * 53 % 256);
        }
        int[] c = ThreadPalette.unique(many, ThreadPalette.PEC);
        Set<Integer> used = new HashSet<>();
        for (int v : c) {
            Check.isTrue(v >= 1 && v < ThreadPalette.PEC.length, "gültiger Eintrag " + v);
            used.add(v);
        }
        Check.equal(64, used.size(), "bei 70 Farben sind alle 64 Einträge belegt");
    }

    public void testRedMeanDistanceMatchesPyembroidery() {
        int[][] cases = {{0xAA0000, 0xED171F, 16784}, {0x112233, 0x134A46, 7464}, {0x0A0A0A, 0x000000, 898},
                {0xFFFFFF, 0x000000, 584970}, {0x7F7F7F, 0x808080, 8}};
        for (int[] c : cases) {
            Check.equal(c[2], ThreadPalette.distance(c[0], c[1]), String.format("Abstand %06X %06X", c[0], c[1]));
        }
        Check.equal(5, ThreadPalette.nearest(0xAA0000, ThreadPalette.PEC), "PEC-Rot");
        Check.equal(42, ThreadPalette.nearest(0xAA0000, ThreadPalette.JEF), "JEF-Rot #B10525 wie pyembroidery");
    }
}
