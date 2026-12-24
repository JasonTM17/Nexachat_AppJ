package com.nexachat.feature.contacts.ui;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.ScrollView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.Contact;
import com.nexachat.databinding.DialogContactAliasBinding;
import com.nexachat.feature.ui.model.FormDialogs;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;

/**
 * Small modal form for setting or clearing the owner's private contact alias.
 * Shared by the People/profile surfaces; it never dismisses on a failed save
 * so the typed alias stays intact and the error is announced inline.
 */
public final class ContactAliasDialog {

    public interface OnSaved {
        void onSaved(@NonNull Contact contact);
    }

    private ContactAliasDialog() {
    }

    /**
     * Shows the alias form for an existing contact.
     *
     * @param currentAlias saved alias to prefill, or null when none is set
     * @return the shown dialog so the host can dismiss it on view teardown
     */
    @Nullable
    public static AlertDialog show(
            @NonNull Fragment host,
            @NonNull ContactsRepository contactsRepository,
            @NonNull String userId,
            @Nullable String currentAlias,
            @Nullable OnSaved onSaved) {
        if (!host.isAdded() || userId.isBlank()) {
            return null;
        }
        Context themed = FormDialogs.dialogContext(host.requireContext());
        DialogContactAliasBinding ui = DialogContactAliasBinding.inflate(
                LayoutInflater.from(themed));
        String initialValue = normalize(currentAlias);
        ui.aliasDialogInput.setText(initialValue == null ? "" : initialValue);
        ui.aliasDialogInput.setSelection(ui.aliasDialogInput.getText() == null
                ? 0 : ui.aliasDialogInput.getText().length());

        ScrollView scroll = new ScrollView(host.requireContext());
        scroll.setFillViewport(true);
        scroll.addView(ui.getRoot(), new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(initialValue == null ? R.string.contact_alias_set : R.string.contact_alias_edit)
                .setView(scroll)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_save, null)
                .create();
        CompositeDisposable disposables = new CompositeDisposable();
        final boolean[] saving = {false};

        Runnable syncPositive = () -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (save == null || saving[0]) {
                return;
            }
            String next = normalize(textOf(ui));
            boolean canSave = !Objects.equals(next, initialValue);
            save.setEnabled(canSave);
            save.setAlpha(canSave ? 1f : 0.45f);
        };

        ui.aliasDialogInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                ui.aliasDialogStatus.setVisibility(View.GONE);
                syncPositive.run();
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        ui.aliasDialogInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                if (save != null && save.isEnabled()) {
                    save.performClick();
                }
                return true;
            }
            return false;
        });

        dialog.setOnShowListener(ignored -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (save == null) {
                return;
            }
            save.setOnClickListener(v -> {
                if (saving[0]) {
                    return;
                }
                String requested = normalize(textOf(ui));
                if (Objects.equals(requested, initialValue)) {
                    return;
                }
                saving[0] = true;
                save.setText(R.string.contact_alias_saving);
                save.setEnabled(false);
                save.setAlpha(0.45f);
                if (cancel != null) {
                    cancel.setEnabled(false);
                }
                ui.aliasDialogStatus.setVisibility(View.GONE);
                disposables.add(contactsRepository.setAlias(userId, requested)
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(result -> {
                            saving[0] = false;
                            if (result instanceof Result.Success<?> success
                                    && success.getValue() instanceof Contact updated) {
                                boolean showing = dialog.isShowing();
                                if (showing) {
                                    dialog.dismiss();
                                }
                                if (onSaved != null) {
                                    onSaved.onSaved(updated);
                                }
                                return;
                            }
                            ApiError error = result instanceof Result.Failure<?> failure
                                    ? failure.getError() : null;
                            finishWithError(ui, dialog, save, cancel, errorMessageRes(error),
                                    syncPositive);
                        }, error -> {
                            saving[0] = false;
                            finishWithError(ui, dialog, save, cancel, R.string.error_network,
                                    syncPositive);
                        }));
            });
            syncPositive.run();
        });
        dialog.setOnDismissListener(ignored -> disposables.clear());
        dialog.show();
        FormDialogs.resizeAboveIme(dialog);
        FormDialogs.fitScrollableContent(dialog, scroll);
        ui.aliasDialogInput.requestFocus();
        ui.aliasDialogInput.post(() -> {
            if (!dialog.isShowing()) {
                return;
            }
            InputMethodManager imm = (InputMethodManager) ui.getRoot().getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(ui.aliasDialogInput, InputMethodManager.SHOW_IMPLICIT);
            }
        });
        return dialog;
    }

    private static void finishWithError(
            @NonNull DialogContactAliasBinding ui,
            @NonNull AlertDialog dialog,
            @NonNull Button save,
            @Nullable Button cancel,
            @StringRes int messageRes,
            @NonNull Runnable syncPositive) {
        if (!dialog.isShowing()) {
            return;
        }
        save.setText(R.string.action_save);
        if (cancel != null) {
            cancel.setEnabled(true);
        }
        ui.aliasDialogStatus.setText(messageRes);
        ui.aliasDialogStatus.setTextColor(MaterialColors.getColor(
                ui.aliasDialogStatus, androidx.appcompat.R.attr.colorError));
        ui.aliasDialogStatus.setVisibility(View.VISIBLE);
        syncPositive.run();
    }

    @StringRes
    private static int errorMessageRes(@Nullable ApiError error) {
        if (error instanceof ApiError.RateLimited) {
            return R.string.error_rate_limited;
        }
        if (error instanceof ApiError.Network) {
            return R.string.error_network;
        }
        return R.string.error_generic;
    }

    @Nullable
    private static String textOf(@NonNull DialogContactAliasBinding ui) {
        Editable text = ui.aliasDialogInput.getText();
        return text == null ? null : text.toString();
    }

    @Nullable
    private static String normalize(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
