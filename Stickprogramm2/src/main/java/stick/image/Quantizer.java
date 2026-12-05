package stick.image;

import stick.settings.ColorMode;
import stick.util.Cancel;

import java.awt.Rectangle;
import java.util.Arrays;

/**
 * Farbzerlegung des Motivausschnitts in <b>Originalauflösung</b>: eine Beschriftung je Pixel
 * (−1 = nicht sticken) und eine Garnfarbe je Beschriftung.
 *
 * <p>Einfarbig übernimmt die Maske aus {@link Prepare}. Mehrfarbig: gewichteter k-Means in Lab
 * über die 5-Bit-Fächer der Motivpixel. Danach werden Übergangsfarben aufgelöst: Ein Cluster,
 * dessen Zentrum auf der Strecke zwischen zwei anderen Farben (oder einer Farbe und dem
 * Hintergrund) liegt und dessen Pixel fast nur schmale Säume an Farbgrenzen bilden, ist
 * Kantenglättung. Seine Pixel gehen an das nähere Ende der Strecke — so wird aus einer
 * Strichzeichnung keine Ebene aus grauen Säumen, und ein Farbverlauf (breite Bänder) bleibt
 * trotzdem mehrfarbig.</p>
 */
final class Quantizer {

    static final int RESTARTS = 4;
    static final long SEED = 0x5715C4L;
    /**
     * Säume: Pixel höchstens 4 px von einer anderen Farbe entfernt — so breit werden die
     * Übergänge unscharfer Fotos (echte Farbflächen sind breiter, Verlaufsbänder viel breiter).
     * Große Originale sind meist auch in Pixeln gemessen unschärfer, daher wächst die Grenze
     * mit der Motivgröße (1/250 der längeren Seite).
     */
    static final int SEAM_PX = 4;
    static final double SEAM_PER_SIZE = 1 / 250.0;
    /** Ab diesem Anteil solcher Pixel besteht ein Cluster nur aus Säumen. */
    static final double SEAM_SHARE = 0.8;
    /** Abstand (ΔE) des Zentrums von der Strecke zweier Farben, bis zu dem es als Übergang gilt. */
    static final double RAMP = 12;
    /** Übergänge liegen echt zwischen den Enden, nicht an ihnen (Lage auf der Strecke). */
    static final double T_MIN = 0.1;
    /** Pseudo-Cluster „Hintergrund" als Ende einer Übergangsstrecke. */
    private static final int BG = -1;

    /** Ergebnis in Ausschnittkoordinaten. */
    static final class Result {
        final int[] labels;
        final int w;
        final int h;
        final int count;
        /** Garnfarbe je Beschriftung (0xRRGGBB). */
        final int[] rgb;
        /** Aufgelöste Übergangsfarben (Cluster) und die dabei umgefärbten Pixel. */
        final int rampColors;
        final int rampPixels;

        Result(int[] labels, int w, int h, int count, int[] rgb, int rampColors, int rampPixels) {
            this.labels = labels;
            this.w = w;
            this.h = h;
            this.count = count;
            this.rgb = rgb;
            this.rampColors = rampColors;
            this.rampPixels = rampPixels;
        }

        /**
         * Dieselbe Zerlegung auf den engeren Ausschnitt {@code inner} beschränkt; {@code outer} ist
         * der Ausschnitt, zu dem diese Beschriftung gehört (beide im Original). Farben bleiben gleich.
         */
        Result crop(Rectangle outer, Rectangle inner) {
            int[] out = new int[inner.width * inner.height];
            for (int y = 0; y < inner.height; y++) {
                System.arraycopy(labels, (inner.y - outer.y + y) * w + inner.x - outer.x, out, y * inner.width,
                        inner.width);
            }
            return new Result(out, inner.width, inner.height, count, rgb, rampColors, rampPixels);
        }
    }

    private Quantizer() {
    }

    static Result run(Prepared p, int colorCount, Cancel cancel) {
        Rectangle r = p.trim;
        int w = r.width;
        int h = r.height;
        int[] argb = new int[w * h];
        int[] labels = new int[w * h];
        for (int y = 0; y < h; y++) {
            int src = (r.y + y) * p.srcW + r.x;
            System.arraycopy(p.argb, src, argb, y * w, w);
            for (int x = 0; x < w; x++) {
                labels[y * w + x] = p.fg[src + x] ? 0 : -1;
            }
        }
        cancel.check();
        if (p.modeUsed == ColorMode.MONO) {
            int count = has(labels) ? 1 : 0;
            return new Result(labels, w, h, count, palette(argb, labels, count), 0, 0);
        }
        return multi(argb, labels, w, h, Math.max(1, colorCount), p.background.lab, cancel);
    }

