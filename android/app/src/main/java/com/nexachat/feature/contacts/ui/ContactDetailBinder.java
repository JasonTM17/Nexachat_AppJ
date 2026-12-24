package com.nexachat.feature.contacts.ui;

import android.content.Context;
import android.graphics.Rect;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.PersonContactSubtitle;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.support.Contact;
import com.nexachat.databinding.DialogContactDetailBinding;
import com.nexachat.feature.ui.model.FormDialogs;
import java.util.Objects;
import com.nexachat.feature.contacts.model.ContactErrorIds;
import com.nexachat.feature.contacts.viewmodel.ContactsViewModel;
/**
 * One contact-detail dialog shared by the contacts list and user search.
 *
 * <p>The dialog is bound once and updated in place: typing, saving, or failing
 * to save an alias never tears down the text field, so the soft keyboard stays
 * attached and draft text is never lost. Saving keeps the field editable (only
 * the Save button locks) and reports success or failure inline under the field.
 */
public final class ContactDetailBinder {

    private final Fragment fragment;
    private final ContactsViewModel viewModel;
    private final ViewDialogTracker dialogTracker = new ViewDialogTracker();
    @Nullable private AlertDialog dialog;
    @Nullable private DialogContactDetailBinding binding;
    @Nullable private CircularProgressIndicator progress;
    @Nullable private String boundUserId;
    private boolean boundIsContact;
    private boolean renderingAlias;
    private boolean aliasSaveInFlight;
    private boolean aliasErrorShowing;
    private boolean aliasStatusSuccess;
    @Nullable private Content lastContent;

    public ContactDetailBinder(@NonNull Fragment fragment, @NonNull ContactsViewModel viewModel) {
        this.fragment = fragment;
        this.viewModel = viewModel;
    }

    /** Shows, refreshes, or dismisses the dialog for the selected detail user. */
    public void render(@NonNull ContactsViewModel.UiState state) {
        Content content = contentFor(state);
        if (content == null) {
            dismiss();
            return;
        }
        if (dialog == null || binding == null) {
            showDialog();
        }
        bind(content);
    }

    /** Dismisses the dialog and forgets the bound content. */
    public void dismiss() {
        dialogTracker.dismissAll();
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        binding = null;
        progress = null;
        resetBindingState();
    }

