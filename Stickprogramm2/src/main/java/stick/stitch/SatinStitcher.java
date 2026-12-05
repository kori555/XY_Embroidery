package stick.stitch;

/**
 * Satin-Zickzack zwischen zwei Schienen.
 *
 * <p>Der Faden springt abwechselnd von links nach rechts: L0, R0, L1, R1, … Jede
 * Bewegung („Sprosse"), deren Tschebyschew-Distanz die Maschinengrenze überschreitet,
 * wird geteilt. Die Teilungspunkte wandern von Sprosse zu Sprosse um den goldenen
 * Schnitt (wie {@code split_segment_stagger_phase} in Ink/Stitch und
 * {@code _split_long} im Backend), damit sie keine sichtbare Naht quer über die Säule
 * bilden. Der Versatz wird von der linken Schiene aus gemessen: Sprossen laufen
 * abwechselnd hin und zurück, und nur so liegen die Teilungspunkte benachbarter
 * Sprossen auch auf dem Stoff auseinander.</p>
 */
public final class SatinStitcher {

    private static final double GOLDEN = 0.6180339887498949;
    /**
     * Mindestspielraum für den Versatz (Anteil eines Stücks). Wäre die Sprosse fast
     * genau n Grenzlängen lang, könnten die Teilungspunkte kaum wandern — dann lieber
     * ein Stück mehr.
     */
    private static final double MIN_SLACK = 0.25;
    /** Größter Versatz der Teilungspunkte, als Anteil eines Stücks — hält Endstücke lang genug. */
    private static final double MAX_SHIFT = 0.5;
    private static final double EPS = 1e-9;

    private SatinStitcher() {
    }

    /**
     * Hängt L0, R0, L1, R1, … an {@code out} an. Ein Punkt, der mit dem vorigen
     * zusammenfällt (etwa L0 = letzter Punkt von {@code out}), wird nicht doppelt
     * eingestochen.
     *
     * @param n Anzahl der Schienenpaare (die Felder dürfen länger sein)
     */
    public static void zigzag(double[] lx, double[] ly, double[] rx, double[] ry, int n, double maxStepMm,
                              byte kind, StitchPath out) {
        for (int i = 0; i < n; i++) {
            moveTo(lx[i], ly[i], 2 * i, -1, maxStepMm, kind, out);
            moveTo(rx[i], ry[i], 2 * i + 1, 1, maxStepMm, kind, out);
        }
    }

    /**
     * Eine Sprosse zum Punkt q, bei Bedarf versetzt geteilt.
     *
     * @param dir +1: Sprosse läuft von links nach rechts, −1: zurück
     */
    private static void moveTo(double qx, double qy, int rung, int dir, double maxStep, byte kind,
                               StitchPath out) {
        if (out.isEmpty()) {
            out.add(qx, qy, kind);
            return;
        }
        double px = out.lastX();
        double py = out.lastY();
        double c = Math.max(Math.abs(qx - px), Math.abs(qy - py));
        if (c < 1e-6) {
            return;
        }
        if (c > maxStep) {
            int pieces = (int) Math.ceil(c / maxStep - EPS);
            double slack = pieces * maxStep / c - 1;
            if (slack < MIN_SLACK) {
                pieces++;
                slack = pieces * maxStep / c - 1;
            }
            double phi = rung * GOLDEN;
            phi -= Math.floor(phi);
            // Rückläufige Sprossen spiegeln den Versatz, damit er auf dem Stoff derselbe ist.
            double shift = dir * (2 * phi - 1) * Math.min(slack, MAX_SHIFT);
            for (int k = 1; k < pieces; k++) {
                double t = (k + shift) / pieces;
                out.add(px + t * (qx - px), py + t * (qy - py), kind);
            }
        }
        out.add(qx, qy, kind);
    }
}
