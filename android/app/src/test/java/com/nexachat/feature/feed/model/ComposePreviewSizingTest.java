package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.media.ExifInterface;
import org.junit.Test;
/** Pure sizing policy tests for the bounded post-composer photo preview. */
public final class ComposePreviewSizingTest {

    // Reference device: 1080x2400 at 420dpi (density 2.625): 320dp = 840px.
    private static final int WIDTH = 1080;
    private static final int MAX_HEIGHT = 840;

    @Test
    public void landscapePhotoDecodesAtAspectBoundedSize() {
        ComposePreviewSizing.Target target = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(4000, 3000, ExifInterface.ORIENTATION_NORMAL));

        assertEquals(1080, target.viewWidth());
        assertEquals(810, target.viewHeight());
        assertEquals(1080, target.decodeWidth());
        assertEquals(810, target.decodeHeight());
        long pixels = (long) target.decodeWidth() * target.decodeHeight();
        assertEquals(874_800L, pixels);
        assertTrue("target must stay inside displayWidth x maxHeight",
                pixels <= (long) WIDTH * MAX_HEIGHT);
        assertTrue("12MP source must decode well below full size",
                pixels * 4 < 4L * 1024 * 1024);
        assertTrue("decode must shrink the 12MP source by more than 10x",
                pixels * 10 < 4000L * 3000);
    }

    @Test
    public void portraitAndSquarePhotosAreCappedAtMaxHeight() {
        ComposePreviewSizing.Target portrait = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(3000, 4000, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, portrait.viewWidth());
        assertEquals(840, portrait.viewHeight());
        assertEquals(1080, portrait.decodeWidth());
        assertEquals(840, portrait.decodeHeight());
        assertEquals(907_200L, (long) portrait.decodeWidth() * portrait.decodeHeight());

        ComposePreviewSizing.Target square = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(1080, 1080, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, square.viewWidth());
        assertEquals(840, square.viewHeight());
        assertEquals(1080, square.decodeWidth());
        assertEquals(840, square.decodeHeight());
    }

    @Test
    public void rotatedOrientationsUseUprightDimensions() {
        // Stored landscape with a 90/270-degree tag, or a transpose/transverse tag, is shown
        // upright as a 3000x4000 portrait and must be height-capped.
        for (int orientation : new int[] {
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_TRANSVERSE,
                ExifInterface.ORIENTATION_ROTATE_270}) {
            ComposePreviewSizing.SourceSize source =
                    new ComposePreviewSizing.SourceSize(4000, 3000, orientation);
            assertEquals(3000, source.rotatedWidth());
            assertEquals(4000, source.rotatedHeight());
            ComposePreviewSizing.Target target =
                    ComposePreviewSizing.forImage(WIDTH, MAX_HEIGHT, source);
            assertEquals("viewWidth for orientation " + orientation, 1080, target.viewWidth());
            assertEquals("viewHeight for orientation " + orientation, 840, target.viewHeight());
            assertEquals("decodeWidth for orientation " + orientation, 1080, target.decodeWidth());
            assertEquals("decodeHeight for orientation " + orientation, 840, target.decodeHeight());
        }

        // Stored portrait rotated 90/270 is shown as a 4000x3000 landscape and stays uncapped.
        for (int orientation : new int[] {
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_TRANSVERSE,
                ExifInterface.ORIENTATION_ROTATE_270}) {
            ComposePreviewSizing.Target target = ComposePreviewSizing.forImage(
                    WIDTH, MAX_HEIGHT,
                    new ComposePreviewSizing.SourceSize(3000, 4000, orientation));
            assertEquals(1080, target.viewWidth());
            assertEquals(810, target.viewHeight());
            assertEquals(1080, target.decodeWidth());
            assertEquals(810, target.decodeHeight());
        }

        // Non-axis-swapping and unknown orientations keep the stored axes.
        for (int orientation : new int[] {
                ExifInterface.ORIENTATION_UNDEFINED,
                ExifInterface.ORIENTATION_NORMAL,
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_ROTATE_180,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                0,
                9,
                -1}) {
            ComposePreviewSizing.SourceSize source =
                    new ComposePreviewSizing.SourceSize(4000, 3000, orientation);
            assertEquals(4000, source.rotatedWidth());
            assertEquals(3000, source.rotatedHeight());
            ComposePreviewSizing.Target target =
                    ComposePreviewSizing.forImage(WIDTH, MAX_HEIGHT, source);
            assertEquals("viewHeight for orientation " + orientation, 810, target.viewHeight());
            assertEquals("decodeHeight for orientation " + orientation, 810, target.decodeHeight());
        }
    }

    @Test
    public void veryWideAndVeryTallImagesStayInsideThePreviewBox() {
        ComposePreviewSizing.Target panorama = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(8000, 1000, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, panorama.viewWidth());
        assertEquals(135, panorama.viewHeight());
        assertEquals(1080, panorama.decodeWidth());
        assertEquals(135, panorama.decodeHeight());
        assertTrue((long) panorama.decodeWidth() * panorama.decodeHeight()
                <= (long) WIDTH * MAX_HEIGHT);

        ComposePreviewSizing.Target tall = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(1000, 8000, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, tall.viewWidth());
        assertEquals(840, tall.viewHeight());
        // Never decode wider than the source: 1080 is clamped to the 1000px source width.
        assertEquals(1000, tall.decodeWidth());
        assertEquals(840, tall.decodeHeight());
        assertTrue((long) tall.decodeWidth() * tall.decodeHeight()
                <= (long) tall.viewWidth() * tall.viewHeight());
    }

    @Test
    public void tinyImagesAreNeverUpscaledInDecode() {
        ComposePreviewSizing.Target tinyLandscape = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(200, 100, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, tinyLandscape.viewWidth());
        assertEquals(540, tinyLandscape.viewHeight());
        assertEquals(200, tinyLandscape.decodeWidth());
        assertEquals(100, tinyLandscape.decodeHeight());
        assertTrue(tinyLandscape.decodeWidth() <= 200);
        assertTrue(tinyLandscape.decodeHeight() <= 100);

        ComposePreviewSizing.Target tinySquare = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(100, 100, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, tinySquare.viewWidth());
        assertEquals(840, tinySquare.viewHeight());
        assertEquals(100, tinySquare.decodeWidth());
        assertEquals(100, tinySquare.decodeHeight());

        ComposePreviewSizing.Target tinyPortrait = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(100, 400, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, tinyPortrait.viewWidth());
        assertEquals(840, tinyPortrait.viewHeight());
        assertEquals(100, tinyPortrait.decodeWidth());
        assertEquals(400, tinyPortrait.decodeHeight());

        // A slightly small square: width clamps to source, capped height stays at the box height.
        ComposePreviewSizing.Target smallSquare = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(1000, 1000, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, smallSquare.viewWidth());
        assertEquals(840, smallSquare.viewHeight());
        assertEquals(1000, smallSquare.decodeWidth());
        assertEquals(840, smallSquare.decodeHeight());

        ComposePreviewSizing.Target exact = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(1080, 810, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, exact.decodeWidth());
        assertEquals(810, exact.decodeHeight());
    }

    @Test
    public void unknownOrInvalidSourceFallsBackToBoundedBox() {
        ComposePreviewSizing.Target expected = new ComposePreviewSizing.Target(1080, 840, 1080, 840);
        assertEquals(expected, ComposePreviewSizing.forImage(WIDTH, MAX_HEIGHT, null));
        assertEquals(expected, ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT, ComposePreviewSizing.SourceSize.UNKNOWN));
        assertEquals(expected, ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(0, 3000, ExifInterface.ORIENTATION_NORMAL)));
        assertEquals(expected, ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(4000, 0, ExifInterface.ORIENTATION_NORMAL)));
        assertEquals(expected, ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(-1, 100, ExifInterface.ORIENTATION_NORMAL)));
        assertEquals(expected, ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(100, -1, ExifInterface.ORIENTATION_NORMAL)));
        assertFalse(ComposePreviewSizing.SourceSize.UNKNOWN.isValid());

        assertEquals(new ComposePreviewSizing.Target(1, 1, 1, 1),
                ComposePreviewSizing.forImage(0, -5, null));
        assertEquals(new ComposePreviewSizing.Target(1, 1, 1, 1),
                ComposePreviewSizing.fallback(-3, 0));
    }

    @Test
    public void boundsHoldAcrossAspectRatiosAndSizes() {
        int[][] sources = {
                {1, 1}, {1, 10000}, {10000, 1}, {200, 100}, {4000, 3000}, {3000, 4000},
                {8000, 1000}, {1000, 8000}, {123, 4567}, {4567, 123}, {1080, 2400}, {1080, 1080}
        };
        int[] widths = {1, 360, 720, 996, 1080, 1440};
        int[] maxHeights = {1, 320, 840, 960};
        int[] orientations = {
                ExifInterface.ORIENTATION_NORMAL, ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_ROTATE_180
        };
        for (int[] source : sources) {
            for (int orientation : orientations) {
                ComposePreviewSizing.SourceSize size =
                        new ComposePreviewSizing.SourceSize(source[0], source[1], orientation);
                int uprightWidth = size.rotatedWidth();
                int uprightHeight = size.rotatedHeight();
                for (int width : widths) {
                    for (int maxHeight : maxHeights) {
                        ComposePreviewSizing.Target target =
                                ComposePreviewSizing.forImage(width, maxHeight, size);
                        String label = source[0] + "x" + source[1] + "@" + orientation
                                + " into " + width + "x" + maxHeight;
                        assertEquals(label, width, target.viewWidth());
                        assertTrue(label, target.viewHeight() >= 1);
                        assertTrue(label, target.viewHeight() <= maxHeight);
                        assertTrue(label, target.decodeWidth() >= 1);
                        assertTrue(label, target.decodeHeight() >= 1);
                        assertTrue(label, target.decodeWidth() <= target.viewWidth());
                        assertTrue(label, target.decodeHeight() <= target.viewHeight());
                        assertTrue(label, target.decodeWidth() <= uprightWidth);
                        assertTrue(label, target.decodeHeight() <= uprightHeight);
                        assertTrue(label, (long) target.decodeWidth() * target.decodeHeight()
                                <= (long) target.viewWidth() * target.viewHeight());
                        assertTrue(label, (long) target.viewWidth() * target.viewHeight()
                                <= (long) width * maxHeight);
                        double ideal = (double) width * uprightHeight / uprightWidth;
                        if (ideal <= maxHeight) {
                            assertTrue(label + " rounded height",
                                    Math.abs(target.viewHeight() - Math.max(1.0, ideal)) <= 0.5);
                        } else {
                            assertEquals(label + " capped height", maxHeight, target.viewHeight());
                        }
                    }
                }
            }
        }
    }

    @Test
    public void overflowProneDimensionsAreClamped() {
        ComposePreviewSizing.Target maxSquare = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(
                        Integer.MAX_VALUE, Integer.MAX_VALUE, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1080, maxSquare.viewWidth());
        assertEquals(840, maxSquare.viewHeight());
        assertEquals(1080, maxSquare.decodeWidth());
        assertEquals(840, maxSquare.decodeHeight());

        ComposePreviewSizing.Target thin = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(
                        Integer.MAX_VALUE, 1, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(1, thin.viewHeight());
        assertEquals(1080, thin.decodeWidth());
        assertEquals(1, thin.decodeHeight());

        ComposePreviewSizing.Target narrow = ComposePreviewSizing.forImage(
                WIDTH, MAX_HEIGHT,
                new ComposePreviewSizing.SourceSize(
                        1, Integer.MAX_VALUE, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(840, narrow.viewHeight());
        assertEquals(1, narrow.decodeWidth());
        assertEquals(840, narrow.decodeHeight());

        ComposePreviewSizing.Target giantDisplay = ComposePreviewSizing.forImage(
                Integer.MAX_VALUE, Integer.MAX_VALUE,
                new ComposePreviewSizing.SourceSize(
                        1, Integer.MAX_VALUE, ExifInterface.ORIENTATION_NORMAL));
        assertEquals(Integer.MAX_VALUE, giantDisplay.viewHeight());
        assertEquals(1, giantDisplay.decodeWidth());
        assertEquals(Integer.MAX_VALUE, giantDisplay.decodeHeight());
    }

    @Test
    public void densityConversionMatches320dpCap() {
        assertEquals(320, ComposePreviewSizing.MAX_PREVIEW_HEIGHT_DP);
        assertEquals(320, ComposePreviewSizing.dpToPx(320, 1f));
        assertEquals(480, ComposePreviewSizing.dpToPx(320, 1.5f));
        assertEquals(640, ComposePreviewSizing.dpToPx(320, 2f));
        assertEquals(840, ComposePreviewSizing.dpToPx(320, 2.625f));
        assertEquals(880, ComposePreviewSizing.dpToPx(320, 2.75f));
        assertEquals(960, ComposePreviewSizing.dpToPx(320, 3f));
        assertEquals(240, ComposePreviewSizing.dpToPx(320, 0.75f));
        assertEquals(3, ComposePreviewSizing.dpToPx(1, 2.625f));

        assertEquals(320, ComposePreviewSizing.maxPreviewHeightPx(1f));
        assertEquals(840, ComposePreviewSizing.maxPreviewHeightPx(2.625f));
        assertEquals(960, ComposePreviewSizing.maxPreviewHeightPx(3f));
        assertEquals(1, ComposePreviewSizing.maxPreviewHeightPx(0f));
        assertEquals(1, ComposePreviewSizing.maxPreviewHeightPx(-2f));
        assertEquals(1, ComposePreviewSizing.maxPreviewHeightPx(Float.NaN));
        assertEquals(1, ComposePreviewSizing.maxPreviewHeightPx(Float.POSITIVE_INFINITY));

        assertEquals(0, ComposePreviewSizing.dpToPx(0, 2f));
        assertEquals(0, ComposePreviewSizing.dpToPx(-10, 2f));
        assertEquals(0, ComposePreviewSizing.dpToPx(320, 0f));
        assertEquals(0, ComposePreviewSizing.dpToPx(320, Float.NaN));
        assertEquals(Integer.MAX_VALUE, ComposePreviewSizing.dpToPx(Integer.MAX_VALUE, 3f));
        assertEquals(Integer.MAX_VALUE, ComposePreviewSizing.dpToPx(Integer.MAX_VALUE, 1f));
    }

    @Test
    public void decodeScaleKeepsCoverForNormalPhotos() {
        // Landscape 4:3, portrait 3:4, 4:3 portrait, square, 2:3 and tiny sources all decode at
        // their cover resolution (never upscaled and never reduced below the 2x area cap).
        assertScale(0.27f, ComposePreviewSizing.decodeScale(4000, 3000, 1080, 810));
        assertScale(0.36f, ComposePreviewSizing.decodeScale(3000, 4000, 1080, 840));
        assertScale(0.9f, ComposePreviewSizing.decodeScale(1200, 1600, 1080, 840));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(1080, 1080, 1080, 840));
        assertScale(0.54f, ComposePreviewSizing.decodeScale(2000, 3000, 1080, 840));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(200, 100, 200, 100));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(100, 100, 100, 100));
        assertScale(0.05f, ComposePreviewSizing.decodeScale(4000, 3000, 200, 100));
        // 9:16 portrait into the 1080x840 box: cover area 2.07 MP exceeds the 1.81 MP cap, so
        // the scale trims slightly below cover instead of decoding the unclamped cover size.
        float nineSixteen = ComposePreviewSizing.decodeScale(1080, 1920, 1080, 840);
        assertTrue(nineSixteen < 1f && nineSixteen > 0.9f);
        assertScale((float) Math.sqrt(0.875d), nineSixteen);
        assertAreaCappedWithin2x(1080, 1920, 1080, 840);
    }

    @Test
    public void decodeScaleCapsExtremePortraitOverDecode() {
        // 1000x10000 into 1080x840 would cover-decode 1000x10000 (~10 MP); the cap keeps the
        // predicted decoded bitmap at 2x the target area (~1.68 MP, ~6.7 MB ARGB_8888).
        assertAreaCappedWithin2x(1000, 10000, 1000, 840);
        assertAreaCappedWithin2x(1080, 2400, 1080, 840);
        assertAreaCappedWithin2x(1080, 2340, 1080, 840);
        assertAreaCappedWithin2x(500, 8000, 500, 840);
        assertAreaCappedWithin2x(3000, 12000, 1080, 840);

        float tall = ComposePreviewSizing.decodeScale(1000, 10000, 1000, 840);
        assertTrue("extreme tall image must be reduced below cover", tall < 0.5f);
        assertScale((float) Math.sqrt(1_680_000d / 10_000_000d), tall);
    }

    @Test
    public void decodeScaleNeverUpscalesAndHandlesInvalidInputs() {
        assertScale(1.0f, ComposePreviewSizing.decodeScale(200, 100, 1080, 540));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(1, 1, 1000, 1000));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(0, 100, 1080, 840));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(100, -1, 1080, 840));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(4000, 3000, 0, 840));
        assertScale(1.0f, ComposePreviewSizing.decodeScale(4000, 3000, 1080, -5));

        int[][] cases = {
                {4000, 3000, 1080, 810}, {3000, 4000, 1080, 840}, {1000, 10000, 1000, 840},
                {1080, 20000, 1080, 840}, {100, 100, 100, 100}, {200, 100, 1080, 540}
        };
        for (int[] c : cases) {
            float scale = ComposePreviewSizing.decodeScale(c[0], c[1], c[2], c[3]);
            assertTrue("scale must stay positive", scale > 0f);
            assertTrue("scale must never upscale beyond source", scale <= 1f);
        }
    }

    private static void assertAreaCappedWithin2x(
            int sourceWidth, int sourceHeight, int targetWidth, int targetHeight) {
        float scale = ComposePreviewSizing.decodeScale(
                sourceWidth, sourceHeight, targetWidth, targetHeight);
        double cover = Math.max(
                (double) targetWidth / sourceWidth, (double) targetHeight / sourceHeight);
        double cap = (double) ComposePreviewSizing.MAX_DECODE_AREA_FACTOR
                * targetWidth * targetHeight;
        double decodedArea = (sourceWidth * (double) scale) * (sourceHeight * (double) scale);
        assertTrue("decoded area " + decodedArea + " must stay within cap " + cap,
                decodedArea <= cap * 1.0001d);
        assertTrue("scale must not exceed the cover scale", scale <= cover + 1e-6f);
    }

    private static void assertScale(float expected, float actual) {
        assertEquals(expected, actual, 1e-4f);
    }
}
