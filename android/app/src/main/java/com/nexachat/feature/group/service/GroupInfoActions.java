package com.nexachat.feature.group.service;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.LinearLayout;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.databinding.FragmentGroupDetailBinding;
import com.nexachat.feature.chat.model.DisappearingDurations;
import com.nexachat.feature.chat.model.WallpaperCatalog;
import com.nexachat.feature.groupcall.ui.GroupCallActivity;
import com.nexachat.feature.scheduled.ui.ScheduledMessageListSheet;
import com.nexachat.feature.scheduled.model.ScheduledMessage;
import com.nexachat.feature.scheduled.viewmodel.ScheduledMessagesViewModel;
import com.nexachat.feature.ui.model.FormDialogs;
import java.util.List;
import java.util.Objects;
import com.nexachat.feature.group.dto.GroupInfoDto;
import com.nexachat.feature.group.model.GroupInfoCallStatus;
import com.nexachat.feature.group.ui.GroupDetailFragment;
import com.nexachat.feature.group.viewmodel.GroupInfoViewModel;
/** Created and dropped with the group detail view. */
public final class GroupInfoActions {
    private static final List<String> SAVE_MODES = List.of("DEFAULT", "ALWAYS", "NEVER");
    private static final int[] SAVE_LABELS = {
            R.string.wallpaper_default, R.string.group_info_always, R.string.group_info_never};
    private static final int DESCRIPTION_LIMIT = 512;

    private final GroupDetailFragment fragment;
    private final FragmentGroupDetailBinding ui;
    private final ViewDialogTracker dialogs;
    private final GroupInfoViewModel model;
    private final String conversationId;
    private final Context context;
    private boolean admin;
    @Nullable private AlertDialog descriptionDialog;

    public GroupInfoActions(GroupDetailFragment fragment, FragmentGroupDetailBinding binding,
                     ViewDialogTracker dialogs) {
        this.fragment = fragment;
        this.ui = binding;
        this.dialogs = dialogs;
        context = fragment.requireContext();
        Bundle args = fragment.getArguments();
        conversationId = args == null ? "" : args.getString("conversationId", "");
        LifecycleOwner lifecycle = fragment.getViewLifecycleOwner();
        ViewModelProvider provider = new ViewModelProvider(fragment);
        model = provider.get(GroupInfoViewModel.class);
        ui.audioTile.setOnClickListener(v -> GroupCallActivity.start(context, conversationId, false));
        ui.videoTile.setOnClickListener(v -> GroupCallActivity.start(context, conversationId, true));
        ui.joinCall.setOnClickListener(v -> GroupCallActivity.start(
                context, conversationId, joinAsVideo()));
        ui.searchTile.setOnClickListener(v -> {
            // A double tap must not pop again past the chat screen.
            if (!onGroupDetailDestination()) return;
            fragment.getParentFragmentManager().setFragmentResult(
                    "groupSearch:" + conversationId, new Bundle());
            NavHostFragment.findNavController(fragment).navigateUp();
        });
        ui.mediaTile.setOnClickListener(v -> open(R.id.archiveFragment));
        model.pins().observe(lifecycle, pins -> {
            ui.pinnedTile.setVisibility(pins.isEmpty() ? View.GONE : View.VISIBLE);
            ui.pinnedValue.setText(context.getString(R.string.display_count, pins.size()));
            if (pinDialog != null && pinDialog.isShowing()) pinDialog.dismiss();
        });
        ui.pinnedTile.setOnClickListener(v -> showPins());
        ui.starredTile.setOnClickListener(v -> open(R.id.starredMessagesFragment));
        ui.scheduledTile.setOnClickListener(v -> {
            if (!canShowDialogs()) return;
            var manager = fragment.getChildFragmentManager();
            if (manager.findFragmentByTag("group-scheduled") == null) {
                ScheduledMessageListSheet.newInstance().show(manager, "group-scheduled");
            }
        });
        ui.groupDescription.setOnClickListener(v -> editDescription());
        ui.themeTile.setOnClickListener(v -> chooseTheme());
        ui.timerTile.setOnClickListener(v -> chooseTimer());
        ui.photosTile.setOnClickListener(v -> choosePhotos());
        ui.groupRetry.setOnClickListener(v -> model.refresh());

        model.info().observe(lifecycle, this::renderInfo);
        model.activeCall().observe(lifecycle, ignored -> renderJoinCall(model.info().getValue()));
        model.conversation().observe(lifecycle, this::renderConversation);
        model.busy().observe(lifecycle, ignored -> enableSettings());
        model.loadFailed().observe(lifecycle, failed ->
                ui.groupRetry.setVisibility(failed ? View.VISIBLE : View.GONE));
        model.saveFailed().observe(lifecycle, failed -> {
            if (failed) {
                Snackbar.make(ui.getRoot(), R.string.group_info_update_error, Snackbar.LENGTH_LONG).show();
                model.acknowledgeError();
            }
        });
        provider.get(ScheduledMessagesViewModel.class).getUiState().observe(lifecycle, state -> {
            if (state.isLoaded()) {
                ui.scheduledValue.setText(context.getString(R.string.display_count,
                        pendingScheduledCount(state.getMessages())));
            }
        });
    }

