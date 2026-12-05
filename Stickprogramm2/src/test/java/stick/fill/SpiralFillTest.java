package stick.fill;

import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class SpiralFillTest {

    private static ContourKit.Metrics run(ContourKit.Case c, double[] start, double[] end) {
        return ContourKit.measure(c, true, start, end, new LayerStyle());
    }

    public void testQualityGatesOnTestShapes() {
        for (ContourKit.Case c : new ContourKit.Case[]{ContourKit.disc(), ContourKit.donut(), ContourKit.ushape(),
                ContourKit.comb(), ContourKit.dumbbell()}) {
            double[] s = ContourKit.corner(c);
            ContourKit.Metrics m = run(c, s, s);
            System.out.println(m.row());
            ContourKit.checkGates(m, c);
        }
    }

    public void testDiscIsOneDoubleSpiral() {
        ContourKit.Case c = ContourKit.disc();
        double[] s = ContourKit.corner(c);
        ContourKit.Metrics m = run(c, s, s);
        Check.equal(1, m.stats.pockets, "eine Spirale");
        Check.atMost(1, m.stats.connectors, "höchstens die Wende in der Mitte als Sprung");
        StitchPath p = m.path;
        Check.atMost(1.0, Math.hypot(p.x(0) - s[0], p.y(0) - s[1]), "Anfang am Start");
        Check.atMost(1.0, Math.hypot(p.lastX() - s[0], p.lastY() - s[1]), "Ende neben dem Start");
        Check.equal(0.0, p.length(Kind.TRAVEL), "keine Verbindungswege");
    }

    public void testDonutIsOneSpiralThroughTheRidge() {
        ContourKit.Case c = ContourKit.donut();
        ContourKit.Metrics m = run(c, ContourKit.corner(c), null);
        Check.equal(1, m.stats.pockets, "Außen- und Lochringe bilden eine Kette");
    }

    public void testBranchesAreKept() {
        ContourKit.Case c = ContourKit.dumbbell();
        ContourKit.Metrics m = run(c, ContourKit.corner(c), null);
        Check.equal(3, m.stats.pockets, "Steg-Spirale plus je eine Spirale pro Kugel");
        Check.atLeast(0.99, m.coverage, "kein Ast verloren");
    }

    public void testSpiralArmsDoNotCross() {
        ContourKit.Case c = ContourKit.disc();
        double[] s = ContourKit.corner(c);
        StitchPath p = run(c, s, null).path;
        // Auf der äußersten Windung (Ein- und Austritt) und an der Wende in der Mitte
        // laufen bis zu drei Linien auf wenigen Zehntelmillimetern zusammen; dort
        // dürfen sich Stichsehnen schneiden, sonst nirgends.
        int n = p.size();
        boolean[] free = new boolean[n];
        for (int i = 1; i < n; i++) {
            double mx = 0.5 * (p.x(i - 1) + p.x(i));
            double my = 0.5 * (p.y(i - 1) + p.y(i));
            free[i] = c.region.sdfAt(mx, my) > 1.0 && Math.hypot(mx - 20, my - 20) > 1.5;
        }
        int crossings = 0;
        for (int i = 1; i < n; i++) {
            for (int j = i + 2; j < n && free[i]; j++) {
                if (free[j] && stick.geom.Geo.segmentsIntersect(p.x(i - 1), p.y(i - 1), p.x(i), p.y(i),
                        p.x(j - 1), p.y(j - 1), p.x(j), p.y(j))) {
                    crossings++;
                }
            }
        }
        Check.equal(0, crossings, "Kreuzungen der Fermat-Spirale abseits von Rand und Wende");
    }

    public void testDeterministic() {
        StitchPath a = run(ContourKit.dumbbell(), new double[]{5, 15}, null).path;
        StitchPath b = run(ContourKit.dumbbell(), new double[]{5, 15}, null).path;
        Check.equal(a.size(), b.size(), "gleich viele Punkte");
        for (int i = 0; i < a.size(); i++) {
            Check.isTrue(a.x(i) == b.x(i) && a.y(i) == b.y(i), "Punkt " + i + " gleich");
        }
    }

    public void testThinAndBorderShapes() {
        for (ContourKit.Case c : new ContourKit.Case[]{ContourKit.line(0.1), ContourKit.line(0.5),
                ContourKit.plus(), ContourKit.touchingBorder(), ContourKit.neck()}) {
            ContourKit.Metrics m = run(c, ContourKit.corner(c), null);
            System.out.println(m.row());
            Check.isTrue(m.path.size() >= 2, c.name + ": Faden erzeugt");
            Check.atMost(c.ctx.maxStepMm() + 1e-9, m.maxCheb, c.name + ": größte Bewegung");
            Check.atLeast(0.98, m.coverage, c.name + ": Deckung");
            Check.atMost(1e-9, m.stats.travelBareMm, c.name + ": nichts auf Stoff");
        }
    }

    public void testLongestIncreasingRun() {
        int[] keep = FermatPocket.increasing(new double[]{0.5, 9, 1, 2, 8, 3, 0.2, 4}, 0.3, 10);
        Check.equal("[0, 2, 3, 5, 7]", java.util.Arrays.toString(keep), "längste steigende Folge innerhalb (lo, hi)");
        Check.equal(0, FermatPocket.increasing(new double[]{-1, 11}, 0, 10).length, "nichts im Bereich");
    }
}
