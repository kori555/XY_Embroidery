package stick.fill;

import stick.geom.Polyline;
import stick.raster.Edt;
import stick.raster.FloatField;
import stick.raster.Grid;
import stick.raster.Labeling;
import stick.raster.MarchingSquares;
import stick.raster.Sdf;
import stick.raster.SkelGraph;
import stick.raster.Skeleton;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Eine zusammenhängende Fläche einer Farbebene („Insel"), zugeschnitten auf ihr
 * Begrenzungsrechteck plus Rand.
 *
 * <p>Alle Koordinaten bleiben global (mm im Arbeitsbild), auch wenn das Raster nur
 * den Ausschnitt abdeckt: {@link #grid} trägt den Ursprung des Ausschnitts. Der
 * Ausschnitt hat ringsum {@link #MARGIN_PX} Pixel Rand, auch über die Bildkante hinaus
 * (dort ist die Maske leer).</p>
 */
public final class Region {

    /** Farbebene, zu der die Fläche gehört. */
    public final int layer;
    /** Laufende Nummer innerhalb der Ebene. */
    public final int id;
    /** Ausschnittsraster (globaler Ursprung). */
    public final Grid grid;
    /** Maske im Ausschnitt, {@code mask[j * grid.w + i]}. */
    public final boolean[] mask;
    /** Vorzeichenbehaftete Distanz zum Rand in mm, &gt; 0 innen, leicht geglättet. */
    public final FloatField sdf;
    /** Randlinien ({@link #loops()}), erst bei Bedarf berechnet. */
    private List<Polyline> loops;
    public final double areaMm2;
    /** Doppelte größte Randdistanz: die breiteste Stelle der Fläche. */
    public final double maxWidthMm;
    /** Doppelte mittlere Randdistanz auf dem Skelett: typische Strichbreite. */
    public final double medianWidthMm;
    /**
     * Doppelte Randdistanz, die 90 % der Skelettpunkte nicht überschreiten: die Breite
     * der breiten Stellen, ohne Kleckse an Kreuzungen und Enden wie {@link #maxWidthMm}.
     */
    public final double p90WidthMm;
    /** {minX, minY, maxX, maxY} in mm. */
    public final double[] bounds;
    /** Zwischenspeicher für {@link #edt()} und {@link #skeleton()}. */
    private float[] edt;
    private boolean[] skeleton;

    /** @param loops Randlinien, {@code null} = bei Bedarf aus {@code sdf} ({@link #loops()}) */
    public Region(int layer, int id, Grid grid, boolean[] mask, FloatField sdf, List<Polyline> loops,
                  double areaMm2, double maxWidthMm, double medianWidthMm, double p90WidthMm, double[] bounds) {
        this.layer = layer;
        this.id = id;
        this.grid = grid;
        this.mask = mask;
        this.sdf = sdf;
        this.loops = loops;
        this.areaMm2 = areaMm2;
        this.maxWidthMm = maxWidthMm;
        this.medianWidthMm = medianWidthMm;
        this.p90WidthMm = p90WidthMm;
        this.bounds = bounds;
    }

    /** Rand des Ausschnitts um die Komponente in Pixeln. */
    public static final int MARGIN_PX = 4;
    /** σ der Glättung des Distanzfelds in Pixeln: nimmt die Pixeltreppen aus dem Rand. */
    public static final double SMOOTH_PX = 0.7;
    /** Ab so vielen Pixeln im Ausschnitt wird parallel zu den Abständen ausgedünnt. */
    private static final int THIN_ASYNC_PX = 1 << 18;
    /** Randabstand (px), unter dem ein Skelettpixel zu einem 1–2 px dünnen Strich gehört. */
    private static final float THIN_EDT_PX = 2f;

    /**
     * Baut die Fläche aus Komponente {@code component} einer Beschriftung.
     *
     * <p>Übernommen werden nur Pixel dieser Komponente, die auch in {@code fullMask}
     * liegen — andere Inseln derselben Farbe im Ausschnitt bleiben draußen. Die
     * Breiten stammen aus dem ungeglätteten Abstand (Rand auf den Pixelkanten), weil
     * die Glättung dünne Striche schrumpfen lässt. Aus demselben Grund behält das
     * geglättete Feld auf dem Skelett 1–2 px dünner Striche seinen ungeglätteten
     * Wert: sonst fielen solche Striche und Diagonalen unter null, und Umriss und
     * {@link #contains} verlören Teile, die die Maske hat. Breitere Stellen bleiben
     * unangetastet — dort brächte das nur einen Grat entlang der Mittelachse.</p>
     *
     * @param fullMask Maske der Farbebene auf {@code full}
     * @param lab      Komponenten auf {@code full} (etwa {@code Labeling.of(fullMask, …)})
     */
    public static Region of(int layer, int id, boolean[] fullMask, Grid full, Labeling lab, int component) {
        // Der Rand gilt auch über die Bildkante hinaus: Ein Distanzfeld, das an der
        // Ausschnittkante endet, setzt dort seinen Randwert fort — berührt die Fläche die
        // Bildkante, läge „außen" dann innen, und Schienen, Reihen und Ringe liefen hinaus.
        int i0 = lab.minX[component] - MARGIN_PX;
        int j0 = lab.minY[component] - MARGIN_PX;
        int i1 = lab.maxX[component] + MARGIN_PX;
        int j1 = lab.maxY[component] + MARGIN_PX;
        int w = i1 - i0 + 1;
        int h = j1 - j0 + 1;
        Grid grid = full.crop(i0, j0, w, h);
        boolean[] mask = new boolean[w * h];
        int area = 0;
        for (int j = Math.max(0, -j0); j < h && j0 + j < full.h; j++) {
            int src = (j0 + j) * full.w + i0;
            for (int i = Math.max(0, -i0); i < w && i0 + i < full.w; i++) {
                if (lab.labels[src + i] == component && fullMask[src + i]) {
                    mask[j * w + i] = true;
                    area++;
                }
            }
        }
        // Das Ausdünnen läuft nebenher; Abstände und Distanzfeld rechnen selbst in Streifen.
        CompletableFuture<boolean[]> thinning = w * h >= THIN_ASYNC_PX
                ? CompletableFuture.supplyAsync(() -> Skeleton.thin(mask, w, h)) : null;
        float[] edt = Edt.distanceToBackground(mask, w, h);
        FloatField sdf = Sdf.of(mask, edt, grid, SMOOTH_PX);
        boolean[] skel = thinning != null ? thinning.join() : Skeleton.thin(mask, w, h);
        double mmPerPx = grid.mmPerPx();
        float[] inner = new float[area];
        int n = 0;
        float maxInner = 0;
        for (int p = 0; p < mask.length; p++) {
            if (!mask[p]) {
                continue;
            }
            float d = (float) ((edt[p] - 0.5) * mmPerPx);
            maxInner = Math.max(maxInner, d);
            if (skel[p]) {
                inner[n++] = d;
                if (edt[p] < THIN_EDT_PX) {
                    sdf.v[p] = Math.max(sdf.v[p], d);
                }
            }
        }
        double maxWidth = 2.0 * maxInner;
        double medianWidth = maxWidth;
        double p90Width = maxWidth;
        if (n > 0) {
            Arrays.sort(inner, 0, n);
            medianWidth = 2.0 * inner[n / 2];
            p90Width = 2.0 * inner[(int) (0.9 * (n - 1))];
        }
        double[] bounds = {
                full.x0 + lab.minX[component] * mmPerPx, full.y0 + lab.minY[component] * mmPerPx,
                full.x0 + (lab.maxX[component] + 1) * mmPerPx, full.y0 + (lab.maxY[component] + 1) * mmPerPx};
        Region r = new Region(layer, id, grid, mask, sdf, null, area * mmPerPx * mmPerPx,
                maxWidth, medianWidth, p90Width, bounds);
        r.edt = edt;
        r.skeleton = skel;
        return r;
    }

    /**
     * Randlinien bei sdf = 0: Außenrand(er) und Löcher, geschlossen. Beim ersten Aufruf
     * berechnet — nur Tatami braucht sie, Satin und Mittellinie nicht; nicht verändern.
     */
    public List<Polyline> loops() {
        List<Polyline> l = loops;
        if (l == null) {
            l = MarchingSquares.contours(sdf, 0);
            loops = l;
        }
        return l;
    }

    /**
     * Ungeglätteter Randabstand je Pixel des Ausschnitts in px, wie
     * {@link Edt#distanceToBackground} (0 außerhalb der Maske). Beim Aufbau über
     * {@link #of} schon berechnet, sonst beim ersten Aufruf; nicht verändern.
     */
    public float[] edt() {
        float[] e = edt;
        if (e == null) {
            e = Edt.distanceToBackground(mask, grid.w, grid.h);
            edt = e;
        }
        return e;
    }

    /**
     * Pixelskelett der Maske ({@link Skeleton#thin}). Wie {@link #edt()} zwischengespeichert —
     * Breitenmessung, Mittellinie, Satin und Planung brauchen dasselbe Skelett; nicht verändern.
     */
    public boolean[] skeleton() {
        boolean[] s = skeleton;
        if (s == null) {
            s = Skeleton.thin(mask, grid.w, grid.h);
            skeleton = s;
        }
        return s;
    }

    /**
     * Skelettgraph der Fläche aus {@link #skeleton()} und {@link #edt()}, Sporne unter
     * {@code pruneMm} gekappt ({@link SkelGraph#prune}) — gemeinsamer Ausgangspunkt von
     * Satin- und Mittelliniennetz. Jedes Mal neu gebaut, weil das Kappen den Graphen verändert.
     */
    public SkelGraph skeletonGraph(double pruneMm) {
        SkelGraph g = SkelGraph.build(skeleton(), edt(), grid);
        g.prune(pruneMm);
        return g;
    }

    /** Liegt (x, y) in der Fläche (sdf ≥ 0)? */
    public boolean contains(double x, double y) {
        return sdf.sample(x, y) >= 0;
    }

    /** Randdistanz an (x, y) in mm (&gt; 0 innen). */
    public double sdfAt(double x, double y) {
        return sdf.sample(x, y);
    }
}
