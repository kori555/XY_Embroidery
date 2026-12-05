package stick.io;

import java.util.Arrays;
import java.util.Locale;
import stick.plan.StitchList;

/**
 * Die Stichfolge eines Plans als formatneutrale Datensätze auf dem 0,1-mm-Raster.
 *
 * <p>Alle Maschinenformate teilen dieselbe Übersetzung: Runden auf ganze Einheiten
 * (wie {@link StitchList#quantize()}), Ursprung in die Mitte der Einstiche legen,
 * vom Ursprung mit Sprüngen zum ersten Punkt fahren, Sprünge auf die Datensatzgrenze
 * des Formats zerlegen. Die Lagen sind absolut (Einheiten relativ zum Ursprung) und
 * behalten y nach unten — so rechnet auch pyembroidery intern; erst die Schreiber
 * drehen y für die Datei um. Absolute Lagen statt Differenzen verhindern, dass sich
 * Rundungsfehler über viele Datensätze aufsummieren.</p>
 */
final class Records {

    static final byte STITCH = StitchList.STITCH;
    static final byte JUMP = StitchList.JUMP;
    static final byte TRIM = StitchList.TRIM;
    static final byte COLOR_CHANGE = StitchList.COLOR_CHANGE;
    static final byte END = StitchList.END;

    /** Ursprung in globalen Einheiten (0,1 mm, y nach unten). */
    final int originX;
    final int originY;
    /** Ausdehnung der Einstiche relativ zum Ursprung; alles 0 ohne Einstiche. */
    final int minX;
    final int minY;
    final int maxX;
    final int maxY;

    private byte[] cmd = new byte[256];
    private int[] xs = new int[256];
    private int[] ys = new int[256];
    /** Farbblock (0 = erste Garnfarbe), zählt die Farbwechsel davor. */
    private int[] blocks = new int[256];
    private int n;
    private int block;

    private Records(int originX, int originY, int minX, int minY, int maxX, int maxY) {
        this.originX = originX;
        this.originY = originY;
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
    }

    /** Rundet mm auf ganze 0,1-mm-Einheiten — genau wie {@link StitchList#quantize()}. */
    static int units(double mm) {
        return (int) Math.round(mm * 10.0);
    }

    /**
     * Übersetzt eine Stichliste.
     *
     * @param maxRecord größte Bewegung je Datensatz und Achse (DST 121, EXP/JEF 127, PEC 2047)
     * @param landing   nach einer Sprungkette einen Stich der Länge 0 am Landepunkt
     *                  setzen, bevor weitergestickt wird. Industriemaschinen stechen am
     *                  Ende eines Sprungs nicht ein; für uns ist jeder Landepunkt aber ein
     *                  Nadelpunkt (Anker des Vernähens). pyembroidery schreibt EXP, PES und
     *                  JEF genauso („full jump“). DST braucht das nicht: dort ist der
     *                  Landepunkt selbst der Einstich.
     * @param format    Formatname für Fehlermeldungen
     * @throws IllegalStateException wenn ein STITCH länger als {@code maxRecord} ist
     *                               (die Planung garantiert kürzere; nie stillschweigend
     *                               in Sprünge verwandeln) oder nach END noch Einträge folgen
     */
    static Records of(StitchList list, int maxRecord, boolean landing, String format) {
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int y1 = Integer.MIN_VALUE;
        for (int i = 0; i < list.size(); i++) {
            if (list.isNeedle(i)) {
                int ux = units(list.x(i));
                int uy = units(list.y(i));
                x0 = Math.min(x0, ux);
                y0 = Math.min(y0, uy);
                x1 = Math.max(x1, ux);
                y1 = Math.max(y1, uy);
            }
        }
        Records r;
        if (x0 > x1) {
            r = new Records(0, 0, 0, 0, 0, 0);
        } else {
            int ox = (int) Math.round((x0 + (double) x1) / 2.0);
            int oy = (int) Math.round((y0 + (double) y1) / 2.0);
            r = new Records(ox, oy, x0 - ox, y0 - oy, x1 - ox, y1 - oy);
        }
        r.translate(list, maxRecord, landing, format);
        return r;
    }

