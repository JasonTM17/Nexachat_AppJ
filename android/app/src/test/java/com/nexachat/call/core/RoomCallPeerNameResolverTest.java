package com.nexachat.call.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import io.reactivex.rxjava3.core.Maybe;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Provider;
import org.junit.Test;
/** Ensures Room stays out of Application injection until an incoming caller name is resolved. */
public final class RoomCallPeerNameResolverTest {

    @Test
    public void providerIsNotResolvedAtConstructionOrWithoutCallback() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        AtomicInteger resolutions = new AtomicInteger();
        Provider<ConversationDao> provider = () -> {
            resolutions.incrementAndGet();
            return mock(ConversationDao.class);
        };

        RoomCallPeerNameResolver resolver = new RoomCallPeerNameResolver(context, provider);

        assertEquals(0, resolutions.get());
        resolver.resolve("conversation-1", "peer-1", null);
        assertEquals(0, resolutions.get());
    }

    @Test
    public void resolveLoadsDaoLazilyOnTheCallerThread() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        ConversationDao dao = mock(ConversationDao.class);
        when(dao.byId("conversation-1")).thenReturn(Maybe.empty());
        AtomicInteger resolutions = new AtomicInteger();
        Provider<ConversationDao> provider = () -> {
            resolutions.incrementAndGet();
            return dao;
        };
        RoomCallPeerNameResolver resolver = new RoomCallPeerNameResolver(context, provider);

        AtomicReference<String> resolved = new AtomicReference<>("unset");
        resolver.resolve("conversation-1", "peer-1", resolved::set);

        assertEquals(1, resolutions.get());
        assertNull(resolved.get());
        verify(dao).byId("conversation-1");
    }

    @Test
    public void directConversationRowStillResolvesDisplayName() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        ConversationDao dao = mock(ConversationDao.class);
        ConversationEntity row = mock(ConversationEntity.class);
        when(row.getType()).thenReturn("DIRECT");
        when(row.getOtherUserId()).thenReturn("peer-1");
        when(row.getOtherUserName()).thenReturn("Lan");
        when(dao.byId("conversation-1")).thenReturn(Maybe.just(row));
        RoomCallPeerNameResolver resolver = new RoomCallPeerNameResolver(context, dao);

        AtomicReference<String> resolved = new AtomicReference<>();
        resolver.resolve("conversation-1", "peer-1", resolved::set);

        assertEquals("Lan", resolved.get());
        verify(dao, never()).byId("conversation-2");
    }
}
