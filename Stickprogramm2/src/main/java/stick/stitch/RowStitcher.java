package stick.stitch;

import java.util.Arrays;

import stick.geom.Geo;
import stick.geom.Polyline;

/**
 * Einstiche auf den Reihen einer Tatami-Füllung, nach Ink/Stitch ({@code fill.stitch_row}).
 *
 * <p>Die Einstiche liegen auf einem globalen Gitter längs der Reihenrichtung: Reihe k
 * ist um {@code frac(k / staggers) · L} versetzt, gemessen von einem festen Ursprung
 * und nicht vom Reihenanfang. So bilden alle Reihen — auch Teilreihen neben Löchern
 * und Nachbarinseln — ein durchgehendes Ziegelmuster, und die Nährichtung (a→b oder
 * b→a) ändert nichts an der Lage der Einstiche.</p>
 *
 * <p>Regeln: beide Reihenenden werden eingestochen; Gitterpunkte näher als minStitch
 * an einem Ende entfallen; ein dadurch zu langes Endstück wird mittig geteilt; kein
 * Stich ist länger als die Gitterweite und keiner überschreitet die Maschinengrenze
 * (Tschebyschew).</p>
 */
public final class RowStitcher {

    /**
     * Bezugsrichtung (≈ 5,7°), die festlegt, welche der beiden Richtungen einer
     * Reihe das Gitter misst. Bewusst schief: Mehrdeutig sind nur Reihen genau
     * senkrecht dazu (≈ 95,73°), ein Winkel, den niemand einstellt — anders als 0°,
     * 45° oder 90°, wo Rundungsrauschen sonst das Gitter umkehren würde.
     */
    private static final double REF_X = Math.cos(0.1);
    private static final double REF_Y = Math.sin(0.1);
    private static final double EPS = 1e-9;
    /** Feinste Unterteilung einer gekrümmten Reihe beim Einhalten der Toleranz. */
    private static final double MIN_SUBDIVISION_MM = 0.05;

    private RowStitcher() {
    }

    /**
     * Sticht die gerade Reihe a→b.
     *
     * @param rowIndex    globale Reihennummer (aus der Lage der Reihe, nicht der Nähreihenfolge)
     * @param stitchMm    Stichlänge L (Gitterweite längs der Reihe)
     * @param staggers    nach so vielen Reihen wiederholt sich der Versatz
     * @param minStitchMm kürzester Stich an den Reihenenden
     * @param maxStepMm   Maschinengrenze (Tschebyschew); schräge Reihen dürfen länger als
     *                    diese Grenze sein, solange ihre Tschebyschew-Distanz darunter bleibt
     * @param skipFirst   a nicht einstechen (liegt meist schon am Ende von {@code out})
     */
    public static void stitchRow(double ax, double ay, double bx, double by, int rowIndex, double stitchMm,
                                 int staggers, double minStitchMm, double maxStepMm, byte kind, StitchPath out,
                                 boolean skipFirst) {
        if (!skipFirst) {
            out.add(ax, ay, kind);
        }
        double dx = bx - ax;
        double dy = by - ay;
        double len = Math.hypot(dx, dy);
        if (len < EPS) {
            return;
        }
        double ux = dx / len;
        double uy = dy / len;
        // Größte Gitterweite, deren Tschebyschew-Anteil in dieser Richtung die Grenze hält.
        double lat = Math.min(stitchMm, maxStepMm / Math.max(Math.abs(ux), Math.abs(uy)));
        double sign = ux * REF_X + uy * REF_Y >= 0 ? 1 : -1;
        double proj = sign * (ax * ux + ay * uy);
        double phase = phase(rowIndex, staggers, lat);
        double t0 = sign > 0 ? floorMod(phase - proj, lat) : floorMod(proj - phase, lat);
        DoubleList ts = new DoubleList(8 + (int) (len / lat));
        needles(len, t0, lat, minStitchMm, ts);
        for (int i = 1; i < ts.size - 1; i++) {
            double t = ts.v[i];
            out.add(ax + t * ux, ay + t * uy, kind);
        }
        out.add(bx, by, kind);
    }

