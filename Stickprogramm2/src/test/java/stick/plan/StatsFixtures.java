package stick.plan;

import java.util.List;
import stick.stitch.Kind;

/**
 * Von Hand gebaute Pläne mit nachgerechneten Kennzahlen für {@link StatsTest},
 * {@link VisibilityTest} und {@link CoverageTest}.
 *
 * <p>Alle Lagen liegen auf dem 0,1-mm-Raster — wie nach {@code Safety} — und damit genau
 * auf den Zellmitten des Sichtbarkeitsrasters; die erwarteten Werte lassen sich so Zelle für
 * Zelle nachzählen (Tastpunkte alle 0,05 mm, Fadenradius 0,2 mm, Anschluss 0,3 mm).</p>
 */
final class StatsFixtures {

    static final int BLACK = 0x000000;
    static final int RED = 0xD01010;

    private StatsFixtures() {
    }

    /**
     * Zwei Farben, drei Inseln:
     * <ol>
     *   <li>Insel A (x 0…3, Reihen y 0…2 im Abstand 0,4): erste Reihe y = 0, dann eine
     *       Verbindung zurück <em>auf</em> dieser Reihe nach (0, 0) — obenauf außer den ersten
     *       0,3 mm (Anschluss) — und senkrecht nach (0, 2) unter die noch fehlenden Reihen:
     *       die ersten 0,15 mm liegen noch auf Reihe 1 (Zellen y = 0 und 0,1), der Rest wird
     *       von den Reihen y = 2,0 … 0,4 verdeckt, die danach von unten nach oben folgen.
     *       TRAVEL: verdeckt 0,3 + 1,85 = 2,15; obenauf 2,7 + 0,15 = 2,85.</li>
     *   <li>Brücke (3, 0,4) → (5, 0,4) → (7, 0,4) über freien Stoff zu Insel B (x 7…10):
     *       0,25 mm Anschluss, 0,25 mm unter der ersten Reihe von B, 2,5 mm unter der roten
     *       Reihe (4…6, 0,4), die als letzte Farbe kommt; blank bleiben 3,3…3,7 und 6,3…6,7,
     *       also 1,0 mm. BRIDGE: verdeckt 3,0; blank 1,0.</li>
     *   <li>Schnitt nach B, gekurbelter Sprung 20 mm zu Insel C (eine Reihe 30…33), dann
     *       Farbwechsel, gekurbelter Sprung zurück und eine rote Reihe über die Brücke.</li>
     * </ol>
     */
    static Plan demo() {
        StitchList s = new StitchList();
        s.add(StitchList.JUMP, 0, 0, Kind.PAUSE_TRAVEL, 0);               // 0 Anfang
        s.stitch(3, 0, Kind.FILL, 0);                                        // 1 Reihe y = 0
        s.stitch(0, 0, Kind.TRAVEL, 0);                                      // 2 zurück auf Reihe 1
        s.stitch(0, 2.0, Kind.TRAVEL, 0);                                    // 3 unter die Reihen
        double[][] rowsA = {{3, 2.0}, {3, 1.6}, {0, 1.6}, {0, 1.2}, {3, 1.2}, {3, 0.8}, {0, 0.8}, {0, 0.4},
                {3, 0.4}};
        for (double[] p : rowsA) {                                          // 4…12
            s.stitch(p[0], p[1], Kind.FILL, 0);
        }
        s.stitch(5, 0.4, Kind.BRIDGE, 0);                                    // 13
        s.stitch(7, 0.4, Kind.BRIDGE, 0);                                    // 14
        double[][] rowsB = {{10, 0.4}, {10, 0.8}, {7, 0.8}, {7, 1.2}, {10, 1.2}};
        for (double[] p : rowsB) {                                          // 15…19
            s.stitch(p[0], p[1], Kind.FILL, 0);
        }
        s.add(StitchList.TRIM, 10, 1.2, Kind.PAUSE_TRAVEL, 0);              // 20
        s.add(StitchList.JUMP, 30, 1.2, Kind.PAUSE_TRAVEL, 0);              // 21 gekurbelt, 20 mm
        s.stitch(33, 1.2, Kind.FILL, 0);                                     // 22 Insel C
        s.add(StitchList.COLOR_CHANGE, 33, 1.2, Kind.PAUSE_TRAVEL, 1);      // 23
        s.add(StitchList.JUMP, 4, 0.4, Kind.PAUSE_TRAVEL, 1);               // 24 gekurbelt
        s.stitch(6, 0.4, Kind.FILL, 1);                                      // 25 rote Reihe
        s.add(StitchList.END, 6, 0.4, Kind.PAUSE_TRAVEL, 1);                // 26
        return new Plan(s, List.of(new Plan.Thread(BLACK, "Schwarz", 0), new Plan.Thread(RED, "Rot", 1)));
    }

    /** Länge des gekurbelten Sprungs nach dem Farbwechsel in {@link #demo()}. */
    static double colorChangeJumpMm() {
        return Math.hypot(29, 0.8);
    }
}
