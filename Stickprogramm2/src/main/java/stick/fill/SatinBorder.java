package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.MarchingSquares;
import stick.settings.LayerStyle;
import stick.settings.UnderlayType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;

import java.util.ArrayList;
import java.util.List;

/**
 * Satinrand: ein Zickzackband der Breite {@code outlineWidthMm} auf der Innenseite
 * jedes Randes (Außenrand und Löcher), über der Füllung gestickt.
 *
 * <p>Mittellinie des Bandes ist die Isolinie sdf = w/2 (in schmalen Flächen tiefer,
 * siehe unten). Sie ist eine Höhenlinie des Distanzfelds, ihre Normale zeigt also
 * genau zum nächsten Rand: Die Sprossen stehen senkrecht auf dem Rand, die äußere
 * Schiene liegt bei sdf = {@link #OUTER_SDF_MM}, die innere bei sdf = w — oder am Grat,
 * wo die Fläche schmaler als 2w ist; dort treffen sich die Bänder beider Seiten.
 * Scharfe Ecken werden auf Gehrung genäht, sanfte fächern auf; an einspringenden
 * Ecken sorgt der Kurzstich-Versatz dafür, dass sich die Einstiche außen nicht
 * stapeln (beides {@link SatinColumn}).</p>
 *
 * <p>Mit Unterlage im Stil läuft vor dem Satin ein Mittellauf einmal um das Band
 * (Art {@link Kind#TRAVEL}, vom Satin zugedeckt). Die Ränder werden der Reihe nach
 * vom jeweils nächsten Eintrittspunkt aus gestickt; die Wege dazwischen liegen
 * zwangsläufig auf der eigenen Füllung.</p>
 */
public final class SatinBorder implements FillGenerator {

