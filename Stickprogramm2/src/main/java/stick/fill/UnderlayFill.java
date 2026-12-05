package stick.fill;

import java.util.ArrayList;
import java.util.List;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.MarchingSquares;
import stick.settings.LayerStyle;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.Running;
import stick.stitch.StitchPath;

/**
 * Unterlage unter einer Deckfüllung: Kantenlauf und/oder weitmaschige Querfüllung.
 *
 * <p>Beides liegt um {@link LayerStyle#underlayInsetMm} nach innen versetzt, damit es
 * nirgends unter der Deckfüllung hervorschaut. Reihenfolge: erst der Kantenlauf (ein
 * Laufstich je Umriss bei sdf = Einzug), dann die Flächenunterlage (Tatami-Reihen im
 * Winkel + {@link LayerStyle#underlayAngleOffsetDeg}, Abstand
 * {@link LayerStyle#underlaySpacingMm}, 3-mm-Stiche). Die Unterlage wird nicht als
 * genäht gemeldet: Die Deckfüllung liegt später darüber, Verbindungen der Deckfüllung
 * dürfen also auch über ihr verschwinden.</p>
 *
 * <p>Flächen, die schmaler sind als 2 · Einzug + Abstand, bekommen keine Unterlage
 * (leerer Pfad).</p>
 */
public final class UnderlayFill implements FillGenerator {

    /** Stichlänge des Kantenlaufs. */
    static final double EDGE_STITCH_MM = 2.5;
    /** Stichlänge der Flächenunterlage. */
    static final double FILL_STITCH_MM = 3.0;
    /** Toleranz des Kantenlaufs zur Umrisskurve. */
    private static final double EDGE_TOL_MM = 0.15;
    /** Kürzere Umrisse bekommen keinen Kantenlauf — ein paar Stiche im Kreis wären nur ein Knoten. */
    private static final double MIN_LOOP_MM = 1.0;
    /** Weite Reihen wenden über längere Sehnen direkt: je Wende höchstens so viele Reihenabstände. */
    private static final double TURN_SPACINGS = 1.5;

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        return generate(region, style, ctx, start, end, null);
    }

    /** Wie {@link #generate(Region, LayerStyle, FillContext, double[], double[])}, mit Messwerten. */
    StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end,
                        TatamiStats stats) {
        StitchPath out = new StitchPath(256);
        UnderlayType type = style.underlay;
        double inset = Math.max(0, style.underlayInsetMm);
        double spacing = style.underlaySpacingMm;
        if (type == UnderlayType.NONE || region.maxWidthMm < 2 * inset + spacing) {
            return out;
        }
        double turn = Math.max(TatamiPass.TURN_MM, TURN_SPACINGS * spacing);
        TatamiPass pass = new TatamiPass(region, ctx, inset, 0, FILL_STITCH_MM, style.stagger, Kind.UNDERLAY, false,
                turn);
        List<Polyline> loops = MarchingSquares.contours(region.sdf, inset);
        if (type.hasEdge()) {
            edges(loops, pass, ctx, start, out);
        }
        if (type.hasFill()) {
            RowField field = RowField.linear(style.angleDeg + style.underlayAngleOffsetDeg, spacing);
            pass.sew(field, loops, start, end, out);
        } else if (end != null && !out.isEmpty() && pass.inside(end[0], end[1]) >= 0) {
            pass.connect(end[0], end[1], -1, out);
        }
        if (stats != null) {
            stats.add(pass.takeStats());
        }
        return out;
    }

    /**
     * Kantenlauf: Umrisse der Reihe nach, jeweils der nächste; Einstieg am Punkt
     * nächst der Nadel, einmal herum zurück zum Einstieg.
     */
    private static void edges(List<Polyline> loops, TatamiPass pass, FillContext ctx, double[] start,
                              StitchPath out) {
        List<Polyline> todo = new ArrayList<>();
        for (Polyline p : loops) {
            if (p.length() >= MIN_LOOP_MM) {
                todo.add(p);
            }
        }
        if (todo.isEmpty()) {
            return;
        }
        if (start != null && pass.inside(start[0], start[1]) >= 0) {
            out.add(start[0], start[1], Kind.UNDERLAY);
        }
        double step = Math.min(EDGE_STITCH_MM, ctx.maxStepMm());
        // Der nächste Umriss über einen räumlichen Index — bei Tausenden Löchern wäre die
        // vollständige Suche quadratisch langsam; gewählt wird genau derselbe.
        LoopIndex open = new LoopIndex(todo);
        while (open.remaining() > 0) {
            ctx.cancel.check();
            Polyline first = out.isEmpty() && start == null ? todo.get(open.first()) : null;
            double px = out.isEmpty() ? (start != null ? start[0] : first.x(0)) : out.lastX();
            double py = out.isEmpty() ? (start != null ? start[1] : first.y(0)) : out.lastY();
            int best = open.nearestLoop(px, py);
            open.remove(best);
            Polyline loop = todo.get(best);
            double[] hit = Geo.nearest(loop, px, py);
            double[] cum = Geo.arcLengths(loop);
            Polyline path = Geo.slice(loop, cum, hit[2], hit[2] + cum[cum.length - 1]);
            if (out.isEmpty()) {
                out.add(path.x(0), path.y(0), Kind.UNDERLAY);
            } else {
                pass.connect(path.x(0), path.y(0), -1, out);
            }
            Running.stitch(path, step, EDGE_TOL_MM, ctx.maxStepMm(), Kind.UNDERLAY, out, true);
        }
    }
}
