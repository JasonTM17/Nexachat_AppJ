package com.nexachat.feature.chat.model;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.Observer;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.databinding.ItemGlossaryTermBinding;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.network.dto.TranslationGlossaryDto;
import com.nexachat.core.ui.components.SwitchRowAccessibility;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** View-lifetime translation controls, picker and glossary with dialog-scoped subscriptions. */
public final class ChatTranslationDialogs {
    private final Context context;
    private final ChatViewModel viewModel;
    private final ViewDialogTracker dialogTracker;
    private final Runnable showError;

    public ChatTranslationDialogs(Context context, ChatViewModel viewModel,
            ViewDialogTracker dialogTracker, Runnable showError) {
        this.context = context;
        this.viewModel = viewModel;
        this.dialogTracker = dialogTracker;
        this.showError = showError;
    }

    @NonNull
    public Observer<ChatViewModel.TranslatePrefsState> bind(
            @NonNull View content, LifecycleOwner owner) {
        MaterialSwitch autoSwitch =
                content.findViewById(R.id.autoTranslateSwitch);
        TextView translateStatus = content.findViewById(R.id.translateStatus);
        TextView langValue = content.findViewById(R.id.translateLangValue);
        View autoRow = content.findViewById(R.id.autoTranslateRow);
        View langRow = content.findViewById(R.id.translateLangRow);
        View glossaryRow = content.findViewById(R.id.glossaryRow);

        Observer<ChatViewModel.TranslatePrefsState> observer = state -> {
            autoSwitch.setOnCheckedChangeListener(null);
            autoSwitch.setChecked(state.getAutoTranslate());
            autoSwitch.setEnabled(!state.isBusy());
            SwitchRowAccessibility.describe(autoRow, R.string.translate_auto_title,
                    state.getAutoTranslate());
            langRow.setEnabled(!state.isBusy());
            String langName;
            if (state.getTargetLang() != null) {
                int res = TranslationLanguages.nameRes(state.getTargetLang());
                langName = res == 0 ? state.getTargetLang() : context.getString(res);
            } else {
                int res = TranslationLanguages.nameRes(viewModel.effectiveTargetLang());
                langName = context.getString(R.string.translate_target_default,
                        res == 0 ? viewModel.effectiveTargetLang() : context.getString(res));
            }
            langValue.setText(langName);
            translateStatus.setVisibility(state.getError() == null ? View.GONE : View.VISIBLE);
            if (state.getError() != null) {
                translateStatus.setText(ChatErrorText.messageId(state.getError()));
            }
            autoSwitch.setOnCheckedChangeListener((button, checked) -> {
                viewModel.setAutoTranslate(checked);
            });
        };
        viewModel.getTranslatePrefsState().observe(owner, observer);
        autoRow.setOnClickListener(v -> {
            if (autoSwitch.isEnabled()) viewModel.setAutoTranslate(!autoSwitch.isChecked());
        });
        langRow.setOnClickListener(v -> showTranslateLanguagePicker());
        glossaryRow.setOnClickListener(v -> showGlossaryEditor());
        return observer;
    }

