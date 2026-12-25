package com.nexachat.notification.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.notification.dto.DeviceTokenRequest;
import com.nexachat.notification.dto.DeviceTokenResponse;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.notification.service.DeviceTokenService;
@ExtendWith(MockitoExtension.class)
public class DeviceTokenControllerTest {

    @Mock
    private UserDeviceTokenRepository tokenRepository;
    @Mock
    private UserRepository userRepository;

    private DeviceTokenService deviceTokenService;
    private DeviceTokenController controller;

    private final UUID userId = UUID.randomUUID();
    private final JwtPrincipal principal = new JwtPrincipal(userId);

    @BeforeEach
    public void setUp() {
        deviceTokenService = new DeviceTokenService(tokenRepository, userRepository);
        controller = new DeviceTokenController(deviceTokenService);
    }

    @Test
    public void registerTokenInsertsNewEntityWhenNotFound() {
        User user = mock(User.class);
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(tokenRepository.findByUserIdAndToken(userId, "test-fcm-token-123")).thenReturn(Optional.empty());

        when(tokenRepository.save(any(UserDeviceToken.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DeviceTokenRequest request = new DeviceTokenRequest("test-fcm-token-123", "ANDROID", "Pixel 8");
        ResponseEntity<DeviceTokenResponse> response = controller.registerToken(principal, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().token()).isEqualTo("test-fcm-token-123");
        assertThat(response.getBody().platform()).isEqualTo("ANDROID");
        assertThat(response.getBody().deviceLabel()).isEqualTo("Pixel 8");

        verify(tokenRepository).save(any(UserDeviceToken.class));
    }

    @Test
    public void registerTokenUpdatesExistingEntityWhenFound() {
        User user = mock(User.class);
        UserDeviceToken existing = UserDeviceToken.create(user, "test-fcm-token-123", UserDeviceToken.Platform.ANDROID, "Pixel 7");

        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(tokenRepository.findByUserIdAndToken(userId, "test-fcm-token-123")).thenReturn(Optional.of(existing));

        DeviceTokenRequest request = new DeviceTokenRequest("test-fcm-token-123", "ANDROID", "Pixel 8");
        ResponseEntity<DeviceTokenResponse> response = controller.registerToken(principal, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(existing.getDeviceLabel()).isEqualTo("Pixel 8");
    }

    @Test
    public void registerTokenDoesNotEvictAnotherUsersRow() {
        User user = mock(User.class);
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(tokenRepository.findByUserIdAndToken(userId, "shared-device-token")).thenReturn(Optional.empty());
        when(tokenRepository.save(any(UserDeviceToken.class))).thenAnswer(invocation -> invocation.getArgument(0));

        controller.registerToken(principal,
                new DeviceTokenRequest("shared-device-token", "ANDROID", "Pixel 9"));

        verify(tokenRepository, never()).deleteByToken(any());
        verify(tokenRepository).save(any(UserDeviceToken.class));
    }

    @Test
    public void unregisterTokenDeletesByUserIdAndToken() {
        ResponseEntity<Void> response = controller.unregisterToken(principal, "test-fcm-token-123", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(tokenRepository).deleteByUserIdAndToken(userId, "test-fcm-token-123");
        verify(tokenRepository, never()).deleteByToken("test-fcm-token-123");
    }

    @Test
    public void unregisterTokenByCurrentSharedDeviceOwnerClearsAllLegacyRows() {
        UUID otherUserId = UUID.randomUUID();
        User other = mock(User.class);
        when(other.getId()).thenReturn(otherUserId);
        User current = mock(User.class);
        when(current.getId()).thenReturn(userId);
        UserDeviceToken older = sharedRow(other, "shared-token", Instant.parse("2026-12-01T00:00:00Z"));
        UserDeviceToken newer = sharedRow(current, "shared-token", Instant.parse("2026-12-02T00:00:00Z"));
        when(tokenRepository.findAllByTokenOrderByUpdatedAtDesc("shared-token"))
                .thenReturn(java.util.List.of(newer, older));

        ResponseEntity<Void> response = controller.unregisterToken(principal, "shared-token", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(tokenRepository).deleteByToken("shared-token");
        verify(tokenRepository, never()).deleteByUserIdAndToken(any(), any());
    }

    @Test
    public void unregisterTokenBySupersededSharedDeviceAccountKeepsCurrentOwner() {
        UUID newUserId = UUID.randomUUID();
        User old = mock(User.class);
        when(old.getId()).thenReturn(userId);
        User current = mock(User.class);
        when(current.getId()).thenReturn(newUserId);
        UserDeviceToken older = sharedRow(old, "shared-token", Instant.parse("2026-12-01T00:00:00Z"));
        UserDeviceToken newer = sharedRow(current, "shared-token", Instant.parse("2026-12-02T00:00:00Z"));
        when(tokenRepository.findAllByTokenOrderByUpdatedAtDesc("shared-token"))
                .thenReturn(java.util.List.of(newer, older));

        controller.unregisterToken(principal, "shared-token", null);

        verify(tokenRepository).deleteByUserIdAndToken(userId, "shared-token");
        verify(tokenRepository, never()).deleteByToken("shared-token");
    }

    private static UserDeviceToken sharedRow(User user, String token, Instant updatedAt) {
        UserDeviceToken row = mock(UserDeviceToken.class);
        when(row.getUser()).thenReturn(user);
        when(row.getToken()).thenReturn(token);
        when(row.getUpdatedAt()).thenReturn(updatedAt);
        return row;
    }

    @Test
    public void rejectsUnauthenticatedCaller() {
        DeviceTokenRequest request = new DeviceTokenRequest("token", "ANDROID", "label");
        assertThatThrownBy(() -> controller.registerToken(null, request))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.UNAUTHORIZED);

        assertThatThrownBy(() -> controller.unregisterToken(null, "token", null))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.UNAUTHORIZED);
    }

    @Test
    public void rejectsBlankToken() {
        DeviceTokenRequest request = new DeviceTokenRequest("   ", "ANDROID", "label");
        assertThatThrownBy(() -> controller.registerToken(principal, request))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> controller.unregisterToken(principal, "  ", null))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void registerEleventhDistinctTokenEvictsOldestUpdatedToken() {
        User user = mock(User.class);
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(tokenRepository.findByUserIdAndToken(userId, "token-11")).thenReturn(Optional.empty());
        when(tokenRepository.save(any(UserDeviceToken.class))).thenAnswer(inv -> inv.getArgument(0));

        UserDeviceToken oldest = tokenWithUpdatedAt(user, "token-0", Instant.parse("2026-12-01T00:00:00Z"));
        java.util.List<UserDeviceToken> existing = new java.util.ArrayList<>();
        for (int i = 1; i < 10; i++) {
            existing.add(tokenWithUpdatedAt(user, "token-" + i,
                    Instant.parse("2026-12-02T00:00:00Z").plusSeconds(i * 60L)));
        }
        existing.add(oldest); // put oldest last in list to prove comparator picks earliest updatedAt
        when(tokenRepository.findByUserId(userId)).thenReturn(existing);

        controller.registerToken(principal, new DeviceTokenRequest("token-11", "ANDROID", "Pixel 10"));

        verify(tokenRepository).delete(oldest);
        verify(tokenRepository).flush();
        verify(tokenRepository).save(any(UserDeviceToken.class));
    }

    private static UserDeviceToken tokenWithUpdatedAt(User user, String token, Instant updatedAt) {
        UserDeviceToken entity = mock(UserDeviceToken.class);
        when(entity.getUpdatedAt()).thenReturn(updatedAt);
        return entity;
    }
}
