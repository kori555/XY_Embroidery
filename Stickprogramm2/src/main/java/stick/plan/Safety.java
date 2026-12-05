package stick.plan;

import stick.settings.Machine;
import stick.stitch.Kind;

/**
 * Letzte Prüfung der Stichliste auf dem 0,1-mm-Raster der Datei.
 *
 * <p>Die Generatoren planen schon unter der Maschinengrenze; erst das Runden auf
 * ganze Einheiten entscheidet aber, was die Maschine wirklich fährt. Deshalb hier,
 * nach dem Runden:</p>
 * <ol>
 *   <li>Jeder STITCH, dessen Tschebyschew-Weg {@link Machine#maxStepUnits()}
 *       übersteigt, wird in gleich lange Stücke geteilt (sollte nie nötig sein; die
 *       Zahl wird gemeldet).</li>
 *   <li>STITCH ohne Bewegung (gleicher Rasterpunkt wie der Einstich davor) fällt weg —
 *       außer Vernähstichen und dem Stich direkt vor einem TRIM, den das Backend als
 *       Auslöser der Schneide-Pause braucht.</li>
 *   <li>Innere Stiche unter {@link Machine#minStitchMm} werden verschmolzen, indem der
 *       Mittelpunkt entfällt — sofern die neue Bewegung die Grenze einhält, der Punkt
 *       kein Vernähstich ist und dort keine Wende liegt (Richtungswechsel über 90°:
 *       Reihenenden sind absichtlich kurz).</li>
 *   <li>Was dann noch zu kurz ist (Wenden, Anschlüsse an Vernähstiche und Brücken,
 *       vom Runden verkürzte Stiche), wird verlängert: Ein Punkt rückt um höchstens
 *       0,22 mm auf einen Nachbarpunkt des Rasters.</li>
 * </ol>
 * <p>JUMP, TRIM, COLOR_CHANGE und END werden nie verschoben oder entfernt (Befehle tragen
 * nur die Nadellage mit, wenn der Stich davor rückt).</p>
 */
public final class Safety {

    /**
     * Was die Prüfung geändert hat.
     *
     * @param mergedShort    kurze Stiche, deren Zielpunkt entfiel
     * @param lengthenedShort kurze Stiche, verlängert durch Verschieben eines Punkts um höchstens
     *                       {@link #NUDGE_UNITS} Einheiten
     */
    public record Result(StitchList stitches, int splitMoves, int removedDuplicates, int mergedShort,
                         int lengthenedShort) {
    }

    /**
     * So weit (Einheiten, euklidisch) darf ein Punkt rücken, um einen kurzen Stich zu
     * verlängern: √5 ≈ 0,22 mm, gut eine halbe Fadenbreite.
     */
    public static final double NUDGE_UNITS = 2.25;
    /** So viele Einstiche vor und nach einem Punkt werden nach Vernähstichen auf ihm abgesucht. */
    private static final int TIE_REACH = 4;
    /** Verschiebungen je Achse, die in Frage kommen (−2 … 2). */
    private static final int NUDGE_REACH = 2;

    private Safety() {
    }

    public static Result apply(StitchList in, Machine machine) {
        StitchList q = in.slice(0, in.size());
        q.quantize();
        int limit = machine.maxStepUnits();
        int[] split = new int[1];
        StitchList a = split(q, limit, split);
        int[] dups = new int[1];
        StitchList b = dropDuplicates(a, dups);
        int[] merged = new int[1];
        StitchList c = mergeShort(b, limit, machine.minStitchMm, merged);
        int lengthened = lengthenShort(c, limit, machine.minStitchMm);
        return new Result(c, split[0], dups[0], merged[0], lengthened);
    }

    /** Teilt zu lange Stiche in n gleiche Stücke (n = ⌈Weg / Grenze⌉), auf ganze Einheiten gerundet. */
    private static StitchList split(StitchList in, int limit, int[] count) {
        StitchList out = new StitchList();
        int prev = -1;
        for (int i = 0; i < in.size(); i++) {
            if (in.cmd(i) == StitchList.STITCH && prev >= 0) {
                long ax = units(in.x(prev));
                long ay = units(in.y(prev));
                long dx = units(in.x(i)) - ax;
                long dy = units(in.y(i)) - ay;
                long reach = Math.max(Math.abs(dx), Math.abs(dy));
                if (reach > limit) {
                    int n = (int) ((reach + limit - 1) / limit);
                    for (int k = 1; k < n; k++) {
                        out.stitch(Math.round(ax + (double) dx * k / n) / 10.0,
                                Math.round(ay + (double) dy * k / n) / 10.0, in.kind(i), in.layer(i));
                    }
                    count[0]++;
                }
            }
            out.add(in.cmd(i), in.x(i), in.y(i), in.kind(i), in.layer(i));
            if (in.isNeedle(i)) {
                prev = i;
            }
        }
        return out;
    }

