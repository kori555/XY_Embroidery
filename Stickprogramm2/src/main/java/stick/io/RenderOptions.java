package stick.io;

/** Einstellungen für {@link PngRenderer}. */
public final class RenderOptions {

    /** Stofffarbe 0xRRGGBB; {@code null} = durchsichtiger Hintergrund. */
    public Integer fabricRgb = 0xF4F1EA;
    /**
     * Verbindungen (TRAVEL, BRIDGE, Pausen-Fahrt) grell überzeichnen und Sprünge
     * gestrichelt zeigen — zum Prüfen der Wegeführung. Ohne diese Option sieht das
     * Bild aus wie das fertige Stück: Verbindungen sind normaler Faden, Sprünge
     * sind abgeschnitten.
     */
    public boolean highlightConnectors;
    /** Jeden Einstich als kleinen Punkt zeigen. */
    public boolean needlePoints;
    /** Rand um das Muster in mm. */
    public double marginMm = 2.0;

    public static RenderOptions defaults() {
        return new RenderOptions();
    }
}
