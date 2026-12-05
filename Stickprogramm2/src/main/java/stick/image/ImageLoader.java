package stick.image;

import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.Raster;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Iterator;

/**
 * Liest Bilddateien und liefert sie immer als {@link BufferedImage#TYPE_INT_ARGB}.
 *
 * <p>Fehler kommen als {@link IOException} mit einem deutschen Satz, den die Oberfläche
 * unverändert zeigen kann. JPEG-Fotos werden nach ihrer EXIF-Ausrichtung gedreht — Handyfotos
 * von Aufnähern stünden sonst quer.</p>
 */
public final class ImageLoader {

    /** Obergrenze, damit ein Riesenbild nicht den Speicher sprengt (ARGB: 4 Byte je Pixel). */
    static final long MAX_PIXELS = 60_000_000L;

    private ImageLoader() {
    }

    public static BufferedImage load(Path file) throws IOException {
        byte[] data;
        try {
            data = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            throw new IOException("Die Datei „" + file + "“ gibt es nicht.", e);
        }
        Path name = file.getFileName();
        return load(data, name == null ? file.toString() : name.toString());
    }

    /**
     * @param nameForErrors Dateiname für Fehlermeldungen
     */
    public static BufferedImage load(byte[] data, String nameForErrors) throws IOException {
        String name = "„" + nameForErrors + "“";
        if (data == null || data.length == 0) {
            throw new IOException("Die Datei " + name + " ist leer.");
        }
        String foreign = foreignFormat(data);
        if (foreign != null) {
            throw new IOException(name + " ist ein " + foreign + "-Bild. Unterstützt werden PNG, JPEG, GIF und BMP"
                    + " — bitte vorher in PNG umwandeln.");
        }
        BufferedImage raw = decode(data, name);
        BufferedImage argb = toArgb(raw);
        int orientation = jpegOrientation(data);
        return orientation > 1 ? orient(argb, orientation) : argb;
    }

