package stick.io;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import stick.plan.StitchList;
import stick.settings.Machine;

/**
 * Selbstprüfung einer geschriebenen DST-Datei aus Sicht des Backends.
 *
 * <p>Die Datei wird neu gelesen und so behandelt, wie das Backend es tut:
 * pyembroidery-Standardlesen (≥ 3 Sprünge nach einem Stich = Schneide-Pause,
 * Ketten mit Summe 0 fallen weg), die Sprungkette am Dateianfang wird auf ihr Ziel
 * gelegt, geprüft wird ab dem ersten Nadelpunkt auf dem 0,1-mm-Raster. Sprünge
 * nach einem Schnitt oder Farbwechsel kurbelt der Nutzer von Hand; sie zählen
 * nicht gegen die Bewegungsgrenze.</p>
 */
public final class DstCheck {

    /** Ergebnis der Prüfung. */
    public static final class Report {
        /** Probleme als deutsche Sätze; leer = alles in Ordnung. */
        public final List<String> problems;
        /** Einstiche, die das Backend näht (STITCH + JUMP nach dem Einlesen). */
        public final int needles;
        public final int trims;
        public final int colorChanges;
        /** Sprung-Datensätze nach Schnitt oder Farbwechsel — von Hand gekurbelt. */
        public final int handMoves;
        /** Längste Bewegung, die mit voller Geschwindigkeit genäht wird (0,1-mm-Einheiten, Tschebyschew). */
        public final int maxMoveUnits;
        public final int movesOverLimit;
        public final double widthMm;
        public final double heightMm;
        public final boolean hasEnd;
        /** Nähzeit ohne Pausen: Einstiche × 60 / Stiche pro Minute. */
        public final double seconds;

        Report(List<String> problems, int needles, int trims, int colorChanges, int handMoves,
               int maxMoveUnits, int movesOverLimit, double widthMm, double heightMm, boolean hasEnd,
               double seconds) {
            this.problems = Collections.unmodifiableList(problems);
            this.needles = needles;
            this.trims = trims;
            this.colorChanges = colorChanges;
            this.handMoves = handMoves;
            this.maxMoveUnits = maxMoveUnits;
            this.movesOverLimit = movesOverLimit;
            this.widthMm = widthMm;
            this.heightMm = heightMm;
            this.hasEnd = hasEnd;
            this.seconds = seconds;
        }
    }

    private DstCheck() {
    }

    /** Liste der Probleme (deutsch); leer, wenn die Datei so gestickt werden kann. */
    public static List<String> check(Path file, Machine machine) throws IOException {
        return analyze(file, machine).problems;
    }

    /** Wie {@link #check(Path, Machine)}, für eine Datei im Speicher (z. B. hochgeladen oder frisch kodiert). */
    public static List<String> check(byte[] data, Machine machine) {
        return analyze(data, machine).problems;
    }

    public static Report analyze(Path file, Machine machine) throws IOException {
        return analyze(DstReader.read(file), machine);
    }

    /** Prüft DST-Bytes ohne Umweg über eine Datei; Ergebnis wie {@link #analyze(Path, Machine)}. */
    public static Report analyze(byte[] data, Machine machine) {
        return analyze(DstReader.decode(data), machine);
    }

