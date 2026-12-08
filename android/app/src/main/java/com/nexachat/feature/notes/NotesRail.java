package com.nexachat.feature.notes;

import android.icu.text.BreakIterator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.SessionBoundRequest;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.databinding.DialogNoteFormBinding;
import com.nexachat.databinding.ItemNoteCardBinding;
import com.nexachat.databinding.ViewNotesRailBinding;
import com.nexachat.feature.safety.ReportSheetFragment;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import retrofit2.Call;

/** One view-scoped Notes rail shared by Inbox and Social. */
public final class NotesRail implements DefaultLifecycleObserver {
    private static final long REFRESH_MILLIS = 30_000;
    private static final int NOTE_LIMIT = 80;

    private final Fragment host;
    private final int hostDestination;
    private final NotesRepository repository;
    private final ViewNotesRailBinding view;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SerialDisposable fetch = new SerialDisposable();
    private final CompositeDisposable actions = new CompositeDisposable();
    private final Runnable periodicRefresh = this::refresh;
    private final Runnable expire = this::render;
    private boolean started;
    private long epoch = -1;
    private long requestStart;
    @Nullable private NotesApi.Feed feed;
    @Nullable private AlertDialog dialog;
    @Nullable private DialogNoteFormBinding replyForm;
    @Nullable private String replyNoteId;
    @Nullable private String previewNoteId;
    @Nullable private String selfDisplayName;
    @Nullable private String selfAvatarUrl;

    public NotesRail(Fragment host, ViewGroup container, NotesRepository repository, int hostDestination) {
        this.host = host;
        this.repository = repository;
        this.hostDestination = hostDestination;
        view = ViewNotesRailBinding.inflate(host.getLayoutInflater(), container, true);
        A11yContainerRules.suppressFocusTarget(view.notesScroll);
        view.notesRetry.setOnClickListener(ignored -> refresh());
        host.getViewLifecycleOwner().getLifecycle().addObserver(this);
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        started = true;
        actions.add(repository.session().observeOn(AndroidSchedulers.mainThread()).subscribe(snapshot -> {
            if (started && snapshot.admitsRefresh()) {
                epoch = snapshot.getEpoch();
                refresh();
            }
        }, error -> showLoadError()));
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        started = false;
        epoch = -1;
        handler.removeCallbacksAndMessages(null);
        fetch.set(null);
        actions.clear();
        hideNotes();
    }