    /** Äußere Schiene: so weit innerhalb des Randes (der Faden deckt den Rand selbst). */
    private static final double OUTER_SDF_MM = 0.1;
    /** Schmalere Bänder sind kein Satin mehr, sondern ein dicker Laufstich. */
    private static final double MIN_WIDTH_MM = 0.5;
    /** Kürzere Mittellinien (Zipfel in engen Stellen) tragen kein eigenes Band. */
    private static final double MIN_LOOP_MM = 1.0;
    /** Glättung der Mittellinie: halbe Fensterbreite = Bandbreite × dies. */
    private static final double SMOOTH_WIDTHS = 0.3;
    /** Halbe Basis der Richtungs-Sekante: Breite × dies, geklemmt. */
    private static final double REACH_WIDTHS = 0.4;
    private static final double REACH_MIN_MM = 0.15;
    private static final double REACH_MAX_MM = 1.0;
    /** Schienensuche höchstens so viele halbe Bandbreiten weit. */
    private static final double CAP_HALF_WIDTHS = 1.5;
    /** Bandbreite für Eckfenster und Gehrung: schmalste im Umkreis von ± Breite × dies. */
    private static final double HALF_WINDOW_WIDTHS = 1.0;
    /** Anteil des Zugausgleichs je Schiene. */
    private static final double PULL_SHARE = 0.5;
    private static final double MIN_RUNG_EXTRA_MM = 0.05;
    /** Stützpunktabstand der Mittellinien. */
    private static final double STEP_MM = 0.1;

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        StitchPath out = new StitchPath();
        double w = Math.max(MIN_WIDTH_MM, style.outlineWidthMm);
        // Ist die Fläche (oder ihr typischer Strich) schmaler als zwei Bänder, liegt die
        // Mittellinie auf halber Tiefe: Die Bänder beider Seiten treffen sich am Grat und
        // decken die ganze Fläche.
        double level = Math.min(0.5 * w, Math.min(0.5 * region.sdf.max(), 0.25 * region.medianWidthMm));
        List<Polyline> mids = new ArrayList<>();
        for (Polyline p : MarchingSquares.contours(region.sdf, level)) {
            double len = p.length();
            if (p.closed && len >= MIN_LOOP_MM) {
                // Gleichmäßig abtasten und glätten: Pixelfehler im Rand lassen die Isolinie
                // sonst leicht wackeln, und die Sprossen folgten jedem Wackler.
                Polyline q = Geo.resampleEven(p, len / Math.ceil(len / STEP_MM));
                q = SatinNet.smoothLine(q, (int) Math.round(SMOOTH_WIDTHS * w / STEP_MM), true);
                q.removeLast();
                q.closed = true;
                mids.add(q);
            }
        }
        if (mids.isEmpty()) {
            return out;
        }
        if (start != null && region.contains(start[0], start[1])) {
            out.add(start[0], start[1], Kind.TRAVEL);
        }
        double[] cur = start;
        boolean walk = style.underlay != UnderlayType.NONE;
        double pull = PULL_SHARE * style.pullCompMm;
        double minRung = ctx.minStitchMm() + MIN_RUNG_EXTRA_MM;
        double reachMm = Math.max(REACH_MIN_MM, Math.min(REACH_MAX_MM, REACH_WIDTHS * w));
        // Die innere Schiene liegt bei sdf = w (oder am Grat); von einer tiefer gelegten
        // Mittellinie aus ist das bis zu w − level weit (plus 0,1 mm Spielraum).
        double cap = Math.max(CAP_HALF_WIDTHS * 0.5 * w, w - level + 0.1);
        SatinColumn.Rails rails = (cx, cy, nx, ny, s, o) -> {
            // Die Normale (−dy, dx) einer Isolinie zeigt zu steigendem sdf, also nach innen.
            o[0] = SatinColumn.walkUp(region.sdf, cx, cy, nx, ny, w, cap);
            o[1] = SatinColumn.walkDown(region.sdf, cx, cy, -nx, -ny, OUTER_SDF_MM, cap);
        };
        while (!mids.isEmpty()) {
            ctx.cancel.check();
            int best = 0;
            double[] hit = null;
            for (int i = 0; i < mids.size(); i++) {
                Polyline m = mids.get(i);
                double[] h = cur == null ? new double[]{m.x(0), m.y(0), 0, 0} : Geo.nearest(m, cur[0], cur[1]);
                if (hit == null || h[3] < hit[3]) {
                    hit = h;
                    best = i;
                }
            }
            Polyline mid = mids.remove(best);
            double[] cum = Geo.arcLengths(mid);
            double total = cum[cum.length - 1];
            // Eckfenster und Gehrung nach der tatsächlichen Bandbreite: Liegt die Mittellinie
            // tiefer als w/2 (schmale Fläche), ist das Band an Spitzen schmaler als w, und
            // eine Gehrung nach der vollen Breite stäche über die Spitze hinaus.
            double[] half = halfWidths(mid, rails, w);
            SatinColumn.Profile profile = new SatinColumn.Profile() {
                @Override
                public double reach(double s) {
                    return reachMm;
                }

                @Override
                public double halfWidth(double s) {
                    return SatinColumn.interpolate(cum, half, s);
                }
            };
            double s0 = hit[2];
            if (walk) {
                moveTo(ctx, out, hit[0], hit[1]);
                Polyline round = Geo.slice(mid, cum, s0, s0 + total);
                ctx.travel.stitch(round, Kind.TRAVEL, out, !out.isEmpty());
            }
            List<SatinColumn> legs = SatinColumn.legs(mid, cum, s0, s0 + total, style.satinSpacingMm, region.sdf,
                    rails, profile, new double[0]);
            if (!legs.isEmpty()) {
                // Die Schlusssprosse läge auf der ersten.
                legs.get(legs.size() - 1).dropLast();
                legs.removeIf(c -> c.n == 0);
            }
            if (legs.isEmpty()) {
                continue;
            }
            for (SatinColumn c : legs) {
                c.finish(pull, minRung);
            }
            double[] next = nextTarget(mids, legs.get(legs.size() - 1), end);
            double[] p0 = SatinColumn.firstPoint(legs, next);
            moveTo(ctx, out, p0[0], p0[1]);
            int from = out.size();
            SatinColumn.emitAll(legs, out, next, ctx.maxStepMm(), ctx.minStitchMm(), Kind.SATIN);
            ctx.sewn(out, Math.max(0, from - 1), out.size());
            cur = new double[]{out.lastX(), out.lastY()};
        }
        return SatinColumn.tidy(out, ctx.minStitchMm(), ctx.maxStepMm());
    }

    /**
     * Halbe Bandbreite je Stützpunkt der geschlossenen Mittellinie (ein Eintrag mehr für die
     * Schlusskante, wie {@link Geo#arcLengths}): halber Abstand der beiden Schienen, höchstens w/2.
     */
    private static double[] halfWidths(Polyline mid, SatinColumn.Rails rails, double w) {
        int n = mid.size();
        double[] half = new double[n + 1];
        double[] o = new double[2];
        for (int i = 0; i < n; i++) {
            int a = (i + n - 1) % n;
            int b = (i + 1) % n;
            double dx = mid.x(b) - mid.x(a);
            double dy = mid.y(b) - mid.y(a);
            double len = Math.hypot(dx, dy);
            if (len < 1e-9) {
                half[i] = 0.5 * w;
                continue;
            }
            rails.find(mid.x(i), mid.y(i), -dy / len, dx / len, 0, o);
            half[i] = Math.min(0.5 * w, 0.5 * (o[0] + o[1]));
        }
        // An Ecken zeigt die Normale in den Zwickel, wo kein Grat kommt; dort gilt die
        // schmalste Breite der Nachbarschaft, wie auf den geraden Stücken davor.
        int k = Math.max(1, (int) Math.round(HALF_WINDOW_WIDTHS * w / STEP_MM));
        double[] min = new double[n + 1];
        for (int i = 0; i < n; i++) {
            double m = half[i];
            for (int j = -k; j <= k; j++) {
                m = Math.min(m, half[Math.floorMod(i + j, n)]);
            }
            min[i] = m;
        }
        min[n] = min[0];
        return min;
    }

    /** Nächster Rand (sein nächster Punkt zum Ende dieses Bandes) oder das Ziel des Aufrufers. */
    private static double[] nextTarget(List<Polyline> mids, SatinColumn col, double[] end) {
        if (mids.isEmpty()) {
            return end;
        }
        double[] last = col.lastMid();
        double[] best = null;
        for (Polyline m : mids) {
            double[] h = Geo.nearest(m, last[0], last[1]);
            if (best == null || h[3] < best[3]) {
                best = h;
            }
        }
        return best;
    }

    private static void moveTo(FillContext ctx, StitchPath out, double x, double y) {
        if (!out.isEmpty() && Math.hypot(x - out.lastX(), y - out.lastY()) >= ctx.minStitchMm()) {
            ctx.travel.travelTo(out, x, y, Kind.TRAVEL);
        }
    }
}
