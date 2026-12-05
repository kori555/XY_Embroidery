package stick.fill;

import java.util.Locale;

/**
 * Messwerte einer Tatami- oder Unterlagen-Lage, erhoben beim Sticken: Nur in dem
 * Moment, in dem eine Verbindung entsteht, weiß das Kostenraster, ob sie unter noch
 * offenen Reihen liegt (verdeckt), auf fertiger Naht (obenauf) oder auf Stoff (blank).
 */
final class TatamiStats {

    /**
     * Länge an jedem Ende einer Verbindung, die getrennt gezählt wird: Fadenradius plus
     * halbe Rasterzelle — so weit reicht die Genäht-Markierung der Reihe, an deren Ende
     * die Verbindung zwangsläufig beginnt.
     */
    static final double STUB_MM = 0.35;

    int rows;
    int turns;
    int travels;
    double rowMm;
    double turnMm;
    double travelMm;
    double hiddenMm;
    double onTopMm;
    double bareMm;
    /** Obenauf und blank ohne die Enden ({@link #STUB_MM}). */
    double bodyOnTopMm;
    double bodyBareMm;

    /** Verbindung mit ihrer Einordnung {verdeckt, obenauf, blank, …} (mm), ganz und ohne die Enden. */
    void travel(double[] cls, double[] body) {
        travels++;
        hiddenMm += cls[0];
        onTopMm += cls[1];
        bareMm += cls[2];
        travelMm += cls[0] + cls[1] + cls[2];
        bodyOnTopMm += body[1];
        bodyBareMm += body[2];
    }

    void add(TatamiStats o) {
        rows += o.rows;
        turns += o.turns;
        travels += o.travels;
        rowMm += o.rowMm;
        turnMm += o.turnMm;
        travelMm += o.travelMm;
        hiddenMm += o.hiddenMm;
        onTopMm += o.onTopMm;
        bareMm += o.bareMm;
        bodyOnTopMm += o.bodyOnTopMm;
        bodyBareMm += o.bodyBareMm;
    }

    /** Anteil der Verbindungslänge obenauf (0 ohne Verbindungen). */
    double onTopShare() {
        return travelMm > 0 ? onTopMm / travelMm : 0;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT,
                "Reihen %d (%.0f mm), Wenden %d (%.0f mm), Verbindungen %d: %.1f mm = verdeckt %.1f / obenauf %.1f"
                        + " (%.1f %%) / blank %.2f mm; ohne Enden obenauf %.1f / blank %.2f mm",
                rows, rowMm, turns, turnMm, travels, travelMm, hiddenMm, onTopMm, 100 * onTopShare(), bareMm,
                bodyOnTopMm, bodyBareMm);
    }
}
