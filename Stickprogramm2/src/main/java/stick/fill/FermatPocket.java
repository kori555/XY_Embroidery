package stick.fill;

import stick.geom.Polyline;

import java.util.ArrayList;
import java.util.List;

/**
 * Fermat-Doppelspirale über eine Kette verschachtelter Ringe r₀ (außen) … r_L.
 *
 * <p>Alle Ringe der Kette bekommen einen gemeinsamen Umlaufparameter u ∈ [0, 1]:
 * u = 0 und 1 liegen auf der Naht (r₀ am Eintritt, jeder weitere Ring am Lotpunkt
 * des vorigen), dazwischen Ankerpunkte alle ~2 mm auf r₀, Ring für Ring nach innen
 * gelotet (nicht monotone Lote fallen weg, längste steigende Folge). So entsprechen
 * sich die Punkte gleicher u radial, auch wenn die Ringe unterschiedlich lang sind.
 * Ein Übergang [i→j] ist der Linienzug (1−u)·r_i(u) + u·r_j(u): eine volle Windung,
 * die von Ring i auf Ring j wandert.</p>
 *
 * <p>Der Einwärtsarm läuft über die geraden Ringe ([0→2], [2→4], …), der Auswärtsarm
 * über die ungeraden ([1→3], …) zurück; auf jedem Winkel liegen die Linien dann auf
 * den Niveaus 2u + j, also genau eine Reihe auseinander und ohne Kreuzung. Damit
 * auch der Rand und die Mitte dicht sind:</p>
 * <ul>
 *   <li>Eintritt E auf r₀ zwei Lücken g hinter der Naht: der Einwärtsarm stickt
 *       zuerst r₀ fast ganz bis zur Naht. Der Auswärtsarm endet auf dem Übergang
 *       [0→1] bei X, eine Lücke hinter der Naht — E und X liegen eine Reihe
 *       auseinander auf dem Rand, wie Ein- und Austritt eines Konturrings.</li>
 *   <li>In der Mitte stickt ein Arm den innersten Ring r_L fast ganz (er nimmt die
 *       Kinder der Kette auf), der andere läuft über den Übergang [L−1→L] bis kurz
 *       vor die Naht; dort wendet der Faden.</li>
 * </ul>
 * <p>Auf jedem Winkel liegen so höchstens eine Reihe Abstand zwischen den Linien,
 * am Eintritt und an der Wende für eine Windung etwas dichter.</p>
 */
final class FermatPocket {

    /** Ankerabstand auf dem äußersten Ring. */
    private static final double ANCHOR_MM = 2.0;
    /** Stützpunktabstand der Übergänge. */
    private static final double SAMPLE_MM = 0.2;

    /** Stück vor dem innersten Ring: der Einwärtsarm (bei ungeradem L samt Übergang zur Wende). */
    final List<RingPath.Piece> pre = new ArrayList<>(1);
    /** Stück nach dem innersten Ring: der Auswärtsarm rückwärts, endet bei X. */
    final List<RingPath.Piece> post = new ArrayList<>(1);
    /** Lauf über den innersten Ring: Start (Bogenposition), Richtung, Länge. */
    double hostStart;
    int hostDir;
    double hostLength;

    private final Ring[] r;
    private final double[] seam;
    private final int[] dir;
    /** Ankerbögen je Ring, relativ zur Naht in Laufrichtung: a[i][0] = 0, a[i][K] = len. */
    private double[][] a;

    private FermatPocket(Ring[] rings) {
        this.r = rings;
        this.seam = new double[rings.length];
        this.dir = new int[rings.length];
    }

