package stick.image;

import stick.raster.Grid;
import stick.settings.ColorMode;
import stick.settings.FitMode;
import stick.settings.Settings;
import stick.util.Cancel;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Vom Original zum Arbeitsraster: Hintergrund, Farbmodus, Randzuschnitt, Größe, Einpassung.
 *
 * <p>Alles wird am <b>Original</b> entschieden, und zwar genau einmal; die Einstellungen werden
 * nur gelesen. Der Randzuschnitt benutzt dasselbe Kriterium wie später die Farbzerlegung
 * (die Maske {@link Prepared#fg}) — er schneidet also nie etwas weg, das gestickt worden wäre.
 * Was erst das Aufräumen bei der endgültigen Größe entfernt, kann er nicht wissen; dafür schneidet
 * {@link Analyzer} mit {@link #stitchedTrim}/{@link #retrim} nach.</p>
 */
public final class Prepare {

    /** Helligkeitsspanne (Stufen), bis zu der eine Vorlage als ohne Gegensatz gilt (Rauschen, JPEG). */
    private static final int NO_CONTRAST_LUMA = 24;

    /** Ab diesem Anteil, um den das Gestickte kleiner ist als der Ausschnitt, wird neu zugeschnitten. */
    static final double RETRIM_SHARE = 0.01;

    private Prepare() {
    }

    public static Prepared prepare(BufferedImage original, Settings s, Cancel cancel) {
        int w = original.getWidth();
        int h = original.getHeight();
        int[] argb = original.getRGB(0, 0, w, h, null, 0, w);
        List<String> notes = new ArrayList<>();
        Background bg = Background.resolve(argb, w, h, s);
        boolean[] bgMask = bg.mask(argb);
        if (bg.rgb != null && !bg.userColor && allFree(bgMask)) {
            // Das ganze Bild hat die Randfarbe: Es ist selbst das Motiv (etwa eine einfarbige Fläche).
            bg = bg.withoutColor();
            bgMask = bg.mask(argb);
        }
        cancel.check();
        Tones.Result tones = Tones.analyze(Tones.histogram(argb), bg, bg.tolerance);
        ColorMode suggested = tones.twoTone ? ColorMode.MONO : ColorMode.MULTI;
        ColorMode mode = s.colorMode == ColorMode.AUTO ? suggested : s.colorMode;
        if (!(mode == ColorMode.MONO && s.invert && bg.rgb != null)) {
            backgroundNotes(bg, notes);
        }

        boolean[] fg = new boolean[w * h];
        int threshold = -1;
        if (mode == ColorMode.MONO) {
            threshold = monoMask(argb, bgMask, bg, tones, s, fg, notes);
        } else {
            for (int i = 0; i < fg.length; i++) {
                fg[i] = !bgMask[i];
            }
        }
        modeNotes(s.colorMode, suggested, mode, threshold, notes);
        cancel.check();

        Rectangle trim = s.trimBorder ? trimRect(fg, w, h, s) : new Rectangle(0, 0, w, h);
        return layout(original, argb, bg, fg, suggested, mode, threshold, trim, s, notes);
    }

    /**
     * Dieselbe Vorbereitung mit einem engeren Motivausschnitt {@code trim} (im Original, innerhalb
     * von {@code p.trim}) — Hintergrund, Modus und Maske bleiben, Größe und Lage folgen dem Ausschnitt.
     */
    static Prepared retrim(BufferedImage original, Prepared p, Rectangle trim, Settings s) {
        return layout(original, p.argb, p.background, p.fg, p.suggestedMode, p.modeUsed, p.threshold, trim, s,
                p.baseNotes);
    }

    /** Größe, Arbeitsraster und Lage für den Ausschnitt {@code trim}; {@code baseNotes} bleiben unverändert. */
    private static Prepared layout(BufferedImage original, int[] argb, Background bg, boolean[] fg,
                                   ColorMode suggested, ColorMode mode, int threshold, Rectangle trim, Settings s,
                                   List<String> baseNotes) {
        int w = original.getWidth();
        int h = original.getHeight();
        List<String> notes = new ArrayList<>(baseNotes);
        if (trim.width < w || trim.height < h) {
            notes.add(String.format(Locale.GERMANY, "Leerer Rand abgeschnitten: Das Motiv nutzt %d × %d von"
                    + " %d × %d Pixeln.", trim.width, trim.height, w, h));
        }

        double[] size = canvasMm(trim.width, trim.height, s, notes);
        double ppm = s.workingPxPerMm(size[0], size[1]);
        int gw = Math.max(1, (int) Math.round(size[0] * ppm));
        int gh = Math.max(1, (int) Math.round(size[1] * ppm));
        Grid grid = new Grid(gw, gh, ppm);
        if (ppm < 10 - 1e-9) {
            notes.add(String.format(Locale.GERMANY, "Arbeitsauflösung %.1f Pixel/mm statt 10, weil das Muster"
                    + " groß ist.", ppm));
        }
        double[] placement = placement(trim.width, trim.height, gw, gh, s);
        double scale = Math.max(placement[0], placement[1]);
        if (scale > 2.5) {
            notes.add(String.format(Locale.GERMANY, "Das Bild wird %.1f-fach vergrößert; Kanten bleiben so grob wie"
                    + " im Original.", scale));
        }
        BufferedImage crop = original.getSubimage(trim.x, trim.y, trim.width, trim.height);
        BufferedImage working = Resample.preview(crop, gw, gh, placement);
        return new Prepared(argb, w, h, bg, fg, suggested, mode, threshold, trim, size[0], size[1], grid,
                placement, working, baseNotes, notes);
    }

    /**
     * Engerer Ausschnitt, wenn das, was nach Farbzerlegung und Aufräumen gestickt wird ({@code lab}
     * im Arbeitsraster, −1 = nichts), in einer Richtung um mehr als {@link #RETRIM_SHARE} kleiner
     * ist als der Platz, den der Ausschnitt im Raster einnimmt — etwa weil ein Fleck den Zuschnitt
     * aufgespannt hat, der bei der endgültigen Größe unter der Mindestfläche liegt. Sonst {@code null}.
     */
    static Rectangle stitchedTrim(Prepared p, int[] lab) {
        int gw = p.grid.w;
        int gh = p.grid.h;
        int bx0 = gw;
        int by0 = gh;
        int bx1 = -1;
        int by1 = -1;
        for (int y = 0; y < gh; y++) {
            for (int x = 0; x < gw; x++) {
                if (lab[y * gw + x] >= 0) {
                    bx0 = Math.min(bx0, x);
                    bx1 = Math.max(bx1, x);
                    by0 = Math.min(by0, y);
                    by1 = Math.max(by1, y);
                }
            }
        }
        if (bx1 < 0) {
            return null;
        }
        Rectangle t = p.trim;
        double placedW = Math.min(gw, p.ox + t.width * p.sx) - Math.max(0, p.ox);
        double placedH = Math.min(gh, p.oy + t.height * p.sy) - Math.max(0, p.oy);
        if (bx1 - bx0 + 1 >= (1 - RETRIM_SHARE) * placedW && by1 - by0 + 1 >= (1 - RETRIM_SHARE) * placedH) {
            return null;
        }
        // Zurück ins Original (nach außen gerundet), dann auf die Motivpixel darin geschrumpft.
        int x0 = clamp(t.x + (int) Math.floor((bx0 - p.ox) / p.sx), t.x, t.x + t.width - 1);
        int x1 = clamp(t.x + (int) Math.ceil((bx1 + 1 - p.ox) / p.sx) - 1, x0, t.x + t.width - 1);
        int y0 = clamp(t.y + (int) Math.floor((by0 - p.oy) / p.sy), t.y, t.y + t.height - 1);
        int y1 = clamp(t.y + (int) Math.ceil((by1 + 1 - p.oy) / p.sy) - 1, y0, t.y + t.height - 1);
        int fx0 = Integer.MAX_VALUE;
        int fy0 = Integer.MAX_VALUE;
        int fx1 = -1;
        int fy1 = -1;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                if (p.fg[y * p.srcW + x]) {
                    fx0 = Math.min(fx0, x);
                    fx1 = Math.max(fx1, x);
                    fy0 = Math.min(fy0, y);
                    fy1 = Math.max(fy1, y);
                }
            }
        }
        if (fx1 < 0) {
            return null;
        }
        Rectangle r = new Rectangle(fx0, fy0, fx1 - fx0 + 1, fy1 - fy0 + 1);
        return r.equals(t) ? null : r;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static boolean allFree(boolean[] bgMask) {
        for (boolean b : bgMask) {
            if (!b) {
                return false;
            }
        }
        return true;
    }

    /**
     * Einfarbig: Motiv ist die Seite der Schwelle, die dem Hintergrund gegenüberliegt — weiße
     * Grafik auf dunklem Grund braucht also keinen Umkehrschalter; der Schalter kehrt weiterhin
     * um. Ein einfarbig freigestelltes Motiv wird ganz gestickt, eine Schwelle würde es nur
     * durch sein Rauschen teilen.
     *
     * @return benutzte Schwelle, −1 wenn keine
     */
    private static int monoMask(int[] argb, boolean[] bgMask, Background bg, Tones.Result tones, Settings s,
                                boolean[] fg, List<String> notes) {
        if (bg.transparent && bg.lab == null && tones.twoTone) {
            for (int i = 0; i < fg.length; i++) {
                fg[i] = !bgMask[i];
            }
            if (s.invert) {
                notes.add("Das Motiv ist einfarbig freigestellt — „Hell statt dunkel“ hat hier keine Wirkung.");
            }
            return -1;
        }
        int t;
        if (!s.autoThreshold) {
            t = Math.max(0, Math.min(256, s.threshold));
        } else if (tones.inkLuma >= 0 && bg.rgb != null) {
            // Zweifarbig mit bekanntem Grund: genau die Mitte — Kantenpixel zu mehr als der
            // Hälfte bedeckt gehören zum Strich.
            t = (tones.inkLuma + ColorUtil.luma(bg.rgb) + 1) / 2;
        } else {
            int[] hist = new int[256];
            for (int c : argb) {
                if (ColorUtil.opaque(c)) {
                    hist[ColorUtil.luma(c)]++;
                }
            }
            t = Tones.otsu(hist);
        }
        // Ohne Grundfarbe (transparent) gilt die Voreinstellung: dunkel wird gestickt.
        int groundLuma = bg.rgb != null ? ColorUtil.luma(bg.rgb) : bg.transparent ? -1 : bg.borderLuma;
        boolean inkDark = groundLuma < 0 || groundLuma >= t;
        // Umgekehrt wird die Seite des Grundes gestickt; ihn zu entfernen ließe nichts übrig.
        boolean keepGround = s.invert && bg.rgb != null;
        if (s.invert) {
            inkDark = !inkDark;
        }
        boolean any = false;
        for (int i = 0; i < fg.length; i++) {
            boolean free = keepGround ? !ColorUtil.opaque(argb[i]) : bgMask[i];
            fg[i] = !free && (ColorUtil.luma(argb[i]) < t) == inkDark;
            any |= fg[i];
        }
        if (!any && (s.autoThreshold || !hasContrast(argb, bgMask))) {
            // Kein Pixel auf der Motivseite: eine Vorlage ohne Gegensatz (etwa eine schwarze
            // Fläche ohne entfernten Hintergrund) wird ganz gestickt statt gar nicht. Eine von
            // Hand gesetzte Schwelle, die in einem Bild mit Gegensatz nichts trifft, stickt
            // dagegen nichts (Hinweis der Analyse) — nicht stillschweigend alles.
            for (int i = 0; i < fg.length; i++) {
                fg[i] = !bgMask[i];
            }
            if (!s.autoThreshold) {
                notes.add("Die Schwelle " + t + " trifft kein Pixel — die Vorlage hat keinen Gegensatz, das ganze"
                        + " Motiv wird gestickt.");
            }
        }
        if (keepGround) {
            notes.add("„Hell statt dunkel“: Die Hintergrundfarbe " + ColorUtil.hex(bg.rgb) + " wird mitgestickt.");
        }
        return t;
    }

    /**
     * Unterscheiden sich die deckenden Nicht-Hintergrund-Pixel in der Helligkeit um mehr als
     * {@link #NO_CONTRAST_LUMA} Stufen?
     */
    private static boolean hasContrast(int[] argb, boolean[] bgMask) {
        int min = 255;
        int max = 0;
        for (int i = 0; i < argb.length; i++) {
            if (!bgMask[i] && ColorUtil.opaque(argb[i])) {
                int l = ColorUtil.luma(argb[i]);
                min = Math.min(min, l);
                max = Math.max(max, l);
            }
        }
        return max - min > NO_CONTRAST_LUMA;
    }

    /**
     * Umrandendes Rechteck der stickbaren Pixel. Komponenten, die sicher unter der
     * Mindestfläche bleiben (und im Aufräumen verschwinden), zählen nicht mit — ein einzelnes
     * Störpixel am Bildrand verhindert sonst jeden Zuschnitt.
     *
     * <p>„Sicher" ist zweistufig begründet: Mit dem größten denkbaren Ausschnitt ist ein
     * Pixel am kleinsten; was dann schon die Mindestfläche erreicht, bleibt sicher. Der
     * Ausschnitt dieser Teile ist der kleinste denkbare — was selbst dann darunter liegt,
     * verschwindet sicher.</p>
     */
    static Rectangle trimRect(boolean[] fg, int w, int h, Settings s) {
        Components cc = Components.ofMask(fg, w, h);
        if (cc.count == 0) {
            return new Rectangle(0, 0, w, h);
        }
        int[] box = new int[4 * cc.count];
        for (int c = 0; c < cc.count; c++) {
            box[4 * c] = w;
            box[4 * c + 1] = h;
            box[4 * c + 2] = -1;
            box[4 * c + 3] = -1;
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = cc.id[y * w + x];
                if (c >= 0) {
                    box[4 * c] = Math.min(box[4 * c], x);
                    box[4 * c + 1] = Math.min(box[4 * c + 1], y);
                    box[4 * c + 2] = Math.max(box[4 * c + 2], x);
                    box[4 * c + 3] = Math.max(box[4 * c + 3], y);
                }
            }
        }
        Rectangle all = union(cc, box, 0);
        Rectangle sure = union(cc, box, s.minAreaMm2 / pixelAreaMm2(all, s));
        return sure == null ? all : union(cc, box, s.minAreaMm2 / pixelAreaMm2(sure, s));
    }

    /** Rechteck der Komponenten mit mindestens {@code minPx} Pixeln ({@code null}, wenn keine). */
    private static Rectangle union(Components cc, int[] box, double minPx) {
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int x1 = -1;
        int y1 = -1;
        for (int c = 0; c < cc.count; c++) {
            if (cc.area[c] >= minPx) {
                x0 = Math.min(x0, box[4 * c]);
                y0 = Math.min(y0, box[4 * c + 1]);
                x1 = Math.max(x1, box[4 * c + 2]);
                y1 = Math.max(y1, box[4 * c + 3]);
            }
        }
        return x1 < 0 ? null : new Rectangle(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    /** Fläche eines Originalpixels in mm², wenn der Ausschnitt {@code r} das Motiv ist. */
    private static double pixelAreaMm2(Rectangle r, Settings s) {
        double fx = s.widthMm / r.width;
        double fy = s.heightMm / r.height;
        if (s.keepAspect) {
            return fx * fx;
        }
        return switch (s.fit) {
            case STRETCH -> fx * fy;
            case CONTAIN -> Math.min(fx, fy) * Math.min(fx, fy);
            case COVER -> Math.max(fx, fy) * Math.max(fx, fy);
        };
    }

    /**
     * Größe der Arbeitsfläche in mm. Mit festem Seitenverhältnis folgt die Höhe dem
     * <b>zugeschnittenen</b> Motiv; läuft sie aus den Grenzen, wird die Breite mitgezogen statt
     * das Motiv zu stauchen.
     */
    static double[] canvasMm(int rw, int rh, Settings s, List<String> notes) {
        double wMm = clampMm(s.widthMm);
        if (!s.keepAspect) {
            return new double[]{wMm, clampMm(s.heightMm)};
        }
        double aspect = rh / (double) rw;
        double hMm = wMm * aspect;
        if (hMm > Settings.MAX_MM || hMm < Settings.MIN_MM) {
            hMm = clampMm(hMm);
            double adjusted = clampMm(hMm / aspect);
            notes.add(String.format(Locale.GERMANY, "Breite auf %.1f mm angepasst, damit die Höhe (%.1f mm) im"
                    + " erlaubten Bereich %.0f–%.0f mm bleibt.", adjusted, hMm, Settings.MIN_MM, Settings.MAX_MM));
            wMm = adjusted;
        }
        return new double[]{wMm, hMm};
    }

    private static double clampMm(double v) {
        return Math.max(Settings.MIN_MM, Math.min(Settings.MAX_MM, v));
    }

    /**
     * Lage des Motivausschnitts (rw × rh Originalpixel) im Arbeitsraster gw × gh:
     * {sx, sy, ox, oy} — Arbeitspixel je Originalpixel und linke obere Ecke (Arbeitspixel).
     */
    static double[] placement(int rw, int rh, int gw, int gh, Settings s) {
        double sx = gw / (double) rw;
        double sy = gh / (double) rh;
        if (s.keepAspect || s.fit == FitMode.STRETCH) {
            return new double[]{sx, sy, 0, 0};
        }
        double sc = s.fit == FitMode.CONTAIN ? Math.min(sx, sy) : Math.max(sx, sy);
        return new double[]{sc, sc, (gw - rw * sc) / 2, (gh - rh * sc) / 2};
    }

    private static void backgroundNotes(Background bg, List<String> notes) {
        if (bg.rgb != null) {
            notes.add(bg.userColor
                    ? "Hintergrundfarbe " + ColorUtil.hex(bg.rgb) + " (vorgegeben) wird entfernt."
                    : "Hintergrundfarbe " + ColorUtil.hex(bg.rgb) + " am Bildrand erkannt und entfernt.");
        } else if (bg.transparent) {
            notes.add("Transparenter Hintergrund — nur deckende Pixel werden gestickt.");
        } else if (bg.nonUniform) {
            notes.add("Am Bildrand ist keine einheitliche Hintergrundfarbe zu erkennen — es wird nichts als"
                    + " Hintergrund entfernt.");
        }
    }

    private static void modeNotes(ColorMode wanted, ColorMode suggested, ColorMode used, int threshold,
                                  List<String> notes) {
        String how = used == ColorMode.MONO
                ? (threshold >= 0 ? "einfarbig mit Schwelle " + threshold : "einfarbig")
                : "mehrfarbig";
        if (wanted == ColorMode.AUTO) {
            notes.add(suggested == ColorMode.MONO
                    ? "Automatik: zweifarbige Vorlage erkannt — wird " + how + " gestickt."
                    : "Automatik: mehrfarbiges Motiv — wird " + how + " gestickt.");
        } else if (wanted != suggested) {
            notes.add(suggested == ColorMode.MONO
                    ? "Tipp: Die Vorlage wirkt zweifarbig — „Einfarbig“ gäbe saubere Linien ohne Säume."
                    : "Tipp: Die Vorlage hat mehrere Farben — „Mehrfarbig“ würde sie getrennt sticken.");
        }
    }
}
