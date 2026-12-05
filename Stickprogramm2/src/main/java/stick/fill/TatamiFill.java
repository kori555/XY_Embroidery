package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.settings.FillType;
import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.Running;
import stick.stitch.StitchPath;

/**
 * Tatami-Füllung und ihre Muster-Varianten (Parallel, Kreuz, Wellen, Zickzack, Fluss).
 *
 * <p>Ohne Nadelheber und Fadenschere muss jede Fläche ein einziger Faden sein, dessen
 * Verbindungen unter Reihen verschwinden, die erst danach gestickt werden. Das leistet
 * das Verfahren von Ink/Stitch: Reihen als Kanten eines Graphen, Randwege zwischen den
 * Reihenenden, Euler-Kreis vom Endpunkt aus (siehe {@link TatamiGraph}), und jede
 * gestickte Reihe wird sofort im Kostenraster als genäht gemeldet, sodass die nächste
 * Verbindung um sie herum unter noch offene Reihen geplant wird. Wie die Lage
 * ausgegeben wird und wann statt des Kreises ein offener Weg vom Anfang zum Ende
 * gewählt wird, beschreibt {@link TatamiPass}.</p>
 *
 * <p>Vertrag: Der Faden beginnt in {@code start}, wenn es in der Fläche liegt, sonst am
 * nächsten Umrisspunkt; er endet am Reihenende nächst {@code end} (bei einem Reihenwinkel
 * parallel zum Rand kann das einige Millimeter von {@code end} entfernt sein — eine
 * Verbindung genau dorthin läge auf fertigen Reihen). Stichart AUTO und alles außer
 * Kreuz, Wellen, Zickzack und Fluss wird als gerades Tatami gestickt.</p>
 *
 * <p>Kreuz: zwei Lagen (Winkel und zweiter Winkel), die zweite beginnt, wo die erste
 * endet. Während der zweiten Lage gilt die erste im Kostenraster als offen — sie liegt
 * unter der zweiten, deren Verbindungen dürfen dort also liegen — und wird danach
 * wieder als genäht gemeldet.</p>
 *
 * <p>Trifft keine Reihe die Fläche (schmaler als der Reihenabstand quer zu den
 * Reihen), wird wie bei Ink/Stitch ihr Umriss als Laufstich gestickt.</p>
 */
public final class TatamiFill implements FillGenerator {

    /** Toleranz des Ersatz-Laufstichs entlang des Umrisses. */
    private static final double OUTLINE_TOL_MM = 0.1;

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        return generate(region, style, ctx, start, end, null);
    }

    /** Wie {@link #generate(Region, LayerStyle, FillContext, double[], double[])}, mit Messwerten. */
    StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end,
                        TatamiStats stats) {
        TatamiPass pass = new TatamiPass(region, ctx, 0, Math.max(0, style.pullCompMm), style.stitchMm,
                style.stagger, Kind.FILL, true, TatamiPass.TURN_MM);
        StitchPath out = new StitchPath(1024);
        if (style.fill == FillType.CROSS) {
            long[] before = ctx.cost.saveSewn();
            pass.sew(RowField.linear(style.angleDeg, style.spacingMm), region.loops(), start, null, out);
            int first = out.size();
            ctx.cost.restoreSewn(before);
            pass.sew(RowField.linear(style.angle2Deg, style.spacingMm), region.loops(), start, end, out);
            pass.markRuns(out, 0, first);
        } else {
            pass.sew(RowField.of(style, style.angleDeg, style.spacingMm), region.loops(), start, end, out);
        }
        if (stats != null) {
            stats.add(pass.takeStats());
        }
        if (out.isEmpty()) {
            outline(region, style, ctx, start, out);
        }
        return out;
    }

    /** Ersatz ohne Reihen: der längste Umriss als Laufstich, ab dem Punkt nächst start. */
    private static void outline(Region region, LayerStyle style, FillContext ctx, double[] start, StitchPath out) {
        Polyline loop = null;
        for (Polyline p : region.loops()) {
            if (loop == null || p.length() > loop.length()) {
                loop = p;
            }
        }
        if (loop == null || loop.isEmpty()) {
            return;
        }
        double[] cum = Geo.arcLengths(loop);
        double s = start != null ? Geo.nearest(loop, start[0], start[1])[2] : 0;
        Polyline path = Geo.slice(loop, cum, s, s + cum[cum.length - 1]);
        double step = Math.min(style.runStitchMm, ctx.maxStepMm());
        Running.stitch(path, step, OUTLINE_TOL_MM, ctx.maxStepMm(), Kind.FILL, out, false);
        ctx.sewn(out, 0, out.size());
    }
}
