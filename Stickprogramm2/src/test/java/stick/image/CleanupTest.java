package stick.image;

import stick.testkit.Check;
import stick.util.Cancel;

import java.util.Arrays;
import java.util.SplittableRandom;

public class CleanupTest {

    /** 10 px/mm: 0,8 mm² = 80 px, 0,3 mm = 3 px. */
    private static final double PPM = 10;

    private static int[] fill(int w, int h, int v) {
        int[] a = new int[w * h];
        Arrays.fill(a, v);
        return a;
    }

    private static void rect(int[] a, int w, int x0, int y0, int x1, int y1, int v) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                a[y * w + x] = v;
            }
        }
    }

    private static Cleanup.Stats clean(int[] a, int w, int h) {
        return Cleanup.run(a, w, h, PPM, 0.8, 0.3, Cancel.NEVER);
    }

    public void testSpeckMergesIntoSurroundingColor() {
        int w = 60;
        int[] a = fill(w, 60, 0);
        rect(a, w, 20, 20, 23, 23, 1);
        Cleanup.Stats st = clean(a, w, 60);
        Check.equal(1, st.specks, "ein Fleck");
        Check.equal(0, st.specksToBackground, "nicht zum Hintergrund");
        Check.isTrue(Arrays.stream(a).allMatch(v -> v == 0), "alles Farbe 0");
        Check.equal(9, st.changedPixels, "geänderte Pixel");
    }

    public void testSpeckOnBackgroundBecomesBackground() {
        int w = 60;
        int[] a = fill(w, 60, -1);
        rect(a, w, 10, 10, 50, 50, 0);
        rect(a, w, 2, 2, 5, 5, 1);
        Cleanup.Stats st = clean(a, w, 60);
        Check.equal(1, st.specksToBackground, "Fleck wird Hintergrund");
        Check.equal(-1, a[3 * w + 3], "Fleckpixel");
        Check.equal(0, a[30 * w + 30], "Fläche bleibt");
    }

    /** Ein Pixel breiter Saum zwischen zwei Farben geht an eine Nachbarfarbe, nie an den Hintergrund. */
    public void testSeamBetweenColorsMerged() {
        int w = 80;
        int h = 160;
        int[] a = fill(w, h, -1);
        rect(a, w, 5, 5, 40, 155, 0);
        rect(a, w, 41, 5, 75, 155, 1);
        rect(a, w, 40, 5, 41, 155, 2);
        Cleanup.Stats st = clean(a, w, h);
        Check.equal(1, st.seams, "ein Saum (150 px, also kein Fleck)");
        Check.equal(0, st.specks, "kein Fleck");
        for (int y = 5; y < 155; y++) {
            int v = a[y * w + 40];
            Check.isTrue(v == 0 || v == 1, "Saumpixel an eine Farbe: " + v);
        }
    }

    /** Ein dünner Strich auf Hintergrund ist Strichzeichnung und bleibt. */
    public void testThinLineOnBackgroundKept() {
        int w = 200;
        int[] a = fill(w, 20, -1);
        rect(a, w, 10, 10, 190, 11, 0);
        Cleanup.Stats st = clean(a, w, 20);
        Check.equal(0, st.changedPixels, "nichts geändert");
        Check.equal(0, a[10 * w + 100], "Strich bleibt");
    }

    public void testSmallHoleFilledLargeHoleKept() {
        int w = 100;
        int[] a = fill(w, 100, -1);
        rect(a, w, 5, 5, 95, 95, 0);
        rect(a, w, 10, 10, 14, 14, -1);
        rect(a, w, 40, 40, 60, 60, -1);
        Cleanup.Stats st = clean(a, w, 100);
        Check.equal(1, st.holes, "ein Loch gefüllt");
        Check.equal(0, a[12 * w + 12], "kleines Loch");
        Check.equal(-1, a[50 * w + 50], "großes Loch bleibt");
        Check.equal(-1, a[0], "Rand bleibt Hintergrund");
    }

    /** Hintergrund am Bildrand wird nie gefüllt, auch wenn er klein ist. */
    public void testBorderBackgroundNeverFilled() {
        int w = 50;
        int[] a = fill(w, 50, 0);
        rect(a, w, 0, 0, 3, 3, -1);
        Cleanup.Stats st = clean(a, w, 50);
        Check.equal(0, st.holes, "Randecke ist kein Loch");
        Check.equal(-1, a[w + 1], "Ecke bleibt");
    }

    /** Zwei aneinanderhängende Flecken in einer Fläche verschwinden beide in ihr. */
    public void testChainedSpecks() {
        int w = 60;
        int[] a = fill(w, 60, 0);
        rect(a, w, 20, 20, 24, 24, 1);
        rect(a, w, 24, 20, 30, 24, 2);
        clean(a, w, 60);
        Check.isTrue(Arrays.stream(a).allMatch(v -> v == 0), "alles Farbe 0");
    }

    /**
     * Invariante: Keine Lücken. Ein Pixel mit Farbe verliert sie nur, wenn es zu einem Fleck
     * unter der Mindestfläche gehörte; Farbpixel bleiben Farbpixel, Hintergrund wird nur in
     * kleinen Löchern Farbe.
     */
    public void testNoGapsOnNoisyLabels() {
        int w = 300;
        int h = 200;
        int[] a = noisy(w, h, 7);
        int[] before = a.clone();
        Components cc = Components.of(before, w, h);
        clean(a, w, h);
        for (int p = 0; p < a.length; p++) {
            if (before[p] >= 0 && a[p] < 0) {
                Check.isTrue(cc.area[cc.id[p]] < 80, "nur kleine Flecken werden Hintergrund");
            }
            if (before[p] < 0 && a[p] >= 0) {
                int c = cc.id[p];
                Check.isTrue(!cc.border[c] && cc.area[c] < 80, "nur kleine Löcher werden gefüllt");
            }
        }
        int[] again = noisy(w, h, 7);
        clean(again, w, h);
        Check.isTrue(Arrays.equals(a, again), "deterministisch");
    }

    /** Zufällige Rechteckflecken in vier Farben auf Hintergrund (fester Keim). */
    private static int[] noisy(int w, int h, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        int[] a = fill(w, h, -1);
        for (int i = 0; i < 400; i++) {
            int x = r.nextInt(w - 1);
            int y = r.nextInt(h - 1);
            int x1 = Math.min(w, x + 1 + r.nextInt(i < 40 ? 60 : 6));
            int y1 = Math.min(h, y + 1 + r.nextInt(i < 40 ? 60 : 6));
            rect(a, w, x, y, x1, y1, r.nextInt(5) - 1);
        }
        return a;
    }

    public void testEmptyAndFull() {
        int[] a = fill(10, 10, -1);
        Check.equal(0, clean(a, 10, 10).changedPixels, "leer");
        int[] b = fill(10, 10, 3);
        Check.equal(0, clean(b, 10, 10).changedPixels, "eine Farbe ohne Nachbarn bleibt");
    }
}
