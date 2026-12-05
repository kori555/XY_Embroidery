package stick.plan;

import stick.settings.FillType;
import stick.settings.LayerOverride;
import stick.settings.LayerStyle;
import stick.settings.Settings;
import stick.testkit.Check;

public class LayerMatchTest {

    private static LayerOverride override(int rgb) {
        LayerOverride o = new LayerOverride();
        o.rgb = rgb;
        return o;
    }

    public void testExactBeforeNear() {
        Settings s = new Settings();
        LayerOverride near = override(0xC03A2C);
        LayerOverride exact = override(0xBF392B);
        s.layers.add(near);
        s.layers.add(exact);
        LayerOverride[] m = LayerMatch.match(s, new int[]{0xBF392B});
        Check.isTrue(m[0] == exact, "exakte Farbe gewinnt");
    }

    public void testFollowsSmallColourShift() {
        Settings s = new Settings();
        LayerOverride red = override(0xBF392B);
        red.enabled = false;
        s.layers.add(red);
        // Nach einer anderen Größe liegt die Analysefarbe ein paar Stufen daneben.
        LayerOverride[] m = LayerMatch.match(s, new int[]{0x1F4E78, 0xC23C2E});
        Check.isTrue(m[0] == null, "blaue Ebene hat keine Abweichung");
        Check.isTrue(m[1] == red, "rote Ebene behält ihre Abweichung");
    }

    public void testOneOverrideOnlyOnce() {
        Settings s = new Settings();
        LayerOverride o = override(0x808080);
        s.layers.add(o);
        LayerOverride[] m = LayerMatch.match(s, new int[]{0x828282, 0x808080});
        Check.isTrue(m[1] == o, "gleichfarbige Ebene bekommt sie");
        Check.isTrue(m[0] == null, "nicht zweimal vergeben");
    }

    public void testFarColourDoesNotMatch() {
        Settings s = new Settings();
        s.layers.add(override(0xFF0000));
        LayerOverride[] m = LayerMatch.match(s, new int[]{0x0000FF});
        Check.isTrue(m[0] == null, "fremde Farbe übernimmt nichts");
    }

    public void testStyleFallsBackToDefault() {
        Settings s = new Settings();
        LayerOverride o = override(0x123456);
        Check.isTrue(LayerMatch.style(s, null) == s.style, "ohne Abweichung Standardstil");
        Check.isTrue(LayerMatch.style(s, o) == s.style, "Abweichung ohne Stil: Standardstil");
        o.style = new LayerStyle();
        o.style.fill = FillType.SATIN;
        Check.equal(FillType.SATIN, LayerMatch.style(s, o).fill, "eigener Stil");
    }
}