    /** Mirrors the server's scheduledCount, which only includes still-PENDING rows. */
    public static int pendingScheduledCount(@Nullable List<ScheduledMessage> messages) {
        if (messages == null) {
            return 0;
        }
        int pending = 0;
        for (ScheduledMessage message : messages) {
            if (message != null && message.getStatus() != null
                    && !message.getStatus().isTerminal()) {
                pending++;
            }
        }
        return pending;
    }

    /** Saved-state guard for every dialog/sheet shown from this view-bound helper. */
    public static boolean canShowDialogs(boolean fragmentAdded, boolean stateSaved) {
        return fragmentAdded && !stateSaved;
    }

    private boolean canShowDialogs() {
        return canShowDialogs(fragment.isAdded(), fragment.isStateSaved());
    }

    public void refresh() {
        model.refresh();
    }

    /** Refreshes group settings and the active-call indicator immediately on return. */
    public void onResumed() {
        refresh();
        model.startActiveCallPolling();
    }

    public void onPaused() {
        model.stopActiveCallPolling();
    }

    public void setAdmin(boolean admin) {
        this.admin = admin;
        renderInfo(model.info().getValue());
    }

    private void open(int destination) {
        Bundle args = new Bundle();
        args.putString("conversationId", conversationId);
        // Repeat taps on a tile must not push a second copy of the destination.
        SafeNavigation.navigateIfAt(fragment, R.id.groupDetailFragment, destination, args);
    }

    /** True only while this helper's group-detail destination is current and attached. */
    private boolean onGroupDetailDestination() {
        if (!fragment.isAdded() || fragment.isStateSaved()) {
            return false;
        }
        try {
            NavController nav = NavHostFragment.findNavController(fragment);
            NavDestination current = nav.getCurrentDestination();
            return current != null && current.getId() == R.id.groupDetailFragment;
        } catch (IllegalStateException noNavHost) {
            return false;
        }
    }

    private void enableSettings() {
        boolean ready = !Boolean.TRUE.equals(model.busy().getValue());
        boolean hasConversation = model.conversation().getValue() != null;
        ui.groupDescription.setEnabled(ready || !admin);
        ui.photosTile.setEnabled(ready && model.info().getValue() != null);
        ui.timerTile.setEnabled(ready && hasConversation);
        ui.themeTile.setEnabled(ready && hasConversation);
    }

    private void renderInfo(@Nullable GroupInfoDto info) {
        String description = info == null || info.description == null ? "" : info.description;
        ui.descriptionCard.setVisibility(info != null && (admin || !description.isBlank())
                ? View.VISIBLE : View.GONE);
        ui.groupDescription.setText(description.isBlank()
                ? context.getString(R.string.group_info_describe) : description);
        ui.groupDescription.setTextColor(MaterialColors.getColor(ui.groupDescription,
                description.isBlank() ? androidx.appcompat.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorOnSurface));
        ui.groupDescription.setClickable(admin);
        ui.groupDescription.setFocusable(admin);
        ui.mediaValue.setText(info == null ? "" : context.getString(R.string.display_count, info.mediaCount));
        ui.starredValue.setText(info == null ? "" : context.getString(R.string.display_count, info.starredCount));
        ui.scheduledValue.setText(info == null ? "" : context.getString(R.string.display_count, info.scheduledCount));
        ui.photosValue.setText(info == null ? "" : context.getString(SAVE_LABELS[photoMode(info)]));
        renderJoinCall(info);
        enableSettings();
        maybeRestoreDescriptionEditor(info);
    }

