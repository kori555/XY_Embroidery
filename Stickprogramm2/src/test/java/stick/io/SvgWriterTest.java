package stick.io;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.stitch.Kind;
import stick.testkit.Check;

public class SvgWriterTest {

    public SvgWriterTest() {
    }

    private static Document parse(String svg) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8)));
    }

    private static List<Element> paths(Document d, String cls) {
        List<Element> out = new ArrayList<>();
        NodeList all = d.getElementsByTagNameNS("*", "path");
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            if (e.getAttribute("class").equals(cls)) {
                out.add(e);
            }
        }
        return out;
    }

    public void testOnePathPerColourBlockInThreadColour() throws Exception {
        Plan p = IoFixtures.roundtripPlans().get("threads3");
        Document d = parse(SvgWriter.toSvg(p));
        Element svg = d.getDocumentElement();
        Check.equal("svg", svg.getLocalName(), "Wurzel");
        List<Element> threads = paths(d, "t");
        Check.equal(3, threads.size(), "drei Garne, drei Pfade");
        Check.equal("#FFD700", threads.get(0).getAttribute("stroke"), "erstes Garn");
        Check.equal("#000000", threads.get(2).getAttribute("stroke"), "drittes Garn");
        Check.isTrue(SvgWriter.toSvg(p).contains(".t{stroke-width:0.4}"), "Faden 0,4 mm");
    }

    /** viewBox in mm = Einstiche + 1 mm Rand, Koordinaten global (y nach unten). */
    public void testViewBoxInMillimetres() throws Exception {
        Plan p = IoFixtures.roundtripPlans().get("negative");
        Element svg = parse(SvgWriter.toSvg(p)).getDocumentElement();
        double[] b = p.stitches.bounds();
        String[] vb = svg.getAttribute("viewBox").split(" ");
        Check.near(b[0] - 1, Double.parseDouble(vb[0]), 0.006, "x0");
        Check.near(b[1] - 1, Double.parseDouble(vb[1]), 0.006, "y0");
        Check.near(b[2] - b[0] + 2, Double.parseDouble(vb[2]), 0.006, "Breite");
        Check.near(b[3] - b[1] + 2, Double.parseDouble(vb[3]), 0.006, "Höhe");
        Check.isTrue(svg.getAttribute("width").endsWith("mm"), "Breite in mm");
    }

    public void testConnectorsAndJumpsInOwnClasses() throws Exception {
        Plan p = IoFixtures.roundtripPlans().get("trimjump");
        Document d = parse(SvgWriter.toSvg(p));
        Check.equal(1, paths(d, "c").size(), "Verbindungen (TRAVEL, BRIDGE) als eigener Pfad");
        Check.equal(1, paths(d, "j").size(), "Sprünge nach den Schnitten");
        String c = paths(d, "c").get(0).getAttribute("d");
        Check.isTrue(c.startsWith("M10 0 L10 1.6"), "Verbindung beginnt am Ende der Füllung: " + c);
        Check.equal("#333333", paths(d, "c").get(0).getAttribute("stroke"), "Verbindung in Garnfarbe");
    }

    public void testNumberFormat() {
        Check.equal("0", SvgWriter.num(new StringBuilder(), -0.004).toString(), "−0,004");
        Check.equal("-0.05", SvgWriter.num(new StringBuilder(), -0.05).toString(), "−0,05");
        Check.equal("12.3", SvgWriter.num(new StringBuilder(), 12.30).toString(), "12,30");
        Check.equal("7", SvgWriter.num(new StringBuilder(), 7.0).toString(), "7");
        Check.equal("1.05", SvgWriter.num(new StringBuilder(), 1.05).toString(), "1,05");
    }

    public void testEmptyPlanIsValidSvg() throws Exception {
        Document d = parse(SvgWriter.toSvg(IoFixtures.plan(new StitchList(), 0)));
        Check.equal(0, d.getElementsByTagNameNS("*", "path").getLength(), "keine Pfade");
        StitchList one = new StitchList();
        one.stitch(3, 4, Kind.FILL, 0);
        Check.equal(0, parse(SvgWriter.toSvg(IoFixtures.plan(one, 0))).getElementsByTagNameNS("*", "path")
                .getLength(), "ein Punkt ergibt keinen Stich");
    }
}
