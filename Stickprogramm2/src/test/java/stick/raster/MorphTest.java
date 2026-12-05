package stick.raster;

import stick.testkit.Check;

import java.util.SplittableRandom;

public class MorphTest {

    private static boolean anyWithin(boolean[] m, int w, int h, int i, int j, double r, boolean value, boolean outside) {
        int k = (int) Math.ceil(r) + 1;
        for (int y = j - k; y <= j + k; y++) {
            for (int x = i - k; x <= i + k; x++) {
                if ((double) (x - i) * (x - i) + (double) (y - j) * (y - j) > r * r) {
                    continue;
                }
                boolean in = x >= 0 && y >= 0 && x < w && y < h;
                if (in ? m[y * w + x] == value : outside) {
                    return true;
                }
            }
        }
        return false;
    }

    public void testMatchesBruteForce() {
        SplittableRandom rnd = new SplittableRandom(3);
        for (int t = 0; t < 12; t++) {
            int w = 5 + rnd.nextInt(25);
            int h = 5 + rnd.nextInt(25);
            boolean[] m = EdtTest.randomMask(w, h, 0.2 + 0.6 * rnd.nextDouble(), t);
            boolean[] allowed = EdtTest.randomMask(w, h, 0.5, 100 + t);
            for (double r : new double[]{1, 1.5, 2.3, 4}) {
                boolean[] er = Morph.erode(m, w, h, r);
                boolean[] di = Morph.dilate(m, w, h, r);
                boolean[] dx = Morph.dilateInto(m, allowed, w, h, r);
                for (int j = 0; j < h; j++) {
                    for (int i = 0; i < w; i++) {
                        int p = j * w + i;
                        boolean near = anyWithin(m, w, h, i, j, r, true, false);
                        Check.equal(m[p] && !anyWithin(m, w, h, i, j, r, false, true), er[p], "erode r=" + r);
                        Check.equal(near, di[p], "dilate r=" + r);
                        Check.equal(m[p] || (near && allowed[p]), dx[p], "dilateInto r=" + r);
                    }
                }
            }
        }
    }
}
