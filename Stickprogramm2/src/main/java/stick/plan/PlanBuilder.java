package stick.plan;

import java.util.ArrayList;
import java.util.List;

import stick.route.CostGrid;
import stick.settings.Machine;
import stick.stitch.Kind;
import stick.stitch.StitchPath;

/**
 * Setzt die Fäden der Planung zur {@link StitchList} zusammen: Anfahrt, Vernähen,
 * Schneide-Pausen und Farbwechsel.
 *
 * <p>Jeder Faden (eine Insel-Gruppe einer Farbe) beginnt nach einer Pause. Die
 * Pause wird erst beim nächsten Faden geschrieben: Erst dann steht fest, wohin die
 * Nadel fährt und entlang welcher Naht der neue Faden vernäht wird.</p>
 *
 * <p>Abfolge vor einem Faden mit erstem Punkt a:</p>
 * <ul>
 *   <li>Musteranfang: JUMP nach a (der Schreiber fährt vom Ursprung dorthin), Vernähen.</li>
 *   <li>Farbwechsel: Vernähen auf der letzten Naht, COLOR_CHANGE, Fahrt nach a, Vernähen.</li>
 *   <li>Schnitt: Vernähen, TRIM (direkt nach einem Stich — sonst erkennt das Backend
 *       den Schnitt nicht, und der DST-Schreiber bricht ab), Fahrt nach a, Vernähen.</li>
 * </ul>
 * <p>Die Fahrt nach einer Pause ist ein Stich (Art PAUSE_TRAVEL), wenn sie in die
 * Maschinengrenze passt, sonst ein JUMP, den der Nutzer von Hand kurbelt.</p>
 */
final class PlanBuilder {

    private final StitchList list = new StitchList();
    private final List<Plan.Thread> threads = new ArrayList<>();
    private final Machine machine;
    private final CostGrid cost;
    private Plan.Thread pendingThread;
    private boolean trimPending;
    private int layer = -1;

    PlanBuilder(Machine machine, CostGrid cost) {
        this.machine = machine;
        this.cost = cost;
    }

    /** Der nächste Faden beginnt eine neue Garnfarbe (Farbwechsel, falls schon gestickt wurde). */
    void beginLayer(Plan.Thread thread) {
        pendingThread = thread;
        trimPending = false;
    }

    /** Vor dem nächsten Faden derselben Farbe abschneiden. */
    void requestTrim() {
        if (pendingThread == null && hasNeedle()) {
            trimPending = true;
        }
    }

    /** Hängt einen durchgehenden Faden an; davor die fällige Pause, Anfahrt und das Vernähen. */
    void append(StitchPath p, int layerIndex) {
        if (p.isEmpty()) {
            return;
        }
        double ax = p.x(0);
        double ay = p.y(0);
        if (!hasNeedle()) {
            requireThread();
            list.add(StitchList.JUMP, ax, ay, Kind.PAUSE_TRAVEL, layerIndex);
        } else if (pendingThread != null) {
            tieOff();
            list.add(StitchList.COLOR_CHANGE, lastX(), lastY(), Kind.PAUSE_TRAVEL, layerIndex);
            if (!moveTo(ax, ay, layerIndex, p)) {
                p = startAtNeedle(p);
                ax = p.x(0);
                ay = p.y(0);
            }
        } else if (trimPending) {
            tieOff();
            if (list.cmd(list.size() - 1) != StitchList.STITCH) {
                // TRIM muss direkt auf einen Stich folgen; ein Einstich am Ort ändert nichts.
                list.stitch(lastX(), lastY(), Kind.TIE, layer);
            }
            list.add(StitchList.TRIM, lastX(), lastY(), Kind.PAUSE_TRAVEL, layer);
            if (!moveTo(ax, ay, layerIndex, p)) {
                p = startAtNeedle(p);
                ax = p.x(0);
                ay = p.y(0);
            }
        } else {
            throw new IllegalStateException("Ein neuer Faden braucht eine Pause davor (Schnitt oder Farbwechsel).");
        }
        if (pendingThread != null) {
            threads.add(pendingThread);
            pendingThread = null;
        }
        trimPending = false;
        layer = layerIndex;
        if (machine.ties) {
            double[] q = Ties.forward(p, machine.tieMm, machine.minStitchMm);
            Ties.emit(list, ax, ay, Ties.choose(q, ax, ay, machine.tieMm, cost, layer), layer);
        }
        for (int i = 1; i < p.size(); i++) {
            list.stitch(p.x(i), p.y(i), p.kind(i), layer);
        }
    }

