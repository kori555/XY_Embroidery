package stick.settings;

import java.util.ArrayList;
import java.util.List;

/**
 * Alle Einstellungen einer Umwandlung — was der Nutzer eingibt, nichts Abgeleitetes.
 *
 * <p>Die Pipeline schreibt nie in dieses Objekt zurück; abgeleitete Werte (echte
 * Höhe nach dem Zuschnitt, erkannter Hintergrund, Otsu-Schwelle) stehen in den
 * Ergebnissen der jeweiligen Stufe. Wer ein Objekt an einen Hintergrund-Thread
 * gibt, übergibt eine {@link #copy()}.</p>
 */
public final class Settings {

    public static final double MIN_MM = 5.0;
    public static final double MAX_MM = 1000.0;
    /** Obergrenze der Arbeitsauflösung (Pixel je Kante) — eine Rechengrenze, keine Größengrenze. */
    public static final int MAX_PX = 2400;

    // --------------------------------------------------------- Größe und Bild
    public double widthMm = 80;
    /** Nur wirksam ohne {@link #keepAspect}. */
    public double heightMm = 80;
    public boolean keepAspect = true;
    /** Leeren Rand vor dem Skalieren wegschneiden, damit die Größe das Motiv meint. */
    public boolean trimBorder = true;
    public FitMode fit = FitMode.CONTAIN;

    // ------------------------------------------------------------------ Farben
    public ColorMode colorMode = ColorMode.AUTO;
    /** Garnfarben im Modus {@link ColorMode#MULTI} (2–12). */
    public int colorCount = 4;
    public boolean autoThreshold = true;
    /** Schwelle 0–255 im Modus {@link ColorMode#MONO}; dunkler wird gestickt. */
    public int threshold = 128;
    /** Helle statt dunkle Flächen sticken (weiße Grafik auf dunklem Grund). */
    public boolean invert = false;
    public boolean removeBackground = true;
    /** Hintergrundfarbe 0xRRGGBB; {@code null} = automatisch aus dem Bildrand. */
    public Integer backgroundRgb = null;
    /** Toleranz der Hintergrunderkennung als Farbabstand ΔE (Lab). */
    public double backgroundTolerance = 20;
    /** Kleinere Flecken werden der Nachbarfarbe zugeschlagen (mm²). */
    public double minAreaMm2 = 0.8;
    /** Schmalere Säume (Kantenglättung) werden der Nachbarfarbe zugeschlagen (mm). */
    public double minWidthMm = 0.3;
    /** So weit reicht eine Farbe unter die später gestickten Nachbarfarben (gegen Lücken). */
    public double overlapMm = 0.3;

    // ------------------------------------------------------ Maschine und Stil
    public Machine machine = new Machine();
    /** Standardstil aller Ebenen. */
    public LayerStyle style = new LayerStyle();
    /** Abweichungen einzelner Ebenen. */
    public List<LayerOverride> layers = new ArrayList<>();

    /** Die Abweichung für eine Ebene mit dieser Analysefarbe, oder {@code null}. */
    public LayerOverride overrideFor(int rgb) {
        for (LayerOverride o : layers) {
            if ((o.rgb & 0xFFFFFF) == (rgb & 0xFFFFFF)) {
                return o;
            }
        }
        return null;
    }

    /** Wirksamer Stil einer Ebene mit dieser Analysefarbe. */
    public LayerStyle styleFor(int rgb) {
        LayerOverride o = overrideFor(rgb);
        return o != null && o.style != null ? o.style : style;
    }

    /**
     * Arbeitsauflösung in Pixeln je mm: 10 (0,1 mm je Pixel, die Auflösung der
     * Stickformate), bei großen Mustern weniger, damit das Arbeitsbild höchstens
     * {@link #MAX_PX} Pixel breit oder hoch wird. Das Muster wird dadurch nicht kleiner.
     */
    public double workingPxPerMm(double widthMm, double heightMm) {
        double longest = Math.max(widthMm, heightMm);
        return longest <= 0 ? 10.0 : Math.min(10.0, MAX_PX / longest);
    }

    /**
     * Prüft alle Werte gegen ihre Grenzen (auch Maschine, Stil und Ebenen).
     *
     * @return deutsche Fehlermeldungen; leer = in Ordnung
     */
    public List<String> validate() {
        return Schema.validate(this);
    }

    /**
     * Hinweise, die eine Umwandlung nicht verhindern — etwa eine Stichlänge über der
     * Maschinengrenze, die beim Sticken geteilt wird.
     */
    public List<String> warnings() {
        return Schema.hints(this);
    }

    public Settings copy() {
        Settings c = new Settings();
        c.widthMm = widthMm;
        c.heightMm = heightMm;
        c.keepAspect = keepAspect;
        c.trimBorder = trimBorder;
        c.fit = fit;
        c.colorMode = colorMode;
        c.colorCount = colorCount;
        c.autoThreshold = autoThreshold;
        c.threshold = threshold;
        c.invert = invert;
        c.removeBackground = removeBackground;
        c.backgroundRgb = backgroundRgb;
        c.backgroundTolerance = backgroundTolerance;
        c.minAreaMm2 = minAreaMm2;
        c.minWidthMm = minWidthMm;
        c.overlapMm = overlapMm;
        c.machine = machine.copy();
        c.style = style.copy();
        c.layers = new ArrayList<>();
        for (LayerOverride o : layers) {
            c.layers.add(o.copy());
        }
        return c;
    }
}
