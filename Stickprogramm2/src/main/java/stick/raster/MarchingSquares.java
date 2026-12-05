package stick.raster;

import stick.geom.Polyline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Isolinien eines {@link FloatField} (Marching Squares), zu Linienzügen verbunden.
 *
 * <p>Zellen spannen sich zwischen vier Pixelmitten; Stützpunkte liegen linear
 * interpoliert auf den Zellkanten. Ein Eckwert gilt als „innen", wenn er ≥ dem
 * Niveau ist. Sattelzellen entscheidet der Mittelwert der vier Ecken: ist er innen,
 * hängen die beiden inneren Ecken zusammen.</p>
 *
 * <p><b>Umlaufsinn</b> (alle Linien, auch offene): Das Innere (f ≥ Niveau) liegt
 * stets auf der Seite des Normalenvektors (−dy, dx) jeder Strecke (dx, dy). In den
 * Koordinaten x nach rechts, y nach unten heißt das: Außenränder haben positive
 * Shoelace-Summe Σ(x<sub>i</sub>·y<sub>i+1</sub> − x<sub>i+1</sub>·y<sub>i</sub>) &gt; 0 und
 * laufen auf dem Bildschirm im Uhrzeigersinn; Löcher sind negativ und laufen
 * gegen den Uhrzeigersinn.</p>
 *
 * <p>Jeder Stützpunkt gehört zu genau einer Kante und hat genau einen Vorgänger und
 * Nachfolger; verbunden wird über Kanten-IDs statt über Koordinatenvergleiche. Die
 * Kanten-IDs werden zeilenweise rollierend vergeben, darum braucht auch ein großes
 * Feld mit vielen Niveaus nur Speicher für die Stützpunkte selbst.</p>
 */
public final class MarchingSquares {

    /** Empfänger für {@link #levels}: Niveau-Nummer k und ein Linienzug davon. */
    @FunctionalInterface
    public interface LevelSink {
        void accept(int k, Polyline line);
    }

    /**
     * Zellfall (Bit 0 = links oben, 1 = rechts oben, 2 = rechts unten, 3 = links
     * unten innen) → Strecken als Kantenpaare (von, nach); Kanten 0 = oben, 1 = rechts,
     * 2 = unten, 3 = links. Die Richtung legt den Umlaufsinn fest. Sattel (5, 10)
     * hier getrennt; verbunden (Mittelwert innen) in den beiden Tabellen darunter.
     */
    private static final int[][] SEGMENTS = {
            {}, {0, 3}, {1, 0}, {1, 3}, {2, 1}, {0, 3, 2, 1}, {2, 0}, {2, 3},
            {3, 2}, {0, 2}, {1, 0, 3, 2}, {1, 2}, {3, 1}, {0, 1}, {3, 0}, {}};
    private static final int[] SADDLE_JOINED_5 = {0, 1, 2, 3};
    private static final int[] SADDLE_JOINED_10 = {3, 0, 1, 2};

    private MarchingSquares() {
    }

    /**
     * Alle Isolinien f = level, als geschlossene Züge. Das Rasteräußere zählt als
     * außen: Wo das Innere an den Rasterrand stößt, läuft die Linie auf dem Rand
     * (eine halbe Pixelbreite hinter den Randmitten), damit jeder Zug geschlossen
     * ist. Reihenfolge: nach dem obersten, dann linkesten Zellfund.
     */
    public static List<Polyline> contours(FloatField f, double level) {
        List<Polyline> out = new ArrayList<>();
        new Tracer(f, level, 1, 0, 0, null, true, false).run((k, p) -> out.add(p));
        return out;
    }

    /**
     * Alle Isolinien f = offset + k·spacing in einem Durchgang, geordnet nach k.
     * Bearbeitet werden nur Zellen, an deren Ecken {@code clip} (mm, gleiches
     * Raster) irgendwo ≥ −1 px ist — also in oder knapp neben der Fläche;
     * {@code clip == null} heißt alle Zellen. Zellen, in denen das Feld um mehr als
     * 2·spacing springt, sind Unstetigkeiten und werden übersprungen: dort entstünden
     * sonst Scheinlinien entlang des Sprungs. Linien enden am Rasterrand, am Clip und
     * an Sprüngen (dann offen).
     */
    public static void levels(FloatField f, double offset, double spacing, FloatField clip, LevelSink sink) {
        if (!(spacing > 0)) {
            throw new IllegalArgumentException("Abstand muss positiv sein: " + spacing);
        }
        if (clip != null && (clip.grid.w != f.grid.w || clip.grid.h != f.grid.h)) {
            throw new IllegalArgumentException("Clip-Feld " + clip.grid + " passt nicht zu " + f.grid);
        }
        new Tracer(f, offset, spacing, Integer.MIN_VALUE, Integer.MAX_VALUE, clip, false, true).run(sink);
    }

