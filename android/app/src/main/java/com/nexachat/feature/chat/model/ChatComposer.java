package com.nexachat.feature.chat.model;


import com.nexachat.feature.chat.viewmodel.ChatViewModel;
import com.nexachat.feature.chat.service.EmojiShortcuts;
import com.nexachat.feature.chat.adapter.MentionSuggestionAdapter;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.Selection;
import android.text.Spannable;
import android.text.TextWatcher;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.data.support.GroupMember;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.databinding.ViewEmojiShortcutSuggestionBinding;
import com.nexachat.feature.chat.sticker.model.EmojiInsertion;
import com.nexachat.feature.chat.sticker.model.StickerCatalog;
import com.nexachat.feature.inbox.viewmodel.InboxUiState;
import com.nexachat.feature.inbox.viewmodel.InboxViewModel;
import com.nexachat.feature.safety.ui.SafetyWarningView;
import com.nexachat.feature.scheduled.ui.ScheduleSendSheet;
import com.nexachat.feature.scheduled.model.ScheduledMessage;
import com.nexachat.feature.scheduled.ui.ScheduledMessageListSheet;
import com.nexachat.feature.scheduled.model.ScheduledMessageText;
import com.nexachat.feature.scheduled.viewmodel.ScheduledMessageUiState;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

/** Owns the draft and the composer controls for one chat view. */
public final class ChatComposer {
    private static final String SCHEDULE_SHEET_TAG = "schedule_send_sheet";
    private static final String SCHEDULED_LIST_TAG = "scheduled_list_sheet";
    private final Fragment fragment;
    private final ChatViewModel viewModel;
    private final InboxViewModel inboxViewModel;
    private final ChatFeedback feedback;
    private final Supplier<ChatViewModel.UiState> currentState;
    private final Supplier<List<GroupMember>> members;
    private final IntSupplier windowWidthDp;
    private final IntUnaryOperator themeColor;
    private FragmentChatBinding binding;
    private MentionDraft composerMentionDraft = MentionDraft.empty("");
    @Nullable private ChatMentionPicker mentionPicker;
    private boolean settingDraft;
    /**
     * Zalo-style emoji/sticker panel above the composer: the smiley button
     * toggles it, the IME and the panel are mutually exclusive (opening the
     * panel closes the keyboard, focusing the input closes the panel), and
     * picking a sticker sends it as shared content while picking an emoji
     * inserts it at the composer cursor; the panel stays open for chained
     * picks. The panel cannot open in edit mode, while recording, while sends
     * are keyset-paused, or when the composer is hidden, and closes if any of
     * those locks appears while it is open.
     */
    @Nullable private OnBackPressedCallback stickerBackCallback;
    @Nullable private String lastMentionSpanKey;
    /**
     * Zalo-style emoji text shortcuts: a compact suggestion chip above the
     * input row shows the emoji for an exact shortcut ending at the caret,
     * a delimiter space auto-replaces the token before it, and send/submit
     * expands any remaining shortcuts before handing the draft to the
     * ViewModel. Re-entrant edits are guarded by {@link #expandingShortcut}.
     */
    @Nullable private View emojiShortcutSuggestionRow;
    @Nullable private MaterialButton emojiShortcutSuggestion;
    private boolean expandingShortcut;
    private int lastChangeStart = -1;
    private int lastChangeBefore;
    private int lastChangeCount;
    @Nullable private Runnable composerChangedListener;
    @Nullable private java.util.function.BooleanSupplier slashListFocusHandler;

    public ChatComposer(Fragment fragment, FragmentChatBinding binding, ChatViewModel viewModel,
            InboxViewModel inboxViewModel, ChatFeedback feedback, Supplier<ChatViewModel.UiState> currentState,
            Supplier<List<GroupMember>> members, IntSupplier windowWidthDp, IntUnaryOperator themeColor) {
        this.fragment = fragment;
        this.binding = binding;
        this.viewModel = viewModel;
        this.inboxViewModel = inboxViewModel;
        this.feedback = feedback;
        this.currentState = currentState;
        this.members = members;
        this.windowWidthDp = windowWidthDp;
        this.themeColor = themeColor;
    }

