package com.nexachat.recovery;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.recovery.model.EmailOtpRecord;
import com.nexachat.recovery.model.OtpPurpose;
import com.nexachat.recovery.repository.EmailOtpRepository;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.recovery.service.OtpAttemptRecorder;
import com.nexachat.recovery.support.OtpCodeHasher;
public class EmailOtpClockBoundaryTest {

    private static final UUID USER_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Instant NOW = Instant.parse("2026-11-11T12:00:00Z");

    @Test
    public void codeExpiresAtTheExactExpiryInstant() {
        UserRepository users = mock(UserRepository.class);
        EmailOtpRepository otps = mock(EmailOtpRepository.class);
        OtpCodeHasher hasher = mock(OtpCodeHasher.class);
        OtpAttemptRecorder attempts = mock(OtpAttemptRecorder.class);
        User user = verifiedUser();
        EmailOtpRecord candidate = new EmailOtpRecord(
                UUID.randomUUID(), USER_ID, OtpPurpose.DELETE_ACCOUNT, "owner@example.com",
                "a".repeat(64), NOW, 0, null);
        when(otps.findActive(USER_ID, OtpPurpose.DELETE_ACCOUNT, "owner@example.com"))
                .thenReturn(Optional.of(candidate));
        EmailOtpService service = service(users, otps, hasher, attempts);

        assertThat(service.consume(user, OtpPurpose.DELETE_ACCOUNT, "123456")).isFalse();

        verify(hasher).dummyCompare(OtpPurpose.DELETE_ACCOUNT, "123456");
        verify(attempts, never()).recordWrongAttempt(any(), any());
        verify(otps, never()).consume(any(), any());
    }

    @Test
    public void resendCooldownAllowsExactlySixtySecondsAndRejectsOneNanosecondBefore() {
        UserRepository users = mock(UserRepository.class);
        EmailOtpRepository otps = mock(EmailOtpRepository.class);
        OtpCodeHasher hasher = mock(OtpCodeHasher.class);
        OtpAttemptRecorder attempts = mock(OtpAttemptRecorder.class);
        User user = verifiedUser();
        when(user.getPasswordHash()).thenReturn("verified-password-hash");
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
        when(users.existsVerifiedEmailForOtherUser("next@example.com", USER_ID)).thenReturn(false);
        when(hasher.newCode()).thenReturn("123456");
        when(hasher.hash(USER_ID, OtpPurpose.VERIFY_EMAIL, "123456")).thenReturn("b".repeat(64));
        when(otps.latestCreatedAt(USER_ID, OtpPurpose.VERIFY_EMAIL)).thenReturn(NOW.minusSeconds(60));
        EmailOtpService service = service(users, otps, hasher, attempts);

        assertThat(service.beginEmailVerification(USER_ID, "next@example.com", "verified-password-hash").code())
                .isEqualTo("123456");
        verify(otps).insert(any(), eq(USER_ID), eq(OtpPurpose.VERIFY_EMAIL), eq("next@example.com"),
                eq("b".repeat(64)), eq(NOW.plus(EmailOtpService.CODE_TTL)), eq(NOW));

        when(otps.latestCreatedAt(USER_ID, OtpPurpose.VERIFY_EMAIL))
                .thenReturn(NOW.minusSeconds(60).plusNanos(1));
        assertThatThrownBy(() -> service.beginEmailVerification(
                USER_ID, "next@example.com", "verified-password-hash"))
                .isInstanceOf(ApiException.class);
    }

    @Test
    public void beginEmailVerificationRejectsPasswordChangedAfterReauthentication() {
        UserRepository users = mock(UserRepository.class);
        EmailOtpRepository otps = mock(EmailOtpRepository.class);
        OtpCodeHasher hasher = mock(OtpCodeHasher.class);
        OtpAttemptRecorder attempts = mock(OtpAttemptRecorder.class);
        User user = verifiedUser();
        when(user.getPasswordHash()).thenReturn("new-password-hash");
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
        EmailOtpService service = service(users, otps, hasher, attempts);

        assertThatThrownBy(() -> service.beginEmailVerification(
                USER_ID, "next@example.com", "old-password-hash"))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode())
                .isEqualTo(ApiErrorCode.WRONG_PASSWORD);

        verifyNoInteractions(otps);
    }

    @Test
    public void emailChangeReauthenticationFailsClosedForPasswordlessAndWrongPasswords() {
        UserRepository users = mock(UserRepository.class);
        EmailOtpRepository otps = mock(EmailOtpRepository.class);
        OtpCodeHasher hasher = mock(OtpCodeHasher.class);
        OtpAttemptRecorder attempts = mock(OtpAttemptRecorder.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = mock(User.class);
        when(user.getDeletedAt()).thenReturn(null);
        when(users.findById(USER_ID)).thenReturn(Optional.of(user));
        EmailOtpService service = new EmailOtpService(
                users, otps, hasher, attempts, Clock.fixed(NOW, ZoneOffset.UTC), encoder);

        when(user.getPasswordHash()).thenReturn(null);
        assertThatThrownBy(() -> service.requireEmailChangePassword(USER_ID, "secret123"))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode())
                .isEqualTo(ApiErrorCode.REAUTH_REQUIRED);

        when(user.getPasswordHash()).thenReturn("$2a$10$stored-hash");
        when(encoder.matches("wrong-password", "$2a$10$stored-hash")).thenReturn(false);
        assertThatThrownBy(() -> service.requireEmailChangePassword(USER_ID, "wrong-password"))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode())
                .isEqualTo(ApiErrorCode.WRONG_PASSWORD);
        assertThatThrownBy(() -> service.requireEmailChangePassword(USER_ID, null))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode())
                .isEqualTo(ApiErrorCode.WRONG_PASSWORD);

        when(encoder.matches("secret123", "$2a$10$stored-hash")).thenReturn(true);
        assertThat(service.requireEmailChangePassword(USER_ID, "secret123")).isEqualTo("$2a$10$stored-hash");
        verifyNoInteractions(otps);
    }

    @Test
    public void removeEmailFailsClosedWhenPasswordEncoderIsUnavailableOnPasswordedAccount() {
        UserRepository users = mock(UserRepository.class);
        EmailOtpRepository otps = mock(EmailOtpRepository.class);
        OtpCodeHasher hasher = mock(OtpCodeHasher.class);
        OtpAttemptRecorder attempts = mock(OtpAttemptRecorder.class);
        User user = mock(User.class);
        when(user.getDeletedAt()).thenReturn(null);
        when(user.getPhone()).thenReturn("+84905551122");
        when(user.getPasswordHash()).thenReturn("$2a$10$hash");
        when(users.findById(USER_ID)).thenReturn(Optional.of(user));
        org.mockito.Mockito.lenient().when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
        EmailOtpService service = service(users, otps, hasher, attempts);

        assertThatThrownBy(() -> service.removeEmail(USER_ID, "secret123"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PasswordEncoder");
        verify(users, never()).save(any());
    }

    private static EmailOtpService service(UserRepository users,
                                           EmailOtpRepository otps,
                                           OtpCodeHasher hasher,
                                           OtpAttemptRecorder attempts) {
        return new EmailOtpService(users, otps, hasher, attempts, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static User verifiedUser() {
        User user = mock(User.class);
        when(user.getId()).thenReturn(USER_ID);
        when(user.getEmail()).thenReturn("owner@example.com");
        when(user.getDeletedAt()).thenReturn(null);
        when(user.hasVerifiedEmail()).thenReturn(true);
        return user;
    }
}
