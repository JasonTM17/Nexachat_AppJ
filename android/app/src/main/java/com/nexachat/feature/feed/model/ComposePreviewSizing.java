package com.nexachat.feature.feed.model;

import androidx.annotation.Nullable;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy;
/**
 * Pure sizing policy for the post-composer photo preview.
 *
 * <p>The preview keeps the legacy look (full available width, aspect-preserving height up to
 * 320dp, center-cropped into a rounded box) while bounding both the view and the bitmap Glide
 * decodes. The previous {@code wrap_content} + {@code adjustViewBounds} preview measured 0
 * before a drawable existed, so Glide fell back to {@code maxDisplayLength} for the height and
 * decoded a 12 MP photo at roughly 3200x2400 (~30 MB) before cropping it to the preview.
 *
 * <p>Heights are derived from the EXIF-upright source dimensions, never from the drawable, so
 * the view never relayouts in response to the decoded bitmap and a full-size decode is never
 * needed. Decode bounds are additionally capped by the source dimensions (small images are
 * never upscaled into a larger bitmap) and by {@link #MAX_DECODE_AREA_FACTOR} times the target
 * area so extremely tall images cannot reintroduce an unbounded cover-sized decode.
 */
public final class ComposePreviewSizing {

    /** Maximum preview height, matching the former {@code android:maxHeight="320dp"}. */
    public static final int MAX_PREVIEW_HEIGHT_DP = 320;

    /**
     * Upper bound on the decoded (pre-crop) bitmap area relative to the requested target area.
     * Normal photo aspect ratios (square through 9:16 portrait) stay at or below this factor and
     * decode at their natural cover resolution; only unusually tall images are decoded smaller
     * and scaled up by the center-crop transform.
     */
    public static final int MAX_DECODE_AREA_FACTOR = 2;

    private static final int MIN_PREVIEW_HEIGHT_PX = 1;

    private ComposePreviewSizing() { }

    /** Header-only description of a picked image: stored dimensions plus EXIF orientation. */
    public record SourceSize(int width, int height, int exifOrientation) {
        /** Marker for an unreadable image; {@link #forImage} falls back to a bounded box. */
        public static final SourceSize UNKNOWN = new SourceSize(0, 0, 0);

        public boolean isValid() {
            return width > 0 && height > 0;
        }

        /** Width after applying the EXIF orientation. */
        public int rotatedWidth() {
            return swapsAxes(exifOrientation) ? height : width;
        }

        /** Height after applying the EXIF orientation. */
        public int rotatedHeight() {
            return swapsAxes(exifOrientation) ? width : height;
        }
    }

    /** Pixel sizes for the preview view and for Glide's {@code override(w, h)} request. */
    public record Target(int viewWidth, int viewHeight, int decodeWidth, int decodeHeight) { }

    /** Converts {@code dp} to whole pixels for the given display density, saturating on overflow. */
    public static int dpToPx(int dp, float density) {
        if (dp <= 0 || !(density > 0f) || Float.isInfinite(density)) {
            return 0;
        }
        float px = dp * density;
        return px >= Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.round(px);
    }

    /** Pixel cap for the preview height: 320dp rounded, never below 1px. */
    public static int maxPreviewHeightPx(float density) {
        return Math.max(1, dpToPx(MAX_PREVIEW_HEIGHT_DP, density));
    }

    /** True for EXIF orientations that transpose the image axes (5, 6, 7 and 8). */
    public static boolean swapsAxes(int exifOrientation) {
        return exifOrientation >= 5 && exifOrientation <= 8;
    }

    /**
     * Computes the preview height and decode bounds for a source image.
     *
     * @param availableWidthPx positive width available to the preview (after parent padding)
     * @param maxHeightPx      positive height cap, normally {@link #maxPreviewHeightPx}
     * @param source           header dimensions and EXIF orientation, or null/unknown
     */
    public static Target forImage(
            int availableWidthPx, int maxHeightPx, @Nullable SourceSize source) {
        int width = Math.max(1, availableWidthPx);
        int maxHeight = Math.max(1, maxHeightPx);
        if (source == null || !source.isValid()) {
            return fallback(width, maxHeight);
        }
        int sourceWidth = source.rotatedWidth();
        int sourceHeight = source.rotatedHeight();
        int viewHeight = previewHeight(width, sourceWidth, sourceHeight, maxHeight);
        int decodeWidth = Math.min(width, sourceWidth);
        int decodeHeight = Math.min(viewHeight, sourceHeight);
        return new Target(width, viewHeight, decodeWidth, decodeHeight);
    }

    /**
     * Safe bounded target for an image whose dimensions could not be read: the full preview box
     * at the maximum height, so the decode and view can never grow past the visible area.
     */
    public static Target fallback(int availableWidthPx, int maxHeightPx) {
        int width = Math.max(1, availableWidthPx);
        int maxHeight = Math.max(1, maxHeightPx);
        return new Target(width, maxHeight, width, maxHeight);
    }

    /**
     * Downsample scale for Glide: the center-outside ("cover") scale needed to fill the target
     * box without ever upscaling ({@code <= 1}), reduced only when the cover-sized decode would
     * exceed {@link #MAX_DECODE_AREA_FACTOR} times the target area. Glide 5.0.10 applies
     * {@code DownsampleStrategy.CENTER_OUTSIDE} for {@code centerCrop()}, which for a very tall
     * source decodes the full source height (e.g. 1000x10000 into a 1080x840 box would decode
     * ~10 MP before cropping). Reducing the scale keeps the decoded bitmap inside the same
     * memory envelope; {@code CenterCrop} still produces the exact target-sized output bitmap.
     */
    public static float decodeScale(
            int sourceWidth, int sourceHeight, int targetWidth, int targetHeight) {
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return 1f;
        }
        float cover = Math.max(
                (float) targetWidth / (float) sourceWidth,
                (float) targetHeight / (float) sourceHeight);
        double coverArea = (double) sourceWidth * sourceHeight * cover * cover;
        double maxArea = (double) MAX_DECODE_AREA_FACTOR * targetWidth * targetHeight;
        float scale = cover;
        if (coverArea > maxArea) {
            scale = (float) (cover * Math.sqrt(maxArea / coverArea));
        }
        return Math.min(1f, scale);
    }

    /** Shared stateless Glide strategy backed by {@link #decodeScale}. */
    public static DownsampleStrategy downsampleStrategy() {
        return BoundedDownsample.INSTANCE;
    }

    /** Aspect-preserving height for {@code widthPx}, rounded to the nearest pixel and capped. */
    private static int previewHeight(
            int widthPx, int sourceWidth, int sourceHeight, int maxHeightPx) {
        long numerator = (long) widthPx * (long) sourceHeight;
        if (numerator >= (long) maxHeightPx * (long) sourceWidth) {
            return maxHeightPx;
        }
        long rounded = (numerator + sourceWidth / 2L) / sourceWidth;
        return (int) Math.max(MIN_PREVIEW_HEIGHT_PX, Math.min(maxHeightPx, rounded));
    }

    private static final class BoundedDownsample extends DownsampleStrategy {
        private static final BoundedDownsample INSTANCE = new BoundedDownsample();

        @Override
        public float getScaleFactor(
                int sourceWidth, int sourceHeight, int requestedWidth, int requestedHeight) {
            return decodeScale(sourceWidth, sourceHeight, requestedWidth, requestedHeight);
        }

        @Override
        public SampleSizeRounding getSampleSizeRounding(
                int sourceWidth, int sourceHeight, int requestedWidth, int requestedHeight) {
            return SampleSizeRounding.QUALITY;
        }
    }
}
