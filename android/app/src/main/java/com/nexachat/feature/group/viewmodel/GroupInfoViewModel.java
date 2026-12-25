package com.nexachat.feature.group.viewmodel;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.nexachat.feature.groupcall.model.GroupCallDiscoveryPolicy;
import com.nexachat.feature.groupcall.model.GroupCallEvents;
import com.nexachat.feature.groupcall.model.GroupCallRealtimeCadence;
import java.util.List;
import java.util.concurrent.TimeUnit;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;
import com.nexachat.feature.group.dto.GroupInfoDto;
import com.nexachat.feature.group.repository.GroupInfoRepository;
/** Member-only group settings. Private aggregates stay out of the shared conversation record. */
@HiltViewModel
public final class GroupInfoViewModel extends ViewModel {
    private static final String KEY_DESCRIPTION_EDITOR_OPEN = "groupInfoDescriptionEditorOpen";
    private static final String KEY_DESCRIPTION_DRAFT = "groupInfoDescriptionDraft";

    private final SavedStateHandle state;
    private final String id;
    private final MessageRepository messages;
    private final MutableLiveData<List<ChatMessage>> pins = new MutableLiveData<>(List.of());

    public LiveData<List<ChatMessage>> pins() { return pins; }
    private final GroupInfoRepository groups;
    private final ConversationRepository conversations;
    @Nullable private final GroupCallEvents groupCallEvents;
    @Nullable private final Flowable<Boolean> realtimeOpen;
    @Nullable private final Flowable<ChatEvent> realtimeEvents;
    private final GroupCallRealtimeCadence realtimeCadence = new GroupCallRealtimeCadence();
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
    private long tickerIntervalMs = GroupCallDiscoveryPolicy.POLL_INTERVAL_MS;
    @Nullable private Disposable pollTicker;
    // One poll in flight at a time: each tick replaces the previous settled request
    // instead of retaining every poll in the long-lived realtime subscription bag.
    @Nullable private SerialDisposable activeCallRequest;

    @Inject
    public GroupInfoViewModel(SavedStateHandle state, GroupInfoRepository groups,
                              ConversationRepository conversations, MessageRepository messages,
                              GroupCallEvents groupCallEvents, RealtimeSession realtimeSession) {
        this(state, groups, conversations, messages, groupCallEvents,
                realtimeSession.getIsOpen(), realtimeSession.getEvents());
    }

    /** Fallback-only constructor for tests and callers without a STOMP connection. */
    public GroupInfoViewModel(SavedStateHandle state, GroupInfoRepository groups,
                       ConversationRepository conversations, MessageRepository messages) {
        this(state, groups, conversations, messages, null, null, null);
    }

    @VisibleForTesting
    public GroupInfoViewModel(SavedStateHandle state, GroupInfoRepository groups,
                       ConversationRepository conversations, MessageRepository messages,
                       @Nullable GroupCallEvents groupCallEvents,
                       @Nullable Flowable<Boolean> realtimeOpen) {
        this(state, groups, conversations, messages, groupCallEvents, realtimeOpen, null);
    }

    @VisibleForTesting
    public GroupInfoViewModel(SavedStateHandle state, GroupInfoRepository groups,
                       ConversationRepository conversations, MessageRepository messages,
                       @Nullable GroupCallEvents groupCallEvents,
                       @Nullable Flowable<Boolean> realtimeOpen,
                       @Nullable Flowable<ChatEvent> realtimeEvents) {
        this.state = state;
        this.messages = messages;
        id = state.get("conversationId");
        this.groups = groups;
        this.conversations = conversations;
        this.groupCallEvents = groupCallEvents;
        this.realtimeOpen = realtimeOpen;
        this.realtimeEvents = realtimeEvents;
        if (id == null || id.isBlank()) return;
        work.add(messages.pinsFlow(id).distinctUntilChanged().observeOn(AndroidSchedulers.mainThread())
                .subscribe(pins::setValue, error -> pins.setValue(List.of())));
        work.add(conversations.conversationFlow(id)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(value -> conversation.setValue(value.orElse(null)),
                        error -> loadFailed.setValue(true)));
    }

    public LiveData<GroupInfoDto> info() { return info; }
    public LiveData<ConversationSummary> conversation() { return conversation; }
    public LiveData<GroupCallActiveDto> activeCall() { return activeCall; }
    public LiveData<Boolean> busy() { return busy; }
    public LiveData<Boolean> loadFailed() { return loadFailed; }
    public LiveData<Boolean> saveFailed() { return saveFailed; }
    public void acknowledgeError() { saveFailed.setValue(false); }

    public void refresh() {
        if (id == null || id.isBlank() || Boolean.TRUE.equals(busy.getValue())) return;
        loadFailed.setValue(false);
        run(groups.load(id), true);
        work.add(messages.refreshPins(id).subscribeOn(Schedulers.io())
                .subscribe(ignored -> {}, error -> pins.postValue(List.of())));
        if (pollingCalls) pollActiveCall();
    }

