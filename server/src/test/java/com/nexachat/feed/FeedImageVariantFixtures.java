package com.nexachat.feed;

import com.nexachat.attachment.service.StorageService;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.support.FeedStore;
/** Synthetic image bytes for feed variant tests (no production data). */
public final class FeedImageVariantFixtures {

    private FeedImageVariantFixtures() {}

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

    /** Half transparent left, opaque red right, on a 4:3 canvas. */
    public static byte[] pngWithTransparency(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(0, 0, 0, 0));
            graphics.fillRect(0, 0, width / 2, height);
            graphics.setColor(new Color(220, 20, 20, 255));
            graphics.fillRect(width / 2, 0, width - width / 2, height);
        } finally {
            graphics.dispose();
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
        byte[] prefix = new byte[] {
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
        return prefix;
    }

    public static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    public static FeedImageService.ImageContent content(FeedStore.ImageRow row, byte[] bytes) {
        return new FeedImageService.ImageContent(row,
                new StorageService.StreamHandle(new ByteArrayInputStream(bytes), bytes.length));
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
