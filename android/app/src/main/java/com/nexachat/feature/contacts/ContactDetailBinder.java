package com.nexachat.feature.contacts;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.PersonContactSubtitle;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.data.Contact;
import com.nexachat.feature.ui.FormDialogs;
import java.util.Objects;

/**
 * One contact-detail dialog shared by the contacts list and user search.
 * The screens differ only in how the selected user reaches the ViewModel;
 * the dialog content, actions, and alias refresh behavior are identical.
 */
final class ContactDetailBinder {

    private static final String DETAIL_ROOT_TAG = "detail_root";

    private final Fragment fragment;
    private final ContactsViewModel viewModel;
    private final ViewDialogTracker dialogTracker = new ViewDialogTracker();
    @Nullable private androidx.appcompat.app.AlertDialog dialog;
    @Nullable private LinearLayout root;
    @Nullable private TextInputEditText aliasInput;
    @Nullable private String boundUserId;
    @Nullable private String boundTitle;
    @NonNull private String boundAliasValue = "";
    private boolean boundIsContact;
    private boolean renderingAlias;

    ContactDetailBinder(@NonNull Fragment fragment, @NonNull ContactsViewModel viewModel) {
        this.fragment = fragment;
        this.viewModel = viewModel;
    }

    /** Shows, refreshes, or dismisses the dialog for the selected detail user. */
    void render(@NonNull ContactsViewModel.UiState state) {
        if (state.getDetailUser() == null) {
            dismiss();
            return;
        }
        if (dialog == null) {
            LinearLayout newRoot = new LinearLayout(fragment.requireContext());
            newRoot.setOrientation(LinearLayout.VERTICAL);
            newRoot.setTag(DETAIL_ROOT_TAG);
            int pad = fragment.getResources().getDimensionPixelSize(R.dimen.space_lg);
            newRoot.setPadding(pad, pad, pad, pad);
            bindContent(newRoot, state);
            ScrollView scroll = new ScrollView(fragment.requireContext());
            scroll.addView(newRoot, new ScrollView.LayoutParams(
                    ScrollView.LayoutParams.MATCH_PARENT,
                    ScrollView.LayoutParams.WRAP_CONTENT));
            root = newRoot;
            dialog = new MaterialAlertDialogBuilder(fragment.requireContext())
                    .setView(scroll)
                    .setOnDismissListener(d -> {
                        viewModel.closeDetail();
                        dialog = null;
                        root = null;
                        aliasInput = null;
                        boundUserId = null;
                        boundTitle = null;
                    })
                    .show();
            FormDialogs.resizeAboveIme(dialog);
            FormDialogs.fitScrollableContent(dialog, scroll);
        } else if (root != null) {
            bindContent(root, state);
        }
    }

    /** Dismisses the dialog and forgets the bound content. */
    void dismiss() {
        dialogTracker.dismissAll();
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        root = null;
        aliasInput = null;
        boundUserId = null;
        boundTitle = null;
    }

