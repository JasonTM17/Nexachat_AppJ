package com.nexachat.feature.chat.model;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.feature.chat.model.ChatMenuPolicy.Action;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Presentation mapping for the chat options bottom sheet. {@link ChatMenuPolicy} keeps deciding
 * which actions exist and their labels; this class decides where each action is shown (quick
 * action row or grouped section), which icon and supporting copy it uses, and which rows are
 * destructive. Pure Java so the sheet contract is unit-testable on the JVM.
 */
public final class ChatMenuPresentation {
    private ChatMenuPresentation() {
    }

    public static final int MAX_QUICK_ACTIONS = 4;

    /** Sections in display order. Privacy &amp; safety always sits at the bottom. */
    public enum Section {
        CONVERSATION(R.string.chat_menu_section_conversation),
        CUSTOMIZE(R.string.chat_menu_section_customize),
        MANAGE(R.string.chat_menu_section_manage),
        PRIVACY_SAFETY(R.string.chat_menu_section_privacy);

        @StringRes public final int titleRes;

        Section(@StringRes int titleRes) {
            this.titleRes = titleRes;
        }
    }

    /** Visual metadata for one overflow action. */
    public record Spec(
            @DrawableRes int icon,
            @NonNull Section section,
            @StringRes int supporting,
            boolean destructive,
            boolean prominent) {
    }

    /** One row in the grouped list; {@code itemIndex} points back into the policy item list. */
    public record Entry(int itemIndex, @NonNull ChatMenuPolicy.Item item, @NonNull Spec spec) {
    }

    /** One quick action; the label and icon already reflect muted/pinned state. */
    public record Quick(
            int itemIndex,
            @NonNull Action action,
            @StringRes int labelRes,
            @DrawableRes int icon) {
    }

    /** A rendered section: header plus its rows in display order. */
    public record Group(
            @NonNull Section section,
            @StringRes int titleRes,
            boolean destructiveHeader,
            @NonNull List<Entry> entries) {
    }

    /** Complete presentation of a policy result. */
    public record Plan(@NonNull List<Quick> quick, @NonNull List<Group> groups) {
    }

    /**
     * Quick-action priority; the first four present actions become quick actions.
     * Video call only exists in the policy list when the toolbar title budget moved it
     * off the bar, so it ranks above Pin and Ask to stay visible without scrolling.
     */
    private static final Action[] QUICK_PRIORITY = {
            Action.SEARCH, Action.MUTE, Action.VIDEO_CALL, Action.ASK,
            Action.PIN, Action.SCHEDULED, Action.SETTINGS
    };

    private static final List<Action> CONVERSATION_ORDER = List.of(
            Action.SCHEDULE_DRAFT, Action.SCHEDULED, Action.GROUP_BOARD,
            Action.BOTS, Action.SHARED_MEDIA, Action.STARRED, Action.SEARCH, Action.MUTE,
            Action.ASK, Action.SUMMARY);

    private static final List<Action> CUSTOMIZE_ORDER = List.of(
            Action.SETTINGS, Action.WALLPAPER, Action.COLOR, Action.ASSIGN_LABEL,
            Action.GROUP_AVATAR, Action.DISAPPEARING, Action.ENCRYPTION, Action.INFO,
            Action.VIDEO_CALL);

    private static final List<Action> MANAGE_ORDER = List.of(
            Action.ARCHIVE, Action.PIN, Action.REMOVE_LOCAL, Action.RESTORE_LOCAL);

    private static final List<Action> PRIVACY_ORDER = List.of(
            Action.BLOCK_PEER, Action.UNBLOCK_PEER, Action.REPORT);

