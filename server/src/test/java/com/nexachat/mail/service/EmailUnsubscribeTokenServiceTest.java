package com.nexachat.mail.service;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmailUnsubscribeTokenServiceTest {

    @Test
    void roundTripsValidTokenAndRejectsTamperedOrExpiredOrWrongSecret() {
        Instant now = Instant.parse("2026-12-26T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        EmailUnsubscribeTokenService service = new EmailUnsubscribeTokenService(
                "test-secret-0123456789abcdef0123456789", "https://api.nexachat.io.vn/", clock);
        UUID userId = UUID.randomUUID();

        String token = service.createToken(userId);
        assertEquals(userId, service.verifyAndExtractUserId(token).orElseThrow());

        String url = service.buildUnsubscribeUrl(userId);
        assertTrue(url.startsWith("https://api.nexachat.io.vn/api/v1/mail/unsubscribe?token="));

        // Tampered token rejected
        String tampered = token.substring(0, token.length() - 2)
                + (token.endsWith("A") ? "B" : "A") + "Z";
        assertTrue(service.verifyAndExtractUserId(tampered).isEmpty());
        assertTrue(service.verifyAndExtractUserId("invalid").isEmpty());
        assertTrue(service.verifyAndExtractUserId(null).isEmpty());

        // Different secret rejected
        EmailUnsubscribeTokenService other = new EmailUnsubscribeTokenService(
                "other-secret-0123456789abcdef0123456789", "https://api.nexachat.io.vn", clock);
        assertTrue(other.verifyAndExtractUserId(token).isEmpty());

        // Expired after 366 days
        EmailUnsubscribeTokenService future = new EmailUnsubscribeTokenService(
                "test-secret-0123456789abcdef0123456789", "https://api.nexachat.io.vn",
                Clock.fixed(now.plusSeconds(366L * 86400L), ZoneOffset.UTC));
        assertTrue(future.verifyAndExtractUserId(token).isEmpty());
    }
}
