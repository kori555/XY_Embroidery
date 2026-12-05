package stick.settings;

/**
 * Einstellungen für eine einzelne Farbebene, die vom Standard abweichen.
 *
 * <p>Zugeordnet wird über {@link #rgb}, die Farbe aus der Bildanalyse — nicht über
 * die Position in der Liste, denn die ändert sich, sobald sich die Farbanzahl
 * ändert. Passt keine Ebene mehr, bleibt die Abweichung wirkungslos.</p>
 */
public final class LayerOverride {

    /** Farbe der Ebene aus der Analyse (0xRRGGBB) — der Schlüssel. */
    public int rgb;
    /** Wird die Ebene gestickt? */
    public boolean enabled = true;
    /** Position in der Stickreihenfolge; negativ = automatisch (größte Fläche zuerst). */
    public int order = -1;
    /** Garnfarbe für Vorschau und Datei (0xRRGGBB); negativ = Analysefarbe. */
    public int threadRgb = -1;
    /** Anzeigename, z. B. „Madeira 1147"; leer = Hex-Wert. */
    public String name = "";
    /** Eigener Stil; {@code null} = Standardstil aus {@link Settings#style}. */
    public LayerStyle style;

    public LayerOverride copy() {
        LayerOverride c = new LayerOverride();
        c.rgb = rgb;
        c.enabled = enabled;
        c.order = order;
        c.threadRgb = threadRgb;
        c.name = name;
        c.style = style == null ? null : style.copy();
        return c;
    }
}
