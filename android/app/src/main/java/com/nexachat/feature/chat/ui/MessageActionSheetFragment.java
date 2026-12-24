package com.nexachat.feature.chat.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;
import androidx.fragment.app.Fragment;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.core.ui.support.ForwardFilter;
import com.nexachat.core.ui.support.ReactionSet;
import com.nexachat.core.ui.policy.RecallWindowRules;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.databinding.SheetMessageActionsBinding;
import com.nexachat.feature.ui.model.FormDialogs;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import com.nexachat.feature.chat.model.SharedContent;
/** Long-press message action sheet; survives rotation through the child FragmentManager. */
public final class MessageActionSheetFragment extends NexaBottomSheetFragment {

    public static final String TAG = "message_actions_sheet";

    private static final String ARG_MESSAGE_ID = "messageId";
    private static final String ARG_CAN_PIN = "canPin";
    private static final String ARG_PINNED = "pinned";
    private static final String ARG_STARRED = "starred";
    private static final String ARG_DELETE_ACTION = "deleteAction";
    private static final String ARG_TRANSLATED = "translated";

    /** Resolves the long-pressed message after a recreation. */
    public interface Host {
        @Nullable ChatMessage findActionMessage(@NonNull String messageId);
    }

    public interface Actions {
        void reply(@NonNull ChatMessage message);
        void edit(@NonNull ChatMessage message);
        void delete(@NonNull ChatMessage message, @NonNull RecallWindowRules.DeleteAction action);
        void discardRejectedAttachment(@NonNull ChatMessage message);
        void react(@NonNull ChatMessage message, @NonNull String emoji);
        void pin(@NonNull ChatMessage message);
        void star(@NonNull ChatMessage message);
        void report(@NonNull ChatMessage message);
        void forward(@NonNull ChatMessage message);
        void translate(@NonNull ChatMessage message);
        void showOriginal(@NonNull ChatMessage message);
        default void trackDialog(@NonNull androidx.appcompat.app.AlertDialog dialog) {}
    }

    private enum MessageActionKind {
        REPLY, COPY, FORWARD, PIN, STAR, EDIT, REPORT, DELETE, TRANSLATE, SHOW_ORIGINAL
    }

    private static final class MessageActionEntry {
        public final String label;
        public final String caption;
        public final Runnable callback;
        public final MessageActionKind kind;

        public MessageActionEntry(String label, String caption, Runnable callback, MessageActionKind kind) {
            this.label = label;
            this.caption = caption;
            this.callback = callback;
            this.kind = kind;
        }
    }

    private SheetMessageActionsBinding binding;

    @NonNull
    public static MessageActionSheetFragment newInstance(
            @NonNull String messageId,
            boolean canPin,
            boolean pinned,
            @NonNull RecallWindowRules.DeleteAction deleteAction) {
        return newInstance(messageId, canPin, pinned, false, deleteAction, false);
    }

