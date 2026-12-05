package stick.server;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Bildhilfen für die Antworten: schnelles PNG als Daten-URL, Vorschaubild, Transparenztest. */
final class Images {

    /**
     * PNG-Qualität 8/9 ergibt Deflate-Stufe 1 ({@code 9 − round(9·q)} im JDK-Schreiber). Die Bilder
     * gehen nur über die lokale Schleife; Stufe 1 ist mehrfach schneller als die Vorgabe 4 und
     * kaum größer.
     */
    private static final float FAST_QUALITY = 8f / 9f;

    private Images() {
    }

    static String dataUrl(BufferedImage img) {
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png(img));
    }

    static byte[] png(BufferedImage img) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("png").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 + img.getWidth() * img.getHeight() / 4);
        // Speicherpuffer statt ImageIO-Standard: der legt sonst Zwischendateien im Temp-Ordner an.
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(FAST_QUALITY);
            writer.setOutput(out);
            writer.write(null, new IIOImage(img, null, null), p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    /**
     * Verkleinert auf höchstens {@code max} Pixel Kantenlänge. In Halbierungsschritten, weil ein
     * einziger bilinearer Schritt bei starker Verkleinerung Pixel auslässt und Linien zerreißt.
     */
    static BufferedImage thumbnail(BufferedImage src, int max) {
        int w = src.getWidth();
        int h = src.getHeight();
        double scale = Math.min(1.0, max / (double) Math.max(w, h));
        int tw = Math.max(1, (int) Math.round(w * scale));
        int th = Math.max(1, (int) Math.round(h * scale));
        BufferedImage cur = src;
        int cw = w;
        int ch = h;
        while (cw / 2 >= tw && ch / 2 >= th) {
            cw /= 2;
            ch /= 2;
            cur = resize(cur, cw, ch);
        }
        return cw == tw && ch == th ? cur : resize(cur, tw, th);
    }

    private static BufferedImage resize(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setComposite(AlphaComposite.Src);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** Hat das Bild wenigstens ein nicht ganz deckendes Pixel? */
    static boolean hasAlpha(BufferedImage img) {
        if (!img.getColorModel().hasAlpha()) {
            return false;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        if (img.getType() == BufferedImage.TYPE_INT_ARGB
                && img.getRaster().getDataBuffer() instanceof DataBufferInt db
                && db.getData().length == w * h) {
            // Direkt auf den Pixeln: getRGB kostet bei 60 Megapixeln fast eine Sekunde.
            for (int argb : db.getData()) {
                if (argb >>> 24 != 0xFF) {
                    return true;
                }
            }
            return false;
        }
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            img.getRGB(0, y, w, 1, row, 0, w);
            for (int argb : row) {
                if (argb >>> 24 != 0xFF) {
                    return true;
                }
            }
        }
        return false;
    }
}
