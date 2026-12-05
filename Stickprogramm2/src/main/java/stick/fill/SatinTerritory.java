package stick.fill;

import stick.geom.Polyline;
import stick.raster.Edt;
import stick.raster.Grid;

import java.util.Arrays;
import java.util.List;

/**
 * Zu welcher Kante des Satin-Gerüsts jedes Pixel einer Fläche gehört: zur Kante,
 * deren Mittellinie am nächsten liegt.
 *
 * <p>Die Schienensuche einer Säule endet, wo sie in das Gebiet einer fremden Kante
 * läuft. So deckt eine Säule einen Klecks, der an ihrer Seite hängt, ganz ab (er
 * gehört zu ihr), statt an einer starren Breite zu enden — und läuft trotzdem nicht
 * in ein anderes Stück der Fläche, das nur zufällig daneben liegt. Kanten ohne eigene
 * Säule (leere Spanne) haben kein Gebiet.</p>
 */
final class SatinTerritory {

    private final Grid grid;
    /** Kante je Pixel des Flächenrasters, −1 ohne Mittellinie. */
    private final int[] owner;

    private SatinTerritory(Grid grid, int[] owner) {
        this.grid = grid;
        this.owner = owner;
    }

    /** Rastert die Mittellinien der Kanten und ordnet jedes Pixel der nächsten zu. */
    static SatinTerritory of(Grid g, List<SatinNet.Edge> edges) {
        int[] line = new int[g.size()];
        Arrays.fill(line, -1);
        boolean[] free = new boolean[g.size()];
        Arrays.fill(free, true);
        double step = 0.5 / g.ppm;
        for (int e = 0; e < edges.size(); e++) {
            SatinNet.Edge ed = edges.get(e);
            if (!(ed.span[0] < ed.span[1])) {
                // Ohne eigene Säule (kurzer Steg zwischen zwei Verzweigungen) kein Gebiet:
                // Die Säulen daneben sollen seine Fläche mit decken.
                continue;
            }
            Polyline p = ed.line;
            for (int i = 1; i < p.size(); i++) {
                double ax = p.x(i - 1);
                double ay = p.y(i - 1);
                double bx = p.x(i);
                double by = p.y(i);
                int k = Math.max(1, (int) Math.ceil(Math.hypot(bx - ax, by - ay) / step));
                for (int j = 0; j <= k; j++) {
                    double t = (double) j / k;
                    int ci = g.col(ax + t * (bx - ax));
                    int cj = g.row(ay + t * (by - ay));
                    if (g.inside(ci, cj) && line[cj * g.w + ci] < 0) {
                        line[cj * g.w + ci] = e;
                        free[cj * g.w + ci] = false;
                    }
                }
            }
        }
        int[] owner = new int[g.size()];
        Arrays.fill(owner, -1);
        int[] nearest = Edt.nearestBackground(free, g.w, g.h);
        for (int p = 0; p < owner.length; p++) {
            owner[p] = nearest[p] >= 0 ? line[nearest[p]] : -1;
        }
        return new SatinTerritory(g, owner);
    }

    /** Kante, zu deren Gebiet (x, y) gehört; −1 außerhalb des Rasters. */
    int at(double x, double y) {
        int i = grid.col(x);
        int j = grid.row(y);
        return grid.inside(i, j) ? owner[j * grid.w + i] : -1;
    }
}
