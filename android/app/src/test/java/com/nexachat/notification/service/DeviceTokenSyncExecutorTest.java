package com.nexachat.notification.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.api.DeviceTokenApi;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import okhttp3.ResponseBody;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.notification.policy.DeviceTokenDiagnostics;
import com.nexachat.notification.policy.DeviceTokenRetryPolicy;
import com.nexachat.notification.policy.FirebaseTokenProvider;
public final class DeviceTokenSyncExecutorTest {
    private static final String DEVICE_TOKEN = "device-token-fixture";
    private static final long EPOCH = 1L;

    private TokenStore tokenStore;
    private DeviceTokenApi deviceTokenApi;
    private FirebaseTokenProvider firebaseTokenProvider;
    private DeviceTokenSyncExecutor executor;

    @Before
    public void setUp() {
        tokenStore = mock(TokenStore.class);
        deviceTokenApi = mock(DeviceTokenApi.class);
        firebaseTokenProvider = mock(FirebaseTokenProvider.class);
        executor = new DeviceTokenSyncExecutor(
                tokenStore, deviceTokenApi, firebaseTokenProvider, new Moshi.Builder().build());
        when(tokenStore.readSessionSnapshot()).thenReturn(
                Single.just(new SessionSnapshot(EPOCH, SessionSnapshot.Lifecycle.ACTIVE)));
        when(tokenStore.readTokensForSession(EPOCH)).thenReturn(Maybe.empty());
        when(tokenStore.readPendingDeviceTokenUnregister()).thenReturn(Maybe.empty());
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.empty());
        when(firebaseTokenProvider.isConfigured()).thenReturn(false);
        when(firebaseTokenProvider.isPlayServicesAvailable()).thenReturn(true);
    }

    @Test
    public void doesNothingWhenThereIsNoSession() throws Exception {
        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(deviceTokenApi, never()).register(any());
        verify(deviceTokenApi, never()).unregister(any(), any());
        verify(firebaseTokenProvider, never()).getTokenIfConfigured();
    }

    @Test
    public void inactiveSessionLifecycleNeverUsesStillStoredTokens() throws Exception {
        when(tokenStore.readSessionSnapshot()).thenReturn(
                Single.just(new SessionSnapshot(EPOCH, SessionSnapshot.Lifecycle.CLOSED)));
        when(tokenStore.readTokens()).thenReturn(Maybe.just(tokens("user-1")));
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(tokenStore, never()).readTokensForSession(EPOCH);
        verify(tokenStore, never()).readTokens();
        verify(deviceTokenApi, never()).register(any());
        verify(deviceTokenApi, never()).unregister(any(), any());
    }

    @Test
    public void pendingUnregisterWithoutSessionIsPreservedForNextOwnerLogin() throws Exception {
        when(tokenStore.readTokensForSession(EPOCH)).thenReturn(Maybe.empty());
        stubPending("old-token", "user-old");

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(tokenStore, never()).clearPendingDeviceTokenUnregister(anyString(), any());
        verify(deviceTokenApi, never()).unregister(any(), any());
    }

    @Test
    public void registersStoredTokenForCurrentSession() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        Call<DeviceTokenApi.RegistrationResponse> call = registrationCall(Response.success(
                new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        ArgumentCaptor<DeviceTokenApi.RegistrationRequest> requestCaptor =
                ArgumentCaptor.forClass(DeviceTokenApi.RegistrationRequest.class);
        verify(deviceTokenApi).register(requestCaptor.capture());
        assertEquals(DEVICE_TOKEN, requestCaptor.getValue().getToken());
        assertEquals("ANDROID", requestCaptor.getValue().getPlatform());
        verify(firebaseTokenProvider, never()).getTokenIfConfigured();
    }

    @Test
    public void missingFirebaseConfigurationDegradesWithoutARegistrationRequest() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.empty());
        when(firebaseTokenProvider.isConfigured()).thenReturn(false);

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(deviceTokenApi, never()).register(any());
        verify(firebaseTokenProvider, never()).getTokenIfConfigured();
    }

    @Test
    public void registersTokenFetchedWhenFirebaseIsConfigured() throws Exception {
        activeSession("user-1");
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.getTokenIfConfigured()).thenReturn(DEVICE_TOKEN);
        when(tokenStore.saveFcmDeviceToken(DEVICE_TOKEN)).thenReturn(Completable.complete());
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(tokenStore).saveFcmDeviceToken(DEVICE_TOKEN);
        ArgumentCaptor<DeviceTokenApi.RegistrationRequest> requestCaptor =
                ArgumentCaptor.forClass(DeviceTokenApi.RegistrationRequest.class);
        verify(deviceTokenApi).register(requestCaptor.capture());
        assertEquals(DEVICE_TOKEN, requestCaptor.getValue().getToken());
    }

    @Test
    public void rotatedFirebaseTokenReplacesStoredTokenEvenWhenOneExists() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just("stale-token"));
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.getTokenIfConfigured()).thenReturn(DEVICE_TOKEN);
        when(tokenStore.saveFcmDeviceToken(DEVICE_TOKEN)).thenReturn(Completable.complete());
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(tokenStore).saveFcmDeviceToken(DEVICE_TOKEN);
        ArgumentCaptor<DeviceTokenApi.RegistrationRequest> requestCaptor =
                ArgumentCaptor.forClass(DeviceTokenApi.RegistrationRequest.class);
        verify(deviceTokenApi).register(requestCaptor.capture());
        assertEquals(DEVICE_TOKEN, requestCaptor.getValue().getToken());
    }

    @Test
    public void transientTokenFetchFailureFallsBackToStoredToken() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.getTokenIfConfigured()).thenThrow(new IOException("timeout"));
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        ArgumentCaptor<DeviceTokenApi.RegistrationRequest> requestCaptor =
                ArgumentCaptor.forClass(DeviceTokenApi.RegistrationRequest.class);
        verify(deviceTokenApi).register(requestCaptor.capture());
        assertEquals(DEVICE_TOKEN, requestCaptor.getValue().getToken());
    }

    @Test
    public void configuredButNullTokenRetriesWithoutRegistering() throws Exception {
        activeSession("user-1");
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.getTokenIfConfigured()).thenReturn(null);

        assertEquals(DeviceTokenSyncExecutor.Outcome.RETRY, executor.execute(0));
        assertEquals(DeviceTokenSyncExecutor.Outcome.FAILURE,
                executor.execute(DeviceTokenRetryPolicy.MAX_RETRIES));

        verify(deviceTokenApi, never()).register(any());
    }

    @Test
    public void configuredButBlankTokenRetriesWithoutRegistering() throws Exception {
        activeSession("user-1");
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.getTokenIfConfigured()).thenReturn("   ");

        assertEquals(DeviceTokenSyncExecutor.Outcome.RETRY, executor.execute(0));

        verify(deviceTokenApi, never()).register(any());
    }

    @Test
    public void missingPlayServicesFailsFastWithoutFetchOrRetries() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.isPlayServicesAvailable()).thenReturn(false);

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(firebaseTokenProvider, never()).getTokenIfConfigured();
        verify(deviceTokenApi, never()).register(any());
    }

    @Test
    public void tokenFetchFailureUsesBoundedRetryDecision() throws Exception {
        activeSession("user-1");
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.getTokenIfConfigured())
                .thenThrow(new IOException("token endpoint"));

        assertEquals(DeviceTokenSyncExecutor.Outcome.RETRY, executor.execute(0));
        assertEquals(DeviceTokenSyncExecutor.Outcome.FAILURE,
                executor.execute(DeviceTokenRetryPolicy.MAX_RETRIES));

        verify(deviceTokenApi, never()).register(any());
    }

    @Test
    public void failedRegistrationUsesBoundedRetryDecisionForTransientStatus() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        registrationCall(Response.error(503, ResponseBody.create(null, new byte[0])));

        assertEquals(DeviceTokenSyncExecutor.Outcome.RETRY, executor.execute(0));
        assertEquals(DeviceTokenSyncExecutor.Outcome.FAILURE,
                executor.execute(DeviceTokenRetryPolicy.MAX_RETRIES));
    }

    @Test
    public void nonRetryableRegistrationStatusFailsImmediately() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        registrationCall(Response.error(400, ResponseBody.create(null, new byte[0])));

        assertEquals(DeviceTokenSyncExecutor.Outcome.FAILURE, executor.execute(0));
    }

    @Test
    public void pendingForAnotherAccountIsKeptAndNeverSentWithCurrentBearer() throws Exception {
        activeSession("user-b");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        stubPending("shared-token", "user-a");
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(deviceTokenApi, never()).unregister(any(), any());
        verify(tokenStore, never()).clearPendingDeviceTokenUnregister(anyString(), any());
        verify(deviceTokenApi).register(any());
    }

    @Test
    public void sameOwnerPendingOldTokenFailureStillRegistersCurrentToken() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        stubPending("old-token", "user-1");
        Call<Void> unregister = mock(Call.class);
        when(deviceTokenApi.unregister(any(), any())).thenReturn(unregister);
        when(unregister.execute()).thenReturn(Response.error(503, ResponseBody.create(null, new byte[0])));
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(deviceTokenApi).unregister(any(), any());
        verify(tokenStore, never()).clearPendingDeviceTokenUnregister(anyString(), any());
        verify(deviceTokenApi).register(any());
    }

    @Test
    public void sameOwnerPendingSameTokenIsSupersededByLoginWithoutDelete() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        stubPending(DEVICE_TOKEN, "user-1");
        when(tokenStore.clearPendingDeviceTokenUnregister(DEVICE_TOKEN, "user-1"))
                .thenReturn(Completable.complete());
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(deviceTokenApi, never()).unregister(any(), any());
        verify(tokenStore).clearPendingDeviceTokenUnregister(DEVICE_TOKEN, "user-1");
        verify(deviceTokenApi).register(any());
    }

    @Test
    public void sameOwnerPendingOldTokenUnregistersThenRegistersCurrent() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        stubPending("old-token", "user-1");
        Call<Void> unregister = mock(Call.class);
        when(deviceTokenApi.unregister(any(), any())).thenReturn(unregister);
        when(unregister.execute()).thenReturn(Response.success(204, null));
        when(tokenStore.clearPendingDeviceTokenUnregister("old-token", "user-1"))
                .thenReturn(Completable.complete());
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));

        verify(deviceTokenApi).unregister(any(), any());
        verify(tokenStore).clearPendingDeviceTokenUnregister("old-token", "user-1");
        verify(deviceTokenApi).register(any());
    }

    @Test
    public void decisionLogCarriesReasonCodesWithoutTokenOrUserId() throws Exception {
        activeSession("user-1");
        when(tokenStore.readFcmDeviceToken()).thenReturn(Maybe.just(DEVICE_TOKEN));
        registrationCall(Response.success(new DeviceTokenApi.RegistrationResponse()));

        Logger logger = Logger.getLogger("NexaChatDeviceToken");
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                records.add(record);
            }

            @Override public void flush() { }

            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            assertEquals(DeviceTokenSyncExecutor.Outcome.SUCCESS, executor.execute(0));
        } finally {
            logger.removeHandler(handler);
        }

        assertFalse(records.isEmpty());
        boolean registered = false;
        for (LogRecord record : records) {
            assertFalse(record.getMessage().contains(DEVICE_TOKEN));
            assertFalse(record.getMessage().contains("user-1"));
            if (record.getMessage().contains(DeviceTokenDiagnostics.REGISTERED)) {
                registered = true;
            }
        }
        assertTrue(registered);
    }

    private void activeSession(String userId) {
        when(tokenStore.readTokensForSession(EPOCH)).thenReturn(Maybe.just(tokens(userId)));
    }

    private Call<DeviceTokenApi.RegistrationResponse> registrationCall(
            Response<DeviceTokenApi.RegistrationResponse> response) throws IOException {
        Call<DeviceTokenApi.RegistrationResponse> call = mock(Call.class);
        when(deviceTokenApi.register(any())).thenReturn(call);
        when(call.execute()).thenReturn(response);
        return call;
    }

    private void stubPending(String token, String owner) {
        TokenStore.PendingDeviceTokenUnregister pending =
                mock(TokenStore.PendingDeviceTokenUnregister.class);
        when(pending.getToken()).thenReturn(token);
        when(pending.getOwnerUserId()).thenReturn(owner);
        org.mockito.Mockito.doReturn(Maybe.just(pending))
                .when(tokenStore).readPendingDeviceTokenUnregister();
    }

    private static Tokens tokens(String userId) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\"}").getBytes(StandardCharsets.UTF_8));
        return new Tokens("header." + payload + ".signature", Long.MAX_VALUE, "refresh-fixture");
    }
}
