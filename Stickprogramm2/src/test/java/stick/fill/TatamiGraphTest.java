package stick.fill;

import stick.raster.Grid;
import stick.route.UnionFind;
import stick.testkit.Check;
import stick.util.Cancel;

public class TatamiGraphTest {

    private static TatamiGraph graph(String shape, double angle) {
        TatamiFixtures.Scene sc = TatamiFixtures.scene(shape);
        Rows rows = Rows.build(RowField.linear(angle, 0.4), sc.region.sdf, 0, 0.2, Cancel.NEVER);
        return TatamiGraph.build(rows, sc.region.loops());
    }

    public void testAllDegreesEven() {
        for (String shape : TatamiFixtures.shapes().keySet()) {
            for (double angle : new double[]{0, 45, 90, 17}) {
                TatamiGraph g = graph(shape, angle);
                int[] deg = g.degrees();
                for (int v = 0; v < g.nodes; v++) {
                    Check.equal(0, deg[v] % 2, shape + " " + angle + "°: Knoten " + v + " hat geraden Grad");
                }
                UnionFind uf = g.components();
                int root = uf.find(0);
                for (int v = 0; v < g.nodes; v++) {
                    Check.isTrue(deg[v] == 0 || uf.find(v) == root, shape + ": ein zusammenhängender Graph");
                }
            }
        }
    }

    public void testCircuitUsesEveryEdgeOnce() {
        TatamiGraph g = graph("donut", 30);
        int end = 7;
        int[] c = g.circuit(end);
        checkWalk(g, c, end, end);
    }

    public void testOpenPathRunsFromStartToEnd() {
        TatamiGraph g = graph("comb", 0);
        int s = g.nearestNode(5, 10);
        int e = g.nearestNode(55, 52);
        Check.isTrue(g.openPath(s, e), "Anfang und Ende auf demselben Umriss");
        int[] deg = g.degrees();
        for (int v = 0; v < g.nodes; v++) {
            Check.equal(v == s || v == e ? 1 : 0, deg[v] % 2, "nur Anfang und Ende ungerade");
        }
        checkWalk(g, g.circuit(e), s, e);
    }

    public void testThinBridgeWithoutRowsKeepsEvenDegrees() {
        Grid grid = new Grid(300, 200, TatamiFixtures.PPM);
        // Zwei Blöcke, verbunden nur über einen 0,1 mm dünnen Steg, den keine Reihe trifft.
        TatamiFixtures.Shape s = TatamiFixtures.union(TatamiFixtures.rect(2, 2, 10, 10),
                TatamiFixtures.rect(15, 2, 25, 10), TatamiFixtures.rect(10, 5.1, 15, 5.2));
        TatamiFixtures.Scene sc = new TatamiFixtures.Scene(TatamiFixtures.raster(s, grid), grid);
        Rows rows = Rows.build(RowField.linear(0, 0.4), sc.region.sdf, 0, 0.2, Cancel.NEVER);
        TatamiGraph g = TatamiGraph.build(rows, sc.region.loops());
        int[] deg = g.degrees();
        for (int v = 0; v < g.nodes; v++) {
            Check.equal(0, deg[v] % 2, "gerade Grade auch hier");
        }
    }

    /** Jede lebende Kante genau einmal, lückenlos verkettet, von first nach last. */
    private static void checkWalk(TatamiGraph g, int[] c, int first, int last) {
        boolean[] seen = new boolean[g.edges];
        int alive = 0;
        for (int e = 0; e < g.edges; e++) {
            alive += g.type[e] == TatamiGraph.DEAD ? 0 : 1;
        }
        Check.equal(3 * alive, c.length, "jede Kante einmal");
        Check.equal(first, c[1], "beginnt am Anfang");
        Check.equal(last, c[c.length - 1], "endet am Ende");
        for (int t = 0; t < c.length; t += 3) {
            int e = c[t];
            Check.isFalse(seen[e], "Kante " + e + " nur einmal");
            seen[e] = true;
            Check.isTrue(g.type[e] != TatamiGraph.DEAD, "keine gelöschte Kante");
            boolean fits = (g.eu[e] == c[t + 1] && g.ev[e] == c[t + 2]) || (g.ev[e] == c[t + 1] && g.eu[e] == c[t + 2]);
            Check.isTrue(fits, "Tripel passt zur Kante");
            if (t > 0) {
                Check.equal(c[t - 1], c[t + 1], "verkettet");
            }
        }
    }
}