    /**
     * Tears down the dialog when the fragment view is destroyed (for example
     * on rotation) without clearing the selected contact in the ViewModel.
     */
    public void releaseForViewDestroy() {
        dialogTracker.dismissAll();
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
        }
        dialog = null;
        binding = null;
        progress = null;
        resetBindingState();
    }

    private void resetBindingState() {
        boundUserId = null;
        boundIsContact = false;
        aliasSaveInFlight = false;
        aliasErrorShowing = false;
        aliasStatusSuccess = false;
        lastContent = null;
    }

    private void showDialog() {
        Context themed = FormDialogs.dialogContext(fragment.requireContext());
        DialogContactDetailBinding created = DialogContactDetailBinding.inflate(
                LayoutInflater.from(themed));
        binding = created;
        bindListeners(created);
        CircularProgressIndicator spinner = new CircularProgressIndicator(themed);
        spinner.setIndeterminate(true);
        spinner.setContentDescription(themed.getString(R.string.loading_status));
        spinner.setVisibility(View.GONE);
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        spinnerLp.gravity = Gravity.CENTER_HORIZONTAL;
        spinnerLp.topMargin = fragment.getResources().getDimensionPixelSize(R.dimen.space_sm);
        created.getRoot().addView(spinner, spinnerLp);
        progress = spinner;

        ScrollView scroll = new ScrollView(fragment.requireContext());
        scroll.setFillViewport(true);
        scroll.addView(created.getRoot(), new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        dialog = new MaterialAlertDialogBuilder(fragment.requireContext())
                .setView(scroll)
                .setOnDismissListener(d -> {
                    dialog = null;
                    binding = null;
                    progress = null;
                    resetBindingState();
                    viewModel.closeDetail();
                })
                .show();
        FormDialogs.resizeAboveIme(dialog);
        Window window = dialog.getWindow();
        if (window != null) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED);
        }
        FormDialogs.fitScrollableContent(dialog, scroll);
    }

    private void bindListeners(@NonNull DialogContactDetailBinding ui) {
        ui.detailName.setTextAppearance(R.style.TextAppearance_NexaChat_TitleLarge);
        ui.detailIdentity.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
        ui.detailMessage.setText(R.string.action_message);
        // Do not replace the EditText focus listener: TextInputLayout owns it
        // to drive the floating label and the clear-text end icon.
        ui.detailAliasInput.setOnClickListener(v -> v.post(this::showKeyboard));
        ui.detailAliasInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (renderingAlias || binding == null) {
                    return;
                }
                aliasStatusSuccess = false;
                binding.detailAliasStatus.setVisibility(View.GONE);
                viewModel.onAliasChange(s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        ui.detailAliasInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (ui.detailAliasSave.isEnabled()) {
                    saveAlias();
                } else {
                    hideKeyboard();
                }
                return true;
            }
            return false;
        });
        ui.detailAliasSave.setOnClickListener(v -> saveAlias());
        ui.detailFriendAction.setOnClickListener(v -> viewModel.requestSelectedFriend());
        ui.detailAddContact.setOnClickListener(v -> viewModel.addDetailContact());
        ui.detailMessage.setOnClickListener(v -> viewModel.messageSelected());
        ui.detailRemoveContact.setOnClickListener(v -> dialogTracker.track(
                FormDialogs.markDestructive(new MaterialAlertDialogBuilder(fragment.requireContext())
                        .setMessage(R.string.confirm_remove_contact)
                        .setNegativeButton(R.string.action_cancel, null)
                        .setPositiveButton(
                                R.string.action_remove_contact,
                                (d, w) -> viewModel.removeSelectedContact())
                        .show())));
    }

    private void saveAlias() {
        Content current = lastContent;
        if (binding == null || current == null || current.isBusy()
                || !current.isAliasChanged() || !current.showsAliasEditor()) {
            return;
        }
        aliasSaveInFlight = true;
        aliasErrorShowing = false;
        aliasStatusSuccess = false;
        viewModel.saveAlias();
    }

    private void showKeyboard() {
        if (binding == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) binding.getRoot().getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(binding.detailAliasInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard() {
        if (binding == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) binding.getRoot().getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(binding.detailAliasInput.getWindowToken(), 0);
        }
    }

    private void bind(@NonNull Content content) {
        if (binding == null) {
            return;
        }
        DialogContactDetailBinding ui = binding;
        boolean newSubject = boundUserId == null
                || !content.getUserId().equals(boundUserId)
                || content.isContact() != boundIsContact;
        if (newSubject) {
            boundUserId = content.getUserId();
            boundIsContact = content.isContact();
            aliasSaveInFlight = false;
            aliasErrorShowing = false;
            aliasStatusSuccess = false;
        }
        if (content.isBusy() || content.showsError()) {
            aliasStatusSuccess = false;
        }
        if (content.isContact() && aliasSaveInFlight && !content.isBusy()) {
            aliasSaveInFlight = false;
            if (content.showsError()) {
                aliasErrorShowing = true;
            } else if (!content.isAliasChanged()) {
                aliasStatusSuccess = true;
                hideKeyboard();
                ui.detailAliasInput.clearFocus();
            }
        }
        if (!content.showsError()) {
            aliasErrorShowing = false;
        }
        lastContent = content;

        ui.detailAvatar.setName(content.getDisplayName());
        ui.detailAvatar.setAvatarUrl(content.getAvatarUrl());
        ui.detailName.setText(content.getDisplayName());

        String identity = content.getIdentityLine();
        boolean hasIdentity = identity != null && !identity.isBlank();
        ui.detailIdentity.setText(hasIdentity ? identity : "");
        ui.detailIdentity.setVisibility(hasIdentity ? View.VISIBLE : View.GONE);

        int errorRes = content.showsError() ? content.getErrorMessageId() : 0;
        boolean aliasError = content.isContact() && aliasErrorShowing && content.showsError();
        ui.detailError.setVisibility(
                content.showsError() && !aliasError ? View.VISIBLE : View.GONE);
        if (content.showsError() && !aliasError) {
            ui.detailError.setText(errorRes);
        }
        ui.detailAliasLayout.setError(aliasError ? fragment.getString(errorRes) : null);
        if (aliasError) {
            ui.detailAliasLayout.post(() -> {
                if (binding == null || binding.detailAliasLayout.getWidth() == 0) {
                    return;
                }
                binding.detailAliasLayout.requestRectangleOnScreen(new Rect(
                        0, 0, binding.detailAliasLayout.getWidth(),
                        binding.detailAliasLayout.getHeight()), true);
            });
        }

        if (content.isContact()) {
            ui.detailAliasSection.setVisibility(View.VISIBLE);
            String aliasValue = content.getAliasValue();
            if (!ui.detailAliasInput.getText().toString().equals(aliasValue)) {
                renderingAlias = true;
                ui.detailAliasInput.setText(aliasValue);
                ui.detailAliasInput.setSelection(aliasValue.length());
                renderingAlias = false;
            }
            boolean aliasBusy = content.isBusy() && aliasSaveInFlight;
            ui.detailAliasSave.setText(aliasBusy
                    ? R.string.contact_alias_saving : R.string.action_save);
            boolean canSave = !content.isBusy() && content.isAliasChanged();
            ui.detailAliasSave.setEnabled(canSave);
            ui.detailAliasSave.setAlpha(canSave ? 1f : 0.45f);
            ui.detailAliasStatus.setVisibility(
                    aliasStatusSuccess && !content.isBusy() && !content.showsError()
                            ? View.VISIBLE : View.GONE);
            ui.detailFriendAction.setVisibility(View.GONE);
            ui.detailFriendNotice.setVisibility(View.GONE);
            ui.detailAddContact.setVisibility(View.GONE);
            ui.detailMessage.setVisibility(View.VISIBLE);
            ui.detailMessage.setEnabled(content.isMessageEnabled());
            ui.detailRemoveContact.setVisibility(View.VISIBLE);
            ui.detailRemoveContact.setEnabled(content.isActionEnabled());
            if (progress != null) {
                progress.setVisibility(View.GONE);
            }
            return;
        }

        ui.detailAliasSection.setVisibility(View.GONE);
        ui.detailAliasStatus.setVisibility(View.GONE);
        ui.detailAliasLayout.setError(null);
        ui.detailRemoveContact.setVisibility(View.GONE);
        ui.detailAddContact.setVisibility(View.VISIBLE);
        ui.detailAddContact.setEnabled(content.isActionEnabled());
        ui.detailMessage.setVisibility(View.VISIBLE);
        ui.detailMessage.setEnabled(content.isMessageEnabled());
        ui.detailFriendAction.setVisibility(
                content.isFriendActionVisible() ? View.VISIBLE : View.GONE);
        ui.detailFriendAction.setEnabled(content.isFriendActionEnabled());
        ui.detailFriendAction.setText(content.getFriendActionTextRes());
        int noticeRes = content.getFriendNoticeRes();
        ui.detailFriendNotice.setVisibility(noticeRes == 0 ? View.GONE : View.VISIBLE);
        if (noticeRes != 0) {
            ui.detailFriendNotice.setText(noticeRes);
            ui.detailFriendNotice.setTextColor(MaterialColors.getColor(ui.detailFriendNotice,
                    content.isFriendNoticeError()
                            ? androidx.appcompat.R.attr.colorError
                            : androidx.appcompat.R.attr.colorPrimary));
        }
        if (progress != null) {
            progress.setVisibility(content.showsProgress() ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * Content shared by both screens. Pure state mapping so it is testable
     * without inflating the dialog.
     */
    @Nullable
    public static Content contentFor(@NonNull ContactsViewModel.UiState state) {
        UserDto user = state.getDetailUser();
        if (user == null) {
            return null;
        }
        Contact contact = state.getDetailContact();
        String title = contact != null ? contact.getPrimaryLabel() : user.getDisplayName();
        String displayName = contact != null ? contact.getDisplayName() : user.getDisplayName();
        String avatarUrl = contact != null ? contact.getAvatarUrl() : user.getAvatarUrl();
        String identityLine = PersonContactSubtitle.subtitle(user);
        if ((identityLine == null || identityLine.isBlank())
                && contact != null && contact.getPhone() != null
                && !contact.getPhone().isBlank()) {
            identityLine = contact.getPhone();
        }
        String savedAlias = contact == null ? "" : normalizeAlias(contact.getAliasName());
        return new Content(
                user.getId(),
                contact != null,
                title,
                displayName,
                avatarUrl,
                user.getPhone(),
                identityLine,
                state.getAliasInput(),
                savedAlias,
                state.isDetailBusy(),
                state.getDetailError(),
                state.getDetailFriendState(),
                state.getDetailFriendErrorRes());
    }

    public static boolean canReuseAliasField(
            @Nullable String boundUserId,
            boolean boundIsContact,
            @Nullable String boundTitle,
            @NonNull Content content,
            boolean hasAliasField) {
        return hasAliasField
                && content.showsAliasEditor()
                && content.getUserId().equals(boundUserId)
                && content.isContact() == boundIsContact;
    }

    private static String normalizeAlias(@Nullable String raw) {
        return raw == null ? "" : raw.trim();
    }

    public static final class Content {

        private final String userId;
        private final boolean contact;
        private final String title;
        private final String displayName;
        @Nullable private final String avatarUrl;
        private final String phone;
        @Nullable private final String identityLine;
        private final String aliasValue;
        private final String savedAlias;
        private final boolean busy;
        @Nullable private final ApiError error;
        private final ContactsViewModel.DetailFriendState friendState;
        private final int friendErrorRes;

        public Content(
                String userId,
                boolean contact,
                String title,
                String displayName,
                @Nullable String avatarUrl,
                String phone,
                @Nullable String identityLine,
                String aliasValue,
                String savedAlias,
                boolean busy,
                @Nullable ApiError error,
                ContactsViewModel.DetailFriendState friendState,
                int friendErrorRes) {
            this.userId = userId;
            this.contact = contact;
            this.title = title;
            this.displayName = displayName;
            this.avatarUrl = avatarUrl;
            this.phone = phone;
            this.identityLine = identityLine;
            this.aliasValue = aliasValue;
            this.savedAlias = savedAlias;
            this.busy = busy;
            this.error = error;
            this.friendState = Objects.requireNonNull(friendState);
            this.friendErrorRes = friendErrorRes;
        }

        public String getUserId() {
            return userId;
        }

        public boolean isContact() {
            return contact;
        }

        /** Primary list label: the owner alias when set, otherwise the profile name. */
        public String getTitle() {
            return title;
        }

        /** Stable profile name for the dialog heading; never changes when an alias is saved. */
        String getDisplayName() {
            return displayName;
        }

        @Nullable
        public String getAvatarUrl() {
            return avatarUrl;
        }

        public String getPhone() {
            return phone;
        }

        @Nullable
        public String getIdentityLine() {
            return identityLine;
        }

        public String getAliasValue() {
            return aliasValue;
        }

        String getSavedAlias() {
            return savedAlias;
        }

        boolean isAliasChanged() {
            return !aliasValue.trim().equals(savedAlias);
        }

        public boolean isBusy() {
            return busy;
        }

        @Nullable
        public ApiError getError() {
            return error;
        }

        public boolean showsAliasEditor() {
            return contact;
        }

        public boolean showsError() {
            return error != null;
        }

        @StringRes
        public int getErrorMessageId() {
            return error == null ? 0 : ContactErrorIds.messageId(error);
        }

        @StringRes
        public int getSecondaryActionTextRes() {
            return contact ? R.string.action_remove_contact : R.string.action_add_contact;
        }

        public boolean isMessageEnabled() {
            return !busy;
        }

        public boolean isActionEnabled() {
            return !busy;
        }

        public boolean isFriendRequested() {
            return friendState == ContactsViewModel.DetailFriendState.OUTGOING;
        }

        ContactsViewModel.DetailFriendState getFriendState() {
            return friendState;
        }

        boolean isFriendActionVisible() {
            return !contact
                    && friendState != ContactsViewModel.DetailFriendState.INCOMING
                    && friendState != ContactsViewModel.DetailFriendState.FRIENDS;
        }

        public boolean isFriendActionEnabled() {
            return !contact && !busy && friendState == ContactsViewModel.DetailFriendState.NONE;
        }

        @StringRes
        int getFriendActionTextRes() {
            return isFriendRequested()
                    ? R.string.people_action_request_sent : R.string.people_action_request;
        }

        public int getFriendErrorRes() {
            return friendErrorRes;
        }

        boolean isFriendNoticeError() {
            return friendErrorRes != 0;
        }

        public int getFriendNoticeRes() {
            if (friendErrorRes != 0) {
                return friendErrorRes;
            }
            return switch (friendState) {
                case OUTGOING -> R.string.people_done_request;
                case INCOMING -> R.string.contact_detail_friend_incoming;
                case FRIENDS -> R.string.contact_detail_friend_already;
                case NONE -> 0;
            };
        }

        public boolean showsProgress() {
            return busy;
        }
    }
}
