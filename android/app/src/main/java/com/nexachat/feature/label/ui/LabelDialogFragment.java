package com.nexachat.feature.label.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.DimenRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.Observer;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.feature.ui.model.FormDialogs;
import com.nexachat.feature.label.model.ConversationLabel;
import com.nexachat.feature.label.model.LabelRules;
import com.nexachat.feature.label.model.LabelText;
import com.nexachat.feature.label.viewmodel.LabelUiState;
import com.nexachat.feature.label.viewmodel.LabelViewModel;
/** Label manager and conversation assignment dialog. */
public final class LabelDialogFragment extends DialogFragment {
    private static final String ARG_CONVERSATION_ID = "conversationId";
    private static final String STATE_MANAGE_MODE = "state_manage_mode";
    private static final String STATE_RENDERED_ERROR_VERSION = "state_rendered_error_version";

    private LabelViewModel viewModel;
    @Nullable private String conversationId;
    private boolean manageMode;
    private LinearLayout content;
    private LinearLayout rows;
    private TextView status;
    private ProgressBar progress;
    private Button retryButton;
    private Button modeButton;
    private Button createButton;
    @Nullable private androidx.appcompat.app.AlertDialog deleteConfirmDialog;
    private long renderedErrorVersion = -1;
    private Observer<LabelUiState> uiStateObserver;
    private boolean uiStateObserverRegistered;
    @VisibleForTesting private int renderPassCountForTests;
    private final java.util.Map<String, LinearLayout> assignmentRowsByLabel =
            new java.util.LinkedHashMap<>();
    @Nullable private LinearLayout assignmentRowsOwner;
    private boolean bindingAssignmentRows;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (uiStateObserver == null) {
            uiStateObserver = this::render;
        }
    }

    @VisibleForTesting
    public final Observer<LabelUiState> uiStateObserverForTests() {
        return uiStateObserver;
    }

    @VisibleForTesting
    public int renderInvocationCountForTests() {
        return renderPassCountForTests;
    }

    @NonNull
    public static LabelDialogFragment create(@Nullable String conversationId) {
        LabelDialogFragment fragment = new LabelDialogFragment();
        Bundle args = new Bundle();
        if (conversationId != null) args.putString(ARG_CONVERSATION_ID, conversationId);
        fragment.setArguments(args);
        return fragment;
    }

    public static void show(@NonNull FragmentActivity activity, @Nullable String conversationId) {
        androidx.fragment.app.FragmentManager fm = activity.getSupportFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag("conversation-labels") != null) {
            return;
        }
        create(conversationId).show(fm, "conversation-labels");
    }

    @VisibleForTesting
    public void restoreDialogState(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            manageMode = savedInstanceState.getBoolean(STATE_MANAGE_MODE, conversationId == null);
            renderedErrorVersion = savedInstanceState.getLong(STATE_RENDERED_ERROR_VERSION, -1L);
        } else {
            manageMode = conversationId == null;
            renderedErrorVersion = -1L;
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_MANAGE_MODE, manageMode);
        outState.putLong(STATE_RENDERED_ERROR_VERSION, renderedErrorVersion);
    }

    @NonNull
    @Override
    public android.app.Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        detachUiStateObserver();
        discardDialogContent();
        conversationId = getArguments() == null
                ? null : getArguments().getString(ARG_CONVERSATION_ID);
        restoreDialogState(savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(LabelViewModel.class);
        viewModel.load();
        // The ViewModel is activity-scoped: labels loaded once stay stale for
        // the whole activity lifetime. Reopening the dialog must refetch so
        // labels created elsewhere (or by a prior REST call) appear.
        viewModel.reloadLabels();
        if (conversationId != null) viewModel.loadAssignment(conversationId);

        content = new LinearLayout(requireContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dimenPx(R.dimen.dialog_padding), dimenPx(R.dimen.space_xs), dimenPx(R.dimen.dialog_padding), dimenPx(R.dimen.space_xs));

        status = new TextView(requireContext());
        status.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
        status.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusLp = matchWrap();
        statusLp.bottomMargin = dimenPx(R.dimen.space_sm);
        content.addView(status, statusLp);

        retryButton = new MaterialButton(
                requireContext(),
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        retryButton.setText(R.string.label_retry);
        retryButton.setMinHeight(dimenPx(R.dimen.row_min_height_dialog));
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(v -> viewModel.reloadLabels());
        LinearLayout.LayoutParams retryLp = matchWrap();
        retryLp.bottomMargin = dimenPx(R.dimen.space_sm);
        content.addView(retryButton, retryLp);

        progress = new ProgressBar(requireContext());
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(dimenPx(R.dimen.progress_indicator_size), dimenPx(R.dimen.progress_indicator_size));
        progressLp.gravity = Gravity.CENTER_HORIZONTAL;
        progressLp.bottomMargin = dimenPx(R.dimen.space_sm);
        content.addView(progress, progressLp);

        ScrollView scroll = new ScrollView(requireContext());
        scroll.setFillViewport(false);
        rows = new LinearLayout(requireContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actionsRow = new LinearLayout(requireContext());
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setBaselineAligned(false);
        LinearLayout.LayoutParams actionsLp = matchWrap();
        actionsLp.topMargin = dimenPx(R.dimen.space_sm);

        int actionMinHeight = dimenPx(R.dimen.min_touch_target);
        modeButton = new MaterialButton(
                requireContext(),
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        modeButton.setMinHeight(actionMinHeight);
        modeButton.setOnClickListener(v -> {
            manageMode = !manageMode;
            render(viewModel.getUiState().getValue());
        });
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actionsRow.addView(modeButton, modeLp);

        createButton = new MaterialButton(requireContext());
        createButton.setText(R.string.label_create);
        createButton.setMinHeight(actionMinHeight);
        createButton.setOnClickListener(v -> openEditor(null));
        LinearLayout.LayoutParams createLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        createLp.setMarginStart(dimenPx(R.dimen.space_sm));
        actionsRow.addView(createButton, createLp);
        content.addView(actionsRow, actionsLp);

        int title = manageMode ? R.string.label_manage_title : R.string.label_assign_title;
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setView(content)
                .setNegativeButton(R.string.label_done, null)
                .create();
        return dialog;
    }

    @Override
    public void onStart() {
        super.onStart();
        bindUiStateObserverIfNeeded();
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        releaseDialogBinding();
        super.onDismiss(dialog);
    }

    @VisibleForTesting
    public void releaseDialogBindingForTests() {
        releaseDialogBinding();
    }

    @VisibleForTesting
    public void bindUiStateObserverIfNeeded() {
        if (viewModel == null || uiStateObserverRegistered) return;
        if (uiStateObserver == null) {
            uiStateObserver = this::render;
        }
        viewModel.getUiState().observe(this, uiStateObserver);
        uiStateObserverRegistered = true;
    }

    @VisibleForTesting
    public void detachUiStateObserver() {
        if (viewModel == null || !uiStateObserverRegistered) return;
        viewModel.getUiState().removeObserver(uiStateObserver);
        uiStateObserverRegistered = false;
    }

    private void releaseDialogBinding() {
        detachUiStateObserver();
        discardDialogContent();
    }

    private void discardDialogContent() {
        if (deleteConfirmDialog != null) {
            deleteConfirmDialog.dismiss();
            deleteConfirmDialog = null;
        }
        content = null;
        rows = null;
        status = null;
        progress = null;
        retryButton = null;
        modeButton = null;
        createButton = null;
    }

    private void render(@Nullable LabelUiState state) {
        if (state == null || content == null || !isAdded()) return;
        renderPassCountForTests++;
        android.app.Dialog dialog = getDialog();
        if (dialog instanceof androidx.appcompat.app.AlertDialog alert) {
            alert.setTitle(manageMode ? R.string.label_manage_title : R.string.label_assign_title);
        }
        progress.setVisibility(state.isLabelsLoading() || state.isAssignmentLoading()
                ? View.VISIBLE : View.GONE);
        retryButton.setVisibility(state.getError() != LabelUiState.Error.NONE
                && !state.isLabelsLoaded() ? View.VISIBLE : View.GONE);
        boolean showMode = conversationId != null;
        boolean showCreate = manageMode;
        modeButton.setVisibility(showMode ? View.VISIBLE : View.GONE);
        modeButton.setText(manageMode ? R.string.label_back_to_assignment : R.string.label_manage);
        modeButton.setEnabled(!state.isLabelsMutating() && !state.isAssignmentSaving());
        createButton.setVisibility(showCreate ? View.VISIBLE : View.GONE);
        createButton.setEnabled(state.isLabelsLoaded() && !state.isLabelsLoading()
                && !state.isLabelsMutating() && !state.isAssignmentSaving());
        if (createButton.getLayoutParams() instanceof LinearLayout.LayoutParams createLp) {
            createLp.setMarginStart(showMode && showCreate ? dimenPx(R.dimen.space_sm) : 0);
        }
        if (modeButton.getParent() instanceof View actionsRow) {
            actionsRow.setVisibility(showMode || showCreate ? View.VISIBLE : View.GONE);
        }
        if (rows != assignmentRowsOwner) {
            assignmentRowsByLabel.clear();
            assignmentRowsOwner = rows;
        }

        if (state.getError() != LabelUiState.Error.NONE) {
            status.setText(LabelText.errorMessage(state.getError()));
            status.setTextColor(resolveThemeColor(requireContext(),
                    androidx.appcompat.R.attr.colorError));
            status.setVisibility(View.VISIBLE);
        } else if (state.isLabelsLoaded() && state.getLabels().isEmpty()) {
            status.setText(manageMode ? R.string.label_empty_manage : R.string.label_empty_assignment);
            status.setTextColor(resolveThemeColor(requireContext(),
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
            status.setVisibility(View.VISIBLE);
        } else {
            status.setVisibility(View.GONE);
        }

        if (manageMode) renderManageRows(state);
        else renderAssignmentRows(state);

        if (state.getErrorVersion() != renderedErrorVersion
                && state.getError() != LabelUiState.Error.NONE) {
            renderedErrorVersion = state.getErrorVersion();
            status.announceForAccessibility(status.getText());
        }
    }

    private void renderManageRows(@NonNull LabelUiState state) {
        rows.removeAllViews();
        assignmentRowsByLabel.clear();
        for (ConversationLabel label : state.getLabels()) {
            LinearLayout row = new LinearLayout(requireContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dimenPx(R.dimen.row_min_height_dialog));

            View dot = new View(requireContext());
            int dotSize = dimenPx(R.dimen.metadata_icon_size);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
            dotLp.setMarginStart(dimenPx(R.dimen.space_xs));
            dotLp.setMarginEnd(dimenPx(R.dimen.space_inset));
            dot.setBackground(roundColor(label.getColor().getBackgroundColor()));
            row.addView(dot, dotLp);

            TextView labelName = new TextView(requireContext());
            labelName.setText(label.getName());
            labelName.setTextAppearance(R.style.TextAppearance_NexaChat_BodyLarge);
            labelName.setTextColor(resolveThemeColor(requireContext(),
                    com.google.android.material.R.attr.colorOnSurface));
            labelName.setGravity(Gravity.CENTER_VERTICAL);
            labelName.setContentDescription(getString(R.string.label_chip_description, label.getName()));
            row.addView(labelName, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            boolean enabled = !label.isPending() && !state.isLabelsMutating()
                    && !state.isAssignmentSaving();
            MaterialButton edit = iconButton(
                    R.drawable.ic_edit,
                    getString(R.string.label_edit_description, label.getName()));
            edit.setEnabled(enabled);
            edit.setOnClickListener(v -> openEditor(label));
            row.addView(edit, wrapWrap());

            MaterialButton delete = iconButton(
                    R.drawable.ic_delete,
                    getString(R.string.label_delete_description, label.getName()));
            delete.setEnabled(enabled);
            delete.setOnClickListener(v -> confirmDelete(label));
            row.addView(delete, wrapWrap());
            LinearLayout.LayoutParams rowLp = matchWrap();
            rowLp.bottomMargin = dimenPx(R.dimen.label_row_gap);
            rows.addView(row, rowLp);
        }
    }

    private MaterialButton iconButton(int iconRes, @NonNull CharSequence contentDescription) {
        MaterialButton button = new MaterialButton(
                requireContext(),
                null,
                com.google.android.material.R.attr.materialIconButtonStyle);
        button.setIconResource(iconRes);
        button.setIconTint(ColorStateList.valueOf(resolveThemeColor(requireContext(),
                com.google.android.material.R.attr.colorOnSurfaceVariant)));
        button.setMinWidth(dimenPx(R.dimen.min_touch_target));
        button.setMinimumWidth(dimenPx(R.dimen.min_touch_target));
        button.setMinHeight(dimenPx(R.dimen.min_touch_target));
        button.setMinimumHeight(dimenPx(R.dimen.min_touch_target));
        button.setContentDescription(contentDescription);
        return button;
    }

    public void renderAssignmentRows(@NonNull LabelUiState state) {
        if (rows != assignmentRowsOwner) {
            assignmentRowsByLabel.clear();
            assignmentRowsOwner = rows;
        }
        boolean enabled = !state.isAssignmentLoading() && !state.isAssignmentSaving()
                && !state.isLabelsMutating();
        java.util.Set<String> currentIds = new java.util.HashSet<>();
        for (ConversationLabel label : state.getLabels()) {
            currentIds.add(label.getId());
        }
        for (String knownId : new java.util.ArrayList<>(assignmentRowsByLabel.keySet())) {
            if (!currentIds.contains(knownId)) {
                LinearLayout removed = assignmentRowsByLabel.remove(knownId);
                if (removed != null) {
                    rows.removeView(removed);
                }
            }
        }

        bindingAssignmentRows = true;
        try {
            for (int index = 0; index < state.getLabels().size(); index++) {
                ConversationLabel label = state.getLabels().get(index);
                LinearLayout row = assignmentRowsByLabel.get(label.getId());
                if (row == null) {
                    row = new LinearLayout(requireContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setMinimumHeight(dimenPx(R.dimen.row_min_height_dialog));

                    CheckBox checkBox = new CheckBox(requireContext());
                    checkBox.setMinHeight(dimenPx(R.dimen.row_min_height_dialog));
                    checkBox.setOnCheckedChangeListener((button, checked) -> {
                        if (!bindingAssignmentRows && conversationId != null) {
                            viewModel.toggleAssignment(conversationId, label.getId(), checked);
                        }
                    });
                    row.addView(checkBox, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    assignmentRowsByLabel.put(label.getId(), row);
                    rows.addView(row, Math.min(index, rows.getChildCount()), matchWrap());
                } else if (rows.indexOfChild(row) != index) {
                    rows.removeView(row);
                    rows.addView(row, Math.min(index, rows.getChildCount()));
                }
                View child = row.getChildAt(0);
                if (!(child instanceof CheckBox checkBox)) {
                    continue;
                }
                checkBox.setText(label.getName());
                checkBox.setButtonTintList(
                        ColorStateList.valueOf(label.getColor().getBackgroundColor()));
                checkBox.setChecked(state.getAssignmentIds().contains(label.getId()));
                checkBox.setEnabled(enabled && !label.isPending());
                checkBox.setContentDescription(
                        getString(R.string.label_assign_checkbox, label.getName()));
            }
        } finally {
            bindingAssignmentRows = false;
        }
    }

    private void openEditor(@Nullable ConversationLabel existing) {
        LabelUiState state = viewModel.getUiState().getValue();
        if (existing == null && state != null && state.getLabels().size() >= LabelRules.MAX_LABELS) {
            status.setTextColor(resolveThemeColor(requireContext(),
                    androidx.appcompat.R.attr.colorError));
            status.setText(R.string.label_error_label_limit);
            status.setVisibility(View.VISIBLE);
            status.announceForAccessibility(status.getText());
            return;
        }
        // A real DialogFragment so the editor and its typed input survive
        // configuration changes — a raw AlertDialog died with the Activity.
        LabelEditorDialogFragment.show(this, existing);
    }

    private void confirmDelete(@NonNull ConversationLabel label) {
        if (deleteConfirmDialog != null) {
            deleteConfirmDialog.dismiss();
        }
        androidx.appcompat.app.AlertDialog confirm = FormDialogs.markDestructive(
                new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.label_delete_title)
                .setMessage(getString(R.string.label_delete_message, label.getName()))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete,
                        (dialog, which) -> viewModel.deleteLabel(label.getId()))
                .show());
        deleteConfirmDialog = confirm;
        confirm.setOnDismissListener(d -> {
            if (deleteConfirmDialog == confirm) {
                deleteConfirmDialog = null;
            }
        });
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

    private static GradientDrawable roundColor(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(1000f);
        return drawable;
    }

    private static int resolveThemeColor(@NonNull Context context, int attr) {
        android.util.TypedValue value = new android.util.TypedValue();
        if (!context.getTheme().resolveAttribute(attr, value, true)) return Color.GRAY;
        if (value.resourceId != 0) {
            return androidx.core.content.ContextCompat.getColor(context, value.resourceId);
        }
        return value.data;
    }
}
