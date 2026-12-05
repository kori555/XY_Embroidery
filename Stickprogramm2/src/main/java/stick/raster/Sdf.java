package stick.raster;

/**
 * Vorzeichenbehaftetes Distanzfeld einer Maske in Millimetern: &gt; 0 innen,
 * &lt; 0 außen, 0 auf dem Rand.
 *
 * <p>Der Rand liegt auf den Pixelkanten: eine Maskenpixelmitte mit Abstand d (px)
 * zur nächsten Nicht-Maskenmitte bekommt d − 0,5 px, eine Außenpixelmitte
 * −(d − 0,5) px. Das Bildäußere zählt als außen: eine Maske, die den Bildrand
 * berührt, endet dort. Die Treppenstufen der Pixelkanten glättet ein kleiner Gauß
 * (σ in px); das verschiebt gerade Ränder nicht, rundet aber Stufen und Ecken.</p>
 */
public final class Sdf {

    private Sdf() {
    }

    /**
     * @param mask     Maske auf {@code g}, {@code mask[j * g.w + i]}
     * @param smoothPx σ des Gauß-Weichzeichners in Pixeln, 0 = ungeglättet
     */
    public static FloatField of(boolean[] mask, Grid g, double smoothPx) {
        return of(mask, Edt.distanceToBackground(mask, g.w, g.h), g, smoothPx);
    }

    /**
     * Wie {@link #of(boolean[], Grid, double)} mit schon berechnetem Innenabstand
     * {@code edtPx = Edt.distanceToBackground(mask, g.w, g.h)} — wer ihn ohnehin
     * braucht, spart eine Transformation.
     */
    public static FloatField of(boolean[] mask, float[] edtPx, Grid g, double smoothPx) {
        int w = g.w;
        int h = g.h;
        if (edtPx.length != w * h) {
            throw new IllegalArgumentException("Abstandsfeld " + edtPx.length + " passt nicht zu " + g);
        }
        // Für den Außenabstand ist das Bildäußere keine Maske, sonst erschiene jeder Bildrand als Kontur.
        float[] v = Edt.squared(mask, w, h, true, false);
        float mmPerPx = (float) g.mmPerPx();
        float far = w + h;
        Stripes.run(h, (long) w * h, (j0, j1) -> {
            for (int p = j0 * w; p < j1 * w; p++) {
                v[p] = mask[p]
                        ? (edtPx[p] - 0.5f) * mmPerPx
                        : -(Math.min(far, (float) Math.sqrt(v[p])) - 0.5f) * mmPerPx;
            }
        });
        Blur.gaussianInPlace(v, w, h, smoothPx);
        return new FloatField(g, v);
    }
}
