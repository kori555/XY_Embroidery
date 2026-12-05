package stick.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import stick.plan.Plan;

/**
 * Schreibt Brother PES Version 1 mit PEC-Block (wie pyembroidery {@code PesWriter.py}
 * und {@code PecWriter.py}).
 *
 * <p>Maschinen und pyembroidery lesen nur den PEC-Block: Kopf mit Name und
 * Farbindizes der Brother-Palette (jede Garnfarbe ein eigener Eintrag),
 * Stichdaten (7-Bit-Kurzform oder 12-Bit-Langform mit Sprung-/Schnittmarke, bis
 * ±2047 Einheiten), dann 48 × 38 Pixel große Vorschaubilder (gesamt und je Farbe).
 * Der PES-Teil davor beschreibt dieselben Stiche als Segmente für PE-Design.</p>
 *
 * <p>Abweichung von pyembroidery, bewusst: Nur der erste Sprung nach einem TRIM
 * trägt die Schnittmarke (ein TRIM ohne Fahrt wird ein Nullsprung mit Marke);
 * Sprünge am Anfang und nach einem Farbwechsel sind reine Sprünge. pyembroidery
 * markiert jeden Sprung außer dem allerersten als Schnitt — beim Einlesen würde
 * jede Pausen-Fahrt und jeder Farbwechsel-Weg zu weiteren Schneide-Pausen.</p>
 */
public final class PesWriter {

    public static final int MAX_RECORD = 2047;
    private static final int ICON_W = 48;
    private static final int ICON_H = 38;
    private static final int ICON_STRIDE = ICON_W / 8;
    private static final int JUMP_CODE = 0x10;
    private static final int TRIM_CODE = 0x20;

    private PesWriter() {
    }

    public static void write(Plan plan, Path file) throws IOException {
        AtomicFile.write(file, encode(plan, DstWriter.stem(file)));
    }

    public static byte[] encode(Plan plan, String name) {
        Records r = Records.of(plan.stitches, MAX_RECORD, true, "PES");
        int[] rgb = ThreadPalette.blockColors(plan, r.blockCount());
        int[] codes = ThreadPalette.unique(rgb, ThreadPalette.PEC);
        if (codes.length > 255) {
            throw new IllegalStateException(String.format(Locale.GERMANY,
                    "PES erlaubt höchstens 255 Farbblöcke, das Muster hat %d.", codes.length));
        }
        Buf out = new Buf(64 + r.size() * 6);
        out.ascii("#PES0001");
        int pecPtr = out.pos();
        out.i32(0);
        out.i16(1); // an den Rahmen anpassen
        out.i16(1); // Rahmen 130 × 180
        out.i16(1); // ein Blockobjekt
        out.i16(0xFFFF);
        out.i16(0);
        pesBlocks(out, r, ThreadPalette.plain(rgb, ThreadPalette.PEC));
        out.patch32(pecPtr, out.pos());
        pec(out, r, codes, name);
        return out.bytes();
    }

