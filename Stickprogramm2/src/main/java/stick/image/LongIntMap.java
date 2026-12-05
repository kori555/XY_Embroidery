package stick.image;

import java.util.Arrays;

/**
 * Zähler mit {@code long}-Schlüsseln ≥ 0 (offene Adressierung) — für Grenzlängen zwischen
 * Komponenten, ohne je Pixelpaar ein Objekt anzulegen.
 */
final class LongIntMap {

    private long[] keys;
    private int[] vals;
    private int size;

    LongIntMap(int expected) {
        int cap = Integer.highestOneBit(Math.max(16, expected * 2) - 1) << 1;
        keys = new long[cap];
        vals = new int[cap];
        Arrays.fill(keys, -1);
    }

    void add(long key, int delta) {
        int mask = keys.length - 1;
        int i = slot(key, mask);
        while (keys[i] != -1 && keys[i] != key) {
            i = (i + 1) & mask;
        }
        if (keys[i] == -1) {
            keys[i] = key;
            if (++size * 2 > keys.length) {
                vals[i] = delta;
                grow();
                return;
            }
        }
        vals[i] += delta;
    }

    int get(long key) {
        int mask = keys.length - 1;
        int i = slot(key, mask);
        while (keys[i] != -1) {
            if (keys[i] == key) {
                return vals[i];
            }
            i = (i + 1) & mask;
        }
        return 0;
    }

    /** Alle Schlüssel, aufsteigend sortiert. */
    long[] sortedKeys() {
        long[] out = new long[size];
        int k = 0;
        for (long key : keys) {
            if (key != -1) {
                out[k++] = key;
            }
        }
        Arrays.sort(out);
        return out;
    }

    private void grow() {
        long[] ok = keys;
        int[] ov = vals;
        keys = new long[ok.length * 2];
        vals = new int[ok.length * 2];
        Arrays.fill(keys, -1);
        int mask = keys.length - 1;
        for (int j = 0; j < ok.length; j++) {
            if (ok[j] != -1) {
                int i = slot(ok[j], mask);
                while (keys[i] != -1) {
                    i = (i + 1) & mask;
                }
                keys[i] = ok[j];
                vals[i] = ov[j];
            }
        }
    }

    private static int slot(long key, int mask) {
        long hsh = key * 0x9E3779B97F4A7C15L;
        return (int) (hsh ^ (hsh >>> 32)) & mask;
    }
}
