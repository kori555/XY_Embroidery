package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.MarchingSquares;
import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.Running;
import stick.stitch.StitchPath;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleBinaryOperator;

/**
 * Kontur als Laufstich oder Dreifachstich entlang des Rands.
 *
 * <p>Die Linie läuft {@link #INSET_MM} innerhalb des Rands (Isolinie des
 * Randabstandsfelds): So liegt der 0,4 mm breite Faden ganz auf der Fläche und
 * deckt ihre Kante, statt zur Hälfte auf dem Stoff daneben. Jeder Umriss — Außenrand
 * wie Loch — wird ganz umrundet und endet an seinem Einstieg, oder läuft auf denselben
 * Einstichen weiter bis nahe an den nächsten Umriss ({@link #overshoot}); die Umrisse
 * werden gierig vom jeweils aktuellen Punkt aus angefahren, Verbindungen plant
 * {@link FillContext#travel}. Striche unter {@link #THIN_MM} Breite bekommen statt
 * dessen einen Laufstich auf ihrer Mittellinie.</p>
 */
public final class OutlineRun implements FillGenerator {

    /** Abstand der Konturlinie vom Rand. */
    static final double INSET_MM = 0.2;
    /** Kürzere Konturlinien (Krümel) fallen weg. */
    static final double MIN_LOOP_MM = 2 * Math.PI * INSET_MM;
    /** Striche, die typischerweise schmaler sind, bekommen statt der Kontur ihre Mittellinie. */
    static final double THIN_MM = 1.0;
    /** Größte Abweichung eines Stichs von der Konturlinie. */
    static final double TOL_MM = 0.1;
    /** 1 mm Sprung zum nächsten Umriss wiegt so viel wie diese Länge doppelt gestickter Kontur. */
    static final double JUMP_WEIGHT = 4.0;

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        int repeats = switch (style.outline) {
            case TRIPLE -> 3;
            case RUN -> 1;
            // Als Stichart „Nur Kontur" gilt die Laufstich-Einstellung der Ebene.
            case NONE, SATIN -> Math.max(1, style.runRepeats);
        };
        List<Polyline> loops = loops(region);
        if (loops.isEmpty()) {
            return alongCenter(region, style, repeats, ctx, start, end);
        }
        StitchPath out = new StitchPath();
        double[] cur = start;
        // Nächster Umriss und Abstand zu den offenen Umrissen über einen räumlichen Index — bei
        // Tausenden Löchern wäre die vollständige Suche je Stich quadratisch langsam.
        LoopIndex open = new LoopIndex(loops);
        while (open.remaining() > 0) {
            ctx.cancel.check();
            // Jeder Umriss beginnt am Stützpunkt nächst der Nadel (ohne Nadel: der erste Umriss);
            // auch der letzte, zum Ziel läuft er danach weiter.
            int[] entry = cur == null ? new int[]{open.first(), 0} : open.nearestVertex(cur[0], cur[1]);
            open.remove(entry[0]);
            Polyline loop = loops.get(entry[0]).copy();
            loop.rotate(entry[1]);
            Polyline pts = CenterlineStitch.run(loop, style.runStitchMm, TOL_MM, ctx.maxStepMm(), ctx.minStitchMm());
            // Weiter bis nahe an den nächsten Umriss — nach dem letzten bis nahe ans Ziel.
            if (open.remaining() > 0) {
                pts = overshoot(pts, open::gap);
            } else if (end != null) {
                pts = overshoot(pts, List.of(Polyline.of(end[0], end[1])));
            }
            StitchPath seam = new StitchPath(pts.size());
            for (int i = 0; i < pts.size(); i++) {
                seam.add(pts.x(i), pts.y(i), Kind.OUTLINE);
            }
            if (repeats > 1) {
                seam = Running.bean(seam, repeats);
            }
            int from = out.size();
            if (from > 0) {
                CenterlineStitch.travel(out, seam.x(0), seam.y(0), ctx);
                from = out.size() - 1;
            }
            out.append(seam);
            ctx.sewn(out, from, out.size());
            cur = new double[]{out.lastX(), out.lastY()};
        }
        return out;
    }

    /**
     * Läuft nach der Runde auf denselben Einstichen weiter bis zu der Stelle, von der aus
     * der nächste Umriss am nächsten liegt — der Sprung dorthin liegt sonst quer über der
     * Fläche (bei „Nur Kontur" auf blankem Stoff). Ein Millimeter Sprung wiegt dabei
     * {@link #JUMP_WEIGHT} Millimeter doppelter Kontur; die Runde läuft notfalls andersherum,
     * damit der doppelte Teil kurz bleibt.
     *
     * @param pts  Einstiche einer geschlossenen Runde (erster = letzter)
     * @param rest die noch offenen Umrisse (oder das Ziel als einzelner Punkt)
     */
    static Polyline overshoot(Polyline pts, List<Polyline> rest) {
        return overshoot(pts, (x, y) -> gap(x, y, rest));
    }

    /** Wie oben; {@code gap} liefert den Abstand eines Punkts zum nächsten offenen Umriss. */
    static Polyline overshoot(Polyline pts, DoubleBinaryOperator gap) {
        int n = pts.size();
        if (n < 3 || Geo.dist(pts.x(0), pts.y(0), pts.lastX(), pts.lastY()) > 1e-6) {
            return pts;
        }
        double[] cum = Geo.arcLengths(pts);
        double total = cum[n - 1];
        int bestM = 0;
        double bestCost = JUMP_WEIGHT * gap.applyAsDouble(pts.x(0), pts.y(0));
        for (int m = 1; m < n - 1; m++) {
            double c = JUMP_WEIGHT * gap.applyAsDouble(pts.x(m), pts.y(m)) + Math.min(cum[m], total - cum[m]);
            if (c < bestCost - 1e-9) {
                bestCost = c;
                bestM = m;
            }
        }
        if (bestM == 0) {
            return pts;
        }
        Polyline p = pts.copy();
        int m = bestM;
        if (cum[m] > total - cum[m]) {
            p.reverse();
            m = n - 1 - m;
        }
        Polyline out = new Polyline(n + m);
        out.addAll(p, false);
        for (int i = 1; i <= m; i++) {
            out.add(p.x(i), p.y(i));
        }
        return out;
    }

    private static double gap(double x, double y, List<Polyline> loops) {
        double best = Double.MAX_VALUE;
        for (Polyline l : loops) {
            best = Math.min(best, Geo.nearest(l, x, y)[3]);
        }
        return best;
    }

    /**
     * Die Konturlinien: Isolinien bei {@link #INSET_MM}, ohne Krümel unter
     * {@link #MIN_LOOP_MM}. Leer bei Strichen, deren typische Breite unter
     * {@link #THIN_MM} liegt: Deren Kontur wären zwei Läufe dicht nebeneinander, bei
     * knapp 0,4–0,6 mm Breite zudem in Stücke zerfallen, wo der Strich schmaler als
     * zweimal der Randabstand wird.
     */
    static List<Polyline> loops(Region region) {
        List<Polyline> keep = new ArrayList<>();
        if (region.medianWidthMm < THIN_MM) {
            return keep;
        }
        for (Polyline p : MarchingSquares.contours(region.sdf, INSET_MM)) {
            if (p.size() >= 3 && p.length() >= MIN_LOOP_MM) {
                keep.add(p);
            }
        }
        return keep;
    }

    /**
     * Eine Fläche ohne brauchbare Konturlinie (dünner Strich, Punkt): Ihr Umriss ist
     * der Strich selbst, also ein Laufstich auf der Mittellinie (Art OUTLINE). Eine
     * Isolinie dichter am Rand zerfiele bei 1–2 px dünnen Schrägen an jeder
     * Pixelstufe in Einzelstücke.
     */
    private static StitchPath alongCenter(Region region, LayerStyle style, int repeats, FillContext ctx,
                                          double[] start, double[] end) {
        LayerStyle s = style.copy();
        s.runRepeats = repeats;
        StitchPath p = new CenterlineFill().generate(region, s, ctx, start, end);
        for (int i = 0; i < p.size(); i++) {
            if (p.kind(i) == Kind.RUN) {
                p.setKind(i, Kind.OUTLINE);
            }
        }
        return p;
    }
}
