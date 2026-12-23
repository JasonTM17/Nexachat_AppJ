package com.nexachat.feature.chat;

import androidx.annotation.Nullable;
import com.nexachat.R;

/** Role rules for the chat toolbar. Call stays on the bar; search, info, and summary stay in overflow. */
final class ChatToolbarPolicy {
    private ChatToolbarPolicy() {
    }

    static boolean callAvailable(boolean group) {
        return true;
    }

    static boolean infoAvailable(boolean group) {
        return group;
    }

    static boolean searchAvailable() {
        return true;
    }

    static boolean summaryAvailable() {
        return true;
    }

    /** Ask stays available in the overflow even when narrow widths move it off the bar. */
    static boolean askAvailable(boolean e2ee) {
        return !e2ee;
    }

    /** On narrow phones the title needs the width occupied by the duplicate Ask shortcut. */
    static boolean askToolbarAvailable(boolean e2ee, int widthDp) {
        return askToolbarAvailable(e2ee, widthDp, 1f);
    }

    /**
     * Ask is duplicated in the overflow; at large type on phone widths it yields its slot so
     * the title and presence lines have room. E2EE chats never show Ask at all.
     */
    static boolean askToolbarAvailable(boolean e2ee, int widthDp, float fontScale) {
        return askAvailable(e2ee) && !compactToolbarActions(widthDp)
                && !largeTypeToolbar(widthDp, fontScale);
    }

    /** Both direct and group chats surface voice/video call actions on the toolbar. */
    static boolean askToolbarAvailable(boolean e2ee, int widthDp, float fontScale, boolean group) {
        return askToolbarAvailable(e2ee, widthDp, fontScale);
    }

    /** Hide the header avatar only when large type would collide with the title. */
    static boolean hideHeaderAvatar(float fontScale) {
        return fontScale >= 1.5f;
    }

    /**
     * Label for the toolbar's click accessibility action: group headers open
     * group info, direct-chat headers open the peer profile (kept reachable at
     * large type where the avatar hit target is hidden).
     */
    static int titleClickLabelRes(boolean group) {
        return group ? R.string.cd_group_info : R.string.cd_view_profile;
    }

    /**
     * Narrow phones cannot fit the secondary Ask shortcut beside both call
     * actions, so Ask moves into overflow while voice/video stay visible.
     */
    static boolean compactToolbarActions(int widthDp) {
        return widthDp < 400;
    }

    /**
     * Large type on phone widths: the title area gives up secondary actions so the presence
     * line can wrap and stay readable instead of truncating ("Ngoại tuyến"/"Offline").
     */
    static boolean largeTypeToolbar(int widthDp, float fontScale) {
        return fontScale >= 1.5f && widthDp > 0 && widthDp < 480;
    }

    /**
     * Video call stays beside the call button for both direct and group chats on
     * standard phone widths (>= 384dp, including common 390-393dp devices). Only
     * on narrower phones do three 48dp actions crowd out the title, so the video
     * call moves into overflow there and stays reachable from the menu.
     */
    static boolean videoCallToolbarAvailable(int widthDp, float fontScale) {
        return !videoCallInOverflow(widthDp, fontScale);
    }

    static boolean videoCallInOverflow(int widthDp, float fontScale) {
        if (widthDp <= 0) return false;
        // Below 384dp three 48dp actions (call, video, overflow) leave too little
        // room for the title/subtitle; keep video call reachable in overflow.
        if (widthDp < 384) return true;
        // Large accessibility type on 384-399dp phones keeps video in overflow so
        // the wrapped title/subtitle retain their measured width.
        return fontScale >= 1.5f && widthDp < 400;
    }

    /** Normal type keeps one ellipsized line; large type may wrap title and presence to two. */
    static int toolbarTextMaxLines(float fontScale) {
        return fontScale >= 1.5f ? 2 : 1;
    }

    static String headerDescription(@Nullable CharSequence title, @Nullable CharSequence subtitle) {
        String titleText = title == null ? "" : title.toString().trim();
        String subtitleText = subtitle == null ? "" : subtitle.toString().trim();
        if (titleText.isEmpty()) {
            return subtitleText;
        }
        if (subtitleText.isEmpty()) {
            return titleText;
        }
        return titleText + ", " + subtitleText;
    }

    /**
     * Prefer the smaller of configuration and pixel-derived width so a
     * 320dp emulator window is not treated as a tablet by a stale config.
     */
    static int resolvedWidthDp(int configWidthDp, int pixelWidthDp) {
        if (configWidthDp > 0 && pixelWidthDp > 0) {
            return Math.min(configWidthDp, pixelWidthDp);
        }
        return configWidthDp > 0 ? configWidthDp : pixelWidthDp;
    }

    /**
     * Horizontal start of the title text in dp. The navigation button occupies ~56dp and
     * {@code applyLargeTypeToolbar} sets the title margin to 16dp (avatar hidden) or 48dp
     * (avatar visible); the 200% audit dump measured the title at 72dp.
     */
    static int titleStartDp(float fontScale) {
        return hideHeaderAvatar(fontScale) ? 72 : 104;
    }

    /**
     * Width left for the title/presence lines once the trailing actions rail is reserved.
     * Each visible toolbar action is a 48dp touch target; the overflow button is always on
     * the bar, call/video for both direct and group chats, and Ask only when its policy allows it.
     */
    static int titleViewportDp(int widthDp, boolean group, boolean e2ee, float fontScale) {
        if (widthDp <= 0) {
            return 0;
        }
        int actions = 1;
        if (callAvailable(group)) {
            actions++;
            if (videoCallToolbarAvailable(widthDp, fontScale)) {
                actions++;
            }
        }
        if (askToolbarAvailable(e2ee, widthDp, fontScale, group)) {
            actions++;
        }
        // fragment_chat.xml keeps titleMarginEnd=4dp between the text and the rail.
        int titleEndMarginDp = 4;
        return Math.max(0,
                widthDp - titleStartDp(fontScale) - titleEndMarginDp - actions * 48);
    }

    static int titleMarginStartDp(boolean hideAvatar) {
        return hideAvatar ? 16 : 48;
    }

    static int avatarOccupiedWidthEndDp() {
        return 48 + 36;
    }
}
