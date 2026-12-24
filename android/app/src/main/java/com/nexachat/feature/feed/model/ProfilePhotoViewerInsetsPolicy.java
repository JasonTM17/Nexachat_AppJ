package com.nexachat.feature.feed.model;

/** Pixel offsets for the fullscreen photo viewer chrome around system bars/cutouts. */
public final class ProfilePhotoViewerInsetsPolicy {

    private ProfilePhotoViewerInsetsPolicy() {
    }

    /**
     * Inflates a base margin/padding by a non-negative system inset. Callers
     * pass the base value captured before the inset listener runs so repeated
     * inset dispatches do not compound the offset.
     */
    public static int offset(int basePx, int insetPx) {
        return Math.max(0, basePx) + Math.max(0, insetPx);
    }
}
