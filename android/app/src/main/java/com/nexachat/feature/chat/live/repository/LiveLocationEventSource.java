package com.nexachat.feature.chat.live.repository;

import androidx.annotation.NonNull;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.data.support.TimeAndJwt;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.feature.chat.live.service.LiveLocationTracker;
/**
 * Feeds the ephemeral live-location view from the durable STOMP stream and owns
 * the tracker it fills, so whoever injects the tracker also starts the feed —
 * no screen has to remember to wire the two together. Frames are never
 * persisted, and expiry is judged against the frame's server timestamp so a
 * skewed device clock cannot resurrect an ended session.
 */
@Singleton
public final class LiveLocationEventSource {

    private final LiveLocationTracker tracker = new LiveLocationTracker();
    private final CompositeDisposable subscriptions = new CompositeDisposable();

    @Inject
    public LiveLocationEventSource(@NonNull RealtimeSession session) {
        subscriptions.add(session.getEvents()
                .ofType(ChatEvent.LocationLiveUpdated.class)
                .subscribe(event -> tracker.onFrame(event.getConversationId(), event.getFrame(),
                        TimeAndJwt.isoToEpochMs(event.getServerTs()))));
    }

    /** The view of who is sharing right now, per conversation. */
    @NonNull
    public LiveLocationTracker tracker() {
        return tracker;
    }

    /** Stops consuming frames, e.g. when the signed-in session is torn down. */
    public void close() {
        subscriptions.clear();
    }
}
