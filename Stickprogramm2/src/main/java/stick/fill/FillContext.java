package stick.fill;

import stick.route.CostGrid;
import stick.route.Travel;
import stick.settings.Machine;
import stick.stitch.StitchPath;
import stick.util.Cancel;

/**
 * Alles, was ein Stichgenerator über seine Umgebung wissen darf.
 *
 * <p>Ein Generator plant Verbindungen ausschließlich über {@link #travel} und meldet
 * jede fertig gestickte Strecke über {@link #sewn} — in Stickreihenfolge. Nur so
 * weiß die Wegplanung später, wo schon Faden liegt, und führt Verbindungen unter
 * noch offene Reihen statt obendrauf.</p>
 */
public final class FillContext {

    /** Fadenbreite, mit der genähte Strecken im Kostenraster markiert werden. */
    public static final double THREAD_MM = 0.4;

    public final Machine machine;
    public final CostGrid cost;
    public final Travel travel;
    public final Cancel cancel;
    /** Index der Farbebene, die gerade gestickt wird. */
    public final int layer;

    public FillContext(Machine machine, CostGrid cost, Travel travel, Cancel cancel, int layer) {
        this.machine = machine;
        this.cost = cost;
        this.travel = travel;
        this.cancel = cancel;
        this.layer = layer;
    }

    /** Größte Bewegung zwischen zwei Einstichen (mm, Tschebyschew). */
    public double maxStepMm() {
        return machine.maxStepMm();
    }

    public double minStitchMm() {
        return machine.minStitchMm;
    }

    public double travelStepMm() {
        return Math.min(machine.travelStepMm, maxStepMm());
    }

    /** Meldet die Strecken [from, to) von {@code p} als genäht. */
    public void sewn(StitchPath p, int from, int to) {
        if (to - from >= 2) {
            cost.markSewn(p, from, to, THREAD_MM);
        }
    }
}
