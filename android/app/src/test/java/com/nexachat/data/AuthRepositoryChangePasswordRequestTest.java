package com.nexachat.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.media.MediaCacheCleaner;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.ServerWakeGate;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.dto.ChangePasswordRequest;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.feature.auth.model.LoginNotice;
import com.nexachat.notification.service.DeviceTokenRegistrationManager;
import com.squareup.moshi.Moshi;
import org.junit.Test;
import com.nexachat.data.repository.AuthRepository;
import com.nexachat.data.support.AccountDataCleaner;
/** The password-change request carries the caller's E2EE device id when available. */
public final class AuthRepositoryChangePasswordRequestTest {

    private static AuthRepository repository(E2eeSession session) {
        return new AuthRepository(
                mock(AuthApi.class), mock(UserApi.class), mock(TokenStore.class),
                new SessionEvents(), mock(TokenRefresher.class),
                mock(DeviceTokenRegistrationManager.class), mock(AccountDataCleaner.class),
                mock(MediaCacheCleaner.class), new Moshi.Builder().build(),
                new LoginNotice(), mock(ServerWakeGate.class), session);
    }

    @Test
    public void changePasswordKeepsTheCurrentE2eeDeviceId() throws Exception {
        E2eeSession session = mock(E2eeSession.class);
        when(session.currentDeviceId()).thenReturn("11111111-1111-1111-1111-111111111111");

        ChangePasswordRequest request = repository(session)
                .changePasswordRequest("old-pass", "new-pass-123", "refresh-keep");

        assertEquals("11111111-1111-1111-1111-111111111111", request.getE2eeDeviceId());
        assertEquals("refresh-keep", request.getRefreshToken());
        String json = new Moshi.Builder().build().adapter(ChangePasswordRequest.class)
                .toJson(request);
        assertTrue(json, json.contains("\"e2eeDeviceId\":\"11111111-1111-1111-1111-111111111111\""));
    }

    @Test
    public void changePasswordOmitsTheDeviceIdWithoutAnE2eeIdentity() throws Exception {
        ChangePasswordRequest request = repository(null)
                .changePasswordRequest("old-pass", "new-pass-123", null);

        assertNull(request.getE2eeDeviceId());
        String json = new Moshi.Builder().build().adapter(ChangePasswordRequest.class)
                .toJson(request);
        assertFalse(json, json.contains("e2eeDeviceId"));
    }
}
