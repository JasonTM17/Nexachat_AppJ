package com.nexachat.data;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.MessageDao;
import com.nexachat.core.database.MessageEntity;
import com.nexachat.core.database.MessageTranslationDao;
import com.nexachat.core.network.TranslateApi;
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
