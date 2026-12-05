package stick.fill;

import stick.settings.LayerStyle;
import stick.stitch.StitchPath;

/**
 * Macht aus einer zusammenhängenden Fläche einen einzigen, durchgehenden Faden.
 *
 * <p>Vertrag:</p>
 * <ul>
 *   <li>Der erste Punkt liegt so nah wie möglich an {@code start} (höchstens 1 mm
 *       entfernt, wenn {@code start} in der Fläche liegt), der letzte so nah wie
 *       möglich an {@code end}. Beide dürfen {@code null} sein (frei wählbar).</li>
 *   <li>Keine Bewegung zwischen zwei Punkten ist länger als
 *       {@link FillContext#maxStepMm()} (Tschebyschew).</li>
 *   <li>Kein Stich ist kürzer als {@link FillContext#minStitchMm()}, außer an
 *       Reihenwenden und bei Vernähstichen.</li>
 *   <li>Verbindungen innerhalb der Fläche plant der Generator über
 *       {@link FillContext#travel}; gestickte Strecken meldet er über
 *       {@link FillContext#sewn} in Stickreihenfolge.</li>
 *   <li>Die Punkte tragen ihre {@link stick.stitch.Kind Art}.</li>
 * </ul>
 */
public interface FillGenerator {

    StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end);
}
