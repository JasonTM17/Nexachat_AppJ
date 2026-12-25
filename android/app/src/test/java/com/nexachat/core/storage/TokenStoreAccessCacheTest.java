package com.nexachat.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import androidx.datastore.preferences.core.MutablePreferences;
import androidx.datastore.preferences.core.Preferences;
import androidx.datastore.preferences.core.PreferencesKeys;
import androidx.datastore.rxjava3.RxDataStore;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.functions.Function;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import java.security.GeneralSecurityException;
import java.security.KeyException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
/**
 * JVM coverage for the in-memory access-token cache: hits avoid DataStore reads and
 * cipher decrypts, every session mutation invalidates or replaces the entry, cold loads
 * are single-flight, and failures never poison the cache. The fake cipher exercises the
 * real GCM framing without pretending to test AndroidKeyStore or Cipher.
 */
public final class TokenStoreAccessCacheTest {

    private static final RecallWindowConfig RECALL = new RecallWindowConfig(86_400L, false);

    /** XOR cipher wearing the real GCM framing, counting and gating decrypt calls. */
    private static final class CountingCipher implements TokenCipher {
        private static final int XOR = 0x5A;
        private final byte[] fakeIv = new byte[AesGcmTokenCipher.IV_LENGTH];
        final AtomicInteger encryptCalls = new AtomicInteger();
        final AtomicInteger decryptCalls = new AtomicInteger();
        volatile CountDownLatch decryptEntered;
        volatile CountDownLatch decryptRelease;
        volatile boolean failDecrypt;

        CountingCipher() {
            for (int i = 0; i < fakeIv.length; i++) {
                fakeIv[i] = (byte) (i + 1);
            }
        }

        @Override
        public byte[] encrypt(byte[] plaintext) {
            encryptCalls.incrementAndGet();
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
            if (entered != null) {
                entered.countDown();
            }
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
            if (failDecrypt) {
                throw new KeyException("simulated key invalidation");
            }
            byte[] ciphertext = AesGcmTokenCipher.unpackGcm(packed).getSecond();
            byte[] plaintext = new byte[ciphertext.length];
            for (int i = 0; i < ciphertext.length; i++) {
                plaintext[i] = (byte) (ciphertext[i] ^ XOR);
            }
            return plaintext;
        }
    }

    /** In-memory RxDataStore stub counting data() subscriptions and supporting read failures. */
    private static final class FakeDataStore {
        final BehaviorProcessor<Preferences> state =
                BehaviorProcessor.createDefault(new MutablePreferences());
        final AtomicInteger dataSubscriptions = new AtomicInteger();
        final AtomicInteger failNextDataReads = new AtomicInteger();
        final RxDataStore<Preferences> rx = mockDataStore();

        @SuppressWarnings({"unchecked", "rawtypes"})
        private RxDataStore<Preferences> mockDataStore() {
            RxDataStore<Preferences> dataStore = mock(RxDataStore.class);
            Flowable<Preferences> data = Flowable.defer(() -> {
                dataSubscriptions.incrementAndGet();
                if (failNextDataReads.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                    return Flowable.error(new IllegalStateException("datastore read failed"));
                }
                return state;
            });
            when(dataStore.data()).thenReturn(data);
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

    @Test
    public void cacheHitAvoidsDataStoreReadsAndDecryptsAfterColdRestartLoad() {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore store = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, store.establishNewSession("access-1", 1_700_000_000_000L, "refresh-1", RECALL)
                .blockingGet().longValue());

        // Login publishes the fresh access token directly; the encrypted values stay on disk.
        assertEquals("access-1", store.readAccessToken().blockingGet());
        assertEquals("access-1", store.readAccessTokenForSession(1L).blockingGet());
        assertEquals(0, cipher.decryptCalls.get());
        assertEquals(0, dataStore.dataSubscriptions.get());
        String rawAccess = dataStore.state.getValue()
                .get(PreferencesKeys.stringKey("access_token"));
        assertNotEquals("access-1", rawAccess);
        Base64.getDecoder().decode(rawAccess);

        // Simulated process restart: a new TokenStore starts cold and loads once.
        TokenStore restarted = new TokenStore(dataStore.rx, cipher);
        assertEquals("access-1", restarted.readAccessToken().blockingGet());
        assertEquals("cold load decrypts access + refresh once for validation",
                2, cipher.decryptCalls.get());
        assertEquals(1, dataStore.dataSubscriptions.get());

        for (int i = 0; i < 10; i++) {
            assertEquals("access-1", restarted.readAccessToken().blockingGet());
            assertEquals("access-1", restarted.readAccessTokenForSession(1L).blockingGet());
        }
        assertEquals("cache hits must not decrypt again", 2, cipher.decryptCalls.get());
        assertEquals("cache hits must not read DataStore again",
                1, dataStore.dataSubscriptions.get());
    }

    @Test
    public void refreshRotationReplacesCachedAccessTokenWithoutAnotherDecrypt() {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore store = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, store.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());
        assertTrue(store.reservePendingRefresh(1L, "refresh-1", "request-key-1").blockingGet());

        store.commitRefreshRotation(
                        1L, "request-key-1", "access-2", 2_000L, "refresh-2", RECALL)
                .blockingAwait();

        cipher.decryptCalls.set(0);
        int readsBefore = dataStore.dataSubscriptions.get();
        assertEquals("access-2", store.readAccessToken().blockingGet());
        assertEquals("access-2", store.readAccessTokenForSession(1L).blockingGet());
        assertEquals("rotation publishes the new access token",
                0, cipher.decryptCalls.get());
        assertEquals(readsBefore, dataStore.dataSubscriptions.get());

