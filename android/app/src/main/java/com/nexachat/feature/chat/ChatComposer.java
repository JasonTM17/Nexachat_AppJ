package com.nexachat.feature.chat;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.text.Editable;
import android.text.Selection;
import android.text.TextWatcher;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.data.GroupMember;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.chat.sticker.EmojiInsertion;
import com.nexachat.feature.chat.sticker.StickerCatalog;
import com.nexachat.feature.inbox.InboxUiState;
import com.nexachat.feature.inbox.InboxViewModel;
import com.nexachat.feature.safety.SafetyWarningView;
import com.nexachat.feature.scheduled.ScheduleSendSheet;
import com.nexachat.feature.scheduled.ScheduledMessage;
import com.nexachat.feature.scheduled.ScheduledMessageListSheet;
import com.nexachat.feature.scheduled.ScheduledMessageText;
import com.nexachat.feature.scheduled.ScheduledMessageUiState;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

/** Owns the draft and the composer controls for one chat view. */
final class ChatComposer {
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

    ChatComposer(Fragment fragment, FragmentChatBinding binding, ChatViewModel viewModel,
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

    void detach() {
        stickerBackCallback = null;
        mentionPicker = null;
        binding = null;
    }

    void dismissMentions() {
        if (mentionPicker != null) mentionPicker.dismiss();
    }

    void refreshMentions() {
        if (binding != null) updateMentionPicker(
                binding.composerBar.messageInput.getText().toString(),
                binding.composerBar.messageInput.getSelectionStart());
    }

    void restoreShortcuts() {
        if (binding != null) updateComposerShortcuts(binding.composerBar.messageInput.length() > 0);
    }

    void render(ChatViewModel.UiState state) {
        settingDraft = true;
        ChatEditSession editing = viewModel.currentEditSession();
        String input = editing == null ? state.getInput() : editing.getDraft().getContent();
        if (!String.valueOf(binding.composerBar.messageInput.getText()).contentEquals(input)) {
            binding.composerBar.messageInput.setText(input);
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
        if (binding.stickerPanel.getVisibility() == View.VISIBLE && !canOpenStickerPanel()) {
            hideStickerPanel();
        }
    }

    void bind() {
        configureMentionPicker();
        binding.composerBar.getRoot().addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> excludeAttachFromBackGesture());
        excludeAttachFromBackGesture();
        binding.composerBar.sendButton.setOnClickListener(v -> {
            if (!binding.composerBar.sendButton.isEnabled()) {
                return;
            }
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
        binding.composerBar.messageInput.setOnEditorActionListener((text, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { binding.composerBar.sendButton.performClick(); return true; }
            return false;
        });
        binding.composerBar.messageInput.setOnKeyListener((v, keyCode, event) -> {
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
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        composerMentionDraft = viewModel.getMentionDraft();
    }

    void configureStickerPanel() {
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
                    if (v.getVisibility() == View.VISIBLE && binding != null
                            && binding.stickerPanel.getVisibility() == View.VISIBLE) {
                        hideStickerPanel();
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

    void hideStickerPanel() {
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
    }

    private void applyMentionSpans(EditText input, MentionDraft draft) {
        ChatMentionPicker.highlight(input, draft,
                themeColor.applyAsInt(com.google.android.material.R.attr.colorSecondaryContainer),
                themeColor.applyAsInt(com.google.android.material.R.attr.colorOnSecondaryContainer));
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

    void onPickSticker() {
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
    }

    /**
     * Long-press entry point: schedules the current composer draft. E2EE chats
     * get a localized refusal instead of the sheet because the server rejects
     * scheduled sends there ({@code 409 E2EE_REQUIRED}).
     */
    private void openScheduleSend() {
        if (binding == null || viewModel == null) {
            return;
        }
        ChatViewModel.UiState state = currentState.get();
        if (state != null && state.isE2eeEnabled()) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.scheduled_error_e2ee,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String draft = composerMentionDraft == null
                ? "" : composerMentionDraft.getContent();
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
    void openScheduledMessages() {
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
    void renderScheduledResult(@NonNull ScheduledMessageUiState scheduled) {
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
}