    /** Ein Durchgang über alle Zellen; Zustand für Stützpunkte und rollierende Kanten-IDs. */
    private static final class Tracer {
        private final Grid g;
        private final float[] v;
        private final int w;
        private final int h;
        private final double offset;
        private final double spacing;
        private final int kMin;
        private final int kMax;
        private final float[] clip;
        private final double clipMin;
        private final boolean border;
        private final boolean skipJumps;

        private double[] vx = new double[1024];
        private double[] vy = new double[1024];
        private int[] next = new int[1024];
        private int[] lvl = new int[1024];
        private boolean[] hasPrev = new boolean[1024];
        private int nv;

        /** Kanten-IDs: waagerecht über und unter der Zellzeile, senkrecht in ihr. */
        private int[] hTop;
        private int[] hBot;
        private int[] vMid;

        Tracer(FloatField f, double offset, double spacing, int kMin, int kMax, FloatField clip,
               boolean border, boolean skipJumps) {
            this.g = f.grid;
            this.v = f.v;
            this.w = g.w;
            this.h = g.h;
            this.offset = offset;
            this.spacing = spacing;
            this.kMin = kMin;
            this.kMax = kMax;
            this.clip = clip != null ? clip.v : null;
            this.clipMin = clip != null ? -clip.grid.mmPerPx() : 0;
            this.border = border;
            this.skipJumps = skipJumps;
        }

        void run(LevelSink sink) {
            int lo = border ? -1 : 0;
            int iHi = border ? w - 1 : w - 2;
            int jHi = border ? h - 1 : h - 2;
            double[] ta = new double[w + 2];
            double[] tb = new double[w + 2];
            hTop = new int[w + 1];
            hBot = new int[w + 1];
            vMid = new int[w + 2];
            Arrays.fill(hTop, -1);
            fillRow(ta, lo);
            for (int j = lo; j <= jHi; j++) {
                fillRow(tb, j + 1);
                Arrays.fill(hBot, -1);
                Arrays.fill(vMid, -1);
                for (int i = lo; i <= iHi; i++) {
                    cell(i, j, ta[i + 1], ta[i + 2], tb[i + 2], tb[i + 1]);
                }
                double[] t = ta;
                ta = tb;
                tb = t;
                int[] e = hTop;
                hTop = hBot;
                hBot = e;
            }
            emit(sink);
        }

        /** Werte in Niveau-Einheiten t = (f − offset) / spacing; außerhalb −∞. */
        private void fillRow(double[] t, int r) {
            if (r < 0 || r >= h) {
                Arrays.fill(t, Double.NEGATIVE_INFINITY);
                return;
            }
            t[0] = Double.NEGATIVE_INFINITY;
            t[w + 1] = Double.NEGATIVE_INFINITY;
            for (int i = 0, p = r * w; i < w; i++, p++) {
                t[i + 1] = (v[p] - offset) / spacing;
            }
        }

        /** Zelle mit linker oberer Ecke (i, j); Ecken im Uhrzeigersinn ab links oben. */
        private void cell(int i, int j, double t0, double t1, double t2, double t3) {
            double mn = Math.min(Math.min(t0, t1), Math.min(t2, t3));
            double mx = Math.max(Math.max(t0, t1), Math.max(t2, t3));
            double kLo = Math.max(kMin, Math.floor(mn) + 1);
            double kHi = Math.min(kMax, Math.floor(mx));
            if (kLo > kHi || (skipJumps && mx - mn > 2) || (clip != null && !clipped(i, j))) {
                return;
            }
            for (int k = (int) kLo; k <= kHi; k++) {
                int c = (t0 >= k ? 1 : 0) | (t1 >= k ? 2 : 0) | (t2 >= k ? 4 : 0) | (t3 >= k ? 8 : 0);
                int[] seg = SEGMENTS[c];
                if ((c == 5 || c == 10) && (t0 + t1 + t2 + t3) * 0.25 >= k) {
                    seg = c == 5 ? SADDLE_JOINED_5 : SADDLE_JOINED_10;
                }
                for (int s = 0; s < seg.length; s += 2) {
                    int a = vertex(seg[s], i, j, k, t0, t1, t2, t3);
                    int b = vertex(seg[s + 1], i, j, k, t0, t1, t2, t3);
                    next[a] = b;
                    hasPrev[b] = true;
                }
            }
        }

