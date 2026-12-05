package stick.fill;

import stick.testkit.Check;
import stick.util.Cancel;

import java.util.Arrays;

public class PostmanRouteTest {

    /** Graph aus Knotenlagen und Kanten (gerade Strecken); Richtungen und Längen daraus. */
    private static final class G {
        final double[] x;
        final double[] y;
        final int[] a;
        final int[] b;

        G(double[] xy, int... ab) {
            x = new double[xy.length / 2];
            y = new double[xy.length / 2];
            for (int i = 0; i < x.length; i++) {
                x[i] = xy[2 * i];
                y[i] = xy[2 * i + 1];
            }
            a = new int[ab.length / 2];
            b = new int[ab.length / 2];
            for (int e = 0; e < a.length; e++) {
                a[e] = ab[2 * e];
                b[e] = ab[2 * e + 1];
            }
        }

        double len(int e) {
            return Math.hypot(x[b[e]] - x[a[e]], y[b[e]] - y[a[e]]);
        }

        int[] route(int start, int end) {
            return route(start, end, PostmanRoute.MAX_TABLE);
        }

        int[] route(int start, int end, long maxTable) {
            int m = a.length;
            double[] len = new double[m];
            double[] dir = new double[4 * m];
            for (int e = 0; e < m; e++) {
                len[e] = len(e);
                double dx = (x[b[e]] - x[a[e]]) / len[e];
                double dy = (y[b[e]] - y[a[e]]) / len[e];
                dir[4 * e] = dx;
                dir[4 * e + 1] = dy;
                dir[4 * e + 2] = -dx;
                dir[4 * e + 3] = -dy;
            }
            int[] steps = PostmanRoute.route(x.length, a, b, len, dir, start, end, maxTable, Cancel.NEVER);
            validate(steps);
            return steps;
        }

        /** Zusammenhängender Weg, jede Kante mindestens einmal. */
        void validate(int[] steps) {
            int[] used = new int[a.length];
            int at = -1;
            for (int code : steps) {
                int e = code >> 1;
                boolean rev = (code & 1) != 0;
                int from = rev ? b[e] : a[e];
                int to = rev ? a[e] : b[e];
                Check.isTrue(at < 0 || at == from, "zusammenhängend bei Kante " + e);
                at = to;
                used[e]++;
            }
            for (int e = 0; e < used.length; e++) {
                Check.atLeast(1, used[e], "Kante " + e + " benutzt");
            }
        }

        int first(int[] steps) {
            int c = steps[0];
            return (c & 1) != 0 ? b[c >> 1] : a[c >> 1];
        }

        int last(int[] steps) {
            int c = steps[steps.length - 1];
            return (c & 1) != 0 ? a[c >> 1] : b[c >> 1];
        }

        double length(int[] steps) {
            double s = 0;
            for (int c : steps) {
                s += len(c >> 1);
            }
            return s;
        }
    }

    /** Stern mit drei Armen der Längen 3, 5, 8 um Knoten 0. */
    private static G star() {
        return new G(new double[]{0, 0, 3, 0, 0, 5, -8, 0}, 0, 1, 0, 2, 0, 3);
    }

    public void testStarDoublesShortestArm() {
        G g = star();
        int[] steps = g.route(-1, -1);
        Check.near(16 + 3, g.length(steps), 1e-9, "kürzester Arm doppelt");
    }

    public void testStarStartAndEnd() {
        G g = star();
        int[] steps = g.route(3, -1);
        Check.equal(3, g.first(steps), "Start am Wunschknoten");
        Check.near(16 + 3, g.length(steps), 1e-9, "Ende frei: kürzester übriger Arm doppelt");
        steps = g.route(1, 3);
        Check.equal(1, g.first(steps), "Start");
        Check.equal(3, g.last(steps), "Ende");
        Check.near(16 + 5, g.length(steps), 1e-9, "mittlerer Arm doppelt");
        steps = g.route(2, 2);
        Check.equal(2, g.first(steps), "Rundweg: Start");
        Check.equal(2, g.last(steps), "Rundweg: Ende = Start");
        Check.near(32, g.length(steps), 1e-9, "alles doppelt");
    }

    public void testCrossingIsStraight() {
        // Plus: 1 = rechts, 2 = oben, 3 = links, 4 = unten, alle 10 lang; Start rechts, Ende oben.
        G g = new G(new double[]{0, 0, 10, 0, 0, -10, -10, 0, 0, 10}, 0, 1, 0, 2, 0, 3, 0, 4);
        int[] steps = g.route(1, 2);
        Check.near(60, g.length(steps), 1e-9, "links/unten doppelt");
        // Rechts herein, dann geradeaus nach links (nicht abbiegen): Kante 2 folgt auf Kante 0.
        Check.equal(2, steps[1] >> 1, "geradeaus durch die Kreuzung");
    }

