package com.nexachat.notes;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
/** Synthetic image bytes for Notes variant tests (no production data). */
public final class NotesImageVariantFixtures {

    private NotesImageVariantFixtures() {}

    public static byte[] jpeg(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int r = ((x * 255) / width) ^ ((x * 31 + y * 17) & 0x3f);
                int g = ((y * 255) / height) ^ ((x * 13 + y * 29) & 0x3f);
                int b = ((x + y) * 127) / (width + height);
                image.setRGB(x, y, (clamp(r) << 16) | (clamp(g) << 8) | clamp(b));
            }
        }
        return write(image, "jpeg");
    }

    /** Half transparent left, noisy red-dominant right, on a 4:3 canvas. */
    public static byte[] pngWithTransparency(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = width / 2; x < width; x++) {
                int noise = (x * 73 + y * 151 + ((x * 31) ^ (y * 17))) & 0x3f;
                int r = 175 + noise;
                int g = 15 + ((noise * 3) & 0x1f);
                int b = 20 + ((noise * 5) & 0x1f);
                image.setRGB(x, y, (255 << 24) | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b));
            }
        }
        return write(image, "png");
    }

    public static byte[] flatPng(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, 0xf0f0f0);
            }
        }
        return write(image, "png");
    }

    public static BufferedImage decode(byte[] bytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) {
            throw new IOException("Unreadable test image");
        }
        return image;
    }

    /** Valid SOF0 header claiming 16384x16384 pixels without pixel data. */
    public static byte[] oversizedJpegHeader() {
        return new byte[] {
                (byte) 0xff, (byte) 0xd8,
                (byte) 0xff, (byte) 0xc0,
                0x00, 0x11,
                0x08,
                0x40, 0x00,
                0x40, 0x00,
                0x03,
                0x01, 0x22, 0x00,
                0x02, 0x11, 0x01,
                0x03, 0x11, 0x01,
                (byte) 0xff, (byte) 0xd9
        };
    }

    public static byte[] webp() {
        return bytes("RIFF\u0024\u0000\u0000\u0000WEBPVP8 fake");
    }

    /** PNG signature + IHDR claiming 100000x100000 pixels (no pixel data). */
    public static byte[] pixelBombPng() {
        return new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a,
                0x00, 0x00, 0x00, 0x0d,
                'I', 'H', 'D', 'R',
                0x00, 0x01, (byte) 0x86, (byte) 0xa0,
                0x00, 0x01, (byte) 0x86, (byte) 0xa0,
                0x08, 0x06, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00
        };
    }

    public static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] write(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, format, out)) {
            throw new IOException("No ImageIO writer for " + format);
        }
        return out.toByteArray();
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
