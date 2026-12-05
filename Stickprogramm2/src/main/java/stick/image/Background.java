package stick.image;

import stick.settings.Settings;

/**
 * Was am Originalbild als Hintergrund gilt — einmal entschieden, danach nie wieder.
 *
 * <p>Die Entscheidung fällt am Rand des <b>unbeschnittenen</b> Originals: Nach dem
 * Randzuschnitt gibt es keinen Rand mehr, an dem sich ein Hintergrund ablesen ließe; eine
 * zweite Erkennung würde dort eine Motivfarbe zum Hintergrund erklären (der alte Fehler, bei
 * dem ein freigestelltes Logo seine Hauptfarbe verlor).</p>
 *
 * <p>Die Randfarbe ist der Lab-Median eines 1 % breiten Randstreifens. Sie gilt nur, wenn
 * genug Randpixel innerhalb der Toleranz liegen — so funktioniert das auch bei Fotos mit
 * Stoffstruktur, wo kein einzelnes Farbfach dominiert.</p>
 */
final class Background {

    /**
     * Ab diesem Anteil transparenter Pixel (am Rand oder im ganzen Bild) ist der Hintergrund
     * transparent. Schon wenig Transparenz genügt: Ein freigestelltes Motiv, das seinen
     * Bildrahmen fast ganz ausfüllt, hat am Rand überwiegend Motivfarbe — die darf nie als
     * Hintergrund gelten.
     */
    static final double TRANSPARENT_SHARE = 0.005;
    /** So viel des deckenden Randes muss zur Randfarbe passen, damit sie als Hintergrund gilt. */
    static final double AGREEMENT = 0.6;

    /** Farbe, die entfernt wird (0xRRGGBB), oder {@code null}. */
    final Integer rgb;
    /** Lab von {@link #rgb}, oder {@code null}. */
    final double[] lab;
    /** Das Bild ist freigestellt: Der Alphakanal bestimmt den Hintergrund. */
    final boolean transparent;
    /** Die Farbe hat der Nutzer vorgegeben. */
    final boolean userColor;
    /** Es wurde nach einer Randfarbe gesucht, aber der Rand ist nicht einheitlich. */
    final boolean nonUniform;
    /** Median-Luma der deckenden Randpixel, −1 ohne deckende Randpixel. */
    final int borderLuma;
    /** Farbabstand ΔE, bis zu dem ein Pixel Hintergrund ist. */
    final double tolerance;

    private Background(Integer rgb, boolean transparent, boolean userColor, boolean nonUniform, int borderLuma,
                       double tolerance) {
        this.rgb = rgb;
        this.lab = rgb == null ? null : ColorUtil.lab(rgb);
        this.transparent = transparent;
        this.userColor = userColor;
        this.nonUniform = nonUniform;
        this.borderLuma = borderLuma;
        this.tolerance = tolerance;
    }

    static Background resolve(int[] argb, int w, int h, Settings s) {
        int band = Math.max(1, (int) Math.round(Math.min(w, h) * 0.01));
        int[] binCount = new int[ColorUtil.BINS];
        int[] lumaHist = new int[256];
        int total = 0;
        int opaque = 0;
        for (int y = 0; y < h; y++) {
            boolean edgeRow = y < band || y >= h - band;
            for (int x = 0; x < w; x++) {
                if (!edgeRow && x == band && w - band > band) {
                    x = w - band;
                }
                int c = argb[y * w + x];
                total++;
                if (ColorUtil.opaque(c)) {
                    opaque++;
                    binCount[ColorUtil.bin(c)]++;
                    lumaHist[ColorUtil.luma(c)]++;
                }
            }
        }
        boolean transparent = total - opaque > total * TRANSPARENT_SHARE
                || transparentPixels(argb) > (double) w * h * TRANSPARENT_SHARE;
        int borderLuma = opaque == 0 ? -1 : weightedMedian(lumaHist, opaque);
        double tol = s.backgroundTolerance;
        if (!s.removeBackground) {
            return new Background(null, transparent, false, false, borderLuma, tol);
        }
        if (s.backgroundRgb != null) {
            return new Background(s.backgroundRgb & 0xFFFFFF, transparent, true, false, borderLuma, tol);
        }
        if (transparent) {
            return new Background(null, true, false, false, borderLuma, tol);
        }
        Integer color = borderColor(argb, w, h, band, binCount, opaque, tol);
        return new Background(color, false, false, color == null, borderLuma, tol);
    }

