package stick.raster;

import stick.testkit.Check;

import java.util.Arrays;
import java.util.SplittableRandom;

public class SkeletonTest {

    private static final double PPM = 10;

    private static boolean[] rect(boolean[] m, int w, int x0, int y0, int x1, int y1) {
        for (int j = y0; j < y1; j++) {
            for (int i = x0; i < x1; i++) {
                m[j * w + i] = true;
            }
        }
        return m;
    }

    private static int count(boolean[] m) {
        int c = 0;
        for (boolean b : m) {
            c += b ? 1 : 0;
        }
        return c;
    }

    private static SkelGraph graph(boolean[] m, int w, int h) {
        return SkelGraph.build(Skeleton.thin(m, w, h), Edt.distanceToBackground(m, w, h), new Grid(w, h, PPM));
    }

    private static int nodesOfDegree(SkelGraph g, int deg) {
        int c = 0;
        for (SkelGraph.Node n : g.nodes) {
            c += n.degree() == deg ? 1 : 0;
        }
        return c;
    }

    /** Zusicherungen, die für jedes Skelett gelten müssen. */
    private static void checkSkeleton(boolean[] m, boolean[] s, int w, int h, String what) {
        for (int p = 0; p < m.length; p++) {
            Check.isTrue(!s[p] || m[p], what + ": Skelett liegt in der Maske");
        }
        Check.equal(Labeling.of(m, w, h, true).count, Labeling.of(s, w, h, true).count, what + ": Komponenten");
        Check.equal(holes(m, w, h), holes(s, w, h), what + ": Löcher");
        for (int j = 0; j + 1 < h; j++) {
            for (int i = 0; i + 1 < w; i++) {
                int p = j * w + i;
                Check.isFalse(s[p] && s[p + 1] && s[p + w] && s[p + w + 1], what + ": 2×2-Block bei " + i + "," + j);
            }
        }
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                if (!s[j * w + i]) {
                    continue;
                }
                int n4 = 0;
                int n8 = 0;
                boolean north = false;
                boolean south = false;
                for (int dj = -1; dj <= 1; dj++) {
                    for (int di = -1; di <= 1; di++) {
                        int x = i + di;
                        int y = j + dj;
                        if ((di != 0 || dj != 0) && x >= 0 && y >= 0 && x < w && y < h && s[y * w + x]) {
                            n8++;
                            if (di == 0 || dj == 0) {
                                n4++;
                                north |= dj == -1;
                                south |= dj == 1;
                            }
                        }
                    }
                }
                // Treppenecke: genau zwei rechtwinklige 4er-Nachbarn, ohne weitere Anschlüsse.
                Check.isFalse(n4 == 2 && north != south && n8 == 2, what + ": Treppenecke bei " + i + "," + j);
            }
        }
    }

    /** Hintergrundkomponenten (4er), die den Rand nicht berühren. */
    private static int holes(boolean[] m, int w, int h) {
        boolean[] bg = new boolean[m.length];
        for (int p = 0; p < m.length; p++) {
            bg[p] = !m[p];
        }
        Labeling l = Labeling.of(bg, w, h, false);
        int n = 0;
        for (int c = 0; c < l.count; c++) {
            if (l.minX[c] > 0 && l.minY[c] > 0 && l.maxX[c] < w - 1 && l.maxY[c] < h - 1) {
                n++;
            }
        }
        return n;
    }

    public void testOnePixelLinesStay() {
        int w = 40;
        int h = 20;
        boolean[] m = rect(new boolean[w * h], w, 3, 5, 35, 6);
        for (int k = 0; k < 12; k++) {
            m[(7 + k) * w + 5 + k] = true;
        }
        boolean[] s = Skeleton.thin(m, w, h);
        Check.isTrue(Arrays.equals(m, s), "1-px-Linien bleiben unverändert");
        SkelGraph g = graph(m, w, h);
        Check.equal(2, g.edges.size(), "zwei Kanten");
        Check.equal(4, nodesOfDegree(g, 1), "vier Enden");
        Check.near(3.1, g.edges.get(0).lengthMm, 1e-9, "waagerechte Länge");
        Check.near(0.1, g.edges.get(0).widthMm[5], 1e-6, "Breite 1 px");
    }

    public void testThickLine() {
        int w = 80;
        int h = 20;
        boolean[] m = rect(new boolean[w * h], w, 10, 7, 70, 12);
        boolean[] s = Skeleton.thin(m, w, h);
        checkSkeleton(m, s, w, h, "dicke Linie");
        SkelGraph g = graph(m, w, h);
        Check.equal(1, g.edges.size(), "eine Kante");
        Check.equal(2, g.nodes.size(), "zwei Enden");
        SkelGraph.Edge e = g.edges.get(0);
        Check.near(0.5, e.widthMm[e.widthMm.length / 2], 1e-6, "Breite 5 px in der Mitte");
        Check.atLeast(5.0, e.lengthMm, "Länge");
        for (int i = 0; i < e.path.size(); i++) {
            Check.near(0.95, e.path.y(i), 0.21, "mittig");
        }
    }

    public void testPlusHasOneJunction() {
        int w = 60;
        int h = 60;
        boolean[] m = new boolean[w * h];
        rect(m, w, 8, 28, 52, 33);
        rect(m, w, 28, 8, 33, 52);
        checkSkeleton(m, Skeleton.thin(m, w, h), w, h, "Plus");
        SkelGraph g = graph(m, w, h);
        g.prune(0.5);
        Check.equal(1, nodesOfDegree(g, 4), "eine Kreuzung");
        Check.equal(4, nodesOfDegree(g, 1), "vier Enden");
        Check.equal(5, g.nodes.size(), "Knoten");
        Check.equal(4, g.edges.size(), "vier Arme");
        SkelGraph.Node c = g.nodes.stream().filter(n -> n.degree() == 4).findFirst().orElseThrow();
        Check.near(3.05, c.x, 0.15, "Kreuzung x");
        Check.near(3.05, c.y, 0.15, "Kreuzung y");
    }

    public void testRingIsOneLoop() {
        int w = 50;
        int h = 50;
        boolean[] m = new boolean[w * h];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                double d = Math.hypot(i - 24.5, j - 24.5);
                m[j * w + i] = d <= 20 && d >= 13;
            }
        }
        boolean[] s = Skeleton.thin(m, w, h);
        checkSkeleton(m, s, w, h, "Ring");
        SkelGraph g = graph(m, w, h);
        g.prune(1.0);
        Check.equal(1, g.edges.size(), "eine Kante");
        Check.equal(1, g.nodes.size(), "ein Knoten");
        SkelGraph.Edge e = g.edges.get(0);
        Check.isTrue(e.isLoop(), "Schleife");
        Check.equal(2, e.a.degree(), "Schleife zählt doppelt");
        Check.near(e.path.x(0), e.path.lastX(), 1e-12, "beginnt und endet am Knoten");
        Check.near(2 * Math.PI * 1.65, e.lengthMm, 0.1 * 2 * Math.PI * 1.65, "Umfang der Mittellinie");
    }

    public void testPruneRemovesSpursKeepsComponents() {
        int w = 70;
        int h = 30;
        boolean[] m = new boolean[w * h];
        rect(m, w, 5, 10, 60, 11);
        rect(m, w, 30, 11, 31, 14);
        rect(m, w, 5, 20, 8, 21);
        SkelGraph g = graph(m, w, h);
        Check.equal(4, g.edges.size(), "drei Kanten am T plus Kurzstrich");
        int removed = g.prune(0.5);
        Check.equal(1, removed, "ein Sporn");
        Check.equal(2, g.edges.size(), "Linie und Kurzstrich bleiben");
        Check.equal(4, g.nodes.size(), "nur Enden");
        Check.near(5.4, g.edges.get(g.edges.size() - 1).lengthMm + g.edges.get(0).lengthMm, 0.3, "Längen");
        for (int i = 0; i < g.nodes.size(); i++) {
            Check.equal(i, g.nodes.get(i).index, "Knotennummern");
            Check.equal(1, g.nodes.get(i).degree(), "Grad");
        }
        Check.equal(0, g.prune(100), "Einzelstriche werden nie gelöscht");
        Check.equal(2, g.edges.size(), "Komponenten bleiben");
    }

    public void testYEndCollapsesToLine() {
        int w = 40;
        int h = 20;
        boolean[] m = new boolean[w * h];
        rect(m, w, 5, 10, 31, 11);
        m[9 * w + 31] = true;
        m[11 * w + 31] = true;
        m[8 * w + 32] = true;
        m[12 * w + 32] = true;
        SkelGraph g = graph(m, w, h);
        g.prune(1.0);
        Check.equal(1, g.edges.size(), "eine Linie");
        Check.equal(2, g.nodes.size(), "zwei Enden");
    }

    public void testIsolatedPixelsAndEmpty() {
        int w = 9;
        int h = 9;
        boolean[] m = new boolean[w * h];
        Check.equal(0, count(Skeleton.thin(m, w, h)), "leer");
        m[4 * w + 4] = true;
        rect(m, w, 0, 0, 2, 2);
        boolean[] s = Skeleton.thin(m, w, h);
        Check.equal(2, count(s), "Einzelpixel und 2×2-Block bleiben je ein Pixel");
        SkelGraph g = graph(m, w, h);
        Check.equal(2, g.nodes.size(), "zwei Knoten");
        Check.equal(0, g.edges.size(), "keine Kanten");
    }

    public void testRandomBlobsKeepTopology() {
        SplittableRandom r = new SplittableRandom(11);
        for (int t = 0; t < 30; t++) {
            int w = 20 + r.nextInt(60);
            int h = 20 + r.nextInt(60);
            boolean[] m = new boolean[w * h];
            for (int k = 0; k < 3 + r.nextInt(8); k++) {
                double cx = r.nextDouble() * w;
                double cy = r.nextDouble() * h;
                double rad = 1 + r.nextDouble() * 12;
                double hole = r.nextDouble() < 0.4 ? rad * 0.5 : -1;
                for (int j = 0; j < h; j++) {
                    for (int i = 0; i < w; i++) {
                        double d = Math.hypot(i - cx, j - cy);
                        if (d <= rad && d > hole) {
                            m[j * w + i] = true;
                        }
                    }
                }
            }
            for (int p = 0; p < m.length; p++) {
                if (r.nextDouble() < 0.02) {
                    m[p] = !m[p];
                }
            }
            boolean[] s = Skeleton.thin(m, w, h);
            checkSkeleton(m, s, w, h, "Zufall " + t);
            SkelGraph g = graph(m, w, h);
            int comps = Labeling.of(s, w, h, true).count;
            g.prune(0.8);
            Check.atLeast(comps, components(g), "Zufall " + t + ": prune behält Komponenten");
        }
    }

    /** Komponenten des Graphen (Knoten über Kanten verbunden). */
    private static int components(SkelGraph g) {
        int[] parent = new int[g.nodes.size()];
        for (int i = 0; i < parent.length; i++) {
            parent[i] = i;
        }
        for (SkelGraph.Edge e : g.edges) {
            int a = find(parent, e.a.index);
            int b = find(parent, e.b.index);
            parent[a] = b;
        }
        int c = 0;
        for (int i = 0; i < parent.length; i++) {
            c += find(parent, i) == i ? 1 : 0;
        }
        return c;
    }

    private static int find(int[] p, int a) {
        while (p[a] != a) {
            a = p[a];
        }
        return a;
    }
}
