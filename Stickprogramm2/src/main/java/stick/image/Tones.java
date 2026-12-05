package stick.image;

import java.util.Arrays;

/**
 * Tonwert-Analyse: Ist die Vorlage zweifarbig (Strichzeichnung, Silhouette, weiß auf dunkel)?
 * Und wo liegt die Schwelle zwischen Motiv und Grund?
 *
 * <p>„Zweifarbig" heißt: Fast alle Motivpixel sind entweder die Motivfarbe selbst oder liegen
 * im Lab-Raum auf der Strecke zwischen Motivfarbe und Hintergrund — das sind die
 * Kantenglättungspixel. Genau diese Pixel machten im Mehrfarbmodus aus einer
 * Strichzeichnung drei Ebenen aus Säumen.</p>
 */
final class Tones {

    /** Abstand zur Motivfarbe, der noch als „dieselbe Farbe" gilt (Struktur, Rauschen). */
    static final double SAME_INK = 20;
    /** Abstand zur Strecke Motiv–Hintergrund, der noch als Kantenglättung gilt. */
    static final double RAMP = 12;
    /** Anteil der Motivpixel, den die zwei Töne erklären müssen. */
    static final double EXPLAINED = 0.96;
    /** Ohne Hintergrund: höchstens so viel echter Mittelton (sonst ist es ein Verlauf). */
    static final double MAX_MIDTONE = 0.25;

    /** Ergebnis der Prüfung. */
    static final class Result {
        final boolean twoTone;
        /** Luma der Motivfarbe bei Zweifarbigkeit auf farbigem Grund, sonst −1. */
        final int inkLuma;

        Result(boolean twoTone, int inkLuma) {
            this.twoTone = twoTone;
            this.inkLuma = inkLuma;
        }
    }

    private Tones() {
    }

    /** Histogramm der deckenden Pixel über die 5-Bit-Fächer. */
    static int[] histogram(int[] argb) {
        int[] count = new int[ColorUtil.BINS];
        for (int c : argb) {
            if (ColorUtil.opaque(c)) {
                count[ColorUtil.bin(c)]++;
            }
        }
        return count;
    }

    static Result analyze(int[] binCount, Background bg, double tol) {
        if (bg.lab != null) {
            return withBackground(binCount, bg.lab, tol);
        }
        return bg.transparent ? singleColor(binCount) : withoutBackground(binCount);
    }

    /**
     * Mit Hintergrundfarbe B: Motivfarbe = Mittel des Viertels der Motivpixel, das am weitesten
     * von B entfernt liegt (die Kantenglättung zieht einen einfachen Mittelwert zu B hin).
     * Pixel nahe B zählen nicht als Motiv, auch eingeschlossene (Adern einer Silhouette).
     */
    private static Result withBackground(int[] binCount, double[] b, double tol) {
        float[] lab = ColorUtil.binLab();
        int used = 0;
        long fg = 0;
        for (int bin = 0; bin < ColorUtil.BINS; bin++) {
            if (binCount[bin] > 0 && ColorUtil.binDist(bin, b) > tol) {
                used++;
                fg += binCount[bin];
            }
        }
        if (fg == 0) {
            return new Result(true, -1);
        }
        long[] keys = new long[used];
        int k = 0;
        for (int bin = 0; bin < ColorUtil.BINS; bin++) {
            if (binCount[bin] > 0) {
                double d = ColorUtil.binDist(bin, b);
                if (d > tol) {
                    keys[k++] = (Math.round(d * 100) << 15) | bin;
                }
            }
        }
        Arrays.sort(keys);
        double[] ink = new double[3];
        double luma = 0;
        long acc = 0;
        for (int i = used - 1; i >= 0 && 4 * acc < fg; i--) {
            int bin = (int) (keys[i] & 0x7FFF);
            int c = binCount[bin];
            ink[0] += lab[3 * bin] * (double) c;
            ink[1] += lab[3 * bin + 1] * (double) c;
            ink[2] += lab[3 * bin + 2] * (double) c;
            luma += ColorUtil.luma(ColorUtil.binRgb(bin)) * (double) c;
            acc += c;
        }
        ink[0] /= acc;
        ink[1] /= acc;
        ink[2] /= acc;
        double[] x = new double[3];
        double[] t = new double[1];
        long explained = 0;
        for (int i = 0; i < used; i++) {
            int bin = (int) (keys[i] & 0x7FFF);
            binLab(bin, x);
            if (ColorUtil.dist(x, ink) <= SAME_INK || ColorUtil.segDist(x, 0, ink, 0, b, 0, t) <= RAMP) {
                explained += binCount[bin];
            }
        }
        boolean two = explained >= EXPLAINED * fg;
        return new Result(two, two ? (int) Math.round(luma / acc) : -1);
    }