    private static boolean has(int[] labels) {
        for (int l : labels) {
            if (l >= 0) {
                return true;
            }
        }
        return false;
    }

    private static Result multi(int[] argb, int[] labels, int w, int h, int k, double[] bgLab, Cancel cancel) {
        int[] hist = new int[ColorUtil.BINS];
        for (int i = 0; i < argb.length; i++) {
            if (labels[i] >= 0) {
                hist[ColorUtil.bin(argb[i])]++;
            }
        }
        int used = 0;
        for (int c : hist) {
            if (c > 0) {
                used++;
            }
        }
        if (used == 0) {
            return new Result(labels, w, h, 0, new int[0], 0, 0);
        }
        int[] bins = new int[used];
        double[] pts = new double[3 * used];
        double[] wt = new double[used];
        float[] binLab = ColorUtil.binLab();
        int m = 0;
        for (int bin = 0; bin < ColorUtil.BINS; bin++) {
            if (hist[bin] > 0) {
                bins[m] = bin;
                pts[3 * m] = binLab[3 * bin];
                pts[3 * m + 1] = binLab[3 * bin + 1];
                pts[3 * m + 2] = binLab[3 * bin + 2];
                wt[m++] = hist[bin];
            }
        }
        KMeans km = KMeans.run(pts, wt, k, RESTARTS, SEED);
        cancel.check();
        int[] clusterOfBin = new int[ColorUtil.BINS];
        for (int i = 0; i < used; i++) {
            clusterOfBin[bins[i]] = km.assign[i];
        }
        for (int i = 0; i < argb.length; i++) {
            if (labels[i] >= 0) {
                labels[i] = clusterOfBin[ColorUtil.bin(argb[i])];
            }
        }
        int[] ends = rampEnds(labels, w, h, km, bgLab);
        cancel.check();

        // Fach → endgültige Farbe: Übergangscluster reichen ihre Fächer ans nähere Ende weiter.
        int[] newIndex = new int[km.k];
        int count = 0;
        int ramps = 0;
        for (int c = 0; c < km.k; c++) {
            if (ends[2 * c] == Integer.MIN_VALUE) {
                newIndex[c] = count++;
            } else {
                newIndex[c] = -1;
                ramps++;
            }
        }
        double[] x = new double[3];
        double[] t = new double[1];
        for (int i = 0; i < used; i++) {
            int c = km.assign[i];
            System.arraycopy(pts, 3 * i, x, 0, 3);
            while (c >= 0 && newIndex[c] < 0) {
                int a = ends[2 * c];
                int b = ends[2 * c + 1];
                ColorUtil.segDist(x, 0, endLab(km, bgLab, a), endOff(a), endLab(km, bgLab, b), endOff(b), t);
                c = t[0] < 0.5 ? a : b;
            }
            clusterOfBin[bins[i]] = c < 0 ? -1 : newIndex[c];
        }
        int rampPixels = 0;
        for (int i = 0; i < argb.length; i++) {
            if (labels[i] >= 0) {
                if (newIndex[labels[i]] < 0) {
                    rampPixels++;
                }
                labels[i] = clusterOfBin[ColorUtil.bin(argb[i])];
            }
        }
        int[] rgb = uniquePalette(argb, labels, count);
        return new Result(labels, w, h, rgb.length, rgb, ramps, rampPixels);
    }

    /**
     * {@link #palette}, aber ohne doppelte Garnfarben: Beschriftungen, deren Farbe gleich
     * herauskommt, werden zusammengelegt (in {@code labels}). Zwei Ebenen mit derselben Farbe
     * ließen sich nicht auseinanderhalten (Ebenen-Einstellungen hängen an der Farbe) und kosteten
     * einen Farbwechsel für dasselbe Garn.
     *
     * @return Farbe je Beschriftung; ihre Länge ist die neue Anzahl
     */
    static int[] uniquePalette(int[] argb, int[] labels, int count) {
        int[] rgb = palette(argb, labels, count);
        while (true) {
            int[] map = new int[rgb.length];
            int n = 0;
            for (int l = 0; l < rgb.length; l++) {
                map[l] = n;
                for (int e = 0; e < l; e++) {
                    if (rgb[e] == rgb[l]) {
                        map[l] = map[e];
                        break;
                    }
                }
                if (map[l] == n) {
                    n++;
                }
            }
            if (n == rgb.length) {
                return rgb;
            }
            for (int i = 0; i < labels.length; i++) {
                if (labels[i] >= 0) {
                    labels[i] = map[labels[i]];
                }
            }
            // Das Mittel der vereinigten Kernpixel kann sich verschieben — neu bestimmen, bis alle verschieden sind.
            rgb = palette(argb, labels, n);
        }
    }