    /** Searchable target-language picker backed by the supported catalog. */
    private void showTranslateLanguagePicker() {
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_language_picker, null);
        EditText search = content.findViewById(R.id.languageSearchInput);
        ListView list = content.findViewById(R.id.languageList);
        List<LanguageRow> rows = new ArrayList<>();
        rows.add(new LanguageRow(null, context.getString(R.string.translate_target_default_plain)));
        for (TranslationLanguages.Entry entry : TranslationLanguages.SUPPORTED) {
            rows.add(new LanguageRow(entry.code(), context.getString(entry.nameRes())));
        }
        ArrayAdapter<LanguageRow> items = new ArrayAdapter<>(
                context, R.layout.item_chat_language, rows);
        list.setAdapter(items);
        AlertDialog picker = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.translate_target_language_title)
                .setView(content)
                .setNegativeButton(R.string.action_close, null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            LanguageRow row = items.getItem(position);
            if (row != null) {
                viewModel.setTranslateTargetLang(row.code());
            }
            picker.dismiss();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {
                items.getFilter().filter(s);
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        search.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_SEARCH) {
                return false;
            }
            InputMethodManager imm = (InputMethodManager) context.getSystemService(
                    Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
            }
            search.clearFocus();
            return true;
        });
        dialogTracker.track(picker);
        picker.show();
    }

    /**
     * Picker row that carries the language code, so a tap resolves by code instead of by the
     * localized display name — two entries sharing a name in one locale would otherwise both
     * map to the first entry's code. {@code code} is null for the "device default" row.
     */
    private record LanguageRow(@Nullable String code, @NonNull String label) {
        @NonNull
        @Override
        public String toString() {
            return label;
        }
    }

    /** Reopens the glossary editor after rotation when a draft was still open. */
    public void restoreOpenGlossaryEditor() {
        if (!viewModel.isGlossaryEditorOpen()) {
            return;
        }
        showGlossaryEditor();
    }

    private void persistGlossaryDraft(@NonNull List<ItemGlossaryTermBinding> rows) {
        List<GlossaryEditorDraft.Row> snapshot = new ArrayList<>(rows.size());
        for (ItemGlossaryTermBinding row : rows) {
            EditText termField = row.glossaryTermInput;
            EditText replacementField = row.glossaryReplacementInput;
            snapshot.add(new GlossaryEditorDraft.Row(
                    textOf(termField), textOf(replacementField)));
        }
        viewModel.setGlossaryEditorDraft(new GlossaryEditorDraft(snapshot).encode());
    }

    @NonNull
    private static String textOf(@NonNull EditText field) {
        return field.getText() == null ? "" : field.getText().toString();
    }

    private static boolean hasTerm(@NonNull List<ItemGlossaryTermBinding> rows, @Nullable String term) {
        String needle = term == null ? "" : term.trim();
        if (needle.isEmpty()) {
            return true;
        }
        for (ItemGlossaryTermBinding row : rows) {
            EditText termField = row.glossaryTermInput;
            if (textOf(termField).trim().equalsIgnoreCase(needle)) {
                return true;
            }
        }
        return false;
    }

    /** Glossary editor: add/remove term rows with client-side validation. */
    private void showGlossaryEditor() {
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_translation_glossary, null);
        LinearLayout termList = content.findViewById(R.id.glossaryTermList);
        View empty = content.findViewById(R.id.glossaryEmpty);
        View addButton = content.findViewById(R.id.glossaryAddButton);
        List<ItemGlossaryTermBinding> rows = new ArrayList<>();

        GlossaryEditorDraft restored = viewModel.isGlossaryEditorOpen()
                ? GlossaryEditorDraft.decode(viewModel.glossaryEditorDraft()) : null;
        boolean restoring = restored != null;
        boolean loadedOnRestore = restoring && viewModel.isGlossaryEditorLoaded();

        Runnable refreshEmpty = () -> empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        Consumer<TranslationGlossaryDto.Term> addRow = term -> {
            ItemGlossaryTermBinding row = ItemGlossaryTermBinding.inflate(
                    LayoutInflater.from(context), termList, false);
            EditText termInput = row.glossaryTermInput;
            EditText replacementInput = row.glossaryReplacementInput;
            if (term != null) {
                if (term.getTerm() != null) termInput.setText(term.getTerm());
                if (term.getReplacement() != null) replacementInput.setText(term.getReplacement());
            }
            TextWatcher persist = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
                @Override public void afterTextChanged(Editable s) {
                    persistGlossaryDraft(rows);
                }
            };
            termInput.addTextChangedListener(persist);
            replacementInput.addTextChangedListener(persist);
            row.glossaryRemoveButton.setOnClickListener(v -> {
                termList.removeView(row.getRoot());
                rows.remove(row);
                refreshEmpty.run();
                persistGlossaryDraft(rows);
            });
            termList.addView(row.getRoot());
            rows.add(row);
            refreshEmpty.run();
        };
        addButton.setOnClickListener(v -> {
            addRow.accept(null);
            persistGlossaryDraft(rows);
        });
        if (restoring) {
            for (GlossaryEditorDraft.Row row : restored.rows) {
                addRow.accept(new TranslationGlossaryDto.Term(
                        row.term, row.replacement.isEmpty() ? null : row.replacement));
            }
            refreshEmpty.run();
        } else {
            viewModel.beginGlossaryEditor(new GlossaryEditorDraft(List.of()).encode());
        }

        AlertDialog editor = dialogTracker.track(new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.translate_glossary_title)
                .setView(content)
                .setPositiveButton(R.string.action_save, null)
                .setNegativeButton(R.string.action_close,
                        (dialog, which) -> viewModel.closeGlossaryEditor())
                .create());
        editor.setOnCancelListener(dialog -> viewModel.closeGlossaryEditor());
        CompositeDisposable glossarySubs = new CompositeDisposable();
        boolean[] glossaryLoaded = new boolean[] { loadedOnRestore };
        boolean[] glossarySaving = new boolean[] { false };
        editor.setOnDismissListener(ignored -> glossarySubs.dispose());
        editor.setOnShowListener(ignored -> {
            Button positive = editor.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setEnabled(glossaryLoaded[0] && !glossarySaving[0]);
            positive.setOnClickListener(v -> {
                if (!glossaryLoaded[0] || glossarySaving[0]) {
                    return;
                }
                List<TranslationGlossaryDto.Term> terms =
                        new ArrayList<>();
                for (ItemGlossaryTermBinding row : rows) {
                    EditText termField = row.glossaryTermInput;
                    String term = termField.getText().toString().trim();
                    String replacement = row.glossaryReplacementInput.getText().toString().trim();
                    if (term.isEmpty()) {
                        if (!replacement.isEmpty()) {
                            termField.setError(context.getString(R.string.translate_glossary_term_hint));
                            return;
                        }
                        continue;
                    }
                    termField.setError(null);
                    terms.add(new TranslationGlossaryDto.Term(
                            term, replacement.isEmpty() ? null : replacement));
                }
                glossarySaving[0] = true;
                positive.setEnabled(false);
                glossarySubs.add(viewModel.saveGlossary(terms)
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(result -> {
                            glossarySaving[0] = false;
                            if (result instanceof Result.Success<?>) {
                                viewModel.closeGlossaryEditor();
                                editor.dismiss();
                            } else {
                                positive.setEnabled(glossaryLoaded[0]);
                                showGlossaryError(editor);
                            }
                        }, error -> {
                            glossarySaving[0] = false;
                            positive.setEnabled(glossaryLoaded[0]);
                            showGlossaryError(editor);
                        }));
            });
        });
        editor.show();
        if (loadedOnRestore) {
            return;
        }
        glossarySubs.add(viewModel.loadGlossary()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Success<?> success) {
                        glossaryLoaded[0] = true;
                        TranslationGlossaryDto dto =
                                (TranslationGlossaryDto) success.getValue();
                        if (dto.getTerms() != null) {
                            for (TranslationGlossaryDto.Term term
                                    : dto.getTerms()) {
                                if (restoring && hasTerm(rows, term.getTerm())) {
                                    continue;
                                }
                                addRow.accept(term);
                            }
                        }
                        persistGlossaryDraft(rows);
                        viewModel.markGlossaryEditorLoaded();
                        Button positive = editor.getButton(AlertDialog.BUTTON_POSITIVE);
                        if (positive != null && !glossarySaving[0]) {
                            positive.setEnabled(true);
                        }
                    } else {
                        showGlossaryError(editor);
                    }
                    refreshEmpty.run();
                }, ignored -> {
                    showGlossaryError(editor);
                    refreshEmpty.run();
                }));
    }

    private void showGlossaryError(@NonNull AlertDialog editor) {
        View content = editor.isShowing() ? editor.findViewById(android.R.id.content) : null;
        if (content != null) {
            Snackbar.make(content, R.string.translation_error_generic, Snackbar.LENGTH_SHORT).show();
        } else {
            showError.run();
        }
    }
}
