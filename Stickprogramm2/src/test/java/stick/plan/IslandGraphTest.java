package stick.plan;

import static stick.plan.PlannerFixtures.disc;
import static stick.plan.PlannerFixtures.labels;
import static stick.plan.PlannerFixtures.rect;
import static stick.plan.PlannerFixtures.union;

import java.util.ArrayList;
import java.util.List;

import stick.fill.Region;
import stick.image.LabelMap;
import stick.raster.Labeling;
import stick.route.CostGrid;
import stick.testkit.Check;
import stick.util.Cancel;

public class IslandGraphTest {

    /** Inseln der Farbe {@code label} und ein Kostenraster (Ebenen in Beschriftungsreihenfolge). */
    private static List<Region> regions(LabelMap lm, int label) {
        boolean[] m = lm.mask(label);
        Labeling lab = Labeling.of(m, lm.w, lm.h, true);
        List<Region> rs = new ArrayList<>();
        for (int c = 0; c < lab.count; c++) {
            rs.add(Region.of(label, c, m, lm.grid, lab, c));
        }
        return rs;
    }

    private static CostGrid cost(LabelMap lm, int current) {
        CostGrid c = new CostGrid(lm.grid, lm.labels.clone(), lm.count(), 0.25);
        for (int l = 0; l < lm.count(); l++) {
            c.setLayerInfo(l, l, true, lm.rgb(l));
        }
        c.setCurrent(current);
        return c;
    }

    private static IslandGraph.Edge edge(List<IslandGraph.Edge> es, int a, int b) {
        for (IslandGraph.Edge e : es) {
            if (e.a == Math.min(a, b) && e.b == Math.max(a, b)) {
                return e;
            }
        }
        return null;
    }

    public void testVoronoiNeighboursOfARow() {
        LabelMap lm = labels(50, 30, new int[]{0xC02020},
                union(disc(10, 15, 5), disc(25, 15, 5), disc(40, 15, 5)));
        List<Region> rs = regions(lm, 0);
        CostGrid c = cost(lm, 0);
        List<IslandGraph.Edge> es = new IslandGraph(c).build(rs, lm.grid, Cancel.NEVER);
        IslandGraph.Edge e01 = edge(es, 0, 1);
        IslandGraph.Edge e12 = edge(es, 1, 2);
        Check.isTrue(e01 != null && e12 != null, "Nachbarn verbunden");
        Check.isTrue(edge(es, 0, 2) == null || edge(es, 0, 2).cost > e01.cost + e12.cost - 1e-9,
                "keine billigere Abkürzung über die mittlere Insel");
        for (IslandGraph.Edge e : new IslandGraph.Edge[]{e01, e12}) {
            Check.near(5.0, e.visibleMm, 0.45, "Brücke ≈ 5 mm über Stoff");
            Check.near(5.0 * CostGrid.BARE, e.cost, 0.1 * 5.0 * CostGrid.BARE, "Kosten ≈ 5 mm × Stoff");
            Check.isTrue(rs.get(e.a).contains(e.path.x(0), e.path.y(0)), "Start in Insel a");
            Check.isTrue(rs.get(e.b).contains(e.path.lastX(), e.path.lastY()), "Ende in Insel b");
            Check.atMost(5.9, e.path.length(), "fast gerade");
        }
    }

    public void testPrefersLaterColour() {
        // Rot (Ebene 0) zweimal, oberhalb Blau (Ebene 1, später): lieber 2 × 2 mm Stoff und
        // 20 mm unter Blau als 14 mm gerade über Stoff.
        LabelMap lm = labels(44, 40, new int[]{0xC02020, 0x2040C0},
                union(disc(10, 25, 5), disc(34, 25, 5)), rect(12, 14, 32, 18));
        Check.equal(0xC02020, lm.rgb(0), "Rot hat die größere Fläche");
        List<Region> rs = regions(lm, 0);
        List<IslandGraph.Edge> es = new IslandGraph(cost(lm, 0)).build(rs, lm.grid, Cancel.NEVER);
        IslandGraph.Edge e = edge(es, 0, 1);
        Check.atMost(10, e.visibleMm, "unter Blau statt 14 mm Stoff");
        double minY = Double.POSITIVE_INFINITY;
        for (int i = 0; i < e.path.size(); i++) {
            minY = Math.min(minY, e.path.y(i));
        }
        Check.atMost(18, minY, "Weg führt durch den blauen Streifen");
    }

    public void testVisibleOverEarlierColourCounts() {
        // Rot (Rechteck, Ebene 0, zuerst), Blau (Ebene 1) zwei Scheiben links und rechts davon:
        // Die Brücke liegt fast ganz auf fertigem Rot — sichtbar, obwohl kaum Stoff.
        LabelMap lm = labels(60, 30, new int[]{0xC02020, 0x2040C0}, rect(12, 5, 48, 25),
                union(disc(6, 15, 5), disc(54, 15, 5)));
        List<Region> rs = regions(lm, 1);
        CostGrid c = cost(lm, 1);
        IslandGraph.Edge e = edge(new IslandGraph(c).build(rs, lm.grid, Cancel.NEVER), 0, 1);
        Check.atMost(3, c.classify(e.path)[3], "kaum Stoff am Stück");
        Check.atLeast(36, e.visibleMm, "sichtbar: Stoff und Rot zusammen");
    }

    public void testTouchingIslandsGetDirectEdge() {
        // Zwei Streifen, ein Pixel (0,1 mm) auseinander, in derselben Kostenzelle [9,75; 10).
        LabelMap lm = labels(20, 10, new int[]{0xC02020}, union(rect(2, 2, 9.8, 8), rect(9.9, 2, 18, 8)));
        List<Region> rs = regions(lm, 0);
        Check.equal(2, rs.size(), "zwei Inseln");
        List<IslandGraph.Edge> es = new IslandGraph(cost(lm, 0)).build(rs, lm.grid, Cancel.NEVER);
        IslandGraph.Edge e = edge(es, 0, 1);
        Check.near(0, e.cost, 1e-12, "direkte Kante");
        Check.atMost(0.25 * Math.sqrt(2), e.path.length(), "von Pixel zu Pixel in derselben Zelle");
    }
}
