package stick.image;

import stick.util.Cancel;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/**
 * Überträgt Beschriftungen und das Vorschaubild vom Originalausschnitt auf das Arbeitsraster.
 *
 * <p>Die Farbzerlegung läuft in Originalauflösung; skaliert wird danach die
 * <b>Beschriftung</b>, nicht die Farben. Farben bilinear zu vergrößern hieße, die
 * Kantenglättungsrampen um den Vergrößerungsfaktor zu verbreitern — genau daraus entstanden
 * früher die Säume.</p>
 */
final class Resample {

    /**
     * Beim Verkleinern zählt der Hintergrund nur mit diesem Gewicht: Ein Strich, der einen
     * Arbeitspixel zu gut 40 % bedeckt, bleibt erhalten — dünne Linien reißen sonst ab.
     */
    static final double BG_WEIGHT = 0.75;

    private Resample() {
    }

    /**
     * Beschriftung {@code src} (sw × sh, −1 = frei, Werte 0 … k−1) auf gw × gh übertragen.
     * Vergrößern: bilinear gewichtete Mehrheit der vier nächsten Pixel — ergibt glatte statt
     * treppiger Schrägen. Verkleinern: flächengewichtete Mehrheit.
     *
     * @param pl {sx, sy, ox, oy} wie in {@link Prepare#placement}
     */
    static int[] labels(int[] src, int sw, int sh, int k, int gw, int gh, double[] pl, Cancel cancel) {
        return pl[0] >= 1 && pl[1] >= 1
                ? bilinearVote(src, sw, sh, gw, gh, pl, cancel)
                : areaVote(src, sw, sh, k, gw, gh, pl, cancel);
    }

    private static int[] bilinearVote(int[] src, int sw, int sh, int gw, int gh, double[] pl, Cancel cancel) {
        int[] c0 = new int[gw];
        int[] c1 = new int[gw];
        float[] cf = new float[gw];
        axis(gw, sw, pl[0], pl[2], c0, c1, cf);
        int[] r0 = new int[gh];
        int[] r1 = new int[gh];
        float[] rf = new float[gh];
        axis(gh, sh, pl[1], pl[3], r0, r1, rf);
        int[] out = new int[gw * gh];
        int[] lab = new int[4];
        float[] wt = new float[4];
        for (int j = 0; j < gh; j++) {
            if ((j & 63) == 0) {
                cancel.check();
            }
            int row = j * gw;
            if (r0[j] < 0) {
                java.util.Arrays.fill(out, row, row + gw, -1);
                continue;
            }
            int a = r0[j] * sw;
            int b = r1[j] * sw;
            float fy = rf[j];
            for (int i = 0; i < gw; i++) {
                if (c0[i] < 0) {
                    out[row + i] = -1;
                    continue;
                }
                lab[0] = src[a + c0[i]];
                lab[1] = src[a + c1[i]];
                lab[2] = src[b + c0[i]];
                lab[3] = src[b + c1[i]];
                if (lab[0] == lab[1] && lab[0] == lab[2] && lab[0] == lab[3]) {
                    out[row + i] = lab[0];
                    continue;
                }
                float fx = cf[i];
                wt[0] = (1 - fx) * (1 - fy);
                wt[1] = fx * (1 - fy);
                wt[2] = (1 - fx) * fy;
                wt[3] = fx * fy;
                out[row + i] = vote4(lab, wt);
            }
        }
        return out;
    }

    /** Größtes Gesamtgewicht; bei Gleichstand gewinnt eine Farbe vor dem Hintergrund, dann die kleinere Nummer. */
    private static int vote4(int[] lab, float[] wt) {
        int best = -2;
        float bw = -1;
        for (int q = 0; q < 4; q++) {
            int l = lab[q];
            float sum = 0;
            for (int r = 0; r < 4; r++) {
                if (lab[r] == l) {
                    sum += wt[r];
                }
            }
            if (sum > bw || (sum == bw && better(l, best))) {
                bw = sum;
                best = l;
            }
        }
        return best;
    }

    private static boolean better(int l, int than) {
        return than == -1 ? l >= 0 : l >= 0 && l < than;
    }

    /**
     * Abbildung einer Achse für die bilineare Abstimmung: Nachbarn c0/c1 und Gewicht des
     * zweiten; c0 = −1 für Arbeitspixel außerhalb des Motivs (Rand beim Einpassen).
     */
    private static void axis(int n, int srcN, double scale, double offset, int[] c0, int[] c1, float[] f) {
        for (int i = 0; i < n; i++) {
            double u = (i + 0.5 - offset) / scale;
            if (u < 0 || u >= srcN) {
                c0[i] = -1;
                continue;
            }
            double uc = u - 0.5;
            int a = (int) Math.floor(uc);
            double fr = uc - a;
            if (a < 0) {
                a = 0;
                fr = 0;
            }
            if (a >= srcN - 1) {
                a = srcN - 1;
                fr = 0;
            }
            c0[i] = a;
            c1[i] = Math.min(a + 1, srcN - 1);
            f[i] = (float) fr;
        }
    }

