package com.nexachat.feature.label.ui;

import android.app.Dialog;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import androidx.annotation.DimenRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.feature.ui.model.FormDialogs;
import com.nexachat.feature.label.model.ConversationLabel;
import com.nexachat.feature.label.model.LabelColor;
import com.nexachat.feature.label.model.LabelRules;
import com.nexachat.feature.label.model.LabelText;
import com.nexachat.feature.label.viewmodel.LabelUiState;
import com.nexachat.feature.label.viewmodel.LabelViewModel;
/**
 * New/edit label editor. A real {@link DialogFragment} so the form and its
 * typed input survive configuration changes; the raw AlertDialog it replaces
 * was destroyed with the Activity while the parent labels fragment came back.
 */
public final class LabelEditorDialogFragment extends DialogFragment {

    private static final String TAG = "label-editor";
    private static final String ARG_LABEL_ID = "labelId";
    private static final String ARG_LABEL_NAME = "labelName";
    private static final String ARG_LABEL_COLOR = "labelColor";
    private static final String STATE_NAME = "editorName";
    private static final String STATE_COLOR = "editorColor";

    @Nullable private LabelViewModel viewModel;
    @Nullable private String labelId;
    @Nullable private TextInputLayout nameLayout;
    @Nullable private TextInputEditText nameInput;
    @Nullable private ChipGroup colorGroup;
    @Nullable private AlertDialog editorDialog;
    private boolean saveInFlight;

    public static void show(@NonNull Fragment parent, @Nullable ConversationLabel existing) {
        androidx.fragment.app.FragmentManager fm = parent.getChildFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag(TAG) != null) {
            return;
        }
        LabelEditorDialogFragment fragment = new LabelEditorDialogFragment();
        if (existing != null) {
            Bundle args = new Bundle();
            args.putString(ARG_LABEL_ID, existing.getId());
            args.putString(ARG_LABEL_NAME, existing.getName());
            args.putString(ARG_LABEL_COLOR, existing.getColor().name());
            fragment.setArguments(args);
        }
        fragment.show(fm, TAG);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        viewModel = new ViewModelProvider(requireActivity()).get(LabelViewModel.class);
        Bundle args = getArguments();
        labelId = args == null ? null : args.getString(ARG_LABEL_ID);
        String initialName = args == null ? null : args.getString(ARG_LABEL_NAME);
        LabelColor initialColor = args == null
                ? LabelColor.INDIGO : LabelColor.fromId(args.getString(ARG_LABEL_COLOR));
        if (savedInstanceState != null) {
            initialName = savedInstanceState.getString(STATE_NAME, initialName);
            initialColor = LabelColor.fromId(savedInstanceState.getString(STATE_COLOR));
        }

