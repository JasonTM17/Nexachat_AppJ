package com.nexachat.e2ee.service;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.e2ee.entity.E2eeDevice;
import com.nexachat.e2ee.repository.E2eeDeviceRepository;
@ExtendWith(MockitoExtension.class)
public class E2eeDeviceServiceTest {

    @Mock
    private E2eeDeviceRepository deviceRepository;
    @Mock
    private UserRepository userRepository;

    private E2eeDeviceService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID deviceId = UUID.randomUUID();
    private final String publicKey = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(new byte[32]);

    @BeforeEach
    public void setUp() {
        RateLimitService rateLimitService = mock(RateLimitService.class);
        org.mockito.Mockito.lenient().when(rateLimitService.tryConsume(anyString(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        service = new E2eeDeviceService(deviceRepository, userRepository,
                rateLimitService, Clock.systemUTC());
    }

    private User userWithId(UUID id) {
        User user = mock(User.class);
        org.mockito.Mockito.lenient().when(user.getId()).thenReturn(id);
        return user;
    }

    @Test
    public void register_losingTheDeviceIdRaceAnswersConflictNot500() {
        User owner = userWithId(userId);
        when(userRepository.findByIdForUpdate(userId))
                .thenReturn(Optional.of(owner));
        // The pre-check missed the row the racing winner committed.
        when(deviceRepository.findById(deviceId)).thenReturn(Optional.empty());
        when(deviceRepository.countByUser_IdAndRevokedAtIsNull(userId)).thenReturn(0L);
        when(deviceRepository.saveAndFlush(any(E2eeDevice.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        Instant now = Instant.now();
        JwtPrincipal principal = new JwtPrincipal(userId, now, now.plusSeconds(300), 0L);
        ApiException ex = catchThrowableOfType(
                () -> service.register(principal, deviceId, publicKey), ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.E2EE_DEVICE_CONFLICT);
    }

    @Test
    public void passwordChangeRevocationKeepsOnlyTheNamedDevice() {
        UUID keepDevice = UUID.randomUUID();

        service.revokeAllForUserExcept(userId, keepDevice);

        verify(deviceRepository).revokeAllForUserExcept(
                eq(userId), eq(keepDevice), any(Instant.class));
        verify(deviceRepository, never()).revokeAllForUser(any(), any());
    }

    @Test
    public void register_invalidKeysFailBeforeConsumingQuota() {
        RateLimitService rateLimitService = mock(RateLimitService.class);
        E2eeDeviceService strictService = new E2eeDeviceService(
                deviceRepository, userRepository, rateLimitService, Clock.systemUTC());
        Instant now = Instant.now();
        JwtPrincipal principal = new JwtPrincipal(userId, now, now.plusSeconds(300), 0L);

        ApiException badBase64 = catchThrowableOfType(
                () -> strictService.register(principal, deviceId, "not+valid/base64="), ApiException.class);
        assertThat(badBase64.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        String shortKey = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);
        ApiException shortPub = catchThrowableOfType(
                () -> strictService.register(principal, deviceId, shortKey), ApiException.class);
        assertThat(shortPub.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException badSigning = catchThrowableOfType(
                () -> strictService.register(principal, deviceId, publicKey, shortKey), ApiException.class);
        assertThat(badSigning.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        verify(rateLimitService, never()).tryConsume(anyString(), any(Long.class), any());
    }
}
