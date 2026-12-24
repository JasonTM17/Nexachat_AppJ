package com.nexachat.common.util;

import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
public class MagicBytesTest {

    @Test
    public void detectsJpeg() {
        byte[] header = hex("FFD8FFE000104A4649460001");
        assertEquals("image/jpeg", MagicBytes.sniff(header));
        assertTrue(MagicBytes.isAllowed(header));
    }

    @Test
    public void detectsPng() {
        byte[] header = hex("89504E470D0A1A0A0000000D49484452");
        assertEquals("image/png", MagicBytes.sniff(header));
        assertTrue(MagicBytes.isAllowed(header));
    }

    @Test
    public void detectsGif() {
        byte[] header = hex("47494638396101000100");
        assertEquals("image/gif", MagicBytes.sniff(header));
    }

    @Test
    public void detectsWebp() {
        byte[] header = hex("524946461A0000005745425056503820");
        assertEquals("image/webp", MagicBytes.sniff(header));
    }

    @Test
    public void doesNotMistakeRiffWavForWebp() {
        byte[] wav = hex("524946461A00000057415645666D7420");
        assertNull(MagicBytes.sniff(wav));
        assertFalse(MagicBytes.isAllowed(wav));
    }

    @Test
    public void detectsMp4() {
        byte[] mp4 = hex("00000018667479706D703432");
        assertEquals("video/mp4", MagicBytes.sniff(mp4));
        assertTrue(MagicBytes.isAllowed(mp4));
    }

    @Test
    public void detectsM4a() {
        byte[] m4a = hex("00000018667479704D344120");
        assertEquals("audio/mp4", MagicBytes.sniff(m4a));
        assertTrue(MagicBytes.isAllowed(m4a));
    }

    @Test
    public void detectsM4aInCompatibleBrands() {
        byte[] m4aCompatible = hex("000000206674797069736F6D000002004D3441206D703432");
        assertEquals("audio/mp4", MagicBytes.sniff(m4aCompatible));
        assertTrue(MagicBytes.isAllowed(m4aCompatible));
    }

    @Test
    public void detectsOgg() {
        byte[] ogg = hex("4F67675300020000");
        assertEquals("audio/ogg", MagicBytes.sniff(ogg));
    }

    @Test
    public void detectsPdf() {
        byte[] pdf = hex("255044462D312E370A25");
        assertEquals("application/pdf", MagicBytes.sniff(pdf));
    }

    @Test
    public void detectsMp3Id3Tag() {
        byte[] mp3 = hex("49443303000000000000");
        assertEquals("audio/mpeg", MagicBytes.sniff(mp3));
        assertTrue(MagicBytes.isAllowed(mp3));
    }

    @Test
    public void detectsMp3FrameSync() {
        byte[] mp3 = hex("FFFB900000000000");
        assertEquals("audio/mpeg", MagicBytes.sniff(mp3));
    }

    @Test
    public void detectsZipContainer() {
        byte[] zip = hex("504B0304140006000800");
        assertEquals("application/zip", MagicBytes.sniff(zip));
        assertTrue(MagicBytes.isAllowed(zip));
    }

    @Test
    public void detectsLegacyMsWord() {
        byte[] msword = hex("D0CF11E0A1B11AE100000000");
        assertEquals("application/msword", MagicBytes.sniff(msword));
        assertTrue(MagicBytes.isAllowed(msword));
    }

    @Test
    public void rejectsUnknownBytes() {
        byte[] unknown = hex("00010203040506070809");
        assertNull(MagicBytes.sniff(unknown));
        assertFalse(MagicBytes.isAllowed(unknown));
    }

    @Test
    public void rejectsExecutable() {
        byte[] exe = hex("4D5A90000300000004000000");
        assertNull(MagicBytes.sniff(exe));
        assertFalse(MagicBytes.isAllowed(exe));
    }

    @Test
    public void handlesNullAndEmptyHeaders() {
        assertNull(MagicBytes.sniff((byte[]) null));
        assertNull(MagicBytes.sniff(new byte[0]));
        assertFalse(MagicBytes.isAllowed(null));
    }

    @Test
    public void sniffsFromInputStream() throws IOException {
        byte[] png = hex("89504E470D0A1A0A0000000D49484452");
        try (InputStream in = new ByteArrayInputStream(png)) {
            assertEquals("image/png", MagicBytes.sniff(in));
        }
    }