    private static int[] areaVote(int[] src, int sw, int sh, int k, int gw, int gh, double[] pl, Cancel cancel) {
        int[] cs = new int[gw];
        int[] ce = new int[gw];
        float[] cw0 = new float[gw];
        float[] cw1 = new float[gw];
        spans(gw, sw, pl[0], pl[2], cs, ce, cw0, cw1);
        int[] rs = new int[gh];
        int[] re = new int[gh];
        float[] rw0 = new float[gh];
        float[] rw1 = new float[gh];
        spans(gh, sh, pl[1], pl[3], rs, re, rw0, rw1);
        int[] out = new int[gw * gh];
        float[] acc = new float[k + 1];
        for (int j = 0; j < gh; j++) {
            if ((j & 63) == 0) {
                cancel.check();
            }
            for (int i = 0; i < gw; i++) {
                if (rs[j] > re[j] || cs[i] > ce[i]) {
                    out[j * gw + i] = -1;
                    continue;
                }
                java.util.Arrays.fill(acc, 0);
                for (int y = rs[j]; y <= re[j]; y++) {
                    float wy = y == rs[j] ? rw0[j] : y == re[j] ? rw1[j] : 1;
                    int base = y * sw;
                    for (int x = cs[i]; x <= ce[i]; x++) {
                        float wx = x == cs[i] ? cw0[i] : x == ce[i] ? cw1[i] : 1;
                        acc[src[base + x] + 1] += wx * wy;
                    }
                }
                acc[0] *= (float) BG_WEIGHT;
                int best = 0;
                for (int l = 1; l <= k; l++) {
                    if (acc[l] > acc[best] || (best == 0 && acc[l] == acc[0] && acc[l] > 0)) {
                        best = l;
                    }
                }
                out[j * gw + i] = best - 1;
            }
        }
        return out;
    }

    /**
     * Quellbereich je Arbeitspixel beim Verkleinern: erstes/letztes Quellpixel und deren
     * Anteile (Überdeckungslänge). Leerer Bereich (s &gt; e) außerhalb des Motivs.
     */
    private static void spans(int n, int srcN, double scale, double offset, int[] s, int[] e, float[] w0, float[] w1) {
        for (int i = 0; i < n; i++) {
            double a = Math.max(0, (i - offset) / scale);
            double b = Math.min(srcN, (i + 1 - offset) / scale);
            if (b <= a) {
                s[i] = 1;
                e[i] = 0;
                continue;
            }
            int first = (int) Math.floor(a);
            int last = Math.min(srcN - 1, (int) Math.ceil(b) - 1);
            s[i] = first;
            e[i] = last;
            if (first == last) {
                w0[i] = (float) (b - a);
                w1[i] = w0[i];
            } else {
                w0[i] = (float) (first + 1 - a);
                w1[i] = (float) (b - last);
            }
        }
    }

    // ------------------------------------------------------------------ Vorschau

    /**
     * Das Original im Arbeitsraster, als Unterlage der Vorschau. Starkes Verkleinern läuft
     * über schrittweises Halbieren (mittelt feine Linien ein, statt sie zu überspringen),
     * gerechnet mit vormultipliziertem Alpha gegen dunkle Säume an freigestellten Kanten.
     */
    static BufferedImage preview(BufferedImage crop, int gw, int gh, double[] pl) {
        BufferedImage cur = convert(crop, BufferedImage.TYPE_INT_ARGB_PRE);
        int rw = crop.getWidth();
        int rh = crop.getHeight();
        while (pl[0] * rw / cur.getWidth() < 0.5 && pl[1] * rh / cur.getHeight() < 0.5
                && cur.getWidth() > 1 && cur.getHeight() > 1) {
            cur = draw(cur, cur.getWidth() / 2, cur.getHeight() / 2,
                    AffineTransform.getScaleInstance(0.5 * (cur.getWidth() / 2 * 2) / cur.getWidth(),
                            0.5 * (cur.getHeight() / 2 * 2) / cur.getHeight()));
        }
        AffineTransform t = new AffineTransform(pl[0] * rw / cur.getWidth(), 0, 0, pl[1] * rh / cur.getHeight(),
                pl[2], pl[3]);
        return convert(draw(cur, gw, gh, t), BufferedImage.TYPE_INT_ARGB);
    }

    private static BufferedImage draw(BufferedImage src, int w, int h, AffineTransform t) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, t, null);
        g.dispose();
        return out;
    }

    private static BufferedImage convert(BufferedImage src, int type) {
        if (src.getType() == type) {
            return src;
        }
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), type);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }
}