    /**
     * @param starred whether the caller already starred the message
     * @param translated whether a translation is currently visible for the
     *                   message — the sheet offers "Show original" then.
     */
    @NonNull
    public static MessageActionSheetFragment newInstance(
            @NonNull String messageId,
            boolean canPin,
            boolean pinned,
            boolean starred,
            @NonNull RecallWindowRules.DeleteAction deleteAction,
            boolean translated) {
        MessageActionSheetFragment sheet = new MessageActionSheetFragment();
        Bundle args = new Bundle();
        args.putString(ARG_MESSAGE_ID, messageId);
        args.putBoolean(ARG_CAN_PIN, canPin);
        args.putBoolean(ARG_PINNED, pinned);
        args.putBoolean(ARG_STARRED, starred);
        args.putString(ARG_DELETE_ACTION, deleteAction.name());
        args.putBoolean(ARG_TRANSLATED, translated);
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable
    private Actions actions() {
        Fragment parent = getParentFragment();
        return parent instanceof Actions ? (Actions) parent : null;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetMessageActionsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = getArguments() == null ? Bundle.EMPTY : getArguments();
        String messageId = args.getString(ARG_MESSAGE_ID, "");
        ChatMessage message = null;
        Fragment parent = getParentFragment();
        if (parent instanceof Host host) {
            message = host.findActionMessage(messageId);
        }
        Actions callbacks = actions();
        if (message == null || callbacks == null) {
            dismissAllowingStateLoss();
            return;
        }
        applySheetInsets(view);
        bindSheet(args, message, callbacks);
    }

    private void bindSheet(
            @NonNull Bundle args,
            @NonNull ChatMessage message,
            @NonNull Actions callbacks) {
        Context context = requireContext();
        boolean canPin = args.getBoolean(ARG_CAN_PIN);
        boolean pinned = args.getBoolean(ARG_PINNED);
        RecallWindowRules.DeleteAction deleteAction = RecallWindowRules.DeleteAction.valueOf(
                args.getString(ARG_DELETE_ACTION, RecallWindowRules.DeleteAction.NONE.name()));

        List<MessageActionEntry> entries = new ArrayList<>();
        // Undecryptable content cannot be replied to, copied, or forwarded;
        // ciphertext content cannot be edited or forwarded (the server rejects
        // both, and forwarding decrypted plaintext would break e2ee).
        boolean undecryptable = message.isDecryptFailed();
        boolean sent = ChatBubbleRules.isMessageReplyable(message.getStatus())
                && !message.isDeleted() && !undecryptable;
        if (sent) {
            entries.add(new MessageActionEntry(getString(R.string.action_reply),
                    getString(R.string.action_reply_desc),
                    () -> callbacks.reply(message), MessageActionKind.REPLY));
        }
        if (message.getContent() != null && !message.getContent().isBlank()
                && !message.isDeleted() && !undecryptable) {
            entries.add(new MessageActionEntry(getString(R.string.action_copy),
                    getString(R.string.action_copy_desc),
                    () -> copy(context, SharedContent.copyText(message.getContent())),
                    MessageActionKind.COPY));
        }
        boolean hasPayload = (message.getContent() != null && !message.getContent().isBlank())
                || (message.getAttachments() != null && !message.getAttachments().isEmpty());
        if (sent && hasPayload
                && !message.isEncrypted()
                && ForwardFilter.canForward(message.getType(), message.isDeleted())) {
            entries.add(new MessageActionEntry(getString(R.string.action_forward),
                    getString(R.string.action_forward_desc),
                    () -> callbacks.forward(message), MessageActionKind.FORWARD));
        }
        // Translate is offered on plain text only: encrypted and tombstone
        // content never reaches server-side AI, matching the server gate.
        // Shared location/contact tokens are structured data, not prose.
        boolean translatable = sent && "TEXT".equals(message.getType())
                && message.getContent() != null && !message.getContent().isBlank()
                && !message.isEncrypted() && !undecryptable
                && SharedContent.parse(message.getContent()) == null;
        if (translatable) {
            boolean translated = args.getBoolean(ARG_TRANSLATED, false);
            if (translated) {
                entries.add(new MessageActionEntry(getString(R.string.action_show_original),
                        getString(R.string.action_show_original_desc),
                        () -> callbacks.showOriginal(message), MessageActionKind.SHOW_ORIGINAL));
            } else {
                entries.add(new MessageActionEntry(getString(R.string.action_translate),
                        getString(R.string.action_translate_desc),
                        () -> callbacks.translate(message), MessageActionKind.TRANSLATE));
            }
        }
        if (canPin && sent) {
            entries.add(new MessageActionEntry(getString(pinned ? R.string.action_unpin : R.string.action_pin),
                    getString(pinned ? R.string.action_unpin_desc : R.string.action_pin_desc),
                    () -> callbacks.pin(message), MessageActionKind.PIN));
        }
        if (sent && !message.isDeleted()) {
            boolean starred = args.getBoolean(ARG_STARRED);
            entries.add(new MessageActionEntry(
                    getString(starred ? R.string.action_unstar : R.string.action_star),
                    getString(starred ? R.string.action_unstar_desc : R.string.action_star_desc),
                    () -> callbacks.star(message), MessageActionKind.STAR));
        }
        if (ChatBubbleRules.shouldOfferReport(message)) {
            entries.add(new MessageActionEntry(getString(R.string.action_report),
                    getString(R.string.action_report_desc),
                    () -> callbacks.report(message), MessageActionKind.REPORT));
        }
        if (message.getMine() && sent && !message.isEncrypted()
                && "TEXT".equals(message.getType())) {
            entries.add(new MessageActionEntry(getString(R.string.action_edit),
                    getString(R.string.action_edit_desc),
                    () -> callbacks.edit(message), MessageActionKind.EDIT));
        }
        if (ChatBubbleRules.canDiscardRejectedAttachment(message)) {
            entries.add(new MessageActionEntry(getString(R.string.action_discard_unsent_attachment),
                    getString(R.string.action_discard_unsent_attachment_desc),
                    () -> confirmDiscardRejectedAttachment(message, callbacks), MessageActionKind.DELETE));
        } else if (deleteAction != RecallWindowRules.DeleteAction.NONE) {
            int actionLabel;
            int actionCaption;
            switch (deleteAction) {
                case RECALL -> {
                    actionLabel = R.string.action_recall;
                    actionCaption = R.string.action_recall_desc;
                }
                case DELETE_FOR_ME -> {
                    actionLabel = R.string.action_delete_for_me;
                    actionCaption = R.string.action_delete_for_me_desc;
                }
                case ADMIN_DELETE -> {
                    actionLabel = R.string.action_admin_delete;
                    actionCaption = R.string.action_admin_delete_desc;
                }
                default -> throw new IllegalStateException("Unknown delete action");
            }
            entries.add(new MessageActionEntry(getString(actionLabel),
                    getString(actionCaption),
                    () -> confirmDelete(message, deleteAction, callbacks), MessageActionKind.DELETE));
        }

        ViewCompat.setAccessibilityHeading(binding.messageActionsTitle, true);
        if (sent) {
            populateReactionButtons(binding.reactionRow, context, emoji -> {
                dismiss();
                callbacks.react(message, emoji);
            });
        } else {
            binding.reactionScroller.setVisibility(View.GONE);
        }
        LayoutInflater inflater = LayoutInflater.from(context);
        for (MessageActionEntry entry : entries) {
            if (entry.kind == MessageActionKind.DELETE) {
                addDivider(binding.messageActionList);
            }
            View row = inflater.inflate(R.layout.item_message_action_row, binding.messageActionList, false);
            bindMessageActionRow(row, entry.label, entry.caption, entry.kind);
            row.setOnClickListener(v -> {
                dismiss();
                entry.callback.run();
            });
            binding.messageActionList.addView(row);
        }
    }

    /** Inset separator ahead of the destructive row, matching the action-sheet design. */
    private static void addDivider(@NonNull LinearLayout actionList) {
        Context context = actionList.getContext();
        View divider = new View(context);
        divider.setBackgroundColor(MaterialColors.getColor(
                actionList, com.google.android.material.R.attr.colorSurfaceContainerHighest));
        int height = context.getResources().getDimensionPixelSize(R.dimen.divider_height);
        int inset = context.getResources().getDimensionPixelSize(R.dimen.space_md);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, height);
        params.setMargins(inset, 0, inset, 0);
        actionList.addView(divider, params);
    }

