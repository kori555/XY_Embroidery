package stick.io;

import java.util.Arrays;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;
import stick.testkit.Check;

public class DstReaderTest {

    public DstReaderTest() {
    }

    /** Jeder Nadelpunkt des Plans kommt auf 0,1 mm genau zurück, relativ zum Ursprung in der Mitte. */
    public void testRoundTripKeepsEveryNeedlePoint() {
        for (var e : IoFixtures.roundtripPlans().entrySet()) {
            String name = e.getKey();
            StitchList plan = e.getValue().stitches;
            StitchList view = DstReader.interpolateTrims(
                    DstReader.decode(DstWriter.encode(plan, name, false)).stitches, 3).stitches();
            double[] b = plan.bounds();
            long ox = Math.round((u(b[0]) + u(b[2])) / 2.0);
            long oy = Math.round((u(b[1]) + u(b[3])) / 2.0);
            int k = 0;
            long px = 0;
            long py = 0;
            boolean first = true;
            for (int i = 0; i < plan.size(); i++) {
                byte c = plan.cmd(i);
                if (c == StitchList.END) {
                    continue;
                }
                if (c == StitchList.TRIM || c == StitchList.COLOR_CHANGE) {
                    Check.equal(c, view.cmd(k++), name + ": Befehl von Eintrag " + i);
                    continue;
                }
                long tx = u(plan.x(i)) - ox;
                long ty = u(plan.y(i)) - oy;
                // Zwischenpunkte mehrteiliger Sprünge (und der Anfahrt) überspringen; der letzte trifft genau.
                while (view.cmd(k) == StitchList.JUMP && (u(view.x(k)) != tx || u(view.y(k)) != ty)) {
                    k++;
                }
                Check.equal(tx, u(view.x(k)), name + ": x von Eintrag " + i);
                Check.equal(ty, u(view.y(k)), name + ": y von Eintrag " + i);
                boolean jump = c == StitchList.JUMP || first && (tx != px || ty != py);
                Check.equal(jump ? StitchList.JUMP : StitchList.STITCH, view.cmd(k), name + ": Art von Eintrag " + i);
                first = false;
                px = tx;
                py = ty;
                k++;
            }
            Check.equal(StitchList.END, view.cmd(k), name + ": END zuletzt");
            Check.equal(view.size(), k + 1, name + ": nichts nach END");
        }
    }

    private static long u(double mm) {
        return Math.round(mm * 10.0);
    }

    public void testHeaderFieldsAndEndInfo() {
        Plan p = IoFixtures.roundtripPlans().get("colors2");
        byte[] f = DstWriter.encode(p.stitches, "Farben", false);
        DstReader.Result r = DstReader.decode(f);
        Check.equal("Farben", r.header.get("LA"), "LA");
        Check.equal("2", r.header.get("CO"), "CO");
        Check.equal("******", r.header.get("PD"), "PD");
        Check.isTrue(r.hasEnd, "END gelesen");
        Check.equal(0, r.recordsAfterEnd, "nichts nach END");
        byte[] longer = Arrays.copyOf(f, f.length + 6);
        DstReader.Result r2 = DstReader.decode(longer);
        Check.equal(2, r2.recordsAfterEnd, "zwei Datensätze nach END");
        Check.equal(r.stitches.size(), r2.stitches.size(), "Lesen endet bei END");
        DstReader.Result cut = DstReader.decode(Arrays.copyOf(f, f.length - 3));
        Check.isFalse(cut.hasEnd, "ohne END");
    }

    /** Die pyembroidery-Regeln, geprüft gegen dieselben Folgen in roundtrip.py. */
    public void testInterpolateTrimsFollowsPyembroidery() {
        var plans = RoundtripDump.checkOnlyPlans();
        Check.equal(0, trims("unpaused2", plans), "2 Sprünge nach Stich: kein Schnitt");
        Check.equal(1, trims("unpaused3", plans), "3 Sprünge nach Stich: Schnitt");
        Check.equal(0, trims("afterColor4", plans), "Sprünge nach Farbwechsel: kein Schnitt");
        Check.equal(2, trims("trimNoTravel", plans), "zwei Schnittdreier");
        StitchList zero = view("zeroChain", plans);
        int jumps = 0;
        for (int i = 0; i < zero.size(); i++) {
            jumps += zero.cmd(i) == StitchList.JUMP ? 1 : 0;
        }
        Check.equal(1, jumps, "Kette mit Summe 0 fällt weg, nur die Anfahrt bleibt");
        StitchList u3 = view("unpaused3", plans);
        Check.equal(StitchList.STITCH, u3.cmd(1), "Stich vor dem Schnitt");
        Check.equal(StitchList.TRIM, u3.cmd(2), "Schnitt vor der Kette");
        Check.near(u3.x(1), u3.x(2), 1e-9, "Schnitt liegt auf dem Stich davor");
    }

    private static StitchList view(String name, java.util.Map<String, Plan> plans) {
        byte[] f = DstWriter.encode(plans.get(name).stitches, name, false);
        return DstReader.interpolateTrims(DstReader.decode(f).stitches, 3).stitches();
    }

    private static int trims(String name, java.util.Map<String, Plan> plans) {
        StitchList v = view(name, plans);
        int n = 0;
        for (int i = 0; i < v.size(); i++) {
            n += v.cmd(i) == StitchList.TRIM ? 1 : 0;
        }
        return n;
    }

    public void testSourceIndexPointsToRawRecord() {
        StitchList s = new StitchList();
        s.stitch(0, 0, Kind.FILL, 0);
        s.stitch(1, 0, Kind.FILL, 0);
        s.add(StitchList.TRIM, 1, 0, Kind.FILL, 0);
        s.add(StitchList.JUMP, 20, 0, Kind.PAUSE_TRAVEL, 0);
        s.stitch(20, 1, Kind.FILL, 0);
        StitchList raw = DstReader.decode(DstWriter.encode(s, "q", false)).stitches;
        DstReader.TrimView tv = DstReader.interpolateTrims(raw, 3);
        for (int i = 0; i < tv.stitches().size(); i++) {
            int src = tv.source()[i];
            if (tv.stitches().cmd(i) == StitchList.TRIM) {
                Check.isTrue(DstCheck.isTrimTriple(raw, src), "TRIM zeigt auf den Dreier");
            } else {
                Check.equal(raw.cmd(src), tv.stitches().cmd(i), "Befehl an der Quelle");
            }
        }
    }
}