    /**
     * Median der Randfarben in Lab plus Übereinstimmungstest; zurück kommt der Mittelwert der
     * Randpixel, die zum Median passen — dieselbe Farbe führt, vom Nutzer übernommen, zum
     * selben Ergebnis.
     */
    private static Integer borderColor(int[] argb, int w, int h, int band, int[] binCount, int opaque, double tol) {
        double[] median = Tones.median(binCount);
        boolean[] agrees = new boolean[ColorUtil.BINS];
        long agreeing = 0;
        for (int bin = 0; bin < ColorUtil.BINS; bin++) {
            if (binCount[bin] > 0 && ColorUtil.binDist(bin, median) <= tol) {
                agrees[bin] = true;
                agreeing += binCount[bin];
            }
        }
        if (agreeing < AGREEMENT * opaque) {
            return null;
        }
        long r = 0;
        long g = 0;
        long b = 0;
        for (int y = 0; y < h; y++) {
            boolean edgeRow = y < band || y >= h - band;
            for (int x = 0; x < w; x++) {
                if (!edgeRow && x == band && w - band > band) {
                    x = w - band;
                }
                int c = argb[y * w + x];
                if (ColorUtil.opaque(c) && agrees[ColorUtil.bin(c)]) {
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                }
            }
        }
        return (int) ((r / agreeing) << 16 | (g / agreeing) << 8 | (b / agreeing));
    }

    /** Dieselbe Entscheidung ohne Hintergrundfarbe. */
    Background withoutColor() {
        return new Background(null, transparent, false, false, borderLuma, tolerance);
    }

    private static long transparentPixels(int[] argb) {
        long n = 0;
        for (int c : argb) {
            if (!ColorUtil.opaque(c)) {
                n++;
            }
        }
        return n;
    }

    private static int weightedMedian(int[] hist, int total) {
        long acc = 0;
        for (int i = 0; i < hist.length; i++) {
            acc += hist[i];
            if (2 * acc >= total) {
                return i;
            }
        }
        return hist.length - 1;
    }

    /**
     * Hintergrundmaske des Originals: transparente Pixel und jedes Pixel innerhalb der
     * Toleranz zur Hintergrundfarbe — auch in eingeschlossenen Flächen.
     *
     * <p>Eingeschlossene Flächen in Hintergrundfarbe sind bei Strichzeichnungen das Papier
     * zwischen den Linien und bei Fotos von Aufnähern der Stoff innerhalb einer Kontur. Nur vom
     * Rand aus zu füllen hätte daraus im Mehrfarbmodus eine riesige weiße (bzw. Stoff-)Ebene
     * gemacht; so verhält sich Mehrfarbig wie Einfarbig. Preis: Weiße Details eines Logos auf
     * weißem Grund werden nicht gestickt, dort scheint der Stoff durch.</p>
     */
    boolean[] mask(int[] argb) {
        boolean[] near = new boolean[ColorUtil.BINS];
        if (lab != null) {
            for (int bin = 0; bin < ColorUtil.BINS; bin++) {
                near[bin] = ColorUtil.binDist(bin, lab) <= tolerance;
            }
        }
        boolean[] bg = new boolean[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int c = argb[i];
            bg[i] = !ColorUtil.opaque(c) || near[ColorUtil.bin(c)];
        }
        return bg;
    }
}
