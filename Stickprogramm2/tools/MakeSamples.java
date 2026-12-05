import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.GeneralPath;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Erzeugt die Testbilder in samples/.
 *
 * Aufruf (Java 17 kann Einzeldateien direkt ausfuehren):
 *   java tools/MakeSamples.java samples
 *
 * Die Bilder decken bewusst die Faelle ab, an denen ein Konverter typischerweise
 * scheitert: Transparenz, weicher Verlauf, feine Sprenkel, weiss auf dunkel.
 */
public class MakeSamples {

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "samples");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("Ordner nicht anlegbar: " + dir);
        }

        ImageIO.write(silhouette(), "png", new File(dir, "silhouette.png"));
        ImageIO.write(logo(), "png", new File(dir, "logo.png"));
        ImageIO.write(transparenz(), "png", new File(dir, "transparenz.png"));
        ImageIO.write(verlauf(), "png", new File(dir, "verlauf.png"));
        ImageIO.write(weissAufDunkel(), "png", new File(dir, "weiss-auf-dunkel.png"));
        ImageIO.write(strichzeichnung(), "png", new File(dir, "strichzeichnung.png"));

        System.out.println("Testbilder geschrieben nach " + dir.getAbsolutePath());
    }

    private static Graphics2D setup(BufferedImage bi) {
        Graphics2D g = bi.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    /** Einfarbige Silhouette auf weissem Grund — der klassische Monochrom-Fall. */
    private static BufferedImage silhouette() {
        BufferedImage bi = new BufferedImage(600, 600, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = setup(bi);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 600, 600);

        g.setColor(Color.BLACK);
        // stilisiertes Blatt
        GeneralPath leaf = new GeneralPath(Path2D.WIND_NON_ZERO);
        leaf.moveTo(300, 80);
        leaf.curveTo(480, 180, 500, 380, 300, 520);
        leaf.curveTo(100, 380, 120, 180, 300, 80);
        leaf.closePath();
        g.fill(leaf);

        // Blattadern als Aussparung
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(300, 120, 300, 500);
        for (int i = 0; i < 5; i++) {
            int y = 180 + i * 60;
            g.drawLine(300, y, 300 - 110 + i * 12, y - 45);
            g.drawLine(300, y, 300 + 110 - i * 12, y - 45);
        }
        g.dispose();
        return bi;
    }

    /** Vier klar getrennte Flaechenfarben auf weissem Grund. */
    private static BufferedImage logo() {
        BufferedImage bi = new BufferedImage(600, 400, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = setup(bi);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 600, 400);

        g.setColor(new Color(0x1F4E79));
        g.fill(new RoundRectangle2D.Double(40, 40, 520, 320, 60, 60));

        g.setColor(new Color(0xE8A33D));
        g.fill(new Ellipse2D.Double(90, 90, 220, 220));

        g.setColor(new Color(0xC0392B));
        GeneralPath tri = new GeneralPath();
        tri.moveTo(390, 100);
        tri.lineTo(520, 310);
        tri.lineTo(260, 310);
        tri.closePath();
        g.fill(tri);

        g.setColor(new Color(0x2E8B57));
        g.fill(new Ellipse2D.Double(250, 230, 110, 110));
        g.dispose();
        return bi;
    }

    /** Farbige Formen auf durchsichtigem Grund — testet die Alpha-Behandlung. */
    private static BufferedImage transparenz() {
        BufferedImage bi = new BufferedImage(500, 500, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = setup(bi);
        g.setColor(new Color(0x8E44AD));
        g.fill(new Ellipse2D.Double(60, 60, 380, 380));
        g.setColor(new Color(0xF1C40F));
        GeneralPath star = new GeneralPath();
        for (int i = 0; i < 10; i++) {
            double r = (i % 2 == 0) ? 150 : 65;
            double a = Math.PI / 2 + i * Math.PI / 5;
            double x = 250 + r * Math.cos(a);
            double y = 250 - r * Math.sin(a);
            if (i == 0) {
                star.moveTo(x, y);
            } else {
                star.lineTo(x, y);
            }
        }
        star.closePath();
        g.fill(star);
        g.dispose();
        return bi;
    }

    /** Weicher Verlauf — hier zeigt sich, was die Farbreduktion daraus macht. */
    private static BufferedImage verlauf() {
        BufferedImage bi = new BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = setup(bi);
        g.setPaint(new java.awt.GradientPaint(0, 0, new Color(0x2C3E50), 400, 400, new Color(0xE74C3C)));
        g.fillRect(0, 0, 400, 400);
        g.dispose();
        return bi;
    }

    /**
     * Strichzeichnung: viele getrennte duenne Umrisse, wie bei einer Tuschezeichnung
     * oder einem anatomischen Schaubild.
     *
     * Das ist der harte Fall fuer die Sprungoptimierung: jeder geschlossene Umriss
     * ist eine eigene Flaeche, die angesteuert werden will. Flaechenfuellung
     * zerlegt die duennen Striche zusaetzlich in viele kurze Fragmente — genau
     * hier zeigt sich der Nutzen des Mittellinien-Modus.
     */
    private static BufferedImage strichzeichnung() {
        BufferedImage bi = new BufferedImage(720, 900, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = setup(bi);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 720, 900);
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        // Kopf mit Augen und Mund
        g.draw(new Ellipse2D.Double(280, 40, 160, 190));
        g.draw(new Ellipse2D.Double(315, 100, 34, 34));
        g.draw(new Ellipse2D.Double(375, 100, 34, 34));
        for (int i = 0; i < 6; i++) {
            g.draw(new java.awt.geom.Rectangle2D.Double(318 + i * 14, 175, 12, 26));
        }

        // Wirbelsaeule als Kette einzelner Wirbel
        for (int i = 0; i < 9; i++) {
            g.draw(new RoundRectangle2D.Double(338, 250 + i * 34, 44, 24, 10, 10));
        }

        // Rippen paarweise
        for (int i = 0; i < 7; i++) {
            double y = 285 + i * 34;
            double w = 120 - Math.abs(i - 3) * 14;
            g.draw(new java.awt.geom.Arc2D.Double(338 - w, y - 18, w, 46, 200, 140, Arc2D.OPEN));
            g.draw(new java.awt.geom.Arc2D.Double(382, y - 18, w, 46, 200, 140, Arc2D.OPEN));
        }

        // Becken
        g.draw(new Ellipse2D.Double(268, 560, 90, 110));
        g.draw(new Ellipse2D.Double(362, 560, 90, 110));

        // Arme und Beine als Kette von Roehrenknochen
        double[][] glieder = {
                {250, 300, 60, 150, -25}, {200, 450, 55, 140, -12},
                {470, 300, 60, 150, 25}, {520, 450, 55, 140, 12},
                {282, 690, 66, 150, -6}, {266, 830, 56, 60, -3},
                {438, 690, 66, 150, 6}, {454, 830, 56, 60, 3}
        };
        for (double[] k : glieder) {
            java.awt.geom.AffineTransform old = g.getTransform();
            g.rotate(Math.toRadians(k[4]), k[0] + k[2] / 2, k[1]);
            g.draw(new RoundRectangle2D.Double(k[0], k[1], k[2], k[3], k[2] * 0.8, k[2] * 0.8));
            g.setTransform(old);
        }

        g.dispose();
        return bi;
    }

    /** Weisses Motiv auf dunklem Grund — braucht im Monochrom-Modus --invert. */
    private static BufferedImage weissAufDunkel() {
        BufferedImage bi = new BufferedImage(500, 500, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = setup(bi);
        g.setColor(new Color(0x101820));
        g.fillRect(0, 0, 500, 500);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(28f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Ellipse2D.Double(110, 110, 280, 280));
        g.fill(new Ellipse2D.Double(215, 215, 70, 70));
        g.drawLine(250, 40, 250, 105);
        g.drawLine(250, 395, 250, 460);
        g.dispose();
        return bi;
    }
}
