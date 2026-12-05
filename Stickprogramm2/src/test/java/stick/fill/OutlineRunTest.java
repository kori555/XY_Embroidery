package stick.fill;

import stick.geom.Geo;
import stick.geom.Polyline;
import stick.raster.Grid;
import stick.settings.LayerStyle;
import stick.settings.OutlineType;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

import java.io.IOException;
import java.util.List;

public class OutlineRunTest {

    private static CenterlineKit canvas(double wMm, double hMm) {
        Grid g = new Grid((int) Math.round(wMm * 10), (int) Math.round(hMm * 10), 10);
        return new CenterlineKit(g, new boolean[g.size()]);
    }

    private static void disc(CenterlineKit kit, double cx, double cy, double r, boolean hole) {
        Grid g = kit.grid;
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double d = Math.hypot(g.cx(i) - cx, g.cy(j) - cy);
                if (d <= r) {
                    kit.mask[j * g.w + i] = !hole;
                }
            }
        }
    }

    /** Erzeugt, misst, zeichnet und prüft Maschinengrenze, Art und Lage auf der Konturlinie. */
    private static StitchPath check(String name, CenterlineKit kit, LayerStyle style, double[] start) throws IOException {
        Region r = kit.largest();
        long t0 = System.nanoTime();
        StitchPath p = new OutlineRun().generate(r, style, kit.ctx, start, null);
        double ms = (System.nanoTime() - t0) / 1e6;
        CenterlineKit.Metrics m = kit.measure(p);
        System.out.printf(java.util.Locale.ROOT, "  %-10s %s, %.1f ms%n", name, m, ms);
        CenterlineKit.render(CenterlineKit.OUT.resolve("outline-" + name + ".png"), kit.grid, kit.mask, List.of(p),
                20, null);
        Check.atMost(kit.ctx.maxStepMm() + 1e-9, m.maxCheb, name + ": Maschinengrenze");
        Check.equal(0, m.shortStitches, name + ": keine Stiche unter der Mindestlänge");
        boolean thin = OutlineRun.loops(r).isEmpty();
        for (int i = 0; i < p.size(); i++) {
            if (p.kind(i) == Kind.OUTLINE) {
                if (!thin) {
                    Check.near(OutlineRun.INSET_MM, r.sdfAt(p.x(i), p.y(i)), 0.05, name + ": Einstich auf der Konturlinie");
                }
            } else {
                Check.equal(Kind.TRAVEL, p.kind(i), name + ": nur Kontur und Verbindung");
            }
        }
        return p;
    }

    public void testDiscIsOneClosedLoopInset() throws IOException {
        CenterlineKit kit = canvas(24, 24);
        disc(kit, 12, 12, 10, false);
        kit = new CenterlineKit(kit.grid, kit.mask);
        StitchPath p = check("disc", kit, new LayerStyle(), new double[]{22, 12});
        Check.atMost(0.3, Geo.dist(p.x(0), p.y(0), 21.8, 12), "Einstieg nächst Start");
        Check.atMost(1e-9, Geo.dist(p.x(0), p.y(0), p.lastX(), p.lastY()), "Umriss schließt am Einstieg");
        Check.near(2 * Math.PI * 9.8, p.length(), 0.3, "ein Umlauf");
    }

    public void testDonutSewsBothLoopsWithOneTravel() throws IOException {
        CenterlineKit kit = canvas(24, 24);
        disc(kit, 12, 12, 10, false);
        disc(kit, 12, 12, 4, true);
        kit = new CenterlineKit(kit.grid, kit.mask);
        StitchPath p = check("donut", kit, new LayerStyle(), new double[]{2, 12});
        CenterlineKit.Metrics m = kit.measure(p);
        Check.near(2 * Math.PI * (9.8 + 4.2), m.runMm, 0.5, "Außenrand und Loch");
        Check.atMost(6.5, m.travelMm, "eine kurze Verbindung zwischen den Umrissen");
        Check.atLeast(0.1, m.travelMm, "Verbindung vorhanden");
    }

    public void testTripleAndThinLine() throws IOException {
        CenterlineKit kit = canvas(24, 24);
        disc(kit, 12, 12, 8, false);
        kit = new CenterlineKit(kit.grid, kit.mask);
        LayerStyle triple = new LayerStyle();
        triple.outline = OutlineType.TRIPLE;
        StitchPath p = check("triple", kit, triple, null);
        Check.near(3 * 2 * Math.PI * 7.8, p.length(), 1.0, "dreifach");

        CenterlineKit line = canvas(30, 10);
        CenterlineKit.pixelLine(line.mask, line.grid, 20, 30, 280, 70);
        line = new CenterlineKit(line.grid, line.mask);
        StitchPath q = check("pixelline", line, new LayerStyle(), null);
        CenterlineKit.Metrics m = line.measure(q);
        Check.near(26.3, m.runMm, 0.5, "zu schmal für eine Kontur: einmal auf der Mittellinie");
        Check.equal(0.0, m.travelMm, "ohne Verbindungen");
    }

    /**
     * Lochblech mit 900 Löchern: Kontur (dreifach) und Kantenunterlage suchen den nächsten Umriss
     * über einen Index statt über alle Punkte aller Umrisse (vorher quadratisch, Sekunden je Fläche).
     */
    public void testManyHolesStayFast() {
        CenterlineKit kit = canvas(92, 92);
        Grid g = kit.grid;
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                double hx = x - 1 - 3 * Math.floor((x - 1) / 3) - 1.5;
                double hy = y - 1 - 3 * Math.floor((y - 1) / 3) - 1.5;
                boolean inside = x >= 1 && x <= 91 && y >= 1 && y <= 91;
                kit.mask[j * g.w + i] = inside && Math.hypot(hx, hy) > 0.7;
            }
        }
        kit = new CenterlineKit(g, kit.mask);
        Region r = kit.largest();
        Check.equal(901, OutlineRun.loops(r).size(), "Außenrand und 900 Löcher");
        LayerStyle style = new LayerStyle();
        style.outline = OutlineType.TRIPLE;
        style.underlay = stick.settings.UnderlayType.EDGE;
        style.underlayInsetMm = 0.2;
        style.underlaySpacingMm = 1;
        long t0 = System.nanoTime();
        StitchPath p = new OutlineRun().generate(r, style, kit.ctx, new double[]{0, 0}, null);
        double outlineMs = (System.nanoTime() - t0) / 1e6;
        t0 = System.nanoTime();
        StitchPath u = new UnderlayFill().generate(r, style, kit.ctx, new double[]{0, 0}, null);
        double underlayMs = (System.nanoTime() - t0) / 1e6;
        System.out.printf(java.util.Locale.ROOT, "  900 Löcher: Kontur %.0f ms (%d Punkte), "
                + "Kantenunterlage %.0f ms (%d)%n", outlineMs, p.size(), underlayMs, u.size());
        Check.atLeast(3 * 901 * 4 * 0.7 / 2.0, p.size(), "alle Umrisse dreifach");
        Check.atLeast(901 * 4 * 0.3 / 2.0, u.size(), "Kantenunterlage um alle Umrisse");
        // Vorher rund 2 s (Kontur) auf dem Entwicklungsrechner, jetzt unter 0,1 s.
        Check.atMost(1000, outlineMs, "Kontur schnell");
        Check.atMost(1000, underlayMs, "Kantenunterlage schnell");
    }

    public void testLetterWithHoles() throws IOException {
        // „B"-artige Form: Rechteck mit zwei Löchern.
        CenterlineKit kit = canvas(20, 26);
        Grid g = kit.grid;
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                double x = g.cx(i);
                double y = g.cy(j);
                boolean body = x >= 3 && x <= 17 && y >= 3 && y <= 23;
                boolean hole1 = x >= 7 && x <= 13 && y >= 6 && y <= 11;
                boolean hole2 = x >= 7 && x <= 13 && y >= 15 && y <= 20;
                kit.mask[j * g.w + i] = body && !hole1 && !hole2;
            }
        }
        kit = new CenterlineKit(g, kit.mask);
        StitchPath p = check("letter", kit, new LayerStyle(), new double[]{3, 3});
        CenterlineKit.Metrics m = kit.measure(p);
        // Drei Umrisse; vor jedem Sprung läuft die Kontur auf denselben Einstichen weiter bis
        // nahe an den nächsten Umriss (doppelte Kontur statt Faden quer über den Stoff).
        double loops = 2 * (14 + 20) + 2 * 2 * (6 + 5);
        System.out.printf(java.util.Locale.ROOT, "  letter: Kontur %.1f mm (Umrisse %.1f), Verbindung %.1f mm%n",
                m.runMm, loops, m.travelMm);
        Check.atLeast(loops - 2, m.runMm, "drei Umrisse ganz");
        Check.atMost(loops + 25, m.runMm, "doppelte Kontur nur bis zum nächsten Umriss");
        Check.atMost(2 * 3.5, m.travelMm, "Sprünge nur über den Steg zwischen Rand und Loch");
    }

    public void testOvershootStopsNearestToNextLoop() {
        // Quadratischer Umriss 0…10 (Einstiche alle 1 mm, erster = letzter bei (0, 0)); der
        // nächste Umriss liegt bei x = 12 neben der Ecke (10, 10).
        Polyline square = new Polyline();
        for (int k = 0; k <= 40; k++) {
            double t = k % 10;
            int side = k / 10;
            double[][] c = {{t, 0}, {10, t}, {10 - t, 10}, {0, 10 - t}};
            double[] q = side < 4 ? c[side] : new double[]{0, 0};
            square.add(q[0], q[1]);
        }
        Polyline next = Polyline.of(12, 9, 12, 11, 14, 11, 14, 9);
        next.closed = true;
        Polyline p = OutlineRun.overshoot(square, java.util.List.of(next));
        Check.isTrue(p.size() > square.size(), "läuft weiter");
        // Kosten: 4 × Sprung + doppelte Kontur. (10, 8): 4 · √5 + 18 = 26,9 — knapp vor (10, 9)
        // mit 4 · 2 + 19 = 27 und der Ecke (10, 10) mit 28.
        Check.near(10, p.lastX(), 1e-9, "endet auf der Seite zum nächsten Umriss");
        Check.near(8, p.lastY(), 1e-9, "an der günstigsten Stelle");
        Check.near(18, p.length() - square.length(), 1e-9, "doppelt über die kürzere Richtung");
        Polyline far = Polyline.of(0.5, -30, 1.5, -30, 1.5, -31);
        far.closed = true;
        Check.isTrue(OutlineRun.overshoot(square, java.util.List.of(far)) == square, "Einstieg ist schon am nächsten");
    }
}
