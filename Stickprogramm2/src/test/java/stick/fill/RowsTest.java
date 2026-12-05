package stick.fill;

import stick.geom.Polyline;
import stick.raster.Grid;
import stick.testkit.Check;
import stick.util.Cancel;

public class RowsTest {

    private static final double S = 0.4;

    private static Region region(TatamiFixtures.Shape shape, Grid g) {
        return new TatamiFixtures.Scene(TatamiFixtures.raster(shape, g), g).region;
    }

    public void testDiscRowsAndPullComp() {
        Grid g = new Grid(300, 300, TatamiFixtures.PPM);
        Region r = region(TatamiFixtures.disc(15, 15, 10), g);
        Rows rows = Rows.build(RowField.linear(0, S), r.sdf, 0, 0.2, Cancel.NEVER);
        Check.near(2 * 10 / S, rows.count, 2, "eine Reihe je 0,4 mm über 20 mm");
        for (int i = 0; i < rows.count; i++) {
            Check.near(rows.ay[i], rows.by[i], 1e-9, "waagerecht");
            double y = rows.ay[i];
            Check.near(0.0, Math.IEEEremainder(y - S / 2, S), 1e-9, "auf dem globalen Reihenraster");
            double half = Math.sqrt(Math.max(0, 100 - (y - 15) * (y - 15)));
            // Rand auf dem Kreis (Pixelnäherung; nahe den Scheiteln ändert sich die Breite zu schnell).
            if (Math.abs(y - 15) < 9) {
                Check.near(15 - half, rows.rax[i], 0.15, "Randpunkt links");
                Check.near(15 + half, rows.rbx[i], 0.15, "Randpunkt rechts");
            }
            // Enden 0 bis 0,2 mm weiter außen.
            Check.isTrue(rows.ax[i] <= rows.rax[i] + 1e-9 && rows.rax[i] - rows.ax[i] <= 0.2 + 1e-9, "Zugausgleich links");
            Check.isTrue(rows.bx[i] >= rows.rbx[i] - 1e-9 && rows.bx[i] - rows.rbx[i] <= 0.2 + 1e-9, "Zugausgleich rechts");
            Check.atLeast(-0.2 - 0.03, r.sdfAt(rows.ax[i], rows.ay[i]), "Verlängerung bleibt nahe am Rand");
        }
    }

    public void testIslandsShareRowLattice() {
        Grid g = new Grid(400, 200, TatamiFixtures.PPM);
        TatamiFixtures.Shape a = TatamiFixtures.disc(8, 10, 5);
        TatamiFixtures.Shape b = TatamiFixtures.disc(30, 10.13, 5);
        Region ra = region(a, g);
        Region rb = region(b, g);
        RowField f = RowField.linear(20, S);
        Rows x = Rows.build(f, ra.sdf, 0, 0.2, Cancel.NEVER);
        Rows y = Rows.build(f, rb.sdf, 0, 0.2, Cancel.NEVER);
        for (Rows rows : new Rows[]{x, y}) {
            for (int i = 0; i < rows.count; i++) {
                double v = f.v(rows.ax[i], rows.ay[i]);
                Check.near((rows.k[i] + 0.5) * S, v, 1e-9, "Reihe k bei (k + ½)·Abstand, in beiden Inseln");
            }
        }
    }

    public void testGapsStayOpenButSlitsAreBridged() {
        Grid g = new Grid(300, 100, TatamiFixtures.PPM);
        // Zwei Blöcke mit 0,6 mm Lücke (bleibt) und ein Schlitz von 0,1 mm (wird überbrückt).
        TatamiFixtures.Shape shape = TatamiFixtures.union(TatamiFixtures.rect(2, 2, 10, 8),
                TatamiFixtures.rect(10.6, 2, 18, 8), TatamiFixtures.rect(18.1, 5, 26, 8),
                TatamiFixtures.rect(2, 7.9, 26, 8.5));
        Region r = region(shape, g);
        Rows rows = Rows.build(RowField.linear(0, S), r.sdf, 0, 0.2, Cancel.NEVER);
        boolean sawGap = false;
        int bridged = 0;
        for (int i = 0; i < rows.count; i++) {
            for (int j = 0; j < rows.count; j++) {
                if (i != j && rows.k[i] == rows.k[j] && rows.ax[j] > rows.bx[i]) {
                    Check.atLeast(Rows.MERGE_GAP_MM - 1e-9, rows.ax[j] - rows.bx[i], "Lücke bleibt nach dem Zugausgleich");
                    sawGap = true;
                }
            }
            double y = rows.ay[i];
            if (y > 5.2 && y < 7.8 && rows.ax[i] < 18.05 && rows.bx[i] > 18.05) {
                bridged++;
            }
        }
        Check.isTrue(sawGap, "die 0,6-mm-Lücke trennt die Reihen");
        Check.equal(6, bridged, "alle Reihen über dem 0,1-mm-Schlitz laufen durch");
    }

    public void testBorderTouchingRegionEndsAtRasterEdge() {
        Grid g = new Grid(200, 150, TatamiFixtures.PPM);
        Region r = region(TatamiFixtures.rect(-5, 3, 12, 12), g);
        Rows rows = Rows.build(RowField.linear(0, S), r.sdf, 0, 0.2, Cancel.NEVER);
        Check.isTrue(rows.count > 10, "Reihen vorhanden");
        for (int i = 0; i < rows.count; i++) {
            // Die Bildkante ist ein Rand wie jeder andere: höchstens der Zugausgleich reicht darüber.
            Check.atLeast(-0.2 - 1e-9, rows.ax[i], "Reihe endet höchstens 0,2 mm hinter dem Bildrand");
        }
    }

    public void testCurvedRowsFollowField() {
        Grid g = new Grid(300, 300, TatamiFixtures.PPM);
        Region r = region(TatamiFixtures.disc(15, 15, 10), g);
        RowField f = RowField.wave(10, S, 1.5, 10, false);
        Rows rows = Rows.build(f, r.sdf, 0, 0.2, Cancel.NEVER);
        Check.isTrue(rows.count > 40, "Wellenreihen vorhanden");
        for (int i = 0; i < rows.count; i++) {
            Polyline p = rows.curve[i];
            Check.isTrue(p != null && p.size() >= 2, "gekrümmte Reihe als Linienzug");
            double level = (rows.k[i] + 0.5) * S;
            for (int j = 0; j < p.size(); j++) {
                Check.near(level, f.phi(p.x(j), p.y(j)), 0.02, "Punkt auf der Niveaulinie");
            }
            Check.near(rows.ax[i], p.x(0), 1e-12, "Linienzug beginnt am Ende a");
            Check.near(rows.bx[i], p.lastX(), 1e-12, "Linienzug endet am Ende b");
        }
    }

    public void testEmptyWhenFieldMissesRegion() {
        Grid g = new Grid(100, 100, TatamiFixtures.PPM);
        // 0,2 mm hoher Streifen zwischen zwei Reihen (y = 3,1 … 3,3; Reihen bei 3,0 und 3,4).
        Region r = region(TatamiFixtures.rect(1, 3.1, 8, 3.3), g);
        Rows rows = Rows.build(RowField.linear(0, S), r.sdf, 0, 0.2, Cancel.NEVER);
        Check.equal(0, rows.count, "keine Reihe trifft den Strich");
    }
}