    /**
     * Sticht eine gekrümmte Reihe (Wellen, Fluss). Das Gitter liegt auf der Bogenlänge:
     * Einstiche bei {@code arcOffset + s ≡ frac(k / staggers) · L (mod L)}, wobei s die
     * Bogenlänge ab dem ersten Punkt von {@code row} ist. Der Aufrufer wählt
     * {@code arcOffset} so, dass benachbarte Reihen zueinander passen (etwa die
     * Projektion des Reihenanfangs auf die Grundrichtung).
     *
     * <p>Zwischen zwei Gitterpunkten wird zusätzlich geteilt, wenn die Sehne mehr als
     * {@code tolMm} von der Kurve abweicht oder die Maschinengrenze überschritte.</p>
     *
     * @param reverse die Reihe von hinten nach vorn nähen — das Gitter bleibt dasselbe
     */
    public static void stitchCurve(Polyline row, int rowIndex, double arcOffset, boolean reverse, double stitchMm,
                                   int staggers, double minStitchMm, double maxStepMm, double tolMm, byte kind,
                                   StitchPath out, boolean skipFirst) {
        int n = row.size();
        if (n == 0) {
            return;
        }
        double[] cum = Geo.arcLengths(row);
        double len = cum[cum.length - 1];
        DoubleList fine = new DoubleList(16);
        if (len < EPS) {
            fine.add(0);
        } else {
            double lat = stitchMm;
            double t0 = floorMod(phase(rowIndex, staggers, lat) - arcOffset, lat);
            DoubleList coarse = new DoubleList(8 + (int) (len / lat));
            needles(len, t0, lat, minStitchMm, coarse);
            double[] a = new double[2];
            double[] b = new double[2];
            fine.add(0);
            for (int i = 1; i < coarse.size; i++) {
                double s0 = coarse.v[i - 1];
                double s1 = coarse.v[i];
                int q = subdivisions(row, cum, s0, s1, minStitchMm, maxStepMm, tolMm, a, b);
                for (int k = 1; k < q; k++) {
                    fine.add(s0 + (s1 - s0) * k / q);
                }
                fine.add(s1);
            }
        }
        double[] p = new double[2];
        for (int i = 0; i < fine.size; i++) {
            if (i == 0 && skipFirst) {
                continue;
            }
            double s = fine.v[reverse ? fine.size - 1 - i : i];
            Geo.pointAt(row, cum, s, p);
            out.add(p[0], p[1], kind);
        }
    }

    /** Versatz der Reihe k: {@code frac(k / staggers) · L}, auch für negative k. */
    private static double phase(int rowIndex, int staggers, double lat) {
        int st = Math.max(1, staggers);
        return Math.floorMod(rowIndex, st) / (double) st * lat;
    }

    private static double floorMod(double a, double m) {
        double r = a - Math.floor(a / m) * m;
        return r >= m ? r - m : r;
    }

    /**
     * Einstichstellen (Bogenlänge) auf [0, len]: Enden, Gitterpunkte t0 + k·lat mit
     * Abstand ≥ minStitch zu den Enden, zu lange Endstücke gleichmäßig geteilt.
     */
    private static void needles(double len, double t0, double lat, double minStitch, DoubleList out) {
        out.add(0);
        long kFirst = Math.max(0, (long) Math.ceil((minStitch - t0) / lat - EPS));
        long kLast = (long) Math.floor((len - minStitch - t0) / lat + EPS);
        if (kLast < kFirst) {
            split(0, len, lat, out);
            return;
        }
        double first = t0 + kFirst * lat;
        split(0, first, lat, out);
        for (long k = kFirst + 1; k <= kLast; k++) {
            out.add(t0 + k * lat);
        }
        split(t0 + kLast * lat, len, lat, out);
    }

    /** Hängt die Teilpunkte von (a, b] an: so wenige gleiche Stücke wie nötig, jedes ≤ lat. */
    private static void split(double a, double b, double lat, DoubleList out) {
        int q = Math.max(1, (int) Math.ceil((b - a) / lat - EPS));
        for (int k = 1; k < q; k++) {
            out.add(a + (b - a) * k / q);
        }
        out.add(b);
    }

    /**
     * Wie viele gleiche Bogenstücke [s0, s1] braucht, damit jede Sehne die
     * Maschinengrenze hält und höchstens tol von der Kurve abweicht — ohne Stücke
     * unter minStitch, außer die Grenze erzwingt sie.
     */
    private static int subdivisions(Polyline row, double[] cum, double s0, double s1, double minStitch,
                                    double maxStep, double tol, double[] a, double[] b) {
        double arc = s1 - s0;
        int qCheb = Math.max(1, (int) Math.ceil(arc / maxStep - EPS));
        int qMax = Math.max(qCheb, (int) Math.min(arc / Math.max(minStitch, MIN_SUBDIVISION_MM), 1 << 16));
        for (int q = 1; q <= qMax; q++) {
            if (chordsFit(row, cum, s0, s1, q, maxStep, tol, a, b)) {
                return q;
            }
        }
        return qMax;
    }

    private static boolean chordsFit(Polyline row, double[] cum, double s0, double s1, int q, double maxStep,
                                     double tol, double[] a, double[] b) {
        int n = row.size();
        double tol2 = tol * tol;
        for (int k = 0; k < q; k++) {
            double u0 = s0 + (s1 - s0) * k / q;
            double u1 = s0 + (s1 - s0) * (k + 1) / q;
            Geo.pointAt(row, cum, u0, a);
            Geo.pointAt(row, cum, u1, b);
            if (Geo.cheb(a[0], a[1], b[0], b[1]) > maxStep) {
                return false;
            }
            int i = Arrays.binarySearch(cum, u0);
            i = i >= 0 ? i + 1 : -i - 1;
            for (; i < cum.length && cum[i] < u1; i++) {
                int v = i % n;
                if (Geo.distSqToSegment(row.x(v), row.y(v), a[0], a[1], b[0], b[1]) > tol2) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Wachsende Liste von doubles — ohne Boxing. */
    private static final class DoubleList {
        double[] v;
        int size;

        DoubleList(int capacity) {
            v = new double[Math.max(4, capacity)];
        }

        void add(double x) {
            if (size == v.length) {
                v = Arrays.copyOf(v, size * 2);
            }
            v[size++] = x;
        }
    }
}
