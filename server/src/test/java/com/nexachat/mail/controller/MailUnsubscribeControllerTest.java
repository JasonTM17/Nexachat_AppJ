package com.nexachat.mail.controller;

import com.nexachat.mail.service.EmailUnsubscribeTokenService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MailUnsubscribeControllerTest {

    @Test
    void getDoesNotMutateStateAndPostDisablesEmailNotifications() {
        EmailUnsubscribeTokenService tokens = new EmailUnsubscribeTokenService(
                "secret-0123456789abcdef0123456789", "https://api.nexachat.io.vn",
                Clock.fixed(Instant.parse("2026-12-26T12:00:00Z"), ZoneOffset.UTC));
        UserRepository userRepository = mock(UserRepository.class);
        MailUnsubscribeController controller = new MailUnsubscribeController(tokens, userRepository);
        UUID userId = UUID.randomUUID();
        User user = User.create("+84901234567", "hash", "User");
        user.changePreferredLanguage("vi");
        when(userRepository.findByIdAndDeletedAtIsNull(userId)).thenReturn(Optional.of(user));
        String token = tokens.createToken(userId);

        ResponseEntity<String> confirm = controller.confirmPage(token, null);
        assertEquals(HttpStatus.OK, confirm.getStatusCode());
        assertEquals("no-store", confirm.getHeaders().getCacheControl());
        assertTrue(confirm.getBody().contains("method=\"post\""));
        assertTrue(confirm.getBody().contains("Tắt thông báo qua email?"));
        verify(userRepository, never()).disableEmailNotificationsById(userId);

        ResponseEntity<String> done = controller.unsubscribe(token, null);
        assertEquals(HttpStatus.OK, done.getStatusCode());
        assertTrue(done.getBody().contains("Đã tắt thông báo qua email"));
        verify(userRepository).disableEmailNotificationsById(userId);

        ResponseEntity<String> invalid = controller.unsubscribe("bad-token", "ja");
        assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode());
        assertTrue(invalid.getBody().contains("リンクが無効または期限切れです"));
    }
}
