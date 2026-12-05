package stick.io;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import stick.plan.Plan;

/**
 * Schreibt Janome JEF (wie pyembroidery {@code JefWriter.py} mit Standardeinstellungen).
 *
 * <p>Kopf mit Datum, Farbanzahl, Rahmengröße und Abständen zu den Standardrahmen,
 * dann je Farbblock der nächste Eintrag der Janome-Palette (ohne direkte
 * Wiederholung). Stiche als 2 Byte (dx, −dy), Sprung {@code 80 02 dx dy},
 * Farbwechsel {@code 80 01 00 00}, Ende {@code 80 10}. Einen Schnittbefehl hat JEF
 * nicht: pyembroidery schreibt TRIM standardmäßig nicht und liest eine Sprungkette
 * über 3 mm nach einem Stich als Schnitt — so kommt der Schnitt vor der
 * Pausen-Fahrt beim Einlesen wieder zurück. Ist die Fahrt nach dem Schnitt kürzer
 * (ein kurzer Stich oder gar keine Bewegung, etwa bei kleiner „max. Brücke“), steht
 * an der Schnittstelle ein Umweg aus zwei Sprüngen ({@value #DETOUR} Einheiten hin
 * und zurück): pyembroidery setzt dort den Schnitt und verwirft die Sprünge, weil
 * sie sich aufheben. Höchstens ±127 Einheiten je Datensatz, nach jeder Sprungkette
 * ein Landestich.</p>
 */
public final class JefWriter {

    public static final int MAX_RECORD = 127;
    /** Sprungweite des Schnitt-Umwegs: knapp über pyembroideries Schnittschwelle von 3 mm. */
    static final int DETOUR = 31;
    /** pyembroideries Schnittschwelle (trim_distance 3 mm) in Einheiten. */
    private static final int TRIM_DISTANCE = 30;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private JefWriter() {
    }

    public static void write(Plan plan, Path file) throws IOException {
        AtomicFile.write(file, encode(plan, LocalDateTime.now()));
    }

    /** Die komplette Datei; {@code date} steht im Kopf (fest vorgeben für gleiche Bytes in Tests). */
    public static byte[] encode(Plan plan, LocalDateTime date) {
        Records r = Records.of(plan.stitches, MAX_RECORD, true, "JEF");
        int colors = r.blockCount();
        int[] palette = ThreadPalette.nonRepeating(ThreadPalette.blockColors(plan, colors), ThreadPalette.JEF);
        boolean[] detour = detours(r);
        int words = 1;
        for (int i = 0; i < r.size(); i++) {
            byte c = r.cmd(i);
            words += c == Records.STITCH ? 1 : c == Records.JUMP || c == Records.COLOR_CHANGE ? 2 : 0;
            words += detour[i] ? 4 : 0;
        }
        int width = r.maxX - r.minX;
        int height = r.maxY - r.minY;
        int halfW = (int) Math.rint(width / 2.0);
        int halfH = (int) Math.rint(height / 2.0);

        ByteArrayOutputStream out = new ByteArrayOutputStream(0x74 + colors * 8 + words * 2);
        int32(out, 0x74 + colors * 8);
        int32(out, 0x14);
        out.writeBytes(DATE.format(date).getBytes(StandardCharsets.US_ASCII));
        out.write(0);
        out.write(0);
        int32(out, colors);
        int32(out, words);
        int32(out, hoop(width, height));
        int32(out, halfW);
        int32(out, halfH);
        int32(out, halfW);
        int32(out, halfH);
        hoopEdge(out, 550 - halfW, 550 - halfH);
        hoopEdge(out, 250 - halfW, 250 - halfH);
        hoopEdge(out, 700 - halfW, 1000 - halfH);
        hoopEdge(out, 700 - halfW, 1000 - halfH);
        for (int p : palette) {
            int32(out, p);
        }
        for (int i = 0; i < colors; i++) {
            int32(out, 0x0D);
        }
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
                    out.write(0x02);
                    out.write(dx);
                    out.write(-dy);
                }
                case Records.COLOR_CHANGE -> {
                    out.write(0x80);
                    out.write(0x01);
                    out.write(0);
                    out.write(0);
                }
                case Records.TRIM -> {
                    // Kein Befehl (siehe Klassenbeschreibung) — nur der Umweg, wo die Fahrt
                    // danach den Schnitt beim Einlesen nicht von selbst erkennen lässt.
                    if (detour[i]) {
                        int d = r.x(i) > 0 ? -DETOUR : DETOUR; // zur Mitte hin, nicht über den Rand
                        for (int sign : new int[]{1, -1}) {
                            out.write(0x80);
                            out.write(0x02);
                            out.write(sign * d);
                            out.write(0);
                        }
                    }
                }
                default -> {
                    // END folgt nach der Schleife.
                }
            }
            px = r.x(i);
            py = r.y(i);
        }
        out.write(0x80);
        out.write(0x10);
        return out.toByteArray();
    }

    /**
     * Welche Schnitte einen Umweg brauchen: pyembroidery ({@code interpolate_trims}) setzt
     * einen Schnitt nur, wenn nach einem Stich eine Sprungkette mehr als 3 mm auf einer
     * Achse zurücklegt. Schnitte direkt nach einem Farbwechsel oder Schnitt zählen dort
     * nicht (die Maschine hält ohnehin) und brauchen keinen.
     */
    static boolean[] detours(Records r) {
        boolean[] need = new boolean[r.size()];
        boolean stitched = false;
        for (int i = 0; i < r.size(); i++) {
            byte c = r.cmd(i);
            if (c == Records.STITCH) {
                stitched = true;
            } else if (c == Records.COLOR_CHANGE) {
                stitched = false;
            } else if (c == Records.TRIM) {
                if (stitched) {
                    boolean far = false;
                    for (int j = i + 1; j < r.size() && r.cmd(j) == Records.JUMP && !far; j++) {
                        far = Math.abs(r.x(j) - r.x(i)) > TRIM_DISTANCE
                                || Math.abs(r.y(j) - r.y(i)) > TRIM_DISTANCE;
                    }
                    need[i] = !far;
                }
                stitched = false;
            }
        }
        return need;
    }

    /** Rahmencode aus der Mustergröße in Einheiten (pyembroidery get_jef_hoop_size). */
    static int hoop(int width, int height) {
        if (width < 500 && height < 500) {
            return 1;
        }
        if (width < 1260 && height < 1100) {
            return 3;
        }
        if (width < 1400 && height < 2000) {
            return 2;
        }
        if (width < 2000 && height < 2000) {
            return 4;
        }
        return 0;
    }

    private static void hoopEdge(ByteArrayOutputStream out, int x, int y) {
        boolean fits = Math.min(x, y) >= 0;
        for (int k = 0; k < 2; k++) {
            int32(out, fits ? x : -1);
            int32(out, fits ? y : -1);
        }
    }

    private static void int32(ByteArrayOutputStream out, int v) {
        out.write(v);
        out.write(v >> 8);
        out.write(v >> 16);
        out.write(v >> 24);
    }
}
