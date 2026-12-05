package stick.fill;

import stick.settings.LayerStyle;
import stick.stitch.StitchPath;

/**
 * Konzentrische Füllung: Ringe im Abstand einer Reihe entlang der Kontur, von innen
 * nach außen verbunden (Ink/Stitch „inner to outer", siehe {@link RingPath}).
 *
 * <p>Ringe sind die Isolinien des Randabstands bei (k + ½)·{@code spacingMm}; der
 * Faden taucht am Eintritt Ring für Ring nach innen und stickt die Ringe auf dem
 * Rückweg, jeweils bis eine Reihe vor den eigenen Anfang. Die Verbindungen sind
 * etwa eine Reihe lang und liegen unter den danach gestickten Ringen. Benachbarte
 * Ringe beginnen ihre Stiche um eine halbe Stichlänge versetzt. Der Faden endet
 * eine Reihe neben seinem Anfang; liegt {@code end} woanders, führt vorher eine
 * verdeckte Anfahrt unter der offenen Fläche vom Start zum Eintritt nahe
 * {@code end}.</p>
 */
public final class ContourFill implements FillGenerator {

    @Override
    public StitchPath generate(Region region, LayerStyle style, FillContext ctx, double[] start, double[] end) {
        return RingPath.run(region, style, ctx, start, end, false).path;
    }
}