        LinearLayout form = new LinearLayout(requireContext());
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dimenPx(R.dimen.dialog_padding), dimenPx(R.dimen.space_inset),
                dimenPx(R.dimen.dialog_padding), dimenPx(R.dimen.space_sm));

        nameLayout = new TextInputLayout(
                FormDialogs.dialogContext(requireContext()),
                null,
                com.google.android.material.R.attr.textInputStyle);
        nameLayout.setHint(getString(R.string.label_name_hint));
        nameLayout.setCounterEnabled(true);
        nameLayout.setCounterMaxLength(LabelRules.MAX_NAME_CODE_POINTS);

        nameInput = new TextInputEditText(nameLayout.getContext());
        nameInput.setSingleLine(true);
        nameInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        nameInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        nameInput.setContentDescription(getString(R.string.label_name_hint));
        if (initialName != null) {
            nameInput.setText(initialName);
        }
        nameLayout.addView(nameInput);
        LinearLayout.LayoutParams nameLp = matchWrap();
        nameLp.bottomMargin = dimenPx(R.dimen.space_inset);
        form.addView(nameLayout, nameLp);

        colorGroup = new ChipGroup(requireContext());
        colorGroup.setSingleSelection(true);
        colorGroup.setSelectionRequired(true);
        colorGroup.setSingleLine(false);
        colorGroup.setChipSpacingHorizontal(dimenPx(R.dimen.space_sm));
        colorGroup.setChipSpacingVertical(dimenPx(R.dimen.space_sm));
        int onFillColor = androidx.core.content.ContextCompat.getColor(
                requireContext(), R.color.brand_on_fill);
        for (LabelColor color : LabelColor.values()) {
            Chip chip = new Chip(requireContext());
            chip.setId(View.generateViewId());
            chip.setCheckable(true);
            chip.setCheckedIconVisible(true);
            chip.setCheckedIconTint(ColorStateList.valueOf(onFillColor));
            chip.setChipCornerRadius(getResources().getDimension(R.dimen.corner_lg));
            chip.setText(LabelText.colorName(color));
            chip.setTextColor(onFillColor);
            chip.setChipBackgroundColor(ColorStateList.valueOf(color.getBackgroundColor()));
            chip.setMinHeight(dimenPx(R.dimen.row_min_height_dialog));
            chip.setTag(color);
            colorGroup.addView(chip, wrapWrap());
            if (color == initialColor) {
                chip.setChecked(true);
            }
        }
        form.addView(colorGroup, matchWrap());

        AlertDialog editor = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(labelId == null ? R.string.label_create_title : R.string.label_edit_title)
                .setView(FormDialogs.scrollableBody(form))
                .setPositiveButton(R.string.label_save, null)
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        editorDialog = editor;
        editor.setOnShowListener(ignored -> {
            FormDialogs.resizeAboveIme(editor);
            android.widget.Button positive = editor.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setOnClickListener(v -> submit());
            if (nameInput != null) {
                nameInput.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_DONE) {
                        positive.performClick();
                        return true;
                    }
                    return false;
                });
            }
        });
        return editor;
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (nameInput != null && nameInput.getText() != null) {
            outState.putString(STATE_NAME, nameInput.getText().toString());
        }
        LabelColor checked = checkedColor();
        if (checked != null) {
            outState.putString(STATE_COLOR, checked.name());
        }
    }

    @Nullable
    private LabelColor checkedColor() {
        if (colorGroup == null) {
            return null;
        }
        int checkedId = colorGroup.getCheckedChipId();
        View checked = checkedId == View.NO_ID ? null : colorGroup.findViewById(checkedId);
        return checked != null && checked.getTag() instanceof LabelColor value ? value : null;
    }

    private void submit() {
        if (viewModel == null || nameInput == null || nameLayout == null || saveInFlight) {
            return;
        }
        LabelColor color = checkedColor();
        if (color == null) {
            color = LabelColor.INDIGO;
        }
        String value = LabelRules.normalizeName(
                nameInput.getText() == null ? "" : nameInput.getText().toString());
        if (!LabelRules.isValidName(value)) {
            nameLayout.setError(getString(R.string.label_error_validation));
            return;
        }
        nameLayout.setError(null);
        saveInFlight = true;
        setSaveButtonEnabled(false);
        LabelUiState.Error rejection = labelId == null
                ? viewModel.createLabel(value, color, this::onSaveOutcome)
                : viewModel.updateLabel(labelId, value, color, this::onSaveOutcome);
        if (rejection != LabelUiState.Error.NONE) {
            saveInFlight = false;
            setSaveButtonEnabled(true);
            nameLayout.setError(getString(LabelText.errorMessage(rejection)));
        }
    }

    private void onSaveOutcome(LabelUiState.Error outcome) {
        saveInFlight = false;
        if (!isAdded() || nameLayout == null) {
            return;
        }
        Dialog dialog = getDialog();
        if (dialog == null || !dialog.isShowing()) {
            return;
        }
        if (outcome == LabelUiState.Error.NONE) {
            dismissAllowingStateLoss();
            return;
        }
        // Async failure rolled back the optimistic row: keep the editor and typed name.
        nameLayout.setError(getString(LabelText.errorMessage(outcome)));
        setSaveButtonEnabled(true);
    }

    private void setSaveButtonEnabled(boolean enabled) {
        AlertDialog alert = editorDialog != null ? editorDialog
                : getDialog() instanceof AlertDialog found ? found : null;
        if (alert != null && alert.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
            alert.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(enabled);
        }
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        super.onDismiss(dialog);
        if (editorDialog == dialog) {
            editorDialog = null;
            saveInFlight = false;
        }
    }

    @Override
    public void onDestroyView() {
        editorDialog = null;
        saveInFlight = false;
        nameLayout = null;
        nameInput = null;
        colorGroup = null;
        super.onDestroyView();
    }

    private int dimenPx(@DimenRes int dimenRes) {
        return getResources().getDimensionPixelSize(dimenRes);
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
