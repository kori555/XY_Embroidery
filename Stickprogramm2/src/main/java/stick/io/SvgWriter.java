package stick.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;

/**
 * Schreibt die Stiche als SVG in Millimetern (viewBox = Musterfläche + 1 mm Rand).
 *
 * <p>Je Farbblock ein Pfad in Garnfarbe mit 0,4 mm Strichbreite, dazu ein dünner,
 * gestrichelter Pfad für Verbindungen (Klasse {@code c}: TRAVEL, BRIDGE,
 * Pausen-Fahrt) und ein grauer punktierter für Sprünge (Klasse {@code j}), die
 * nach dem Sticken abgeschnitten werden. Blöcke stehen in Stickreihenfolge, spätere
 * Farben liegen also oben.</p>
 */
public final class SvgWriter {

    private static final double MARGIN_MM = 1.0;

    private SvgWriter() {
    }

    public static void write(Plan plan, Path file) throws IOException {
        AtomicFile.write(file, toSvg(plan).getBytes(StandardCharsets.UTF_8));
    }

    public static String toSvg(Plan plan) {
        StitchList s = plan.stitches;
        double[] b = s.bounds();
        if (Double.isNaN(b[0])) {
            b = new double[]{0, 0, 0, 0};
        }
        double x0 = b[0] - MARGIN_MM;
        double y0 = b[1] - MARGIN_MM;
        double w = b[2] - b[0] + 2 * MARGIN_MM;
        double h = b[3] - b[1] + 2 * MARGIN_MM;
        StringBuilder out = new StringBuilder(64 + s.size() * 14);
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        out.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"");
        num(out, w).append("mm\" height=\"");
        num(out, h).append("mm\" viewBox=\"");
        num(out, x0).append(' ');
        num(out, y0).append(' ');
        num(out, w).append(' ');
        num(out, h).append("\">\n");
        out.append("<style>path{fill:none;stroke-linecap:round;stroke-linejoin:round}"
                + ".t{stroke-width:0.4}.c{stroke-width:0.15;stroke-dasharray:0.8 0.5}"
                + ".j{stroke:#888;stroke-width:0.1;stroke-dasharray:0.3 0.6}</style>\n");

        PathData thread = new PathData();
        PathData connector = new PathData();
        PathData jump = new PathData();
        int block = 0;
        boolean has = false;
        double px = 0;
        double py = 0;
        for (int i = 0; i < s.size(); i++) {
            byte c = s.cmd(i);
            if (c == StitchList.COLOR_CHANGE) {
                flush(out, plan, block, thread, connector, jump);
                block++;
                continue;
            }
            if (!s.isNeedle(i)) {
                continue;
            }
            double x = s.x(i);
            double y = s.y(i);
            if (has) {
                PathData target = c == StitchList.JUMP ? jump : Kind.isConnector(s.kind(i)) ? connector : thread;
                target.segment(px, py, x, y);
            }
            has = true;
            px = x;
            py = y;
        }
        flush(out, plan, block, thread, connector, jump);
        return out.append("</svg>\n").toString();
    }

    private static void flush(StringBuilder out, Plan plan, int block, PathData thread, PathData connector,
                              PathData jump) {
        String color = block < plan.threads.size() ? plan.threads.get(block).hex() : "#000000";
        thread.emit(out, "t", color);
        connector.emit(out, "c", color);
        jump.emit(out, "j", null);
    }

    /** Zahl mit höchstens zwei Nachkommastellen, ohne Locale und ohne überflüssige Nullen. */
    static StringBuilder num(StringBuilder sb, double v) {
        long c = Math.round(v * 100.0);
        if (c < 0) {
            sb.append('-');
            c = -c;
        }
        sb.append(c / 100);
        long frac = c % 100;
        if (frac != 0) {
            sb.append('.').append(frac / 10);
            if (frac % 10 != 0) {
                sb.append(frac % 10);
            }
        }
        return sb;
    }

    /** Pfaddaten eines Blocks; zusammenhängende Strecken werden ein Linienzug. */
    private static final class PathData {
        private final StringBuilder d = new StringBuilder();
        private double endX = Double.NaN;
        private double endY = Double.NaN;

        void segment(double ax, double ay, double bx, double by) {
            if (ax != endX || ay != endY) {
                d.append(d.length() == 0 ? "M" : " M");
                num(d, ax).append(' ');
                num(d, ay);
            }
            d.append(" L");
            num(d, bx).append(' ');
            num(d, by);
            endX = bx;
            endY = by;
        }

        void emit(StringBuilder out, String cls, String color) {
            if (d.length() == 0) {
                return;
            }
            out.append("<path class=\"").append(cls).append('"');
            if (color != null) {
                out.append(" stroke=\"").append(color).append('"');
            }
            out.append(" d=\"").append(d).append("\"/>\n");
            d.setLength(0);
            endX = Double.NaN;
            endY = Double.NaN;
        }
    }
}
