package com.nexachat.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertNotNull;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

/** Verifies AN-1: concurrent cold starts generate the keystore AES key at most once. */
public final class AesGcmTokenCipherConcurrencyTest {

    @Test
    public void productionConstructorDoesNotTouchAndroidKeyStoreUntilFirstUse() {
        // The @Inject constructor used to load AndroidKeyStore synchronously during
        // Application injection. Construction is now cheap and key loading is deferred.
        AesGcmTokenCipher cipher = new AesGcmTokenCipher();

        assertNotNull(cipher);
    }

    @Test
    public void concurrentSecretKeyInitializationGeneratesKeyExactlyOnce() throws Exception {
        AtomicInteger generateCount = new AtomicInteger();
        AtomicReference<SecretKey> persisted = new AtomicReference<>();
        AesGcmTokenCipher.KeyStoreOperations fakeOps = new AesGcmTokenCipher.KeyStoreOperations() {
            @Override
            public SecretKey loadExistingKey() {
                return persisted.get();
            }

            @Override
            public SecretKey generateKey() throws GeneralSecurityException {
                generateCount.incrementAndGet();
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new GeneralSecurityException(e);
                }
                SecretKey key = new SecretKeySpec(new byte[32], "AES");
                persisted.set(key);
                return key;
            }
        };

        AesGcmTokenCipher cipher = new AesGcmTokenCipher(fakeOps);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SecretKey>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5L, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting on start gate");
                    }
                    return cipher.secretKey();
                }));
            }
            ready.await(5L, TimeUnit.SECONDS);
            start.countDown();

            List<SecretKey> keys = Collections.synchronizedList(new ArrayList<>());
            for (Future<SecretKey> future : futures) {
                keys.add(future.get(5L, TimeUnit.SECONDS));
            }
            assertEquals(1, generateCount.get());
            SecretKey first = keys.get(0);
            for (SecretKey key : keys) {
                assertSame(first, key);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