    private static StitchList dropDuplicates(StitchList in, int[] count) {
        StitchList out = new StitchList();
        int prev = -1;
        for (int i = 0; i < in.size(); i++) {
            boolean beforeTrim = i + 1 < in.size() && in.cmd(i + 1) == StitchList.TRIM;
            if (in.cmd(i) == StitchList.STITCH && prev >= 0 && in.kind(i) != Kind.TIE && !beforeTrim
                    && same(in, prev, i)) {
                count[0]++;
                continue;
            }
            out.add(in.cmd(i), in.x(i), in.y(i), in.kind(i), in.layer(i));
            if (in.isNeedle(i)) {
                prev = i;
            }
        }
        return out;
    }

    /**
     * Verschmilzt kurze Stiche. Betrachtet wird jeweils ein STITCH i zwischen dem
     * zuletzt behaltenen Einstich p und dem nächsten Eintrag n, beide durch reine
     * STITCH-Bewegungen verbunden (kein Befehl dazwischen).
     */
    private static StitchList mergeShort(StitchList in, int limit, double minStitchMm, int[] count) {
        StitchList out = new StitchList();
        double min2 = minStitchMm * 10 * minStitchMm * 10;
        int size = in.size();
        for (int i = 0; i < size; i++) {
            int last = out.size() - 1;
            boolean candidate = in.cmd(i) == StitchList.STITCH && in.kind(i) != Kind.TIE
                    && last >= 0 && out.isNeedle(last)
                    && i + 1 < size && in.cmd(i + 1) == StitchList.STITCH;
            if (candidate) {
                long px = units(out.x(last));
                long py = units(out.y(last));
                long ix = units(in.x(i));
                long iy = units(in.y(i));
                long nx = units(in.x(i + 1));
                long ny = units(in.y(i + 1));
                double d1x = ix - px;
                double d1y = iy - py;
                boolean shortStitch = d1x * d1x + d1y * d1y < min2;
                boolean turn = d1x * (nx - ix) + d1y * (ny - iy) < 0;
                boolean fits = Math.max(Math.abs(nx - px), Math.abs(ny - py)) <= limit;
                if (shortStitch && !turn && fits) {
                    count[0]++;
                    continue;
                }
            }
            out.add(in.cmd(i), in.x(i), in.y(i), in.kind(i), in.layer(i));
        }
        return out;
    }

    /**
     * Was nach dem Verschmelzen noch zu kurz ist (Wenden, Anschlüsse an Vernähstiche,
     * Stiche, die erst das Runden auf 0,1 mm unter die Mindestlänge gebracht hat), wird
     * verlängert: Der Zielpunkt — oder, wenn das nicht geht, der Punkt davor — rückt auf
     * einen Nachbarpunkt des Rasters, höchstens {@link #NUDGE_UNITS} Einheiten weit und
     * nie über die bisherige Ausdehnung des Musters hinaus. Das
     * ist weniger als eine halbe Fadenbreite: Wenden bleiben Wenden, Ecken von Brücken
     * werden nicht abgeschnitten. Vernähstiche, Sprünge und Befehle bleiben, wo sie sind;
     * die Nachbarbewegungen müssen die Grenze einhalten und dürfen nicht kurz werden.
     *
     * @return Zahl der verlängerten Stiche
     */
    private static int lengthenShort(StitchList l, int limit, double minStitchMm) {
        double min2 = minStitchMm * 10 * minStitchMm * 10 - 1e-9;
        double[] b = l.bounds();
        if (Double.isNaN(b[0])) {
            return 0;
        }
        // Das Muster darf dabei nicht wachsen: Die eingestellte Breite bleibt die Breite.
        long[] box = {units(b[0]), units(b[1]), units(b[2]), units(b[3])};
        int count = 0;
        int prev = -1;
        for (int i = 0; i < l.size(); i++) {
            if (!l.isNeedle(i)) {
                continue;
            }
            if (prev >= 0 && l.cmd(i) == StitchList.STITCH && l.kind(i) != Kind.TIE) {
                double d2 = dist2(l, prev, i);
                if (d2 > 0 && d2 < min2
                        && (nudge(l, i, prev, i, limit, min2, box) || nudge(l, prev, prev, i, limit, min2, box))) {
                    count++;
                }
            }
            prev = i;
        }
        return count;
    }