    public void detach() {
        stickerBackCallback = null;
        mentionPicker = null;
        emojiShortcutSuggestionRow = null;
        emojiShortcutSuggestion = null;
        lastChangeStart = -1;
        lastMentionSpanKey = null;
        binding = null;
    }

    public void dismissMentions() {
        if (mentionPicker != null) mentionPicker.dismiss();
    }

    public void setOnComposerChanged(@Nullable Runnable listener) {
        composerChangedListener = listener;
    }

    public void setSlashListFocusHandler(@Nullable java.util.function.BooleanSupplier handler) {
        slashListFocusHandler = handler;
    }

    public void refreshMentions() {
        if (binding != null) updateMentionPicker(
                binding.composerBar.messageInput.getText().toString(),
                binding.composerBar.messageInput.getSelectionStart());
    }

    public void restoreShortcuts() {
        if (binding != null) updateComposerShortcuts(binding.composerBar.messageInput.length() > 0);
        updateScheduleButton();
        refreshEmojiShortcutSuggestion();
    }

    public void render(ChatViewModel.UiState state) {
        settingDraft = true;
        ChatEditSession editing = viewModel.currentEditSession();
        String input = editing == null ? state.getInput() : editing.getDraft().getContent();
        if (!String.valueOf(binding.composerBar.messageInput.getText()).contentEquals(input)) {
            binding.composerBar.messageInput.setText(input);
            lastMentionSpanKey = null;
        }
        settingDraft = false;
        MentionDraft visibleDraft = editing == null
                ? viewModel.getMentionDraft() : editing.getDraft();
        if (editing == null && visibleDraft.getContent().equals(input)) composerMentionDraft = visibleDraft;
        applyMentionSpans(binding.composerBar.messageInput, editing == null
                ? composerMentionDraft : editing.getDraft());
        updateMentionPicker(input, binding.composerBar.messageInput.getSelectionStart());
        boolean hasText = input != null && !input.isBlank();
        updateComposerButtons(hasText || editing != null);
        updateScheduleButton(state);
        if (binding.stickerPanel.getVisibility() == View.VISIBLE && !canOpenStickerPanel()) {
            hideStickerPanel();
        }
        refreshEmojiShortcutSuggestion();
    }

