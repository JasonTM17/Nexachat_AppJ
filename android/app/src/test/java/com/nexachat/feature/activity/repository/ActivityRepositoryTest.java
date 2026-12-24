package com.nexachat.feature.activity.repository;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.util.List;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.feature.activity.api.ActivityApi;
import com.nexachat.feature.activity.dto.ActivityDto;
@SuppressWarnings("unchecked")
public final class ActivityRepositoryTest {
    private final ActivityApi api = mock(ActivityApi.class);
    private final ActivityRepository repository = new ActivityRepository(api);

    @Test public void mapsSnapshotAndIgnoresRowsWithoutIdentity() throws Exception {
        ActivityDto.ActivityItem dto = new ActivityDto.ActivityItem();
        dto.id = "id";
        dto.actorName = "Minh";
        ActivityDto.ActivityPage body = new ActivityDto.ActivityPage();
        body.items = List.of(dto, new ActivityDto.ActivityItem());
        body.nextCursor = "next";
        body.unreadCount = 1;
        Call<ActivityDto.ActivityPage> call = mock(Call.class);
        when(api.list(30, "cursor")).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(body));
        ActivityRepository.Page page = repository.page("cursor").blockingGet();
        dto.actorName = "Changed";
        assertEquals(1, page.rows().size());
        assertEquals("Minh", page.rows().get(0).actorName());
        assertEquals("next", page.nextCursor());
        assertEquals(1, page.unreadCount());
    }

    @Test public void emptyBodyIsNotAnEmptyInbox() throws Exception {
        Call<ActivityDto.ActivityPage> call = mock(Call.class);
        when(api.list(30, null)).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(null));
        repository.page(null).test().awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
                .assertError(IllegalStateException.class);
    }

    @Test public void blankIdCannotBecomeAnAllReadRequest() throws Exception {
        repository.markRead(" ").test().assertError(IllegalArgumentException.class);
        verifyNoInteractions(api);
        Call<ActivityDto.UnreadCount> call = mock(Call.class);
        when(api.markRead(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(new ActivityDto.UnreadCount()));
        repository.markRead("a").blockingAwait();
        repository.markAllRead().blockingAwait();
        ArgumentCaptor<ActivityDto.MarkReadRequest> captured = ArgumentCaptor.forClass(ActivityDto.MarkReadRequest.class);
        verify(api, times(2)).markRead(captured.capture());
        assertEquals(List.of("a"), captured.getAllValues().get(0).ids);
        assertNull(captured.getAllValues().get(1).ids);
    }

    @Test public void acceptAndDeclineRouteSeparatelyAndOfflineFailurePropagates() throws Exception {
        Call<Void> accept = mock(Call.class);
        Call<Void> decline = mock(Call.class);
        when(api.acceptFriend("peer")).thenReturn(accept);
        when(api.declineFriend("peer")).thenReturn(decline);
        when(accept.execute()).thenReturn(Response.success(null));
        when(decline.execute()).thenThrow(new java.io.IOException());
        repository.respond("peer", true).blockingAwait();
        repository.respond("peer", false).test().awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
                .assertError(IllegalStateException.class);
        verify(accept).execute();
        verify(decline).execute();
    }
}
