package com.nexachat.feature.update;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexachat.feature.feed.FeedApi;
import com.nexachat.feature.feed.dto.FeedSocialConfigDto;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;

public final class UpdateCheckCancellationTest {
    private final FeedApi api = mock(FeedApi.class);
    @SuppressWarnings("unchecked")
    private final Call<FeedSocialConfigDto> call = mock(Call.class);

    @Test
    public void leavingDuringRequestCancelsCallAndContainsLateTimeout() throws IOException {
        List<Throwable> globalErrors = new ArrayList<>();
        var previous = RxJavaPlugins.getErrorHandler();
        TestObserver<Response<FeedSocialConfigDto>> observer = new TestObserver<>();
        when(api.getSocialConfig()).thenReturn(call);
        when(call.execute()).thenAnswer(invocation -> {
            observer.dispose();
            throw new SocketTimeoutException("offline");
        });
        try {
            RxJavaPlugins.setErrorHandler(globalErrors::add);
            AppUpdateCoordinator.fetchConfig(api).subscribe(observer);
            verify(call).cancel();
            observer.assertNoValues().assertNotComplete().assertNoErrors();
            assertTrue(globalErrors.toString(), globalErrors.isEmpty());
        } finally {
            RxJavaPlugins.setErrorHandler(previous);
        }
    }

    @Test
    public void activeCheckReceivesTimeout() throws IOException {
        SocketTimeoutException timeout = new SocketTimeoutException("offline");
        when(api.getSocialConfig()).thenReturn(call);
        when(call.execute()).thenThrow(timeout);
        AppUpdateCoordinator.fetchConfig(api).test().assertError(timeout).assertNoValues();
    }
}
