package com.nexachat.feature.ask.repository;

import androidx.annotation.Nullable;
import com.nexachat.core.network.client.SessionEvents;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.feature.ask.model.AskTurn;
/**
 * Session-scoped, in-memory retention of ask sheet threads keyed by conversation id.
 * Closing the sheet snapshots its thread here so reopening the sheet in the same session
 * restores the earlier questions and answers instead of starting blank. Entries are
 * memory-only: process death drops them, and any session boundary (logout, re-login,
 * reauthentication) wipes everything so one account never sees another account's thread.
 */
@Singleton
public final class AskThreadStore {
    private static final int MAX_RETAINED_THREADS = 20;

    private final Map<String, Snapshot> threads = new LinkedHashMap<>(16, 0.75f, false);
    private final FlowableProcessor<Long> boundaries = PublishProcessor.<Long>create().toSerialized();
    private long generation;
    private boolean available = true;
    // The store is a process singleton, matching the lifetime of these subscriptions.
    private final CompositeDisposable sessionSubscriptions = new CompositeDisposable();

    @Inject
    public AskThreadStore(SessionEvents sessionEvents) {
        Objects.requireNonNull(sessionEvents, "sessionEvents");
        sessionSubscriptions.add(sessionEvents.getEvents().subscribe(this::onSessionEvent));
        sessionSubscriptions.add(sessionEvents.getLifecycleEvents().subscribe(this::onSessionEvent));
    }

    private void onSessionEvent(SessionEvents.Event event) {
        if (event instanceof SessionEvents.Event.SessionClosing
                || event instanceof SessionEvents.Event.LoggedOut
                || event instanceof SessionEvents.Event.ReauthenticationRequired
                || event instanceof SessionEvents.Event.SessionAvailable) {
            long changed;
            synchronized (this) {
                threads.clear();
                available = event instanceof SessionEvents.Event.SessionAvailable;
                changed = ++generation;
            }
            boundaries.onNext(changed);
        }
    }

    public Flowable<Long> boundaries() {
        return boundaries;
    }

    public synchronized boolean isCurrent(long expectedGeneration) {
        return available && generation == expectedGeneration;
    }

    /**
     * Retains the thread for one conversation. A blank draft with no turns removes the
     * entry instead, so a fresh conversation never restores an empty snapshot.
     */
    public synchronized void save(
            @Nullable String conversationId,
            @Nullable String draft,
            @Nullable List<AskTurn> turns,
            long expectedGeneration,
            long operationBoundary) {
        if (!isCurrent(expectedGeneration) || conversationId == null || conversationId.trim().isEmpty()) {
            return;
        }
        String safeDraft = draft == null ? "" : draft;
        List<AskTurn> safeTurns = turns == null || turns.isEmpty()
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(turns));
        if (safeTurns.isEmpty() && safeDraft.trim().isEmpty()) {
            threads.remove(conversationId);
            return;
        }
        threads.remove(conversationId);
        threads.put(conversationId, new Snapshot(operationBoundary, safeDraft, safeTurns));
        while (threads.size() > MAX_RETAINED_THREADS) {
            String eldest = threads.keySet().iterator().next();
            threads.remove(eldest);
        }
    }

    /** Binds the sheet and retained state to the same login boundary. */
    public synchronized Binding bind(@Nullable String conversationId, long operationBoundary) {
        Snapshot snapshot = available && conversationId != null ? threads.get(conversationId) : null;
        return new Binding(generation,
                snapshot != null && snapshot.operationBoundary == operationBoundary ? snapshot : null);
    }

    public record Binding(long generation, @Nullable Snapshot snapshot) { }

    public record Snapshot(long operationBoundary, String draft, List<AskTurn> turns) { }
}