    /** Active rooms join with their real media type; older servers default to voice. */
    private boolean joinAsVideo() {
        return GroupInfoCallStatus.resolve(
                model.activeCall().getValue(), model.info().getValue()).isVideo();
    }

    private void renderJoinCall(@Nullable GroupInfoDto info) {
        GroupInfoCallStatus status = GroupInfoCallStatus.resolve(
                model.activeCall().getValue(), info);
        if (!status.isActive()) {
            ui.joinCall.setVisibility(View.GONE);
            return;
        }
        int count = Math.max(1, status.participants());
        boolean video = status.isVideo();
        ui.joinCall.setText(context.getResources().getQuantityString(
                video ? R.plurals.group_info_join_video : R.plurals.group_info_join_voice,
                count, count));
        ui.joinCall.setVisibility(View.VISIBLE);
    }

    private void renderConversation(@Nullable ConversationSummary group) {
        enableSettings();
        if (group == null) {
            ui.themeValue.setText(null);
            ui.timerValue.setText(null);
            return;
        }
        String key = group.getWallpaperKey();
        WallpaperCatalog.Preset preset = WallpaperCatalog.byKey(key);
        ui.themeValue.setText(preset != null ? preset.nameRes : WallpaperCatalog.isPhotoKey(key)
                ? R.string.wallpaper_custom_photo : R.string.wallpaper_default);
        ui.timerValue.setText(DisappearingDurations.label(context, group.getDisappearingSeconds()));
    }

    private void editDescription() {
        GroupInfoDto info = model.info().getValue();
        if (!admin || info == null) return;
        showDescriptionEditor(info.description != null ? info.description : "");
    }

    private void maybeRestoreDescriptionEditor(@Nullable GroupInfoDto info) {
        if (!admin || info == null) return;
        if (descriptionDialog != null && descriptionDialog.isShowing()) return;
        if (!model.isDescriptionEditorOpen()) return;
        String draft = model.descriptionDraft();
        showDescriptionEditor(draft != null ? draft : info.description);
    }

