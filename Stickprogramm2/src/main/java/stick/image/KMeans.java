package stick.image;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * Gewichteter k-Means in Lab über Histogrammfächer, mit k-Means++-Start.
 *
 * <p>Mehrere Starts mit festen Keimen, der beste (kleinste gewichtete Fehler) gewinnt — ein
 * einzelner Start bleibt gelegentlich in einem schlechten lokalen Minimum hängen. Leer
 * gewordene Cluster werden auf den am schlechtesten erklärten Punkt gesetzt, damit der Nutzer
 * nicht still weniger Farben bekommt als verlangt.</p>
 */
final class KMeans {

    static final int MAX_ITER = 40;

    /** Zentren in Lab, {@code centers[3c .. 3c+2]}. */
    final double[] centers;
    final int k;
    /** Cluster je Punkt. */
    final int[] assign;
    /** Summe Gewicht × quadrierter Abstand. */
    final double inertia;

    private KMeans(double[] centers, int k, int[] assign, double inertia) {
        this.centers = centers;
        this.k = k;
        this.assign = assign;
        this.inertia = inertia;
    }

    /**
     * @param pts Lab-Punkte, {@code pts[3i .. 3i+2]}
     * @param w   Gewicht je Punkt (&gt; 0)
     */
    static KMeans run(double[] pts, double[] w, int k, int restarts, long seed) {
        int m = w.length;
        k = Math.min(k, m);
        KMeans best = null;
        for (int r = 0; r < restarts; r++) {
            KMeans cur = once(pts, w, k, new SplittableRandom(seed + 0x9E3779B97F4A7C15L * r));
            if (best == null || cur.inertia < best.inertia) {
                best = cur;
            }
        }
        return best;
    }

    private static KMeans once(double[] pts, double[] w, int k, SplittableRandom rnd) {
        int m = w.length;
        double[] c = new double[3 * k];
        double[] d2 = new double[m];
        int first = pick(w, null, rnd);
        System.arraycopy(pts, 3 * first, c, 0, 3);
        int chosen = 1;
        Arrays.fill(d2, Double.MAX_VALUE);
        while (chosen < k) {
            for (int i = 0; i < m; i++) {
                d2[i] = Math.min(d2[i], sq(pts, 3 * i, c, 3 * (chosen - 1)));
            }
            int next = pick(w, d2, rnd);
            if (next < 0) {
                break; // weniger verschiedene Farben als Cluster
            }
            System.arraycopy(pts, 3 * next, c, 3 * chosen, 3);
            chosen++;
        }
        k = chosen;
        int[] assign = new int[m];
        double[] sum = new double[3 * k];
        double[] cnt = new double[k];
        for (int iter = 0; iter < MAX_ITER; iter++) {
            boolean changed = assignAll(pts, c, k, assign, d2) || iter == 0;
            Arrays.fill(sum, 0);
            Arrays.fill(cnt, 0);
            for (int i = 0; i < m; i++) {
                int a = assign[i];
                sum[3 * a] += pts[3 * i] * w[i];
                sum[3 * a + 1] += pts[3 * i + 1] * w[i];
                sum[3 * a + 2] += pts[3 * i + 2] * w[i];
                cnt[a] += w[i];
            }
            for (int j = 0; j < k; j++) {
                if (cnt[j] > 0) {
                    c[3 * j] = sum[3 * j] / cnt[j];
                    c[3 * j + 1] = sum[3 * j + 1] / cnt[j];
                    c[3 * j + 2] = sum[3 * j + 2] / cnt[j];
                } else {
                    reseed(pts, w, d2, c, j);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        assignAll(pts, c, k, assign, d2);
        double inertia = 0;
        for (int i = 0; i < m; i++) {
            inertia += w[i] * d2[i];
        }
        return new KMeans(k == c.length / 3 ? c : Arrays.copyOf(c, 3 * k), k, assign, inertia);
    }

    /** Ordnet jeden Punkt dem nächsten Zentrum zu; {@code d2} erhält den quadrierten Abstand. */
    private static boolean assignAll(double[] pts, double[] c, int k, int[] assign, double[] d2) {
        boolean changed = false;
        for (int i = 0; i < assign.length; i++) {
            int best = 0;
            double bd = Double.MAX_VALUE;
            for (int j = 0; j < k; j++) {
                double d = sq(pts, 3 * i, c, 3 * j);
                if (d < bd) {
                    bd = d;
                    best = j;
                }
            }
            d2[i] = bd;
            if (assign[i] != best) {
                assign[i] = best;
                changed = true;
            }
        }
        return changed;
    }

    /** Leeres Cluster: auf den Punkt mit dem größten gewichteten Fehler setzen (deterministisch). */
    private static void reseed(double[] pts, double[] w, double[] d2, double[] c, int j) {
        int worst = 0;
        double wv = -1;
        for (int i = 0; i < w.length; i++) {
            double v = w[i] * d2[i];
            if (v > wv) {
                wv = v;
                worst = i;
            }
        }
        System.arraycopy(pts, 3 * worst, c, 3 * j, 3);
        d2[worst] = 0;
    }

    /** Zufallsauswahl proportional zu w (bzw. w·d2); −1, wenn alles Gewicht null ist. */
    private static int pick(double[] w, double[] d2, SplittableRandom rnd) {
        double total = 0;
        for (int i = 0; i < w.length; i++) {
            total += d2 == null ? w[i] : w[i] * d2[i];
        }
        if (!(total > 0)) {
            return -1;
        }
        double target = rnd.nextDouble() * total;
        double acc = 0;
        int last = -1;
        for (int i = 0; i < w.length; i++) {
            double v = d2 == null ? w[i] : w[i] * d2[i];
            if (v <= 0) {
                continue;
            }
            acc += v;
            last = i;
            if (acc >= target) {
                return i;
            }
        }
        return last;
    }

    static double sq(double[] a, int i, double[] b, int j) {
        double dl = a[i] - b[j];
        double da = a[i + 1] - b[j + 1];
        double db = a[i + 2] - b[j + 2];
        return dl * dl + da * da + db * db;
    }
}
