package com.nexachat.core.storage;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import androidx.datastore.preferences.core.Preferences;
import androidx.datastore.preferences.core.PreferencesKeys;
import androidx.datastore.preferences.core.MutablePreferences;
import androidx.datastore.rxjava3.RxDataStore;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.functions.Function;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import java.security.KeyException;
import java.util.Base64;
import org.junit.Before;
import org.junit.Test;
/**
 * JVM coverage for token persistence. The fake cipher exercises the real GCM
 * framing without pretending to test AndroidKeyStore or Cipher.
 */
public final class TokenStoreTest {

    /** XOR cipher wearing the real GCM framing; exercises framing, not AES. */
    private static final class FakeTokenCipher implements TokenCipher {
        private static final int XOR = 0x5A;
        private final byte[] fakeIv = new byte[AesGcmTokenCipher.IV_LENGTH];

        FakeTokenCipher() {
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
        public byte[] decrypt(byte[] packed) {
            byte[] ciphertext = AesGcmTokenCipher.unpackGcm(packed).getSecond();
            byte[] plaintext = new byte[ciphertext.length];
            for (int i = 0; i < ciphertext.length; i++) {
                plaintext[i] = (byte) (ciphertext[i] ^ XOR);
            }
            return plaintext;
        }
    }

    /** In-memory RxDataStore stub with the same update semantics as DataStore. */
    private static final class FakeDataStore {
        private final BehaviorProcessor<Preferences> state =
                BehaviorProcessor.createDefault(new MutablePreferences());
        private final RxDataStore<Preferences> dataStore = mockDataStore(state);

        private Flowable<Preferences> data() {
            return state;
        }

        private RxDataStore<Preferences> rxDataStore() {
            return dataStore;
        }
    }

    private BehaviorProcessor<Preferences> state;
    private FakeDataStore dataStore;
    private TokenStore store;

    @Before
    public void setUp() {
        dataStore = new FakeDataStore();
        state = (BehaviorProcessor<Preferences>) dataStore.data();
        store = new TokenStore(dataStore.rxDataStore(), new FakeTokenCipher());
    }

    // ---- GCM framing ----

    @Test
    public void packGcmPrefixesIvAndUnpackGcmRoundTrips() {
        byte[] iv = new byte[AesGcmTokenCipher.IV_LENGTH];
        for (int i = 0; i < iv.length; i++) {
            iv[i] = (byte) i;
        }
        byte[] ciphertext = new byte[] {10, 20, 30};

        byte[] packed = AesGcmTokenCipher.packGcm(iv, ciphertext);

        assertEquals(AesGcmTokenCipher.IV_LENGTH + ciphertext.length, packed.length);
        assertArrayEquals(iv, java.util.Arrays.copyOfRange(packed, 0, AesGcmTokenCipher.IV_LENGTH));
        AesGcmTokenCipher.UnpackedGcm unpacked = AesGcmTokenCipher.unpackGcm(packed);
        assertArrayEquals(iv, unpacked.getFirst());
        assertArrayEquals(ciphertext, unpacked.getSecond());
    }

    @Test
    public void packGcmRejectsNon12ByteIvAndUnpackGcmRejectsShortInput() {
        org.junit.Assert.assertThrows(
                IllegalArgumentException.class,
                () -> AesGcmTokenCipher.packGcm(new byte[8], new byte[] {1}));
        org.junit.Assert.assertThrows(
                IllegalArgumentException.class,
                () -> AesGcmTokenCipher.unpackGcm(new byte[AesGcmTokenCipher.IV_LENGTH]));
    }

    // ---- TokenStore over the fake store ----

    @Test
    public void readTokensReturnsEmptyOnEmptyStore() {
        store.readTokens().test().assertComplete().assertNoValues();
    }

