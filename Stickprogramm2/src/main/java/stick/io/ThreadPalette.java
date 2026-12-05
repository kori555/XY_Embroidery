package stick.io;

import java.util.Arrays;
import stick.plan.Plan;

/**
 * Die festen Garnpaletten von PEC (Brother) und JEF (Janome) und die
 * Farbzuordnung, wie pyembroidery sie rechnet ({@code EmbThread.py}).
 *
 * <p>Index 0 ist in beiden Tabellen unbelegt (in JEF bedeutet 0 „Stopp“).
 * Farbabstand ist die „red mean“-Näherung von pyembroidery; bei Gleichstand
 * gewinnt wie dort der spätere Eintrag.</p>
 */
final class ThreadPalette {

    /** PEC-Garne 1–64 als 0xRRGGBB (EmbThreadPec.get_thread_set). */
    static final int[] PEC = {
            -1,
            0x0E1F7C, 0x0A55A3, 0x008777, 0x4B6BAF, 0xED171F, 0xD15C00, 0x913697, 0xE49ACB,
            0x915FAC, 0x9ED67D, 0xE8A900, 0xFEBA35, 0xFFFF00, 0x70BC1F, 0xBA9800, 0xA8A8A8,
            0x7D6F00, 0xFFFFB3, 0x4F5556, 0x000000, 0x0B3D91, 0x770176, 0x293133, 0x2A1301,
            0xF64A8A, 0xB27624, 0xFCBBC5, 0xFE370F, 0xF0F0F0, 0x6A1C8A, 0xA8DDC4, 0x2584BB,
            0xFEB343, 0xFFF36B, 0xD0A660, 0xD15400, 0x66BA49, 0x134A46, 0x878787, 0xD8CCC6,
            0x435607, 0xFDD9DE, 0xF993BC, 0x003822, 0xB2AFD4, 0x686AB0, 0xEFE3B9, 0xF73866,
            0xB54B64, 0x132B1A, 0xC70156, 0xFE9E32, 0xA8DEEB, 0x00673E, 0x4E2990, 0x2F7E20,
            0xFFCCCC, 0xFFD911, 0x095BA6, 0xF0F970, 0xE3F35B, 0xFF9900, 0xFFF08D, 0xFFC8C8};

    /** JEF-Garne 1–78 als 0xRRGGBB (EmbThreadJef.get_thread_set). */
    static final int[] JEF = {
            -1,
            0x000000, 0xFFFFFF, 0xFFFF17, 0xFF6600, 0x2F5933, 0x237336, 0x65C2C8, 0xAB5A96,
            0xF669A0, 0xFF0000, 0xB1704E, 0x0B2F84, 0xE4C35D, 0x481A05, 0xAC9CC7, 0xFCF294,
            0xF999B7, 0xFAB381, 0xC9A480, 0x970533, 0xA0B8CC, 0x7FC21C, 0xE5E5E5, 0x889B9B,
            0x98D6BD, 0xB2E1E3, 0x368BA0, 0x4F83AB, 0x386A91, 0x071650, 0xF999A2, 0xF9676B,
            0xE3311F, 0xE2A188, 0xB59474, 0xE4CF99, 0xFFCB00, 0xE1ADD4, 0xC3007E, 0x80004B,
            0x540571, 0xB10525, 0xCAE0C0, 0x899856, 0x5C941A, 0x003114, 0x5DAE94, 0x4CBF8F,
            0x007772, 0x595B61, 0xFFFFF2, 0xB15818, 0xCB8A07, 0x986C80, 0x98692D, 0x4D3419,
            0x4C330B, 0x33200A, 0x523A97, 0x0D217E, 0x1E77AC, 0xB2DD53, 0xF33689, 0xDE649E,
            0x984161, 0x4C5612, 0x4C881F, 0xE4DE79, 0xCB8A1A, 0xCBA21C, 0xFF9805, 0xFCB257,
            0xFFE505, 0xF0331F, 0x1A842D, 0x386CAE, 0xE3C4B4, 0xE3AC81};

    private ThreadPalette() {
    }

