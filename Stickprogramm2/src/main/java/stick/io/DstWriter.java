package stick.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import stick.plan.Plan;
import stick.plan.StitchList;

/**
 * Schreibt Tajima-DST — das Format, das das Backend der eigenen Maschine liest.
 *
 * <p>Kodierung wie pyembroidery ({@code DstWriter.py}): 512 Byte Kopf, dann je
 * Datensatz 3 Byte mit dx/dy in balancierter Ternärdarstellung (höchstens ±121
 * Einheiten = 12,1 mm je Achse), +y zeigt nach oben. Der Ursprung liegt in der
 * Mitte der Einstiche (auf 0,1 mm gerundet); die Datei beginnt dort und fährt mit
 * möglichst wenigen Sprüngen zum ersten Nadelpunkt.</p>
 *
 * <p>Übersetzung der {@link StitchList}-Befehle:</p>
 * <ul>
 *   <li>STITCH → ein Stich-Datensatz. Die Planung hält jeden Stich unter der
 *       Maschinengrenze; ist einer trotzdem länger als 121 Einheiten, bricht das
 *       Schreiben mit {@link IllegalStateException} ab, statt ihn heimlich in
 *       Sprünge zu verwandeln.</li>
 *   <li>JUMP → die kleinste Zahl gleich langer Sprung-Datensätze.</li>
 *   <li>TRIM → pyembroidery-Schnittdreier J(+2,+2), J(−4,−4), J(+2,+2). Beim
 *       Einlesen wird daraus eine Schneide-Pause ohne Einstich — aber nur, wenn der
 *       Dreier <em>direkt nach einem Stich</em> steht. Nach einem Sprung, einem
 *       Farbwechsel oder am Anfang würde er ignoriert oder als ±0,2-mm-Wackelstiche
 *       genäht; deshalb wirft der Schreiber dort eine {@link IllegalStateException}.</li>
 *   <li>COLOR_CHANGE → C3-Datensatz (00 00 C3), END → 00 00 F3, genau einmal am
 *       Ende (auch wenn die Liste keines hat).</li>
 * </ul>
 */
public final class DstWriter {

    /** Größte Bewegung je Datensatz und Achse (1 + 3 + 9 + 27 + 81). */
    public static final int MAX_RECORD = 121;
    public static final int HEADER_SIZE = 512;

    // Balancierte Ternärziffern und ihre Bits (Byte-Index, Bit für +, Bit für −), aus DstWriter.py.
    static final int[] DIGIT = {81, 27, 9, 3, 1};
    static final int[] DIGIT_BYTE = {2, 1, 0, 1, 0};
    static final int[] X_POS = {2, 2, 2, 0, 0};
    static final int[] X_NEG = {3, 3, 3, 1, 1};
    /** y-Bits gelten für +y nach oben (Dateikonvention). */
    static final int[] Y_POS = {5, 5, 5, 7, 7};
    static final int[] Y_NEG = {4, 4, 4, 6, 6};

    private DstWriter() {
    }

    public static void write(Plan plan, Path file, DstOptions opts) throws IOException {
        String label = opts.label != null ? opts.label : stem(file);
        AtomicFile.write(file, encode(plan.stitches, label, opts.mirrorY));
    }

    /** Die komplette Datei als Bytes. */
    public static byte[] encode(StitchList list, String label, boolean mirrorY) {
        Records r = Records.of(list, MAX_RECORD, false, "DST");
        int ySign = mirrorY ? -1 : 1;
        int recordCount = 0;
        int needleRecords = 0;
        for (int i = 0; i < r.size(); i++) {
            byte c = r.cmd(i);
            int k = c == Records.TRIM ? 3 : 1;
            recordCount += k;
            if (c != Records.COLOR_CHANGE && c != Records.END) {
                needleRecords += k;
            }
        }
        byte[] out = new byte[HEADER_SIZE + 3 * recordCount];
        int last = r.size() - 1;
        // +Y ist die Ausdehnung nach oben (Datei-y), bei y nach unten also −minY.
        int up = mirrorY ? r.maxY : -r.minY;
        int down = mirrorY ? -r.minY : r.maxY;
        header(out, label, needleRecords, r.count(Records.COLOR_CHANGE), r.maxX, -r.minX, up, down,
                r.x(last), -ySign * r.y(last));

        int[] b = new int[3];
        int off = HEADER_SIZE;
        int px = 0;
        int py = 0;
        for (int i = 0; i < r.size(); i++) {
            byte c = r.cmd(i);
            if (c == Records.TRIM) {
                if (i == 0 || r.cmd(i - 1) != Records.STITCH) {
                    throw new IllegalStateException(String.format(Locale.ROOT,
                            "Ein Schnitt (TRIM) steht nicht direkt nach einem Stich (Datensatz %d) — "
                                    + "so erkennt ihn das Backend nicht als Pause.", i + 1));
                }
                off = record(2, 2, Records.JUMP, b, out, off);
                off = record(-4, -4, Records.JUMP, b, out, off);
                off = record(2, 2, Records.JUMP, b, out, off);
                continue;
            }
            off = record(r.x(i) - px, ySign * (r.y(i) - py), c, b, out, off);
            px = r.x(i);
            py = r.y(i);
        }
        return out;
    }