    public void refresh() {
        if (!started || epoch < 0) {
            return;
        }
        handler.removeCallbacks(periodicRefresh);
        long requestedEpoch = epoch;
        long sinceRequest = SystemClock.elapsedRealtime();
        fetch.set(repository.request(requestedEpoch, repository.api::list)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (!started || epoch != requestedEpoch) {
                        return;
                    }
                    if (result instanceof ApiResult.Success<NotesApi.Feed> success && success.getBody() != null
                            && success.getBody().notes != null && success.getBody().serverNow != null) {
                        feed = success.getBody();
                        requestStart = sinceRequest;
                        render();
                    } else if (result instanceof ApiResult.HttpError<?> error
                            && (error.getStatus() == 404 || error.getStatus() == 401)) {
                        hideNotes();
                        return;
                    } else {
                        if (feed == null) {
                            showLoadError();
                        }
                    }
                    handler.postDelayed(periodicRefresh, REFRESH_MILLIS);
                }, failure -> {
                    if (feed == null) {
                        showLoadError();
                    }
                    handler.postDelayed(periodicRefresh, REFRESH_MILLIS);
                }));
    }

    private void render() {
        if (!started || feed == null) {
            return;
        }
        handler.removeCallbacks(expire);
        view.getRoot().setVisibility(View.VISIBLE);
        view.notesScroll.setVisibility(View.VISIBLE);
        view.notesRetry.setVisibility(View.GONE);
        int scrollX = view.notesScroll.getScrollX();
        view.noteCards.removeAllViews();
        long now = SystemClock.elapsedRealtime();
        long next = Long.MAX_VALUE;
        long ownDeadline = deadline(feed.own);
        NotesApi.Note own = ownDeadline > now ? feed.own : null;
        addCard(host.getString(R.string.notes_yours), own, () -> edit(own));
        if (own != null) {
            next = ownDeadline;
        }
        boolean draftVisible = replyNoteId == null;
        boolean previewVisible = previewNoteId == null;
        for (NotesApi.Note note : feed.notes) {
            long until = deadline(note);
            if (until <= now || note.id == null || note.displayName == null || note.text == null) {
                continue;
            }
            next = Math.min(next, until);
            addCard(note.displayName, note, () -> openNote(note));
            if (note.id.equals(previewNoteId)) {
                previewVisible = true;
                if (dialog != null) dialog.setMessage(previewText(note));
            }
            if (note.id.equals(replyNoteId) && replyForm != null && note.canReply) {
                draftVisible = true;
                replyForm.noteContext.setText(note.text);
            }
        }
        if (!draftVisible) {
            invalidateReply();
        }
        if (!previewVisible && dialog != null) {
            dialog.dismiss();
        }
        if (next != Long.MAX_VALUE) {
            handler.postDelayed(expire, Math.max(1, next - now));
        }
        view.notesScroll.post(() -> view.notesScroll.scrollTo(scrollX, 0));
    }

    private long deadline(@Nullable NotesApi.Note note) {
        return note == null || feed == null ? 0 : NoteExpiry.deadline(feed.serverNow, note.expiresAt, requestStart);
    }

    /** Updates the signed-in user's name and avatar shown on the empty "Your note" card. */
    public void setSelfProfile(@Nullable String displayName, @Nullable String avatarUrl) {
        if (Objects.equals(selfDisplayName, displayName)
                && Objects.equals(selfAvatarUrl, avatarUrl)) {
            return;
        }
        selfDisplayName = displayName;
        selfAvatarUrl = avatarUrl;
        render();
    }

    private void addCard(String title, @Nullable NotesApi.Note note, Runnable open) {
        ItemNoteCardBinding card = ItemNoteCardBinding.inflate(
                LayoutInflater.from(host.requireContext()), view.noteCards, false);
        String text = note == null ? host.getString(R.string.notes_write) : note.text;
        card.noteCardText.setText(text);
        card.noteCardName.setText(title);
        if (note == null) {
            String fallbackName = selfDisplayName != null && !selfDisplayName.isBlank()
                    ? selfDisplayName : "+";
            card.noteCardAvatar.setName(fallbackName);
            card.noteCardAvatar.setAvatarUrl(selfAvatarUrl);
            card.noteCardAddBadge.setVisibility(View.VISIBLE);
        } else {
            card.noteCardAvatar.setName(note.displayName);
            card.noteCardAvatar.setAvatarUrl(note.avatarUrl);
            card.noteCardAddBadge.setVisibility(View.GONE);
        }
        card.getRoot().setContentDescription(note == null ? text
                : host.getString(R.string.notes_card_description, title, text));
        card.getRoot().setOnClickListener(ignored -> open.run());
        view.noteCards.addView(card.getRoot());
    }

    private void edit(@Nullable NotesApi.Note note) {
        if (dialog != null || epoch < 0) {
            return;
        }
        if (note != null && (note.revision == null || note.revision < 1)) {
            showLoadError();
            return;
        }
        if (note != null && note.moderationHidden) {
            showHiddenNote(note);
            return;
        }
        DialogNoteFormBinding form = newForm(R.string.notes_input_hint, true);
        form.noteInput.setText(note == null ? "" : note.text);
        form.noteInput.setSelection(form.noteInput.length());
        if (note == null || "FRIENDS".equals(note.audience)) {
            form.noteAudienceOptions.check(R.id.noteAudienceFriends);
        } else if ("EVERYONE".equals(note.audience)) {
            form.noteAudienceOptions.check(R.id.noteAudienceEveryone);
        }
        updateCount(form);
        form.noteInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateCount(form); }
            @Override public void afterTextChanged(Editable value) {}
        });
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(note == null ? R.string.notes_write : R.string.notes_edit)
                .setView(form.getRoot())
                .setNegativeButton(R.string.notes_cancel, null)
                .setPositiveButton(R.string.notes_save, null);
        if (note != null) {
            builder.setNeutralButton(R.string.notes_remove, null);
        }
        AlertDialog editor = track(builder.show());
        updateAudienceHint(form, editor);
        form.noteAudienceOptions.setOnCheckedChangeListener((group, checkedId) -> updateAudienceHint(form, editor));
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> {
            String text = textOf(form);
            if (text.isEmpty() || graphemes(text) > NOTE_LIMIT || text.codePoints().anyMatch(
                    cp -> Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029)) {
                setError(form, R.string.notes_invalid_text);
                return;
            }
            int checked = form.noteAudienceOptions.getCheckedRadioButtonId();
            if (checked == View.NO_ID) {
                return;
            }
            String audience = checked == R.id.noteAudienceEveryone ? "EVERYONE" : "FRIENDS";
            NotesApi.Save body = new NotesApi.Save(note == null ? null : note.id, text, audience,
                    note == null ? null : note.revision);
            changeEditor(editor, form, session -> repository.api.save(body, session));
        });
        if (note != null) {
            editor.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(ignored ->
                    changeEditor(editor, form, session -> repository.api.delete(note.id, session)));
        }
    }

    private void showHiddenNote(NotesApi.Note note) {
        AlertDialog notice = track(new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(R.string.notes_yours)
                .setMessage(R.string.notes_moderation_hidden)
                .setPositiveButton(R.string.notes_close, null)
                .setNeutralButton(R.string.notes_remove, null)
                .show());
        View remove = notice.getButton(AlertDialog.BUTTON_NEUTRAL);
        remove.setOnClickListener(ignored -> {
            remove.setEnabled(false);
            request(session -> repository.api.delete(note.id, session), success -> {
                notice.dismiss();
                refresh();
            }, message -> {
                remove.setEnabled(true);
                notice.setMessage(host.getString(message));
            });
        });
    }

    private void updateAudienceHint(DialogNoteFormBinding form, AlertDialog editor) {
        int selected = form.noteAudienceOptions.getCheckedRadioButtonId();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(selected != View.NO_ID);
        if (selected == R.id.noteAudienceFriends) {
            form.noteAudienceHint.setVisibility(View.GONE);
            return;
        }
        form.noteAudienceHint.setText(selected == R.id.noteAudienceEveryone
                ? R.string.notes_everyone_hint : R.string.notes_legacy_audience);
        form.noteAudienceHint.setVisibility(View.VISIBLE);
    }

    private <T> void changeEditor(AlertDialog editor, DialogNoteFormBinding form,
                                  Function<SessionBoundRequest, Call<T>> action) {
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        if (editor.getButton(AlertDialog.BUTTON_NEUTRAL) != null) {
            editor.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
        }
        form.noteInputLayout.setError(null);
        form.noteAudienceEveryone.setEnabled(false);
        form.noteAudienceFriends.setEnabled(false);
        request(action, ignored -> {
            editor.dismiss();
            refresh();
        }, message -> {
            boolean canRetry = message != R.string.notes_conflict;
            form.noteAudienceEveryone.setEnabled(canRetry);
            form.noteAudienceFriends.setEnabled(canRetry);
            editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(canRetry
                    && form.noteAudienceOptions.getCheckedRadioButtonId() != View.NO_ID);
            if (editor.getButton(AlertDialog.BUTTON_NEUTRAL) != null) {
                editor.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
            }
            setError(form, message);
            if (message == R.string.notes_conflict) {
                editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                refresh();
            }
        });
    }

    private void openNote(NotesApi.Note note) {
        if (dialog != null || deadline(note) <= SystemClock.elapsedRealtime()) {
            render();
            return;
        }
        if (!note.canReply) {
            previewNoteId = note.id;
            AlertDialog preview = track(new MaterialAlertDialogBuilder(host.requireContext())
                    .setTitle(note.displayName)
                    .setMessage(previewText(note))
                    .setPositiveButton(R.string.notes_close, null)
                    .setNeutralButton(R.string.notes_report, null)
                    .show());
            preview.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(ignored -> reportNote(note));
            preview.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(note.reportVersion == null ? View.GONE : View.VISIBLE);
            return;
        }
        reply(note);
    }

    private String previewText(NotesApi.Note note) {
        return note.text + "\n\n" + host.getString(R.string.notes_reply_friends_only);
    }

    private void reply(NotesApi.Note note) {
        DialogNoteFormBinding form = newForm(R.string.notes_reply_hint, false);
        form.noteContext.setVisibility(View.VISIBLE);
        form.noteContext.setText(note.text);
        AlertDialog composer = track(new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(host.getString(R.string.notes_reply_title, note.displayName))
                .setView(form.getRoot())
                .setNegativeButton(R.string.notes_cancel, null)
                .setNeutralButton(R.string.notes_report, null)
                .setPositiveButton(R.string.notes_send_reply, null)
                .show());
        composer.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(ignored -> reportNote(note));
        composer.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(note.reportVersion == null ? View.GONE : View.VISIBLE);
        replyForm = form;
        replyNoteId = note.id;
        ReplyDraft draft = new ReplyDraft();
        composer.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> {
            String text = textOf(form);
            if (text.isEmpty()) {
                setError(form, R.string.notes_invalid_reply);
                return;
            }
            composer.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            form.noteInputLayout.setError(null);
            NotesApi.Draft body = new NotesApi.Draft(draft.keyFor(text), text);
            request(session -> repository.api.reply(note.id, body, session), sent -> {
                if (sent != null && sent.conversationId != null && composer.isShowing()) {
                    composer.dismiss();
                    openPrivateChat(sent.conversationId);
                }
            }, message -> {
                if (message == R.string.notes_unavailable) {
                    invalidateReply();
                    refresh();
                } else {
                    setError(form, message);
                    composer.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(
                            form.noteContext.getVisibility() == View.VISIBLE);
                }
            });
        });
    }

    private void reportNote(NotesApi.Note note) {
        NotesApi.Note visible = feed == null ? null : feed.notes.stream()
                .filter(current -> note.id.equals(current.id)).findFirst().orElse(null);
        if (!started || epoch < 0 || visible == null || visible.reportVersion == null
                || deadline(visible) <= SystemClock.elapsedRealtime()) {
            Snackbar.make(view.getRoot(), R.string.notes_unavailable, Snackbar.LENGTH_SHORT).show();
            return;
        }
        var children = host.getChildFragmentManager();
        if (!children.isStateSaved() && children.findFragmentByTag(ReportSheetFragment.TAG) == null) {
            ReportSheetFragment.forNote(visible.id, visible.reportVersion, epoch)
                    .showNow(children, ReportSheetFragment.TAG);
        }
    }

    private void openPrivateChat(String conversationId) {
        var nav = NavHostFragment.findNavController(host);
        if (nav.getCurrentDestination() != null && nav.getCurrentDestination().getId() == hostDestination) {
            Bundle args = new Bundle();
            args.putString("conversationId", conversationId);
            nav.navigate(R.id.chatFragment, args);
        }
    }

    private void invalidateReply() {
        if (replyForm != null && dialog != null && dialog.isShowing()) {
            replyNoteId = null;
            replyForm.noteContext.setText(null);
            replyForm.noteContext.setVisibility(View.GONE);
            setError(replyForm, R.string.notes_unavailable);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        }
    }

    private DialogNoteFormBinding newForm(@StringRes int hint, boolean editor) {
        DialogNoteFormBinding form = DialogNoteFormBinding.inflate(host.getLayoutInflater());
        form.noteInputLayout.setHint(host.getString(hint));
        form.noteInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        form.noteInput.setMaxLines(editor ? 4 : 5);
        if (editor) {
            InputFilter noNewlines = (source, start, end, dest, dstart, dend) -> {
                for (int i = start; i < end; i++) {
                    char c = source.charAt(i);
                    if (c == '\n' || c == '\r') {
                        char[] replaced = new char[end - start];
                        for (int j = start; j < end; j++) {
                            char ch = source.charAt(j);
                            replaced[j - start] = (ch == '\n' || ch == '\r') ? ' ' : ch;
                        }
                        return new String(replaced);
                    }
                }
                return null;
            };
            form.noteInput.setFilters(new InputFilter[]{
                    noNewlines, new InputFilter.LengthFilter(1024)});
        } else {
            form.noteInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10_000)});
        }
        form.noteAudience.setVisibility(editor ? View.VISIBLE : View.GONE);
        return form;
    }

    private AlertDialog track(AlertDialog opened) {
        dialog = opened;
        opened.setOnDismissListener(ignored -> {
            if (dialog == opened) {
                dialog = null;
                replyForm = null;
                replyNoteId = null;
                previewNoteId = null;
            }
        });
        return opened;
    }

    private <T> void request(Function<SessionBoundRequest, Call<T>> call, Consumer<T> success, IntConsumer failure) {
        long requestedEpoch = epoch;
        if (!started || requestedEpoch < 0) {
            return;
        }
        actions.add(repository.request(requestedEpoch, call).observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (!started || requestedEpoch != epoch) {
                        return;
                    }
                    if (result instanceof ApiResult.Success<T> accepted) {
                        success.accept(accepted.getBody());
                    } else if (result instanceof ApiResult.HttpError<?> error && error.getStatus() == 401) {
                        hideNotes();
                    } else {
                        failure.accept(errorMessage(result));
                    }
                }, error -> failure.accept(R.string.notes_network_error)));
    }

    @StringRes
    private static int errorMessage(ApiResult<?> result) {
        if (result instanceof ApiResult.HttpError<?> error && error.getErrorCode() != null) {
            return switch (error.getErrorCode()) {
                case "NOTE_CONFLICT" -> R.string.notes_conflict;
                case "NOTE_UNAVAILABLE" -> R.string.notes_unavailable;
                case "E2EE_REQUIRED" -> R.string.notes_encryption_required;
                default -> R.string.notes_network_error;
            };
        }
        return R.string.notes_network_error;
    }

    private void hideNotes() {
        feed = null;
        handler.removeCallbacks(expire);
        if (dialog != null) {
            dialog.dismiss();
        }
        view.noteCards.removeAllViews();
        view.getRoot().setVisibility(View.GONE);
    }

    private void showLoadError() {
        if (!started) {
            return;
        }
        feed = null;
        invalidateReply();
        if (previewNoteId != null && dialog != null) {
            dialog.dismiss();
        }
        view.noteCards.removeAllViews();
        view.getRoot().setVisibility(View.VISIBLE);
        view.notesScroll.setVisibility(View.GONE);
        view.notesRetry.setVisibility(View.VISIBLE);
    }

    private String textOf(DialogNoteFormBinding form) {
        return form.noteInput.getText() == null ? "" : form.noteInput.getText().toString().strip();
    }

    private void setError(DialogNoteFormBinding form, @StringRes int message) {
        form.noteInputLayout.setError(host.getString(message));
    }

    private void updateCount(DialogNoteFormBinding form) {
        form.noteCount.setText(host.getString(R.string.notes_character_count, graphemes(textOf(form))));
    }

    private static int graphemes(String text) {
        BreakIterator iterator = BreakIterator.getCharacterInstance(Locale.ROOT);
        iterator.setText(text);
        int count = 0;
        while (iterator.next() != BreakIterator.DONE) {
            count++;
        }
        return count;
    }

    static final class ReplyDraft {
        private String text;
        private String key;

        String keyFor(String draftText) {
            if (!draftText.equals(text)) {
                text = draftText;
                key = UUID.randomUUID().toString();
            }
            return key;
        }
    }
}