    /** Prüft eine schon gelesene Datei (etwa, wenn der Aufrufer die Datensätze auch selbst braucht). */
    public static Report analyze(DstReader.Result raw, Machine machine) {
        List<String> problems = new ArrayList<>();
        if (!raw.hasEnd) {
            problems.add("Die Datei endet ohne Endbefehl (00 00 F3).");
        } else if (raw.recordsAfterEnd > 0) {
            problems.add(String.format(Locale.ROOT,
                    "Nach dem Endbefehl stehen noch %d Datensätze — das Backend liest sie nicht.",
                    raw.recordsAfterEnd));
        }
        StitchList rec = raw.stitches;
        DstReader.TrimView tv = DstReader.interpolateTrims(rec, 3);
        StitchList view = tv.stitches();
        checkTrims(rec, tv, problems);

        int limit = machine.maxStepUnits();
        int n = view.size();
        int lead = 0;
        while (lead < n && view.cmd(lead) == StitchList.JUMP) {
            lead++;
        }
        // Das Backend legt ≥ 2 Anfangssprünge auf ihr Ziel und fährt dorthin; geprüft wird ab dort.
        int from = lead >= 2 ? lead - 1 : 0;
        while (from < n && !view.isNeedle(from)) {
            from++;
        }
        int needles = 0;
        int trims = 0;
        int colorChanges = 0;
        int hand = 0;
        int maxMove = 0;
        int over = 0;
        int firstOver = -1;
        boolean paused = false;
        long cx = from < n ? units(view.x(from)) : 0;
        long cy = from < n ? units(view.y(from)) : 0;
        long x0 = Long.MAX_VALUE;
        long y0 = Long.MAX_VALUE;
        long x1 = Long.MIN_VALUE;
        long y1 = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            byte c = view.cmd(i);
            if (c == StitchList.TRIM) {
                trims++;
                paused = true;
                continue;
            }
            if (c == StitchList.COLOR_CHANGE) {
                colorChanges++;
                paused = true;
                continue;
            }
            if (!view.isNeedle(i)) {
                continue;
            }
            needles++;
            long ux = units(view.x(i));
            long uy = units(view.y(i));
            x0 = Math.min(x0, ux);
            y0 = Math.min(y0, uy);
            x1 = Math.max(x1, ux);
            y1 = Math.max(y1, uy);
            if (i <= from) {
                continue;
            }
            if (c == StitchList.JUMP && paused) {
                hand++;
            } else {
                int reach = (int) Math.max(Math.abs(ux - cx), Math.abs(uy - cy));
                maxMove = Math.max(maxMove, reach);
                if (reach > limit) {
                    over++;
                    firstOver = firstOver < 0 ? tv.source()[i] + 1 : firstOver;
                }
                paused = false;
            }
            cx = ux;
            cy = uy;
        }
        if (over > 0) {
            problems.add(String.format(Locale.GERMANY,
                    "%d Bewegungen sind länger als erlaubt (%.1f mm bei %d Stichen/min); die längste misst %.1f mm, "
                            + "die erste steht bei Datensatz %d.",
                    over, limit / 10.0, machine.spm, maxMove / 10.0, firstOver));
        }
        double w = needles > 0 ? (x1 - x0) / 10.0 : 0;
        double h = needles > 0 ? (y1 - y0) / 10.0 : 0;
        if (needles > 0) {
            checkHoop(view, (x0 + x1) / 2.0, (y0 + y1) / 2.0, w, h, machine, problems);
        } else {
            problems.add("Die Datei enthält keine Stiche.");
        }
        return new Report(problems, needles, trims, colorChanges, hand, maxMove, over, w, h, raw.hasEnd,
                needles * 60.0 / Math.max(1, machine.spm));
    }

    /** Jeder Schnitt muss vom Schnittdreier stammen, und jeder Dreier muss einer werden. */
    private static void checkTrims(StitchList rec, DstReader.TrimView tv, List<String> problems) {
        StitchList view = tv.stitches();
        for (int i = 0; i < view.size(); i++) {
            if (view.cmd(i) != StitchList.TRIM) {
                continue;
            }
            int s = tv.source()[i];
            if (!isTrimTriple(rec, s)) {
                int k = 0;
                while (s + k < rec.size() && rec.cmd(s + k) == StitchList.JUMP) {
                    k++;
                }
                problems.add(String.format(Locale.ROOT,
                        "Ungewollte Schneide-Pause bei Datensatz %d: %d Sprünge direkt nach einem Stich "
                                + "werden beim Einlesen zu einem Schnitt.", s + 1, k));
            }
        }
        for (int s = 0; s < rec.size(); s++) {
            if (isTrimTriple(rec, s) && (s == 0 || rec.cmd(s - 1) != StitchList.STITCH)) {
                problems.add(String.format(Locale.ROOT,
                        "Der Schnittbefehl bei Datensatz %d steht nicht direkt nach einem Stich "
                                + "und wird nicht als Pause erkannt.", s + 1));
            }
        }
    }

    /** Die Sprünge (+2,+2), (−4,−4), (+2,+2) in Einheiten (y nach unten), wie {@link DstWriter} sie schreibt. */
    static boolean isTrimTriple(StitchList rec, int s) {
        if (s + 2 >= rec.size()) {
            return false;
        }
        long px = s > 0 ? units(rec.x(s - 1)) : 0;
        long py = s > 0 ? units(rec.y(s - 1)) : 0;
        int[] d = {2, -4, 2};
        for (int k = 0; k < 3; k++) {
            long x = units(rec.x(s + k));
            long y = units(rec.y(s + k));
            if (rec.cmd(s + k) != StitchList.JUMP || x - px != d[k] || y - py != d[k]) {
                return false;
            }
            px = x;
            py = y;
        }
        return true;
    }

    /** Rahmenprüfung wie transform._in_rounded_hoop: Mitte der Einstiche = Rahmenmitte. */
    private static void checkHoop(StitchList view, double cx, double cy, double w, double h, Machine m,
                                  List<String> problems) {
        double hw = m.hoopWidthMm / 2;
        double hh = m.hoopHeightMm / 2;
        if (w > m.hoopWidthMm || h > m.hoopHeightMm) {
            problems.add(String.format(Locale.GERMANY,
                    "Das Muster ist %.1f × %.1f mm groß und passt nicht in den Rahmen „%s“ (%.0f × %.0f mm).",
                    w, h, m.hoopName, m.hoopWidthMm, m.hoopHeightMm));
            return;
        }
        double r = Math.max(0, Math.min(m.hoopCornerMm, Math.min(hw, hh)));
        for (int i = 0; i < view.size(); i++) {
            if (!view.isNeedle(i)) {
                continue;
            }
            double dx = Math.abs(units(view.x(i)) - cx) / 10.0 - (hw - r);
            double dy = Math.abs(units(view.y(i)) - cy) / 10.0 - (hh - r);
            if (dx > 0 && dy > 0 && dx * dx + dy * dy > r * r) {
                problems.add(String.format(Locale.GERMANY,
                        "Das Muster ragt in eine abgerundete Ecke des Rahmens „%s“ (Eckradius %.0f mm).",
                        m.hoopName, m.hoopCornerMm));
                return;
            }
        }
    }

    private static long units(double mm) {
        return Math.round(mm * 10.0);
    }
}
