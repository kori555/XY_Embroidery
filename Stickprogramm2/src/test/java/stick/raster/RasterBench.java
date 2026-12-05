package stick.raster;

import stick.geom.Polyline;

import java.util.Locale;
import java.util.SplittableRandom;
import java.util.function.Supplier;

/**
 * Laufzeitmessung der Rasterwerkzeuge bei Arbeitsbildgröße (warme JVM: Aufwärmrunden,
 * dann Median aus mehreren Läufen). Kein Test, damit parallele Testläufe nicht an
 * Zeitgrenzen scheitern; Aufruf über {@code MAIN=stick.raster.RasterBench}.
 */
public final class RasterBench {

    private RasterBench() {
    }

    public static void main(String[] args) {
        int big = 2400;
        boolean[] blobs = blobs(big, big, 7);
        Grid g = new Grid(big, big, 10);
        run("EDT 2400²", 200, () -> Edt.distanceToBackground(blobs, big, big));
        run("Merkmals-EDT 2400²", 0, () -> Edt.nearestBackground(blobs, big, big));
        run("Sdf 2400² (σ 0,7 px)", 400, () -> Sdf.of(blobs, g, 0.7));
        run("Labeling 2400² (8er)", 150, () -> Labeling.of(blobs, big, big, true));
        run("Morph.dilate 2400² r=4", 0, () -> Morph.dilate(blobs, big, big, 4));

        int mid = 1500;
        Grid gm = new Grid(mid, mid, 10);
        FloatField phi = new FloatField(gm);
        for (int j = 0; j < mid; j++) {
            for (int i = 0; i < mid; i++) {
                phi.set(i, j, (float) (0.6 * gm.cx(i) + 0.8 * gm.cy(j)));
            }
        }
        FloatField clip = Sdf.of(blobs(mid, mid, 8), gm, 0.7);
        int[] lines = new int[1];
        run("Mehrniveau-Isolinien 1500², Abstand 4 px", 400, () -> {
            lines[0] = 0;
            MarchingSquares.levels(phi, 0, 0.4, clip, (k, p) -> lines[0]++);
            return lines;
        });
        System.out.println("   (" + lines[0] + " Reihenstücke)");
        run("Umrisse der Blobs 1500²", 0, () -> MarchingSquares.contours(clip, 0));

        boolean[] art = lineArt(mid, mid, 9);
        run("Verdünnung 1500² Strichzeichnung", 500, () -> Skeleton.thin(art, mid, mid));
        boolean[] skel = Skeleton.thin(art, mid, mid);
        float[] edt = Edt.distanceToBackground(art, mid, mid);
        run("SkelGraph 1500²", 0, () -> SkelGraph.build(skel, edt, gm));
        boolean[] filled = blobs(mid, mid, 10);
        run("Verdünnung 1500² Flächen", 0, () -> Skeleton.thin(filled, mid, mid));
    }

    private static void run(String name, double limitMs, Supplier<Object> body) {
        for (int k = 0; k < 4; k++) {
            body.get();
        }
        double[] t = new double[7];
        for (int k = 0; k < t.length; k++) {
            long s = System.nanoTime();
            body.get();
            t[k] = (System.nanoTime() - s) / 1e6;
        }
        java.util.Arrays.sort(t);
        String verdict = limitMs <= 0 ? "" : t[t.length / 2] <= limitMs ? "  ok (< " + limitMs + ")" : "  ZU LANGSAM (> " + limitMs + ")";
        System.out.println(String.format(Locale.ROOT, "%-44s Median %7.1f ms  (min %.1f, max %.1f)%s",
                name, t[t.length / 2], t[0], t[t.length - 1], verdict));
    }

    /** Zufällige Kreisscheiben mit Löchern: typische Farbflächen. */
    static boolean[] blobs(int w, int h, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        boolean[] m = new boolean[w * h];
        for (int k = 0; k < 120; k++) {
            double cx = r.nextDouble() * w;
            double cy = r.nextDouble() * h;
            double rad = 10 + r.nextDouble() * w / 8.0;
            double hole = r.nextDouble() < 0.3 ? rad * 0.4 : -1;
            int i0 = Math.max(0, (int) (cx - rad));
            int i1 = Math.min(w - 1, (int) (cx + rad));
            int j0 = Math.max(0, (int) (cy - rad));
            int j1 = Math.min(h - 1, (int) (cy + rad));
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) {
                    double d = Math.hypot(i - cx, j - cy);
                    if (d <= rad && d > hole) {
                        m[j * w + i] = true;
                    }
                }
            }
        }
        return m;
    }

    /** Strichzeichnung: Linien und Kreise, 1–5 px breit. */
    static boolean[] lineArt(int w, int h, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        boolean[] m = new boolean[w * h];
        for (int k = 0; k < 400; k++) {
            double half = (1 + r.nextInt(5)) / 2.0;
            Polyline p = new Polyline();
            if (k % 3 == 0) {
                double cx = r.nextDouble() * w;
                double cy = r.nextDouble() * h;
                double rad = 10 + r.nextDouble() * 150;
                for (int a = 0; a <= 64; a++) {
                    p.add(cx + rad * Math.cos(a * Math.PI / 32), cy + rad * Math.sin(a * Math.PI / 32));
                }
            } else {
                p.add(r.nextDouble() * w, r.nextDouble() * h);
                p.add(r.nextDouble() * w, r.nextDouble() * h);
            }
            for (int s = 1; s < p.size(); s++) {
                stroke(m, w, h, p.x(s - 1), p.y(s - 1), p.x(s), p.y(s), half);
            }
        }
        return m;
    }

    private static void stroke(boolean[] m, int w, int h, double ax, double ay, double bx, double by, double half) {
        int i0 = Math.max(0, (int) Math.floor(Math.min(ax, bx) - half));
        int i1 = Math.min(w - 1, (int) Math.ceil(Math.max(ax, bx) + half));
        int j0 = Math.max(0, (int) Math.floor(Math.min(ay, by) - half));
        int j1 = Math.min(h - 1, (int) Math.ceil(Math.max(ay, by) + half));
        double dx = bx - ax;
        double dy = by - ay;
        double len2 = Math.max(1e-12, dx * dx + dy * dy);
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                double t = Math.max(0, Math.min(1, ((i - ax) * dx + (j - ay) * dy) / len2));
                double ex = ax + t * dx - i;
                double ey = ay + t * dy - j;
                if (ex * ex + ey * ey <= half * half) {
                    m[j * w + i] = true;
                }
            }
        }
    }
}