    /**
     * Refreshes the active room immediately, reconciles every
     * {@link GroupCallDiscoveryPolicy#POLL_INTERVAL_MS} while STOMP is
     * disconnected or absent and every
     * {@link GroupCallDiscoveryPolicy#RECONCILE_INTERVAL_MS} while STOMP is
     * connected, and applies live GROUP_CALL_UPDATED store changes immediately
     * while the screen is visible.
     */
    public void startActiveCallPolling() {
        if (id == null || id.isBlank() || pollingCalls) return;
        pollingCalls = true;
        pollInFlight = false;
        activeCallRequest = new SerialDisposable();
        realtimeCadence.reset();
        tickerIntervalMs = realtimeCadence.currentIntervalMs();
        scheduleTicker(tickerIntervalMs);
        subscribeRealtimeConnection();
        subscribeRealtimeCallEvents();
        pollActiveCall();
    }

    public void stopActiveCallPolling() {
        pollingCalls = false;
        pollInFlight = false;
        tickerIntervalMs = 0L;
        realtimeCadence.reset();
        if (pollTicker != null) {
            pollTicker.dispose();
            pollTicker = null;
        }
        if (activeCallRequest != null) {
            activeCallRequest.dispose();
            activeCallRequest = null;
        }
        polling.clear();
    }

    private void scheduleTicker(long intervalMs) {
        if (pollTicker != null) {
            pollTicker.dispose();
        }
        pollTicker = Observable.interval(
                        intervalMs, intervalMs, TimeUnit.MILLISECONDS, Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ignored -> pollActiveCall(), error -> { });
    }

    private void subscribeRealtimeConnection() {
        if (realtimeOpen == null) return;
        polling.add(realtimeOpen
                .distinctUntilChanged()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onRealtimeConnectionChanged,
                        error -> onRealtimeConnectionChanged(false)));
    }

    private void onRealtimeConnectionChanged(boolean connected) {
        if (!pollingCalls) return;
        GroupCallRealtimeCadence.Step step = realtimeCadence.onConnectionState(connected);
        if (!step.changed()) return;
        if (step.intervalMs() != tickerIntervalMs) {
            tickerIntervalMs = step.intervalMs();
            scheduleTicker(tickerIntervalMs);
        }
        if (step.reconcileNow()) {
            pollActiveCall();
        }
    }

    private void subscribeRealtimeCallEvents() {
        if (groupCallEvents != null) {
            GroupCallActiveDto known = groupCallEvents.get(id);
            if (known != null && known.isActive()) {
                activeCall.setValue(known);
            }
        }
        if (realtimeEvents == null) return;
        polling.add(realtimeEvents
                .filter(event -> event instanceof ChatEvent.GroupCallUpdated updated
                        && id.equals(updated.conversationId()))
                .cast(ChatEvent.GroupCallUpdated.class)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(event -> {
                    if (!pollingCalls) return;
                    boolean live = event.active() && event.participants() > 0 && !event.ended();
                    activeCall.setValue(live
                            ? new GroupCallActiveDto(true, event.participants(), event.video())
                            : GroupCallActiveDto.inactive());
                }, ignored -> { }));
    }

    private void pollActiveCall() {
        if (!pollingCalls || pollInFlight || id == null || id.isBlank()) return;
        SerialDisposable lane = activeCallRequest;
        if (lane == null) return;
        pollInFlight = true;
        lane.set(groups.activeCall(id)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(status -> {
                    pollInFlight = false;
                    if (pollingCalls) activeCall.setValue(status);
                }, error -> pollInFlight = false));
    }

    /** Number of long-lived realtime subscriptions held in the polling bag. */
    @VisibleForTesting
    int pollingDisposableCount() {
        return polling.size();
    }

    public void saveDescription(String value) {
        run(groups.update(id, "description", value.trim()), false);
    }

    public boolean isDescriptionEditorOpen() {
        return Boolean.TRUE.equals(state.get(KEY_DESCRIPTION_EDITOR_OPEN));
    }

    @Nullable
    public String descriptionDraft() {
        return state.get(KEY_DESCRIPTION_DRAFT);
    }

    public void openDescriptionEditor(@Nullable String draft) {
        state.set(KEY_DESCRIPTION_EDITOR_OPEN, true);
        state.set(KEY_DESCRIPTION_DRAFT, draft);
    }

    public void setDescriptionDraft(@Nullable String draft) {
        state.set(KEY_DESCRIPTION_DRAFT, draft);
    }

    public void closeDescriptionEditor() {
        state.set(KEY_DESCRIPTION_EDITOR_OPEN, false);
        state.set(KEY_DESCRIPTION_DRAFT, null);
    }

    public void savePhotos(String value) {
        run(groups.update(id, "savePhotos", value), false);
    }

    public void setTimer(int seconds) {
        run(conversations.setDisappearing(id, seconds), false);
    }

    public void setTheme(@Nullable String key) {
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
        pollInFlight = false;
        tickerIntervalMs = 0L;
        realtimeCadence.reset();
        if (pollTicker != null) {
            pollTicker.dispose();
            pollTicker = null;
        }
        if (activeCallRequest != null) {
            activeCallRequest.dispose();
            activeCallRequest = null;
        }
        work.dispose();
        polling.dispose();
    }
}
