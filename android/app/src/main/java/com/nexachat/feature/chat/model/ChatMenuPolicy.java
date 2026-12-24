package com.nexachat.feature.chat.model;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.BuildConfig;
import com.nexachat.R;
import com.nexachat.data.model.ConversationSummary;
import java.util.ArrayList;
import java.util.List;

/**
 * Flag resolution for the overflow menu. The Room row hydrates before the
 * chat UiState converges, so its values win whenever the row is present;
 * the state flags are only the fallback while the row is absent.
 */
public final class ChatMenuPolicy {
    private ChatMenuPolicy() {
    }

    /** The flags the menu was built from; every label and action reads this one instance. */
    public static final class Flags {
        public final boolean group;
        public final boolean muted;
        public final boolean archived;
        public final boolean pinned;
        public final boolean e2ee;

        private Flags(
                boolean group,
                boolean muted,
                boolean archived,
                boolean pinned,
                boolean e2ee) {
            this.group = group;
            this.muted = muted;
            this.archived = archived;
            this.pinned = pinned;
            this.e2ee = e2ee;
        }

        /** Pin action target — the inverse of the pin state the label showed. */
        public boolean pinTarget() {
            return !pinned;
        }

        /** Rebuilds the flags a recreated options sheet serialized in its arguments. */
        public static Flags restore(
                boolean group,
                boolean muted,
                boolean archived,
                boolean pinned,
                boolean e2ee) {
            return new Flags(group, muted, archived, pinned, e2ee);
        }
    }

    public static Flags resolve(
            @Nullable ConversationSummary conversation,
            boolean stateGroup,
            boolean statePinned,
            boolean stateE2ee,
            long nowEpochMs) {
        if (conversation != null) {
            return new Flags(
                    conversation.isGroup(),
                    conversation.isMutedAt(nowEpochMs),
                    conversation.isArchived(),
                    conversation.isPinned(),
                    e2ee(conversation, stateE2ee));
        }
        return new Flags(stateGroup, false, false, statePinned, stateE2ee);
    }

    /** The row wins over the chat state; the overflow menu and the unread banner share this. */
    public static boolean e2ee(@Nullable ConversationSummary conversation, boolean stateE2ee) {
        return conversation != null ? conversation.isE2eeEnabled() : stateE2ee;
    }

    /** Label for the pin row; pairs with {@link Flags#pinTarget()} off the same flag. */
    public static int pinLabelRes(Flags flags) {
        return flags.pinned
                ? R.string.action_unpin_conversation
                : R.string.action_pin_conversation;
    }

    public enum Action {
        ASK, SUMMARY, MUTE, ARCHIVE, SETTINGS, SHARED_MEDIA, GROUP_BOARD, PIN,
        ASSIGN_LABEL, SEARCH, INFO, ENCRYPTION, BLOCK_PEER, UNBLOCK_PEER, REPORT,
        STARRED, DISAPPEARING, VIDEO_CALL, SCHEDULED, SCHEDULE_DRAFT, COLOR, WALLPAPER, GROUP_AVATAR,
        REMOVE_LOCAL, RESTORE_LOCAL, BOTS
    }

    public enum LocalInbox { UNAVAILABLE, VISIBLE, HIDDEN }

    public record Item(@StringRes int label, Action action) { }

    /** Live controls can lag the inbox row when a group first opens. */
    public record Controls(boolean group, boolean canPin, @Nullable String peerId, boolean peerBlocked) { }

    public static List<Item> items(Flags flags, Controls controls, boolean videoInOverflow,
            boolean hasAccount, LocalInbox localInbox) {
        return items(flags, controls, videoInOverflow, hasAccount, localInbox,
                BuildConfig.E2EE_SETTINGS_UI_ENABLED);
    }

    public static List<Item> items(Flags flags, Controls controls, boolean videoInOverflow,
            boolean hasAccount, LocalInbox localInbox, boolean e2eeSettingsUiAllowed) {
        return items(flags, controls, videoInOverflow, hasAccount, localInbox,
                e2eeSettingsUiAllowed, false);
    }