    private void translate(StitchList list, int maxRecord, boolean landing, String format) {
        int cx = 0;
        int cy = 0;
        boolean started = false;
        boolean jumping = false;
        for (int i = 0; i < list.size(); i++) {
            byte c = list.cmd(i);
            if (c == END) {
                if (i != list.size() - 1) {
                    throw new IllegalStateException(String.format(Locale.ROOT,
                            "Nach dem Endbefehl (Eintrag %d von %d) folgen noch Einträge — die Stichliste ist fehlerhaft.",
                            i + 1, list.size()));
                }
                break;
            }
            if (c == TRIM || c == COLOR_CHANGE) {
                if (c == COLOR_CHANGE) {
                    block++;
                }
                add(c, cx, cy);
                jumping = false;
                continue;
            }
            int px = units(list.x(i)) - originX;
            int py = units(list.y(i)) - originY;
            if (c == JUMP) {
                jumping |= jumpTo(cx, cy, px, py, maxRecord) > 0;
            } else if (!started) {
                // Anfahrt vom Ursprung: der Einstich am Ziel ist der letzte Sprung (DST)
                // bzw. der Landestich (andere Formate).
                if (jumpTo(cx, cy, px, py, maxRecord) == 0 || landing) {
                    add(STITCH, px, py);
                }
                jumping = false;
            } else {
                int reach = Math.max(Math.abs(px - cx), Math.abs(py - cy));
                if (reach > maxRecord) {
                    throw new IllegalStateException(String.format(Locale.GERMANY,
                            "Stich %d ist %.1f mm lang; ein %s-Stich darf höchstens %.1f mm lang sein "
                                    + "(Fehler in der Planung — lange Wege müssen Sprünge nach einer Pause sein).",
                            i + 1, reach / 10.0, format, maxRecord / 10.0));
                }
                if (jumping && landing && reach > 0) {
                    add(STITCH, cx, cy);
                }
                add(STITCH, px, py);
                jumping = false;
            }
            started = true;
            cx = px;
            cy = py;
        }
        add(END, cx, cy);
    }

    /** Zerlegt einen Sprung in die kleinste Zahl gleich langer Datensätze; liefert deren Anzahl. */
    private int jumpTo(int cx, int cy, int px, int py, int maxRecord) {
        int dx = px - cx;
        int dy = py - cy;
        int k = (Math.max(Math.abs(dx), Math.abs(dy)) + maxRecord - 1) / maxRecord;
        for (int j = 1; j <= k; j++) {
            add(JUMP, cx + (int) Math.round((double) dx * j / k), cy + (int) Math.round((double) dy * j / k));
        }
        return k;
    }

    private void add(byte c, int x, int y) {
        if (n == cmd.length) {
            int cap = n * 2;
            cmd = Arrays.copyOf(cmd, cap);
            xs = Arrays.copyOf(xs, cap);
            ys = Arrays.copyOf(ys, cap);
            blocks = Arrays.copyOf(blocks, cap);
        }
        cmd[n] = c;
        xs[n] = x;
        ys[n] = y;
        blocks[n] = block;
        n++;
    }

    int size() {
        return n;
    }

    byte cmd(int i) {
        return cmd[i];
    }

    int x(int i) {
        return xs[i];
    }

    int y(int i) {
        return ys[i];
    }

    int block(int i) {
        return blocks[i];
    }

    /** Anzahl der Farbblöcke (Farbwechsel + 1). */
    int blockCount() {
        return block + 1;
    }

    int count(byte c) {
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (cmd[i] == c) {
                k++;
            }
        }
        return k;
    }

    /** ASCII-Name für Dateiköpfe: Umlaute umschreiben, Steuer- und Sonderzeichen ersetzen, kürzen. */
    static String asciiName(String name, int maxLen) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < maxLen; i++) {
            char ch = name.charAt(i);
            switch (ch) {
                case 'ä' -> sb.append("ae");
                case 'ö' -> sb.append("oe");
                case 'ü' -> sb.append("ue");
                case 'Ä' -> sb.append("Ae");
                case 'Ö' -> sb.append("Oe");
                case 'Ü' -> sb.append("Ue");
                case 'ß' -> sb.append("ss");
                default -> sb.append(ch >= 0x20 && ch < 0x7F ? ch : '_');
            }
        }
        return sb.length() > maxLen ? sb.substring(0, maxLen) : sb.toString();
    }
}
