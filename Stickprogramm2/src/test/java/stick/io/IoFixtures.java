package stick.io;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;

/** Testpläne für die Schreiber — geteilt von den Tests und {@link RoundtripDump}. */
final class IoFixtures {

    private IoFixtures() {
    }

    /** Bytes [from, to) als Kleinbuchstaben-Hex (wie Pythons {@code bytes.hex()}). */
    static String hex(byte[] b, int from, int to) {
        StringBuilder sb = new StringBuilder(2 * (to - from));
        for (int i = from; i < to; i++) {
            sb.append(Character.forDigit((b[i] >> 4) & 0xF, 16)).append(Character.forDigit(b[i] & 0xF, 16));
        }
        return sb.toString();
    }

    static Plan plan(StitchList s, int... rgb) {
        List<Plan.Thread> threads = new ArrayList<>();
        for (int i = 0; i < rgb.length; i++) {
            threads.add(new Plan.Thread(rgb[i], "Garn " + (i + 1), i));
        }
        return new Plan(s, threads);
    }

    /** Stiche von a nach b in gleichen Schritten ≤ step (a selbst nur, wenn {@code withStart}). */
    static void run(StitchList s, double ax, double ay, double bx, double by, double step, boolean withStart,
                    byte kind, int layer) {
        int n = Math.max(1, (int) Math.ceil(Math.max(Math.abs(bx - ax), Math.abs(by - ay)) / step));
        for (int i = withStart ? 0 : 1; i <= n; i++) {
            s.stitch(ax + (bx - ax) * i / n, ay + (by - ay) * i / n, kind, layer);
        }
    }

    /** Vernähen [q, at, q, at] rückwärts entlang der Richtung (dx, dy). */
    static void tie(StitchList s, double x, double y, double dx, double dy, int layer) {
        double len = Math.hypot(dx, dy);
        double qx = x + dx / len * 0.8;
        double qy = y + dy / len * 0.8;
        s.stitch(qx, qy, Kind.TIE, layer);
        s.stitch(x, y, Kind.TIE, layer);
        s.stitch(qx, qy, Kind.TIE, layer);
        s.stitch(x, y, Kind.TIE, layer);
    }

    /** Pause wie die Planung sie schreibt: TRIM, JUMP-Einträge je ≤ 12,1 mm (oder einer, wenn {@code single}). */
    static void pauseTo(StitchList s, byte pause, double x, double y, boolean single, int layer) {
        int last = s.size() - 1;
        double fx = s.x(last);
        double fy = s.y(last);
        s.add(pause, fx, fy, Kind.FILL, layer);
        int n = single ? 1 : Math.max(1, (int) Math.ceil(Math.max(Math.abs(x - fx), Math.abs(y - fy)) / 12.1));
        for (int i = 1; i <= n; i++) {
            s.add(StitchList.JUMP, fx + (x - fx) * i / n, fy + (y - fy) * i / n, Kind.PAUSE_TRAVEL, layer);
        }
    }