    private static int record(int dx, int dy, byte cmd, int[] b, byte[] out, int off) {
        encodeRecord(dx, dy, cmd, b);
        out[off] = (byte) b[0];
        out[off + 1] = (byte) b[1];
        out[off + 2] = (byte) b[2];
        return off + 3;
    }

    /**
     * Ein Datensatz nach pyembroidery {@code encode_record}: dx, dy in Einheiten mit
     * y nach unten (wird hier für die Datei umgedreht), Ergebnis in {@code b[0..2]}.
     */
    static void encodeRecord(int dx, int dy, byte cmd, int[] b) {
        b[0] = 0;
        b[1] = 0;
        b[2] = 0;
        if (cmd == Records.STITCH || cmd == Records.JUMP) {
            b[2] = cmd == Records.JUMP ? 0x83 : 0x03;
            if (ternary(dx, X_POS, X_NEG, b) != 0 || ternary(-dy, Y_POS, Y_NEG, b) != 0) {
                throw new IllegalStateException(String.format(Locale.ROOT,
                        "DST-Datensatz (%d, %d) ist größer als ±%d Einheiten.", dx, dy, MAX_RECORD));
            }
        } else if (cmd == Records.COLOR_CHANGE) {
            b[2] = 0xC3;
        } else if (cmd == Records.END) {
            b[2] = 0xF3;
        } else {
            throw new IllegalArgumentException("Kein DST-Datensatz für Befehl " + cmd);
        }
    }

    /** Setzt die Ternärziffern von v; liefert den Rest (≠ 0, wenn |v| > 121). */
    private static int ternary(int v, int[] pos, int[] neg, int[] b) {
        for (int k = 0; k < DIGIT.length; k++) {
            int half = DIGIT[k] / 2;
            if (v > half) {
                b[DIGIT_BYTE[k]] |= 1 << pos[k];
                v -= DIGIT[k];
            } else if (v < -half) {
                b[DIGIT_BYTE[k]] |= 1 << neg[k];
                v += DIGIT[k];
            }
        }
        return v;
    }

    /** Kopf wie pyembroidery; {@code ax, ay} = letzte Nadellage in Dateikoordinaten (+y oben). */
    private static void header(byte[] out, String label, int stitches, int colorChanges,
                               int plusX, int minusX, int plusY, int minusY, int ax, int ay) {
        StringBuilder h = new StringBuilder(128);
        h.append(String.format(Locale.ROOT, "LA:%-16s\r", Records.asciiName(label, 16)));
        h.append(String.format(Locale.ROOT, "ST:%7d\r", stitches));
        h.append(String.format(Locale.ROOT, "CO:%3d\r", colorChanges));
        h.append(String.format(Locale.ROOT, "+X:%5d\r", Math.abs(plusX)));
        h.append(String.format(Locale.ROOT, "-X:%5d\r", Math.abs(minusX)));
        h.append(String.format(Locale.ROOT, "+Y:%5d\r", Math.abs(plusY)));
        h.append(String.format(Locale.ROOT, "-Y:%5d\r", Math.abs(minusY)));
        h.append(String.format(Locale.ROOT, "AX:%s%5d\r", ax >= 0 ? "+" : "-", Math.abs(ax)));
        h.append(String.format(Locale.ROOT, "AY:%s%5d\r", ay >= 0 ? "+" : "-", Math.abs(ay)));
        h.append("MX:+    0\r");
        h.append("MY:+    0\r");
        h.append("PD:******\r");
        h.append('\u001A');
        byte[] text = h.toString().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(text, 0, out, 0, text.length);
        for (int i = text.length; i < HEADER_SIZE; i++) {
            out[i] = ' ';
        }
    }

    /** Dateiname ohne Endung. */
    static String stem(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
