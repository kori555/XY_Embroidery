package stick.fill;

import stick.settings.LayerStyle;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;

public class ContourFillTest {

    private static ContourKit.Metrics run(ContourKit.Case c, double[] start, double[] end) {
        return ContourKit.measure(c, false, start, end, new LayerStyle());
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

    public void testStartsAtStartAndEndsBesideIt() {
        ContourKit.Case c = ContourKit.disc();
        double[] s = ContourKit.corner(c);
        StitchPath p = run(c, s, s).path;
        Check.atMost(1.0, Math.hypot(p.x(0) - s[0], p.y(0) - s[1]), "erster Punkt am Start");
        Check.atMost(1.0, Math.hypot(p.lastX() - s[0], p.lastY() - s[1]), "letzter Punkt neben dem Start");
        Check.equal(0.0, p.length(Kind.TRAVEL), "keine Verbindungswege");
    }

    public void testFarEndGetsHiddenLeadInstead() {
        ContourKit.Case c = ContourKit.disc();
        double[] s = {20, 5.5};
        double[] e = {20, 34.5};
        ContourKit.Metrics m = run(c, s, e);
        StitchPath p = m.path;
        Check.atMost(1e-9, Math.hypot(p.x(0) - s[0], p.y(0) - s[1]), "Anfahrt beginnt am Start");
        Check.atMost(1.0, Math.hypot(p.lastX() - e[0], p.lastY() - e[1]), "Ende beim Ziel");
        Check.isTrue(m.stats.travelMm > 20, "Anfahrt quer durch die Fläche");
        Check.atMost(1e-9, m.stats.travelOnTopMm + m.stats.travelBareMm, "Anfahrt verdeckt");
        Check.atLeast(0.99, m.coverage, "Deckung");
    }

    public void testFreeStartAndEnd() {
        ContourKit.Case c = ContourKit.ushape();
        ContourKit.Metrics m = run(c, null, null);
        Check.isTrue(m.path.size() > 100, "Faden erzeugt");
        Check.atLeast(0.99, m.coverage, "Deckung");
    }

    public void testDeterministic() {
        StitchPath a = run(ContourKit.comb(), new double[]{5, 5}, null).path;
        StitchPath b = run(ContourKit.comb(), new double[]{5, 5}, null).path;
        Check.equal(a.size(), b.size(), "gleich viele Punkte");
        for (int i = 0; i < a.size(); i++) {
            Check.isTrue(a.x(i) == b.x(i) && a.y(i) == b.y(i) && a.kind(i) == b.kind(i), "Punkt " + i + " gleich");
        }
    }

    public void testNeckNarrowerThanARowStaysConnected() {
        ContourKit.Case c = ContourKit.neck();
        ContourKit.Metrics m = run(c, new double[]{4.2, 10}, null);
        // Der Steg (1 % der Fläche) trägt keinen Ring; ein Stichweg hin und zurück auf seiner
        // Mittellinie deckt ihn (FILL) und verbindet beide Scheiben — kein Verbindungsfaden.
        System.out.println("Steg: Deckung " + m.coverage + ", Verbindung " + m.stats.travelMm + " mm");
        Check.atLeast(0.99, m.coverage, "beide Scheiben und der Steg gedeckt");
        Check.atMost(1.0, m.stats.travelMm, "kein Verbindungsfaden durch den Steg");
        double fill = 0;
        for (int i = 1; i < m.path.size(); i++) {
            double x = 0.5 * (m.path.x(i - 1) + m.path.x(i));
            if (m.path.kind(i) == stick.stitch.Kind.FILL && Math.abs(x - 20) < 3.5) {
                fill += Math.hypot(m.path.x(i) - m.path.x(i - 1), m.path.y(i) - m.path.y(i - 1));
            }
        }
        Check.atLeast(2 * 6, fill, "Steg (x 16,5…23,5) hin und zurück gestickt");
        Check.atMost(c.ctx.maxStepMm() + 1e-9, m.maxCheb, "größte Bewegung");
    }

    public void testThinAndBorderShapes() {
        for (ContourKit.Case c : new ContourKit.Case[]{ContourKit.line(0.1), ContourKit.line(0.5),
                ContourKit.plus(), ContourKit.touchingBorder()}) {
            ContourKit.Metrics m = run(c, ContourKit.corner(c), null);
            System.out.println(m.row());
            Check.isTrue(m.path.size() >= 2, c.name + ": Faden erzeugt");
            Check.atMost(c.ctx.maxStepMm() + 1e-9, m.maxCheb, c.name + ": größte Bewegung");
            Check.atLeast(0.98, m.coverage, c.name + ": Deckung");
        }
    }

    /**
     * Großer Reihenabstand: Verbindungen bis 3 × Abstand sind länger als ein Maschinenschritt
     * und müssen schon im Generator geteilt werden, nicht erst von Safety.
     */
    public void testSparseRowsKeepMachineLimit() {
        for (boolean spiral : new boolean[]{false, true}) {
            for (double spacing : new double[]{2.0, 3.0, 5.0}) {
                for (ContourKit.Case c : new ContourKit.Case[]{ContourKit.donut(), ContourKit.comb(),
                        ContourKit.dumbbell()}) {
                    LayerStyle st = new LayerStyle();
                    st.spacingMm = spacing;
                    ContourKit.Metrics m = ContourKit.measure(c, spiral, null, null, st);
                    Check.atMost(c.ctx.maxStepMm() + 1e-9, m.maxCheb, c.name + (spiral ? " Spirale" : " Ringe")
                            + " Abstand " + spacing + ": größte Bewegung");
                }
            }
        }
    }

    public void testTinyBlobGivesAStitch() {
        stick.raster.Grid g = ContourKit.grid(5, 5);
        boolean[] mask = new boolean[g.size()];
        ContourKit.rect(mask, g, 2.0, 2.0, 2.15, 2.15, true);
        ContourKit.Case c = ContourKit.synthetic("Fleck", g, mask);
        StitchPath p = new ContourFill().generate(c.region, new LayerStyle(), c.ctx, null, null);
        Check.isTrue(p.size() >= 1, "wenigstens ein Einstich");
        Check.atMost(c.ctx.maxStepMm(), p.maxChebyshev(), "größte Bewegung");
    }

    public void testMarksSewnCells() {
        ContourKit.Case c = ContourKit.disc();
        new ContourFill().generate(c.region, new LayerStyle(), c.ctx, new double[]{20, 5.5}, null);
        int[] cell = c.ctx.cost.cellOf(20, 20.2);
        int[] edge = c.ctx.cost.cellOf(20, 5.3);
        Check.isTrue(c.ctx.cost.isSewn(cell[0], cell[1]) || c.ctx.cost.isSewn(cell[0], cell[1] + 1), "Mitte genäht");
        Check.isTrue(c.ctx.cost.isSewn(edge[0], edge[1]), "Rand genäht");
    }

    public void testPerformanceBigDisc() {
        ContourKit.Case c = ContourKit.bigDisc();
        ContourKit.Metrics m = run(c, ContourKit.corner(c), null);
        System.out.println(m.row());
        Check.atLeast(0.99, m.coverage, "Deckung");
        Check.atMost(3000, m.ms, "Laufzeit Ø100 mm (ms)");
    }
}
