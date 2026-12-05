package stick.image;

import stick.testkit.Check;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class ImageLoaderTest {

    private static byte[] encode(BufferedImage img, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Check.isTrue(ImageIO.write(img, format, out), "Schreiber für " + format);
        return out.toByteArray();
    }

    private static String message(byte[] data) {
        try {
            ImageLoader.load(data, "x.png");
        } catch (IOException e) {
            return e.getMessage();
        }
        throw new AssertionError("keine Ausnahme");
    }

    public void testPngComesBackAsArgb() throws IOException {
        BufferedImage rgb = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        rgb.setRGB(1, 1, 0x123456);
        BufferedImage img = ImageLoader.load(encode(rgb, "png"), "a.png");
        Check.equal(BufferedImage.TYPE_INT_ARGB, img.getType(), "Typ");
        Check.equal(0xFF123456, img.getRGB(1, 1), "Pixel");
        Check.equal(3, img.getWidth(), "Breite");
    }

    /**
     * Graustufen mit Alpha oder tRNS liest Java als TYPE_CUSTOM in CS_GRAY; die Werte
     * dürfen nicht ein zweites Mal gammakorrigiert werden (128 blieb nicht 128, sondern 188).
     */
    public void testGrayAlphaPngKeepsItsValues() throws IOException {
        // Farbtyp 4 (Grau + Alpha), 8 Bit: (128, 255) und halbtransparent (200, 77).
        BufferedImage la8 = ImageLoader.load(png(4, 8, new byte[]{0, (byte) 128, (byte) 255, (byte) 200, 77}, 2, null),
                "la8.png");
        Check.equal(0xFF808080, la8.getRGB(0, 0), "Grau+Alpha 8 Bit");
        Check.equal(0x4DC8C8C8, la8.getRGB(1, 0), "Grau+Alpha halbtransparent");
        // 16 Bit: 128 · 257 = 0x8080.
        BufferedImage la16 = ImageLoader.load(png(4, 16, new byte[]{0, (byte) 0x80, (byte) 0x80, (byte) 0xFF,
            (byte) 0xFF}, 1, null), "la16.png");
        Check.equal(0xFF808080, la16.getRGB(0, 0), "Grau+Alpha 16 Bit");
        // Farbtyp 0 mit tRNS (Grau 0 durchsichtig).
        BufferedImage trns = ImageLoader.load(png(0, 8, new byte[]{0, (byte) 128, 0}, 2, new byte[]{0, 0}),
                "trns.png");
        Check.equal(0xFF808080, trns.getRGB(0, 0), "Grau mit tRNS");
        Check.equal(0, trns.getRGB(1, 0) >>> 24, "tRNS-Wert durchsichtig");
        // 4 Bit mit tRNS: 8 → 136.
        BufferedImage g4 = ImageLoader.load(png(0, 4, new byte[]{0, (byte) 0x80}, 2, new byte[]{0, 0}), "g4.png");
        Check.equal(0xFF888888, g4.getRGB(0, 0), "Grau 4 Bit mit tRNS");
        // Gegenprobe ohne Alpha (TYPE_BYTE_GRAY war schon richtig).
        BufferedImage g8 = ImageLoader.load(png(0, 8, new byte[]{0, (byte) 128}, 1, null), "g8.png");
        Check.equal(0xFF808080, g8.getRGB(0, 0), "Grau 8 Bit");
    }

    /** Minimales PNG aus Hand: eine Bildzeile {@code row} (mit Filterbyte), {@code w} Pixel breit. */
    private static byte[] png(int colorType, int bitDepth, byte[] row, int w, byte[] trns) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        java.nio.ByteBuffer ihdr = java.nio.ByteBuffer.allocate(13);
        ihdr.putInt(w).putInt(1).put((byte) bitDepth).put((byte) colorType).put((byte) 0).put((byte) 0)
                .put((byte) 0);
        chunk(out, "IHDR", ihdr.array());
        if (trns != null) {
            chunk(out, "tRNS", trns);
        }
        java.util.zip.Deflater d = new java.util.zip.Deflater();
        d.setInput(row);
        d.finish();
        byte[] buf = new byte[256];
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        while (!d.finished()) {
            z.write(buf, 0, d.deflate(buf));
        }
        d.end();
        chunk(out, "IDAT", z.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] t = type.getBytes(StandardCharsets.ISO_8859_1);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(t);
        crc.update(data);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(12 + data.length);
        b.putInt(data.length).put(t).put(data).putInt((int) crc.getValue());
        out.writeBytes(b.array());
    }

    public void testClearGermanErrors() throws IOException {
        Check.isTrue(message(new byte[0]).contains("leer"), "leere Datei");
        Check.isTrue(message("hallo welt, kein bild".getBytes(StandardCharsets.UTF_8)).contains("kein Bild"),
                "kein Bild");
        byte[] webp = "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1);
        Check.isTrue(message(webp).contains("WebP"), "WebP benannt");
        byte[] png = encode(new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB), "png");
        String cut = message(Arrays.copyOf(png, png.length / 2));
        Check.isTrue(cut.contains("beschädigt") || cut.contains("kein lesbares"), "abgeschnitten: " + cut);
    }

    public void testMissingFileMessage() throws IOException {
        Path dir = Files.createTempDirectory("imgload");
        try {
            ImageLoader.load(dir.resolve("fehlt.png"));
            throw new AssertionError("keine Ausnahme");
        } catch (IOException e) {
            Check.isTrue(e.getMessage().contains("gibt es nicht"), e.getMessage());
        } finally {
            Files.delete(dir);
        }
    }

    /** Handyfotos: EXIF-Ausrichtung 6 (90° im Uhrzeigersinn) wird angewandt. */
    public void testJpegExifOrientation() throws IOException {
        BufferedImage src = new BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 16; x++) {
                src.setRGB(x, y, x < 8 ? 0xFF0000 : 0xFFFFFF);
            }
        }
        byte[] jpg = encode(src, "jpg");
        int app0End = 4 + (((jpg[4] & 0xFF) << 8) | (jpg[5] & 0xFF));
        byte[] exif = {(byte) 0xFF, (byte) 0xE1, 0, 34, 'E', 'x', 'i', 'f', 0, 0,
            'M', 'M', 0, 42, 0, 0, 0, 8,
            0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0,
            0, 0, 0, 0};
        byte[] data = new byte[jpg.length + exif.length];
        System.arraycopy(jpg, 0, data, 0, app0End);
        System.arraycopy(exif, 0, data, app0End, exif.length);
        System.arraycopy(jpg, app0End, data, app0End + exif.length, jpg.length - app0End);
        Check.equal(6, ImageLoader.jpegOrientation(data), "Ausrichtung gelesen");
        BufferedImage img = ImageLoader.load(data, "foto.jpg");
        Check.equal(8, img.getWidth(), "gedreht: Breite");
        Check.equal(16, img.getHeight(), "gedreht: Höhe");
        Check.isTrue(((img.getRGB(4, 2) >> 16) & 0xFF) > 200 && ((img.getRGB(4, 2) >> 8) & 0xFF) < 60, "oben rot");
        Check.isTrue((img.getRGB(4, 13) & 0xFF) > 200, "unten weiß");
    }
}
