package stick.raster;

import java.util.Arrays;

/**
 * Topologieerhaltende Verdünnung einer Maske auf ein 1 px breites, 8-zusammenhängendes
 * Skelett.
 *
 * <p>Guo–Hall (Variante A1, zwei parallele Teilschritte) über Nachschlagetabellen;
 * bearbeitet werden nur Randpixel, deren Liste mit jedem Abtrag nachwächst — dicke
 * Flächen kosten so Fläche statt Fläche × Iterationen. Guo–Hall lässt an
 * Treppenstufen Eckpixel stehen, die Linienpixeln drei Nachbarn geben und damit
 * Scheinverzweigungen erzeugen würden; ein sequenzieller Nachlauf entfernt sie.</p>
 *
 * <p>Zusicherungen: Das Skelett liegt in der Maske, jede 8er-Komponente der Maske
 * behält mindestens ein Pixel, Löcher (4er-Komponenten des Hintergrunds) bleiben
 * erhalten, Endpunkte werden nicht abgetragen.</p>
 */
public final class Skeleton {

    /** Nachbarbits: N, NO, O, SO, S, SW, W, NW (Guo–Hall p2..p9). */
    private static final boolean[][] GUO_HALL = new boolean[2][256];
    /** Pixel ist 8-einfach: Entfernen ändert weder Komponenten noch Löcher. */
    private static final boolean[] SIMPLE = new boolean[256];

    static {
        for (int c = 0; c < 256; c++) {
            int p2 = c & 1;
            int p3 = c >> 1 & 1;
            int p4 = c >> 2 & 1;
            int p5 = c >> 3 & 1;
            int p6 = c >> 4 & 1;
            int p7 = c >> 5 & 1;
            int p8 = c >> 6 & 1;
            int p9 = c >> 7 & 1;
            int cross = ((1 - p2) & (p3 | p4)) + ((1 - p4) & (p5 | p6))
                    + ((1 - p6) & (p7 | p8)) + ((1 - p8) & (p9 | p2));
            int n1 = (p9 | p2) + (p3 | p4) + (p5 | p6) + (p7 | p8);
            int n2 = (p2 | p3) + (p4 | p5) + (p6 | p7) + (p8 | p9);
            int n = Math.min(n1, n2);
            boolean base = cross == 1 && n >= 2 && n <= 3;
            GUO_HALL[0][c] = base && ((p6 | p7 | (1 - p9)) & p8) == 0;
            GUO_HALL[1][c] = base && ((p2 | p3 | (1 - p5)) & p4) == 0;
            // Yokoi-Zusammenhangszahl für 8er-Vordergrund: genau ein Übergang.
            int[] x = {p4, p3, p2, p9, p8, p7, p6, p5};
            int yokoi = 0;
            for (int k = 0; k < 8; k += 2) {
                int a = 1 - x[k];
                yokoi += a - a * (1 - x[(k + 1) % 8]) * (1 - x[(k + 2) % 8]);
            }
            SIMPLE[c] = yokoi == 1;
        }
    }

    private Skeleton() {
    }

