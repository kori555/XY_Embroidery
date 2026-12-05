package stick.image;

import stick.raster.Grid;
import stick.settings.ColorMode;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Ergebnis von {@link Prepare}: alles, was am Original entschieden wurde, und wie der
 * Motivausschnitt auf das Arbeitsraster fällt.
 *
 * <p>Die Felder sind nach dem Bau unveränderlich; die paketinternen Felder (Pixel und Masken
 * des Originals) liest nur die Farbzerlegung.</p>
 */
public final class Prepared {

    final int[] argb;
    final int srcW;
    final int srcH;
    final Background background;
    /** Stickbare Pixel des Originals (nach Modus: Schwelle bzw. Hintergrund entfernt). */
    final boolean[] fg;

    public final ColorMode suggestedMode;
    public final ColorMode modeUsed;
    /** Einfarbig: Schwelle („dunkel ⇔ Luma &lt; Schwelle"), sonst −1. */
    public final int threshold;
    /** Motivausschnitt im Original (Pixel). */
    public final Rectangle trim;
    /** Tatsächliche Größe der Arbeitsfläche. */
    public final double widthMm;
    public final double heightMm;
    public final Grid grid;
    /** Arbeitspixel je Originalpixel, waagerecht und senkrecht. */
    final double sx;
    final double sy;
    /** Lage der linken oberen Motivecke im Arbeitsraster (Pixel; negativ beim Ausfüllen). */
    final double ox;
    final double oy;
    /** Vorschau: das Original (mit Hintergrund) im Arbeitsraster. */
    public final BufferedImage working;
    public final List<String> notes;
    /** Hinweise vor dem Zuschnitt (Hintergrund, Modus) — Grundlage für {@link Prepare#retrim}. */
    final List<String> baseNotes;

    Prepared(int[] argb, int srcW, int srcH, Background background, boolean[] fg, ColorMode suggestedMode,
             ColorMode modeUsed, int threshold, Rectangle trim, double widthMm, double heightMm, Grid grid,
             double[] placement, BufferedImage working, List<String> baseNotes, List<String> notes) {
        this.argb = argb;
        this.srcW = srcW;
        this.srcH = srcH;
        this.background = background;
        this.fg = fg;
        this.suggestedMode = suggestedMode;
        this.modeUsed = modeUsed;
        this.threshold = threshold;
        this.trim = trim;
        this.widthMm = widthMm;
        this.heightMm = heightMm;
        this.grid = grid;
        this.sx = placement[0];
        this.sy = placement[1];
        this.ox = placement[2];
        this.oy = placement[3];
        this.working = working;
        this.notes = List.copyOf(notes);
        this.baseNotes = List.copyOf(baseNotes);
    }

    /** Erkannte oder vorgegebene Hintergrundfarbe, {@code null} ohne (oder bei Transparenz). */
    public Integer backgroundRgb() {
        return background.rgb;
    }

    public boolean transparentBackground() {
        return background.transparent;
    }
}