    /** Die Testpläne für den Abgleich mit pyembroidery, in fester Reihenfolge. */
    static Map<String, Plan> roundtripPlans() {
        Map<String, Plan> m = new LinkedHashMap<>();

        StitchList lines = new StitchList();
        run(lines, 5, 5, 65, 5, 3.0, true, Kind.RUN, 0);
        run(lines, 65, 5, 65, 45, 3.0, false, Kind.RUN, 0);
        run(lines, 65, 45, 5, 45, 2.5, false, Kind.RUN, 0);
        lines.add(StitchList.END, 5, 45, Kind.RUN, 0);
        m.put("lines", plan(lines, 0x000000));

        StitchList zig = new StitchList();
        for (int i = 0; i <= 60; i++) {
            zig.stitch(10 + i * 0.4, 20 + ((i & 1) == 0 ? 0 : 3.4), Kind.SATIN, 0);
        }
        m.put("zigzag", plan(zig, 0x1F4E9A));

        StitchList cc = new StitchList();
        tie(cc, 0, 0, 1, 0, 0);
        run(cc, 0, 0, 30, 0, 3.0, false, Kind.FILL, 0);
        tie(cc, 30, 0, -1, 0, 0);
        pauseTo(cc, StitchList.COLOR_CHANGE, 30, 25, false, 1);
        tie(cc, 30, 25, -1, 0, 1);
        run(cc, 30, 25, 0, 25, 3.0, false, Kind.FILL, 1);
        tie(cc, 0, 25, 1, 0, 1);
        cc.add(StitchList.COLOR_CHANGE, 0, 25, Kind.FILL, 2);
        run(cc, 0, 25, 2, 28, 3.4, false, Kind.PAUSE_TRAVEL, 2);
        tie(cc, 2, 28, 1, 0, 2);
        run(cc, 2, 28, 20, 28, 3.0, false, Kind.RUN, 2);
        cc.add(StitchList.END, 20, 28, Kind.RUN, 2);
        m.put("colors2", plan(cc, 0xCC2222, 0x22AA22, 0x2222CC));

        StitchList tj = new StitchList();
        tie(tj, 0, 0, 1, 0, 0);
        run(tj, 0, 0, 10, 0, 2.0, false, Kind.FILL, 0);
        run(tj, 10, 0, 10, 1.6, 2.0, false, Kind.TRAVEL, 0);
        run(tj, 10, 1.6, 12, 3.2, 2.0, false, Kind.BRIDGE, 0);
        tie(tj, 12, 3.2, -1, 0, 0);
        pauseTo(tj, StitchList.TRIM, 47, 3.2, true, 0);
        tie(tj, 47, 3.2, 1, 0, 0);
        run(tj, 47, 3.2, 57, 3.2, 2.0, false, Kind.FILL, 0);
        tie(tj, 57, 3.2, -1, 0, 0);
        pauseTo(tj, StitchList.TRIM, 57, 38.2, false, 0);
        tie(tj, 57, 38.2, -1, 0, 0);
        run(tj, 57, 38.2, 50, 38.2, 2.0, false, Kind.FILL, 0);
        m.put("trimjump", plan(tj, 0x333333));

        StitchList lim = new StitchList();
        lim.stitch(0, 0, Kind.FILL, 0);
        lim.stitch(12.1, 0, Kind.FILL, 0);
        lim.stitch(12.1, -12.1, Kind.FILL, 0);
        lim.stitch(0, 0.0, Kind.FILL, 0);
        lim.add(StitchList.TRIM, 0, 0, Kind.FILL, 0);
        lim.add(StitchList.JUMP, 12.2, 0, Kind.PAUSE_TRAVEL, 0);
        lim.stitch(12.2, 0.5, Kind.FILL, 0);
        lim.add(StitchList.TRIM, 12.2, 0.5, Kind.FILL, 0);
        lim.add(StitchList.JUMP, 12.2, 24.7, Kind.PAUSE_TRAVEL, 0);
        lim.add(StitchList.JUMP, 36.5, 24.7, Kind.PAUSE_TRAVEL, 0);
        lim.stitch(36.5, 25, Kind.FILL, 0);
        lim.add(StitchList.END, 36.5, 25, Kind.FILL, 0);
        m.put("limits", plan(lim, 0x000000));

        StitchList neg = new StitchList();
        run(neg, -30, -20, -5, -2, 3.0, true, Kind.RUN, 0);
        run(neg, -5, -2, -28.35, -1.05, 3.0, false, Kind.RUN, 0);
        m.put("negative", plan(neg, 0x7B3F00));

        StitchList t3 = new StitchList();
        int[] rgb = {0xFFD700, 0x0A0A0A, 0x000000};
        for (int c = 0; c < 3; c++) {
            if (c > 0) {
                t3.add(StitchList.COLOR_CHANGE, t3.x(t3.size() - 1), t3.y(t3.size() - 1), Kind.FILL, c);
            }
            run(t3, c * 3.0, 0, c * 3.0 + 1, 20, 3.0, c == 0, Kind.FILL, c);
            run(t3, c * 3.0 + 1, 20, c * 3.0 + 3, 0, 3.0, false, Kind.FILL, c);
        }
        t3.add(StitchList.END, t3.x(t3.size() - 1), t3.y(t3.size() - 1), Kind.FILL, 2);
        m.put("threads3", plan(t3, rgb));
        return m;
    }
}
