package com.nexachat.feed.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.FeedImageFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
public class FeedImageMetadataTest {
    private static final HexFormat HEX = HexFormat.of();

    @Test
    public void allowsUntaggedJpegPngAndWebpAndSkipsUnrelatedPayloads() throws IOException {
        var jpg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "jpeg", jpg);
        check(jpg.toByteArray());
        check(FeedImageFixtures.png());
        check(FeedImageFixtures.addChunk(FeedImageFixtures.png(), "raNd", "eXIf".getBytes(StandardCharsets.US_ASCII)));
        check(HEX.parseHex("524946461a000000574542505650384c0d0000002f00000010071011118888fe0700"));
        // Progressive-style scan framing, stuffed FF, restart and more markers.
        check(HEX.parseHex("ffd8ffe20006ffe10000ffda000211ff00e1ffd055ffda000222ffd9"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"eXIf", "tEXt", "iTXt", "zTXt", "zxIf"})
    public void blocksPngMetadataWithoutInflatingPayload(String tag) {
        rejectMetadata(FeedImageFixtures.addChunk(FeedImageFixtures.png(), tag, new byte[] { 1, 2 }));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ffd8ffe10008457869660000ffd9",       // EXIF
            "ffd8ffed00040000ffd9",               // IPTC
            "ffd8fffe00040000ffd9",               // comment
            "ffd8ffda000200ff00e1ffffe10008"      // APP1 between scans, preceded by fill
    })
    public void blocksJpegMetadataEvenAfterScan(String hex) {
        rejectMetadata(HEX.parseHex(hex));
    }

    @ParameterizedTest
    @ValueSource(strings = {"45584946", "584d5020"})
    public void blocksWebpMetadataAfterOddLengthPaddedChunkWithoutRelyingOnFlags(String tag) {
        rejectMetadata(HEX.parseHex("5249464618000000574542505650384c010000002f00" + tag + "020000000000"));
    }

    @Test
    public void rejectsOversizedLengthsTruncationAndAppendedData() {
        byte[] png = FeedImageFixtures.png();
        byte[] corrupt = png.clone();
        Arrays.fill(corrupt, 8, 12, (byte) 0xff);
        rejectInvalid(corrupt);
        rejectInvalid(Arrays.copyOf(png, png.length - 1));
        rejectInvalid(Arrays.copyOf(png, png.length + 2));
        rejectInvalid(HEX.parseHex("ffd8ffe00000ffd9"));
        rejectInvalid(HEX.parseHex("ffd8ffe0ffff00ffd9"));
        rejectInvalid(HEX.parseHex("524946460c000000574542505650384cffffffff"));
    }

    @Test
    public void permitsOnlyTheAndroidScrubbersSingleOrientationTag() throws IOException {
        for (int orientation = 2; orientation <= 8; orientation++) {
            String tiff = "49492a0008000000010012010300010000000" + orientation + "00000000000000";
            String exif = "457869660000" + tiff;
            check(FeedImageFixtures.addChunk(FeedImageFixtures.png(), "eXIf", HEX.parseHex(tiff)));
            check(HEX.parseHex("ffd8ffe10022" + exif + "ffd9"));
            check(HEX.parseHex("5249464636000000574542505650384c010000002f004558494620000000" + exif));
        }
        String invalid = "49492a0008000000010012010300010000000600000001000000";
        rejectMetadata(FeedImageFixtures.addChunk(FeedImageFixtures.png(), "eXIf", HEX.parseHex(invalid)));
        rejectMetadata(HEX.parseHex("ffd8ffe10022457869660000" + invalid + "ffd9"));
        rejectMetadata(HEX.parseHex("5249464636000000574542505650384c010000002f004558494620000000457869660000" + invalid));
        rejectMetadata(FeedImageFixtures.addChunk(FeedImageFixtures.png(), "eXIf",
                HEX.parseHex("49492a000800000001001201030001000000060000000000000000")));
    }

    private static void check(byte[] bytes) throws IOException {
        FeedImageMetadata.check(new ByteArrayInputStream(bytes), bytes.length, null);
    }

    private static void rejectMetadata(byte[] bytes) {
        var failure = catchThrowableOfType(ApiException.class, () -> check(bytes));
        assertThat(failure).hasMessageContaining("without metadata");
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    private static void rejectInvalid(byte[] bytes) {
        var failure = catchThrowableOfType(ApiException.class, () -> check(bytes));
        assertThat(failure).hasMessageContaining("Invalid image");
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }
}