    /**
     * Spirale über die Kette {@code chain} (Ring-IDs, außen zuerst, mindestens drei).
     * Eintritt nahe (px, py); ist (tx, ty) gegeben (Laufrichtung der Eltern), läuft
     * r₀ gegenläufig, und X liegt von E aus eine Lücke in Richtung (tx, ty).
     */
    static FermatPocket build(RingTree tree, int[] chain, double px, double py, double tx, double ty, double g) {
        int m = chain.length;
        Ring[] rings = new Ring[m];
        for (int i = 0; i < m; i++) {
            rings[i] = tree.rings[chain[i]];
        }
        FermatPocket fp = new FermatPocket(rings);
        fp.orient(tree, px, py, tx, ty, g);
        fp.anchors(tree);
        fp.assemble(g);
        return fp;
    }

    /** Nähte und Laufrichtungen: r₀ gegen die Eltern, jeder weitere parallel zum vorigen. */
    private void orient(RingTree tree, double px, double py, double tx, double ty, double g) {
        double[] tan = new double[2];
        double[] prevTan = new double[2];
        double[] q = new double[2];
        double e0 = tree.nearestArc(r[0], px, py);
        dir[0] = 1;
        if (!Double.isNaN(tx)) {
            r[0].tangent(e0, g, tan);
            dir[0] = tan[0] * tx + tan[1] * ty > 0 ? -1 : 1;
        }
        seam[0] = r[0].wrap(e0 - dir[0] * 2 * g);
        for (int i = 1; i < r.length; i++) {
            r[i - 1].pointAt(seam[i - 1], q);
            r[i - 1].tangent(seam[i - 1], g, prevTan);
            seam[i] = tree.nearestArc(r[i], q[0], q[1]);
            r[i].tangent(seam[i], g, tan);
            double dot = (tan[0] * prevTan[0] + tan[1] * prevTan[1]) * dir[i - 1];
            dir[i] = dot >= 0 ? 1 : -1;
        }
    }

    /** Relativer Bogen von Position s auf Ring i (ab Naht, in Laufrichtung) in [0, len). */
    private double rel(int i, double s) {
        return r[i].wrap(dir[i] * (s - seam[i]));
    }

    /** Anker auf r₀ nach innen loten; nur die längste steigende Folge bleibt. */
    private void anchors(RingTree tree) {
        int k0 = Math.max(8, (int) Math.ceil(r[0].len / ANCHOR_MM));
        int alive = k0 - 1;
        // rows[m][i] = relativer Bogen des Ankers m auf Ring i
        double[][] rows = new double[alive][r.length];
        for (int m = 0; m < alive; m++) {
            rows[m][0] = (m + 1) * r[0].len / k0;
        }
        double[] q = new double[2];
        for (int i = 1; i < r.length && alive > 0; i++) {
            double[] vals = new double[alive];
            for (int m = 0; m < alive; m++) {
                r[i - 1].pointAt(seam[i - 1] + dir[i - 1] * rows[m][i - 1], q);
                vals[m] = rel(i, tree.nearestArc(r[i], q[0], q[1]));
            }
            int[] keep = increasing(vals, 1e-3, r[i].len - 1e-3);
            double[][] next = new double[keep.length][];
            for (int k = 0; k < keep.length; k++) {
                next[k] = rows[keep[k]];
                next[k][i] = vals[keep[k]];
            }
            rows = next;
            alive = keep.length;
        }
        a = new double[r.length][alive + 2];
        for (int i = 0; i < r.length; i++) {
            a[i][0] = 0;
            for (int m = 0; m < alive; m++) {
                a[i][m + 1] = rows[m][i];
            }
            a[i][alive + 1] = r[i].len;
        }
    }

    /**
     * Indizes der längsten streng steigenden Teilfolge von {@code v} mit Werten in
     * (lo, hi) — bei Gleichstand die zuerst gefundene (deterministisch).
     */
    static int[] increasing(double[] v, double lo, double hi) {
        int n = v.length;
        int[] tailIdx = new int[n];
        int[] prev = new int[n];
        int len = 0;
        for (int i = 0; i < n; i++) {
            if (!(v[i] > lo && v[i] < hi)) {
                continue;
            }
            int l = 0;
            int h = len;
            while (l < h) {
                int mid = (l + h) >>> 1;
                if (v[tailIdx[mid]] < v[i]) {
                    l = mid + 1;
                } else {
                    h = mid;
                }
            }
            prev[i] = l > 0 ? tailIdx[l - 1] : -1;
            tailIdx[l] = i;
            if (l == len) {
                len++;
            }
        }
        int[] out = new int[len];
        int k = len > 0 ? tailIdx[len - 1] : -1;
        for (int p = len - 1; p >= 0; p--) {
            out[p] = k;
            k = prev[k];
        }
        return out;
    }