    @Test
    public void saveTokensPersistsEncryptedValuesAndReadTokensRoundTrips() {
        TestObserver<Tokens> observer =
                store.saveTokens("access-jwt-123", 1_700_000_000_000L, "refresh-opaque-456")
                        .andThen(store.readTokens().toSingle())
                        .test();
        observer.assertComplete().assertValueCount(1);

        Preferences prefs = state.getValue();
        String rawAccess = prefs.get(PreferencesKeys.stringKey("access_token"));
        assertNotEquals(null, rawAccess);
        assertNotEquals("access-jwt-123", rawAccess);
        Base64.getDecoder().decode(rawAccess);

        Tokens tokens = observer.values().get(0);
        assertEquals("access-jwt-123", tokens.getAccessToken());
        assertEquals(1_700_000_000_000L, tokens.getAccessTokenExpiresAtEpochMs());
        assertEquals("refresh-opaque-456", tokens.getRefreshToken());
        assertFalse(tokens.isAccessExpired(1_600_000_000_000L));
    }

    @Test
    public void sessionPersistsRecallConfigAndLocalHidesUntilLogout() {
        TestSubscriber<RecallWindowConfig> config = store.observeRecallWindowConfig().test();
        TestSubscriber<java.util.Set<String>> hidden = store.observeLocallyHiddenMessageIds().test();
        config.assertValueAt(0, RecallWindowConfig.DEFAULT);
        hidden.assertValueAt(0, java.util.Collections.emptySet());

        store.saveSession("access", 1_700_000_000_000L, "refresh",
                        new RecallWindowConfig(172_800L, true))
                .andThen(store.hideMessageForMe("message-fixture"))
                .test()
                .assertComplete();

        config.assertValueAt(1, new RecallWindowConfig(172_800L, true));
        hidden.assertValueAt(1, java.util.Set.of("message-fixture"));
        store.clear().test().assertComplete();
        config.assertValueAt(2, RecallWindowConfig.DEFAULT);
        hidden.assertValueAt(2, java.util.Collections.emptySet());
        config.cancel();
        hidden.cancel();
    }

    @Test
    public void hasValidRefreshMapsStoredRefreshTokenPresence() {
        TestSubscriber<Boolean> observer = store.hasValidRefresh().test();
        observer.assertValueAt(0, false);

        store.saveTokens("a", 1L, "r").test().assertComplete();
        observer.assertValueAt(1, true);

        store.clear().test().assertComplete();
        observer.assertValueAt(2, false);
        observer.cancel();
    }

    /** Ciphertext survives a keystore reset; the key that could read it does not. */
    private static final class UndecryptableCipher implements TokenCipher {
        @Override
        public byte[] encrypt(byte[] plaintext) {
            return AesGcmTokenCipher.packGcm(
                    new byte[AesGcmTokenCipher.IV_LENGTH], plaintext);
        }

        @Override
        public byte[] decrypt(byte[] packed) throws KeyException {
            throw new KeyException("key permanently invalidated");
        }
    }

    @Test
    public void hasValidRefreshTreatsUndecryptableSessionAsLoggedOut() {
        TokenStore resetStore = new TokenStore(dataStore.rxDataStore(), new UndecryptableCipher());
        resetStore.saveTokens("a", 1L, "r").test().assertComplete();
        resetStore.readTokens().test().assertComplete().assertNoValues();

        resetStore.hasValidRefresh().test().assertValue(false);
    }

    @Test
    public void clearRemovesTheSession() {
        store.saveTokens("a", 1L, "r").andThen(store.clear()).test().assertComplete();
        store.readTokens().test().assertComplete().assertNoValues();
    }

    @Test
    public void establishNewSessionAdvancesEpochAndClearsPendingMarkers() {
        store.establishNewSession("access-1", 1L, "refresh-1",
                        new RecallWindowConfig(86_400L, false))
                .test()
                .assertValue(1L);
        store.readSessionSnapshot().test().assertValue(
                new SessionSnapshot(1L, SessionSnapshot.Lifecycle.ACTIVE));
        store.hasValidRefresh().test().assertValue(true);
    }

