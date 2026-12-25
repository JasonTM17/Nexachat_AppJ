package com.nexachat.feature.invite.model;

/**
 * Adaptive layout rule for the invite-requests section header. The title keeps
 * its place beside the refresh action while the title column can hold its
 * widest word on one line; when the action would squeeze the column narrower
 * than that, the action stacks below the title instead of letting the title
 * wrap one letter per line.
 */
public final class InviteHeaderLayoutPolicy {
    private InviteHeaderLayoutPolicy() {
    }

    /**
     * @param rowWidthPx       measured width of the header row
     * @param buttonWidthPx    measured natural width of the refresh action
     * @param titleMinWidthPx  widest-word width of the section title plus its padding
     * @param minGapPx         horizontal breathing room kept between title and action
     * @return true when the action should stack below the full-width title
     */
    public static boolean shouldStack(
            int rowWidthPx, int buttonWidthPx, int titleMinWidthPx, int minGapPx) {
        if (rowWidthPx <= 0 || buttonWidthPx <= 0 || titleMinWidthPx <= 0) {
            return false;
        }
        return rowWidthPx - buttonWidthPx - Math.max(0, minGapPx) < titleMinWidthPx;
    }
}