    /**
     * Tears down the dialog when the fragment view is destroyed (for example
     * on rotation) without clearing the selected contact in the ViewModel.
     */
    void releaseForViewDestroy() {
        dialogTracker.dismissAll();
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
        }
        dialog = null;
        root = null;
        aliasInput = null;
        boundUserId = null;
        boundTitle = null;
    }

    private void bindContent(@NonNull LinearLayout root, @NonNull ContactsViewModel.UiState state) {
        Content content = contentFor(state);
        if (content == null) {
            return;
        }
        if (canReuseAliasField(boundUserId, boundIsContact, boundTitle, content, aliasInput != null)) {
            renderingAlias = true;
            boundAliasValue = content.getAliasValue();
            if (!aliasInput.getText().toString().equals(content.getAliasValue())) {
                aliasInput.setText(content.getAliasValue());
            }
            renderingAlias = false;
            return;
        }
        boundUserId = content.getUserId();
        boundIsContact = content.isContact();
        boundTitle = content.getTitle();
        boundAliasValue = content.getAliasValue();
        aliasInput = null;
        root.removeAllViews();
        int spaceSm = fragment.getResources().getDimensionPixelSize(R.dimen.space_sm);
        int spaceMd = fragment.getResources().getDimensionPixelSize(R.dimen.space_md);

        AvatarView avatar = new AvatarView(fragment.requireContext());
        avatar.setName(content.getTitle());
        avatar.setAvatarUrl(content.getAvatarUrl());
        int avatarSize = Math.round(64 * fragment.getResources().getDisplayMetrics().density);
        LinearLayout.LayoutParams avatarLp = new LinearLayout.LayoutParams(avatarSize, avatarSize);
        avatarLp.gravity = Gravity.CENTER_HORIZONTAL;
        avatarLp.bottomMargin = spaceSm;
        root.addView(avatar, avatarLp);

        TextView name = new TextView(fragment.requireContext());
        name.setTextAppearance(R.style.TextAppearance_NexaChat_TitleLarge);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        name.setText(content.getTitle());
        root.addView(name, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        String identityLine = content.getIdentityLine();
        if (identityLine != null && !identityLine.isBlank()) {
            TextView phone = new TextView(fragment.requireContext());
            phone.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
            phone.setGravity(Gravity.CENTER_HORIZONTAL);
            phone.setText(identityLine);
            LinearLayout.LayoutParams phoneLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            phoneLp.bottomMargin = spaceMd;
            root.addView(phone, phoneLp);
        }

        if (content.showsError()) {
            TextView err = new TextView(fragment.requireContext());
            err.setText(content.getErrorMessageId());
            err.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
            err.setTextColor(MaterialColors.getColor(
                    err, androidx.appcompat.R.attr.colorError));
            err.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            errLp.bottomMargin = spaceSm;
            root.addView(err, errLp);
        }

        if (content.showsAliasEditor()) {
            TextInputLayout aliasLayout = new TextInputLayout(
                    FormDialogs.dialogContext(fragment.requireContext()));
            aliasLayout.setHint(fragment.getString(R.string.contact_alias_label));
            TextInputEditText alias = new TextInputEditText(aliasLayout.getContext());
            alias.setSingleLine(true);
            alias.setImeOptions(EditorInfo.IME_ACTION_DONE);
            alias.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    viewModel.saveAlias();
                    return true;
                }
                return false;
            });
            renderingAlias = true;
            alias.setText(content.getAliasValue());
            renderingAlias = false;
            alias.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    String text = s.toString();
                    if (!renderingAlias && !text.equals(boundAliasValue)) {
                        boundAliasValue = text;
                        viewModel.onAliasChange(text);
                    }
                }
                @Override public void afterTextChanged(Editable s) {}
            });
            aliasInput = alias;
            aliasLayout.addView(alias);
            LinearLayout.LayoutParams aliasLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            aliasLp.bottomMargin = spaceSm;
            root.addView(aliasLayout, aliasLp);

            MaterialButton saveAlias = new MaterialButton(
                    new ContextThemeWrapper(
                            fragment.requireContext(), R.style.ThemeOverlay_NexaChat_Button_Tonal));
            saveAlias.setText(R.string.action_save);
            saveAlias.setOnClickListener(v -> viewModel.saveAlias());
            LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            saveLp.bottomMargin = spaceSm;
            root.addView(saveAlias, saveLp);
        }

        if (!content.isContact()) {
            MaterialButton addFriend = new MaterialButton(fragment.requireContext());
            addFriend.setText(content.isFriendRequested()
                    ? R.string.people_action_request_sent : R.string.people_action_request);
            addFriend.setEnabled(content.isFriendActionEnabled());
            addFriend.setOnClickListener(v -> viewModel.requestSelectedFriend());
            LinearLayout.LayoutParams friendLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            friendLp.bottomMargin = spaceSm;
            root.addView(addFriend, friendLp);

            int friendNoticeRes = content.getFriendNoticeRes();
            if (friendNoticeRes != 0) {
                TextView notice = new TextView(fragment.requireContext());
                notice.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
                notice.setTextColor(MaterialColors.getColor(notice,
                        content.isFriendRequested()
                                ? androidx.appcompat.R.attr.colorPrimary
                                : androidx.appcompat.R.attr.colorError));
                notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                notice.setText(friendNoticeRes);
                LinearLayout.LayoutParams noticeLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                noticeLp.bottomMargin = spaceSm;
                root.addView(notice, noticeLp);
            }
        }

        MaterialButton message = new MaterialButton(
                content.isContact()
                        ? fragment.requireContext()
                        : new ContextThemeWrapper(
                                fragment.requireContext(), R.style.ThemeOverlay_NexaChat_Button_Tonal));
        message.setText(R.string.action_message);
        message.setEnabled(content.isMessageEnabled());
        message.setOnClickListener(v -> viewModel.messageSelected());
        LinearLayout.LayoutParams messageLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        messageLp.bottomMargin = spaceSm;
        root.addView(message, messageLp);

        MaterialButton secondary = new MaterialButton(
                new ContextThemeWrapper(
                        fragment.requireContext(),
                        content.isContact()
                                ? R.style.ThemeOverlay_NexaChat_Button_Destructive
                                : R.style.ThemeOverlay_NexaChat_Button_Tonal));
        secondary.setEnabled(content.isActionEnabled());
        secondary.setText(content.getSecondaryActionTextRes());
        if (content.isContact()) {
            secondary.setOnClickListener(v -> dialogTracker.track(FormDialogs.markDestructive(
                    new MaterialAlertDialogBuilder(fragment.requireContext())
                            .setMessage(R.string.confirm_remove_contact)
                            .setNegativeButton(R.string.action_cancel, null)
                            .setPositiveButton(
                                    R.string.action_remove_contact,
                                    (d, w) -> viewModel.removeSelectedContact())
                            .show())));
        } else {
            secondary.setOnClickListener(v -> viewModel.addDetailContact());
        }
        root.addView(secondary, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        if (content.showsProgress()) {
            CircularProgressIndicator bar = new CircularProgressIndicator(fragment.requireContext());
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            barLp.gravity = Gravity.CENTER_HORIZONTAL;
            barLp.topMargin = spaceSm;
            root.addView(bar, barLp);
        }
    }

    /**
     * Content shared by both screens. Pure state mapping so it is testable
     * without inflating the dialog.
     */
    @Nullable
    static Content contentFor(@NonNull ContactsViewModel.UiState state) {
        UserDto user = state.getDetailUser();
        if (user == null) {
            return null;
        }
        Contact contact = state.getDetailContact();
        String title = contact != null ? contact.getPrimaryLabel() : user.getDisplayName();
        String avatarUrl = contact != null ? contact.getAvatarUrl() : user.getAvatarUrl();
        return new Content(
                user.getId(),
                contact != null,
                title,
                avatarUrl,
                user.getPhone(),
                PersonContactSubtitle.subtitle(user),
                state.getAliasInput(),
                state.isDetailBusy(),
                state.getDetailError(),
                state.isDetailFriendSent(),
                state.getDetailFriendErrorRes());
    }

    static boolean canReuseAliasField(
            @Nullable String boundUserId,
            boolean boundIsContact,
            @Nullable String boundTitle,
            @NonNull Content content,
            boolean hasAliasField) {
        return hasAliasField
                && content.showsAliasEditor()
                && content.getUserId().equals(boundUserId)
                && content.isContact() == boundIsContact
                && Objects.equals(boundTitle, content.getTitle())
                && !content.showsError()
                && !content.isBusy();
    }

    static final class Content {

        private final String userId;
        private final boolean contact;
        private final String title;
        @Nullable private final String avatarUrl;
        private final String phone;
        @Nullable private final String identityLine;
        private final String aliasValue;
        private final boolean busy;
        @Nullable private final ApiError error;
        private final boolean friendRequested;
        private final int friendErrorRes;

        Content(
                String userId,
                boolean contact,
                String title,
                @Nullable String avatarUrl,
                String phone,
                @Nullable String identityLine,
                String aliasValue,
                boolean busy,
                @Nullable ApiError error,
                boolean friendRequested,
                int friendErrorRes) {
            this.userId = userId;
            this.contact = contact;
            this.title = title;
            this.avatarUrl = avatarUrl;
            this.phone = phone;
            this.identityLine = identityLine;
            this.aliasValue = aliasValue;
            this.busy = busy;
            this.error = error;
            this.friendRequested = friendRequested;
            this.friendErrorRes = friendErrorRes;
        }

        String getUserId() {
            return userId;
        }

        boolean isContact() {
            return contact;
        }

        String getTitle() {
            return title;
        }

        @Nullable
        String getAvatarUrl() {
            return avatarUrl;
        }

        String getPhone() {
            return phone;
        }

        @Nullable
        String getIdentityLine() {
            return identityLine;
        }

        String getAliasValue() {
            return aliasValue;
        }

        boolean isBusy() {
            return busy;
        }

        @Nullable
        ApiError getError() {
            return error;
        }

        boolean showsAliasEditor() {
            return contact;
        }

        boolean showsError() {
            return error != null;
        }

        @StringRes
        int getErrorMessageId() {
            return error == null ? 0 : ContactErrorIds.messageId(error);
        }

        @StringRes
        int getSecondaryActionTextRes() {
            return contact ? R.string.action_remove_contact : R.string.action_add_contact;
        }

        boolean isMessageEnabled() {
            return !busy;
        }

        boolean isActionEnabled() {
            return !busy;
        }

        boolean isFriendRequested() {
            return friendRequested;
        }

        boolean isFriendActionEnabled() {
            return !contact && !busy && !friendRequested;
        }

        int getFriendErrorRes() {
            return friendErrorRes;
        }

        int getFriendNoticeRes() {
            if (friendRequested) {
                return R.string.people_done_request;
            }
            return friendErrorRes;
        }

        boolean showsProgress() {
            return busy;
        }
    }
}