    @Test
    public void exposesWhitelistAndSignatures() {
        assertTrue(MagicBytes.ALLOWED_MIMES.contains("image/jpeg"));
        assertTrue(MagicBytes.ALLOWED_MIMES.contains(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
        assertTrue(MagicBytes.ALLOWED_MIMES.contains("application/msword"));
        assertEquals("image/png", MagicBytes.SIGNATURES.get("89504E47"));
        assertEquals("application/pdf", MagicBytes.SIGNATURES.get("25504446"));
    }

    // ------------------------------------------- ISO-BMFF track classification

    @Test
    public void classifiesAacFixtureWithMoovAtEndAsAudioMp4() throws IOException {
        byte[] file = resource("voice_aac_isom_moov_end.m4a");
        assertEquals("audio/mp4", MagicBytes.sniff(file));
        assertTrue(MagicBytes.isAllowed(file));
    }

    @Test
    public void classifiesAacFixtureWithMoovAtFrontAsAudioMp4() throws IOException {
        byte[] file = resource("voice_aac_isom_faststart.m4a");
        assertEquals("audio/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void classifiesH264AacVideoFixtureAsVideoMp4() throws IOException {
        byte[] file = resource("video_h264_aac_isom.mp4");
        assertEquals("video/mp4", MagicBytes.sniff(file));
        assertTrue(MagicBytes.isAllowed(file));
    }

    @Test
    public void classifiesAacFromPrefixAndSuffixWindows() throws IOException {
        byte[] file = resource("voice_aac_isom_moov_end.m4a");
        byte[] prefix = Arrays.copyOfRange(file, 0, 32);
        // The fixture's moov is ~942 bytes, so the trailing window must cover it.
        byte[] suffix = Arrays.copyOfRange(file, file.length - 2048, file.length);
        assertTrue(MagicBytes.isIsoBmffUndetermined(prefix));
        assertEquals("audio/mp4", MagicBytes.sniff(prefix, suffix));
    }

    @Test
    public void classifiesLargeMoovAtEndFileFromPrefixAndSuffix() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"),
                box("mdat", new byte[200_000]),
                moov("soun"));
        byte[] prefix = Arrays.copyOfRange(file, 0, 64 * 1024);
        byte[] suffix = Arrays.copyOfRange(file, file.length - 64 * 1024, file.length);
        assertEquals("audio/mp4", MagicBytes.sniff(prefix, suffix));
    }

    @Test
    public void genericBrandWithOnlySounTrackIsAudio() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"), moov("soun"));
        assertEquals("audio/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void genericBrandWithVideAndSounTracksIsVideo() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"), moov("vide", "soun"));
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void genericBrandWithOnlyVideTrackIsVideo() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"), moov("vide"));
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void genericBrandWithoutMoovKeepsBrandResult() {
        byte[] file = ftyp("isom", "isom", "iso2");
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void truncatedMoovFallsBackToBrand() {
        byte[] moovHeader = box("moov", new byte[0]);
        // A size that extends past the file makes the box unusable.
        moovHeader[0] = 0x7F;
        moovHeader[1] = (byte) 0xFF;
        moovHeader[2] = (byte) 0xFF;
        moovHeader[3] = (byte) 0xFF;
        byte[] file = concat(ftyp("isom", "isom", "iso2"), moovHeader);
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void moovWithoutTracksFallsBackToBrand() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"), box("moov", new byte[0]));
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void malformedTrakFallsBackToBrand() {
        byte[] badTrak = box("trak", new byte[0]);
        badTrak[0] = 0x7F;
        badTrak[1] = (byte) 0xFF;
        badTrak[2] = (byte) 0xFF;
        badTrak[3] = (byte) 0xFF;
        byte[] file = concat(ftyp("isom", "isom", "iso2"), box("moov", badTrak));
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void zeroSizeBoxTerminatesWithoutLooping() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"),
                new byte[] {0, 0, 0, 0, 'm', 'd', 'a', 't'});
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void sixtyFourBitSizeBoxIsHandled() {
        byte[] file = concat(ftyp("isom", "isom", "iso2"),
                new byte[] {0, 0, 0, 1, 'm', 'd', 'a', 't',
                        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        assertEquals("video/mp4", MagicBytes.sniff(file));
    }

    @Test
    public void fuzzHostileFtypFilesNeverThrowAndStayWhitelisted() {
        Random random = new Random(42);
        for (int i = 0; i < 5000; i++) {
            byte[] data = new byte[random.nextInt(512)];
            random.nextBytes(data);
            if (data.length >= 12) {
                data[4] = 'f';
                data[5] = 't';
                data[6] = 'y';
                data[7] = 'p';
            }
            String mime = MagicBytes.sniff(data);
            if (mime != null) {
                assertTrue(MagicBytes.ALLOWED_MIMES.contains(mime), "non-whitelisted " + mime);
            }
        }
    }

    @Test
    public void largeHostileFtypFileIsNotMisclassifiedAsConcreteMedia() {
        byte[] data = new byte[1024 * 1024];
        new Random(7).nextBytes(data);
        data[4] = 'f';
        data[5] = 't';
        data[6] = 'y';
        data[7] = 'p';
        // Hostile filler must not be misclassified as a concrete media type.
        assertNull(MagicBytes.sniff(data));
        assertFalse(MagicBytes.isAllowed(data));
    }

    @Test
    public void adversarialSuffixFullOfMoovMarkersStillSniffsAudioMp4() {
        byte[] filler = new byte[200_000];
        for (int i = 0; i + 4 <= filler.length; i += 4) {
            filler[i] = 'm';
            filler[i + 1] = 'o';
            filler[i + 2] = 'o';
            filler[i + 3] = 'v';
        }
        byte[] file = concat(ftyp("isom", "isom", "iso2"), box("mdat", filler), moov("soun"));
        byte[] prefix = Arrays.copyOfRange(file, 0, 64 * 1024);
        byte[] suffix = Arrays.copyOfRange(file, file.length - 64 * 1024, file.length);
        assertEquals("audio/mp4", MagicBytes.sniff(prefix, suffix));
    }

    @Test
    public void undeterminedOnlyForGenericBrandWithoutTracks() throws IOException {
        byte[] aac = resource("voice_aac_isom_moov_end.m4a");
        assertTrue(MagicBytes.isIsoBmffUndetermined(Arrays.copyOf(aac, 32)));
        assertFalse(MagicBytes.isIsoBmffUndetermined(aac));
        assertFalse(MagicBytes.isIsoBmffUndetermined(resource("video_h264_aac_isom.mp4")));
        assertFalse(MagicBytes.isIsoBmffUndetermined(hex("89504E470D0A1A0A")));
        assertFalse(MagicBytes.isIsoBmffUndetermined(null));
    }

    @Test
    public void hasMp4VideoTrackAcceptsARealVideoAndRejectsAudioBrandlessAndJunk() throws IOException {
        assertTrue(MagicBytes.hasMp4VideoTrack(resource("video_h264_aac_isom.mp4")));
        assertTrue(MagicBytes.hasMp4VideoTrack(
                concat(ftyp("isom", "isom", "iso2"), moov("vide"))));

        assertFalse(MagicBytes.hasMp4VideoTrack(resource("voice_aac_isom_faststart.m4a")));
        assertFalse(MagicBytes.hasMp4VideoTrack(ftyp("isom", "isom", "iso2")));
        assertFalse(MagicBytes.hasMp4VideoTrack(
                concat(ftyp("isom", "isom", "iso2"), box("moov", new byte[0]))));
        assertFalse(MagicBytes.hasMp4VideoTrack(hex("89504E470D0A1A0A0000000D")));
        assertFalse(MagicBytes.hasMp4VideoTrack(new byte[0]));
        assertFalse(MagicBytes.hasMp4VideoTrack(null));
    }

    @Test
    public void classifiesOnlyACompleteVideoWithAKnownTimeline() throws IOException {
        assertEquals(1000, MagicBytes.mp4VideoDurationMs(resource("video_h264_aac_isom.mp4")).orElseThrow());
        assertEquals(90_000, MagicBytes.mp4VideoDurationMs(videoWithTimeline(0, 1000, 90_000)).orElseThrow());
        assertEquals(90_001, MagicBytes.mp4VideoDurationMs(videoWithTimeline(1, 48_000, 4_320_001)).orElseThrow());
        assertEquals(91_000, MagicBytes.mp4VideoDurationMs(videoWithTimeline(0, 1000, 1000,
                timedVideoTrack(91_000))).orElseThrow());
        assertTrue(MagicBytes.mp4VideoDurationMs(videoWithTimeline(0, 1000, 1000, trak("vide"))).isEmpty());
        assertTrue(MagicBytes.mp4VideoDurationMs(videoWithTimeline(0, 0, 1000)).isEmpty());
        assertTrue(MagicBytes.mp4VideoDurationMs(videoWithTimeline(0, 1000, 0xffff_ffffL)).isEmpty());
        assertTrue(MagicBytes.mp4VideoDurationMs(videoWithTimeline(1, 1000, -1)).isEmpty());
        assertTrue(MagicBytes.mp4VideoDurationMs(concat(videoWithTimeline(0, 1, 1), box("moof", new byte[0]))).isEmpty());
        assertTrue(MagicBytes.mp4VideoDurationMs(resource("voice_aac_isom_faststart.m4a")).isEmpty());
    }

    private static byte[] videoWithTimeline(int version, int timescale, long ticks) {
        return videoWithTimeline(version, timescale, ticks, timedVideoTrack(500));
    }

    private static byte[] videoWithTimeline(int version, int timescale, long ticks, byte[] track) {
        ByteBuffer header = ByteBuffer.allocate(version == 0 ? 100 : 112);
        header.put(0, (byte) version);
        if (version == 0) {
            header.putInt(12, timescale).putInt(16, (int) ticks);
        } else {
            header.putInt(20, timescale).putLong(24, ticks);
        }
        return concat(ftyp("isom", "isom"), box("moov", concat(box("mvhd", header.array()), track)),
                box("mdat", new byte[] {1}));
    }

    private static byte[] timedVideoTrack(int ticks) {
        ByteBuffer handler = ByteBuffer.allocate(24).put(8, (byte) 'v').put(9, (byte) 'i')
                .put(10, (byte) 'd').put(11, (byte) 'e');
        ByteBuffer header = ByteBuffer.allocate(24).putInt(12, 1000).putInt(16, ticks);
        ByteBuffer timing = ByteBuffer.allocate(16).putInt(4, 1).putInt(8, 1).putInt(12, ticks);
        ByteBuffer lengths = ByteBuffer.allocate(12).putInt(4, 1).putInt(8, 1);
        byte[] table = box("stbl", concat(box("stts", timing.array()), box("stsz", lengths.array())));
        return box("trak", box("mdia", concat(box("hdlr", handler.array()), box("mdhd", header.array()),
                box("minf", table))));
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = MagicBytesTest.class.getResourceAsStream("/fixtures/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing test fixture: " + name);
            }
            return in.readAllBytes();
        }
    }

    private static byte[] box(String type, byte[] payload) {
        int size = 8 + payload.length;
        byte[] out = new byte[size];
        out[0] = (byte) (size >>> 24);
        out[1] = (byte) (size >>> 16);
        out[2] = (byte) (size >>> 8);
        out[3] = (byte) size;
        for (int i = 0; i < 4; i++) {
            out[4 + i] = (byte) type.charAt(i);
        }
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static byte[] ftyp(String major, String... compatible) {
        byte[] payload = new byte[8 + 4 * compatible.length];
        System.arraycopy(major.getBytes(StandardCharsets.US_ASCII), 0, payload, 0, 4);
        for (int i = 0; i < compatible.length; i++) {
            System.arraycopy(compatible[i].getBytes(StandardCharsets.US_ASCII), 0,
                    payload, 8 + 4 * i, 4);
        }
        return box("ftyp", payload);
    }

    private static byte[] moov(String... handlers) {
        byte[] payload = new byte[0];
        for (String handler : handlers) {
            payload = concat(payload, trak(handler));
        }
        return box("moov", payload);
    }

    private static byte[] trak(String handler) {
        byte[] hdlrPayload = new byte[16];
        System.arraycopy(handler.getBytes(StandardCharsets.US_ASCII), 0, hdlrPayload, 8, 4);
        return box("trak", box("mdia", box("hdlr", hdlrPayload)));
    }

    private static byte[] hex(String hex) {
        int length = hex.length();
        byte[] out = new byte[length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
