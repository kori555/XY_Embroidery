package stick.fill;

import java.util.SplittableRandom;

/**
 * Glattes, gesätes 2D-Gradientenrauschen (Perlin) mit analytischer Ableitung — die
 * Verbiegung der „Fluss"-Reihen.
 *
 * <p>Zwei Oktaven (die zweite mit 35 % Gewicht), damit das Muster nicht die
 * Gitterregelmäßigkeit einfachen Perlin-Rauschens zeigt, aber ruhig bleibt. Werte
 * liegen in [−1, 1]. Die Ableitung wird mitgeliefert, weil das Reihenfeld sie für das
 * Newton-Verfahren und für die Begrenzung von |∇φ| braucht — Differenzenquotienten
 * wären dreimal so teuer und ungenauer.</p>
 */
final class RowNoise {

    private static final int SIZE = 256;
    private static final int MASK = SIZE - 1;
    /** Gewicht der zweiten Oktave. */
    private static final double OCTAVE2 = 0.35;
    /** Versatz der zweiten Oktave, damit ihre Gitterpunkte nicht auf denen der ersten liegen. */
    private static final double SHIFT_X = 31.7;
    private static final double SHIFT_Y = 17.3;
    /** Einfaches Perlin-Rauschen mit Einheitsgradienten liegt in [−√½, √½]; so wird daraus [−1, 1]. */
    private static final double SCALE = Math.sqrt(2) / (1 + OCTAVE2);

    private final int[] perm = new int[2 * SIZE];
    private final double[] gx = new double[SIZE];
    private final double[] gy = new double[SIZE];

    RowNoise(long seed) {
        SplittableRandom rnd = new SplittableRandom(seed);
        for (int i = 0; i < SIZE; i++) {
            double a = rnd.nextDouble() * 2 * Math.PI;
            gx[i] = Math.cos(a);
            gy[i] = Math.sin(a);
            perm[i] = i;
        }
        for (int i = SIZE - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int t = perm[i];
            perm[i] = perm[j];
            perm[j] = t;
        }
        System.arraycopy(perm, 0, perm, SIZE, SIZE);
    }

    /** Rauschwert an (x, y) in Rauscheinheiten; die Ableitungen nach x und y landen in {@code grad}. */
    double eval(double x, double y, double[] grad) {
        double v1 = octave(x, y, grad);
        double g1x = grad[0];
        double g1y = grad[1];
        double v2 = octave(2 * x + SHIFT_X, 2 * y + SHIFT_Y, grad);
        grad[0] = SCALE * (g1x + OCTAVE2 * 2 * grad[0]);
        grad[1] = SCALE * (g1y + OCTAVE2 * 2 * grad[1]);
        return SCALE * (v1 + OCTAVE2 * v2);
    }

    /** Eine Oktave Gradientenrauschen mit quintischer Überblendung. */
    private double octave(double x, double y, double[] grad) {
        double fx0 = Math.floor(x);
        double fy0 = Math.floor(y);
        int xi = (int) fx0 & MASK;
        int yi = (int) fy0 & MASK;
        double fx = x - fx0;
        double fy = y - fy0;
        int h00 = perm[perm[xi] + yi];
        int h10 = perm[perm[xi + 1] + yi];
        int h01 = perm[perm[xi] + yi + 1];
        int h11 = perm[perm[xi + 1] + yi + 1];
        double a = gx[h00] * fx + gy[h00] * fy;
        double b = gx[h10] * (fx - 1) + gy[h10] * fy;
        double c = gx[h01] * fx + gy[h01] * (fy - 1);
        double d = gx[h11] * (fx - 1) + gy[h11] * (fy - 1);
        double u = fade(fx);
        double v = fade(fy);
        double du = fadeDerivative(fx);
        double dv = fadeDerivative(fy);
        double k = a - b - c + d;
        grad[0] = gx[h00] + u * (gx[h10] - gx[h00]) + v * (gx[h01] - gx[h00])
                + u * v * (gx[h00] - gx[h10] - gx[h01] + gx[h11]) + du * (b - a + v * k);
        grad[1] = gy[h00] + u * (gy[h10] - gy[h00]) + v * (gy[h01] - gy[h00])
                + u * v * (gy[h00] - gy[h10] - gy[h01] + gy[h11]) + dv * (c - a + u * k);
        return a + u * (b - a) + v * (c - a) + u * v * k;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    private static double fadeDerivative(double t) {
        return 30 * t * t * (t - 1) * (t - 1);
    }
}
