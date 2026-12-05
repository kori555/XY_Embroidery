package stick.io;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import stick.plan.Plan;
import stick.plan.StitchList;

/**
 * Schreibt Melco EXP (wie pyembroidery {@code ExpWriter.py}).
 *
 * <p>Kein Dateikopf, je Stich 2 Byte (dx, −dy als vorzeichenbehaftete Bytes, +y
 * oben), Befehle mit 0x80-Präfix: Sprung {@code 80 04 dx dy}, Schnitt
 * {@code 80 80 07 00}, Farbwechsel {@code 80 01 00 00}. Keine Garnfarben, kein
 * Endbefehl. Höchstens ±127 Einheiten je Datensatz; Ursprung und Anfahrt wie
 * bei {@link DstWriter}, nach jeder Sprungkette ein Landestich.</p>
 */
public final class ExpWriter {

    public static final int MAX_RECORD = 127;

    private ExpWriter() {
    }

    public static void write(Plan plan, Path file) throws IOException {
        AtomicFile.write(file, encode(plan.stitches));
    }

    public static byte[] encode(StitchList list) {
        Records r = Records.of(list, MAX_RECORD, true, "EXP");
        ByteArrayOutputStream out = new ByteArrayOutputStream(r.size() * 2 + 16);
        int px = 0;
        int py = 0;
        for (int i = 0; i < r.size(); i++) {
            int dx = r.x(i) - px;
            int dy = r.y(i) - py;
            switch (r.cmd(i)) {
                case Records.STITCH -> {
                    out.write(dx);
                    out.write(-dy);
                }
                case Records.JUMP -> {
                    out.write(0x80);
                    out.write(0x04);
                    out.write(dx);
                    out.write(-dy);
                }
                case Records.TRIM -> out.writeBytes(new byte[]{(byte) 0x80, (byte) 0x80, 0x07, 0x00});
                case Records.COLOR_CHANGE -> out.writeBytes(new byte[]{(byte) 0x80, 0x01, 0x00, 0x00});
                default -> {
                    // END: EXP hat keinen Endbefehl, die Datei hört einfach auf.
                }
            }
            px = r.x(i);
            py = r.y(i);
        }
        return out.toByteArray();
    }
}