    public void bind() {
        configureMentionPicker();
        setupEmojiShortcutSuggestion();
        binding.composerBar.getRoot().addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    excludeAttachFromBackGesture();
                    updateScheduleButton();
                });
        excludeAttachFromBackGesture();
        binding.composerBar.sendButton.setOnClickListener(v -> {
            if (!binding.composerBar.sendButton.isEnabled()) {
                return;
            }
            expandRemainingShortcuts();
            hideEmojiShortcutSuggestion();
            if (viewModel.isEditing()) {
                viewModel.submitEdit();
                binding.composerBar.sendButton.setEnabled(
                        !viewModel.currentEditDraft().getContent().isBlank());
            } else {
                binding.composerBar.sendButton.setEnabled(false);
                binding.composerBar.sendButton.announceForAccessibility(
                        fragment.getString(R.string.cd_sending));
                viewModel.send();
            }
        });
        // Long-press schedules the current draft instead of sending it now.
        binding.composerBar.sendButton.setOnLongClickListener(v -> {
            if (!binding.composerBar.sendButton.isEnabled() || viewModel.isEditing()) {
                // Consumed: an edit session has no scheduled-send path, and
                // returning false here would fire a plain send on release.
                return true;
            }
            openScheduleSend();
            return true;
        });
        androidx.appcompat.widget.TooltipCompat.setTooltipText(
                binding.composerBar.sendButton,
                fragment.getString(R.string.scheduled_editor_title));
        androidx.core.view.ViewCompat.replaceAccessibilityAction(binding.composerBar.sendButton,
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
                        .ACTION_LONG_CLICK,
                fragment.getString(R.string.scheduled_editor_title),
                (view, args) -> view.performLongClick());
        // Dedicated schedule button: opens the editor directly and never sends.
        binding.composerBar.scheduleButton.setOnClickListener(v -> {
            if (binding == null || viewModel == null || viewModel.isEditing()) {
                return;
            }
            if (!hasSendableDraftText()) {
                return;
            }
            openScheduleSend();
        });
        androidx.appcompat.widget.TooltipCompat.setTooltipText(
                binding.composerBar.scheduleButton,
                fragment.getString(R.string.scheduled_editor_title));
        binding.composerBar.messageInput.setOnEditorActionListener((text, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { binding.composerBar.sendButton.performClick(); return true; }
            return false;
        });
        binding.composerBar.messageInput.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && slashListFocusHandler != null && slashListFocusHandler.getAsBoolean()) {
                return true;
            }
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && mentionPicker != null) {
                return mentionPicker.focusFirst();
            }
            return false;
        });
        binding.composerBar.messageInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (binding == null) return;
                SafetyWarningView.bind(binding.composerBar.safetyWarning, s == null ? null : s.toString());
                if (settingDraft) return;
                boolean hasText = s != null && !s.toString().isBlank();
                updateComposerButtons(hasText || viewModel.isEditing());
                String value = s == null ? "" : s.toString();
                if (!viewModel.isEditing()) {
                    composerMentionDraft = composerMentionDraft.afterEdit(start, before, count, value);
                    viewModel.onComposerDraftChange(composerMentionDraft);
                    applyMentionSpans(binding.composerBar.messageInput, composerMentionDraft);
                } else {
                    MentionDraft next = viewModel.currentEditDraft().afterEdit(start, before, count, value);
                    viewModel.onEditDraftChange(next);
                    binding.composerBar.sendButton.setEnabled(!next.getContent().isBlank());
                    applyMentionSpans(binding.composerBar.messageInput, next);
                }
                updateMentionPicker(value, binding.composerBar.messageInput.getSelectionStart());
                if (expandingShortcut) return;
                lastChangeStart = start;
                lastChangeBefore = before;
                lastChangeCount = count;
                if (isImeComposing(s)) {
                    hideEmojiShortcutSuggestion();
                    return;
                }
                updateEmojiShortcutSuggestion(value, binding.composerBar.messageInput.getSelectionStart());
            }
            @Override public void afterTextChanged(Editable s) {
                if (binding == null || settingDraft || s == null) return;
                int start = lastChangeStart;
                int before = lastChangeBefore;
                int count = lastChangeCount;
                lastChangeStart = -1;
                lastChangeBefore = 0;
                lastChangeCount = 0;
                if (expandingShortcut) return;
                if (isImeComposing(s)) {
                    hideEmojiShortcutSuggestion();
                    return;
                }
                EditText input = binding.composerBar.messageInput;
                EmojiShortcutExpander.Edit edit = EmojiShortcutExpander.expandAfterSpaceTyped(
                        s, start, before, count, composerMaxLength(input));
                if (edit != null) {
                    expandingShortcut = true;
                    try {
                        s.replace(edit.getReplacedStart(), edit.getReplacedEnd(), edit.getEmoji());
                        if (input.getSelectionStart() == input.getSelectionEnd()) {
                            Selection.setSelection(s, Math.min(edit.getCaret(), s.length()));
                        }
                    } finally {
                        expandingShortcut = false;
                    }
                    hideEmojiShortcutSuggestion();
                    return;
                }
                updateEmojiShortcutSuggestion(s.toString(), input.getSelectionStart());
            }
        });
        composerMentionDraft = viewModel.getMentionDraft();
    }

    public void configureStickerPanel() {
        binding.stickerPanel.setPacks(StickerCatalog.packs());
        binding.stickerPanel.setOnStickerSelectedListener(sticker -> {
            if (binding == null) {
                return;
            }
            binding.stickerPanel.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            viewModel.sendSharedContent(sticker);
        });
        binding.stickerPanel.setOnEmojiSelectedListener(emoji -> {
            if (binding == null) {
                return;
            }
            binding.stickerPanel.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            insertEmoji(emoji);
        });
        binding.composerBar.recordingOverlay.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    updateScheduleButton();
                    if (v.getVisibility() == View.VISIBLE) {
                        hideEmojiShortcutSuggestion();
                        if (binding != null
                                && binding.stickerPanel.getVisibility() == View.VISIBLE) {
                            hideStickerPanel();
                        }
                    }
                });
        stickerBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                hideStickerPanel();
            }
        };
        fragment.requireActivity().getOnBackPressedDispatcher().addCallback(
                fragment.getViewLifecycleOwner(), stickerBackCallback);
        binding.composerBar.stickerButton.setOnClickListener(v -> toggleStickerPanel());
        binding.composerBar.messageInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                hideStickerPanel();
            }
            refreshEmojiShortcutSuggestion();
        });
    }

    private void toggleStickerPanel() {
        if (binding == null) {
            return;
        }
        if (binding.stickerPanel.getVisibility() == View.VISIBLE) {
            hideStickerPanel();
        } else if (canOpenStickerPanel()) {
            showStickerPanel();
        }
    }

    /** Panel entry rules: available outside edit mode, recording, send locks and a hidden composer. */
    private boolean canOpenStickerPanel() {
        if (binding == null || viewModel.isEditing()) {
            return false;
        }
        boolean recording = binding.composerBar.recordingOverlay.getVisibility() == View.VISIBLE;
        if (recording || binding.composerBar.getRoot().getVisibility() != View.VISIBLE) {
            return false;
        }
        ChatViewModel.UiState state = currentState.get();
        return state == null || !state.isSendingPaused();
    }

    private void showStickerPanel() {
        if (binding == null || !canOpenStickerPanel()) {
            return;
        }
        binding.composerBar.messageInput.clearFocus();
        hideEmojiShortcutSuggestion();
        hideSoftKeyboard();
        binding.stickerPanel.showEmojis();
        binding.stickerPanel.setVisibility(View.VISIBLE);
        binding.composerBar.stickerButton.setSelected(true);
        if (stickerBackCallback != null) {
            stickerBackCallback.setEnabled(true);
        }
    }

    /**
     * Inserts a picked emoji at the composer cursor (or replaces the current
     * selection) without stealing focus, so the panel stays open for chaining.
     * The local Editable replacement keeps the existing TextWatcher in charge
     * of draft persistence, mention offsets and send/mic button state.
     */
    private void insertEmoji(@NonNull String emoji) {
        if (binding == null) {
            return;
        }
        EditText input = binding.composerBar.messageInput;
        Editable editable = input.getText();
        if (editable == null) {
            return;
        }
        EmojiInsertion.Result result = EmojiInsertion.insert(
                editable, input.getSelectionStart(), input.getSelectionEnd(),
                emoji, EmojiInsertion.DEFAULT_MAX_LENGTH);
        if (result.isChanged()) {
            editable.replace(result.getReplacedStart(), result.getReplacedEnd(), emoji);
        }
        int length = editable.length();
        int selectionStart = Math.min(result.getSelectionStart(), length);
        int selectionEnd = Math.min(result.getSelectionEnd(), length);
        Selection.setSelection(editable, selectionStart, selectionEnd);
        updateMentionPicker(editable.toString(), selectionStart);
    }

    public void hideStickerPanel() {
        if (binding == null) {
            return;
        }
        binding.stickerPanel.setVisibility(View.GONE);
        binding.composerBar.stickerButton.setSelected(false);
        if (stickerBackCallback != null) {
            stickerBackCallback.setEnabled(false);
        }
    }

    /** Closes the IME so the sticker panel owns the space above the composer. */
    private void hideSoftKeyboard() {
        if (binding == null) {
            return;
        }
        androidx.core.view.WindowInsetsControllerCompat insetsController =
                androidx.core.view.WindowCompat.getInsetsController(
                        fragment.requireActivity().getWindow(), binding.composerBar.messageInput);
        if (insetsController != null) {
            insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.ime());
        }
        InputMethodManager imm = (InputMethodManager) fragment.requireContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(binding.composerBar.messageInput.getWindowToken(), 0);
        }
    }

    /** Keeps the leftmost composer buttons out of the Android system back gesture edge. */
    private void excludeAttachFromBackGesture() {
        if (binding == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        View root = binding.composerBar.getRoot();
        View attach = binding.composerBar.attachButton;
        View sticker = binding.composerBar.stickerButton;
        if (root == null) {
            return;
        }
        List<Rect> exclusions = new ArrayList<>(2);
        if (sticker != null) {
            Rect stickerRect = new Rect();
            if (sticker.getGlobalVisibleRect(stickerRect)) {
                exclusions.add(stickerRect);
            }
        }
        if (attach != null) {
            Rect attachRect = new Rect();
            if (attach.getGlobalVisibleRect(attachRect)) {
                exclusions.add(attachRect);
            }
        }
        root.setSystemGestureExclusionRects(exclusions);
    }

    private void configureMentionPicker() {
        mentionPicker = new ChatMentionPicker(binding.mentionPicker,
                new MentionSuggestionAdapter(this::insertMention));
        binding.mentionPicker.setFocusable(false);
        binding.mentionPicker.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private MentionDraft currentMentionDraft() {
        return viewModel.isEditing() ? viewModel.currentEditDraft() : composerMentionDraft;
    }

    private void updateMentionPicker(String text, int selectionStart) {
        if (binding == null || mentionPicker == null) return;
        InboxUiState inbox = inboxViewModel == null ? null : inboxViewModel.getUiState().getValue();
        mentionPicker.update(text, selectionStart, currentState.get().isGroup(), members.get(),
                inbox == null ? null : inbox.getCurrentUserId(), currentMentionDraft());
        if (composerChangedListener != null) composerChangedListener.run();
    }

    /**
     * Replaces the composer range selected by a slash-command suggestion.
     * Mirrors mention insertion: the TextWatcher draft bookkeeping is bypassed
     * while the explicit replacement text, caret and mention offsets are
     * written together so mention spans attached to the same draft range stay
     * consistent with the new text.
     */
    public boolean insertSlashCommand(com.nexachat.feature.bot.model.SlashCommandRules.Insertion insertion) {
        if (binding == null || insertion == null) return false;
        MentionDraft next = composerMentionDraft.afterEdit(insertion.getReplacementStart(),
                insertion.getReplacementEnd() - insertion.getReplacementStart(),
                insertion.getReplacementLength(), insertion.getText());
        settingDraft = true;
        try {
            binding.composerBar.messageInput.setText(insertion.getText());
            binding.composerBar.messageInput.setSelection(insertion.getCaretPosition());
        } finally {
            settingDraft = false;
        }
        lastMentionSpanKey = null;
        composerMentionDraft = next;
        viewModel.onComposerDraftChange(next);
        applyMentionSpans(binding.composerBar.messageInput, next);
        binding.composerBar.messageInput.requestFocus();
        if (mentionPicker != null) mentionPicker.dismiss();
        updateComposerButtons(true);
        refreshEmojiShortcutSuggestion();
        return true;
    }

    private void insertMention(MentionPickerRules.Suggestion suggestion) {
        if (binding == null || mentionPicker == null || suggestion == null) return;
        MentionDraft.Query query = mentionPicker.takeQuery();
        if (query == null) return;
        MentionDraft draft = currentMentionDraft();
        int total = draft.getMentions().size() + (draft.isMentionAll() ? 1 : 0);
        if (total >= MentionDraft.MAX_MENTIONS) {
            mentionPicker.dismiss();
            feedback.anchoredSnackbar(binding.getRoot(), R.string.mention_limit_exceeded, Snackbar.LENGTH_LONG).show();
            return;
        }
        var insertion = ChatMentionPicker.insert(
                binding.composerBar.messageInput.getText().toString(), draft, query, suggestion);
        String nextText = insertion.text();
        MentionDraft next = insertion.draft();
        int cursor = insertion.cursor();
        settingDraft = true;
        binding.composerBar.messageInput.setText(nextText);
        binding.composerBar.messageInput.setSelection(Math.min(cursor, nextText.length()));
        settingDraft = false;
        lastMentionSpanKey = null;
        binding.composerBar.messageInput.requestFocus();
        if (!viewModel.isEditing()) {
            composerMentionDraft = next;
            viewModel.onComposerDraftChange(next);
        } else {
            viewModel.onEditDraftChange(next);
        }
        applyMentionSpans(binding.composerBar.messageInput, next);
        updateComposerButtons(true);
        updateMentionPicker(nextText, cursor);
        refreshEmojiShortcutSuggestion();
    }

    private void applyMentionSpans(EditText input, MentionDraft draft) {
        int background = themeColor.applyAsInt(
                com.google.android.material.R.attr.colorSecondaryContainer);
        int foreground = themeColor.applyAsInt(
                com.google.android.material.R.attr.colorOnSecondaryContainer);
        String key = ChatMentionPicker.spanKey(draft, background, foreground);
        if (key.equals(lastMentionSpanKey)) {
            return;
        }
        ChatMentionPicker.highlight(input, draft, background, foreground);
        lastMentionSpanKey = key;
    }

    /** Keep the input stable as the draft grows. All shortcuts also live under Add. */
    private void updateComposerShortcuts(boolean composing) {
        if (binding == null) return;
        // The HUD is hidden before the recorder finishes stopping on release.
        boolean recording = binding.composerBar.recordingOverlay.getVisibility() == View.VISIBLE;
        boolean tools = !recording && !viewModel.isEditing();
        if (!tools && binding.stickerPanel.getVisibility() == View.VISIBLE) {
            hideStickerPanel();
        }
        boolean panelOpen = binding.stickerPanel.getVisibility() == View.VISIBLE;
        int width = windowWidthDp.getAsInt();
        boolean compact = composing || width < 380
                || fragment.getResources().getConfiguration().fontScale >= 1.3f;
        binding.composerBar.attachButton.setVisibility(tools ? View.VISIBLE : View.GONE);
        // Give the text field at least 200dp on typical phones. Camera remains under Add.
        binding.composerBar.cameraButton.setVisibility(tools && !compact && width >= 432 ? View.VISIBLE : View.GONE);
        // Keep the active toggle visible while the panel is open so it can close it.
        binding.composerBar.stickerButton.setVisibility(
                tools && (!compact || panelOpen) ? View.VISIBLE : View.GONE);
    }

    public void onPickSticker() {
        if (binding != null && canOpenStickerPanel()) toggleStickerPanel();
    }

    private void updateComposerButtons(boolean showSend) {
        if (binding == null) return;
        updateComposerShortcuts(showSend);
        binding.composerBar.sendButton.setVisibility(showSend ? View.VISIBLE : View.GONE);
        binding.composerBar.sendButton.setEnabled(showSend);
        binding.composerBar.micButton.setVisibility(showSend ? View.GONE : View.VISIBLE);
        if (showSend) {
            ChatComposerEditPresentation.applySendButton(
                    binding.composerBar.sendButton, viewModel.isEditing());
        }
        updateScheduleButton();
    }

    private void updateScheduleButton() {
        updateScheduleButton(currentState.get());
    }

    /** Toggles the dedicated schedule button; GONE so hidden states leave no layout gap. */
    private void updateScheduleButton(@Nullable ChatViewModel.UiState state) {
        if (binding == null) return;
        boolean recording = binding.composerBar.recordingOverlay.getVisibility() == View.VISIBLE;
        boolean e2ee = state != null && state.isE2eeEnabled();
        boolean show = ScheduleButtonRules.shouldShow(
                hasSendableDraftText(), viewModel.isEditing(), recording, e2ee,
                windowWidthDp.getAsInt());
        binding.composerBar.scheduleButton.setVisibility(show ? View.VISIBLE : View.GONE);
        binding.composerBar.scheduleButton.setEnabled(show);
    }

    private boolean hasSendableDraftText() {
        if (binding == null) return false;
        Editable text = binding.composerBar.messageInput.getText();
        return text != null && !text.toString().isBlank();
    }

    /**
     * Long-press entry point: schedules the current composer draft. E2EE chats
     * get a localized refusal instead of the sheet because the server rejects
     * scheduled sends there ({@code 409 E2EE_REQUIRED}).
     */
    public void scheduleDraft() {
        openScheduleSend();
    }

    private void openScheduleSend() {
        if (binding == null || viewModel == null || viewModel.isEditing()) {
            return;
        }
        ChatViewModel.UiState state = currentState.get();
        if (state != null && state.isE2eeEnabled()) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.scheduled_error_e2ee,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String draft = EmojiShortcutExpander.expandAll(
                composerMentionDraft == null ? "" : composerMentionDraft.getContent());
        if (draft.isBlank()) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.scheduled_error_body_required,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        if (fragment.getChildFragmentManager().isStateSaved()
                || fragment.getChildFragmentManager().findFragmentByTag(SCHEDULE_SHEET_TAG) != null) {
            return;
        }
        ScheduleSendSheet.newInstance(draft)
                .show(fragment.getChildFragmentManager(), SCHEDULE_SHEET_TAG);
    }

    /** Overflow entry point: the caller's scheduled rows for this conversation. */
    public void openScheduledMessages() {
        if (fragment.getChildFragmentManager().isStateSaved()
                || fragment.getChildFragmentManager().findFragmentByTag(SCHEDULED_LIST_TAG) != null) {
            return;
        }
        ScheduledMessageListSheet.newInstance()
                .show(fragment.getChildFragmentManager(), SCHEDULED_LIST_TAG);
    }

    /**
     * A scheduled row was created: confirm with the server-echoed send time and
     * clear the composer exactly like a sent message would — unless the user
     * already typed a different draft while the create call was in flight.
     */
    public void renderScheduledResult(@NonNull ScheduledMessageUiState scheduled) {
        ScheduledMessage message = scheduled.getScheduledMessage();
        if (message == null || binding == null || viewModel == null) {
            return;
        }
        String currentDraft = composerMentionDraft == null
                ? "" : composerMentionDraft.getContent().trim();
        if (!scheduled.isLastSaveWasEdit() && currentDraft.equals(message.getBody())) {
            composerMentionDraft = MentionDraft.empty("");
            viewModel.clearComposerDraft();
            updateComposerButtons(false);
        }
        feedback.anchoredSnackbar(binding.getRoot(),
                fragment.getString(scheduled.isLastSaveWasEdit()
                                ? R.string.scheduled_snackbar_updated
                                : R.string.scheduled_snackbar,
                        ScheduledMessageText.dateTime(fragment.requireContext(), message.getSendAt())),
                Snackbar.LENGTH_LONG).show();
    }

    /** Inflates the compact suggestion chip above the input row; it stays GONE until a shortcut matches. */
    private void setupEmojiShortcutSuggestion() {
        ViewGroup composerRoot = binding.composerBar.getRoot();
        ViewEmojiShortcutSuggestionBinding chip = ViewEmojiShortcutSuggestionBinding.inflate(
                LayoutInflater.from(composerRoot.getContext()), composerRoot, false);
        composerRoot.addView(chip.getRoot(), 0);
        emojiShortcutSuggestionRow = chip.getRoot();
        emojiShortcutSuggestion = chip.emojiShortcutSuggestion;
        emojiShortcutSuggestion.setOnClickListener(v -> applyEmojiShortcutSuggestion());
    }

    /** IME composition (Telex, suggestions, autocorrect) must never be rewritten mid-composition. */
    private static boolean isImeComposing(@Nullable CharSequence text) {
        if (!(text instanceof Spannable spannable)) {
            return false;
        }
        return BaseInputConnection.getComposingSpanStart(spannable) >= 0;
    }

    /** Honors an EditText LengthFilter when present, capped by the shared message ceiling. */
    private int composerMaxLength(@NonNull EditText input) {
        int max = EmojiShortcutExpander.DEFAULT_MAX_LENGTH;
        for (InputFilter filter : input.getFilters()) {
            if (filter instanceof InputFilter.LengthFilter lengthFilter) {
                int limit = lengthFilter.getMax();
                if (limit > 0) {
                    max = Math.min(max, limit);
                }
            }
        }
        return max;
    }

    private boolean canShowEmojiShortcutSuggestion() {
        if (binding == null || emojiShortcutSuggestionRow == null || emojiShortcutSuggestion == null) {
            return false;
        }
        if (binding.composerBar.recordingOverlay.getVisibility() == View.VISIBLE) {
            return false;
        }
        if (binding.composerBar.getRoot().getVisibility() != View.VISIBLE) {
            return false;
        }
        if (binding.stickerPanel.getVisibility() == View.VISIBLE) {
            return false;
        }
        EditText input = binding.composerBar.messageInput;
        return input.hasFocus() && input.isEnabled();
    }

    private void refreshEmojiShortcutSuggestion() {
        if (binding == null) {
            return;
        }
        if (!canShowEmojiShortcutSuggestion()) {
            hideEmojiShortcutSuggestion();
            return;
        }
        EditText input = binding.composerBar.messageInput;
        Editable editable = input.getText();
        updateEmojiShortcutSuggestion(
                editable == null ? "" : editable.toString(), input.getSelectionStart());
    }

    private void updateEmojiShortcutSuggestion(@NonNull String text, int caret) {
        if (binding == null || emojiShortcutSuggestionRow == null || emojiShortcutSuggestion == null) {
            return;
        }
        if (!canShowEmojiShortcutSuggestion()) {
            hideEmojiShortcutSuggestion();
            return;
        }
        EmojiShortcuts.Token token = EmojiShortcutExpander.findEndingAt(text, caret);
        if (token == null) {
            hideEmojiShortcutSuggestion();
            return;
        }
        emojiShortcutSuggestion.setText(fragment.getString(
                R.string.emoji_shortcut_suggestion_label, token.getEmoji(), token.getShortcut()));
        emojiShortcutSuggestion.setContentDescription(fragment.getString(
                R.string.emoji_shortcut_suggestion_cd, token.getEmoji(), token.getShortcut()));
        if (emojiShortcutSuggestionRow.getVisibility() != View.VISIBLE) {
            emojiShortcutSuggestionRow.setVisibility(View.VISIBLE);
        }
    }

    private void hideEmojiShortcutSuggestion() {
        if (emojiShortcutSuggestionRow != null
                && emojiShortcutSuggestionRow.getVisibility() != View.GONE) {
            emojiShortcutSuggestionRow.setVisibility(View.GONE);
        }
    }

    /** Replaces the shortcut ending at the caret when the suggestion chip is tapped. */
    private void applyEmojiShortcutSuggestion() {
        if (binding == null) {
            return;
        }
        EditText input = binding.composerBar.messageInput;
        Editable editable = input.getText();
        int caret = input.getSelectionStart();
        if (editable == null || caret < 0 || caret != input.getSelectionEnd()) {
            hideEmojiShortcutSuggestion();
            return;
        }
        EmojiShortcutExpander.Edit edit = EmojiShortcutExpander.replaceEndingAt(
                editable, caret, composerMaxLength(input));
        if (edit == null) {
            refreshEmojiShortcutSuggestion();
            return;
        }
        expandingShortcut = true;
        try {
            editable.replace(edit.getReplacedStart(), edit.getReplacedEnd(), edit.getEmoji());
            Selection.setSelection(editable, Math.min(edit.getCaret(), editable.length()));
        } finally {
            expandingShortcut = false;
        }
        hideEmojiShortcutSuggestion();
        updateMentionPicker(editable.toString(), Math.min(edit.getCaret(), editable.length()));
    }

    /**
     * Send/submit pass: turns every remaining boundary-safe shortcut into its
     * emoji. Replacements run right-to-left on the Editable so the existing
     * TextWatcher shifts mention offsets and syncs the ViewModel draft before
     * send() or submitEdit() reads it.
     */
    private void expandRemainingShortcuts() {
        if (binding == null) {
            return;
        }
        Editable editable = binding.composerBar.messageInput.getText();
        if (editable == null) {
            return;
        }
        List<EmojiShortcutExpander.Replacement> replacements = EmojiShortcutExpander.findAll(editable);
        if (replacements.isEmpty()) {
            return;
        }
        expandingShortcut = true;
        try {
            for (int i = replacements.size() - 1; i >= 0; i--) {
                EmojiShortcutExpander.Replacement replacement = replacements.get(i);
                editable.replace(replacement.getStart(), replacement.getEnd(), replacement.getEmoji());
            }
        } finally {
            expandingShortcut = false;
        }
    }
}