        Tokens durable = store.readTokens().blockingGet();
        assertEquals("access-2", durable.getAccessToken());
        assertEquals("refresh-2", durable.getRefreshToken());
    }

    @Test
    public void logoutClearAndAccountSwitchInvalidateAndReKeyCacheByEpoch() {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore store = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, store.establishNewSession("access-a", 1_000L, "refresh-a", RECALL)
                .blockingGet().longValue());
        assertEquals("access-a", store.readAccessTokenForSession(1L).blockingGet());

        long closingEpoch = store.reserveSessionClosing(1L).blockingGet();
        assertEquals(2L, closingEpoch);
        assertNull("closing session rejects bound reads",
                store.readAccessTokenForSession(1L).blockingGet());
        assertNull(store.readAccessTokenForSession(2L).blockingGet());
        assertEquals("unbound reads still see stored credentials until clear (parity)",
                "access-a", store.readAccessToken().blockingGet());

        store.clear().blockingAwait();
        assertNull(store.readAccessToken().blockingGet());
        assertNull(store.readAccessTokenForSession(1L).blockingGet());
        assertNull(store.readAccessTokenForSession(2L).blockingGet());

        long nextEpoch = store.establishNewSession(
                "access-b", 3_000L, "refresh-b", RECALL).blockingGet();
        assertEquals(3L, nextEpoch);
        assertEquals("access-b", store.readAccessToken().blockingGet());
        assertEquals("access-b", store.readAccessTokenForSession(3L).blockingGet());
        assertNull("old epoch cannot read the replacement account token",
                store.readAccessTokenForSession(1L).blockingGet());
        assertNull(store.readAccessTokenForSession(2L).blockingGet());
    }

    @Test
    public void reauthRequiredClosesBoundReadsUntilNewSessionAndLegacySaveInvalidates() {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore store = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, store.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());

        store.markSessionReauthRequired(1L).blockingAwait();
        assertNull(store.readAccessTokenForSession(1L).blockingGet());
        assertEquals("unbound durable credentials remain readable",
                "access-1", store.readAccessToken().blockingGet());

        long epoch = store.establishNewSession("access-2", 2_000L, "refresh-2", RECALL)
                .blockingGet();
        assertEquals(2L, epoch);
        assertEquals("access-2", store.readAccessTokenForSession(2L).blockingGet());

        store.saveTokens("access-legacy", 5_000L, "refresh-legacy").blockingAwait();
        assertEquals("access-legacy", store.readAccessToken().blockingGet());
    }

    @Test
    public void concurrentColdReadsShareSingleDataStoreLoadAndDecrypt() throws Exception {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore seed = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, seed.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());

        TokenStore cold = new TokenStore(dataStore.rx, cipher);
        cipher.decryptCalls.set(0);
        dataStore.dataSubscriptions.set(0);
        cipher.decryptEntered = new CountDownLatch(1);
        cipher.decryptRelease = new CountDownLatch(1);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting on start gate");
                    }
                    return cold.readAccessToken().blockingGet();
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue("the shared load should reach cipher decrypt",
                    cipher.decryptEntered.await(5, TimeUnit.SECONDS));
            Thread.sleep(100L);
            cipher.decryptRelease.countDown();

            for (Future<String> result : results) {
                assertEquals("access-1", result.get(5, TimeUnit.SECONDS));
            }
            assertEquals("one cold load decrypts access + refresh exactly once",
                    2, cipher.decryptCalls.get());
            assertEquals("one cold load subscribes to DataStore exactly once",
                    1, dataStore.dataSubscriptions.get());
        } finally {
            cipher.decryptRelease.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void failedColdLoadPropagatesAndIsNotCached() {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore seed = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, seed.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());

        TokenStore cold = new TokenStore(dataStore.rx, cipher);
        dataStore.failNextDataReads.set(1);
        assertThrows(RuntimeException.class, () -> cold.readAccessToken().blockingGet());

        assertEquals("access-1", cold.readAccessToken().blockingGet());
        int decrypts = cipher.decryptCalls.get();
        int reads = dataStore.dataSubscriptions.get();
        assertEquals("access-1", cold.readAccessTokenForSession(1L).blockingGet());
        assertEquals(decrypts, cipher.decryptCalls.get());
        assertEquals(reads, dataStore.dataSubscriptions.get());
    }

    @Test
    public void undecryptableCredentialsReturnEmptyAndRecoverAfterNewLogin() {
        FakeDataStore dataStore = new FakeDataStore();
        CountingCipher cipher = new CountingCipher();
        TokenStore seed = new TokenStore(dataStore.rx, cipher);
        assertEquals(1L, seed.establishNewSession("access-1", 1_000L, "refresh-1", RECALL)
                .blockingGet().longValue());

        cipher.failDecrypt = true;
        TokenStore cold = new TokenStore(dataStore.rx, cipher);
        assertNull(cold.readAccessToken().blockingGet());
        assertNull(cold.readAccessTokenForSession(1L).blockingGet());
        int decrypts = cipher.decryptCalls.get();
        assertNull("negative result is cached until the next mutation",
                cold.readAccessToken().blockingGet());
        assertEquals(decrypts, cipher.decryptCalls.get());

        cipher.failDecrypt = false;
        long epoch = cold.establishNewSession("access-2", 2_000L, "refresh-2", RECALL)
                .blockingGet();
        assertEquals(2L, epoch);
        assertEquals("access-2", cold.readAccessTokenForSession(2L).blockingGet());
        assertEquals("access-2", cold.readAccessToken().blockingGet());
        assertNull(cold.readAccessTokenForSession(1L).blockingGet());
    }
}
