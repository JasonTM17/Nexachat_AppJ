package com.nexachat.feature.notes.ui;

import android.icu.text.BreakIterator;
import android.net.Uri;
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
import android.widget.ImageView;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.navigation.fragment.NavHostFragment;
import androidx.savedstate.SavedStateRegistry;
import com.bumptech.glide.Glide;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.ui.support.PreviewText;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.common.RealtimePollingCadence;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.databinding.DialogNoteFormBinding;
import com.nexachat.databinding.ItemNoteCardBinding;
import com.nexachat.databinding.ViewNotesRailBinding;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
import com.nexachat.feature.ui.model.FormDialogs;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import retrofit2.Call;
import com.nexachat.feature.notes.api.NotesApi;
import com.nexachat.feature.notes.model.NoteEditorDraft;
import com.nexachat.feature.notes.model.NoteExpiry;
import com.nexachat.feature.notes.model.NoteReplyDraft;
import com.nexachat.feature.notes.repository.NotesRepository;
/** One view-scoped Notes rail shared by Inbox and Social. */
public final class NotesRail implements DefaultLifecycleObserver {
    /** Fallback cadence while STOMP is closed (notes have no push event on the server). */
    private static final long REFRESH_MILLIS = 30_000;
    private static final int NOTE_LIMIT = 80;

    private final Fragment host;
    private final int hostDestination;
    private final NotesRepository repository;
    private final ViewNotesRailBinding view;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SerialDisposable fetch = new SerialDisposable();
    private final CompositeDisposable actions = new CompositeDisposable();
    private final RealtimePollingCadence notesCadence = new RealtimePollingCadence();
    @Nullable private final BooleanSupplier realtimeOpenNow;
    private final Runnable periodicRefresh = new Runnable() {
        @Override
        public void run() {
            if (!started || epoch < 0) {
                return;
            }
            RealtimePollingCadence.TickStep tick = notesCadence.onTimerTick(
                    SystemClock.elapsedRealtime(), REFRESH_MILLIS,
                    RealtimePollingCadence.NOTES_RECONCILE_INTERVAL_MS);
            if (tick.refreshNow()) {
                refresh();
            } else {
                handler.removeCallbacks(periodicRefresh);
                handler.postDelayed(periodicRefresh, tick.nextDelayMs());
            }
        }
    };
    private final Runnable expire = this::render;
    private boolean started;
    private long epoch = -1;
    private long requestStart;
    @Nullable private NotesApi.Feed feed;
    @Nullable private AlertDialog dialog;
    @Nullable private AlertDialog confirmDialog;
    @Nullable private AlertDialog closeFriendsDialog;
    @Nullable private DialogNoteFormBinding replyForm;
    @Nullable private String replyNoteId;
    @Nullable private String previewNoteId;
    @Nullable private String selfDisplayName;
    @Nullable private String selfAvatarUrl;
    @Nullable private Runnable photoPickerLauncher;
    @Nullable private DialogNoteFormBinding composerForm;
    @Nullable private NotesApi.Note composerNote;
    @Nullable private Uri pendingPhotoUri;
    private boolean pendingRemovePhoto;
    @Nullable private String pendingDraftText;
    @Nullable private String pendingDraftAudience;
    private boolean pendingComposerReopen;
    private boolean editorBusy;
    @Nullable private NoteEditorDraft savedDraftSnapshot;
    @Nullable private NoteReplyDraft pendingReply;
    @Nullable private NoteReplyDraft savedReplySnapshot;
    @Nullable private ReplyDraft replyDraft;
    private boolean preserveReplySnapshotOnDismiss;

    public NotesRail(Fragment host, ViewGroup container, NotesRepository repository, int hostDestination) {
        this(host, container, repository, hostDestination, null, null);
    }

