package com.nexachat.feature.chat.model;

import androidx.annotation.Nullable;
import com.nexachat.R;
/** Role rules for the chat toolbar. Call stays on the bar; search, info, and summary stay in overflow. */
public final class ChatToolbarPolicy {
    /** Title width (dp) at 1.0x text that must stay free before a secondary action keeps its 48dp slot. */
    public static final int READABLE_TITLE_DP = 168;
    /** Font scale from which the header counts as large type for avatar and action budgeting. */
    public static final float LARGE_TYPE_SCALE = 1.3f;
    private static final int ACTION_SLOT_DP = 48;
    private static final int TITLE_END_MARGIN_DP = 4;

    private ChatToolbarPolicy() {
    }

    public static boolean callAvailable(boolean group) {
        return true;
    }

    public static boolean infoAvailable(boolean group) {
        return group;
    }

    public static boolean searchAvailable() {
        return true;
    }

    public static boolean summaryAvailable() {
        return true;
    }

    /** Ask stays available in the overflow even when narrow widths move it off the bar. */
    public static boolean askAvailable(boolean e2ee) {
        return !e2ee;
    }

    /** On narrow phones the title needs the width occupied by the duplicate Ask shortcut. */
    public static boolean askToolbarAvailable(boolean e2ee, int widthDp) {
        return askToolbarAvailable(e2ee, widthDp, 1f);
    }

    /**
     * Ask is a secondary shortcut that also lives in the overflow menu. It keeps
     * a toolbar slot only on wide-enough layouts where overflow + call + video +
     * Ask still leave the title its readable width; compact widths and large
     * type demote it so the conversation name is not truncated beside four
     * 48dp actions.
     */
    public static boolean askToolbarAvailable(boolean e2ee, int widthDp, float fontScale) {
        if (!askAvailable(e2ee) || widthDp <= 0) {
            return false;
        }
        if (compactToolbarActions(widthDp) || largeTypeToolbar(widthDp, fontScale)) {
            return false;
        }
        boolean videoOnBar = !videoCallInOverflow(widthDp, fontScale);
        return viewportWithActionsDp(widthDp, fontScale, videoOnBar, true)
                >= requiredTitleDp(fontScale);
    }

    /** Both direct and group chats surface voice/video call actions on the toolbar. */
    public static boolean askToolbarAvailable(boolean e2ee, int widthDp, float fontScale, boolean group) {
        return askToolbarAvailable(e2ee, widthDp, fontScale);
    }

    /**
     * Hide the header avatar once large type starts (1.3x): the 32dp avatar
     * slot goes to the title/presence so names and the presence line stay
     * readable instead of collapsing to a few characters.
     */
    public static boolean hideHeaderAvatar(float fontScale) {
        return fontScale >= LARGE_TYPE_SCALE;
    }

    /**
     * Label for the toolbar's click accessibility action: group headers open
     * group info, direct-chat headers open the peer profile (kept reachable at
     * large type where the avatar hit target is hidden).
     */
    public static int titleClickLabelRes(boolean group) {
        return group ? R.string.cd_group_info : R.string.cd_view_profile;
    }

    /**
     * Narrow phones cannot fit secondary shortcuts beside the call actions and
     * a readable title, so Ask moves into overflow while the call stays visible.
     */
    public static boolean compactToolbarActions(int widthDp) {
        return widthDp < 400;
    }

    /**
     * Large type on phone widths: the title area gives up secondary actions so the
     * conversation name and presence line stay readable instead of truncating.
     */
    public static boolean largeTypeToolbar(int widthDp, float fontScale) {
        return fontScale >= LARGE_TYPE_SCALE && widthDp > 0 && widthDp < 480;
    }

    /** Video call stays on the bar while the title keeps its readable width beside it. */
    public static boolean videoCallToolbarAvailable(int widthDp, float fontScale) {
        return !videoCallInOverflow(widthDp, fontScale);
    }

    /**
     * Video call is the first toolbar action demoted after the title budget:
     * it moves into overflow when overflow + call + video would squeeze the
     * title below {@link #requiredTitleDp(float)}. The overflow always carries
     * the VIDEO_CALL action so no functionality is lost.
     */
    public static boolean videoCallInOverflow(int widthDp, float fontScale) {
        if (widthDp <= 0) {
            return false;
        }
        return viewportWithActionsDp(widthDp, fontScale, true, false)
                < requiredTitleDp(fontScale);
    }

    /** Title width (dp) the toolbar tries to keep free for the conversation name at this text scale. */
    public static int requiredTitleDp(float fontScale) {
        float clamped = Math.max(1f, Math.min(fontScale, 2f));
        return Math.round(READABLE_TITLE_DP * clamped);
    }

    /** Normal type keeps one ellipsized line; large type may wrap title and presence to two. */
    public static int toolbarTextMaxLines(float fontScale) {
        return fontScale >= 1.5f ? 2 : 1;
    }

    public static String headerDescription(@Nullable CharSequence title, @Nullable CharSequence subtitle) {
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
    public static int resolvedWidthDp(int configWidthDp, int pixelWidthDp) {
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
    public static int titleStartDp(float fontScale) {
        return hideHeaderAvatar(fontScale) ? 72 : 104;
    }

    /**
     * Width left for the title/presence lines once the trailing actions rail is reserved.
     * The overflow and voice-call buttons always stay on the bar; video and Ask only
     * when their policies allow them beside a readable title.
     */
    public static int titleViewportDp(int widthDp, boolean group, boolean e2ee, float fontScale) {
        if (widthDp <= 0) {
            return 0;
        }
        boolean videoOnBar = callAvailable(group)
                && videoCallToolbarAvailable(widthDp, fontScale);
        boolean askOnBar = askToolbarAvailable(e2ee, widthDp, fontScale, group);
        return viewportWithActionsDp(widthDp, fontScale, videoOnBar, askOnBar);
    }

    private static int viewportWithActionsDp(
            int widthDp, float fontScale, boolean videoOnBar, boolean askOnBar) {
        int actions = 1; // overflow menu
        if (callAvailable(false)) {
            actions++;
        }
        if (videoOnBar) {
            actions++;
        }
        if (askOnBar) {
            actions++;
        }
        // fragment_chat.xml keeps titleMarginEnd=4dp between the text and the rail.
        return Math.max(0, widthDp - titleStartDp(fontScale)
                - TITLE_END_MARGIN_DP - actions * ACTION_SLOT_DP);
    }

    public static int titleMarginStartDp(boolean hideAvatar) {
        return hideAvatar ? 16 : 48;
    }

    public static int avatarOccupiedWidthEndDp() {
        return 48 + 36;
    }
}