    /** Der Faden p, aber mit der aktuellen Nadellage als Anfang statt p(0). */
    private StitchPath startAtNeedle(StitchPath p) {
        StitchPath q = new StitchPath(p.size());
        q.add(lastX(), lastY(), p.kind(0));
        for (int i = 1; i < p.size(); i++) {
            q.add(p.x(i), p.y(i), p.kind(i));
        }
        return q;
    }

    /** Vernäht das Ende und schließt die Liste mit END ab. */
    StitchList finish() {
        if (hasNeedle()) {
            tieOff();
            list.add(StitchList.END, lastX(), lastY(), Kind.PAUSE_TRAVEL, layer);
        } else {
            list.add(StitchList.END, 0, 0, Kind.PAUSE_TRAVEL, 0);
        }
        return list;
    }

    /** Garnfarben der tatsächlich gestickten Farbblöcke, in Stickreihenfolge. */
    List<Plan.Thread> threads() {
        return threads;
    }

    /** Aktuelle Nadellage {x, y}, oder {@code null} vor dem ersten Einstich. */
    double[] position() {
        return hasNeedle() ? new double[]{lastX(), lastY()} : null;
    }

    private boolean hasNeedle() {
        return list.size() > 0;
    }

    private void requireThread() {
        if (pendingThread == null) {
            throw new IllegalStateException("Vor dem ersten Faden fehlt beginLayer().");
        }
    }

    private double lastX() {
        return list.x(list.size() - 1);
    }

    private double lastY() {
        return list.y(list.size() - 1);
    }

    private void tieOff() {
        if (!machine.ties) {
            return;
        }
        double bx = lastX();
        double by = lastY();
        double[] q = Ties.backward(list, machine.tieMm, machine.minStitchMm);
        Ties.emit(list, bx, by, Ties.choose(q, bx, by, machine.tieMm, cost, layer), layer);
    }

    /**
     * Fahrt nach einer Pause zum Anfang a des Fadens p, gemessen auf dem 0,1-mm-Raster der
     * Datei: Passt sie in die Maschinengrenze, wird sie genäht, sonst gekurbelt. Liegt a
     * schon unter der Nadel, entfällt sie. Liegt a näher als ein Mindeststich, entfällt
     * sie ebenfalls, und der Faden beginnt an der Nadel — sofern der erste Stich von dort
     * die Grenze hält: Ein Stummel von 0,1–0,2 mm verknotet nur den Faden.
     *
     * @return ob die Nadel jetzt in a steht (sonst bleibt sie, wo sie war)
     */
    private boolean moveTo(double ax, double ay, int layerIndex, StitchPath p) {
        long dx = Math.abs(Math.round(ax * 10) - Math.round(lastX() * 10));
        long dy = Math.abs(Math.round(ay * 10) - Math.round(lastY() * 10));
        long reach = Math.max(dx, dy);
        if (reach == 0) {
            return true;
        }
        if (Math.hypot(dx, dy) < machine.minStitchMm * 10 - 1e-9 && p.size() > 1) {
            long nx = Math.abs(Math.round(p.x(1) * 10) - Math.round(lastX() * 10));
            long ny = Math.abs(Math.round(p.y(1) * 10) - Math.round(lastY() * 10));
            if (Math.max(nx, ny) <= machine.maxStepUnits()) {
                return false;
            }
        }
        byte cmd = reach <= machine.maxStepUnits() ? StitchList.STITCH : StitchList.JUMP;
        list.add(cmd, ax, ay, Kind.PAUSE_TRAVEL, layerIndex);
        return true;
    }
}
