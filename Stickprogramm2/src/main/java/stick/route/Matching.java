package stick.route;

import java.util.Arrays;

/**
 * Paarung einer geraden Knotenmenge mit kleiner Gesamtlänge — für den
 * Briefträgerweg der Mittellinie (ungerade Knoten paaren, die Paare verdoppeln).
 *
 * <p>Bis {@link #EXACT_MAX} Knoten exakt (dynamische Programmierung über Teilmengen,
 * 2<sup>n</sup>·n Schritte) — das ist der häufige Fall: Ein Strichzug hat meist nur
 * eine Handvoll Enden und Verzweigungen. Darüber gierig nach aufsteigenden Kosten,
 * danach 2-opt: Zwei Paare (a,b), (c,d) werden getauscht, wenn (a,c)+(b,d) oder
 * (a,d)+(b,c) billiger ist — bis nichts mehr besser wird (höchstens
 * {@link #MAX_ROUNDS} Durchläufe). Kein Blossom-Verfahren, aber nie schlechter als die
 * gierige Lösung. Gleichstände entscheiden die Knotennummern: deterministisch.</p>
 */
public final class Matching {

    /** Kosten zwischen zwei Knoten; muss symmetrisch sein. */
    @FunctionalInterface
    public interface Cost {
        double of(int i, int j);
    }

    /** Obergrenze der 2-opt-Durchläufe (statt Zeitbudget, für Determinismus). */
    public static final int MAX_ROUNDS = 50;
    /** Bis zu dieser Knotenzahl wird exakt gepaart (2^16 Teilmengen, rund 1 ms). */
    public static final int EXACT_MAX = 16;

    private Matching() {
    }

    /** Wie {@link #minWeightPairs(int, Cost)} mit einer Kostenmatrix. */
    public static int[] minWeightPairs(int n, double[][] cost) {
        return minWeightPairs(n, (i, j) -> cost[i][j]);
    }

    /**
     * Paart die Knoten 0..n−1 (n gerade).
     *
     * @return {@code mate[i]} = Partner von i
     */
    public static int[] minWeightPairs(int n, Cost cost) {
        if (n % 2 != 0) {
            throw new IllegalArgumentException("Ungerade Knotenzahl " + n + " lässt sich nicht paaren");
        }
        if (n <= EXACT_MAX) {
            return exact(n, cost);
        }
        int[] mate = greedy(n, cost);
        improve(n, mate, cost);
        return mate;
    }

    /**
     * Exakte Paarung: {@code best[s]} = billigste Paarung der Knotenmenge s, wobei
     * der kleinste noch freie Knoten stets als Nächster gepaart wird — so entsteht
     * jede Paarung genau einmal.
     */
    private static int[] exact(int n, Cost cost) {
        double[][] c = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                c[i][j] = cost.of(i, j);
            }
        }
        int full = (1 << n) - 1;
        double[] best = new double[full + 1];
        byte[] pairI = new byte[full + 1];
        byte[] pairJ = new byte[full + 1];
        Arrays.fill(best, Double.POSITIVE_INFINITY);
        best[0] = 0;
        for (int s = 0; s < full; s++) {
            if (best[s] == Double.POSITIVE_INFINITY) {
                continue;
            }
            int i = Integer.numberOfTrailingZeros(~s);
            for (int j = i + 1; j < n; j++) {
                if ((s & (1 << j)) == 0) {
                    int t = s | (1 << i) | (1 << j);
                    double v = best[s] + c[i][j];
                    if (v < best[t]) {
                        best[t] = v;
                        pairI[t] = (byte) i;
                        pairJ[t] = (byte) j;
                    }
                }
            }
        }
        int[] mate = new int[n];
        for (int t = full; t != 0; t ^= (1 << pairI[t]) | (1 << pairJ[t])) {
            mate[pairI[t]] = pairJ[t];
            mate[pairJ[t]] = pairI[t];
        }
        return mate;
    }

    /**
     * Gierige Paarung (billigstes freies Paar zuerst) über eine Kette nächster
     * Nachbarn: Folgt man von einem Knoten aus immer dem billigsten freien Nachbarn,
     * endet die Kette bei einem gegenseitig nächsten Paar — das auch die globale
     * Gier wählen würde. So genügt O(n) Speicher statt einer Liste aller n²/2 Paare.
     * Gleichstände entscheiden die Knotennummern.
     */
    private static int[] greedy(int n, Cost cost) {
        int[] mate = new int[n];
        Arrays.fill(mate, -1);
        int[] chain = new int[n];
        int top = 0;
        int scan = 0;
        int matched = 0;
        while (matched < n) {
            if (top == 0) {
                while (mate[scan] >= 0) {
                    scan++;
                }
                chain[top++] = scan;
            }
            int a = chain[top - 1];
            int b = -1;
            double bc = 0;
            for (int j = 0; j < n; j++) {
                if (j == a || mate[j] >= 0) {
                    continue;
                }
                double c = cost.of(a, j);
                if (b < 0 || c < bc || (c == bc && before(a, j, a, b))) {
                    b = j;
                    bc = c;
                }
            }
            if (top >= 2 && chain[top - 2] == b) {
                mate[a] = b;
                mate[b] = a;
                matched += 2;
                top -= 2;
            } else {
                chain[top++] = b;
            }
        }
        return mate;
    }

    /** Ordnet gleich teure Paare nach (kleinere, größere Knotennummer). */
    private static boolean before(int a, int b, int c, int d) {
        int lo1 = Math.min(a, b);
        int lo2 = Math.min(c, d);
        return lo1 != lo2 ? lo1 < lo2 : Math.max(a, b) < Math.max(c, d);
    }

    /** Summe der Paarkosten. */
    public static double total(int[] mate, Cost cost) {
        double s = 0;
        for (int i = 0; i < mate.length; i++) {
            if (i < mate[i]) {
                s += cost.of(i, mate[i]);
            }
        }
        return s;
    }

    private static void improve(int n, int[] mate, Cost cost) {
        int p = n / 2;
        int[] pa = new int[p];
        int[] pb = new int[p];
        double[] pc = new double[p];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (i < mate[i]) {
                pa[k] = i;
                pb[k] = mate[i];
                pc[k] = cost.of(i, mate[i]);
                k++;
            }
        }
        for (int round = 0; round < MAX_ROUNDS; round++) {
            boolean better = false;
            for (int x = 0; x < p; x++) {
                for (int y = x + 1; y < p; y++) {
                    int a = pa[x];
                    int b = pb[x];
                    int c = pa[y];
                    int d = pb[y];
                    double now = pc[x] + pc[y];
                    double ac = cost.of(a, c);
                    double bd = cost.of(b, d);
                    double ad = cost.of(a, d);
                    double bc = cost.of(b, c);
                    if (ac + bd < now - 1e-12 && ac + bd <= ad + bc) {
                        pb[x] = c;
                        pc[x] = ac;
                        pa[y] = b;
                        pc[y] = bd;
                        better = true;
                    } else if (ad + bc < now - 1e-12) {
                        pb[x] = d;
                        pc[x] = ad;
                        pb[y] = c;
                        pa[y] = b;
                        pc[y] = bc;
                        better = true;
                    }
                }
            }
            if (!better) {
                break;
            }
        }
        for (int x = 0; x < p; x++) {
            mate[pa[x]] = pb[x];
            mate[pb[x]] = pa[x];
        }
    }
}
