package stick.fill;

import stick.settings.LayerStyle;
import stick.stitch.StitchPath;

/**
 * Spiralfüllung: verbundene Fermat-Spiralen (Zhao et al. 2016), eine durchgehende
 * Linie je Fläche.
 *
 * <p>Der Ringbaum ({@link RingTree}) zerfällt in Ketten verschachtelter Ringe; jede
 * Kette aus mindestens drei Ringen wird eine Fermat-Doppelspirale
 * ({@link FermatPocket}) mit Ein- und Austritt eine Reihe nebeneinander auf ihrem
 * äußeren Ring. Verzweigt die Fläche, hängen die Kind-Spiralen mit zwei kurzen
 * Verbindungen im innersten Ring der Eltern-Spirale — kein Ast wird weggelassen
 * (anders als Ink/Stitch, das Äste abschneidet). Kürzere Ketten laufen als Ringe
 * wie in {@link ContourFill}.</p>
 */
public final class SpiralFill implements FillGenerator {

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        return RingPath.run(region, style, ctx, start, end, true).path;
    }
}
