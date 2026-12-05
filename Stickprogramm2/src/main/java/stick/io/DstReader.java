package stick.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import stick.plan.StitchList;
import stick.stitch.Kind;

/**
 * Liest DST so, wie pyembroidery es tut ({@code DstReader.py}) — für die
 * Selbstprüfung nach dem Schreiben und für Tests.
 *
 * <p>{@link #read} liefert die Datensätze roh, einen Eintrag je Datensatz (Lagen in mm,
 * y nach unten, relativ zum Ursprung der Datei). {@link #interpolateTrims} macht
 * daraus die Sicht des Backends: pyembroidery liest DST mit
 * {@code interpolate_trims(3, None, clipping=True)}.</p>
 */
public final class DstReader {

    /** Ergebnis von {@link #read}. */
    public static final class Result {
        /** Ein Eintrag je Datensatz: STITCH, JUMP, COLOR_CHANGE und (falls vorhanden) END; Ebene = Farbblock. */
        public final StitchList stitches;
        /** Kopfzeilen, z.&nbsp;B. {@code "LA" → "name"}, {@code "ST" → "1234"}. */
        public final Map<String, String> header;
        /** Stand ein Endbefehl (00 00 F3) in der Datei? */
        public final boolean hasEnd;
        /** Vollständige Datensätze nach dem Endbefehl — pyembroidery liest sie nicht mehr. */
        public final int recordsAfterEnd;
        /** Übersprungene Pailletten-Datensätze (kommen in eigenen Dateien nie vor). */
        public final int sequinRecords;

        Result(StitchList stitches, Map<String, String> header, boolean hasEnd, int recordsAfterEnd,
               int sequinRecords) {
            this.stitches = stitches;
            this.header = Collections.unmodifiableMap(header);
            this.hasEnd = hasEnd;
            this.recordsAfterEnd = recordsAfterEnd;
            this.sequinRecords = sequinRecords;
        }
    }

    /**
     * Sicht nach {@link #interpolateTrims}: {@code source[i]} ist der Index des rohen
     * Eintrags, aus dem Eintrag i stammt; bei eingefügten TRIM der erste Datensatz
     * der Sprungkette, die den Schnitt ausgelöst hat.
     */
    public record TrimView(StitchList stitches, int[] source) {
    }

    private DstReader() {
    }

    public static Result read(Path file) throws IOException {
        return decode(Files.readAllBytes(file));
    }

    public static Result decode(byte[] data) {
        Map<String, String> header = parseHeader(data);
        StitchList out = new StitchList();
        int x = 0;
        int y = 0;
        int block = 0;
        int sequins = 0;
        int off = Math.min(DstWriter.HEADER_SIZE, data.length);
        for (; off + 3 <= data.length; off += 3) {
            int b0 = data[off] & 0xFF;
            int b1 = data[off + 1] & 0xFF;
            int b2 = data[off + 2] & 0xFF;
            x += decode(b0, b1, b2, DstWriter.X_POS, DstWriter.X_NEG);
            y -= decode(b0, b1, b2, DstWriter.Y_POS, DstWriter.Y_NEG);
            // Reihenfolge der Masken wie in dst_read_stitches.
            if ((b2 & 0xF3) == 0xF3) {
                out.add(StitchList.END, x / 10.0, y / 10.0, Kind.FILL, block);
                int after = (data.length - off - 3) / 3;
                return new Result(out, header, true, after, sequins);
            } else if ((b2 & 0xC3) == 0xC3) {
                out.add(StitchList.COLOR_CHANGE, x / 10.0, y / 10.0, Kind.FILL, block);
                block++;
            } else if ((b2 & 0x43) == 0x43) {
                sequins++;
            } else if ((b2 & 0x83) == 0x83) {
                out.add(StitchList.JUMP, x / 10.0, y / 10.0, Kind.PAUSE_TRAVEL, block);
            } else {
                out.add(StitchList.STITCH, x / 10.0, y / 10.0, Kind.FILL, block);
            }
        }
        return new Result(out, header, false, 0, sequins);
    }

    /** Wert einer Achse aus den Ternärbits (y mit +y nach oben). */
    static int decode(int b0, int b1, int b2, int[] pos, int[] neg) {
        int v = 0;
        for (int k = 0; k < DstWriter.DIGIT.length; k++) {
            int b = switch (DstWriter.DIGIT_BYTE[k]) {
                case 0 -> b0;
                case 1 -> b1;
                default -> b2;
            };
            v += DstWriter.DIGIT[k] * (((b >> pos[k]) & 1) - ((b >> neg[k]) & 1));
        }
        return v;
    }