    /**
     * @param realtimeConnected host STOMP connection state; slow notes polling to the
     *                          connected reconcile cadence while the socket is open
     * @param realtimeOpenNow   synchronous STOMP state used to prime the cadence on start
     */
    public NotesRail(Fragment host, ViewGroup container, NotesRepository repository, int hostDestination,
                     @Nullable LiveData<Boolean> realtimeConnected,
                     @Nullable BooleanSupplier realtimeOpenNow) {
        this.host = host;
        this.repository = repository;
        this.hostDestination = hostDestination;
        this.realtimeOpenNow = realtimeOpenNow;
        view = ViewNotesRailBinding.inflate(host.getLayoutInflater(), container, true);
        if (realtimeConnected != null) {
            realtimeConnected.observe(host.getViewLifecycleOwner(), connected ->
                    onRealtimeConnectionChanged(Boolean.TRUE.equals(connected)));
        }
        host.getChildFragmentManager().setFragmentResultListener(
                ReportSheetFragment.RESULT_NOTE_REPORTED,
                host.getViewLifecycleOwner(),
                (key, bundle) -> {
                    if (view != null) {
                        Snackbar.make(view.getRoot(), R.string.report_sent_snackbar,
                                Snackbar.LENGTH_SHORT).show();
                    }
                });
        A11yContainerRules.suppressFocusTarget(view.notesScroll);
        view.notesRetry.setOnClickListener(ignored -> refresh());
        SavedStateRegistry savedState = host.getSavedStateRegistry();
        if (savedState.getSavedStateProvider(NoteEditorDraft.STATE_KEY) != null) {
            savedState.unregisterSavedStateProvider(NoteEditorDraft.STATE_KEY);
        }
        savedState.registerSavedStateProvider(NoteEditorDraft.STATE_KEY, this::saveDraftState);
        savedState.registerSavedStateProvider(NoteReplyDraft.STATE_KEY, this::saveReplyDraftState);
        if (savedState.isRestored()) {
            Bundle restoredState = savedState.consumeRestoredStateForKey(NoteEditorDraft.STATE_KEY);
            NoteEditorDraft restored = NoteEditorDraft.decode(
                    restoredState == null ? null : restoredState.getString(NoteEditorDraft.STATE_KEY));
            if (restored != null) {
                restoreDraftState(restored);
            }
            Bundle restoredReplyState = savedState.consumeRestoredStateForKey(NoteReplyDraft.STATE_KEY);
            NoteReplyDraft restoredReply = NoteReplyDraft.decode(restoredReplyState == null
                    ? null : restoredReplyState.getString(NoteReplyDraft.STATE_KEY));
            if (restoredReply != null) {
                pendingReply = restoredReply;
            }
        }
        host.getViewLifecycleOwner().getLifecycle().addObserver(this);
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        started = true;
        notesCadence.reset();
        notesCadence.onConnectionState(
                realtimeOpenNow != null && realtimeOpenNow.getAsBoolean(),
                REFRESH_MILLIS, RealtimePollingCadence.NOTES_RECONCILE_INTERVAL_MS,
                SystemClock.elapsedRealtime());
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
        captureDraftForLifecycle();
        epoch = -1;
        notesCadence.reset();
        handler.removeCallbacksAndMessages(null);
        fetch.set(null);
        actions.clear();
        hideNotes();
    }

    /**
     * Notes have no STOMP push event, so they keep polling: every 30 s while the socket is
     * closed/reconnecting and at the slower connected reconcile cadence while it is open.
     * Reconnect refreshes once immediately to pick up notes created during the outage.
     */
    private void onRealtimeConnectionChanged(boolean connected) {
        if (!started) {
            return;
        }
        RealtimePollingCadence.ConnectionStep step = notesCadence.onConnectionState(
                connected, REFRESH_MILLIS, RealtimePollingCadence.NOTES_RECONCILE_INTERVAL_MS,
                SystemClock.elapsedRealtime());
        if (!step.changed()) {
            return;
        }
        handler.removeCallbacks(periodicRefresh);
        if (step.refreshNow()) {
            // refresh() no-ops until the session epoch resolves; the session observer then
            // performs the first fetch and re-arms the timer with the current cadence.
            refresh();
        } else if (epoch >= 0) {
            handler.postDelayed(periodicRefresh, step.intervalMs());
        }
    }

    private long currentRefreshIntervalMs() {
        return notesCadence.currentIntervalMs(
                REFRESH_MILLIS, RealtimePollingCadence.NOTES_RECONCILE_INTERVAL_MS);
    }

