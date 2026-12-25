package com.nexachat.core.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import androidx.datastore.preferences.core.MutablePreferences;
import androidx.datastore.preferences.core.Preferences;
import androidx.datastore.rxjava3.RxDataStore;
import com.nexachat.core.network.dto.AuthResponse;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.storage.AesGcmTokenCipher;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.TokenCipher;
import com.nexachat.core.storage.TokenStore;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.functions.Function;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.inject.Provider;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Call;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.interceptor.AuthInterceptor;
import com.nexachat.core.network.interceptor.TokenAuthenticator;
/**
 * End-to-end interceptor coverage for the cached access-token path: cold restart
 * loads once, repeated requests avoid decrypt/DataStore, refresh rotation updates
 * the bearer, logout clears it, account switches cannot reuse old tokens, and
 * concurrent requests share one cold load.
 */
public final class AuthInterceptorTokenCacheTest {
    private static final RecallWindowConfig RECALL = new RecallWindowConfig(86_400L, false);

    private static final class CountingCipher implements TokenCipher {
        private static final int XOR = 0x5A;
        private final byte[] fakeIv = new byte[AesGcmTokenCipher.IV_LENGTH];
        public final AtomicInteger decryptCalls = new AtomicInteger();
        public volatile CountDownLatch decryptEntered;
        public volatile CountDownLatch decryptRelease;

        public CountingCipher() {
            for (int i = 0; i < fakeIv.length; i++) {
                fakeIv[i] = (byte) (i + 1);
            }
        }

        @Override
        public byte[] encrypt(byte[] plaintext) {
            byte[] ciphertext = new byte[plaintext.length];
            for (int i = 0; i < plaintext.length; i++) {
                ciphertext[i] = (byte) (plaintext[i] ^ XOR);
            }
            return AesGcmTokenCipher.packGcm(fakeIv, ciphertext);
        }

