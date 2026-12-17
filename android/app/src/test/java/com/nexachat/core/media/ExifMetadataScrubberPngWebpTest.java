package com.nexachat.core.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import org.junit.Test;

public final class ExifMetadataScrubberPngWebpTest {

    private static final String GPS = "GPSLatitude=47.6062, GPSLongitude=-122.3321";
    private static final String XMP_PACKET =
            "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>"
                    + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                    + GPS
                    + " http://ns.adobe.com/xap/1.0/"
                    + "</x:xmpmeta>"
                    + "<?xpacket end=\"w\"?>";

    @Test
    public void stripsAllPngTextAndExifChunksWhileKeepingImageChunksAndOrientation()
            throws Exception {
        byte[] png = pngWithMetadata();

        byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(png, "image/png");

        assertTrue(stripped.length < png.length);
        assertFalse(contains(stripped, "GPSLatitude"));
        assertFalse(contains(stripped, "XML:com.adobe.xmp"));
        assertFalse(contains(stripped, "http://ns.adobe.com/xap/1.0/"));
        assertFalse(contains(stripped, "tEXt"));
        assertFalse(contains(stripped, "zTXt"));
        assertFalse(contains(stripped, "iTXt"));
        assertTrue(contains(stripped, "IHDR"));
        assertTrue(contains(stripped, "IDAT"));
        assertTrue(contains(stripped, "IEND"));
        assertArrayEquals(new byte[] {1, 2, 3, 4}, findChunkData(stripped, "IDAT"));
        assertEquals(6, ExifMetadataScrubber.readOrientation(stripped, "image/png"));
    }

    @Test
    public void pngWithoutMetadataIsReturnedUnchanged() throws Exception {
        byte[] clean = pngChunk("IHDR", new byte[13]);
        byte[] png = concat(
                pngSignature(),
                clean,
                pngChunk("IDAT", new byte[] {9, 8, 7}),
                pngChunk("IEND", new byte[0]));

        byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(png, "image/png");

        assertSame(png, stripped);
    }

    @Test
    public void pngTextOnlyMetadataIsRemovedEvenWithoutExif() throws Exception {
        byte[] png = concat(
                pngSignature(),
                pngChunk("IHDR", new byte[13]),
                pngChunk("tEXt", "Author\0GPS=47.6".getBytes(StandardCharsets.ISO_8859_1)),
                pngChunk("IDAT", new byte[] {1}),
                pngChunk("IEND", new byte[0]));

        byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(png, "image/png");

        assertFalse(contains(stripped, "GPS=47.6"));
        assertFalse(contains(stripped, "tEXt"));
        assertTrue(contains(stripped, "IDAT"));
        assertEquals(1, ExifMetadataScrubber.readOrientation(stripped, "image/png"));
    }

    @Test
    public void stripsWebpExifAndXmpChunksAndClearsVp8xFlags() throws Exception {
        byte[] webp = webpWithMetadata(6, true);

        byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(webp, "image/webp");

        assertTrue(stripped.length < webp.length);
        byte[] strippedExif = findChunkData(stripped, "EXIF");
        assertTrue("only the orientation-only EXIF chunk may remain", strippedExif.length <= 40);
        assertFalse(contains(strippedExif, "GPS"));
        assertFalse(contains(stripped, "XMP "));
        assertFalse(contains(stripped, GPS));
        assertFalse(contains(stripped, "xpacket"));
        assertTrue(contains(stripped, "VP8 "));
        assertTrue(contains(stripped, "VP8X"));
        assertEquals(stripped.length - 8, readU32Le(stripped, 4));
        byte vp8xFlags = findChunkData(stripped, "VP8X")[0];
        assertEquals(0x08, vp8xFlags & 0x0C);
        assertEquals(6, ExifMetadataScrubber.readOrientation(stripped, "image/webp"));
    }

    @Test
    public void stripsWebpMetadataChunksWhenOrientationIsNormal() throws Exception {
        byte[] webp = webpWithMetadata(1, true);

        byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(webp, "image/webp");

        assertFalse(contains(stripped, "EXIF"));
        assertFalse(contains(stripped, "XMP "));
        byte vp8xFlags = findChunkData(stripped, "VP8X")[0];
        assertEquals(0, vp8xFlags & 0x0C);
        assertEquals(1, ExifMetadataScrubber.readOrientation(stripped, "image/webp"));
    }