    public static List<Item> items(Flags flags, Controls controls, boolean videoInOverflow,
            boolean hasAccount, LocalInbox localInbox, boolean e2eeSettingsUiAllowed,
            boolean bubbleMode) {
        return items(flags, controls, videoInOverflow, hasAccount, localInbox,
                e2eeSettingsUiAllowed, bubbleMode, false);
    }

    public static List<Item> items(Flags flags, Controls controls, boolean videoInOverflow,
            boolean hasAccount, LocalInbox localInbox, boolean e2eeSettingsUiAllowed,
            boolean bubbleMode, boolean editing) {
        List<Item> items = new ArrayList<>();
        if (videoInOverflow) {
            items.add(new Item(R.string.cd_video_call, Action.VIDEO_CALL));
        }
        if (hasAccount) {
            items.add(new Item(R.string.chat_color_local, Action.COLOR));
        }
        items.add(new Item(R.string.wallpaper_section_title, Action.WALLPAPER));
        if (flags.group && controls.group() && controls.canPin()) {
            items.add(new Item(R.string.group_change_avatar, Action.GROUP_AVATAR));
        }
        if (!flags.e2ee) {
            items.add(new Item(R.string.chat_ask_ai, Action.ASK));
            if (ChatToolbarPolicy.summaryAvailable()) {
                items.add(new Item(R.string.summary_overflow_action, Action.SUMMARY));
            }
        }
        if (ChatToolbarPolicy.searchAvailable()) {
            items.add(new Item(R.string.cd_search_in_chat, Action.SEARCH));
        }
        if (!flags.group && e2eeSettingsUiAllowed) {
            items.add(new Item(R.string.e2ee_menu_title, Action.ENCRYPTION));
        }
        if (ChatToolbarPolicy.infoAvailable(flags.group)) {
            items.add(new Item(R.string.cd_group_info, Action.INFO));
        }
        if (!flags.group || controls.canPin()) {
            items.add(new Item(R.string.disappearing_menu_title, Action.DISAPPEARING));
        }
        if (!flags.e2ee) {
            if (!editing) {
                items.add(new Item(R.string.scheduled_editor_title, Action.SCHEDULE_DRAFT));
            }
            items.add(new Item(R.string.scheduled_menu_title, Action.SCHEDULED));
        }
        items.add(new Item(flags.muted ? R.string.unmute : R.string.mute_menu_title, Action.MUTE));
        items.add(new Item(flags.archived ? R.string.conversation_unarchive : R.string.conversation_archive,
                Action.ARCHIVE));
        if (localInbox == LocalInbox.HIDDEN) {
            items.add(new Item(R.string.chat_restore_local, Action.RESTORE_LOCAL));
        } else if (localInbox == LocalInbox.VISIBLE) {
            items.add(new Item(R.string.chat_remove_local, Action.REMOVE_LOCAL));
        }
        items.add(new Item(pinLabelRes(flags), Action.PIN));
        items.add(new Item(R.string.conversation_settings_title, Action.SETTINGS));
        items.add(new Item(R.string.label_assign_menu, Action.ASSIGN_LABEL));
        items.add(new Item(R.string.bot_title, Action.BOTS));
        items.add(new Item(R.string.archive_title, Action.SHARED_MEDIA));
        items.add(new Item(R.string.starred_messages_title, Action.STARRED));
        items.add(new Item(flags.group ? R.string.group_board_title : R.string.group_board_tab_reminders,
                Action.GROUP_BOARD));
        if (!flags.group && controls.peerId() != null && !controls.peerId().isBlank()) {
            items.add(controls.peerBlocked()
                    ? new Item(R.string.unblock_user, Action.UNBLOCK_PEER)
                    : new Item(R.string.block_user, Action.BLOCK_PEER));
            items.add(new Item(R.string.action_report, Action.REPORT));
        }
        if (bubbleMode) {
            // Bubble windows mount no app NavHost; these targets would only show error_generic.
            items.removeIf(item -> item.action() == Action.INFO
                    || item.action() == Action.ENCRYPTION
                    || item.action() == Action.SHARED_MEDIA
                    || item.action() == Action.STARRED
                    || item.action() == Action.GROUP_BOARD);
        }
        return items;
    }
}
