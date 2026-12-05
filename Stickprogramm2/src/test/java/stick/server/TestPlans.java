package stick.server;

import java.util.List;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;

/**
 * Von Hand gebaute Pläne für Server- und Kommandozeilentests, solange (und unabhängig davon,
 * ob) der echte Planer verfügbar ist.
 */
public final class TestPlans {

    private TestPlans() {
    }

    /**
     * Zwei Farben: ein 20-mm-Quadrat und ein 10-mm-Quadrat, Stiche ≤ 2 mm, Farbwechsel mit
     * Sprung dazwischen. {@code over} &gt; 0 setzt einen Stich dieser Länge ein (für Prüfungsfehler).
     */
    public static Plan squares(double over) {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 10, 10, Kind.PAUSE_TRAVEL, 0);
        square(s, 10, 10, 20, 0);
        if (over > 0) {
            s.stitch(10 + over, 10, Kind.FILL, 0);
            s.stitch(10, 10, Kind.FILL, 0);
        }
        s.add(StitchList.COLOR_CHANGE, 10, 10, Kind.FILL, 0);
        s.add(StitchList.JUMP, 25, 15, Kind.PAUSE_TRAVEL, 1);
        s.add(StitchList.JUMP, 40, 20, Kind.PAUSE_TRAVEL, 1);
        square(s, 40, 20, 10, 1);
        s.add(StitchList.END, 40, 20, Kind.FILL, 1);
        return new Plan(s, List.of(new Plan.Thread(0x1A1A1A, "Schwarz", 0), new Plan.Thread(0xC0392B, "Rot", 1)));
    }

    /** Quadrat ab (x, y) im Uhrzeigersinn, Seitenlänge {@code a}, Stiche von 2 mm. */
    private static void square(StitchList s, double x, double y, double a, int layer) {
        double[][] corners = {{x + a, y}, {x + a, y + a}, {x, y + a}, {x, y}};
        double cx = x;
        double cy = y;
        for (double[] c : corners) {
            int n = (int) Math.ceil(Math.max(Math.abs(c[0] - cx), Math.abs(c[1] - cy)) / 2.0);
            for (int i = 1; i <= n; i++) {
                s.stitch(cx + (c[0] - cx) * i / n, cy + (c[1] - cy) * i / n, Kind.FILL, layer);
            }
            cx = c[0];
            cy = c[1];
        }
    }
}
