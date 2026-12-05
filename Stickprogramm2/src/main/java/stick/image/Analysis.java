package stick.image;

import stick.raster.Grid;
import stick.settings.ColorMode;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Ergebnis von {@link Analyzer#analyze}: die Farbflächen im Arbeitsraster und alles, was
 * dabei am Bild entschieden wurde. Die Einstellungen bleiben unberührt — was die Oberfläche
 * anzeigen will (echte Höhe, erkannte Hintergrundfarbe, benutzte Schwelle), steht hier.
 */
public final class Analysis {

    /** Das Original (mit Hintergrund) im Arbeitsraster, als Unterlage der Vorschau. */
    public final BufferedImage working;
    /** Arbeitsraster, Ursprung (0, 0). */
    public final Grid grid;
    /** Tatsächliche Größe der Arbeitsfläche; bei festem Seitenverhältnis folgt die Höhe dem Motiv. */
    public final double widthMm;
    public final double heightMm;
    public final LabelMap labels;
    public final ColorMode modeUsed;
    /** Was die Automatik für dieses Bild wählen würde. */
    public final ColorMode suggestedMode;
    /** Einfarbig: benutzte Schwelle („gestickt ⇔ Luma &lt; Schwelle“, bei Umkehr ≥), sonst −1. */
    public final int thresholdUsed;
    /**
     * Erkannte oder vorgegebene Hintergrundfarbe 0xRRGGBB (entfernt, außer bei „Hell statt dunkel“
     * im Einfarbmodus), {@code null} ohne (oder bei Transparenz).
     */
    public final Integer backgroundRgb;
    public final boolean transparentBackground;
    /** Motivausschnitt im Original (Pixel). */
    public final Rectangle trim;
    /** Hinweise auf Deutsch, in der Reihenfolge der Schritte. */
    public final List<String> notes;
    /** Aufgelöste Übergangsfarben (Kantenglättung zwischen zwei Farben) und ihre Pixel (Original). */
    public final int rampColors;
    public final int rampPixels;
    public final Cleanup.Stats cleanup;

    Analysis(Prepared p, LabelMap labels, Quantizer.Result q, Cleanup.Stats cleanup, List<String> notes) {
        this.working = p.working;
        this.grid = p.grid;
        this.widthMm = p.widthMm;
        this.heightMm = p.heightMm;
        this.labels = labels;
        this.modeUsed = p.modeUsed;
        this.suggestedMode = p.suggestedMode;
        this.thresholdUsed = p.threshold;
        this.backgroundRgb = p.backgroundRgb();
        this.transparentBackground = p.transparentBackground();
        this.trim = new Rectangle(p.trim);
        this.notes = List.copyOf(notes);
        this.rampColors = q.rampColors;
        this.rampPixels = q.rampPixels;
        this.cleanup = cleanup;
    }
}
