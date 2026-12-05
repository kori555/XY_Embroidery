package stick.image;

import stick.util.Cancel;

/**
 * Räumt die Beschriftung im Arbeitsraster auf — durch Zuschlagen, nie durch Löschen.
 *
 * <p>Ein einziger Komponentenlauf ({@link Components}); dann werden, kleinste zuerst,
 * <ul>
 *   <li><b>Flecken</b> (Farbfläche unter {@code minAreaMm2}) der Nachbarkomponente mit der
 *       längsten gemeinsamen Grenze zugeschlagen — ist das der Hintergrund, wird der Fleck
 *       Hintergrund;</li>
 *   <li><b>Säume</b> (Farbfläche schmaler als {@code minWidthMm}, die zu mindestens
 *       {@link #SEAM_SHARE} an andere Farben grenzt) der Nachbarfarbe mit der längsten Grenze
 *       zugeschlagen. Ein schmaler Strich, der nur an Hintergrund grenzt, ist Strichzeichnung
 *       und bleibt;</li>
 *   <li><b>Löcher</b> (Hintergrund ohne Verbindung zum Bildrand, kleiner als
 *       {@code minAreaMm2}) mit der umgebenden Farbe gefüllt.</li>
 * </ul>
 * Jedes Pixel behält so eine Beschriftung oder wird bewusst Hintergrund; es entstehen keine
 * Lücken zwischen Farben (der alte {@code MaskCleaner} löschte Flecken und riss so Löcher).</p>
 */
public final class Cleanup {

    /** Ab diesem Anteil der Grenze an anderen Farben ist eine schmale Fläche ein Saum. */
    static final double SEAM_SHARE = 1.0 / 3.0;

    private static final int SPECK = 1;
    private static final int SEAM = 2;
    private static final int HOLE = 3;

    /** Was das Aufräumen getan hat (für Hinweise und Tests). */
    public static final class Stats {
        /** Kleine Farbflecken, die einer Nachbarfarbe zugeschlagen wurden. */
        public final int specks;
        /** Davon zu Hintergrund geworden. */
        public final int specksToBackground;
        /** Schmale Säume zwischen Farben, die einer Nachbarfarbe zugeschlagen wurden. */
        public final int seams;
        /** Kleine Löcher, die gefüllt wurden. */
        public final int holes;
        /** Pixel, deren Beschriftung sich geändert hat. */
        public final int changedPixels;

        Stats(int specks, int specksToBackground, int seams, int holes, int changedPixels) {
            this.specks = specks;
            this.specksToBackground = specksToBackground;
            this.seams = seams;
            this.holes = holes;
            this.changedPixels = changedPixels;
        }

        @Override
        public String toString() {
            return "Stats[specks=" + specks + " (bg " + specksToBackground + "), seams=" + seams + ", holes=" + holes
                    + ", changed=" + changedPixels + "]";
        }
    }

    private Cleanup() {
    }

    /**
     * Räumt {@code lab} (w × h, −1 = Hintergrund) an Ort und Stelle auf.
     *
     * @param ppm Arbeitspixel je mm
     */
    static Stats run(int[] lab, int w, int h, double ppm, double minAreaMm2, double minWidthMm, Cancel cancel) {
        Components cc = Components.of(lab, w, h);
        int n = cc.count;
        cancel.check();
        double minAreaPx = minAreaMm2 * ppm * ppm;
        // Breite aus dem Innenabstand: w ≈ 2·d − ½ Pixel (d in Pixeln); 1–2 px breite Streifen
        // haben d = 1, 3–4 px breite d = 2.
        int[] maxD = new int[n];
        int[] d = Dist.inner(lab, w, h);
        for (int p = 0; p < lab.length; p++) {
            int c = cc.id[p];
            if (d[p] > maxD[c]) {
                maxD[c] = d[p];
            }
        }
        cancel.check();
        int[] kind = new int[n];
        int candidates = 0;
        for (int c = 0; c < n; c++) {
            if (cc.value[c] < 0) {
                kind[c] = !cc.border[c] && cc.area[c] < minAreaPx ? HOLE : 0;
            } else if (cc.area[c] < minAreaPx) {
                kind[c] = SPECK;
            } else if ((2.0 * maxD[c] / Dist.UNIT - 0.5) / ppm < minWidthMm) {
                kind[c] = SEAM;
            }
            if (kind[c] != 0) {
                candidates++;
            }
        }
        if (candidates == 0) {
            return new Stats(0, 0, 0, 0, 0);
        }
        Adjacency adj = Adjacency.of(cc, w, h);
        cancel.check();
        return merge(lab, cc, kind, adj, minAreaPx, cancel);
    }

