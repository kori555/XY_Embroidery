package stick.plan;

import static stick.plan.PlannerFixtures.disc;
import static stick.plan.PlannerFixtures.labels;
import static stick.plan.PlannerFixtures.rect;
import static stick.plan.PlannerFixtures.ring;
import static stick.plan.PlannerFixtures.union;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import stick.image.LabelMap;
import stick.io.DstCheck;
import stick.io.DstOptions;
import stick.io.DstWriter;
import stick.route.CostGrid;
import stick.settings.Machine;
import stick.settings.FillType;
import stick.settings.LayerOverride;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.stitch.StitchPath;
import stick.testkit.Check;
import stick.util.Cancel;
import stick.util.Progress;

/** Ende-zu-Ende-Tests der Planung mit synthetischen Beschriftungen und dem Reihen-Testgenerator. */
public class PlannerTest {

    private static final int RED = 0xC02020;
    private static final int BLUE = 0x2040C0;

    static Plan plan(LabelMap lm, Settings s) {
        return DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE, PlannerFixtures.rows());
    }

    static int count(StitchList l, byte cmd) {
        int c = 0;
        for (int i = 0; i < l.size(); i++) {
            if (l.cmd(i) == cmd) {
                c++;
            }
        }
        return c;
    }

    /** Größter STITCH-Weg auf dem 0,1-mm-Raster (Tschebyschew), wie die Maschine ihn fährt. */
    static long maxStitchUnits(StitchList l) {
        long max = 0;
        int prev = -1;
        for (int i = 0; i < l.size(); i++) {
            if (!l.isNeedle(i)) {
                continue;
            }
            if (prev >= 0 && l.cmd(i) == StitchList.STITCH) {
                long dx = Math.abs(Math.round(l.x(i) * 10) - Math.round(l.x(prev) * 10));
                long dy = Math.abs(Math.round(l.y(i) * 10) - Math.round(l.y(prev) * 10));
                max = Math.max(max, Math.max(dx, dy));
            }
            prev = i;
        }
        return max;
    }

    /** Prüft das Vernähmuster q, a, q, a ab Eintrag i (a = Eintrag i − 1). */
    static void checkTieIn(StitchList l, int i, String what) {
        double ax = l.x(i - 1);
        double ay = l.y(i - 1);
        for (int k = 0; k < 4; k++) {
            Check.equal(Kind.TIE, l.kind(i + k), what + ": Vernähstich " + k);
            Check.equal(StitchList.STITCH, l.cmd(i + k), what + ": Vernähstich ist ein Stich");
        }
        Check.near(0, Math.hypot(l.x(i + 1) - ax, l.y(i + 1) - ay), 0.051, what + ": zurück zum Anfang");
        Check.near(0, Math.hypot(l.x(i + 3) - ax, l.y(i + 3) - ay), 0.051, what + ": wieder am Anfang");
        Check.near(0.8, Math.hypot(l.x(i) - ax, l.y(i) - ay), 0.11, what + ": 0,8 mm weit");
    }

    /** Die Vernähfolge q, b, q, b direkt vor Eintrag i endet mit einem Stich. */
    static void checkTieOff(StitchList l, int i, String what) {
        for (int k = 1; k <= 4; k++) {
            Check.equal(Kind.TIE, l.kind(i - k), what + ": Vernähstich vor der Pause");
        }
        Check.equal(StitchList.STITCH, l.cmd(i - 1), what + ": direkt vor der Pause ein Stich");
    }

    /** Schreibt DST, liest mit DstCheck (Sicht des Backends) und verlangt: keine Probleme. */
    static DstCheck.Report dstCheck(Plan p, Settings s, String name) throws IOException {
        Path dir = Files.createTempDirectory("b5-planner");
        Path f = dir.resolve(name + ".dst");
        try {
            DstWriter.write(p, f, DstOptions.defaults());
            DstCheck.Report r = DstCheck.analyze(f, s.machine);
            Check.isTrue(r.problems.isEmpty(), name + ": DstCheck meldet " + r.problems);
            return r;
        } finally {
            Files.deleteIfExists(f);
            Files.deleteIfExists(dir);
        }
    }

    public void testDiscInRingTwoColours() throws IOException {
        LabelMap lm = labels(60, 60, new int[]{RED, BLUE}, ring(30, 30, 10, 18), disc(30, 30, 10));
        Settings s = new Settings();
        Plan p = plan(lm, s);
        StitchList l = p.stitches;
        Check.equal(1, count(l, StitchList.COLOR_CHANGE), "genau ein Farbwechsel");
        Check.equal(0, count(l, StitchList.TRIM), "kein Schnitt");
        Check.equal(2, p.threads.size(), "zwei Garnfarben");
        Check.equal(RED, p.threads.get(0).rgb, "Ring (größer) zuerst");
        Check.equal(StitchList.JUMP, l.cmd(0), "Anfang: Sprung zum ersten Punkt");
        checkTieIn(l, 1, "Musteranfang");
        int cc = indexOf(l, StitchList.COLOR_CHANGE, 0);
        checkTieOff(l, cc, "vor dem Farbwechsel");
        int tieIn = cc + 1 + (l.kind(cc + 1) == Kind.TIE ? 0 : 1);
        checkTieIn(l, tieIn, "nach dem Farbwechsel");
        Check.atMost(s.machine.maxStepUnits(), maxStitchUnits(l), "keine Bewegung über der Grenze");
        Check.equal(StitchList.END, l.cmd(l.size() - 1), "END am Schluss");
        checkTieOff(l, l.size() - 1, "Musterende");
        // Der Ring endet nahe der Scheibe: Die Fahrt nach dem Farbwechsel ist ein Stich.
        Check.equal(StitchList.STITCH, l.cmd(cc + 1), "kurze Fahrt nach dem Farbwechsel wird genäht");
        DstCheck.Report r = dstCheck(p, s, "ring");
        Check.equal(1, r.colorChanges, "DST: ein Farbwechsel");
        Check.equal(0, r.trims, "DST: kein Schnitt");
    }

    public void testThreeDiscsFiveMmApartBridged() throws IOException {
        LabelMap lm = labels(50, 30, new int[]{RED},
                union(disc(10, 15, 5), disc(25, 15, 5), disc(40, 15, 5)));
        Settings s = new Settings();
        Plan p = plan(lm, s);
        StitchList l = p.stitches;
        Check.equal(0, count(l, StitchList.TRIM), "5 mm Abstand: genähte Brücken, kein Schnitt");
        Check.equal(0, count(l, StitchList.COLOR_CHANGE), "eine Farbe");
        Check.equal(1, count(l, StitchList.JUMP), "nur der Anfangssprung");
        double bridge = kindLength(l, Kind.BRIDGE);
        // Zwei Brücken à ≥ 5 mm; auf dem Rückgrat nur hin, sonst hin und zurück.
        Check.atLeast(9.5, bridge, "Brückenfaden");
        Check.atMost(2 * 2 * 6.5, bridge, "Brücken kurz (MST, keine Umwege)");
        Check.atMost(s.machine.maxStepUnits(), maxStitchUnits(l), "Grenze");
        dstCheck(p, s, "three");
    }

    public void testFarDiscsBecomeTrimPause() throws IOException {
        LabelMap lm = labels(80, 20, new int[]{RED}, union(disc(10, 10, 5), disc(60, 10, 5)));
        Settings s = new Settings();
        Plan p = plan(lm, s);
        StitchList l = p.stitches;
        Check.equal(1, count(l, StitchList.TRIM), "40 mm Abstand: eine Schneide-Pause");
        Check.near(0, kindLength(l, Kind.BRIDGE), 1e-9, "keine genähte Brücke");
        int t = indexOf(l, StitchList.TRIM, 0);
        checkTieOff(l, t, "vor dem Schnitt");
        Check.equal(StitchList.JUMP, l.cmd(t + 1), "nach dem Schnitt: gekurbelte Fahrt");
        Check.equal(Kind.PAUSE_TRAVEL, l.kind(t + 1), "Art der Fahrt");
        checkTieIn(l, t + 2, "nach dem Schnitt");
        Check.isTrue(p.notes.stream().anyMatch(n -> n.contains("Schneide-Pause")), "Hinweis auf die Pause");
        DstCheck.Report r = dstCheck(p, s, "far");
        Check.equal(1, r.trims, "DST: genau ein Schnitt");
        s.machine.maxBridgeMm = 0;
        Check.equal(0, count(plan(lm, s).stitches, StitchList.TRIM), "Brückengrenze 0: immer nähen");
    }

    public void testBridgeHidesUnderLaterColour() throws IOException {
        // Rot (zwei Scheiben, 157 mm²) vor Blau (Streifen, 78 mm²); ohne Blau wären es 14 mm Stoff.
        LabelMap lm = labels(44, 30, new int[]{RED, BLUE},
                union(disc(10, 15, 5), disc(34, 15, 5)), rect(15.5, 12, 28.5, 18));
        Settings s = new Settings();
        Plan p = plan(lm, s);
        StitchList l = p.stitches;
        Check.equal(0, count(l, StitchList.TRIM), "Brücke unter Blau statt Schnitt");
        int red = p.threads.get(0).layer;
        int blue = p.threads.get(1).layer;
        double under = 0;
        double total = 0;
        for (int i = 1; i < l.size(); i++) {
            if (l.kind(i) != Kind.BRIDGE || l.layer(i) != red || !l.isNeedle(i - 1)) {
                continue;
            }
            double len = Math.hypot(l.x(i) - l.x(i - 1), l.y(i) - l.y(i - 1));
            total += len;
            double mx = (l.x(i) + l.x(i - 1)) / 2;
            double my = (l.y(i) + l.y(i - 1)) / 2;
            int px = lm.grid.col(mx);
            int py = lm.grid.row(my);
            if (lm.labels[lm.grid.index(px, py)] == blue) {
                under += len;
            }
        }
        Check.atLeast(12, total, "Brücke vorhanden");
        Check.atLeast(0.85, under / total, "Brücke liegt unter der späteren Farbe");
        dstCheck(p, s, "later");
    }

    public void testBridgeOverEarlierColourBecomesTrimPause() throws IOException {
        // Rot (Rechteck, größer) zuerst; die zwei blauen Scheiben trennen 36 mm fertiges Rot
        // und nur je 1 mm Stoff. Über Rot läge die Brücke so sichtbar wie auf dem Stoff.
        LabelMap lm = labels(60, 30, new int[]{RED, BLUE}, rect(12, 5, 48, 25),
                union(disc(6, 15, 5), disc(54, 15, 5)));
        Settings s = new Settings();
        Plan p = plan(lm, s);
        StitchList l = p.stitches;
        Check.equal(RED, p.threads.get(0).rgb, "Rot zuerst");
        Check.equal(1, count(l, StitchList.TRIM), "Blau: Schnitt statt Brücke über Rot");
        Check.near(0, kindLength(l, Kind.BRIDGE), 1e-9, "keine genähte Brücke");
        Check.atMost(s.machine.maxBridgeMm, Visibility.classify(p).longestVisibleMm(), "nichts lang sichtbar");
        Check.isTrue(p.notes.stream().anyMatch(n -> n.contains("Schneide-Pause") && n.contains("schon Gesticktem")),
                "Hinweis nennt Gesticktes");
        dstCheck(p, s, "overred");
        s.machine.maxBridgeMm = 50;
        Check.equal(0, count(plan(lm, s).stitches, StitchList.TRIM), "mit 50 mm Grenze: genähte Brücke");
    }

    /** „Nur Kontur": Zwischen Außenrand und Loch liegt freie Fläche, keine verdeckte Fahrt. */
    public void testOutlineHoleTravelIsVisible() throws IOException {
        LabelMap lm = labels(50, 50, new int[]{RED}, ring(25, 25, 3, 20));
        Settings s = new Settings();
        s.style.fill = FillType.OUTLINE;
        Plan p = DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE);
        StitchList l = p.stitches;
        Check.equal(1, count(l, StitchList.TRIM), "16 mm über die leere Fläche zum Loch: Schnitt");
        Check.atMost(s.machine.maxBridgeMm, Visibility.classify(p).longestVisibleMm(), "nichts lang sichtbar");
        dstCheck(p, s, "outline");
        LabelMap near = labels(50, 50, new int[]{RED}, ring(25, 25, 14, 20));
        Plan q = DesignPlanner.plan(near, s, Cancel.NEVER, Progress.NONE);
        Check.equal(0, count(q.stitches, StitchList.TRIM), "6 mm zum Loch: genähte Fahrt");
    }

    /** Beginnt der nächste Faden näher als ein Mindeststich an der Nadel, entfällt die Fahrt dorthin. */
    public void testTinyMoveAfterPauseIsDropped() {
        Machine m = new Machine();
        stick.raster.Grid g = new stick.raster.Grid(100, 50, 10);
        CostGrid cost = new CostGrid(g, new int[g.size()], 1, 0.25);
        cost.setLayerInfo(0, 0, true, RED);
        PlanBuilder b = new PlanBuilder(m, cost);
        b.beginLayer(new Plan.Thread(RED, "Rot", 0));
        StitchPath first = new StitchPath();
        for (double x = 1; x <= 5.01; x += 1) {
            first.add(x, 2, Kind.FILL);
        }
        b.append(first, 0);
        b.requestTrim();
        StitchPath second = new StitchPath();
        second.add(5.15, 2.1, Kind.FILL);
        for (double x = 6; x <= 9.01; x += 1) {
            second.add(x, 2.1, Kind.FILL);
        }
        b.append(second, 0);
        StitchList l = Safety.apply(b.finish(), m).stitches();
        int t = indexOf(l, StitchList.TRIM, 0);
        Check.equal(Kind.TIE, l.kind(t + 1), "nach dem Schnitt gleich das Vernähen, keine 0,2-mm-Fahrt");
        Check.near(5, l.x(t + 2), 1e-9, "Vernähen an der Nadel");
        checkTieIn(l, t + 1, "nach dem Schnitt");
        for (int i = 1; i < l.size(); i++) {
            if (l.cmd(i) == StitchList.STITCH && l.kind(i) != Kind.TIE && l.isNeedle(i - 1)) {
                Check.atLeast(m.minStitchMm - 1e-9, Math.hypot(l.x(i) - l.x(i - 1), l.y(i) - l.y(i - 1)),
                        "kein kurzer Stich bei " + i);
            }
        }
    }

    public void testPauseSeparatedLayersAndOverrides() throws IOException {
        LabelMap lm = labels(60, 30, new int[]{RED, BLUE}, disc(12, 15, 8), disc(45, 15, 5));
        Settings s = new Settings();
        LayerOverride o = new LayerOverride();
        o.rgb = BLUE;
        o.order = 0;
        o.threadRgb = 0x00FF00;
        o.name = "Grün";
        s.layers.add(o);
        Plan p = plan(lm, s);
        Check.equal(2, p.threads.size(), "zwei Farben");
        Check.equal("Grün", p.threads.get(0).name, "ausdrückliche Position zuerst");
        Check.equal(0x00FF00, p.threads.get(0).rgb, "eigene Garnfarbe");
        Check.equal(StitchList.JUMP, p.stitches.cmd(indexOf(p.stitches, StitchList.COLOR_CHANGE, 0) + 1),
                "weite Fahrt nach dem Farbwechsel wird gekurbelt");
        dstCheck(p, s, "order");
        o.enabled = false;
        Plan q = plan(lm, s);
        Check.equal(1, q.threads.size(), "abgeschaltete Farbe fehlt");
        Check.equal(0, count(q.stitches, StitchList.COLOR_CHANGE), "kein Farbwechsel");
        o.enabled = true;
        o.style = s.style.copy();
        o.style.fill = FillType.NONE;
        Check.equal(1, plan(lm, s).threads.size(), "„Nicht sticken“ fehlt");
    }

    public void testNoTiesWithoutSetting() throws IOException {
        LabelMap lm = labels(80, 20, new int[]{RED}, union(disc(10, 10, 5), disc(60, 10, 5)));
        Settings s = new Settings();
        s.machine.ties = false;
        Plan p = plan(lm, s);
        for (int i = 0; i < p.stitches.size(); i++) {
            Check.isFalse(p.stitches.kind(i) == Kind.TIE, "ohne Vernähen keine Vernähstiche");
        }
        Check.equal(1, count(p.stitches, StitchList.TRIM), "Schnitt trotzdem");
        dstCheck(p, s, "noties");
    }

    public void testEmptyAndTiny() {
        LabelMap empty = labels(10, 10, new int[]{RED}, (x, y) -> false);
        Plan p = plan(empty, new Settings());
        Check.isTrue(p.isEmpty(), "leer");
        Check.equal(1, p.stitches.size(), "nur END");
        Check.isFalse(p.warnings.isEmpty(), "Warnung");
        LabelMap tiny = labels(10, 10, new int[]{RED}, rect(5, 5, 5.2, 5.2));
        Plan t = plan(tiny, new Settings());
        Check.isTrue(t.isEmpty(), "winzig: nichts");
        Check.isTrue(t.notes.stream().anyMatch(n -> n.contains("winzige")), "Hinweis");
    }

    public void testDeterministicAndProgress() {
        LabelMap lm = labels(60, 60, new int[]{RED, BLUE}, ring(30, 30, 10, 18),
                union(disc(30, 30, 6), disc(52, 52, 4), disc(8, 8, 3)));
        List<Double> seen = new ArrayList<>();
        Plan a = DesignPlanner.plan(lm, new Settings(), Cancel.NEVER, (f, m) -> seen.add(f), PlannerFixtures.rows());
        Plan b = plan(lm, new Settings());
        Check.equal(a.stitches.size(), b.stitches.size(), "gleich lang");
        for (int i = 0; i < a.stitches.size(); i++) {
            Check.isTrue(a.stitches.x(i) == b.stitches.x(i) && a.stitches.y(i) == b.stitches.y(i)
                    && a.stitches.cmd(i) == b.stitches.cmd(i), "gleiche Stiche bei " + i);
        }
        for (int i = 1; i < seen.size(); i++) {
            Check.atLeast(seen.get(i - 1) - 1e-12, seen.get(i), "Fortschritt steigt");
        }
        Check.near(1, seen.get(seen.size() - 1), 1e-12, "endet bei 1");
    }

    /**
     * 100 Stiche/min (Maschinengrenze 21 mm): Fahrt nach Farbwechsel/Schnitt, breites Satin und
     * weite Unterlage bleiben trotzdem in einem DST-Datensatz; alle Formate lassen sich schreiben.
     */
    public void testSlowMachineStaysWithinFileRecord() throws IOException {
        LabelMap lm = labels(72, 44, new int[]{RED, BLUE},
                union(rect(2, 2, 12, 12), rect(2, 22, 70, 40), rect(56, 2, 70, 12)), rect(26, 2, 36, 12));
        for (FillType fill : new FillType[]{FillType.SATIN, FillType.TATAMI}) {
            Settings s = new Settings();
            s.machine.spm = 100;
            s.machine.maxBridgeMm = 5;
            s.style.fill = fill;
            s.style.underlay = stick.settings.UnderlayType.BOTH;
            s.style.underlaySpacingMm = 10;
            Plan p = DesignPlanner.plan(lm, s, Cancel.NEVER, Progress.NONE);
            Check.atMost(DstWriter.MAX_RECORD, maxStitchUnits(p.stitches), fill + ": längster Stich");
            Check.atLeast(1, count(p.stitches, StitchList.TRIM) + count(p.stitches, StitchList.COLOR_CHANGE),
                    fill + ": Pausen mit langer Fahrt");
            DstWriter.encode(p.stitches, "slow", false);
            stick.io.JefWriter.encode(p, java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
            Path dir = Files.createTempDirectory("slow");
            try {
                stick.io.Exporter.write(p, dir.resolve("slow.exp"));
                Files.delete(dir.resolve("slow.exp"));
            } finally {
                Files.deleteIfExists(dir);
            }
            dstCheck(p, s, "slow-" + fill);
        }
    }

    public void testCancel() {
        LabelMap lm = labels(60, 60, new int[]{RED, BLUE}, ring(30, 30, 10, 18), disc(30, 30, 10));
        Cancel c = new Cancel();
        int[] calls = new int[1];
        Check.throwsAny(Cancel.CancelledException.class, () -> DesignPlanner.plan(lm, new Settings(), c,
                (f, m) -> {
                    if (++calls[0] == 3) {
                        c.cancel();
                    }
                }, PlannerFixtures.rows()), "Abbruch");
    }

    static double kindLength(StitchList l, byte kind) {
        double len = 0;
        for (int i = 1; i < l.size(); i++) {
            if (l.kind(i) == kind && l.cmd(i) == StitchList.STITCH && l.isNeedle(i - 1)) {
                len += Math.hypot(l.x(i) - l.x(i - 1), l.y(i) - l.y(i - 1));
            }
        }
        return len;
    }

    static int indexOf(StitchList l, byte cmd, int from) {
        for (int i = from; i < l.size(); i++) {
            if (l.cmd(i) == cmd) {
                return i;
            }
        }
        return -1;
    }
}