        @Override
        public byte[] decrypt(byte[] packed) throws GeneralSecurityException {
            decryptCalls.incrementAndGet();
            CountDownLatch entered = decryptEntered;
            if (entered != null) entered.countDown();
            CountDownLatch release = decryptRelease;
            if (release != null) {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new GeneralSecurityException("timed out waiting on decrypt gate");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new GeneralSecurityException(interrupted);
                }
            }
            byte[] ciphertext = AesGcmTokenCipher.unpackGcm(packed).getSecond();
            byte[] plaintext = new byte[ciphertext.length];
            for (int i = 0; i < ciphertext.length; i++) {
                plaintext[i] = (byte) (ciphertext[i] ^ XOR);
            }
            return plaintext;
        }
    }

    private static final class FakeDataStore {
        public final BehaviorProcessor<Preferences> state =
                BehaviorProcessor.createDefault(new MutablePreferences());
        public final AtomicInteger dataSubscriptions = new AtomicInteger();
        public final RxDataStore<Preferences> rx = mockDataStore();

        @SuppressWarnings({"unchecked", "rawtypes"})
        private RxDataStore<Preferences> mockDataStore() {
            RxDataStore<Preferences> dataStore = mock(RxDataStore.class);
            when(dataStore.data()).thenReturn(Flowable.defer(() -> {
                dataSubscriptions.incrementAndGet();
                return state;
            }));
            try {
                when(dataStore.updateDataAsync(any(Function.class)))
                        .thenAnswer(invocation -> {
                            Function<Preferences, Single<Preferences>> update =
                                    invocation.getArgument(0);
                            return Single.defer(() -> update.apply(state.getValue()))
                                    .doOnSuccess(state::onNext);
                        });
            } catch (Exception error) {
                throw new AssertionError(error);
            }
            return dataStore;
        }
    }

    private MockWebServer server;
    private HttpUrl base;
    private FakeDataStore dataStore;
    private CountingCipher cipher;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("{}");
            }
        });
        server.start();
        base = server.url("/");
        dataStore = new FakeDataStore();
        cipher = new CountingCipher();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void repeatedRequestsReuseCachedAccessTokenAfterColdRestart() throws Exception {
        TokenStore seed = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, seed.establishNewSession("access-1", 1_700_000_000_000L, "refresh-1", RECALL)
                .blockingGet().longValue());
        TokenStore restarted = new TokenStore(dataStore.rx, cipher);
        OkHttpClient client = client(restarted);

        for (int i = 0; i < 4; i++) {
            try (Response response = client.newCall(apiRequest("/api/v1/users/me")).execute()) {
                assertEquals(200, response.code());
            }
            RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
            assertNotNull(recorded);
            assertEquals("Bearer access-1", recorded.getHeader("Authorization"));
        }
        assertEquals("cold restart decrypts access + refresh once",
                2, cipher.decryptCalls.get());
        assertEquals("cold restart reads DataStore once", 1, dataStore.dataSubscriptions.get());
    }

    @Test
    public void refreshRotationLogoutAndAccountSwitchUpdateInterceptedBearer() throws Exception {
        TokenStore store = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, store.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());
        OkHttpClient client = client(store);
        assertEquals("Bearer access-1", executeAndTake(client, "/api/v1/users/me"));

        assertTrue(store.reservePendingRefresh(1L, "refresh-1", "key-1").blockingGet());
        store.commitRefreshRotation(1L, "key-1", "access-2", 2_000L, "refresh-2", RECALL)
                .blockingAwait();
        cipher.decryptCalls.set(0);
        int reads = dataStore.dataSubscriptions.get();
        assertEquals("rotated bearer uses the published cache",
                "Bearer access-2", executeAndTake(client, "/api/v1/users/me"));
        assertEquals(0, cipher.decryptCalls.get());
        assertEquals(reads, dataStore.dataSubscriptions.get());

        store.clear().blockingAwait();
        assertNull("logout drops the bearer header",
                executeAndTake(client, "/api/v1/users/me"));

        long epoch = store.establishNewSession("access-b", 3_000L, "refresh-b", RECALL)
                .blockingGet();
        assertEquals(2L, epoch);
        assertEquals("Bearer access-b", executeAndTake(client, "/api/v1/users/me"));

        int beforeStale = server.getRequestCount();
        Request staleBound = apiRequest("/api/v1/attachments")
                .newBuilder()
                .tag(SessionBoundRequest.class, new SessionBoundRequest(1L))
                .build();
        assertThrows(IOException.class, () -> client.newCall(staleBound).execute());
        assertEquals("stale session-bound request must not reach the server",
                beforeStale, server.getRequestCount());
    }

    @Test
    public void unauthorizedRecoveryPublishesRotatedAccessTokenToCache() throws Exception {
        TokenStore store = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, store.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());
        AuthApi authApi = mock(AuthApi.class);
        @SuppressWarnings("unchecked")
        Call<AuthResponse> refreshCall = mock(Call.class);
        when(authApi.refresh(any(), any())).thenReturn(refreshCall);
        when(refreshCall.execute()).thenReturn(retrofit2.Response.success(new AuthResponse(
                new UserDto("u1", "+84900000001", "User"), "access-2", 900, "refresh-2")));
        TokenRefresher refresher = new TokenRefresher(
                store, new SessionEvents(), (Provider<AuthApi>) () -> authApi);
        refresher.onSessionEstablished(1L);
        AtomicInteger dispatchCount = new AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (dispatchCount.incrementAndGet() == 1) {
                    return new MockResponse().setResponseCode(401)
                            .setBody("{\"error\":{\"code\":\"TOKEN_EXPIRED\"}}");
                }
                return new MockResponse().setResponseCode(200).setBody("{}");
            }
        });
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(new AuthInterceptor(store, base))
                .authenticator(new TokenAuthenticator(refresher))
                .build();

        try (Response response = client.newCall(apiRequest("/api/v1/users/me")).execute()) {
            assertEquals(200, response.code());
        }
        RecordedRequest failed = server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest retried = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull(failed);
        assertNotNull(retried);
        assertEquals("Bearer access-1", failed.getHeader("Authorization"));
        assertEquals("Bearer access-2", retried.getHeader("Authorization"));

        cipher.decryptCalls.set(0);
        int reads = dataStore.dataSubscriptions.get();
        assertEquals("next request reuses the rotated token from cache",
                "Bearer access-2", executeAndTake(client, "/api/v1/users/me"));
        assertEquals(0, cipher.decryptCalls.get());
        assertEquals(reads, dataStore.dataSubscriptions.get());
    }

    @Test
    public void concurrentRequestsShareOneColdLoadThroughInterceptor() throws Exception {
        TokenStore seed = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, seed.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());
        TokenStore cold = new TokenStore(dataStore.rx, cipher);
        OkHttpClient client = client(cold);
        cipher.decryptEntered = new CountDownLatch(1);
        cipher.decryptRelease = new CountDownLatch(1);

        int requests = 6;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < requests; i++) {
                results.add(pool.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting on start gate");
                    }
                    try (Response response =
                                    client.newCall(apiRequest("/api/v1/users/me")).execute()) {
                        return response.code();
                    }
                }));
            }
            start.countDown();
            assertTrue(cipher.decryptEntered.await(5, TimeUnit.SECONDS));
            Thread.sleep(100L);
            cipher.decryptRelease.countDown();
            for (Future<Integer> result : results) {
                assertEquals(200, (int) result.get(5, TimeUnit.SECONDS));
            }
            for (int i = 0; i < requests; i++) {
                RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
                assertNotNull(recorded);
                assertEquals("Bearer access-1", recorded.getHeader("Authorization"));
            }
            assertEquals("one cold load decrypts access + refresh once",
                    2, cipher.decryptCalls.get());
            assertEquals("one cold load reads DataStore once",
                    1, dataStore.dataSubscriptions.get());
        } finally {
            cipher.decryptRelease.countDown();
            pool.shutdownNow();
        }
    }

    private OkHttpClient client(TokenStore store) {
        return new OkHttpClient.Builder()
                .addInterceptor(new AuthInterceptor(store, base))
                .build();
    }

    private Request apiRequest(String path) {
        return new Request.Builder().url(base.newBuilder().encodedPath(path).build()).build();
    }

    private String executeAndTake(OkHttpClient client, String path) throws Exception {
        try (Response response = client.newCall(apiRequest(path)).execute()) {
            assertEquals(200, response.code());
        }
        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull(recorded);
        return recorded.getHeader("Authorization");
    }
}
