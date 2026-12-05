package stick.raster;

import stick.geom.Polyline;
import stick.testkit.Check;

import java.util.ArrayList;
import java.util.List;

public class MarchingSquaresTest {

    /** Shoelace-Summe (doppelte Fläche) in x rechts, y unten; Außenränder &gt; 0. */
    static double signedArea2(Polyline p) {
        double s = 0;
        for (int i = 0, n = p.size(); i < n; i++) {
            int k = (i + 1) % n;
            s += p.x(i) * p.y(k) - p.x(k) * p.y(i);
        }
        return s;
    }

    private static FloatField field(Grid g, java.util.function.DoubleBinaryOperator f) {
        FloatField ff = new FloatField(g);
        for (int j = 0; j < g.h; j++) {
            for (int i = 0; i < g.w; i++) {
                ff.set(i, j, (float) f.applyAsDouble(g.cx(i), g.cy(j)));
            }
        }
        return ff;
    }

    /** Jede Strecke hat das Innere auf der Seite (−dy, dx). */
    private static void checkInsideLeft(Polyline p, FloatField f, double level) {
        int n = p.size();
        int checked = 0;
        for (int i = 0; i < (p.closed ? n : n - 1); i++) {
            int k = (i + 1) % n;
            double dx = p.x(k) - p.x(i);
            double dy = p.y(k) - p.y(i);
            double len = Math.hypot(dx, dy);
            if (len < 0.05) {
                continue;
            }
            double mx = (p.x(i) + p.x(k)) / 2;
            double my = (p.y(i) + p.y(k)) / 2;
            double e = 0.05 / len;
            Check.isTrue(f.sample(mx - dy * e, my + dx * e) > level, "innen links bei Strecke " + i);
            Check.isTrue(f.sample(mx + dy * e, my - dx * e) < level, "außen rechts bei Strecke " + i);
            checked++;
        }
        Check.isTrue(checked > 0, "Strecken geprüft");
    }

    public void testDiscLength() {
        Grid g = new Grid(120, 110, 10);
        double r = 4.37;
        FloatField f = field(g, (x, y) -> r - Math.hypot(x - 6.1, y - 5.3));
        List<Polyline> loops = MarchingSquares.contours(f, 0);
        Check.equal(1, loops.size(), "ein Umriss");
        Polyline p = loops.get(0);
        Check.isTrue(p.closed, "geschlossen");
        Check.near(2 * Math.PI * r, p.length(), 0.01 * 2 * Math.PI * r, "Umfang");
        Check.isTrue(signedArea2(p) > 0, "Außenrand positiv");
        checkInsideLeft(p, f, 0);
    }

    public void testDiscMaskLengthAfterSmoothing() {
        Grid g = new Grid(160, 160, 10);
        double r = 6.0;
        FloatField f = Sdf.of(SdfTest.disc(g, 8.02, 7.97, r), g, 0.7);
        List<Polyline> loops = MarchingSquares.contours(f, 0);
        Check.equal(1, loops.size(), "ein Umriss");
        Check.near(2 * Math.PI * r, loops.get(0).length(), 0.01 * 2 * Math.PI * r, "Umfang aus Maske");
    }

    public void testRingHasTwoOppositeLoops() {
        Grid g = new Grid(100, 100, 10);
        FloatField f = field(g, (x, y) -> {
            double d = Math.hypot(x - 5, y - 5);
            return Math.min(4 - d, d - 2);
        });
        List<Polyline> loops = MarchingSquares.contours(f, 0);
        Check.equal(2, loops.size(), "Außen- und Innenrand");
        double a0 = signedArea2(loops.get(0));
        double a1 = signedArea2(loops.get(1));
        Check.isTrue(a0 * a1 < 0, "entgegengesetzt");
        Polyline outer = a0 > 0 ? loops.get(0) : loops.get(1);
        Polyline hole = a0 > 0 ? loops.get(1) : loops.get(0);
        Check.near(2 * Math.PI * 4, outer.length(), 0.3, "außen");
        Check.near(2 * Math.PI * 2, hole.length(), 0.2, "Loch");
        checkInsideLeft(outer, f, 0);
        checkInsideLeft(hole, f, 0);
    }