    /**
     * Icon, section, supporting copy and destructive styling for every action. The exhaustive
     * switch makes a new {@link Action} a compile error until it is mapped here.
     */
    @NonNull
    public static Spec specFor(@NonNull Action action, @NonNull ChatMenuPolicy.Flags flags) {
        return switch (action) {
            case ASK -> new Spec(R.drawable.ic_ask, Section.CONVERSATION,
                    R.string.chat_menu_desc_ask, false, false);
            case SUMMARY -> new Spec(R.drawable.ic_description, Section.CONVERSATION,
                    R.string.chat_menu_desc_summary, false, false);
            case MUTE -> new Spec(
                    flags.muted ? R.drawable.ic_notifications : R.drawable.ic_notifications_off,
                    Section.CONVERSATION,
                    flags.muted ? R.string.chat_menu_desc_unmute : R.string.chat_menu_desc_mute,
                    false, false);
            case ARCHIVE -> new Spec(R.drawable.ic_inbox_archive, Section.MANAGE,
                    flags.archived ? R.string.chat_menu_desc_unarchive : R.string.chat_menu_desc_archive,
                    false, false);
            case SETTINGS -> new Spec(R.drawable.ic_tune_filter, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_settings, false, false);
            case SHARED_MEDIA -> new Spec(R.drawable.ic_photo_library, Section.CONVERSATION,
                    R.string.chat_menu_desc_shared_media, false, false);
            case GROUP_BOARD -> new Spec(R.drawable.ic_event, Section.CONVERSATION,
                    R.string.chat_menu_desc_group_board, false, false);
            case PIN -> new Spec(R.drawable.ic_push_pin, Section.MANAGE,
                    flags.pinned ? R.string.chat_menu_desc_unpin : R.string.chat_menu_desc_pin,
                    false, false);
            case ASSIGN_LABEL -> new Spec(R.drawable.ic_label, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_label, false, false);
            case SEARCH -> new Spec(R.drawable.ic_search, Section.CONVERSATION,
                    R.string.chat_menu_desc_search, false, false);
            case INFO -> new Spec(flags.group ? R.drawable.ic_people : R.drawable.ic_info,
                    Section.CUSTOMIZE, R.string.chat_menu_desc_info, false, false);
            case ENCRYPTION -> new Spec(R.drawable.ic_lock, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_encryption, false, false);
            case BLOCK_PEER -> new Spec(R.drawable.ic_block, Section.PRIVACY_SAFETY,
                    R.string.chat_menu_desc_block, true, false);
            case UNBLOCK_PEER -> new Spec(R.drawable.ic_block, Section.PRIVACY_SAFETY,
                    R.string.chat_menu_desc_unblock, true, false);
            case REPORT -> new Spec(R.drawable.ic_flag, Section.PRIVACY_SAFETY,
                    R.string.chat_menu_desc_report, true, false);
            case STARRED -> new Spec(R.drawable.ic_star_outline, Section.CONVERSATION,
                    R.string.chat_menu_desc_starred, false, false);
            case DISAPPEARING -> new Spec(R.drawable.ic_hourglass_top, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_disappearing, false, false);
            case VIDEO_CALL -> new Spec(R.drawable.ic_videocam, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_video_call, false, false);
            case SCHEDULED -> new Spec(R.drawable.ic_ask_time, Section.CONVERSATION,
                    R.string.chat_menu_desc_scheduled, false, true);
            case SCHEDULE_DRAFT -> new Spec(R.drawable.ic_schedule_send, Section.CONVERSATION,
                    R.string.chat_menu_desc_schedule_draft, false, true);
            case COLOR -> new Spec(R.drawable.ic_palette, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_color, false, false);
            case WALLPAPER -> new Spec(R.drawable.ic_image, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_wallpaper, false, false);
            case GROUP_AVATAR -> new Spec(R.drawable.ic_camera_alt, Section.CUSTOMIZE,
                    R.string.chat_menu_desc_group_avatar, false, false);
            case REMOVE_LOCAL -> new Spec(R.drawable.ic_delete, Section.MANAGE,
                    R.string.chat_menu_desc_remove_local, true, false);
            case RESTORE_LOCAL -> new Spec(R.drawable.ic_refresh, Section.MANAGE,
                    R.string.chat_menu_desc_restore_local, false, false);
            case BOTS -> new Spec(R.drawable.ic_smart_toy, Section.CONVERSATION,
                    R.string.chat_menu_desc_bots, false, false);
        };
    }

    /** Short label shown under a quick action circle. */
    @StringRes
    public static int quickLabelRes(@NonNull Action action, @NonNull ChatMenuPolicy.Flags flags) {
        return switch (action) {
            case SEARCH -> R.string.chat_menu_quick_search;
            case MUTE -> flags.muted
                    ? R.string.chat_menu_quick_unmute
                    : R.string.chat_menu_quick_mute;
            case PIN -> flags.pinned
                    ? R.string.chat_menu_quick_unpin
                    : R.string.chat_menu_quick_pin;
            case ASK -> R.string.chat_menu_quick_ask;
            case VIDEO_CALL -> R.string.chat_menu_quick_video_call;
            case SCHEDULED -> R.string.chat_menu_quick_scheduled;
            case SETTINGS -> R.string.chat_menu_quick_settings;
            default -> throw new IllegalArgumentException("Not a quick action: " + action);
        };
    }