        private boolean clipped(int i, int j) {
            int p = j * w + i;
            float m = Math.max(Math.max(clip[p], clip[p + 1]), Math.max(clip[p + w], clip[p + w + 1]));
            return m >= clipMin;
        }

        /** Stützpunkt des Niveaus k auf Kante e der Zelle (i, j); legt die Kante bei Bedarf an. */
        private int vertex(int e, int i, int j, int k, double t0, double t1, double t2, double t3) {
            return switch (e) {
                case 0 -> onEdge(hTop, i + 1, k, i, j, t0, i + 1, j, t1);
                case 1 -> onEdge(vMid, i + 2, k, i + 1, j, t1, i + 1, j + 1, t2);
                case 2 -> onEdge(hBot, i + 1, k, i, j + 1, t3, i + 1, j + 1, t2);
                default -> onEdge(vMid, i + 1, k, i, j, t0, i, j + 1, t3);
            };
        }

        /**
         * Kante von Pixel a nach Pixel b: alle Niveaus, die sie schneidet, bekommen
         * beim ersten Zugriff fortlaufende IDs — so findet die Nachbarzelle dieselben.
         */
        private int onEdge(int[] ids, int slot, int k, int ia, int ja, double ta, int ib, int jb, double tb) {
            int lo = (int) Math.max(kMin, Math.floor(Math.min(ta, tb)) + 1);
            int base = ids[slot];
            if (base < 0) {
                int hi = (int) Math.min(kMax, Math.floor(Math.max(ta, tb)));
                base = nv;
                double ax = g.cx(ia);
                double ay = g.cy(ja);
                double dx = g.cx(ib) - ax;
                double dy = g.cy(jb) - ay;
                boolean outside = Double.isInfinite(ta) || Double.isInfinite(tb);
                for (int l = lo; l <= hi; l++) {
                    // Gegen das Rasteräußere: auf den Rand, eine halbe Pixelbreite weiter.
                    double s = outside ? 0.5 : (l - ta) / (tb - ta);
                    add(ax + s * dx, ay + s * dy, l);
                }
                ids[slot] = base;
            }
            return base + (k - lo);
        }

        private void add(double x, double y, int k) {
            if (nv == vx.length) {
                int cap = nv * 2;
                vx = Arrays.copyOf(vx, cap);
                vy = Arrays.copyOf(vy, cap);
                next = Arrays.copyOf(next, cap);
                lvl = Arrays.copyOf(lvl, cap);
                hasPrev = Arrays.copyOf(hasPrev, cap);
            }
            vx[nv] = x;
            vy[nv] = y;
            next[nv] = -1;
            lvl[nv] = k;
            hasPrev[nv] = false;
            nv++;
        }

        /** Verfolgt erst offene Züge (ab Punkten ohne Vorgänger), dann Schleifen; sortiert nach k. */
        private void emit(LevelSink sink) {
            boolean[] seen = new boolean[nv];
            List<Polyline> lines = new ArrayList<>();
            long[] keys = new long[16];
            for (int pass = 0; pass < 2; pass++) {
                for (int id = 0; id < nv; id++) {
                    if (seen[id] || next[id] < 0 || (pass == 0 && hasPrev[id])) {
                        continue;
                    }
                    Polyline p = trace(id, seen, pass == 1);
                    if (p.size() >= (p.closed ? 3 : 2)) {
                        if (lines.size() == keys.length) {
                            keys = Arrays.copyOf(keys, keys.length * 2);
                        }
                        keys[lines.size()] = ((long) lvl[id] << 32) | lines.size();
                        lines.add(p);
                    }
                }
            }
            long[] order = Arrays.copyOf(keys, lines.size());
            Arrays.sort(order);
            for (long key : order) {
                int idx = (int) key;
                sink.accept((int) (key >> 32), lines.get(idx));
            }
        }

        private Polyline trace(int start, boolean[] seen, boolean closed) {
            Polyline p = new Polyline();
            for (int cur = start; cur >= 0 && !seen[cur]; cur = next[cur]) {
                seen[cur] = true;
                if (p.isEmpty() || !same(p.lastX(), p.lastY(), vx[cur], vy[cur])) {
                    p.add(vx[cur], vy[cur]);
                }
            }
            p.closed = closed;
            if (closed && p.size() > 1 && same(p.x(0), p.y(0), p.lastX(), p.lastY())) {
                p.removeLast();
            }
            return p;
        }

        /** Doppelte Punkte entstehen, wenn eine Ecke genau auf dem Niveau liegt. */
        private static boolean same(double ax, double ay, double bx, double by) {
            return Math.abs(ax - bx) < 1e-9 && Math.abs(ay - by) < 1e-9;
        }
    }
}
