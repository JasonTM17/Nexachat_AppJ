package com.nexachat.data.repository;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.dao.MessageTranslationDao;
import com.nexachat.core.network.api.TranslateApi;
import com.nexachat.core.network.dto.TranslatePrefsDto;
import com.nexachat.core.network.dto.TranslateRequest;
import com.nexachat.core.network.dto.TranslateResponseDto;
import com.nexachat.core.network.dto.TranslationGlossaryDto;
import com.nexachat.core.network.dto.UpdateTranslatePrefsRequest;
import io.reactivex.rxjava3.core.Maybe;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.Test;
import retrofit2.Call;
import com.nexachat.data.support.SessionOperationTracker;
public final class TranslationRepositoryTest {
    @Test
    public void socketTimeoutHasADifferentErrorFromNetworkFailure() throws IOException {
        assertSame(ApiError.Timeout.INSTANCE, translateWith(new SocketTimeoutException()));
        assertTrue(translateWith(new UnknownHostException()) instanceof ApiError.Network);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void glossaryAndPrefsEndpointsCancelOnSessionInvalidation() {
        TranslateApi api = mock(TranslateApi.class);
        when(api.getGlossary("c1")).thenReturn(mock(Call.class));
        when(api.putGlossary(eq("c1"), any(TranslationGlossaryDto.class))).thenReturn(mock(Call.class));
        when(api.getPrefs("c1")).thenReturn(mock(Call.class));
        when(api.updatePrefs(eq("c1"), any(UpdateTranslatePrefsRequest.class))).thenReturn(mock(Call.class));

        SessionOperationTracker tracker = new SessionOperationTracker();
        TranslationRepository repository = new TranslationRepository(
                api, mock(MessageTranslationDao.class), mock(MessageDao.class), tracker);
        tracker.invalidate();

        assertCancels(repository.getGlossary("c1"));
        assertCancels(repository.putGlossary("c1", List.of()));
        assertCancels(repository.getPrefs("c1"));
        assertCancels(repository.setPrefs("c1", true, "vi"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void deletedAndExpiredMessagesNeverReachTranslationNetworkOrCache() throws IOException {
        TranslateApi api = mock(TranslateApi.class);
        MessageTranslationDao translationDao = mock(MessageTranslationDao.class);
        MessageDao messageDao = mock(MessageDao.class);

        MessageEntity deleted = mock(MessageEntity.class);
        when(deleted.getId()).thenReturn("m-deleted");
        when(deleted.getDeletedAtEpochMs()).thenReturn(1_700_000_000_000L);
        when(deleted.getChangeVersion()).thenReturn(2L);

        MessageEntity expired = mock(MessageEntity.class);
        when(expired.getId()).thenReturn("m-expired");
        when(expired.getExpiresAtEpochMs()).thenReturn(System.currentTimeMillis() - 5_000L);
        when(expired.getChangeVersion()).thenReturn(3L);

        MessageEntity active = mock(MessageEntity.class);
        when(active.getId()).thenReturn("m-active");
        when(active.getConversationId()).thenReturn("c1");
        when(active.getChangeVersion()).thenReturn(1L);

        when(messageDao.byId("m-deleted")).thenReturn(Maybe.just(deleted));
        when(messageDao.byId("m-expired")).thenReturn(Maybe.just(expired));
        when(messageDao.byIds(List.of("m-deleted", "m-expired")))
                .thenReturn(io.reactivex.rxjava3.core.Single.just(List.of(deleted, expired)));
        when(messageDao.byIds(List.of("m-deleted", "m-active")))
                .thenReturn(io.reactivex.rxjava3.core.Single.just(List.of(deleted, active)));

        @SuppressWarnings("unchecked")
        Call<com.nexachat.core.network.dto.TranslateBatchResponse> batchCall = mock(Call.class);
        when(batchCall.execute()).thenReturn(retrofit2.Response.success(
                new com.nexachat.core.network.dto.TranslateBatchResponse(List.of())));
        when(api.translateBatch(eq("c1"), any())).thenReturn(batchCall);

        TranslationRepository repository = new TranslationRepository(api, translationDao, messageDao);

        Result<?> delResult = repository.translate("m-deleted", "vi").blockingGet();
        assertTrue(delResult instanceof Result.Failure);
        Result<?> expResult = repository.translate("m-expired", "vi").blockingGet();
        assertTrue(expResult instanceof Result.Failure);

        org.mockito.Mockito.verify(api, org.mockito.Mockito.never()).translate(any(), any());
        org.mockito.Mockito.verify(translationDao, org.mockito.Mockito.never()).find(any(), eq(2L), any());

        Result<com.nexachat.core.network.dto.TranslateBatchResponse> allBlocked =
                repository.translateBatch("c1", List.of("m-deleted", "m-expired"), "vi").blockingGet();
        assertTrue(allBlocked instanceof Result.Success);
        org.mockito.Mockito.verify(api, org.mockito.Mockito.never()).translateBatch(any(), any());

        repository.translateBatch("c1", List.of("m-deleted", "m-active"), "vi").ignoreElement().blockingAwait();
        org.mockito.Mockito.verify(api).translateBatch(eq("c1"),
                org.mockito.ArgumentMatchers.argThat(req ->
                        req.getMessageIds() != null && req.getMessageIds().equals(List.of("m-active"))));
    }

    private static void assertCancels(io.reactivex.rxjava3.core.Single<?> single) {
        try {
            single.blockingGet();
            fail("Expected CancellationException after session invalidation");
        } catch (RuntimeException expected) {
            Throwable cause = expected.getCause() != null ? expected.getCause() : expected;
            assertTrue("Expected CancellationException, got " + expected,
                    expected instanceof CancellationException || cause instanceof CancellationException);
        }
    }

    private static ApiError translateWith(IOException failure) throws IOException {
        TranslateApi api = mock(TranslateApi.class);
        MessageTranslationDao translationDao = mock(MessageTranslationDao.class);
        MessageDao messageDao = mock(MessageDao.class);
        MessageEntity message = mock(MessageEntity.class);
        when(message.getId()).thenReturn("message");
        when(message.getChangeVersion()).thenReturn(4L);
        when(messageDao.byId("message")).thenReturn(Maybe.just(message));
        when(translationDao.find("message", 4L, "vi")).thenReturn(Maybe.empty());
        @SuppressWarnings("unchecked")
        Call<TranslateResponseDto> call = mock(Call.class);
        when(api.translate(eq("message"), any(TranslateRequest.class))).thenReturn(call);
        when(call.execute()).thenThrow(failure);

        TranslationRepository repository = new TranslationRepository(api, translationDao, messageDao);
        Result<?> result = repository.translate("message", "vi").blockingGet();
        return ((Result.Failure<?>) result).getError();
    }
}