    /** Farbabstand nach pyembroidery {@code color_distance_red_mean} (Python-Rundung: halbe zur geraden Zahl). */
    static int distance(int rgb1, int rgb2) {
        int r1 = (rgb1 >> 16) & 0xFF;
        int g1 = (rgb1 >> 8) & 0xFF;
        int b1 = rgb1 & 0xFF;
        int r2 = (rgb2 >> 16) & 0xFF;
        int g2 = (rgb2 >> 8) & 0xFF;
        int b2 = rgb2 & 0xFF;
        int redMean = (int) Math.rint((r1 + r2) / 2.0);
        int r = r1 - r2;
        int g = g1 - g2;
        int b = b1 - b2;
        return (((512 + redMean) * r * r) >> 8) + 4 * g * g + (((767 - redMean) * b * b) >> 8);
    }

    /** Index des nächsten freien Eintrags ({@code -1} = unbelegt); −1, wenn keiner frei ist. */
    static int nearest(int rgb, int[] palette) {
        int best = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            if (palette[i] < 0) {
                continue;
            }
            int d = distance(rgb, palette[i]);
            if (d <= bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    /**
     * Palettenindex je Farbblock, jede Garnfarbe auf einen eigenen Eintrag
     * (pyembroidery {@code build_unique_palette}): So bleiben zwei ähnliche Garne
     * an der Maschine unterscheidbar. Danach bekommt jeder Block den Eintrag, dessen
     * <em>zugeteiltes Garn</em> ihm am nächsten ist — bei mehr Farben als Einträgen
     * teilen sich ähnliche Garne einen.
     *
     * <p>Abweichung: pyembroidery verteilt in der zufälligen Reihenfolge einer
     * Python-Menge; hier wählt immer die Farbe zuerst, die ihrem freien Eintrag am
     * nächsten liegt (bei Gleichstand die früher gestickte). So bekommt Schwarz den
     * schwarzen Eintrag, auch wenn vorher schon ein Fast-Schwarz gestickt wird.</p>
     */
    static int[] unique(int[] blockRgb, int[] palette) {
        int[] colors = Arrays.stream(blockRgb).distinct().toArray();
        boolean[] done = new boolean[colors.length];
        int[] free = palette.clone();
        int[] chart = new int[palette.length];
        Arrays.fill(chart, -1);
        for (int round = 0; round < colors.length; round++) {
            int bestColor = -1;
            int bestIdx = -1;
            int bestDist = Integer.MAX_VALUE;
            for (int k = 0; k < colors.length; k++) {
                int idx = done[k] ? -1 : nearest(colors[k], free);
                if (idx >= 0 && distance(colors[k], free[idx]) < bestDist) {
                    bestDist = distance(colors[k], free[idx]);
                    bestColor = k;
                    bestIdx = idx;
                }
            }
            if (bestColor < 0) {
                break;
            }
            done[bestColor] = true;
            free[bestIdx] = -1;
            chart[bestIdx] = colors[bestColor];
        }
        int[] out = new int[blockRgb.length];
        for (int i = 0; i < blockRgb.length; i++) {
            out[i] = nearest(blockRgb[i], chart);
        }
        return out;
    }

    /** Palettenindex je Farbblock: einfach der nächste Eintrag (pyembroidery {@code find_nearest_color_index}). */
    static int[] plain(int[] blockRgb, int[] palette) {
        int[] out = new int[blockRgb.length];
        for (int i = 0; i < blockRgb.length; i++) {
            out[i] = nearest(blockRgb[i], palette);
        }
        return out;
    }

    /**
     * Palettenindex je Farbblock ohne direkte Wiederholung (pyembroidery-JEF-Schreiber):
     * fällt ein anderes Garn auf denselben Eintrag wie der Block davor, bekommt es den
     * zweitnächsten.
     */
    static int[] nonRepeating(int[] blockRgb, int[] palette) {
        int[] out = new int[blockRgb.length];
        int[] work = palette.clone();
        for (int i = 0; i < blockRgb.length; i++) {
            int idx = nearest(blockRgb[i], work);
            if (i > 0 && idx == out[i - 1] && blockRgb[i] != blockRgb[i - 1]) {
                work[idx] = -1;
                idx = nearest(blockRgb[i], work);
                work[out[i - 1]] = palette[out[i - 1]];
            }
            out[i] = idx;
        }
        return out;
    }

    /** Garnfarbe je Farbblock; fehlende Einträge werden schwarz (pyembroidery füllt zufällig). */
    static int[] blockColors(Plan plan, int blocks) {
        int[] rgb = new int[blocks];
        for (int i = 0; i < blocks; i++) {
            rgb[i] = i < plan.threads.size() ? plan.threads.get(i).rgb : 0x000000;
        }
        return rgb;
    }
}