    @Override
    public void onDestroy(@NonNull LifecycleOwner owner) {
        SavedStateRegistry savedState = host.getSavedStateRegistry();
        if (savedState.getSavedStateProvider(NoteEditorDraft.STATE_KEY) != null) {
            savedState.unregisterSavedStateProvider(NoteEditorDraft.STATE_KEY);
        }
        if (savedState.getSavedStateProvider(NoteReplyDraft.STATE_KEY) != null) {
            savedState.unregisterSavedStateProvider(NoteReplyDraft.STATE_KEY);
        }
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
                    handler.postDelayed(periodicRefresh, currentRefreshIntervalMs());
                }, failure -> {
                    if (feed == null) {
                        showLoadError();
                    }
                    handler.postDelayed(periodicRefresh, currentRefreshIntervalMs());
                }));
    }

    private void render() {
        if (!started || feed == null) {
            return;
        }
        handler.removeCallbacks(expire);
        view.getRoot().setVisibility(View.VISIBLE);
        view.notesWrite.setOnClickListener(ignored -> edit(null));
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
        boolean empty = own == null && view.noteCards.getChildCount() == 1;
        view.notesWrite.setVisibility(empty ? View.VISIBLE : View.GONE);
        view.notesHeading.setVisibility(empty ? View.GONE : View.VISIBLE);
        view.notesScroll.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (!empty) view.notesScroll.post(() -> view.notesScroll.scrollTo(scrollX, 0));
        if (dialog == null && savedDraftSnapshot != null) {
            NoteEditorDraft draft = savedDraftSnapshot;
            savedDraftSnapshot = null;
            pendingDraftText = draft.text;
            pendingDraftAudience = draft.audience;
            pendingPhotoUri = draft.photoUri == null ? null : Uri.parse(draft.photoUri);
            pendingRemovePhoto = draft.removePhoto;
            edit(own);
        }
        if (pendingComposerReopen && dialog == null) {
            pendingComposerReopen = false;
            edit(own);
        }
        if (pendingReply == null && savedReplySnapshot != null) {
            pendingReply = savedReplySnapshot;
            savedReplySnapshot = null;
            preserveReplySnapshotOnDismiss = false;
        }
        if (pendingReply != null && dialog == null) {
            NoteReplyDraft pending = pendingReply;
            pendingReply = null;
            NotesApi.Note target = null;
            for (NotesApi.Note note : feed.notes) {
                if (note.id != null && note.id.equals(pending.noteId)) {
                    target = note;
                    break;
                }
            }
            if (target != null && target.canReply
                    && deadline(target) > SystemClock.elapsedRealtime()) {
                reply(target, pending.text, pending.draftKey);
            } else {
                Snackbar.make(view.getRoot(), R.string.notes_unavailable, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    private long deadline(@Nullable NotesApi.Note note) {
        return note == null || feed == null ? 0 : NoteExpiry.deadline(feed.serverNow, note.expiresAt, requestStart);
    }

    /** Hooks a fragment-owned photo picker for selecting Note story background photos. */
    public void setPhotoPickerLauncher(@Nullable Runnable launcher) {
        this.photoPickerLauncher = launcher;
    }

    /** Delivers the result of the host fragment's {@code PickVisualMedia} launcher. */
    public void onPhotoPickerResult(@Nullable Uri uri) {
        if (uri != null) {
            pendingPhotoUri = uri;
            pendingRemovePhoto = false;
            if (composerForm != null && dialog != null && dialog.isShowing()) {
                bindEditorPhotoPreview(composerForm, composerNote);
            }
        }
        if (pendingComposerReopen && started && feed != null && dialog == null) {
            pendingComposerReopen = false;
            long now = SystemClock.elapsedRealtime();
            NotesApi.Note own = deadline(feed.own) > now ? feed.own : null;
            edit(own);
        }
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
        if (card.getRoot().getResources().getConfiguration().fontScale >= 1.3f) {
            // Give names room to wrap without letting one long name fill the inbox.
            card.getRoot().getLayoutParams().width = Math.round(
                    144 * card.getRoot().getResources().getDisplayMetrics().density);
        }
        PreviewText.NOTE_NAME.collapse(card.noteCardName);
        card.noteCardName.setText(title);
        if (note == null) {
            String fallbackName = selfDisplayName != null && !selfDisplayName.isBlank()
                    ? selfDisplayName : "+";
            card.noteCardAvatar.setName(fallbackName);
            card.noteCardAvatar.setAvatarUrl(selfAvatarUrl);
            card.noteCardAddBadge.setVisibility(View.VISIBLE);
            card.noteCardPhoto.setVisibility(View.GONE);
            card.noteCardPhotoScrim.setVisibility(View.GONE);
            card.noteCardText.setTextColor(MaterialColors.getColor(
                    card.noteCardText, com.google.android.material.R.attr.colorOnSurface));
        } else {
            card.noteCardAvatar.setName(note.displayName);
            card.noteCardAvatar.setAvatarUrl(note.avatarUrl);
            card.noteCardAddBadge.setVisibility(View.GONE);
            String photoUrl = AppConfig.absoluteMediaUrl(note.imageUrl);
            if (photoUrl != null) {
                card.noteCardPhoto.setVisibility(View.VISIBLE);
                card.noteCardPhotoScrim.setVisibility(View.VISIBLE);
                card.noteCardText.setTextColor(ContextCompat.getColor(
                        host.requireContext(), android.R.color.white));
                Glide.with(card.noteCardPhoto).load(photoUrl).centerCrop().into(card.noteCardPhoto);
            } else {
                Glide.with(card.noteCardPhoto).clear(card.noteCardPhoto);
                card.noteCardPhoto.setImageDrawable(null);
                card.noteCardPhoto.setVisibility(View.GONE);
                card.noteCardPhotoScrim.setVisibility(View.GONE);
                card.noteCardText.setTextColor(MaterialColors.getColor(
                        card.noteCardText, com.google.android.material.R.attr.colorOnSurface));
            }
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
        String noteText = note == null ? "" : note.text;
        String noteAudience = note == null ? "FRIENDS" : note.audience;
        String initialText = pendingDraftText != null ? pendingDraftText : noteText;
        String initialAudience = pendingDraftAudience != null ? pendingDraftAudience : noteAudience;
        pendingDraftText = null;
        pendingDraftAudience = null;
        pendingReply = null;
        composerForm = form;
        composerNote = note;
        savedDraftSnapshot = null;

        form.noteInput.setText(initialText);
        form.noteInput.setSelection(form.noteInput.length());
        if ("CLOSE_FRIENDS".equals(initialAudience)) {
            form.noteAudienceOptions.check(R.id.noteAudienceCloseFriends);
        } else if ("EVERYONE".equals(initialAudience)) {
            form.noteAudienceOptions.check(R.id.noteAudienceEveryone);
        } else {
            form.noteAudienceOptions.check(R.id.noteAudienceFriends);
        }
        int baselineAudienceId = audienceIdFor(noteAudience);
        if (photoPickerLauncher != null) {
            form.notePhotoRow.setVisibility(View.VISIBLE);
            bindEditorPhotoPreview(form, note);
        } else {
            form.notePhotoRow.setVisibility(View.GONE);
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
        editorBusy = false;
        FormDialogs.resizeAboveIme(editor);
        FormDialogs.fitScrollableContent(editor, form.getRoot());
        // A stray tap outside the form must not throw away a typed draft.
        editor.setCanceledOnTouchOutside(false);
        editor.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(ignored ->
                requestEditorClose(editor, form, noteText, baselineAudienceId));
        editor.getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                requestEditorClose(editor, form, noteText, baselineAudienceId);
            }
        });
        // Any cancel path outside our own handlers keeps the draft for the next open.
        editor.setOnCancelListener(ignored -> snapshotEditorDraft(form));
        updateAudienceHint(form, editor);
        form.noteAudienceOptions.setOnCheckedChangeListener((group, checkedId) -> updateAudienceHint(form, editor));
        form.noteManageCloseFriends.setOnClickListener(ignored -> openCloseFriendsPicker());
        form.noteAddPhotoButton.setOnClickListener(ignored -> {
            if (photoPickerLauncher == null) {
                return;
            }
            pendingDraftText = textOf(form);
            pendingDraftAudience = selectedAudience(form);
            pendingComposerReopen = true;
            savedDraftSnapshot = null;
            // Close the resizable editor before the system picker takes over;
            // the result handler reopens it above the IME-sized window and
            // applies the picked background photo.
            editor.dismiss();
            photoPickerLauncher.run();
        });
        form.noteRemovePhotoButton.setOnClickListener(ignored -> {
            pendingPhotoUri = null;
            pendingRemovePhoto = note != null && note.imageUrl != null;
            bindEditorPhotoPreview(form, note);
        });
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> {
            String text = textOf(form);
            if (text.isEmpty() || graphemes(text) > NOTE_LIMIT || text.codePoints().anyMatch(
                    cp -> Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029)) {
                setError(form, R.string.notes_invalid_text);
                return;
            }
            String audience = selectedAudience(form);
            if (audience == null) {
                return;
            }
            NotesApi.Save body = new NotesApi.Save(note == null ? null : note.id, text, audience,
                    note == null ? null : note.revision);
            saveEditorWithMedia(editor, form, body);
        });
        if (note != null) {
            editor.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(ignored ->
                    confirmRemoveNote(editor, form, note));
        }
    }

    private void requestEditorClose(
            AlertDialog editor, DialogNoteFormBinding form, String baselineText, int baselineAudienceId) {
        if (editorBusy || !editor.isShowing()) {
            return;
        }
        boolean dirty = isDirtyDraft(textOf(form), baselineText,
                form.noteAudienceOptions.getCheckedRadioButtonId(), baselineAudienceId,
                pendingPhotoUri != null || pendingRemovePhoto);
        if (!dirty) {
            clearPendingDraftState();
            editor.dismiss();
            return;
        }
        if (confirmDialog != null && confirmDialog.isShowing()) {
            return;
        }
        showConfirm(FormDialogs.markDestructive(new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(R.string.notes_discard_title)
                .setMessage(R.string.notes_discard_message)
                .setNegativeButton(R.string.notes_keep_editing, null)
                .setPositiveButton(R.string.notes_discard, (ignored, which) -> {
                    clearPendingDraftState();
                    editor.dismiss();
                })
                .show()));
    }

    private void confirmRemoveNote(AlertDialog editor, DialogNoteFormBinding form, NotesApi.Note note) {
        if (confirmDialog != null && confirmDialog.isShowing()) {
            return;
        }
        showConfirm(FormDialogs.markDestructive(new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(R.string.notes_remove_title)
                .setMessage(R.string.notes_remove_message)
                .setNegativeButton(R.string.notes_cancel, null)
                .setPositiveButton(R.string.notes_remove, (ignored, which) ->
                        changeEditor(editor, form, session -> repository.api.delete(note.id, session)))
                .show()));
    }

    private void showConfirm(AlertDialog opened) {
        confirmDialog = opened;
        opened.setOnDismissListener(ignored -> {
            if (confirmDialog == opened) {
                confirmDialog = null;
            }
        });
    }

    private void snapshotEditorDraft(DialogNoteFormBinding form) {
        pendingDraftText = form.noteInput.getText() == null
                ? null : form.noteInput.getText().toString();
        pendingDraftAudience = selectedAudience(form);
    }

    @NonNull
    private Bundle saveDraftState() {
        NoteEditorDraft draft = null;
        if (dialog != null && dialog.isShowing() && composerForm != null && !editorBusy) {
            draft = new NoteEditorDraft(
                    textOf(composerForm),
                    selectedAudience(composerForm),
                    pendingPhotoUriString(),
                    pendingRemovePhoto,
                    true);
        } else if (savedDraftSnapshot != null) {
            draft = savedDraftSnapshot;
        } else if (pendingComposerReopen || pendingDraftText != null || pendingDraftAudience != null) {
            draft = new NoteEditorDraft(
                    pendingDraftText,
                    pendingDraftAudience,
                    pendingPhotoUriString(),
                    pendingRemovePhoto,
                    true);
        }
        Bundle state = new Bundle();
        if (draft != null) {
            state.putString(NoteEditorDraft.STATE_KEY, draft.encode());
        }
        return state;
    }

    private void captureDraftForLifecycle() {
        if (replyForm != null && replyNoteId != null) {
            savedReplySnapshot = new NoteReplyDraft(
                    replyNoteId, textOf(replyForm), replyDraftKey());
            preserveReplySnapshotOnDismiss = true;
        }
        if (composerForm == null || editorBusy) {
            return;
        }
        savedDraftSnapshot = new NoteEditorDraft(
                textOf(composerForm),
                selectedAudience(composerForm),
                pendingPhotoUriString(),
                pendingRemovePhoto,
                true);
    }

    @Nullable
    private String replyDraftKey() {
        return replyDraft == null ? null : replyDraft.currentKey();
    }

    @NonNull
    private Bundle saveReplyDraftState() {
        NoteReplyDraft draft = null;
        if (dialog != null && dialog.isShowing() && replyForm != null && replyNoteId != null) {
            draft = new NoteReplyDraft(replyNoteId, textOf(replyForm), replyDraftKey());
        } else if (savedReplySnapshot != null) {
            draft = savedReplySnapshot;
        } else if (pendingReply != null) {
            draft = pendingReply;
        }
        Bundle state = new Bundle();
        if (draft != null) {
            state.putString(NoteReplyDraft.STATE_KEY, draft.encode());
        }
        return state;
    }

    @Nullable
    private String pendingPhotoUriString() {
        return pendingPhotoUri == null ? null : pendingPhotoUri.toString();
    }

    private void restoreDraftState(@NonNull NoteEditorDraft draft) {
        pendingDraftText = draft.text;
        pendingDraftAudience = draft.audience;
        pendingPhotoUri = draft.photoUri == null ? null : Uri.parse(draft.photoUri);
        pendingRemovePhoto = draft.removePhoto;
        pendingComposerReopen = draft.reopen;
    }

    public static boolean isDirtyDraft(
            String currentText,
            @Nullable String initialText,
            int currentAudienceId,
            int initialAudienceId,
            boolean pendingMediaChange) {
        if (pendingMediaChange || currentAudienceId != initialAudienceId) {
            return true;
        }
        String initial = initialText == null ? "" : initialText.strip();
        return !currentText.strip().equals(initial);
    }

    @Nullable
    private static String selectedAudience(DialogNoteFormBinding form) {
        int checked = form.noteAudienceOptions.getCheckedRadioButtonId();
        if (checked == R.id.noteAudienceEveryone) return "EVERYONE";
        if (checked == R.id.noteAudienceCloseFriends) return "CLOSE_FRIENDS";
        if (checked == R.id.noteAudienceFriends) return "FRIENDS";
        return null;
    }

    public static int audienceIdFor(@Nullable String audience) {
        if ("CLOSE_FRIENDS".equals(audience)) return R.id.noteAudienceCloseFriends;
        if ("EVERYONE".equals(audience)) return R.id.noteAudienceEveryone;
        return R.id.noteAudienceFriends;
    }

    private void bindEditorPhotoPreview(DialogNoteFormBinding form, @Nullable NotesApi.Note note) {
        String existingUrl = (!pendingRemovePhoto && note != null)
                ? AppConfig.absoluteMediaUrl(note.imageUrl)
                : null;
        if (pendingPhotoUri != null) {
            form.notePhotoPreview.setVisibility(View.VISIBLE);
            form.noteRemovePhotoButton.setVisibility(View.VISIBLE);
            Glide.with(form.notePhotoPreview).load(pendingPhotoUri).centerCrop().into(form.notePhotoPreview);
        } else if (existingUrl != null) {
            form.notePhotoPreview.setVisibility(View.VISIBLE);
            form.noteRemovePhotoButton.setVisibility(View.VISIBLE);
            Glide.with(form.notePhotoPreview).load(existingUrl).centerCrop().into(form.notePhotoPreview);
        } else {
            Glide.with(form.notePhotoPreview).clear(form.notePhotoPreview);
            form.notePhotoPreview.setImageDrawable(null);
            form.notePhotoPreview.setVisibility(View.GONE);
            form.noteRemovePhotoButton.setVisibility(View.GONE);
        }
    }

    private void clearPendingDraftState() {
        pendingPhotoUri = null;
        pendingRemovePhoto = false;
        pendingDraftText = null;
        pendingDraftAudience = null;
        pendingComposerReopen = false;
        savedDraftSnapshot = null;
    }

    private void setEditorControlsEnabled(DialogNoteFormBinding form, AlertDialog editor, boolean enabled) {
        form.noteAudienceEveryone.setEnabled(enabled);
        form.noteAudienceFriends.setEnabled(enabled);
        form.noteAudienceCloseFriends.setEnabled(enabled);
        form.noteManageCloseFriends.setEnabled(enabled);
        form.noteAddPhotoButton.setEnabled(enabled);
        form.noteRemovePhotoButton.setEnabled(enabled);
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(enabled
                && form.noteAudienceOptions.getCheckedRadioButtonId() != View.NO_ID);
        if (editor.getButton(AlertDialog.BUTTON_NEUTRAL) != null) {
            editor.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(enabled);
        }
    }

    private void beginEditorRequest(DialogNoteFormBinding form, AlertDialog editor) {
        editorBusy = true;
        savedDraftSnapshot = null;
        setEditorControlsEnabled(form, editor, false);
        if (editor.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
            editor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        }
    }

    private void endEditorRequest(DialogNoteFormBinding form, AlertDialog editor, boolean canRetry) {
        editorBusy = false;
        setEditorControlsEnabled(form, editor, canRetry);
        if (editor.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
            editor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
        }
    }

    private void saveEditorWithMedia(
            AlertDialog editor,
            DialogNoteFormBinding form,
            NotesApi.Save body) {
        final Uri photoToUpload = pendingPhotoUri;
        final boolean removePhoto = pendingRemovePhoto && photoToUpload == null;
        if (photoToUpload == null && !removePhoto) {
            changeEditor(editor, form, session -> repository.api.save(body, session));
            return;
        }
        long requestedEpoch = epoch;
        if (!started || requestedEpoch < 0) {
            return;
        }
        beginEditorRequest(form, editor);
        form.noteInputLayout.setError(null);
        actions.add(repository.request(requestedEpoch, session -> repository.api.save(body, session))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(saveResult -> {
                    if (!started || requestedEpoch != epoch) {
                        return;
                    }
                    if (!(saveResult instanceof ApiResult.Success<?>)) {
                        int errMsg = saveResult instanceof ApiResult.HttpError<?> http && http.getStatus() == 401
                                ? R.string.notes_network_error
                                : errorMessage(saveResult);
                        if (saveResult instanceof ApiResult.HttpError<?> http && http.getStatus() == 401) {
                            hideNotes();
                            return;
                        }
                        boolean canRetry = errMsg != R.string.notes_conflict;
                        endEditorRequest(form, editor, canRetry);
                        setError(form, errMsg);
                        if (!canRetry) {
                            refresh();
                        }
                        return;
                    }
                    if (photoToUpload != null) {
                        actions.add(repository.uploadImage(requestedEpoch, photoToUpload)
                                .observeOn(AndroidSchedulers.mainThread())
                                .subscribe(uploadResult -> {
                                    if (!started || requestedEpoch != epoch) {
                                        return;
                                    }
                                    if (!(uploadResult instanceof ApiResult.Success<?>)) {
                                        // Keep the editor and typed draft/photo attached so
                                        // the operator can retry instead of losing the note.
                                        endEditorRequest(form, editor, true);
                                        setError(form, R.string.notes_network_error);
                                        return;
                                    }
                                    clearPendingDraftState();
                                    editor.dismiss();
                                    refresh();
                                }, err -> {
                                    if (!started || requestedEpoch != epoch) {
                                        return;
                                    }
                                    endEditorRequest(form, editor, true);
                                    setError(form, R.string.notes_network_error);
                                }));
                    } else {
                        actions.add(repository.request(requestedEpoch, repository.api::clearImage)
                                .observeOn(AndroidSchedulers.mainThread())
                                .subscribe(clearResult -> {
                                    if (!started || requestedEpoch != epoch) {
                                        return;
                                    }
                                    if (!(clearResult instanceof ApiResult.Success<?>)) {
                                        endEditorRequest(form, editor, true);
                                        setError(form, R.string.notes_network_error);
                                        return;
                                    }
                                    clearPendingDraftState();
                                    editor.dismiss();
                                    refresh();
                                }, err -> {
                                    if (!started || requestedEpoch != epoch) {
                                        return;
                                    }
                                    endEditorRequest(form, editor, true);
                                    setError(form, R.string.notes_network_error);
                                }));
                    }
                }, err -> {
                    endEditorRequest(form, editor, true);
                    setError(form, R.string.notes_network_error);
                }));
    }

    private void openCloseFriendsPicker() {
        request(repository.api::closeFriends, candidates -> {
            if (!started) {
                return;
            }
            if (candidates == null || candidates.isEmpty()) {
                AlertDialog emptyDlg = new MaterialAlertDialogBuilder(host.requireContext())
                        .setTitle(R.string.notes_manage_close_friends)
                        .setMessage(R.string.notes_close_friends_empty)
                        .setPositiveButton(R.string.notes_close, null)
                        .show();
                closeFriendsDialog = emptyDlg;
                emptyDlg.setOnDismissListener(ignored -> {
                    if (closeFriendsDialog == emptyDlg) {
                        closeFriendsDialog = null;
                    }
                });
                return;
            }
            CharSequence[] names = new CharSequence[candidates.size()];
            boolean[] checked = new boolean[candidates.size()];
            for (int i = 0; i < candidates.size(); i++) {
                NotesApi.CloseFriend candidate = candidates.get(i);
                names[i] = candidate.displayName == null ? "" : candidate.displayName;
                checked[i] = candidate.selected;
            }
            AlertDialog pickerDlg = new MaterialAlertDialogBuilder(host.requireContext())
                    .setTitle(R.string.notes_manage_close_friends)
                    .setMultiChoiceItems(names, checked, (dlg, which, isChecked) -> {
                        NotesApi.CloseFriend target = candidates.get(which);
                        if (target.userId == null) return;
                        request(session -> isChecked
                                ? repository.api.addCloseFriend(target.userId, session)
                                : repository.api.removeCloseFriend(target.userId, session),
                                ok -> target.selected = isChecked,
                                err -> {
                                    checked[which] = !isChecked;
                                    if (dlg instanceof AlertDialog alert && alert.isShowing()) {
                                        alert.getListView().setItemChecked(which, !isChecked);
                                    }
                                    Snackbar.make(view.getRoot(), err, Snackbar.LENGTH_SHORT).show();
                                });
                    })
                    .setPositiveButton(R.string.notes_close, null)
                    .show();
            closeFriendsDialog = pickerDlg;
            pickerDlg.setOnDismissListener(ignored -> {
                if (closeFriendsDialog == pickerDlg) {
                    closeFriendsDialog = null;
                }
            });
        }, message -> Snackbar.make(view.getRoot(), message, Snackbar.LENGTH_SHORT).show());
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
        form.noteManageCloseFriends.setVisibility(
                selected == R.id.noteAudienceCloseFriends ? View.VISIBLE : View.GONE);
        if (selected == R.id.noteAudienceFriends) {
            form.noteAudienceHint.setVisibility(View.GONE);
            return;
        }
        if (selected == R.id.noteAudienceCloseFriends) {
            form.noteAudienceHint.setText(R.string.notes_close_friends_hint);
        } else {
            form.noteAudienceHint.setText(selected == R.id.noteAudienceEveryone
                    ? R.string.notes_everyone_hint : R.string.notes_legacy_audience);
        }
        form.noteAudienceHint.setVisibility(View.VISIBLE);
    }

    private <T> void changeEditor(AlertDialog editor, DialogNoteFormBinding form,
                                  Function<SessionBoundRequest, Call<T>> action) {
        beginEditorRequest(form, editor);
        form.noteInputLayout.setError(null);
        request(action, ignored -> {
            clearPendingDraftState();
            editor.dismiss();
            refresh();
        }, message -> {
            boolean canRetry = message != R.string.notes_conflict;
            endEditorRequest(form, editor, canRetry);
            setError(form, message);
            if (message == R.string.notes_conflict) {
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
            MaterialAlertDialogBuilder previewBuilder = new MaterialAlertDialogBuilder(host.requireContext())
                    .setTitle(note.displayName)
                    .setMessage(previewText(note))
                    .setPositiveButton(R.string.notes_close, null)
                    .setNeutralButton(R.string.notes_report, null);
            String photoUrl = AppConfig.absoluteMediaUrl(note.imageUrl);
            if (photoUrl != null) {
                int pad = host.getResources().getDimensionPixelSize(R.dimen.space_md);
                int photoHeight = (int) (160 * host.getResources().getDisplayMetrics().density);
                ImageView photo = new ImageView(host.requireContext());
                photo.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, photoHeight));
                photo.setPadding(pad, pad, pad, 0);
                photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
                photo.setContentDescription(host.getString(R.string.notes_photo_cd));
                Glide.with(photo).load(photoUrl).centerCrop().into(photo);
                previewBuilder.setView(photo);
            }
            AlertDialog preview = track(previewBuilder.show());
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
        reply(note, "", null);
    }

    private void reply(NotesApi.Note note, @Nullable String initialText, @Nullable String initialKey) {
        pendingReply = null;
        savedReplySnapshot = null;
        preserveReplySnapshotOnDismiss = false;
        DialogNoteFormBinding form = newForm(R.string.notes_reply_hint, false);
        String restoredText = initialText == null ? "" : initialText;
        form.noteInput.setText(restoredText);
        form.noteInput.setSelection(form.noteInput.length());
        String photoUrl = AppConfig.absoluteMediaUrl(note.imageUrl);
        if (photoUrl != null) {
            form.noteContextPhoto.setVisibility(View.VISIBLE);
            Glide.with(form.noteContextPhoto).load(photoUrl).centerCrop().into(form.noteContextPhoto);
        } else {
            form.noteContextPhoto.setVisibility(View.GONE);
        }
        form.noteContext.setVisibility(View.VISIBLE);
        form.noteContext.setText(note.text);
        AlertDialog composer = track(new MaterialAlertDialogBuilder(host.requireContext())
                .setTitle(host.getString(R.string.notes_reply_title, note.displayName))
                .setView(form.getRoot())
                .setNegativeButton(R.string.notes_cancel, null)
                .setNeutralButton(R.string.notes_report, null)
                .setPositiveButton(R.string.notes_send_reply, null)
                .show());
        FormDialogs.fitScrollableContent(composer, form.getRoot());
        composer.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(ignored -> reportNote(note));
        composer.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(note.reportVersion == null ? View.GONE : View.VISIBLE);
        replyForm = form;
        replyNoteId = note.id;
        ReplyDraft draft = initialKey == null && restoredText.isEmpty()
                ? new ReplyDraft() : new ReplyDraft(restoredText, initialKey);
        replyDraft = draft;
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
                    savedReplySnapshot = null;
                    preserveReplySnapshotOnDismiss = false;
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
                editorBusy = false;
                composerForm = null;
                composerNote = null;
                replyForm = null;
                replyNoteId = null;
                replyDraft = null;
                previewNoteId = null;
                if (preserveReplySnapshotOnDismiss) {
                    preserveReplySnapshotOnDismiss = false;
                } else {
                    savedReplySnapshot = null;
                }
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
        if (closeFriendsDialog != null) {
            closeFriendsDialog.dismiss();
            closeFriendsDialog = null;
        }
        if (confirmDialog != null) {
            confirmDialog.dismiss();
            confirmDialog = null;
        }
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
        view.notesHeading.setVisibility(View.VISIBLE);
        view.notesWrite.setVisibility(View.GONE);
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

    public static final class ReplyDraft {
        private String text;
        private String key;

        public ReplyDraft() {}

        public ReplyDraft(@Nullable String text, @Nullable String key) {
            this.text = text;
            this.key = key;
        }

        public String keyFor(String draftText) {
            if (!draftText.equals(text) || key == null) {
                text = draftText;
                key = UUID.randomUUID().toString();
            }
            return key;
        }

        @Nullable
        public String currentKey() {
            return key;
        }
    }
}