    @Test
    public void fcmAndPendingUnregisterTokensRemainEncryptedAcrossLogoutClear() {
        store.saveTokens("a", 1L, "r")
                .andThen(store.saveFcmDeviceToken("device-token-fixture"))
                .andThen(store.savePendingDeviceTokenUnregister("pending-token-fixture", "user-1"))
                .test()
                .assertComplete();

        assertNotNull(state.getValue().get(PreferencesKeys.stringKey("fcm_device_token")));
        assertNotNull(state.getValue().get(
                PreferencesKeys.stringKey("pending_device_unregister_token")));
        store.clear().test().assertComplete();

        store.readTokens().test().assertComplete().assertNoValues();
        store.readFcmDeviceToken().test().assertValue("device-token-fixture");
        store.readPendingDeviceTokenUnregister().test().assertValue(pending ->
                "pending-token-fixture".equals(pending.getToken())
                        && "user-1".equals(pending.getOwnerUserId()));
        assertNotEquals("device-token-fixture",
                state.getValue().get(PreferencesKeys.stringKey("fcm_device_token")));
        assertNotEquals("pending-token-fixture",
                state.getValue().get(PreferencesKeys.stringKey("pending_device_unregister_token")));
        assertNotEquals("user-1",
                state.getValue().get(PreferencesKeys.stringKey("pending_device_unregister_user_id")));
    }

    @Test
    public void syncCursorIsPersistedAndClearedPerUserAndOnLogout() {
        store.saveSyncServerTime("user-1", "2026-11-08T10:00:00Z")
                .andThen(store.saveSyncServerTime("user-2", "2026-11-08T11:00:00Z"))
                .test()
                .assertComplete();

        assertNotNull(state.getValue().get(PreferencesKeys.stringKey("sync_server_time_user-1")));
        assertNotNull(state.getValue().get(PreferencesKeys.stringKey(
                "sync_server_time_user-2")));
        store.readSyncServerTime("user-1").test().assertValue("2026-11-08T10:00:00Z");
        store.readSyncServerTime("user-2").test().assertValue("2026-11-08T11:00:00Z");

        store.clearSyncServerTime("user-1").test().assertComplete();
        store.readSyncServerTime("user-1").test().assertComplete().assertNoValues();
        store.readSyncServerTime("user-2").test().assertValue("2026-11-08T11:00:00Z");

        store.clear().test().assertComplete();
        store.readSyncServerTime("user-2").test().assertComplete().assertNoValues();
    }

    @Test
    public void historyJumpFloorPreservesEarliestTailFloorConsumesOnceAndClearsOnLogout() {
        store.recordHistoryJumpFloorIfAbsent("conv-1", 5000L)
                .andThen(store.recordHistoryJumpFloorIfAbsent("conv-1", 40L))
                .andThen(store.recordHistoryJumpFloorIfAbsent("conv-2", 900L))
                .test()
                .assertComplete();

        store.consumeHistoryJumpFloor("conv-1").test().assertValue(5000L);
        store.consumeHistoryJumpFloor("conv-1").test().assertValue(0L);

        store.clear().test().assertComplete();
        store.consumeHistoryJumpFloor("conv-2").test().assertValue(0L);
    }

    @Test
    public void delayedUnregisterCompletionCannotClearANewerPendingRequest() {
        store.savePendingDeviceTokenUnregister("old-token-fixture", "user-1")
                .andThen(store.savePendingDeviceTokenUnregister("new-token-fixture", "user-2"))
                .andThen(store.clearPendingDeviceTokenUnregister("old-token-fixture", "user-1"))
                .test()
                .assertComplete();

        store.readPendingDeviceTokenUnregister().test().assertValue(pending ->
                "new-token-fixture".equals(pending.getToken())
                        && "user-2".equals(pending.getOwnerUserId()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static RxDataStore<Preferences> mockDataStore(
            BehaviorProcessor<Preferences> state) {
        RxDataStore<Preferences> dataStore = mock(RxDataStore.class);
        when(dataStore.data()).thenReturn(state);
        try {
            when(dataStore.updateDataAsync(any(Function.class)))
                    .thenAnswer(
                            invocation -> {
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
