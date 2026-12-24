package com.nexachat.notification.policy;

import androidx.annotation.NonNull;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import io.reactivex.rxjava3.core.Flowable;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Account-scoped realtime source of {@code ACTIVITY_CREATED} events from
 * {@code /user/queue/activity}. Follows the same stream-filtering pattern as
 * the scheduler's inbox event source; session-epoch validity is enforced by
 * {@link RealtimeSession#getEvents()}.
 */
@Singleton
public final class SocialActivityEvents {

    private final RealtimeSession session;

    @Inject
    public SocialActivityEvents(@NonNull RealtimeSession session) {
        this.session = session;
    }

    @NonNull
    public Flowable<ChatEvent.ActivityCreated> events() {
        return session.getEvents()
                .filter(event -> event instanceof ChatEvent.ActivityCreated)
                .map(event -> (ChatEvent.ActivityCreated) event);
    }
}
