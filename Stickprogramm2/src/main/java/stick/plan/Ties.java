package stick.plan;

import stick.route.CostGrid;
import stick.stitch.Kind;
import stick.stitch.StitchPath;

/**
 * Vernähstiche am Fadenanfang und -ende.
 *
 * <p>Die Maschine vernäht nicht selbst, und das Backend setzt für Dateien keine
 * Vernähstiche — ohne sie zieht sich der Faden nach einem Schnitt oder Farbwechsel
 * wieder heraus. Muster wie im Backend: {@code [q, a, q, a]}, wobei a der Anfangs-
 * bzw. Endpunkt ist und q im Abstand {@code tieMm} auf der Naht liegt, die ohnehin
 * dort verläuft (am Anfang die kommende, am Ende die letzte). So liegen die
 * Vernähstiche unter bzw. auf dieser Naht statt als Knötchen daneben.</p>
 */
final class Ties {

    /** Richtungen der Ausweichsuche, falls die Naht zu kurz ist oder auf blankem Stoff liegt. */
    private static final int DIRECTIONS = 8;

    private Ties() {
    }

    /**
     * Punkt im Bogenabstand {@code len} vom Anfang des Fadens {@code p} an, linear
     * zwischen den Einstichen; ist der Faden kürzer, sein Endpunkt. {@code null}, wenn
     * dieser näher als {@code minLen} am Anfang liegt.
     */
    static double[] forward(StitchPath p, double len, double minLen) {
        int n = p.size();
        double ax = p.x(0);
        double ay = p.y(0);
        double acc = 0;
        for (int i = 1; i < n; i++) {
            double seg = Math.hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1));
            if (acc + seg >= len && seg > 0) {
                double t = (len - acc) / seg;
                return accept(ax, ay, p.x(i - 1) + t * (p.x(i) - p.x(i - 1)),
                        p.y(i - 1) + t * (p.y(i) - p.y(i - 1)), minLen);
            }
            acc += seg;
        }
        return n > 1 ? accept(ax, ay, p.x(n - 1), p.y(n - 1), minLen) : null;
    }

    /**
     * Wie {@link #forward}, aber rückwärts über die letzten Einstiche der Stichliste
     * (bis zum letzten Befehl, der kein Einstich ist).
     */
    static double[] backward(StitchList list, double len, double minLen) {
        int last = list.size() - 1;
        if (last < 0 || !list.isNeedle(last)) {
            return null;
        }
        double ax = list.x(last);
        double ay = list.y(last);
        double acc = 0;
        int i = last;
        while (i > 0 && list.isNeedle(i - 1)) {
            double seg = Math.hypot(list.x(i - 1) - list.x(i), list.y(i - 1) - list.y(i));
            if (acc + seg >= len && seg > 0) {
                double t = (len - acc) / seg;
                return accept(ax, ay, list.x(i) + t * (list.x(i - 1) - list.x(i)),
                        list.y(i) + t * (list.y(i - 1) - list.y(i)), minLen);
            }
            acc += seg;
            i--;
        }
        return accept(ax, ay, list.x(i), list.y(i), minLen);
    }

    /**
     * Wählt den Punkt q für (x, y): den Nahtpunkt {@code seam}, wenn er auf einer
     * gestickten Fläche liegt (Zelle mit Eigentümer) — auf blankem Stoff sähe man das
     * Knötchen. Sonst die erste der acht Richtungen (ab +x im Uhrzeigersinn auf dem
     * Bildschirm) im Abstand {@code len}, deren Zelle der eigenen Ebene gehört, dann
     * irgendeiner Ebene; zuletzt doch der Nahtpunkt bzw. die erste Richtung innerhalb des
     * Musters. Außerhalb des Rasters ist immer Stoff — die Randzelle zählt dort nicht.
     */
    static double[] choose(double[] seam, double x, double y, double len, CostGrid cost, int layer) {
        if (seam != null && cost.ownerAtMm(seam[0], seam[1]) >= 0) {
            return seam;
        }
        for (int pass = 0; pass < 3; pass++) {
            if (pass == 2 && seam != null && cost.contains(seam[0], seam[1])) {
                return seam;
            }
            for (int d = 0; d < DIRECTIONS; d++) {
                double a = 2 * Math.PI * d / DIRECTIONS;
                double qx = x + len * Math.cos(a);
                double qy = y + len * Math.sin(a);
                int owner = cost.ownerAtMm(qx, qy);
                if (pass == 0 ? owner == layer : pass == 1 ? owner >= 0 : cost.contains(qx, qy)) {
                    return new double[]{qx, qy};
                }
            }
        }
        return seam != null ? seam : new double[]{x + len, y};
    }

    /** Hängt die Vernähfolge q, a, q, a (Art TIE) an; die Nadel steht davor in a. */
    static void emit(StitchList out, double ax, double ay, double[] q, int layer) {
        for (int k = 0; k < 2; k++) {
            out.stitch(q[0], q[1], Kind.TIE, layer);
            out.stitch(ax, ay, Kind.TIE, layer);
        }
    }

    private static double[] accept(double ax, double ay, double qx, double qy, double minLen) {
        return Math.hypot(qx - ax, qy - ay) >= minLen ? new double[]{qx, qy} : null;
    }
}
