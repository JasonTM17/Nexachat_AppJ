package com.nexachat.notification.policy;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import org.junit.Test;
public final class SocialActivityEventsTest {

    @Test
    public void onlyActivityCreatedEventsAreExposed() {
        PublishProcessor<ChatEvent> all = PublishProcessor.create();
        RealtimeSession session = mock(RealtimeSession.class);
        when(session.getEvents()).thenReturn(all);
        SocialActivityEvents events = new SocialActivityEvents(session);

        TestSubscriber<ChatEvent.ActivityCreated> observer = events.events().test();
        all.onNext(new ChatEvent.Presence("u-1", true, null));
        ChatEvent.ActivityCreated request = new ChatEvent.ActivityCreated(
                "act-1", "FRIEND_REQUEST", "u-2", "Lan", null, "u-1", null, null);
        all.onNext(request);
        all.onNext(new ChatEvent.Unknown("FUTURE_EVENT", null));

        observer.assertValueCount(1);
        assertEquals("act-1", observer.values().get(0).id());
        assertEquals("FRIEND_REQUEST", observer.values().get(0).kind());
        observer.assertNoErrors();
    }
}
