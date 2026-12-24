package com.nexachat.feature.inbox.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.databinding.ItemInboxActionTitleBinding;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.inbox.adapter.ConversationPreviewHelper;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.inbox.model.MutePresets;
/**
 * Zalo-style mute/archive actions for a conversation. Presets are computed at
 * tap time so an open dialog cannot submit a stale instant.
 */
public final class ConversationPreferenceMenu {

    public interface Listener {
        /** {@code until} is null for "until turned back on". */
        void onMute(@androidx.annotation.Nullable Instant until);

        void onUnmute();

        void onArchive(boolean archive);

        default void onTogglePin(boolean pin) {}

        default void onSetAiOptOut(boolean optOut) {}

        default void onMarkUnread() {}

        default void onMarkRead() {}

        default void onMuteOptions() {}

        default void onBlockOptions() {}

        default void onReport() {}
        default void onRemoveLocal() {}
    }

    private static final int ACTION_UNMUTE = 1;
    private static final int ACTION_MUTE_ONE_HOUR = 2;
    private static final int ACTION_MUTE_FOUR_HOURS = 3;
    private static final int ACTION_MUTE_UNTIL_EIGHT_AM = 4;
    private static final int ACTION_MUTE_FOREVER = 5;
    private static final int ACTION_ARCHIVE = 6;
    private static final int ACTION_UNARCHIVE = 7;
    private static final int ACTION_PIN = 8;
    private static final int ACTION_UNPIN = 9;
    private static final int ACTION_AI_OPT_OUT = 10;
    private static final int ACTION_MANAGE_LABELS = 11;
    private static final int ACTION_MARK_UNREAD = 12;
    private static final int ACTION_MARK_READ = 13;
    private static final int ACTION_MUTE_OPTIONS = 14;
    private static final int ACTION_BLOCK_OPTIONS = 15;
    private static final int ACTION_REPORT = 16;
    private static final int ACTION_REMOVE_LOCAL = 17;

    private ConversationPreferenceMenu() {}

    /**
     * One row of the long-press conversation menu. {@code action == null} marks a
     * non-clickable section heading, rendered as its own list view type so the
     * list view cannot recycle it into a tappable action row.
     */
    public static final class MenuRow {
        @Nullable private final Integer action;
        @NonNull private final CharSequence label;

        private MenuRow(@Nullable Integer action, @NonNull CharSequence label) {
            this.action = action;
            this.label = label;
        }

        public static MenuRow header(@NonNull CharSequence label) {
            return new MenuRow(null, label);
        }

        public static MenuRow action(int action, @NonNull CharSequence label) {
            return new MenuRow(action, label);
        }

        public boolean isHeader() {
            return action == null;
        }

        @Nullable
        public Integer getAction() {
            return action;
        }

        @NonNull
        public CharSequence getLabel() {
            return label;
        }
    }

    /** Inbox long-press: pin/unpin, mute presets (or unmute) plus archive/unarchive. */
    @NonNull
    public static androidx.appcompat.app.AlertDialog showInboxActions(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @NonNull Listener listener) {
        return showInboxActions(context, conversation, listener, null);
    }

