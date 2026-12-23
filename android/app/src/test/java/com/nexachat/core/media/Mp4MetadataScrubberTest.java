package com.nexachat.core.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Before;
import org.junit.Test;

public final class Mp4MetadataScrubberTest {

    private File tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("nexa-mp4-scrub").toFile();
    }

    @Test
    public void replacesMetadataBoxesInPlaceWithoutMovingRemainingBytes() throws Exception {
        byte[] original = geotaggedMp4();
        File file = write("geotagged.mp4", original);
        int mdatBefore = indexOf(original, "unchanged-video-bytes");

        assertTrue(Mp4MetadataScrubber.hasMetadataBoxes(file));
        assertTrue(Mp4MetadataScrubber.scrubInPlace(file));

        byte[] scrubbed = Files.readAllBytes(file.toPath());
        assertEquals(original.length, scrubbed.length);
        assertEquals(mdatBefore, indexOf(scrubbed, "unchanged-video-bytes"));
        assertFalse(contains(scrubbed, "udta"));
        assertFalse(contains(scrubbed, "meta"));
        assertFalse(contains(scrubbed, "loci"));
        assertFalse(contains(scrubbed, "\u00A9xyz"));
        assertFalse(contains(scrubbed, "GPSLatitude"));
        assertFalse(contains(scrubbed, "47.6062"));
        assertFalse(contains(scrubbed, "-122.3321"));
        assertFalse(contains(scrubbed, "http://ns.adobe.com/xap/1.0/"));
        assertTrue(contains(scrubbed, "free"));
        assertTrue(contains(scrubbed, "unchanged-video-bytes"));
        assertTrue(contains(scrubbed, "stco"));
        assertFalse(Mp4MetadataScrubber.hasMetadataBoxes(file));

        assertFalse("second scrub should be a no-op", Mp4MetadataScrubber.scrubInPlace(file));
        assertArrayEquals(scrubbed, Files.readAllBytes(file.toPath()));
    }

    @Test
    public void cleanMp4IsUntouched() throws Exception {
        byte[] clean = concat(
                box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")),
                box("moov", box("mvhd", new byte[] {0, 0, 0, 1})),
                box("mdat", ascii("video-payload")));
        File file = write("clean.mp4", clean);

        assertFalse(Mp4MetadataScrubber.hasMetadataBoxes(file));
        assertFalse(Mp4MetadataScrubber.scrubInPlace(file));
        assertArrayEquals(clean, Files.readAllBytes(file.toPath()));
    }

    @Test
    public void stripsLargesize64BitMetadataBox() throws Exception {
        byte[] largeUdta = largeBox("udta", ascii("GPSLatitude=47.6"));
        byte[] original = concat(
                box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")),
                box("moov", concat(box("mvhd", new byte[4]), largeUdta)),
                box("mdat", ascii("video")));
        File file = write("large.mp4", original);

        assertTrue(Mp4MetadataScrubber.scrubInPlace(file));

        byte[] scrubbed = Files.readAllBytes(file.toPath());
        assertEquals(original.length, scrubbed.length);
        assertFalse(contains(scrubbed, "udta"));
        assertFalse(contains(scrubbed, "GPSLatitude"));
        assertTrue(contains(scrubbed, "free"));
        assertFalse(Mp4MetadataScrubber.hasMetadataBoxes(file));
    }

    @Test
    public void stripsSizeZeroMetadataBoxWithoutChangingTotalLength() throws Exception {
        byte[] payload = ascii("GPSLatitude=47.6");
        byte[] sizeZeroUdta = new byte[8 + payload.length];
        // size field stays 0: box extends to the end of its parent (moov).
        System.arraycopy(ascii("udta"), 0, sizeZeroUdta, 4, 4);
        System.arraycopy(payload, 0, sizeZeroUdta, 8, payload.length);
        byte[] moovBody = concat(box("mvhd", new byte[4]), sizeZeroUdta);
        byte[] original = concat(
                box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")),
                box("moov", moovBody),
                box("mdat", ascii("video")));
        File file = write("sizezero.mp4", original);

        assertTrue(Mp4MetadataScrubber.scrubInPlace(file));

        byte[] scrubbed = Files.readAllBytes(file.toPath());
        assertEquals(original.length, scrubbed.length);
        assertFalse(contains(scrubbed, "GPSLatitude"));
        assertFalse(contains(scrubbed, "udta"));
        assertFalse(Mp4MetadataScrubber.hasMetadataBoxes(file));
    }

    @Test
    public void malformedContainerFailsClosedAndLeavesFileUntouched() throws Exception {
        byte[] original = new byte[] {0, 0, 0, 4, 'f', 't', 'y', 'p'};
        File file = write("broken.mp4", original);

        try {
            Mp4MetadataScrubber.scrubInPlace(file);
            fail("malformed MP4 must be rejected");
        } catch (IOException expected) {
            assertArrayEquals(original, Files.readAllBytes(file.toPath()));
            assertEquals(1, tempDir.listFiles() == null ? 0 : tempDir.listFiles().length);
        }
    }

    @Test
    public void overrunningChildFailsClosed() throws Exception {
        byte[] original = concat(
                box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")),
                new byte[] {0, 0, 0, 100, 'm', 'o', 'o', 'v'});
        File file = write("overrun.mp4", original);

        try {
            Mp4MetadataScrubber.hasMetadataBoxes(file);
            fail("overrunning box must be rejected");
        } catch (IOException expected) {
            assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        }
    }

    private File write(String name, byte[] bytes) throws IOException {
        File file = new File(tempDir, name);
        Files.write(file.toPath(), bytes);
        return file;
    }

    private static byte[] geotaggedMp4() {
        byte[] stco = box("stco", new byte[] {0, 0, 0, 0, 0, 0, 0, 100});
        byte[] trak = box("trak", concat(
                box("tkhd", new byte[] {0, 0, 0, 7}),
                box("udta", box("\u00A9xyz", ascii("+47.6062-122.3321/"))),
                box("mdia", box("minf", box("stbl", stco)))));
        byte[] moov = box("moov", concat(
                box("mvhd", new byte[] {0, 0, 0, 1}),
                trak,
                box("udta", concat(
                        box("\u00A9xyz", ascii("+47.6062-122.3321/")),
                        box("loci", ascii("GPSLatitude")))),
                box("meta", ascii("GPSLongitude=-122.3321 http://ns.adobe.com/xap/1.0/"))));
        return concat(
                box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")),
                moov,
                box("mdat", ascii("unchanged-video-bytes")));
    }

    private static byte[] box(String type, byte[] payload) {
        int size = 8 + payload.length;
        byte[] out = new byte[size];
        writeU32(out, 0, size);
        System.arraycopy(ascii(type), 0, out, 4, 4);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] largeBox(String type, byte[] payload) {
        long size = 16L + payload.length;
        byte[] out = new byte[(int) size];
        writeU32(out, 0, 1);
        System.arraycopy(ascii(type), 0, out, 4, 4);
        out[8] = (byte) (size >>> 56);
        out[9] = (byte) (size >>> 48);
        out[10] = (byte) (size >>> 40);
        out[11] = (byte) (size >>> 32);
        out[12] = (byte) (size >>> 24);
        out[13] = (byte) (size >>> 16);
        out[14] = (byte) (size >>> 8);
        out[15] = (byte) size;
        System.arraycopy(payload, 0, out, 16, payload.length);
        return out;
    }

    private static void writeU32(byte[] out, int offset, long value) {
        out[offset] = (byte) (value >>> 24);
        out[offset + 1] = (byte) (value >>> 16);
        out[offset + 2] = (byte) (value >>> 8);
        out[offset + 3] = (byte) value;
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
        return indexOf(bytes, value) >= 0;
    }

    private static int indexOf(byte[] bytes, String value) {
        byte[] needle = ascii(value);
        outer:
        for (int start = 0; start <= bytes.length - needle.length; start++) {
            for (int offset = 0; offset < needle.length; offset++) {
                if (bytes[start + offset] != needle[offset]) {
                    continue outer;
                }
            }
            return start;
        }
        return -1;
    }
}