    public void testCycleStartsAnywhere() {
        G g = new G(new double[]{0, 0, 4, 0, 4, 4, 0, 4}, 0, 1, 1, 2, 2, 3, 3, 0);
        int[] steps = g.route(2, -1);
        Check.equal(2, g.first(steps), "Start");
        Check.equal(2, g.last(steps), "Kreis endet am Start");
        Check.near(16, g.length(steps), 1e-9, "nichts doppelt");
    }

    public void testManyOddNodesAndDeterminism() {
        // Kamm mit 24 Zähnen: 25 ungerade Knoten + Rücken → Paarung über die Näherung.
        int teeth = 24;
        double[] xy = new double[4 * teeth];
        int[] ab = new int[2 * (2 * teeth - 1)];
        int k = 0;
        for (int t = 0; t < teeth; t++) {
            xy[4 * t] = 2 * t;
            xy[4 * t + 1] = 0;
            xy[4 * t + 2] = 2 * t;
            xy[4 * t + 3] = 5 + (t % 3);
            ab[k++] = 2 * t;
            ab[k++] = 2 * t + 1;
            if (t > 0) {
                ab[k++] = 2 * t - 2;
                ab[k++] = 2 * t;
            }
        }
        G g = new G(xy, ab);
        int[] first = g.route(-1, -1);
        int[] again = g.route(-1, -1);
        Check.isTrue(Arrays.equals(first, again), "deterministisch");
        double total = 0;
        for (int e = 0; e < g.a.length; e++) {
            total += g.len(e);
        }
        // Untergrenze: alle Zähne bis auf zwei doppelt (die zwei längsten bleiben einfach).
        Check.atLeast(total + 22 * 5, g.length(first), "plausibel");
        Check.atMost(total + 22 * 7 + 2 * 46, g.length(first), "nicht verschwenderisch");
    }

    public void testTreeFallbackForHugeNets() {
        G g = star();
        Check.near(16 + 3, g.length(g.route(-1, -1, 0)), 1e-9, "Baum: kürzester Arm doppelt");
        int[] steps = g.route(1, 3, 0);
        Check.equal(1, g.first(steps), "Baum: Start");
        Check.equal(3, g.last(steps), "Baum: Ende");
        Check.near(16 + 5, g.length(steps), 1e-9, "Baum: mittlerer Arm doppelt");
        steps = g.route(-1, 2, 0);
        Check.equal(2, g.last(steps), "Baum: nur Ende vorgegeben");
        // Gitter 12 × 9 mit offenen Enden: Die Näherung bleibt gültig und nicht absurd teuer.
        int cols = 12;
        int rows = 9;
        double[] xy = new double[2 * (cols + 2) * (rows + 2)];
        int w = cols + 2;
        for (int j = 0; j < rows + 2; j++) {
            for (int i = 0; i < w; i++) {
                xy[2 * (j * w + i)] = 2 * i;
                xy[2 * (j * w + i) + 1] = 2 * j;
            }
        }
        java.util.List<Integer> ab = new java.util.ArrayList<>();
        for (int j = 1; j <= rows; j++) {
            for (int i = 0; i + 1 < w; i++) {
                ab.add(j * w + i);
                ab.add(j * w + i + 1);
            }
        }
        for (int i = 1; i <= cols; i++) {
            for (int j = 0; j + 1 < rows + 2; j++) {
                ab.add(j * w + i);
                ab.add((j + 1) * w + i);
            }
        }
        G mesh = new G(xy, ab.stream().mapToInt(Integer::intValue).toArray());
        double exact = mesh.length(mesh.route(0 * w + 1, -1));
        double tree = mesh.length(mesh.route(0 * w + 1, -1, 0));
        System.out.printf(java.util.Locale.ROOT, "  Gitter: Paarung %.0f mm, Baum-Näherung %.0f mm%n", exact, tree);
        Check.atMost(1.5 * exact, tree, "Baum-Näherung höchstens 50 % länger");
    }

    public void testParallelEdgesAndLoop() {
        // Zwei parallele Kanten 0–1 und eine Schleife an 1: alle Grade gerade.
        G g = new G(new double[]{0, 0, 5, 0}, 0, 1, 0, 1, 1, 1);
        double[] len = {5, 6, 3};
        double[] dir = {1, 0, -1, 0, 1, 0, -1, 0, 0, 1, 0, -1};
        int[] steps = PostmanRoute.route(2, g.a, g.b, len, dir, 0, -1, Cancel.NEVER);
        g.validate(steps);
        Check.equal(3, steps.length, "jede Kante genau einmal");
    }
}