    /** Inbox long-press with the optional caller-owned label assignment action. */
    @NonNull
    public static androidx.appcompat.app.AlertDialog showInboxActions(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @NonNull Listener listener,
            @androidx.annotation.Nullable Runnable manageLabels) {
        List<MenuRow> rows = compactRows(context, conversation, manageLabels != null);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context);
        ItemInboxActionTitleBinding header = ItemInboxActionTitleBinding.inflate(
                LayoutInflater.from(builder.getContext()));
        String name = ConversationPreviewHelper.displayTitle(context, conversation);
        header.inboxActionAvatar.setName(name);
        header.inboxActionAvatar.setAvatarUrl(conversation.getDisplayAvatar());
        header.inboxActionTitle.setText(name);
        ViewCompat.setAccessibilityHeading(header.inboxActionTitle, true);
        return builder.setCustomTitle(header.getRoot())
                .setAdapter(new MenuAdapter(context, rows), (dialog, which) -> {
                    if (which < 0 || which >= rows.size()) {
                        return;
                    }
                    Integer action = rows.get(which).getAction();
                    if (action == null) {
                        // Section heading: not a choice, even if a device delivers the tap.
                        return;
                    }
                    if (action == ACTION_MANAGE_LABELS && manageLabels != null) {
                        manageLabels.run();
                    } else if (action == ACTION_MUTE_OPTIONS) {
                        listener.onMuteOptions();
                    } else if (action == ACTION_BLOCK_OPTIONS) {
                        listener.onBlockOptions();
                    } else if (action == ACTION_REPORT) {
                        listener.onReport();
                    } else if (action == ACTION_REMOVE_LOCAL) {
                        listener.onRemoveLocal();
                    } else if (action == ACTION_AI_OPT_OUT) {
                        listener.onSetAiOptOut(!conversation.isAiOptOut());
                    } else if (action == ACTION_MARK_UNREAD) {
                        listener.onMarkUnread();
                    } else if (action == ACTION_MARK_READ) {
                        listener.onMarkRead();
                    } else {
                        dispatch(action, listener);
                    }
                })
                .show();
    }

    /**
     * Builds the long-press menu model in display order. Mute presets get an
     * explicit "Mute notifications" heading so "For 1 hour" and friends read as
     * mute durations (audit P1-9); the one-tap unmute row needs no heading.
     */
    public static List<MenuRow> buildInboxMenuRows(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            boolean includeManageLabels) {
        List<MenuRow> rows = new ArrayList<>();
        boolean pinned = conversation.isPinned();
        rows.add(MenuRow.action(pinned ? ACTION_UNPIN : ACTION_PIN,
                context.getString(pinned
                        ? R.string.action_unpin_conversation
                        : R.string.action_pin_conversation)));
        boolean unread = conversation.getUnreadCount() > 0;
        rows.add(MenuRow.action(unread ? ACTION_MARK_READ : ACTION_MARK_UNREAD,
                context.getString(unread
                        ? R.string.action_mark_read
                        : R.string.action_mark_unread)));

        boolean muted = conversation.isMutedAt(System.currentTimeMillis());
        if (!muted) {
            rows.add(MenuRow.header(context.getString(R.string.mute_menu_title)));
        }
        addMuteRows(context, muted, rows);
        boolean archived = conversation.isArchived();
        rows.add(MenuRow.action(archived ? ACTION_UNARCHIVE : ACTION_ARCHIVE,
                context.getString(archived
                        ? R.string.conversation_unarchive
                        : R.string.conversation_archive)));
        rows.add(MenuRow.action(ACTION_AI_OPT_OUT, context.getString(conversation.isAiOptOut()
                ? R.string.conversation_ai_opt_in_title
                : R.string.conversation_ai_opt_out_title)));
        if (includeManageLabels) {
            rows.add(MenuRow.action(ACTION_MANAGE_LABELS,
                    context.getString(R.string.label_assign_menu)));
        }
        return rows;
    }

    /** Long press keeps the primary controls visible. Durations open in a separate picker. */
    public static List<MenuRow> compactRows(Context context, ConversationSummary conversation, boolean labels) {
        List<MenuRow> rows = new ArrayList<>();
        for (MenuRow row : buildInboxMenuRows(context, conversation, labels)) {
            Integer action = row.getAction();
            if (action == null) {
                rows.add(MenuRow.action(ACTION_MUTE_OPTIONS, row.getLabel()));
            } else if (action < ACTION_MUTE_ONE_HOUR || action > ACTION_MUTE_FOREVER) {
                rows.add(row);
            }
        }
        if (!conversation.isGroup() && conversation.getOtherUserId() != null
                && !conversation.getOtherUserId().isBlank()) {
            rows.add(MenuRow.action(ACTION_BLOCK_OPTIONS, context.getString(R.string.inbox_block_options)));
        }
        rows.add(MenuRow.action(ACTION_REPORT, context.getString(R.string.action_report)));
        rows.add(MenuRow.action(ACTION_REMOVE_LOCAL, context.getString(R.string.chat_remove_local)));
        return rows;
    }

    private static int icon(int action) {
        return switch (action) {
            case ACTION_PIN, ACTION_UNPIN -> R.drawable.ic_push_pin;
            case ACTION_ARCHIVE, ACTION_UNARCHIVE -> R.drawable.ic_inbox_archive;
            case ACTION_UNMUTE -> R.drawable.ic_notifications;
            case ACTION_MUTE_OPTIONS -> R.drawable.ic_notifications_off;
            case ACTION_MARK_READ -> R.drawable.ic_check_double;
            case ACTION_MARK_UNREAD -> R.drawable.ic_chat_bubble_outline;
            case ACTION_AI_OPT_OUT -> R.drawable.ic_auto_awesome;
            case ACTION_MANAGE_LABELS -> R.drawable.ic_format_list_bulleted;
            case ACTION_BLOCK_OPTIONS -> R.drawable.ic_block;
            case ACTION_REPORT -> R.drawable.ic_flag;
            case ACTION_REMOVE_LOCAL -> R.drawable.ic_delete;
            default -> R.drawable.ic_ask_time;
        };
    }

    /** Chat overflow: only the mute presets, with one-tap unmute when muted. */
    @NonNull
    public static androidx.appcompat.app.AlertDialog showMutePresets(
            @NonNull Context context,
            boolean muted,
            @NonNull Listener listener) {
        List<MenuRow> rows = new ArrayList<>();
        addMuteRows(context, muted, rows);
        return new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.mute_menu_title)
                .setAdapter(new MenuAdapter(context, rows), (dialog, which) -> {
                    Integer action = rows.get(which).getAction();
                    if (action != null) {
                        dispatch(action, listener);
                    }
                })
                .show();
    }

    private static void addMuteRows(
            Context context,
            boolean muted,
            List<MenuRow> rows) {
        if (muted) {
            rows.add(MenuRow.action(ACTION_UNMUTE, context.getString(R.string.unmute)));
            return;
        }
        rows.add(MenuRow.action(ACTION_MUTE_ONE_HOUR,
                context.getString(R.string.mute_for_one_hour)));
        rows.add(MenuRow.action(ACTION_MUTE_FOUR_HOURS,
                context.getString(R.string.mute_for_four_hours)));
        rows.add(MenuRow.action(ACTION_MUTE_UNTIL_EIGHT_AM,
                context.getString(R.string.mute_until_eight_am)));
        rows.add(MenuRow.action(ACTION_MUTE_FOREVER,
                context.getString(R.string.mute_until_turned_on)));
    }

    /**
     * Two view types keep the section heading visually distinct and disabled:
     * the list view cannot focus or click it, while TalkBack reads it as a
     * heading before the preset rows.
     */
    private static final class MenuAdapter extends BaseAdapter {
        private static final Object HEADER_TAG = new Object();
        private static final Object ACTION_TAG = new Object();

        private final LayoutInflater inflater;
        private final List<MenuRow> rows;

        public MenuAdapter(@NonNull Context context, @NonNull List<MenuRow> rows) {
            this.inflater = LayoutInflater.from(context);
            this.rows = rows;
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public MenuRow getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).isHeader() ? 0 : 1;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return !rows.get(position).isHeader();
        }

        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            MenuRow row = rows.get(position);
            Object tag = row.isHeader() ? HEADER_TAG : ACTION_TAG;
            TextView view = convertView instanceof TextView text && tag.equals(text.getTag())
                    ? text : null;
            if (view == null) {
                int layout = row.isHeader()
                        ? R.layout.item_conversation_menu_header
                        : R.layout.item_conversation_menu_item;
                view = (TextView) inflater.inflate(layout, parent, false);
                view.setTag(tag);
            }
            view.setText(row.getLabel());
            if (row.isHeader()) {
                ViewCompat.setAccessibilityHeading(view, true);
            } else {
                int action = row.getAction();
                int color = com.google.android.material.color.MaterialColors.getColor(view,
                        action == ACTION_REMOVE_LOCAL
                                ? androidx.appcompat.R.attr.colorError
                                : com.google.android.material.R.attr.colorOnSurface);
                view.setTextColor(color);
                view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon(action), 0, 0, 0);
                androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                        view, android.content.res.ColorStateList.valueOf(color));
                view.setCompoundDrawablePadding(view.getResources().getDimensionPixelSize(R.dimen.space_md));
            }
            return view;
        }
    }

    private static void dispatch(int action, Listener listener) {
        Instant now = Instant.now();
        if (action == ACTION_UNMUTE) {
            listener.onUnmute();
        } else if (action == ACTION_MUTE_ONE_HOUR) {
            listener.onMute(MutePresets.oneHour(now));
        } else if (action == ACTION_MUTE_FOUR_HOURS) {
            listener.onMute(MutePresets.fourHours(now));
        } else if (action == ACTION_MUTE_UNTIL_EIGHT_AM) {
            listener.onMute(MutePresets.untilNextEightAm(now, ZoneId.systemDefault()));
        } else if (action == ACTION_MUTE_FOREVER) {
            listener.onMute(null);
        } else if (action == ACTION_ARCHIVE) {
            listener.onArchive(true);
        } else if (action == ACTION_UNARCHIVE) {
            listener.onArchive(false);
        } else if (action == ACTION_PIN) {
            listener.onTogglePin(true);
        } else if (action == ACTION_UNPIN) {
            listener.onTogglePin(false);
        }
    }
}