    /** Icon shown in a quick action circle; mute reflects the current mute state. */
    @DrawableRes
    public static int quickIcon(@NonNull Action action, @NonNull ChatMenuPolicy.Flags flags) {
        return switch (action) {
            case SEARCH -> R.drawable.ic_search;
            case MUTE -> flags.muted ? R.drawable.ic_notifications : R.drawable.ic_notifications_off;
            case PIN -> R.drawable.ic_push_pin;
            case ASK -> R.drawable.ic_ask;
            case VIDEO_CALL -> R.drawable.ic_videocam;
            case SCHEDULED -> R.drawable.ic_ask_time;
            case SETTINGS -> R.drawable.ic_tune_filter;
            default -> throw new IllegalArgumentException("Not a quick action: " + action);
        };
    }

    /**
     * Builds the complete sheet plan: up to four quick actions in {@link #QUICK_PRIORITY} order,
     * then every remaining policy item exactly once inside its section. Nothing is dropped.
     */
    @NonNull
    public static Plan plan(@NonNull List<ChatMenuPolicy.Item> items, @NonNull ChatMenuPolicy.Flags flags) {
        List<Quick> quick = new ArrayList<>();
        Set<Action> quickActions = EnumSet.noneOf(Action.class);
        for (Action candidate : QUICK_PRIORITY) {
            if (quick.size() >= MAX_QUICK_ACTIONS) {
                break;
            }
            int index = indexOf(items, candidate);
            if (index < 0 || !quickActions.add(candidate)) {
                continue;
            }
            quick.add(new Quick(index, candidate,
                    quickLabelRes(candidate, flags), quickIcon(candidate, flags)));
        }

        Map<Section, List<Entry>> buckets = new EnumMap<>(Section.class);
        for (int i = 0; i < items.size(); i++) {
            ChatMenuPolicy.Item item = items.get(i);
            if (quickActions.contains(item.action())) {
                continue;
            }
            Spec spec = specFor(item.action(), flags);
            buckets.computeIfAbsent(spec.section(), key -> new ArrayList<>())
                    .add(new Entry(i, item, spec));
        }

        List<Group> groups = new ArrayList<>();
        for (Section section : Section.values()) {
            List<Entry> entries = buckets.get(section);
            if (entries == null || entries.isEmpty()) {
                continue;
            }
            entries.sort(sectionComparator(section));
            groups.add(new Group(section, section.titleRes,
                    section == Section.PRIVACY_SAFETY, List.copyOf(entries)));
        }
        return new Plan(List.copyOf(quick), List.copyOf(groups));
    }

    /** Title, supporting line and optional badge read as one natural announcement. */
    @NonNull
    public static String rowDescription(
            @Nullable CharSequence title,
            @Nullable CharSequence supporting,
            @Nullable CharSequence badge) {
        StringBuilder description = new StringBuilder();
        appendPart(description, title);
        appendPart(description, supporting);
        appendPart(description, badge);
        return description.toString();
    }

    private static void appendPart(@NonNull StringBuilder out, @Nullable CharSequence part) {
        if (part == null) {
            return;
        }
        String text = part.toString().trim();
        if (text.isEmpty()) {
            return;
        }
        if (out.length() > 0) {
            out.append(", ");
        }
        out.append(text);
    }

    private static int indexOf(@NonNull List<ChatMenuPolicy.Item> items, @NonNull Action action) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).action() == action) {
                return i;
            }
        }
        return -1;
    }

    private static Comparator<Entry> sectionComparator(@NonNull Section section) {
        List<Action> order = sectionOrder(section);
        return Comparator
                .comparingInt((Entry entry) -> entry.spec().prominent() ? 0 : 1)
                .thenComparingInt(entry -> {
                    int rank = order.indexOf(entry.item().action());
                    return rank < 0 ? Integer.MAX_VALUE : rank;
                })
                .thenComparingInt(Entry::itemIndex);
    }

    private static List<Action> sectionOrder(@NonNull Section section) {
        return switch (section) {
            case CONVERSATION -> CONVERSATION_ORDER;
            case CUSTOMIZE -> CUSTOMIZE_ORDER;
            case MANAGE -> MANAGE_ORDER;
            case PRIVACY_SAFETY -> PRIVACY_ORDER;
        };
    }
}