    /**
     * CEmbOne + CSewSeg: Stich- und Sprungsegmente relativ zur linken unteren Ecke
     * (write_pes_blocks). Farbcodes wie pyembroidery einfach der nächste Eintrag —
     * nur PE-Design liest diesen Teil.
     */
    private static void pesBlocks(Buf out, Records r, int[] codes) {
        double width = r.maxX - r.minX;
        double height = r.maxY - r.minY;
        out.i16(7);
        out.ascii("CEmbOne");
        for (int i = 0; i < 8; i++) {
            out.i16(0);
        }
        out.f32(1);
        out.f32(0);
        out.f32(0);
        out.f32(1);
        out.f32(350 + 1300 / 2.0 - width / 2);
        out.f32(100 + height + 1800 / 2.0 - height / 2);
        out.i16(1);
        out.i16(0);
        out.i16(0);
        out.i16((int) width);
        out.i16((int) height);
        out.zeros(8);
        int sectionsPtr = out.pos();
        out.i16(0);
        out.i16(0xFFFF);
        out.i16(0);
        out.i16(7);
        out.ascii("CSewSeg");

        int[] log = new int[2 * (codes.length + 1)];
        int logN = 0;
        int sections = 0;
        int block = 0;
        int prevCode = -1;
        int stitchedX = 0;
        int stitchedY = 0;
        int i = 0;
        while (i < r.size()) {
            byte c = r.cmd(i);
            int j = i;
            while (j < r.size() && r.cmd(j) == c) {
                j++;
            }
            if (c == Records.COLOR_CHANGE) {
                block += j - i;
            }
            if (c == Records.STITCH || c == Records.JUMP) {
                if (sections > 0) {
                    out.i16(0x8003);
                }
                int code = codes[block];
                if (code != prevCode) {
                    log[logN++] = sections;
                    log[logN++] = code;
                    prevCode = code;
                }
                out.i16(c == Records.JUMP ? 1 : 0);
                out.i16(code);
                if (c == Records.JUMP) {
                    out.i16(2);
                    out.i16(stitchedX - r.minX);
                    out.i16(stitchedY - r.maxY);
                    out.i16(r.x(j - 1) - r.minX);
                    out.i16(r.y(j - 1) - r.maxY);
                } else {
                    out.i16(j - i);
                    for (int k = i; k < j; k++) {
                        out.i16(r.x(k) - r.minX);
                        out.i16(r.y(k) - r.maxY);
                    }
                    stitchedX = r.x(j - 1);
                    stitchedY = r.y(j - 1);
                }
                sections++;
            }
            i = j;
        }
        out.i16(logN / 2);
        for (int k = 0; k < logN; k++) {
            out.i16(log[k]);
        }
        out.patch16(sectionsPtr, sections);
        out.i16(0);
        out.i16(0);
    }

    private static void pec(Buf out, Records r, int[] codes, String name) {
        out.ascii(String.format(Locale.ROOT, "LA:%-16s\r", Records.asciiName(name, 8)));
        out.spaces(12);
        out.i8(0xFF);
        out.i8(0x00);
        out.i8(ICON_STRIDE);
        out.i8(ICON_H);
        out.spaces(12);
        out.i8(codes.length - 1);
        for (int code : codes) {
            out.i8(code);
        }
        out.spaces(463 - codes.length);

        int blockStart = out.pos();
        out.i8(0);
        out.i8(0);
        int lengthPtr = out.pos();
        out.i24(0);
        out.i8(0x31);
        out.i8(0xFF);
        out.i8(0xF0);
        out.i16(r.maxX - r.minX);
        out.i16(r.maxY - r.minY);
        out.i16(0x1E0);
        out.i16(0x1B0);
        pecStitches(out, r);
        out.patch24(lengthPtr, out.pos() - blockStart);

        byte[] icon = blankIcon();
        drawIcon(r, -1, icon, 4);
        out.raw(icon);
        for (int b = 0; b < r.blockCount(); b++) {
            icon = blankIcon();
            drawIcon(r, b, icon, 5);
            out.raw(icon);
        }
    }

    /** Stichdaten wie pyembroidery {@code pec_encode}; Farbwechsel wechseln zwischen den Markern 2 und 1. */
    private static void pecStitches(Buf out, Records r) {
        boolean colorTwo = true;
        boolean afterTrim = false;
        int px = 0;
        int py = 0;
        for (int i = 0; i < r.size(); i++) {
            int dx = r.x(i) - px;
            int dy = r.y(i) - py;
            switch (r.cmd(i)) {
                case Records.STITCH -> {
                    if (afterTrim) {
                        // Schnitt ohne Fahrt: ein Nullsprung mit Schnittmarke trägt ihn.
                        longValue(out, 0, TRIM_CODE);
                        longValue(out, 0, TRIM_CODE);
                        afterTrim = false;
                    }
                    shortOrLong(out, dx);
                    shortOrLong(out, dy);
                }
                case Records.JUMP -> {
                    int flag = afterTrim ? TRIM_CODE : JUMP_CODE;
                    longValue(out, dx, flag);
                    longValue(out, dy, flag);
                    afterTrim = false;
                }
                case Records.TRIM -> afterTrim = true;
                case Records.COLOR_CHANGE -> {
                    out.i8(0xFE);
                    out.i8(0xB0);
                    out.i8(colorTwo ? 2 : 1);
                    colorTwo = !colorTwo;
                    afterTrim = false;
                }
                default -> out.i8(0xFF);
            }
            px = r.x(i);
            py = r.y(i);
        }
    }

