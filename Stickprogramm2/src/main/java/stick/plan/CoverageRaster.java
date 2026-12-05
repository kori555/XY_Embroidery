package stick.plan;

/**
 * Zellraster in mm, auf das Fadenstücke als Kapseln (Strecke mit Radius) gestempelt werden.
 *
 * <p>Eine Zelle gilt als getroffen, wenn ihr <b>Mittelpunkt</b> höchstens r von der Strecke
 * entfernt ist. Die Kapsel ist konvex, ihr Schnitt mit einer Zellzeile also ein Intervall,
 * das sich geschlossen berechnen lässt — ein Stich kostet so nur so viele Schritte, wie er
 * Zellen trifft, statt jede Zelle seines Begrenzungsrechtecks zu prüfen. Das zählt bei
 * 100 000 Stichen je Muster.</p>
 *
 * <p>Die Kapselzeilen gehen an einen {@link Spans}-Empfänger; Sichtbarkeit (Zeitstempel) und
 * Abdeckung (Ja/Nein) teilen so dieselbe Geometrie.</p>
 */
final class CoverageRaster {

    /** Empfängt die getroffenen Zellen einer Zeile: Spalten {@code i0} bis {@code i1} einschließlich. */
    interface Spans {
        void span(int row, int i0, int i1);
    }

    /** Toleranz beim Abstandsvergleich: Zellmitten genau im Abstand r zählen sicher als getroffen. */
    private static final double EPS = 1e-9;

    /** Linke obere Ecke der Zelle (0, 0) in mm. */
    final double x0;
    final double y0;
    /** Kantenlänge einer Zelle in mm. */
    final double cell;
    final int w;
    final int h;

    CoverageRaster(double x0, double y0, double cell, int w, int h) {
        this.x0 = x0;
        this.y0 = y0;
        this.cell = cell;
        this.w = w;
        this.h = h;
    }

    /** Zellindex (zeilenweise) des Punkts, oder −1 außerhalb des Rasters. */
    int index(double x, double y) {
        int i = (int) Math.floor((x - x0) / cell);
        int j = (int) Math.floor((y - y0) / cell);
        return i >= 0 && j >= 0 && i < w && j < h ? j * w + i : -1;
    }

    /** Meldet jede Zelle, deren Mittelpunkt höchstens {@code r} von der Strecke a–b entfernt ist. */
    void capsule(double ax, double ay, double bx, double by, double r, Spans out) {
        double rr = r + EPS;
        int j0 = Math.max(0, (int) Math.ceil((Math.min(ay, by) - rr - y0) / cell - 0.5));
        int j1 = Math.min(h - 1, (int) Math.floor((Math.max(ay, by) + rr - y0) / cell - 0.5));
        double dx = bx - ax;
        double dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double len = Math.sqrt(len2);
        for (int j = j0; j <= j1; j++) {
            double sy = y0 + (j + 0.5) * cell - ay;
            double lo = Double.POSITIVE_INFINITY;
            double hi = Double.NEGATIVE_INFINITY;
            // Endkappen: Kreise um a und b.
            double ca = rr * rr - sy * sy;
            if (ca >= 0) {
                double s = Math.sqrt(ca);
                lo = ax - s;
                hi = ax + s;
            }
            double sb = sy - dy;
            double cb = rr * rr - sb * sb;
            if (cb >= 0) {
                double s = Math.sqrt(cb);
                lo = Math.min(lo, bx - s);
                hi = Math.max(hi, bx + s);
            }
            // Mittelstück: Fußpunkt auf der Strecke (0 ≤ t ≤ 1) und Querabstand ≤ r. Beide
            // Bedingungen sind in x linear; ihr Schnitt ist ein Intervall.
            if (len2 > 0) {
                double mLo = Double.NEGATIVE_INFINITY;
                double mHi = Double.POSITIVE_INFINITY;
                if (dx != 0) {
                    double u = -sy * dy / dx;
                    double v = (len2 - sy * dy) / dx;
                    mLo = ax + Math.min(u, v);
                    mHi = ax + Math.max(u, v);
                } else if (sy * dy < 0 || sy * dy > len2) {
                    mLo = Double.POSITIVE_INFINITY;
                }
                if (dy != 0) {
                    double u = (sy * dx - rr * len) / dy;
                    double v = (sy * dx + rr * len) / dy;
                    mLo = Math.max(mLo, ax + Math.min(u, v));
                    mHi = Math.min(mHi, ax + Math.max(u, v));
                } else if (Math.abs(sy) > rr) {
                    mLo = Double.POSITIVE_INFINITY;
                }
                if (mLo <= mHi) {
                    lo = Math.min(lo, mLo);
                    hi = Math.max(hi, mHi);
                }
            }
            if (lo > hi) {
                continue;
            }
            int i0 = Math.max(0, (int) Math.ceil((lo - x0) / cell - 0.5));
            int i1 = Math.min(w - 1, (int) Math.floor((hi - x0) / cell - 0.5));
            if (i0 <= i1) {
                out.span(j, i0, i1);
            }
        }
    }
}