    public void testShapeTouchingBorderIsClosed() {
        Grid g = new Grid(30, 20, 10, 1, 2);
        boolean[] m = new boolean[g.size()];
        for (int j = 0; j < 20; j++) {
            for (int i = 0; i < 12; i++) {
                m[j * 30 + i] = true;
            }
        }
        for (double smooth : new double[]{0, 0.7}) {
            FloatField f = Sdf.of(m, g, smooth);
            List<Polyline> loops = MarchingSquares.contours(f, 0);
            Check.equal(1, loops.size(), "ein Umriss");
            Polyline p = loops.get(0);
            Check.isTrue(p.closed, "geschlossen");
            Check.isTrue(signedArea2(p) > 0, "Außenrand positiv");
            double[] b = p.bounds();
            Check.near(1.0, b[0], 1e-9, "linker Rasterrand");
            Check.near(2.0, b[1], 1e-9, "oberer Rasterrand");
            Check.near(4.0, b[3], 1e-9, "unterer Rasterrand");
            Check.near(2.2, b[2], 0.02, "rechter Rand der Fläche");
            Check.near(1.2 * 2.0 * 2, signedArea2(p), 0.05, "Fläche");
        }
        FloatField all = new FloatField(new Grid(3, 2, 10));
        java.util.Arrays.fill(all.v, 1f);
        List<Polyline> loops = MarchingSquares.contours(all, 0);
        Check.equal(1, loops.size(), "volles Raster");
        Check.near(2 * 0.3 * 0.2, signedArea2(loops.get(0)), 0.011, "Rasterrechteck (Ecken gekappt)");
    }

    public void testEmptyAndTinyFields() {
        Check.equal(0, MarchingSquares.contours(new FloatField(new Grid(5, 5, 10)), 1).size(), "nichts");
        FloatField one = new FloatField(new Grid(1, 1, 10));
        one.v[0] = 1;
        List<Polyline> l = MarchingSquares.contours(one, 0);
        Check.equal(1, l.size(), "Einzelpixel");
        Check.isTrue(l.get(0).closed && l.get(0).size() >= 3, "Raute");
    }

    public void testLinearRowsOverDisc() {
        Grid g = new Grid(200, 200, 10);
        FloatField phi = field(g, (x, y) -> y);
        FloatField clip = field(g, (x, y) -> 8 - Math.hypot(x - 10, y - 10));
        List<Integer> ks = new ArrayList<>();
        List<Polyline> lines = new ArrayList<>();
        MarchingSquares.levels(phi, 0.2, 0.4, clip, (k, p) -> {
            ks.add(k);
            lines.add(p);
        });
        Check.equal(40, lines.size(), "Reihen");
        for (int n = 0; n < lines.size(); n++) {
            int k = ks.get(n);
            Check.equal(5 + n, k, "Reihenfolge nach k");
            Polyline p = lines.get(n);
            double level = 0.2 + 0.4 * k;
            Check.isFalse(p.closed, "offen");
            for (int i = 0; i < p.size(); i++) {
                Check.near(level, p.y(i), 1e-4, "Höhe der Reihe " + k);
            }
            Check.isTrue(p.lastX() > p.x(0), "läuft nach +x (Inneres unten)");
            // Enden im Clip-Saum: höchstens gut 1 px (Zelle mit einer Ecke ≥ −1 px) außerhalb.
            for (double c : new double[]{clip.sample(p.x(0), p.y(0)), clip.sample(p.lastX(), p.lastY())}) {
                Check.isTrue(c <= 0.01 && c >= -0.25, "Ende am Clip, clip=" + c);
            }
        }
    }

    public void testDiscontinuityIsSkipped() {
        Grid g = new Grid(200, 100, 10);
        FloatField phi = field(g, (x, y) -> x < 10 ? x : x + 50.3);
        List<Polyline> lines = new ArrayList<>();
        List<Integer> ks = new ArrayList<>();
        MarchingSquares.levels(phi, 0.5, 1, null, (k, p) -> {
            ks.add(k);
            lines.add(p);
        });
        Check.equal(20, lines.size(), "nur echte Linien");
        for (int n = 0; n < lines.size(); n++) {
            double level = 0.5 + ks.get(n);
            double want = level < 10 ? level : level - 50.3;
            Polyline p = lines.get(n);
            for (int i = 0; i < p.size(); i++) {
                Check.near(want, p.x(i), 1e-4, "senkrechte Linie " + level);
            }
            Check.near(9.9, p.length(), 1e-6, "volle Höhe");
        }
    }

    public void testSaddleJoinsByCentre() {
        Grid g = new Grid(2, 2, 1);
        FloatField f = new FloatField(g, new float[]{1, -1, -1, 1});
        List<Polyline> joined = MarchingSquares.contours(f, -0.5);
        Check.equal(1, joined.size(), "Mitte innen: Diagonale verbunden");
        List<Polyline> split = MarchingSquares.contours(f, 0.5);
        Check.equal(2, split.size(), "Mitte außen: getrennt");
    }
}