    private static void shortOrLong(Buf out, int v) {
        if (v > -64 && v < 63) {
            out.i8(v & 0x7F);
        } else {
            longValue(out, v, 0);
        }
    }

    private static void longValue(Buf out, int v, int flag) {
        int w = (v & 0x0FFF) | 0x8000 | (flag << 8);
        out.i8(w >> 8);
        out.i8(w);
    }

    /** Leeres Vorschaubild mit abgerundetem Rahmen (PecGraphics.blank). */
    static byte[] blankIcon() {
        byte[] g = new byte[ICON_STRIDE * ICON_H];
        for (int y = 1; y < ICON_H - 1; y++) {
            int edge = Math.min(y, ICON_H - 1 - y);
            int row = y * ICON_STRIDE;
            if (edge == 1) {
                g[row] = (byte) 0xF0;
                Arrays.fill(g, row + 1, row + ICON_STRIDE - 1, (byte) 0xFF);
                g[row + ICON_STRIDE - 1] = 0x0F;
            } else {
                int shift = Math.min(edge, 4) - 1;
                g[row] = (byte) (0x10 >> shift);
                g[row + ICON_STRIDE - 1] = (byte) (0x08 << shift);
            }
        }
        return g;
    }

    /** Stiche eines Farbblocks ({@code -1} = alle) einpassen und Pixel setzen (PecGraphics.draw_scaled). */
    private static void drawIcon(Records r, int block, byte[] g, int buffer) {
        double dw = r.maxX - r.minX == 0 ? 1 : r.maxX - r.minX;
        double dh = r.maxY - r.minY == 0 ? 1 : r.maxY - r.minY;
        double scale = Math.min((ICON_W - buffer) / dw, (ICON_H - buffer) / dh);
        double tx = -((r.maxX + r.minX) / 2.0) * scale + ICON_W / 2.0;
        double ty = -((r.maxY + r.minY) / 2.0) * scale + ICON_H / 2.0;
        for (int i = 0; i < r.size(); i++) {
            if (r.cmd(i) != Records.STITCH || (block >= 0 && r.block(i) != block)) {
                continue;
            }
            int x = (int) Math.floor(r.x(i) * scale + tx);
            int y = (int) Math.floor(r.y(i) * scale + ty);
            if (x >= 0 && x < ICON_W && y >= 0 && y < ICON_H) {
                g[y * ICON_STRIDE + x / 8] |= (byte) (1 << (x % 8));
            }
        }
    }

    /** Wachsender Puffer, little-endian, mit nachträglichem Eintragen von Längen. */
    private static final class Buf {
        private byte[] b;
        private int n;

        Buf(int capacity) {
            b = new byte[Math.max(64, capacity)];
        }

        int pos() {
            return n;
        }

        void i8(int v) {
            if (n == b.length) {
                b = Arrays.copyOf(b, n * 2);
            }
            b[n++] = (byte) v;
        }

        void i16(int v) {
            i8(v);
            i8(v >> 8);
        }

        void i24(int v) {
            i16(v);
            i8(v >> 16);
        }

        void i32(int v) {
            i16(v);
            i16(v >> 16);
        }

        void f32(double v) {
            i32(Float.floatToIntBits((float) v));
        }

        void ascii(String s) {
            raw(s.getBytes(StandardCharsets.US_ASCII));
        }

        void raw(byte[] data) {
            for (byte d : data) {
                i8(d);
            }
        }

        void spaces(int count) {
            for (int i = 0; i < count; i++) {
                i8(' ');
            }
        }

        void zeros(int count) {
            for (int i = 0; i < count; i++) {
                i8(0);
            }
        }

        void patch16(int at, int v) {
            b[at] = (byte) v;
            b[at + 1] = (byte) (v >> 8);
        }

        void patch24(int at, int v) {
            patch16(at, v);
            b[at + 2] = (byte) (v >> 16);
        }

        void patch32(int at, int v) {
            patch24(at, v);
            b[at + 3] = (byte) (v >> 24);
        }

        byte[] bytes() {
            return Arrays.copyOf(b, n);
        }
    }
}
