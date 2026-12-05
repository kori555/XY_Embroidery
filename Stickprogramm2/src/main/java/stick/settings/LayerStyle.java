package stick.settings;

/**
 * Wie eine Farbebene gestickt wird: Stichart, Reihen, Stiche, Unterlage, Rand.
 *
 * <p>Alle Längen in Millimetern. Die Voreinstellungen passen zur Maschine
 * (höchstens 3,5 mm Rahmenweg je Stich bei 600 Stichen/min) und zu normalem
 * 40er-Stickgarn (0,4 mm Fadenbreite).</p>
 */
public final class LayerStyle {

    public FillType fill = FillType.AUTO;

    // ---------------------------------------------------------------- Reihen
    /** Reihenwinkel in Grad, gegen den Uhrzeigersinn ab der Waagerechten (Bildsicht). */
    public double angleDeg = 45;
    /** Zweiter Winkel, nur für {@link FillType#CROSS}. */
    public double angle2Deg = 135;
    /** Reihenabstand; 0,4 mm deckt normales Garn. */
    public double spacingMm = 0.4;
    /** Stichlänge in den Reihen. */
    public double stitchMm = 3.0;
    /** Versatz der Einstiche: nach so vielen Reihen wiederholt sich das Muster. */
    public int stagger = 4;
    /** Zugausgleich: jede Reihe wird an beiden Enden um so viel verlängert. */
    public double pullCompMm = 0.2;

    // ------------------------------------------------------- Muster-Parameter
    /** Wellen/Zickzack: Ausschlag. */
    public double waveAmpMm = 1.5;
    /** Wellen/Zickzack: Wellenlänge. */
    public double waveLengthMm = 10;
    /** Fluss: Größe der Strukturen. */
    public double noiseScaleMm = 12;
    /** Fluss: Stärke der Verbiegung. */
    public double noiseAmpMm = 2.5;
    /** Startwert für Zufallsmuster — gleicher Wert, gleiches Ergebnis. */
    public long seed = 1;

    // -------------------------------------------------------------- Unterlage
    public UnderlayType underlay = UnderlayType.NONE;
    /** Abstand der Unterlage vom Rand, damit sie nirgends hervorschaut. */
    public double underlayInsetMm = 0.6;
    public double underlaySpacingMm = 2.0;
    /** Winkel der Flächenunterlage relativ zur Deckfüllung. */
    public double underlayAngleOffsetDeg = 90;

    // ------------------------------------------------------------------- Rand
    public OutlineType outline = OutlineType.NONE;
    /** Breite des Satinrands. */
    public double outlineWidthMm = 1.5;

    // ------------------------------------------------ Linien, Satin, Automatik
    /** Stichlänge für Laufstiche (Mittellinie, Kontur). */
    public double runStitchMm = 2.0;
    /** 1 = einfacher Laufstich, 3 = Dreifachstich (vor, zurück, vor). */
    public int runRepeats = 1;
    /** Abstand der Satinstiche entlang der Säule. */
    public double satinSpacingMm = 0.4;
    /**
     * Automatik: Striche schmaler als dies werden als Mittellinie gestickt, breitere als
     * Satin. Ein Laufstich deckt 0,4 mm; ab etwa 0,8 mm Strichbreite gibt eine
     * Satinsäule in Strichbreite das Bild treuer wieder.
     */
    public double centerlineMaxWidthMm = 0.8;
    /** Automatik: längliche Flächen schmaler als dies werden als Satin gestickt. */
    public double satinMaxWidthMm = 5.0;

    public LayerStyle copy() {
        LayerStyle c = new LayerStyle();
        c.fill = fill;
        c.angleDeg = angleDeg;
        c.angle2Deg = angle2Deg;
        c.spacingMm = spacingMm;
        c.stitchMm = stitchMm;
        c.stagger = stagger;
        c.pullCompMm = pullCompMm;
        c.waveAmpMm = waveAmpMm;
        c.waveLengthMm = waveLengthMm;
        c.noiseScaleMm = noiseScaleMm;
        c.noiseAmpMm = noiseAmpMm;
        c.seed = seed;
        c.underlay = underlay;
        c.underlayInsetMm = underlayInsetMm;
        c.underlaySpacingMm = underlaySpacingMm;
        c.underlayAngleOffsetDeg = underlayAngleOffsetDeg;
        c.outline = outline;
        c.outlineWidthMm = outlineWidthMm;
        c.runStitchMm = runStitchMm;
        c.runRepeats = runRepeats;
        c.satinSpacingMm = satinSpacingMm;
        c.centerlineMaxWidthMm = centerlineMaxWidthMm;
        c.satinMaxWidthMm = satinMaxWidthMm;
        return c;
    }
}
