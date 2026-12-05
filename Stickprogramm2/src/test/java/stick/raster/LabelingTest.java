package stick.raster;

import stick.testkit.Check;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.SplittableRandom;

public class LabelingTest {

    private static boolean[] parse(String... rows) {
        int w = rows[0].length();
        boolean[] m = new boolean[w * rows.length];
        for (int j = 0; j < rows.length; j++) {
            for (int i = 0; i < w; i++) {
                m[j * w + i] = rows[j].charAt(i) == '#';
            }
        }
        return m;
    }

    public void testFourVersusEight() {
        boolean[] m = parse(
                "#.#.",
                ".#..",
                "#..#",
                "..##");
        Check.equal(5, Labeling.of(m, 4, 4, false).count, "4er");
        Check.equal(2, Labeling.of(m, 4, 4, true).count, "8er");
    }

    public void testCheckerboard() {
        boolean[] m = new boolean[6 * 6];
        for (int p = 0; p < m.length; p++) {
            m[p] = (p % 6 + p / 6) % 2 == 0;
        }
        Check.equal(18, Labeling.of(m, 6, 6, false).count, "4er einzeln");
        Check.equal(1, Labeling.of(m, 6, 6, true).count, "8er alles eins");
    }

    public void testAreasAndBoxes() {
        boolean[] m = parse(
                "##....",
                "##..#.",
                "....##");
        Labeling l = Labeling.of(m, 6, 3, true);
        Check.equal(2, l.count, "Anzahl");
        Check.equal(4, l.area[0], "Fläche 0");
        Check.equal(3, l.area[1], "Fläche 1");
        Check.equal(4, l.minX[1], "minX");
        Check.equal(1, l.minY[1], "minY");
        Check.equal(5, l.maxX[1], "maxX");
        Check.equal(2, l.maxY[1], "maxY");
        Check.equal(10, l.first[1], "erstes Pixel");
        Check.equal(-1, l.labels[2], "Hintergrund");
    }

    public void testEmptyAndFull() {
        Check.equal(0, Labeling.of(new boolean[12], 4, 3, true).count, "leer");
        boolean[] full = new boolean[12];
        Arrays.fill(full, true);
        Check.equal(1, Labeling.of(full, 4, 3, false).count, "voll");
    }

    /** Referenz: Flutfüllung in Rasterreihenfolge, gleiche Nummerierung wie verlangt. */
    private static int[] bfs(int[] cls, int w, int h, boolean eight, boolean skipNegative) {
        int[] lab = new int[w * h];
        Arrays.fill(lab, -1);
        int next = 0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int s = 0; s < lab.length; s++) {
            if (lab[s] >= 0 || (skipNegative && cls[s] < 0)) {
                continue;
            }
            lab[s] = next;
            q.add(s);
            while (!q.isEmpty()) {
                int p = q.poll();
                int i = p % w;
                int j = p / w;
                for (int dj = -1; dj <= 1; dj++) {
                    for (int di = -1; di <= 1; di++) {
                        if ((di == 0 && dj == 0) || (!eight && di != 0 && dj != 0)) {
                            continue;
                        }
                        int x = i + di;
                        int y = j + dj;
                        if (x < 0 || y < 0 || x >= w || y >= h) {
                            continue;
                        }
                        int n = y * w + x;
                        if (lab[n] < 0 && cls[n] == cls[p]) {
                            lab[n] = next;
                            q.add(n);
                        }
                    }
                }
            }
            next++;
        }
        return lab;
    }

    public void testRandomMasksMatchFloodFill() {
        SplittableRandom r = new SplittableRandom(7);
        for (int t = 0; t < 40; t++) {
            int w = 1 + r.nextInt(30);
            int h = 1 + r.nextInt(30);
            double dens = r.nextDouble();
            boolean[] m = new boolean[w * h];
            int[] cls = new int[w * h];
            for (int p = 0; p < m.length; p++) {
                m[p] = r.nextDouble() < dens;
                cls[p] = m[p] ? 0 : -1;
            }
            for (boolean eight : new boolean[]{false, true}) {
                Labeling l = Labeling.of(m, w, h, eight);
                int[] want = bfs(cls, w, h, eight, true);
                Check.isTrue(Arrays.equals(want, l.labels), "Maske " + w + "×" + h + " acht=" + eight);
                int area = 0;
                for (int a : l.area) {
                    area += a;
                }
                int set = 0;
                for (boolean b : m) {
                    set += b ? 1 : 0;
                }
                Check.equal(set, area, "Flächensumme");
            }
        }
    }

    public void testLabelMapsMatchFloodFill() {
        SplittableRandom r = new SplittableRandom(8);
        for (int t = 0; t < 40; t++) {
            int w = 1 + r.nextInt(25);
            int h = 1 + r.nextInt(25);
            int[] map = new int[w * h];
            for (int p = 0; p < map.length; p++) {
                map[p] = r.nextInt(4) - 1;
            }
            for (boolean eight : new boolean[]{false, true}) {
                Labeling l = Labeling.ofLabels(map, w, h, eight);
                Check.isTrue(Arrays.equals(bfs(map, w, h, eight, false), l.labels),
                        "Karte " + w + "×" + h + " acht=" + eight);
                for (int c = 0; c < l.count; c++) {
                    Check.equal(c, l.labels[l.first[c]], "erstes Pixel gehört zur Komponente");
                }
            }
        }
    }
}