    private static Stats merge(int[] lab, Components cc, int[] kind, Adjacency adj, double minAreaPx, Cancel cancel) {
        int n = cc.count;
        int[] parent = new int[n];
        int[] value = cc.value.clone();
        long[] area = new long[n];
        // Mitglieder je Gruppe als verkettete Liste, damit eine gewachsene Gruppe die Grenzen
        // aller Mitglieder kennt.
        int[] nextMember = new int[n];
        int[] lastMember = new int[n];
        for (int c = 0; c < n; c++) {
            parent[c] = c;
            area[c] = cc.area[c];
            nextMember[c] = -1;
            lastMember[c] = c;
        }
        long[] order = new long[n];
        int m = 0;
        for (int c = 0; c < n; c++) {
            if (kind[c] != 0) {
                order[m++] = ((long) cc.area[c] << 32) | c;
            }
        }
        java.util.Arrays.sort(order, 0, m);
        long[] acc = new long[n];
        int[] touched = new int[n];
        int specks = 0;
        int toBg = 0;
        int seams = 0;
        int holes = 0;
        for (int o = 0; o < m; o++) {
            if ((o & 1023) == 0) {
                cancel.check();
            }
            int c = (int) order[o];
            if (parent[c] != c) {
                continue;
            }
            int k = kind[c];
            if ((k == SPECK || k == HOLE) && area[c] >= minAreaPx) {
                continue; // durch zugeschlagene Nachbarn groß genug geworden
            }
            int target = target(c, k, parent, value, area, nextMember, adj, acc, touched);
            if (target < 0) {
                continue;
            }
            parent[c] = target;
            area[target] += area[c];
            nextMember[lastMember[target]] = c;
            lastMember[target] = lastMember[c];
            if (k == SPECK) {
                specks++;
                if (value[target] < 0) {
                    toBg++;
                }
            } else if (k == SEAM) {
                seams++;
            } else {
                holes++;
            }
        }
        int changed = 0;
        for (int p = 0; p < lab.length; p++) {
            int v = value[Components.find(parent, cc.id[p])];
            if (v != lab[p]) {
                lab[p] = v;
                changed++;
            }
        }
        return new Stats(specks, toBg, seams, holes, changed);
    }

    /**
     * Nachbargruppe mit der längsten gemeinsamen Grenze; Gleichstand: größere Fläche, dann
     * kleinere Nummer. Säume und Löcher gehen nur an Farben; ein Saum nur, wenn er genug an
     * Farben grenzt. −1 = bleibt.
     */
    private static int target(int c, int k, int[] parent, int[] value, long[] area, int[] nextMember,
                              Adjacency adj, long[] acc, int[] touched) {
        int nt = 0;
        long total = 0;
        long toColor = 0;
        for (int mem = c; mem >= 0; mem = nextMember[mem]) {
            for (int e = adj.start[mem]; e < adj.start[mem + 1]; e++) {
                int r = Components.find(parent, adj.other[e]);
                if (r == c) {
                    continue;
                }
                int len = adj.len[e];
                if (acc[r] == 0) {
                    touched[nt++] = r;
                }
                acc[r] += len;
                total += len;
                if (value[r] >= 0) {
                    toColor += len;
                }
            }
        }
        int best = -1;
        for (int i = 0; i < nt; i++) {
            int r = touched[i];
            boolean allowed = k == SPECK || value[r] >= 0;
            if (allowed && (best < 0 || acc[r] > acc[best]
                    || (acc[r] == acc[best] && (area[r] > area[best] || (area[r] == area[best] && r < best))))) {
                best = r;
            }
        }
        for (int i = 0; i < nt; i++) {
            acc[touched[i]] = 0;
        }
        if (k == SEAM && toColor < SEAM_SHARE * total) {
            return -1;
        }
        return best;
    }

    /** Gemeinsame Grenzlängen (Anzahl 4er-Nachbarpaare) zwischen Komponenten, als CSR-Listen. */
    static final class Adjacency {
        final int[] start;
        final int[] other;
        final int[] len;

        private Adjacency(int[] start, int[] other, int[] len) {
            this.start = start;
            this.other = other;
            this.len = len;
        }

        static Adjacency of(Components cc, int w, int h) {
            int[] id = cc.id;
            LongIntMap pairs = new LongIntMap(Math.max(64, cc.count * 4));
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int p = row + x;
                    int a = id[p];
                    if (x + 1 < w && id[p + 1] != a) {
                        pairs.add(key(a, id[p + 1]), 1);
                    }
                    if (y + 1 < h && id[p + w] != a) {
                        pairs.add(key(a, id[p + w]), 1);
                    }
                }
            }
            long[] keys = pairs.sortedKeys();
            int[] start = new int[cc.count + 1];
            for (long key : keys) {
                start[(int) (key >>> 32) + 1]++;
                start[(int) key + 1]++;
            }
            for (int c = 0; c < cc.count; c++) {
                start[c + 1] += start[c];
            }
            int[] fill = java.util.Arrays.copyOf(start, cc.count);
            int[] other = new int[2 * keys.length];
            int[] len = new int[2 * keys.length];
            for (long key : keys) {
                int a = (int) (key >>> 32);
                int b = (int) key;
                int l = pairs.get(key);
                other[fill[a]] = b;
                len[fill[a]++] = l;
                other[fill[b]] = a;
                len[fill[b]++] = l;
            }
            return new Adjacency(start, other, len);
        }

        private static long key(int a, int b) {
            return a < b ? ((long) a << 32) | b : ((long) b << 32) | a;
        }
    }
}