    /** Transparenter Grund: zweifarbig heißt, das Motiv ist im Wesentlichen eine Farbe (Median). */
    private static Result singleColor(int[] binCount) {
        double[] ink = median(binCount);
        if (ink == null) {
            return new Result(true, -1);
        }
        long total = 0;
        long near = 0;
        for (int bin = 0; bin < ColorUtil.BINS; bin++) {
            if (binCount[bin] > 0) {
                total += binCount[bin];
                if (ColorUtil.binDist(bin, ink) <= SAME_INK) {
                    near += binCount[bin];
                }
            }
        }
        return new Result(near >= EXPLAINED * total, -1);
    }

    /**
     * Ohne erkennbaren Hintergrund: zwei k-Means-Zentren; zweifarbig, wenn fast alles auf der
     * Strecke zwischen ihnen liegt, aber nicht zu viel in der Mitte (sonst Farbverlauf).
     */
    private static Result withoutBackground(int[] binCount) {
        int used = 0;
        for (int c : binCount) {
            if (c > 0) {
                used++;
            }
        }
        if (used == 0) {
            return new Result(true, -1);
        }
        double[] pts = new double[3 * used];
        double[] w = new double[used];
        int k = 0;
        double[] x = new double[3];
        for (int bin = 0; bin < ColorUtil.BINS; bin++) {
            if (binCount[bin] > 0) {
                binLab(bin, x);
                System.arraycopy(x, 0, pts, 3 * k, 3);
                w[k++] = binCount[bin];
            }
        }
        KMeans km = KMeans.run(pts, w, 2, 2, 0x70E5L);
        if (km.k < 2 || Math.sqrt(KMeans.sq(km.centers, 0, km.centers, 3)) < SAME_INK) {
            return new Result(true, -1);
        }
        double[] t = new double[1];
        double total = 0;
        double explained = 0;
        double mid = 0;
        for (int i = 0; i < used; i++) {
            total += w[i];
            if (ColorUtil.segDist(pts, 3 * i, km.centers, 0, km.centers, 3, t) <= RAMP) {
                explained += w[i];
                if (ColorUtil.dist(pts, 3 * i, km.centers, 0) > SAME_INK
                        && ColorUtil.dist(pts, 3 * i, km.centers, 3) > SAME_INK) {
                    mid += w[i];
                }
            }
        }
        return new Result(explained >= EXPLAINED * total && mid <= MAX_MIDTONE * total, -1);
    }

    /** Kanalweiser gewichteter Median in Lab, {@code null} ohne Pixel. */
    static double[] median(int[] binCount) {
        float[] lab = ColorUtil.binLab();
        int used = 0;
        long total = 0;
        for (int c : binCount) {
            if (c > 0) {
                used++;
                total += c;
            }
        }
        if (used == 0) {
            return null;
        }
        long[] keys = new long[used];
        double[] med = new double[3];
        for (int ch = 0; ch < 3; ch++) {
            int k = 0;
            for (int bin = 0; bin < ColorUtil.BINS; bin++) {
                if (binCount[bin] > 0) {
                    keys[k++] = ((Math.round(lab[3 * bin + ch] * 100) + 1_000_000) << 15) | bin;
                }
            }
            Arrays.sort(keys);
            long acc = 0;
            for (long key : keys) {
                int bin = (int) (key & 0x7FFF);
                acc += binCount[bin];
                if (2 * acc >= total) {
                    med[ch] = lab[3 * bin + ch];
                    break;
                }
            }
        }
        return med;
    }

    static void binLab(int bin, double[] out) {
        float[] lab = ColorUtil.binLab();
        out[0] = lab[3 * bin];
        out[1] = lab[3 * bin + 1];
        out[2] = lab[3 * bin + 2];
    }

    /**
     * Otsu-Schwelle über ein Luma-Histogramm. Rückgabe T mit „dunkel ⇔ luma &lt; T".
     *
     * <p>Liegt das Maximum der Zwischenklassen-Varianz auf einem Plateau (reine
     * Zweipegelbilder: jede Schwelle zwischen den Pegeln ist gleich gut), wird dessen Mitte
     * genommen — der alte Code nahm den Anfang und hätte bei Schwarz/Weiß nichts gestickt.</p>
     */
    static int otsu(int[] hist) {
        long total = 0;
        double sum = 0;
        for (int i = 0; i < 256; i++) {
            total += hist[i];
            sum += (double) i * hist[i];
        }
        if (total == 0) {
            return 128;
        }
        double[] between = new double[256];
        double best = -1;
        long countB = 0;
        double sumB = 0;
        for (int t = 0; t < 255; t++) {
            countB += hist[t];
            sumB += (double) t * hist[t];
            long countF = total - countB;
            if (countB == 0 || countF == 0) {
                between[t] = -1;
                continue;
            }
            double diff = sumB / countB - (sum - sumB) / countF;
            between[t] = (double) countB * countF * diff * diff;
            best = Math.max(best, between[t]);
        }
        if (best < 0) {
            return 128; // nur ein Grauwert
        }
        int first = -1;
        int last = -1;
        for (int t = 0; t < 255; t++) {
            if (between[t] >= best * (1 - 1e-12)) {
                if (first < 0) {
                    first = t;
                }
                last = t;
            }
        }
        return (first + last) / 2 + 1;
    }
}
