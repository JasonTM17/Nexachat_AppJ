package com.nexachat.feature.update;

import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feature.feed.api.FeedApi;
import com.nexachat.feature.feed.dto.FeedSocialConfigDto;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.feature.update.service.AppUpdateCoordinator;
public final class UpdateCheckCancellationTest {
    private final FeedApi api = mock(FeedApi.class);
    @SuppressWarnings("unchecked")
    private final Call<FeedSocialConfigDto> call = mock(Call.class);

    @Test
    public void leavingDuringRequestCancelsCallAndContainsLateTimeout() throws IOException {
        // RxJavaPlugins' error handler is JVM-global and earlier tests can leave background Rx workers
        // that report unrelated failures here; assert on this request's timeout instance specifically.
        List<Throwable> globalErrors = new CopyOnWriteArrayList<>();
        SocketTimeoutException timeout = new SocketTimeoutException("offline-" + System.nanoTime());
        var previous = RxJavaPlugins.getErrorHandler();
        TestObserver<Response<FeedSocialConfigDto>> observer = new TestObserver<>();
        when(api.getSocialConfig()).thenReturn(call);
        when(call.execute()).thenAnswer(invocation -> {
            observer.dispose();
            throw timeout;
        });
        try {
            RxJavaPlugins.setErrorHandler(globalErrors::add);
            AppUpdateCoordinator.fetchConfig(api).subscribe(observer);
            verify(call).cancel();
            observer.assertNoValues().assertNotComplete().assertNoErrors();
            assertFalse(
                    "cancelled timeout escaped to RxJavaPlugins: " + globalErrors,
                    globalErrors.stream().anyMatch(error -> causedBy(error, timeout)));
        } finally {
            RxJavaPlugins.setErrorHandler(previous);
        }
    }

    private static boolean causedBy(Throwable error, Throwable cause) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 64; depth++) {
            if (current == cause) return true;
            Throwable next = current.getCause();
            current = next == current ? null : next;
        }
        return false;
    }

    @Test
    public void activeCheckReceivesTimeout() throws IOException {
        SocketTimeoutException timeout = new SocketTimeoutException("offline");
        when(api.getSocialConfig()).thenReturn(call);
        when(call.execute()).thenThrow(timeout);
        AppUpdateCoordinator.fetchConfig(api).test().assertError(timeout).assertNoValues();
    }
}
