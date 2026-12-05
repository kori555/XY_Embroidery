package stick.settings;

/**
 * Ein Stickrahmen: nutzbare Innenfläche und Radius der abgerundeten Ecken (mm).
 *
 * <p>Der Eintrag {@link Hoops#CUSTOM} steht für frei eingegebene Maße; seine Größe ist nur
 * ein Startwert.</p>
 */
public record Hoop(String name, double widthMm, double heightMm, double cornerMm) {

    public boolean isCustom() {
        return Hoops.CUSTOM.equals(name);
    }

    /** Überträgt Name und Maße auf die Maschine. */
    public void applyTo(Machine m) {
        m.hoopName = name;
        m.hoopWidthMm = widthMm;
        m.hoopHeightMm = heightMm;
        m.hoopCornerMm = cornerMm;
    }
}