    /** Skelett der Maske (neues Feld); das Bildäußere zählt als Hintergrund. */
    public static boolean[] thin(boolean[] mask, int w, int h) {
        if (mask.length != w * h) {
            throw new IllegalArgumentException("Maske " + mask.length + " passt nicht zu " + w + "×" + h);
        }
        int pw = w + 2;
        byte[] img = new byte[pw * (h + 2)];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                if (mask[j * w + i]) {
                    img[(j + 1) * pw + i + 1] = 1;
                }
            }
        }
        int[] off = {-pw, -pw + 1, 1, pw + 1, pw, pw - 1, -1, -pw - 1};
        guoHall(img, pw, off);
        removeStairs(img, setPixels(img), off);
        boolean[] out = new boolean[w * h];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                out[j * w + i] = img[(j + 1) * pw + i + 1] != 0;
            }
        }
        return out;
    }

    private static int code(byte[] img, int q, int[] off) {
        int c = 0;
        for (int b = 0; b < 8; b++) {
            c |= img[q + off[b]] << b;
        }
        return c;
    }

    /**
     * Parallele Teilschritte, bis zwei in Folge nichts mehr abtragen. Nur Pixel mit
     * einem Hintergrundnachbarn können fallen (sonst ist die Übergangszahl 0), nur
     * sie stehen in der Kandidatenliste. Wer beide Teilschritte bei unveränderter
     * Nachbarschaft übersteht, fällt auch später nicht und verlässt die Liste, bis
     * ein Nachbar fällt — sonst würden fertige Skelettstücke bis zum Schluss in
     * jeder Runde neu geprüft.
     */
    private static void guoHall(byte[] img, int pw, int[] off) {
        // 0 = nicht in der Liste, sonst 1 + Zahl der seit der letzten Änderung überstandenen Teilschritte.
        byte[] age = new byte[img.length];
        int[] cand = new int[1024];
        int n = 0;
        for (int q = pw; q < img.length - pw; q++) {
            if (img[q] != 0 && code(img, q, off) != 255) {
                cand = push(cand, n++, q);
                age[q] = 1;
            }
        }
        int[] del = new int[1024];
        for (int step = 0, idle = 0; idle < 2; step ^= 1) {
            boolean[] rule = GUO_HALL[step];
            int nd = 0;
            for (int k = 0; k < n; k++) {
                int q = cand[k];
                if (rule[code(img, q, off)]) {
                    del = push(del, nd++, q);
                }
            }
            for (int k = 0; k < nd; k++) {
                img[del[k]] = 0;
            }
            int m = 0;
            for (int k = 0; k < n; k++) {
                int q = cand[k];
                if (img[q] != 0 && age[q] < 2) {
                    age[q]++;
                    cand[m++] = q;
                } else {
                    age[q] = 0;
                }
            }
            n = m;
            for (int k = 0; k < nd; k++) {
                for (int d : off) {
                    int q = del[k] + d;
                    if (img[q] != 0) {
                        if (age[q] == 0) {
                            cand = push(cand, n++, q);
                        }
                        age[q] = 1;
                    }
                }
            }
            idle = nd == 0 ? idle + 1 : 0;
        }
    }

    /** Indizes aller gesetzten Pixel, aufsteigend. */
    private static int[] setPixels(byte[] img) {
        int n = 0;
        for (byte b : img) {
            n += b;
        }
        int[] px = new int[n];
        for (int q = 0, k = 0; k < n; q++) {
            if (img[q] != 0) {
                px[k++] = q;
            }
        }
        return px;
    }

    /**
     * Entfernt überflüssige Pixel, deren Nachbarn sich auch ohne sie berühren:
     * Treppenecken (genau zwei 4er-Nachbarn, rechtwinklig — die berühren sich
     * diagonal), Nasen (genau zwei Nachbarn, die aneinanderstoßen; Guo–Hall hält
     * sie für Endpunkte) und einfache Pixel in 2×2-Blöcken (bleiben an kleinen
     * Löchern stehen). Alle ergäben sonst Scheinverzweigungen oder Mini-Schleifen
     * im {@link SkelGraph}. Sequenziell mit Neuprüfung, damit die Topologie sicher
     * bleibt; ein 2×2-Block bleibt nur, wo jedes seiner Pixel für den Zusammenhang
     * nötig ist (etwa zwei sich kreuzende Diagonalen).
     */
    private static void removeStairs(byte[] img, int[] pixels, int[] off) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int q : pixels) {
                if (img[q] == 0) {
                    continue;
                }
                int c = code(img, q, off);
                if (SIMPLE[c] && (Integer.bitCount(c) == 2 || isStairCorner(c) || inBlock(c))) {
                    img[q] = 0;
                    changed = true;
                }
            }
        }
    }

    private static boolean isStairCorner(int c) {
        int n = c & 1;
        int e = c >> 2 & 1;
        int s = c >> 4 & 1;
        int w = c >> 6 & 1;
        return n + e + s + w == 2 && n != s;
    }

    /** Bildet das Pixel mit drei Nachbarn ein volles 2×2-Quadrat (Bits N, NO, O … NW)? */
    private static boolean inBlock(int c) {
        return (c & 0x07) == 0x07 || (c & 0x1C) == 0x1C || (c & 0x70) == 0x70 || (c & 0xC1) == 0xC1;
    }

    private static int[] push(int[] a, int n, int value) {
        if (n == a.length) {
            a = Arrays.copyOf(a, n * 2);
        }
        a[n] = value;
        return a;
    }
}
