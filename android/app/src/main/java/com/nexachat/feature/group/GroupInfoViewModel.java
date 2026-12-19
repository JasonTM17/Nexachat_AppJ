package com.nexachat.feature.group;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.Result;
import com.nexachat.data.ConversationRepository;
import com.nexachat.data.ConversationSummary;
import com.nexachat.data.MessageRepository;
import com.nexachat.data.ChatMessage;
import com.nexachat.feature.groupcall.GroupCallActiveDto;
import com.nexachat.feature.groupcall.GroupCallDiscoveryPolicy;
import java.util.List;
import java.util.concurrent.TimeUnit;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;

/** Member-only group settings. Private aggregates stay out of the shared conversation record. */
@HiltViewModel
public final class GroupInfoViewModel extends ViewModel {
    private static final String KEY_DESCRIPTION_EDITOR_OPEN = "groupInfoDescriptionEditorOpen";
    private static final String KEY_DESCRIPTION_DRAFT = "groupInfoDescriptionDraft";

    private final SavedStateHandle state;
    private final String id;
    private final MessageRepository messages;
    private final MutableLiveData<List<ChatMessage>> pins = new MutableLiveData<>(List.of());

    LiveData<List<ChatMessage>> pins() { return pins; }
    private final GroupInfoRepository groups;
    private final ConversationRepository conversations;
    private final CompositeDisposable work = new CompositeDisposable();
    private final CompositeDisposable polling = new CompositeDisposable();
    private final MutableLiveData<GroupInfoDto> info = new MutableLiveData<>();
    private final MutableLiveData<ConversationSummary> conversation = new MutableLiveData<>();
    private final MutableLiveData<GroupCallActiveDto> activeCall = new MutableLiveData<>();
    private final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> loadFailed = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> saveFailed = new MutableLiveData<>(false);
    private boolean pollingCalls;
    private boolean pollInFlight;
    @Nullable private Disposable pollTicker;

    @Inject
    public GroupInfoViewModel(SavedStateHandle state, GroupInfoRepository groups,
                              ConversationRepository conversations, MessageRepository messages) {
        this.state = state;
        this.messages = messages;
        id = state.get("conversationId");
        this.groups = groups;
        this.conversations = conversations;
        if (id == null || id.isBlank()) return;
        work.add(messages.pinsFlow(id).distinctUntilChanged().observeOn(AndroidSchedulers.mainThread())
                .subscribe(pins::setValue, error -> pins.setValue(List.of())));
        work.add(conversations.conversationFlow(id)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(value -> conversation.setValue(value.orElse(null)),
                        error -> loadFailed.setValue(true)));
    }

    LiveData<GroupInfoDto> info() { return info; }
    LiveData<ConversationSummary> conversation() { return conversation; }
    LiveData<GroupCallActiveDto> activeCall() { return activeCall; }
    LiveData<Boolean> busy() { return busy; }
    LiveData<Boolean> loadFailed() { return loadFailed; }
    LiveData<Boolean> saveFailed() { return saveFailed; }
    void acknowledgeError() { saveFailed.setValue(false); }

    void refresh() {
        if (id == null || id.isBlank() || Boolean.TRUE.equals(busy.getValue())) return;
        loadFailed.setValue(false);
        run(groups.load(id), true);
        work.add(messages.refreshPins(id).subscribeOn(Schedulers.io())
                .subscribe(ignored -> {}, error -> pins.postValue(List.of())));
    }

    /**
     * Refreshes the active room immediately and every
     * {@link GroupCallDiscoveryPolicy#POLL_INTERVAL_MS} while the screen is visible.
     */
    void startActiveCallPolling() {
        if (id == null || id.isBlank() || pollingCalls) return;
        pollingCalls = true;
        pollActiveCall();
        pollTicker = Observable.interval(
                        GroupCallDiscoveryPolicy.POLL_INTERVAL_MS,
                        GroupCallDiscoveryPolicy.POLL_INTERVAL_MS,
                        TimeUnit.MILLISECONDS, Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ignored -> pollActiveCall(), error -> { });
        polling.add(pollTicker);
    }

    void stopActiveCallPolling() {
        pollingCalls = false;
        pollInFlight = false;
        pollTicker = null;
        polling.clear();
    }

    private void pollActiveCall() {
        if (!pollingCalls || pollInFlight || id == null || id.isBlank()) return;
        pollInFlight = true;
        Disposable request = groups.activeCall(id)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(status -> {
                    pollInFlight = false;
                    if (pollingCalls) activeCall.setValue(status);
                }, error -> pollInFlight = false);
        polling.add(request);
    }

    void saveDescription(String value) {
        run(groups.update(id, "description", value.trim()), false);
    }

    boolean isDescriptionEditorOpen() {
        return Boolean.TRUE.equals(state.get(KEY_DESCRIPTION_EDITOR_OPEN));
    }

    @Nullable
    String descriptionDraft() {
        return state.get(KEY_DESCRIPTION_DRAFT);
    }

    void openDescriptionEditor(@Nullable String draft) {
        state.set(KEY_DESCRIPTION_EDITOR_OPEN, true);
        state.set(KEY_DESCRIPTION_DRAFT, draft);
    }

    void setDescriptionDraft(@Nullable String draft) {
        state.set(KEY_DESCRIPTION_DRAFT, draft);
    }

    void closeDescriptionEditor() {
        state.set(KEY_DESCRIPTION_EDITOR_OPEN, false);
        state.set(KEY_DESCRIPTION_DRAFT, null);
    }

    void savePhotos(String value) {
        run(groups.update(id, "savePhotos", value), false);
    }

    void setTimer(int seconds) {
        run(conversations.setDisappearing(id, seconds), false);
    }

    void setTheme(@Nullable String key) {
        ConversationSummary current = conversation.getValue();
        if (current != null) run(conversations.setWallpaper(id, key, current.getWallpaperDim()), false);
    }

    private void run(Single<?> request, boolean loading) {
        if (Boolean.TRUE.equals(busy.getValue())) return;
        busy.setValue(true);
        work.add(request.subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(value -> {
                    if (value instanceof GroupInfoDto details) info.setValue(details);
                    else if (value instanceof Result.Failure<?>) saveFailed.setValue(true);
                    busy.setValue(false);
                }, error -> {
                    busy.setValue(false);
                    if (loading) {
                        info.setValue(null);
                        loadFailed.setValue(true);
                    } else {
                        saveFailed.setValue(true);
                    }
                }));
    }

    @Override protected void onCleared() {
        pollingCalls = false;
        work.dispose();
        polling.dispose();
    }
}