    private void showDescriptionEditor(@Nullable String initialText) {
        if (!canShowDialogs()) return;
        String text = initialText == null ? "" : initialText;
        model.openDescriptionEditor(text);
        TextInputLayout field = new TextInputLayout(FormDialogs.dialogContext(context), null,
                com.google.android.material.R.attr.textInputStyle);
        field.setHint(R.string.group_info_description);
        field.setCounterEnabled(true);
        field.setCounterMaxLength(DESCRIPTION_LIMIT);
        TextInputEditText input = new TextInputEditText(field.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(DESCRIPTION_LIMIT)});
        input.setText(text);
        input.setSelection(input.length());
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                model.setDescriptionDraft(s == null ? "" : s.toString());
            }
        });
        field.addView(input);
        LinearLayout container = new LinearLayout(context);
        int pad = context.getResources().getDimensionPixelSize(R.dimen.dialog_padding);
        container.setPadding(pad, pad, pad, 0);
        container.addView(field, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.group_info_description)
                .setView(FormDialogs.scrollableBody(container))
                .setNegativeButton(R.string.action_cancel, (d, w) -> model.closeDescriptionEditor())
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    model.closeDescriptionEditor();
                    if (admin) model.saveDescription(Objects.toString(input.getText(), ""));
                })
                .setOnCancelListener(d -> model.closeDescriptionEditor())
                .setOnDismissListener(d -> {
                    if (descriptionDialog == d) descriptionDialog = null;
                })
                .show();
        descriptionDialog = dialog;
        dialogs.track(dialog);
        FormDialogs.resizeAboveIme(dialog);
    }

    private static int photoMode(GroupInfoDto info) {
        if (info.savePhotos == null) return 0;
        return Math.max(0, SAVE_MODES.indexOf(info.savePhotos));
    }

    private void choosePhotos() {
        if (!canShowDialogs()) return;
        GroupInfoDto info = model.info().getValue();
        if (info == null) return;
        String[] labels = new String[SAVE_LABELS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = context.getString(SAVE_LABELS[i]);
        MaterialAlertDialogBuilder picker = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.group_info_save)
                .setNegativeButton(R.string.action_cancel, null);
        dialogs.track(picker.setSingleChoiceItems(labels, photoMode(info), (dialog, index) -> {
            dialog.dismiss();
            String mode = SAVE_MODES.get(index);
            if (!"ALWAYS".equals(mode)) {
                model.savePhotos(mode);
                return;
            }
            if (!canShowDialogs()) return;
            MaterialAlertDialogBuilder confirmation = new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.group_info_save);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                confirmation.setMessage(R.string.group_info_legacy)
                        .setPositiveButton(R.string.action_ok, null);
            } else {
                confirmation.setMessage(R.string.group_info_save_detail)
                        .setPositiveButton(R.string.action_save, (d, w) -> model.savePhotos(mode))
                        .setNegativeButton(R.string.action_cancel, null);
            }
            dialogs.track(confirmation.show());
        }).show());
    }

    @Nullable private AlertDialog pinDialog;

    private void showPins() {
        if (!canShowDialogs()) return;
        var pins = model.pins().getValue();
        if (pins == null || pins.isEmpty()) return;
        String[] labels = new String[pins.size()];
        for (int i = 0; i < labels.length; i++) {
            var pin = pins.get(i);
            labels[i] = com.nexachat.core.ui.policy.MessageUiRules.resolvePlaceholderPreview(
                    com.nexachat.core.ui.policy.MessageUiRules.isTombstone(pin.isDeleted(), pin.getDeletedAtEpochMs()),
                    pin.isDecryptFailed() || (pin.isEncrypted() && pin.getContent() == null),
                    pin.getContent() == null ? null :
                            com.nexachat.feature.chat.model.SharedContentUi.previewText(context, pin.getContent()),
                    pin.getType(), context.getString(R.string.message_deleted),
                    context.getString(R.string.e2ee_message_placeholder));
        }
        pinDialog = dialogs.track(new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.group_pins_label)
                .setItems(labels, (dialog, index) -> {
                    if (!onGroupDetailDestination()) return;
                    Bundle result = new Bundle();
                    result.putString("messageId", pins.get(index).getId());
                    fragment.getParentFragmentManager().setFragmentResult("groupPin:" + conversationId, result);
                    NavHostFragment.findNavController(fragment).navigateUp();
                }).setNegativeButton(R.string.action_cancel, null).show());
    }

    private void chooseTheme() {
        if (!canShowDialogs()) return;
        ConversationSummary current = model.conversation().getValue();
        if (current == null) return;
        String key = current.getWallpaperKey();
        int selected = WallpaperCatalog.isPhotoKey(key) ? -1 : 0;
        String[] labels = new String[WallpaperCatalog.PRESETS.size() + 1];
        labels[0] = context.getString(R.string.wallpaper_default);
        for (int i = 1; i < labels.length; i++) {
            WallpaperCatalog.Preset preset = WallpaperCatalog.PRESETS.get(i - 1);
            labels[i] = context.getString(preset.nameRes);
            if (preset.key.equals(key)) selected = i;
        }
        dialogs.track(new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.group_info_theme)
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    dialog.dismiss();
                    model.setTheme(index == 0 ? null : WallpaperCatalog.PRESETS.get(index - 1).key);
                })
                .setNegativeButton(R.string.action_cancel, null).show());
    }

    private void chooseTimer() {
        if (!canShowDialogs()) return;
        ConversationSummary current = model.conversation().getValue();
        if (current == null) return;
        MaterialAlertDialogBuilder picker = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.disappearing_menu_title);
        if (!admin) {
            dialogs.track(picker.setMessage(R.string.group_info_admin)
                    .setPositiveButton(R.string.action_ok, null).show());
            return;
        }
        int[] seconds = DisappearingDurations.OPTIONS_SECONDS;
        int selected = 0;
        String[] labels = new String[seconds.length];
        for (int i = 0; i < seconds.length; i++) {
            labels[i] = DisappearingDurations.label(context, seconds[i]);
            if (seconds[i] == current.getDisappearingSeconds()) selected = i;
        }
        dialogs.track(picker.setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    dialog.dismiss();
                    if (admin) model.setTimer(seconds[index]);
                })
                .setNegativeButton(R.string.action_cancel, null).show());
    }
}