    private static BufferedImage decode(byte[] data, String name) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IOException(name + " ist kein Bild in einem unterstützten Format (PNG, JPEG, GIF oder BMP).");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long w = reader.getWidth(0);
                long h = reader.getHeight(0);
                if (w * h > MAX_PIXELS) {
                    throw new IOException(String.format("%s ist mit %d × %d Pixeln zu groß (höchstens %d Megapixel)."
                            + " Bitte vorher verkleinern.", name, w, h, MAX_PIXELS / 1_000_000));
                }
                BufferedImage img = reader.read(0);
                if (img == null) {
                    throw new IOException(name + " enthält kein lesbares Bild.");
                }
                return img;
            } catch (IIOException e) {
                String msg = String.valueOf(e.getMessage());
                if (msg.contains("Unsupported Image Type") || msg.contains("CMYK")) {
                    throw new IOException(name + " ist ein JPEG im CMYK-Farbraum. Bitte als RGB-Bild"
                            + " (z. B. PNG) speichern.", e);
                }
                throw new IOException(name + " ist beschädigt oder unvollständig (" + msg + ").", e);
            } catch (RuntimeException e) {
                // Manche Dekoder werfen bei kaputten Dateien Laufzeitfehler statt IIOException.
                throw new IOException(name + " ist beschädigt oder unvollständig.", e);
            } finally {
                reader.dispose();
            }
        }
    }

    /** Erkennt verbreitete Formate, die ImageIO nicht kann, damit die Meldung sagt, woran es liegt. */
    private static String foreignFormat(byte[] d) {
        if (startsWith(d, 0, "RIFF") && startsWith(d, 8, "WEBP")) {
            return "WebP";
        }
        if (startsWith(d, 4, "ftyp") && (startsWith(d, 8, "heic") || startsWith(d, 8, "heix")
                || startsWith(d, 8, "mif1") || startsWith(d, 8, "msf1") || startsWith(d, 8, "avif"))) {
            return startsWith(d, 8, "avif") ? "AVIF" : "HEIC";
        }
        if (startsWith(d, 0, "%PDF")) {
            return "PDF";
        }
        if (startsWith(d, 0, "II*\0") || startsWith(d, 0, "MM\0*")) {
            return "TIFF";
        }
        String head = new String(d, 0, Math.min(d.length, 256), StandardCharsets.ISO_8859_1).trim();
        if (head.startsWith("<svg") || (head.startsWith("<?xml") && head.contains("<svg"))) {
            return "SVG";
        }
        return null;
    }

    private static boolean startsWith(byte[] d, int at, String s) {
        if (d.length < at + s.length()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (d[at + i] != (byte) s.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    static BufferedImage toArgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_ARGB) {
            return src;
        }
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        if (isCustomGray(src)) {
            copyGray(src, out);
            return out;
        }
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    /**
     * Graustufen mit Alpha (PNG-Farbtyp 4) oder mit tRNS liefert der PNG-Leser als
     * TYPE_CUSTOM im „linearen“ CS_GRAY. Die Werte sind aber wie bei TYPE_BYTE_GRAY schon
     * gammakodiert; {@code drawImage} rechnete sie ein zweites Mal nach sRGB um (128 → 188).
     */
    private static boolean isCustomGray(BufferedImage src) {
        ColorModel cm = src.getColorModel();
        return src.getType() == BufferedImage.TYPE_CUSTOM
                && cm.getColorSpace() == ColorSpace.getInstance(ColorSpace.CS_GRAY)
                && !cm.isAlphaPremultiplied()
                && src.getRaster().getNumBands() == (cm.hasAlpha() ? 2 : 1);
    }

    /** Grauwert (Band 0) und Alpha (Band 1) unverändert auf 8 Bit skaliert übernehmen. */
    private static void copyGray(BufferedImage src, BufferedImage out) {
        Raster r = src.getRaster();
        boolean alpha = src.getColorModel().hasAlpha();
        double scaleG = 255.0 / ((1 << r.getSampleModel().getSampleSize(0)) - 1);
        double scaleA = alpha ? 255.0 / ((1 << r.getSampleModel().getSampleSize(1)) - 1) : 0;
        int w = src.getWidth();
        int[] gray = new int[w];
        int[] alp = new int[w];
        int[] row = new int[w];
        for (int y = 0; y < src.getHeight(); y++) {
            r.getSamples(0, y, w, 1, 0, gray);
            if (alpha) {
                r.getSamples(0, y, w, 1, 1, alp);
            }
            for (int x = 0; x < w; x++) {
                int g = (int) Math.round(gray[x] * scaleG);
                int a = alpha ? (int) Math.round(alp[x] * scaleA) : 255;
                row[x] = a << 24 | g << 16 | g << 8 | g;
            }
            out.setRGB(0, y, w, 1, row, 0, w);
        }
    }

    // ------------------------------------------------------------ EXIF-Ausrichtung

    /** EXIF-Tag 0x0112 eines JPEG (1 … 8), 1 wenn keins oder kein JPEG. */
    static int jpegOrientation(byte[] d) {
        if (d.length < 4 || (d[0] & 0xFF) != 0xFF || (d[1] & 0xFF) != 0xD8) {
            return 1;
        }
        int p = 2;
        while (p + 4 <= d.length && (d[p] & 0xFF) == 0xFF) {
            int marker = d[p + 1] & 0xFF;
            int len = ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
            if (marker == 0xDA || marker == 0xD9 || len < 2) {
                return 1;
            }
            if (marker == 0xE1 && startsWith(d, p + 4, "Exif\0\0")) {
                return exifOrientation(d, p + 10, Math.min(d.length, p + 2 + len));
            }
            p += 2 + len;
        }
        return 1;
    }

    private static int exifOrientation(byte[] d, int tiff, int end) {
        if (tiff + 8 > end) {
            return 1;
        }
        boolean little = d[tiff] == 'I';
        int ifd = tiff + (int) read(d, tiff + 4, 4, little);
        if (ifd < tiff || ifd + 2 > end) {
            return 1;
        }
        int entries = (int) read(d, ifd, 2, little);
        for (int e = 0; e < entries; e++) {
            int at = ifd + 2 + 12 * e;
            if (at + 12 > end) {
                return 1;
            }
            if (read(d, at, 2, little) == 0x0112) {
                int v = (int) read(d, at + 8, 2, little);
                return v >= 1 && v <= 8 ? v : 1;
            }
        }
        return 1;
    }

    private static long read(byte[] d, int at, int bytes, boolean little) {
        long v = 0;
        for (int i = 0; i < bytes; i++) {
            int b = d[at + (little ? bytes - 1 - i : i)] & 0xFF;
            v = (v << 8) | b;
        }
        return v;
    }

    /** Dreht/spiegelt nach EXIF-Ausrichtung 2 … 8 in die aufrechte Lage. */
    static BufferedImage orient(BufferedImage src, int o) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] in = src.getRGB(0, 0, w, h, null, 0, w);
        boolean swap = o >= 5;
        int ow = swap ? h : w;
        int oh = swap ? w : h;
        int[] out = new int[ow * oh];
        for (int y = 0; y < oh; y++) {
            for (int x = 0; x < ow; x++) {
                int sx;
                int sy;
                switch (o) {
                    case 2 -> { sx = w - 1 - x; sy = y; }
                    case 3 -> { sx = w - 1 - x; sy = h - 1 - y; }
                    case 4 -> { sx = x; sy = h - 1 - y; }
                    case 5 -> { sx = y; sy = x; }
                    case 6 -> { sx = y; sy = h - 1 - x; }
                    case 7 -> { sx = w - 1 - y; sy = h - 1 - x; }
                    default -> { sx = w - 1 - y; sy = x; }
                }
                out[y * ow + x] = in[sy * w + sx];
            }
        }
        BufferedImage res = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB);
        res.setRGB(0, 0, ow, oh, out, 0, ow);
        return res;
    }
}
