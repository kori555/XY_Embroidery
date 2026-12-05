package stick.raster;

import stick.testkit.Check;

import java.util.SplittableRandom;

public class EdtTest {

    private static final int[][] SIZES = {{1, 1}, {1, 9}, {11, 1}, {13, 17}, {40, 31}};
    private static final double[] DENSITIES = {0.0, 0.03, 0.3, 0.7, 0.97, 1.0};

    static boolean[] randomMask(int w, int h, double density, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        boolean[] m = new boolean[w * h];
        for (int p = 0; p < m.length; p++) {
            m[p] = r.nextDouble() < density;
        }
        return m;
    }

    /** Quadrierter Abstand zur nächsten Hintergrundmitte, per Suche über alle Pixel. */
    private static double bruteSq(boolean[] fg, int w, int h, int i, int j, boolean outside) {
        if (!fg[j * w + i]) {
            return 0;
        }
        double best = Double.POSITIVE_INFINITY;
        if (outside) {
            double o = Math.min(Math.min(i + 1, w - i), Math.min(j + 1, h - j));
            best = o * o;
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!fg[y * w + x]) {
                    best = Math.min(best, (double) (x - i) * (x - i) + (double) (y - j) * (y - j));
                }
            }
        }
        return best;
    }

    public void testDistanceMatchesBruteForce() {
        long seed = 1;
        for (int[] s : SIZES) {
            for (double dens : DENSITIES) {
                int w = s[0];
                int h = s[1];
                boolean[] fg = randomMask(w, h, dens, seed++);
                for (boolean outside : new boolean[]{true, false}) {
                    float[] d = Edt.distanceToBackground(fg, w, h, outside);
                    for (int j = 0; j < h; j++) {
                        for (int i = 0; i < w; i++) {
                            double want = Math.sqrt(bruteSq(fg, w, h, i, j, outside));
                            double got = d[j * w + i];
                            if (Double.isInfinite(want)) {
                                Check.isTrue(Double.isInfinite(got), "unendlich erwartet bei " + i + "," + j);
                            } else {
                                Check.near(want, got, 1e-5, w + "×" + h + " d=" + dens + " außen=" + outside
                                        + " bei " + i + "," + j);
                            }
                        }
                    }
                }
            }
        }
    }

    public void testDefaultCountsOutsideAsBackground() {
        boolean[] full = new boolean[5 * 3];
        java.util.Arrays.fill(full, true);
        float[] d = Edt.distanceToBackground(full, 5, 3);
        Check.near(1, d[0], 0, "Ecke");
        Check.near(2, d[1 * 5 + 2], 0, "Mitte 5×3");
    }

    public void testFeatureTransformIsNearest() {
        long seed = 100;
        for (int[] s : SIZES) {
            for (double dens : DENSITIES) {
                int w = s[0];
                int h = s[1];
                boolean[] fg = randomMask(w, h, dens, seed++);
                int[] f = Edt.nearestBackground(fg, w, h);
                boolean anyBg = false;
                for (boolean b : fg) {
                    anyBg |= !b;
                }
                for (int j = 0; j < h; j++) {
                    for (int i = 0; i < w; i++) {
                        int p = j * w + i;
                        if (!anyBg) {
                            Check.equal(-1, f[p], "ohne Hintergrund");
                            continue;
                        }
                        if (!fg[p]) {
                            Check.equal(p, f[p], "Hintergrund zeigt auf sich");
                            continue;
                        }
                        Check.isFalse(fg[f[p]], "Ziel ist Hintergrund");
                        int x = f[p] % w;
                        int y = f[p] / w;
                        double got = (double) (x - i) * (x - i) + (double) (y - j) * (y - j);
                        Check.near(bruteSq(fg, w, h, i, j, false), got, 0, "nächster Hintergrund bei " + i + "," + j);
                    }
                }
            }
        }
    }

    /** Über {@link Stripes#MIN_PIXELS}: parallel in Streifen, Stichproben gegen die Suche. */
    public void testLargeRasterInStripes() {
        int w = 640;
        int h = 480;
        Check.isTrue((long) w * h >= Stripes.MIN_PIXELS, "groß genug für Streifen");
        boolean[] fg = randomMask(w, h, 0.995, 7);
        float[] d = Edt.distanceToBackground(fg, w, h, false);
        int[] f = Edt.nearestBackground(fg, w, h);
        SplittableRandom r = new SplittableRandom(3);
        for (int k = 0; k < 150; k++) {
            int i = r.nextInt(w);
            int j = r.nextInt(h);
            double want = bruteSq(fg, w, h, i, j, false);
            Check.near(Math.sqrt(want), d[j * w + i], 1e-4, "Abstand bei " + i + "," + j);
            int x = f[j * w + i] % w;
            int y = f[j * w + i] / w;
            Check.near(want, (double) (x - i) * (x - i) + (double) (y - j) * (y - j), 0, "Merkmal bei " + i + "," + j);
        }
    }

    public void testRejectsWrongSize() {
        Check.throwsAny(IllegalArgumentException.class,
                () -> Edt.distanceToBackground(new boolean[5], 2, 3), "falsche Größe");
    }
}