    private static double[] endLab(KMeans km, double[] bgLab, int end) {
        return end == BG ? bgLab : km.centers;
    }

    private static int endOff(int end) {
        return end == BG ? 0 : 3 * end;
    }

    /**
     * Sucht Übergangscluster, einen nach dem anderen (der deutlichste Saum zuerst), und liefert
     * je Cluster die Enden seiner Strecke; {@code Integer.MIN_VALUE} = echte Farbe. Die Enden
     * sind zum Zeitpunkt der Auflösung echte Farben; werden sie später selbst aufgelöst, folgt
     * die Zuordnung der Kette.
     */
    private static int[] rampEnds(int[] labels, int w, int h, KMeans km, double[] bgLab) {
        return new Ramps(labels, w, h, km, bgLab).resolve();
    }

    /**
     * Ein Übergang muss dreierlei sein: farblich auf der Strecke zwischen zwei Farben, schmal,
     * und räumlich zwischen ihnen — er grenzt an beide Seiten (direkt oder über weitere
     * Übergänge derselben Strecke). Ohne die letzte Bedingung verschwänden dünne helle Linien auf
     * dunklem Stoff, deren Farbe zufällig zwischen Stoff und einem hellen Glanzlicht liegt.
     */
    private static final class Ramps {
        /** Mindestanteil der Grenze eines Übergangs an jeder der beiden Seiten. */
        static final double BETWEEN = 0.15;

        final KMeans km;
        final double[] bgLab;
        final int k;
        final int[] n;
        final int[] seam;
        /** Grenzlängen (4er-Nachbarpaare) zwischen Knoten; Knoten 0 = Hintergrund, c + 1 = Cluster c. */
        final long[] contact;
        final int[] ends;