    private static void bindMessageActionRow(
            @NonNull View row,
            @NonNull CharSequence label,
            @NonNull CharSequence caption,
            @NonNull MessageActionKind kind) {
        TextView actionLabel = row.findViewById(R.id.actionLabel);
        TextView actionCaption = row.findViewById(R.id.actionCaption);
        ImageView actionIcon = row.findViewById(R.id.actionIcon);
        FrameLayout actionIconTile = row.findViewById(R.id.actionIconTile);
        actionLabel.setText(label);
        actionCaption.setText(caption);
        int iconRes;
        int tileBg = R.drawable.bg_settings_tile_tint;
        int iconAttr = com.google.android.material.R.attr.colorOnSurface;
        int labelAttr = com.google.android.material.R.attr.colorOnSurface;
        int captionAttr = com.google.android.material.R.attr.colorOnSurfaceVariant;
        switch (kind) {
            case REPLY -> {
                iconRes = R.drawable.ic_reply;
                iconAttr = androidx.appcompat.R.attr.colorPrimary;
            }
            case COPY -> {
                iconRes = R.drawable.ic_content_copy;
                iconAttr = com.google.android.material.R.attr.colorOnSurfaceVariant;
            }
            case FORWARD -> iconRes = R.drawable.ic_forward;
            case PIN -> iconRes = R.drawable.ic_push_pin;
            case STAR -> iconRes = R.drawable.ic_star_outline;
            case REPORT -> {
                iconRes = R.drawable.ic_flag;
                iconAttr = com.google.android.material.R.attr.colorOnSurfaceVariant;
            }
            case EDIT -> iconRes = R.drawable.ic_edit;
            case TRANSLATE -> iconRes = R.drawable.ic_language;
            case SHOW_ORIGINAL -> iconRes = R.drawable.ic_visibility;
            case DELETE -> {
                iconRes = R.drawable.ic_delete;
                tileBg = R.drawable.bg_settings_tile_error;
                iconAttr = androidx.appcompat.R.attr.colorError;
                labelAttr = androidx.appcompat.R.attr.colorError;
                captionAttr = androidx.appcompat.R.attr.colorError;
            }
            default -> throw new IllegalStateException("Unknown message action");
        }
        actionIcon.setImageResource(iconRes);
        actionIconTile.setBackgroundResource(tileBg);
        ImageViewCompat.setImageTintList(actionIcon, ColorStateList.valueOf(
                MaterialColors.getColor(actionIcon, iconAttr)));
        actionLabel.setTextColor(MaterialColors.getColor(actionLabel, labelAttr));
        actionCaption.setTextColor(MaterialColors.getColor(actionCaption, captionAttr));
    }