    /** Relativer Bogen auf Ring i beim Umlaufparameter u. */
    private double arcAt(int i, double u) {
        double[] ai = a[i];
        int kk = ai.length - 1;
        double fu = Math.max(0, Math.min(1, u)) * kk;
        int m = Math.min(kk - 1, (int) fu);
        return ai[m] + (fu - m) * (ai[m + 1] - ai[m]);
    }

    /** Umlaufparameter zum relativen Bogen {@code arc} auf Ring i. */
    private double uAt(int i, double arc) {
        double[] ai = a[i];
        int kk = ai.length - 1;
        double s = Math.max(0, Math.min(ai[kk], arc));
        int m = 0;
        while (m < kk - 1 && ai[m + 1] <= s) {
            m++;
        }
        double span = ai[m + 1] - ai[m];
        return (m + (span > 0 ? (s - ai[m]) / span : 0)) / kk;
    }

    /**
     * Ein Arm ist ein einziger Linienzug: So läuft der Laufstich über die Naht
     * hinweg, statt auf jeder Windung neu anzusetzen — sonst stünden alle
     * Nahtpunkte als radiale Einstichreihe da und die Einstiche benachbarter
     * Windungen (fast gleich lang) lägen genau nebeneinander.
     */
    private void assemble(double g) {
        int last = r.length - 1;
        double uX = uAt(0, g);
        double uC = Math.max(0, uAt(last, r[last].len - 2 * g));
        Polyline in = new Polyline();
        r[0].appendArc(in, seam[0] + dir[0] * 2 * g, dir[0], Math.max(0, r[0].len - 2 * g));
        for (int i = 0; i + 2 <= last; i += 2) {
            blend(i, i + 2, 0, 1, in);
        }
        Polyline out = new Polyline();
        blend(0, 1, uX, 1, out);
        for (int i = 1; i + 2 <= last; i += 2) {
            blend(i, i + 2, 0, 1, out);
        }
        double hostLen = Math.max(0, r[last].len - g);
        if (last % 2 == 0) {
            hostStart = seam[last];
            hostDir = dir[last];
            blend(last - 1, last, 0, uC, out);
        } else {
            blend(last - 1, last, 0, uC, in);
            hostStart = r[last].wrap(seam[last] + dir[last] * hostLen);
            hostDir = -dir[last];
        }
        hostLength = hostLen;
        out.reverse();
        pre.add(new RingPath.Piece(in, false, false));
        post.add(new RingPath.Piece(out, false, false));
    }

    /** Hängt den Übergang von Ring i nach Ring j über u ∈ [u0, u1] (Gewicht u) an {@code p} an. */
    private void blend(int i, int j, double u0, double u1, Polyline p) {
        double span = Math.max(0, u1 - u0);
        int n = Math.max(2, (int) Math.ceil(span * Math.max(r[i].len, r[j].len) / SAMPLE_MM) + 1);
        double[] qi = new double[2];
        double[] qj = new double[2];
        for (int k = 0; k < n; k++) {
            double u = u0 + span * k / (n - 1);
            r[i].pointAt(seam[i] + dir[i] * arcAt(i, u), qi);
            r[j].pointAt(seam[j] + dir[j] * arcAt(j, u), qj);
            double x = (1 - u) * qi[0] + u * qj[0];
            double y = (1 - u) * qi[1] + u * qj[1];
            if (p.isEmpty() || Math.abs(p.lastX() - x) > 1e-9 || Math.abs(p.lastY() - y) > 1e-9) {
                p.add(x, y);
            }
        }
    }
}
