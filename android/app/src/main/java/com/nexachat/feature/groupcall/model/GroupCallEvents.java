package com.nexachat.feature.groupcall.model;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.ConversationInboxDto;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
/**
 * In-memory live registry of active group calls across conversations.
 * Updated from inbox refreshes, STOMP {@code GROUP_CALL_UPDATED} events, and
 * FCM pushes; cleared on logout or session change (no Room migration needed).
 */
@Singleton
public final class GroupCallEvents {

    public record IncomingGroupCall(
            @NonNull String conversationId,
            @Nullable String groupName,
            @Nullable String starterUserId,
            @Nullable String starterName,
            boolean video,
            int participants,
            long startedAtMs,
            long sessionEpoch) {
    }

    @Nullable private final Context appContext;
    @Nullable private final TokenRefresher tokenRefresher;
    private final BehaviorProcessor<Map<String, GroupCallActiveDto>> activeCalls =
            BehaviorProcessor.createDefault(Collections.emptyMap());
    private final PublishProcessor<IncomingGroupCall> incomingAlerts = PublishProcessor.create();
    private final AtomicReference<String> activeRoomConversationId = new AtomicReference<>(null);
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final Object lock = new Object();
    private final Map<String, GroupCallActiveDto> current = new LinkedHashMap<>();

    @Inject
    public GroupCallEvents(
            @ApplicationContext @NonNull Context context,
            @NonNull RealtimeSession realtimeSession,
            @NonNull SessionEvents sessionEvents,
            @NonNull TokenRefresher tokenRefresher) {
        this.appContext = context.getApplicationContext();
        this.tokenRefresher = tokenRefresher;
        disposables.add(realtimeSession.getEvents()
                .filter(event -> event instanceof ChatEvent.GroupCallUpdated)
                .cast(ChatEvent.GroupCallUpdated.class)
                .subscribe(this::onRealtimeEvent, ignored -> { }));
        disposables.add(sessionEvents.getEvents()
                .mergeWith(sessionEvents.getLifecycleEvents())
                .subscribe(event -> {
                    if (event instanceof SessionEvents.Event.SessionRefreshed) {
                        return;
                    }
                    clearAll();
                }, ignored -> { }));
    }

    @VisibleForTesting
    public GroupCallEvents() {
        this.appContext = null;
        this.tokenRefresher = null;
    }

    @NonNull
    public Flowable<Map<String, GroupCallActiveDto>> observeAll() {
        return activeCalls.onBackpressureLatest();
    }

    @NonNull
    public Flowable<GroupCallActiveDto> observe(@NonNull String conversationId) {
        return activeCalls
                .onBackpressureLatest()
                .map(map -> {
                    GroupCallActiveDto dto = map.get(conversationId);
                    return dto != null ? dto : new GroupCallActiveDto(false, 0, false);
                })
                .distinctUntilChanged((a, b) ->
                        a.isActive() == b.isActive()
                                && a.getParticipants() == b.getParticipants()
                                && a.isVideo() == b.isVideo());
    }

    @NonNull
    public Flowable<IncomingGroupCall> observeIncomingAlerts() {
        return incomingAlerts.onBackpressureBuffer(16);
    }

    @Nullable
    public GroupCallActiveDto get(@Nullable String conversationId) {
        if (conversationId == null) return null;
        synchronized (lock) {
            return current.get(conversationId);
        }
    }

    @NonNull
    public Map<String, GroupCallActiveDto> snapshot() {
        synchronized (lock) {
            return Map.copyOf(current);
        }
    }

    public void enterRoom(@NonNull String conversationId) {
        activeRoomConversationId.set(conversationId);
    }

    public void leaveRoom(@Nullable String conversationId) {
        if (conversationId == null) {
            activeRoomConversationId.set(null);
        } else {
            activeRoomConversationId.compareAndSet(conversationId, null);
        }
    }

    public boolean isInRoom() {
        return activeRoomConversationId.get() != null;
    }

    public boolean isInRoom(@Nullable String conversationId) {
        return conversationId != null && Objects.equals(conversationId, activeRoomConversationId.get());
    }

    public void applyInboxSnapshot(@Nullable List<ConversationInboxDto> items, boolean firstPage) {
        synchronized (lock) {
            if (firstPage) {
                current.clear();
            }
            if (items != null) {
                for (ConversationInboxDto dto : items) {
                    if (dto == null || dto.getId() == null) continue;
                    int count = dto.resolvedActiveCallParticipants();
                    if ("GROUP".equalsIgnoreCase(dto.getType()) && count > 0) {
                        current.put(dto.getId(),
                                new GroupCallActiveDto(true, count, dto.resolvedActiveCallVideo()));
                    } else if (!firstPage) {
                        current.remove(dto.getId());
                    }
                }
            }
            activeCalls.onNext(Map.copyOf(current));
        }
    }

    public void updateCall(
            @NonNull String conversationId,
            boolean active,
            int participants,
            boolean video) {
        synchronized (lock) {
            if (active && participants > 0) {
                current.put(conversationId, new GroupCallActiveDto(true, participants, video));
            } else {
                current.remove(conversationId);
            }
            activeCalls.onNext(Map.copyOf(current));
        }
    }

    public void emitIncoming(@NonNull IncomingGroupCall alert) {
        incomingAlerts.onNext(alert);
    }

    @VisibleForTesting
    public void onRealtimeEvent(@NonNull ChatEvent.GroupCallUpdated event) {
        String convId = event.conversationId();
        if (convId == null || convId.isBlank()) return;
        boolean live = event.active() && event.participants() > 0 && !event.ended();
        updateCall(convId, live, event.participants(), event.video());
        if (!live) {
            if (appContext != null) {
                GroupCallNotifications.cancelIncoming(appContext, convId);
            }
            return;
        }
        if (event.started()) {
            long epoch = tokenRefresher != null ? tokenRefresher.sessionEpoch() : 0L;
            emitIncoming(new IncomingGroupCall(
                    convId,
                    event.groupName(),
                    event.starterUserId(),
                    event.starterName(),
                    event.video(),
                    event.participants(),
                    event.startedAtMs() > 0L ? event.startedAtMs() : System.currentTimeMillis(),
                    epoch));
        }
    }

    public void clearAll() {
        synchronized (lock) {
            current.clear();
            activeCalls.onNext(Collections.emptyMap());
        }
        activeRoomConversationId.set(null);
        if (appContext != null) {
            GroupCallNotifications.clearAllIncoming(appContext);
        }
    }
}