        Ramps(int[] labels, int w, int h, KMeans km, double[] bgLab) {
            this.km = km;
            this.bgLab = bgLab;
            this.k = km.k;
            n = new int[k];
            seam = new int[k];
            int[] d = Dist.inner(labels, w, h);
            // +1: Chamfer-Werte knapp über der vollen Pixelzahl (Diagonalschritte) zählen mit.
            int seamDist = Dist.UNIT * Math.max(SEAM_PX, (int) Math.round(Math.max(w, h) * SEAM_PER_SIZE)) + 1;
            contact = new long[(k + 1) * (k + 1)];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    int l = labels[i];
                    if (l >= 0) {
                        n[l]++;
                        if (d[i] <= seamDist) {
                            seam[l]++;
                        }
                    }
                    if (x + 1 < w && labels[i + 1] != l) {
                        touch(l, labels[i + 1]);
                    }
                    if (y + 1 < h && labels[i + w] != l) {
                        touch(l, labels[i + w]);
                    }
                }
            }
            ends = new int[2 * k];
            Arrays.fill(ends, Integer.MIN_VALUE);
        }

        private void touch(int a, int b) {
            contact[(a + 1) * (k + 1) + b + 1]++;
            contact[(b + 1) * (k + 1) + a + 1]++;
        }

        int[] resolve() {
            int[] pair = new int[2];
            int[] bestPair = new int[2];
            while (true) {
                int best = -1;
                double bestShare = 0;
                for (int c = 0; c < k; c++) {
                    if (ends[2 * c] != Integer.MIN_VALUE || n[c] == 0 || seam[c] < SEAM_SHARE * n[c]
                            || !segment(c, pair)) {
                        continue;
                    }
                    double share = seam[c] / (double) n[c];
                    if (best < 0 || share > bestShare || (share == bestShare && n[c] < n[best])) {
                        best = c;
                        bestShare = share;
                        bestPair[0] = pair[0];
                        bestPair[1] = pair[1];
                    }
                }
                if (best < 0) {
                    return ends;
                }
                ends[2 * best] = bestPair[0];
                ends[2 * best + 1] = bestPair[1];
            }
        }

        private boolean real(int e) {
            return e == BG ? bgLab != null : ends[2 * e] == Integer.MIN_VALUE && n[e] > 0;
        }

        /**
         * Das Paar echter Farben (oder Farbe und Hintergrund), auf dessen Strecke das Zentrum von
         * {@code c} am dichtesten liegt und zwischen denen c räumlich liegt; bei Gleichstand die
         * längere Strecke.
         */
        private boolean segment(int c, int[] out) {
            double[] t = new double[1];
            double bestD = RAMP;
            double bestLen = -1;
            boolean found = false;
            for (int a = BG; a < k; a++) {
                if (a == c || !real(a)) {
                    continue;
                }
                for (int b = a + 1; b < k; b++) {
                    if (b == c || !real(b)) {
                        continue;
                    }
                    double dist = ColorUtil.segDist(km.centers, 3 * c, endLab(km, bgLab, a), endOff(a),
                            endLab(km, bgLab, b), endOff(b), t);
                    if (t[0] < T_MIN || t[0] > 1 - T_MIN || dist > bestD + 1e-9 || !between(c, a, b, t[0])) {
                        continue;
                    }
                    double len = ColorUtil.dist(endLab(km, bgLab, a), endOff(a), endLab(km, bgLab, b), endOff(b));
                    if (dist < bestD - 1e-9 || len > bestLen) {
                        bestD = dist;
                        bestLen = len;
                        out[0] = a;
                        out[1] = b;
                        found = true;
                    }
                }
            }
            return found;
        }

        /** Grenzt c genug an die a-Seite und an die b-Seite der Strecke (tc = Lage von c)? */
        private boolean between(int c, int a, int b, double tc) {
            double[] la = endLab(km, bgLab, a);
            double[] lb = endLab(km, bgLab, b);
            double[] t = new double[1];
            long total = 0;
            long sideA = 0;
            long sideB = 0;
            for (int e = BG; e < k; e++) {
                long cnt = contact[(c + 1) * (k + 1) + e + 1];
                if (e == c || cnt == 0) {
                    continue;
                }
                total += cnt;
                if (e == a) {
                    sideA += cnt;
                } else if (e == b) {
                    sideB += cnt;
                } else if ((e != BG || bgLab != null)
                        && ColorUtil.segDist(endLab(km, bgLab, e), endOff(e), la, endOff(a), lb, endOff(b), t)
                        <= RAMP) {
                    if (t[0] < tc) {
                        sideA += cnt;
                    } else {
                        sideB += cnt;
                    }
                }
            }
            return sideA >= BETWEEN * total && sideB >= BETWEEN * total;
        }
    }

    /**
     * Garnfarbe je Beschriftung: Mittel der Pixel nahe am Lab-Median der Beschriftung. Ein
     * einfaches Mittel würde von der Kantenglättung aufgehellt — schwarze Striche kämen als
     * Grau heraus.
     */
    private static int[] palette(int[] argb, int[] labels, int count) {
        int[][] hist = new int[count][ColorUtil.BINS];
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] >= 0) {
                hist[labels[i]][ColorUtil.bin(argb[i])]++;
            }
        }
        boolean[][] near = new boolean[count][];
        for (int l = 0; l < count; l++) {
            double[] med = Tones.median(hist[l]);
            near[l] = new boolean[ColorUtil.BINS];
            for (int bin = 0; bin < ColorUtil.BINS; bin++) {
                near[l][bin] = med != null && hist[l][bin] > 0 && ColorUtil.binDist(bin, med) <= Tones.SAME_INK;
            }
        }
        // Je Beschriftung zwei Summen (R, G, B, Anzahl): Kernpixel und alle; ohne Kernpixel alle.
        long[] sum = new long[8 * count];
        for (int i = 0; i < labels.length; i++) {
            int l = labels[i];
            if (l >= 0) {
                int c = argb[i];
                int o = near[l][ColorUtil.bin(c)] ? 8 * l : 8 * l + 4;
                sum[o] += (c >> 16) & 0xFF;
                sum[o + 1] += (c >> 8) & 0xFF;
                sum[o + 2] += c & 0xFF;
                sum[o + 3]++;
            }
        }
        int[] rgb = new int[count];
        for (int l = 0; l < count; l++) {
            int o = 8 * l;
            if (sum[o + 3] == 0) {
                for (int q = 0; q < 4; q++) {
                    sum[o + q] = sum[o + 4 + q];
                }
            }
            long cnt = sum[o + 3];
            if (cnt > 0) {
                rgb[l] = (int) ((sum[o] / cnt) << 16 | (sum[o + 1] / cnt) << 8 | (sum[o + 2] / cnt));
            }
        }
        return rgb;
    }
}