    private static void populateReactionButtons(
            @NonNull LinearLayout row,
            @NonNull Context context,
            @NonNull java.util.function.Consumer<String> onPick) {
        row.removeAllViews();
        int target = context.getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int gap = context.getResources().getDimensionPixelSize(R.dimen.space_xs);
        for (int i = 0; i < ReactionSet.size(); i++) {
            String emoji = ReactionSet.emoji(i);
            // Circular tiles: the ripple is masked to the tile's circle so it
            // never paints past the pill strip's rounded ends.
            TextView tile = new TextView(context);
            tile.setText(emoji);
            TextViewCompat.setTextAppearance(tile, R.style.TextAppearance_NexaChat_TitleLarge);
            tile.setContentDescription(context.getString(ReactionSet.label(i)));
            tile.setGravity(Gravity.CENTER);
            tile.setMinWidth(target);
            tile.setMinHeight(target);
            tile.setBackgroundResource(R.drawable.bg_reaction_tile);
            tile.setFocusable(true);
            tile.setOnClickListener(v -> onPick.accept(emoji));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) {
                params.setMarginStart(gap);
            }
            row.addView(tile, params);
        }
    }

    private void confirmDelete(
            @NonNull ChatMessage message,
            @NonNull RecallWindowRules.DeleteAction action,
            @NonNull Actions callbacks) {
        int title;
        int body;
        switch (action) {
            case RECALL -> {
                title = R.string.dialog_recall_message_title;
                body = R.string.dialog_recall_message_body;
            }
            case DELETE_FOR_ME -> {
                title = R.string.dialog_delete_for_me_title;
                body = R.string.dialog_delete_for_me_body;
            }
            case ADMIN_DELETE -> {
                title = R.string.dialog_admin_delete_title;
                body = R.string.dialog_admin_delete_body;
            }
            default -> throw new IllegalArgumentException("A delete action is required");
        }
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(body)
                .setNegativeButton(R.string.action_cancel, null)
                // Capture the host callback now: this sheet is already
                // dismissing when the user confirms, so getParentFragment()
                // is null by the time the dialog button fires.
                .setPositiveButton(R.string.action_delete,
                        (ignored, which) -> callbacks.delete(message, action))
                .show();
        FormDialogs.markDestructive(dialog);
        callbacks.trackDialog(dialog);
    }

    private void confirmDiscardRejectedAttachment(ChatMessage message, Actions callbacks) {
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.action_discard_unsent_attachment)
                .setMessage(R.string.dialog_discard_unsent_attachment_body)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_remove,
                        (ignored, which) -> callbacks.discardRejectedAttachment(message))
                .show();
        FormDialogs.markDestructive(dialog);
        callbacks.trackDialog(dialog);
    }

    private static void copy(@NonNull Context context, @NonNull String text) {
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("message", text));
    }

    @Override
    public void onDestroyView() {
        binding = null;
        super.onDestroyView();
    }
}