    @Test
    public void webpWithoutMetadataIsReturnedUnchanged() throws Exception {
        byte[] clean = concat(
                ascii("RIFF"), le32(0), ascii("WEBP"),
                webpChunk("VP8X", new byte[] {0x00, 0, 0, 0, 1, 0, 0, 1, 0, 0}),
                webpChunk("VP8 ", new byte[] {1, 2, 3}));
        writeU32Le(clean, 4, clean.length - 8);

        byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(clean, "image/webp");

        assertSame(clean, stripped);
    }

    @Test
    public void stripXmpPayloadsZeroesCompletePacketsWithoutChangingLength() throws Exception {
        byte[] source = concat(
                ascii("HEIC-PREFIX"),
                XMP_PACKET.getBytes(StandardCharsets.UTF_8),
                ascii("HEIC-SUFFIX"));
        assertTrue(ExifMetadataScrubber.containsXmpMetadata(source));

        byte[] cleaned = ExifMetadataScrubber.stripXmpPayloads(source);

        assertEquals(source.length, cleaned.length);
        assertArrayEquals(ascii("HEIC-PREFIX"), java.util.Arrays.copyOfRange(cleaned, 0, 11));
        assertArrayEquals(ascii("HEIC-SUFFIX"),
                java.util.Arrays.copyOfRange(cleaned, cleaned.length - 11, cleaned.length));
        assertFalse(contains(cleaned, "GPSLatitude"));
        assertFalse(contains(cleaned, "xpacket"));
        assertFalse(contains(cleaned, "ns.adobe.com/xap/1.0"));
        assertFalse(ExifMetadataScrubber.containsXmpMetadata(cleaned));
    }

    @Test
    public void stripXmpPayloadsWithoutXmpReturnsSameArray() throws Exception {
        byte[] source = ascii("plain-image-bytes");

        assertSame(source, ExifMetadataScrubber.stripXmpPayloads(source));
    }

    @Test
    public void stripXmpPayloadsFailsClosedForTruncatedPacket() {
        byte[] source = concat(
                ascii("HEIC-PREFIX"),
                ascii("<?xpacket begin=\"\"?><x:xmpmeta>" + GPS));

        try {
            ExifMetadataScrubber.stripXmpPayloads(source);
            fail("truncated XMP packet must not pass");
        } catch (IOException expected) {
            // expected: caller must block upload rather than keep the partial packet
        }
    }

    @Test
    public void stripXmpPayloadsFailsClosedForUnwrappedXmpNamespace() {
        byte[] source = concat(
                ascii("HEIC-PREFIX"),
                ascii("http://ns.adobe.com/xap/1.0/ " + GPS),
                ascii("HEIC-SUFFIX"));

        try {
            ExifMetadataScrubber.stripXmpPayloads(source);
            fail("unwrapped XMP marker must not pass unscrubbed");
        } catch (IOException expected) {
            // expected: no safe packet boundary means fail closed
        }
    }

    private static byte[] pngWithMetadata() throws IOException {
        byte[] exif = tiffOrientation(6);
        return concat(
                pngSignature(),
                pngChunk("IHDR", new byte[13]),
                pngChunk("tEXt", ("Comment\0" + GPS).getBytes(StandardCharsets.ISO_8859_1)),
                pngChunk("zTXt", ascii("Comment\0compressed-location-bytes")),
                pngChunk("iTXt", ("XML:com.adobe.xmp\0\0\0\0\0" + XMP_PACKET)
                        .getBytes(StandardCharsets.UTF_8)),
                pngChunk("eXIf", exif),
                pngChunk("IDAT", new byte[] {1, 2, 3, 4}),
                pngChunk("IEND", new byte[0]));
    }

    private static byte[] pngSignature() {
        return new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    }