    private static Map<String, String> parseHeader(byte[] data) {
        Map<String, String> header = new LinkedHashMap<>();
        int end = Math.min(DstWriter.HEADER_SIZE, data.length);
        int start = 0;
        for (int i = 0; i < end; i++) {
            if (data[i] == '\r' || data[i] == '\n') {
                String line = new String(data, start, i - start, StandardCharsets.ISO_8859_1).strip();
                if (line.length() > 3 && line.charAt(2) == ':') {
                    header.put(line.substring(0, 2).strip(), line.substring(3).strip());
                }
                start = i + 1;
            }
        }
        return header;
    }

    /**
     * Schnitte ergänzen wie pyembroidery {@code EmbPattern.interpolate_trims(trimAt, None, True)}:
     * erreicht eine Sprungkette nach einem Stich {@code trimAt} Datensätze, wird davor ein TRIM
     * eingefügt. Nach Farbwechsel, Schnitt oder Dateianfang gibt es keinen neuen Schnitt. Eine
     * Kette, deren Summe auf 0 zurückkommt, wird gelöscht (Clipping) — so verschwindet der
     * Schnittdreier des Schreibers ohne Einstich.
     */
    public static TrimView interpolateTrims(StitchList raw, int trimAt) {
        int n = raw.size();
        // Ergebnis als Arbeitsfelder; Löschen am Ende setzt einfach die Länge zurück.
        byte[] cmd = new byte[n + n / 3 + 4];
        int[] src = new int[cmd.length];
        int m = 0;
        long x = 0;
        long y = 0;
        int jumpCount = 0;
        int jumpStart = 0;
        long jumpDx = 0;
        long jumpDy = 0;
        boolean jumping = false;
        boolean trimmed = true;
        for (int i = 0; i < n; i++) {
            byte c = raw.cmd(i);
            // In ganzen Einheiten rechnen, damit eine Kette exakt auf 0 zurückkommt.
            long ux = Math.round(raw.x(i) * 10.0);
            long uy = Math.round(raw.y(i) * 10.0);
            long dx = ux - x;
            long dy = uy - y;
            x = ux;
            y = uy;
            if (m + 2 > cmd.length) {
                int cap = cmd.length * 2;
                cmd = Arrays.copyOf(cmd, cap);
                src = Arrays.copyOf(src, cap);
            }
            cmd[m] = c;
            src[m] = i;
            m++;
            if (c == StitchList.STITCH) {
                trimmed = false;
                jumping = false;
            } else if (c == StitchList.COLOR_CHANGE || c == StitchList.TRIM) {
                trimmed = true;
                jumping = false;
            }
            if (c != StitchList.JUMP) {
                continue;
            }
            if (!jumping) {
                jumpDx = 0;
                jumpDy = 0;
                jumpCount = 0;
                jumpStart = m - 1;
                jumping = true;
            }
            jumpCount++;
            jumpDx += dx;
            jumpDy += dy;
            if (!trimmed && jumpCount == trimAt) {
                // TRIM vor der Kette einfügen; er liegt auf dem Eintrag davor (EmbPattern.insert_stitch_relative).
                System.arraycopy(cmd, jumpStart, cmd, jumpStart + 1, m - jumpStart);
                System.arraycopy(src, jumpStart, src, jumpStart + 1, m - jumpStart);
                cmd[jumpStart] = StitchList.TRIM;
                src[jumpStart] = -1 - src[jumpStart + 1];
                m++;
                jumpStart++;
                trimmed = true;
            }
            if (jumpDx == 0 && jumpDy == 0) {
                m = jumpStart;
            }
        }
        StitchList out = new StitchList();
        int[] source = new int[m];
        for (int i = 0; i < m; i++) {
            // Eingefügte TRIM tragen −1 − (Kettenanfang) und liegen auf dem Eintrag davor.
            int s = src[i] >= 0 ? src[i] : -1 - src[i];
            int at = src[i] >= 0 ? s : s - 1;
            out.add(cmd[i], raw.x(at), raw.y(at), raw.kind(s), raw.layer(s));
            source[i] = s;
        }
        return new TrimView(out, source);
    }
}