    /**
     * Versucht, Einstich k so zu verschieben, dass die Bewegung a → b (k ist a oder b)
     * mindestens die Mindestlänge hat. Gewählt wird die kleinste Verschiebung, bei
     * Gleichstand die zur Mitte der Nachbarpunkte hin (nicht nach außen: Das Muster soll
     * nicht über seinen Rand wachsen), dann die feste Reihenfolge der Kandidaten.
     */
    private static boolean nudge(StitchList l, int k, int a, int b, int limit, double min2, long[] box) {
        if (l.cmd(k) != StitchList.STITCH || l.kind(k) == Kind.TIE || tieAnchor(l, k)) {
            return false;
        }
        int before = neighbour(l, k, -1);
        int after = neighbour(l, k, 1);
        long kx = units(l.x(k));
        long ky = units(l.y(k));
        long ox = units(l.x(k == a ? b : a));
        long oy = units(l.y(k == a ? b : a));
        // Doppelte Mitte der Nachbarn (ganzzahlig); ohne Nachbarn k selbst.
        long mx = before >= 0 && after >= 0 ? units(l.x(before)) + units(l.x(after)) : 2 * kx;
        long my = before >= 0 && after >= 0 ? units(l.y(before)) + units(l.y(after)) : 2 * ky;
        long bestX = 0;
        long bestY = 0;
        long bestShift = Long.MAX_VALUE;
        long bestMid = Long.MAX_VALUE;
        for (int dy = -NUDGE_REACH; dy <= NUDGE_REACH; dy++) {
            for (int dx = -NUDGE_REACH; dx <= NUDGE_REACH; dx++) {
                long shift = (long) dx * dx + (long) dy * dy;
                if (shift == 0 || shift > NUDGE_UNITS * NUDGE_UNITS || shift > bestShift) {
                    continue;
                }
                long x = kx + dx;
                long y = ky + dy;
                if (x < box[0] || y < box[1] || x > box[2] || y > box[3]) {
                    continue;
                }
                long mid = (2 * x - mx) * (2 * x - mx) + (2 * y - my) * (2 * y - my);
                if (shift == bestShift && mid >= bestMid) {
                    continue;
                }
                double len = (double) (x - ox) * (x - ox) + (double) (y - oy) * (y - oy);
                if (len >= min2 && fits(l, before, k, x, y, true, limit, min2)
                        && fits(l, after, k, x, y, false, limit, min2)) {
                    bestX = x;
                    bestY = y;
                    bestShift = shift;
                    bestMid = mid;
                }
            }
        }
        if (bestShift == Long.MAX_VALUE) {
            return false;
        }
        for (int q = k + 1; q < l.size() && !l.isNeedle(q); q++) {
            // Befehle direkt dahinter tragen die Nadellage mit.
            if (units(l.x(q)) == kx && units(l.y(q)) == ky) {
                l.set(q, bestX / 10.0, bestY / 10.0);
            }
        }
        l.set(k, bestX / 10.0, bestY / 10.0);
        return true;
    }

    /**
     * Bleibt die Bewegung zwischen Nachbar q und dem nach (x, y) verschobenen k gültig?
     * Grenze für STITCH-Bewegungen; eine Bewegung, die nicht in einen Vernähstich führt,
     * darf nicht kürzer werden, als sie war, wenn sie dadurch unter die Mindestlänge fiele.
     */
    private static boolean fits(StitchList l, int q, int k, long x, long y, boolean qBefore, int limit, double min2) {
        if (q < 0) {
            return true;
        }
        int to = qBefore ? k : q;
        long qx = units(l.x(q));
        long qy = units(l.y(q));
        if (l.cmd(to) != StitchList.STITCH) {
            return true;
        }
        if (Math.max(Math.abs(x - qx), Math.abs(y - qy)) > limit) {
            return false;
        }
        double len = (double) (x - qx) * (x - qx) + (double) (y - qy) * (y - qy);
        if (len == 0) {
            return false;
        }
        return l.kind(to) == Kind.TIE || len >= Math.min(min2, dist2(l, q, k));
    }

    /**
     * Ist k der Punkt, auf den eine Vernähfolge q, a, q, a zurückkehrt (Anfang eines
     * Fadens nach einer Pause oder Ende davor)? Dann muss er bleiben, wo er ist.
     */
    private static boolean tieAnchor(StitchList l, int k) {
        for (int dir = -1; dir <= 1; dir += 2) {
            int q = k;
            for (int n = 0; n < TIE_REACH; n++) {
                q = neighbour(l, q, dir);
                if (q < 0) {
                    break;
                }
                if (l.kind(q) == Kind.TIE && units(l.x(q)) == units(l.x(k)) && units(l.y(q)) == units(l.y(k))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Nächster Einstich vor (dir = −1) bzw. nach (dir = 1) Eintrag k, sonst −1. */
    private static int neighbour(StitchList l, int k, int dir) {
        for (int q = k + dir; q >= 0 && q < l.size(); q += dir) {
            if (l.isNeedle(q)) {
                return q;
            }
        }
        return -1;
    }

    private static double dist2(StitchList l, int a, int b) {
        double dx = units(l.x(b)) - units(l.x(a));
        double dy = units(l.y(b)) - units(l.y(a));
        return dx * dx + dy * dy;
    }

    private static boolean same(StitchList l, int a, int b) {
        return units(l.x(a)) == units(l.x(b)) && units(l.y(a)) == units(l.y(b));
    }

    private static long units(double mm) {
        return Math.round(mm * 10.0);
    }
}