    private static byte[] pngChunk(String type, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] typeBytes = ascii(type);
        out.writeBytes(be32(data.length));
        out.writeBytes(typeBytes);
        out.writeBytes(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        out.writeBytes(be32((int) crc.getValue()));
        return out.toByteArray();
    }

    private static byte[] webpWithMetadata(int orientation, boolean includeXmp) {
        byte vp8xFlags = (byte) (0x08 | (includeXmp ? 0x04 : 0x00));
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        chunks.writeBytes(webpChunk("VP8X",
                new byte[] {vp8xFlags, 0, 0, 0, 1, 0, 0, 1, 0, 0}));
        chunks.writeBytes(webpChunk("VP8 ", new byte[] {1, 2, 3, 4}));
        chunks.writeBytes(webpChunk("EXIF", tiffOrientation(orientation)));
        if (includeXmp) {
            chunks.writeBytes(webpChunk("XMP ", XMP_PACKET.getBytes(StandardCharsets.UTF_8)));
        }
        byte[] body = chunks.toByteArray();
        byte[] out = concat(ascii("RIFF"), le32(4 + body.length), ascii("WEBP"), body);
        return out;
    }

    private static byte[] webpChunk(String type, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii(type));
        out.writeBytes(le32(data.length));
        out.writeBytes(data);
        if ((data.length & 1) != 0) {
            out.write(0);
        }
        return out.toByteArray();
    }

    private static byte[] tiffOrientation(int orientation) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('I');
        out.write('I');
        out.writeBytes(new byte[] {42, 0});
        out.writeBytes(new byte[] {8, 0, 0, 0});
        out.writeBytes(new byte[] {1, 0});
        out.writeBytes(new byte[] {0x12, 0x01, 3, 0, 1, 0, 0, 0});
        out.writeBytes(new byte[] {(byte) orientation, 0, 0, 0, 0, 0, 0, 0});
        return out.toByteArray();
    }

    private static byte[] findChunkData(byte[] pngOrWebp, String type) {
        byte[] needle = ascii(type);
        int from = pngOrWebp.length >= 8 && pngOrWebp[0] == (byte) 0x89 ? 8 : 12;
        for (int index = from; index + 4 <= pngOrWebp.length; index++) {
            boolean matches = true;
            for (int offset = 0; offset < 4; offset++) {
                if (pngOrWebp[index + offset] != needle[offset]) {
                    matches = false;
                    break;
                }
            }
            if (!matches) {
                continue;
            }
            int length;
            int dataStart;
            if (pngOrWebp[0] == (byte) 0x89) {
                length = ((pngOrWebp[index - 4] & 0xff) << 24)
                        | ((pngOrWebp[index - 3] & 0xff) << 16)
                        | ((pngOrWebp[index - 2] & 0xff) << 8)
                        | (pngOrWebp[index - 1] & 0xff);
                dataStart = index + 4;
            } else {
                length = (int) readU32Le(pngOrWebp, index + 4);
                dataStart = index + 8;
            }
            return java.util.Arrays.copyOfRange(pngOrWebp, dataStart, dataStart + length);
        }
        throw new AssertionError("chunk not found: " + type);
    }

    private static byte[] be32(int value) {
        return new byte[] {
            (byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value
        };
    }

    private static byte[] le32(int value) {
        return new byte[] {
            (byte) value, (byte) (value >>> 8), (byte) (value >>> 16), (byte) (value >>> 24)
        };
    }

    private static long readU32Le(byte[] bytes, int offset) {
        return (long) (bytes[offset] & 0xff)
                | (long) (bytes[offset + 1] & 0xff) << 8
                | (long) (bytes[offset + 2] & 0xff) << 16
                | (long) (bytes[offset + 3] & 0xff) << 24;
    }

    private static void writeU32Le(byte[] bytes, int offset, long value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
        bytes[offset + 2] = (byte) (value >>> 16);
        bytes[offset + 3] = (byte) (value >>> 24);
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static boolean contains(byte[] bytes, String value) {
        byte[] needle = ascii(value);
        outer:
        for (int start = 0; start <= bytes.length - needle.length; start++) {
            for (int offset = 0; offset < needle.length; offset++) {
                if (bytes[start + offset] != needle[offset]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
