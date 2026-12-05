package stick.raster;

import stick.testkit.Check;

public class BlurTest {

    public void testConstantStaysConstant() {
        float[] v = new float[17 * 9];
        java.util.Arrays.fill(v, 2.5f);
        float[] b = Blur.gaussian(v, 17, 9, 1.3);
        for (float f : b) {
            Check.near(2.5, f, 1e-5, "konstant");
        }
    }

    public void testImpulseIsNormalisedAndSymmetric() {
        int w = 31;
        int h = 31;
        float[] v = new float[w * h];
        v[15 * w + 15] = 1;
        float[] b = Blur.gaussian(v, w, h, 2.0);
        double sum = 0;
        for (float f : b) {
            sum += f;
        }
        Check.near(1, sum, 1e-5, "Summe");
        Check.near(b[15 * w + 12], b[15 * w + 18], 1e-7, "links/rechts");
        Check.near(b[12 * w + 15], b[15 * w + 12], 1e-7, "oben/links");
        Check.isTrue(b[15 * w + 15] > b[15 * w + 16], "Maximum in der Mitte");
    }

    public void testLinearRampUnchangedInside() {
        int w = 40;
        int h = 5;
        float[] v = new float[w * h];
        for (int p = 0; p < v.length; p++) {
            v[p] = p % w * 0.1f;
        }
        float[] b = Blur.gaussian(v, w, h, 0.7);
        for (int i = 4; i < w - 4; i++) {
            Check.near(v[2 * w + i], b[2 * w + i], 1e-5, "Rampe bei " + i);
        }
    }

    /** Über {@link Stripes#MIN_PIXELS}: parallel in Zeilenstreifen, Stichproben gegen die Faltung von Hand. */
    public void testLargeFieldInStripes() {
        int w = 600;
        int h = 500;
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(5);
        float[] v = new float[w * h];
        for (int p = 0; p < v.length; p++) {
            v[p] = (float) rnd.nextDouble();
        }
        double sigma = 0.9;
        float[] b = Blur.gaussian(v, w, h, sigma);
        int r = (int) Math.ceil(3 * sigma);
        double[] k = new double[r + 1];
        double sum = 0;
        for (int i = 0; i <= r; i++) {
            k[i] = Math.exp(-(double) i * i / (2 * sigma * sigma));
            sum += i == 0 ? k[i] : 2 * k[i];
        }
        for (int s = 0; s < 200; s++) {
            int x = rnd.nextInt(w);
            int y = rnd.nextInt(h);
            double want = 0;
            for (int dy = -r; dy <= r; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    int xx = Math.max(0, Math.min(w - 1, x + dx));
                    int yy = Math.max(0, Math.min(h - 1, y + dy));
                    want += k[Math.abs(dx)] * k[Math.abs(dy)] / (sum * sum) * v[yy * w + xx];
                }
            }
            Check.near(want, b[y * w + x], 1e-5, "Faltung bei " + x + "," + y);
        }
    }

    public void testZeroSigmaCopies() {
        float[] v = {1, 2, 3, 4};
        float[] b = Blur.gaussian(v, 2, 2, 0);
        Check.isTrue(b != v && java.util.Arrays.equals(v, b), "Kopie");
    }
}
