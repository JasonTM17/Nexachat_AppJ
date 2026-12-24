package com.nexachat.recovery;

import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.mail.service.MailSender;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.user.service.AccountDeletionService;
import com.nexachat.user.service.EmailRecoveryService;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.recovery.model.OtpMail;
import com.nexachat.recovery.model.OtpPurpose;
import com.nexachat.recovery.service.AccountRecoveryService;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.recovery.support.OtpMailDispatcher;
public class AccountRecoverySchedulingTest {

    @Test
    public void publicRequestDefersAccountLookupAndDummyWorkToTheQueuedTask() {
        String phone = "+84912345678";
        PhoneService phoneService = mock(PhoneService.class);
        UserRepository userRepository = mock(UserRepository.class);
        EmailOtpService otpService = mock(EmailOtpService.class);
        MailSender mailSender = mock(MailSender.class);
        QueuedTaskExecutor executor = new QueuedTaskExecutor();
        when(phoneService.toE164(phone)).thenReturn(phone);
        when(mailSender.isAvailable()).thenReturn(true);
        when(userRepository.findByPhoneAndDeletedAtIsNull(phone)).thenReturn(Optional.empty());

        OtpMailDispatcher dispatcher = new OtpMailDispatcher(mailSender, executor);
        AccountRecoveryService service = new AccountRecoveryService(
                userRepository,
                phoneService,
                otpService,
                dispatcher,
                mailSender,
                new RateLimitService(),
                mock(AccountDeletionService.class),
                mock(AuthService.class),
                mock(StompRevocationFence.class));

        service.requestAccountDeletion(phone);

        verify(userRepository, never()).findByPhoneAndDeletedAtIsNull(phone);
        assertThat(executor.size()).isEqualTo(1);

        executor.runNext();

        verify(userRepository).findByPhoneAndDeletedAtIsNull(phone);
        verify(otpService).performDummyWork(OtpPurpose.DELETE_ACCOUNT);
    }

    @Test
    public void emailOwnershipCheckIsDeferredAndDoesNotSendOnConflict() {
        UUID userId = UUID.randomUUID();
        String email = "claimed@example.com";
        String password = "secret123";
        String verifiedHash = "verified-password-hash";
        EmailOtpService otpService = mock(EmailOtpService.class);
        MailSender mailSender = mock(MailSender.class);
        QueuedTaskExecutor executor = new QueuedTaskExecutor();
        when(mailSender.isAvailable()).thenReturn(true);
        when(otpService.requireEmailChangePassword(userId, password)).thenReturn(verifiedHash);
        when(otpService.beginEmailVerification(userId, email, verifiedHash)).thenThrow(
                ApiException.of(ApiErrorCode.EMAIL_ALREADY_IN_USE, "Recovery email is already in use"));

        OtpMailDispatcher dispatcher = new OtpMailDispatcher(mailSender, executor);
        EmailRecoveryService service = new EmailRecoveryService(
                otpService, mailSender, dispatcher, new RateLimitService());

        service.requestVerification(userId, email, password);

        verify(otpService).requireEmailChangePassword(userId, password);
        verify(otpService, never()).beginEmailVerification(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        assertThat(executor.size()).isEqualTo(1);
        executor.runNext();

        verify(otpService).beginEmailVerification(userId, email, verifiedHash);
        verify(mailSender, never()).sendOtp(org.mockito.ArgumentMatchers.any(OtpEmail.class));
    }

    @Test
    public void wrongPasswordIsRejectedBeforeCooldownBudgetOrDispatch() {
        UUID userId = UUID.randomUUID();
        EmailOtpService otpService = mock(EmailOtpService.class);
        MailSender mailSender = mock(MailSender.class);
        QueuedTaskExecutor executor = new QueuedTaskExecutor();
        when(mailSender.isAvailable()).thenReturn(true);
        when(otpService.requireEmailChangePassword(userId, "wrong-password")).thenThrow(
                ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect"));
        EmailRecoveryService service = new EmailRecoveryService(
                otpService, mailSender, new OtpMailDispatcher(mailSender, executor), new RateLimitService());

        assertThatThrownBy(() -> service.requestVerification(userId, "new@example.com", "wrong-password"))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode())
                .isEqualTo(ApiErrorCode.WRONG_PASSWORD);

        assertThat(executor.size()).isZero();
        verify(otpService, never()).requireEmailVerificationCooldown(userId);
        verify(otpService, never()).beginEmailVerification(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        verify(mailSender, never()).sendOtp(org.mockito.ArgumentMatchers.any(OtpEmail.class));
    }

    @Test
    public void emailAddressRequestLimitRemainsNeutralAndSuppressesSixthDelivery() {
        String email = "shared@example.com";
        String password = "secret123";
        EmailOtpService otpService = mock(EmailOtpService.class);
        MailSender mailSender = mock(MailSender.class);
        QueuedTaskExecutor executor = new QueuedTaskExecutor();
        when(mailSender.isAvailable()).thenReturn(true);
        EmailRecoveryService service = new EmailRecoveryService(
                otpService, mailSender, new OtpMailDispatcher(mailSender, executor), new RateLimitService());

        UUID overLimitUser = null;
        for (int index = 0; index < 6; index++) {
            UUID userId = UUID.randomUUID();
            String verifiedHash = "verified-hash-" + index;
            when(otpService.requireEmailChangePassword(userId, password)).thenReturn(verifiedHash);
            if (index < 5) {
                when(otpService.beginEmailVerification(userId, email, verifiedHash)).thenReturn(
                        new OtpMail(UUID.randomUUID(), email, OtpPurpose.VERIFY_EMAIL, "123456"));
            } else {
                overLimitUser = userId;
            }
            service.requestVerification(userId, email, password);
            assertThat(executor.size()).isEqualTo(1);
            executor.runNext();
        }

        verify(otpService, times(5)).beginEmailVerification(
                org.mockito.ArgumentMatchers.any(UUID.class), org.mockito.ArgumentMatchers.eq(email),
                org.mockito.ArgumentMatchers.any());
        verify(otpService, never()).beginEmailVerification(
                org.mockito.ArgumentMatchers.eq(overLimitUser), org.mockito.ArgumentMatchers.eq(email),
                org.mockito.ArgumentMatchers.any());
        verify(mailSender, times(5)).sendOtp(org.mockito.ArgumentMatchers.argThat(sent ->
                sent.recipient().equals(email) && sent.purpose() == OtpPurpose.VERIFY_EMAIL
                        && sent.code().equals("123456") && sent.idempotencyKey().startsWith("otp-")));
    }

    private static final class QueuedTaskExecutor implements TaskExecutor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        public int size() {
            return tasks.size();
        }

        public void runNext() {
            tasks.remove().run();
        }
    }
}
