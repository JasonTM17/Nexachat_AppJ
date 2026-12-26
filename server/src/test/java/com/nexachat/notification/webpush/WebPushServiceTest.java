package com.nexachat.notification.webpush;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebPushServiceTest {

    private static final String ENDPOINT = "https://fcm.googleapis.com/fcm/send/sub-1";
    private WebPushSubscriptionRepository repository;
    private WebPushGateway gateway;
    private String vapidPub;
    private String vapidPriv;
    private String uaPub;
    private String authB64;

    @BeforeEach
    void setUp() throws Exception {
        repository = mock(WebPushSubscriptionRepository.class);
        gateway = mock(WebPushGateway.class);

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair vapid = kpg.generateKeyPair();
        vapidPub = WebPushCrypto.encodeBase64Url(
                WebPushCrypto.encodeUncompressedP256PublicKey((ECPublicKey) vapid.getPublic()));
        vapidPriv = WebPushCrypto.encodeBase64Url(vapid.getPrivate().getEncoded());

        KeyPair ua = kpg.generateKeyPair();
        uaPub = WebPushCrypto.encodeBase64Url(
                WebPushCrypto.encodeUncompressedP256PublicKey((ECPublicKey) ua.getPublic()));
        byte[] auth = new byte[16];
        for (int i = 0; i < 16; i++) auth[i] = (byte) (i + 7);
        authB64 = WebPushCrypto.encodeBase64Url(auth);
    }

    @Test
    void upsertValidatesAndSavesThenPrunesBeyondMaxLimit() {
        WebPushProperties props = new WebPushProperties(true, vapidPub, vapidPriv, "mailto:test@nexachat.io.vn", 3600, 2, List.of());
        Clock clock = Clock.fixed(Instant.parse("2026-12-26T12:00:00Z"), ZoneOffset.UTC);
        WebPushService service = new WebPushService(props, repository, gateway, new ObjectMapper(), clock, Runnable::run);

        UUID userId = UUID.randomUUID();
        WebPushSubscription newest = WebPushSubscription.create(userId, ENDPOINT, uaPub, authB64, "UA", clock.instant());
        WebPushSubscription middle = WebPushSubscription.create(userId, "https://fcm.googleapis.com/fcm/send/sub-2", uaPub, authB64, "UA", clock.instant().minusSeconds(10));
        WebPushSubscription oldest = WebPushSubscription.create(userId, "https://fcm.googleapis.com/fcm/send/sub-3", uaPub, authB64, "UA", clock.instant().minusSeconds(20));

        when(repository.findByUserIdAndEndpoint(userId, ENDPOINT)).thenReturn(Optional.empty());
        when(repository.findByUserIdOrderByUpdatedAtDesc(userId)).thenReturn(List.of(newest, middle, oldest));

        service.upsertSubscription(userId, ENDPOINT, uaPub, authB64, "Chrome");

        verify(repository).save(any(WebPushSubscription.class));
        verify(repository).deleteAll(List.of(oldest));

        ApiException badEndpoint = catchThrowableOfType(
                () -> service.upsertSubscription(userId, "http://127.0.0.1/evil", uaPub, authB64, "Chrome"),
                ApiException.class);
        assertThat(badEndpoint.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void sendToUsersPrunesExpiredSubscriptionsAndNoOpsWhenUnconfigured() {
        UUID userId = UUID.randomUUID();
        Clock clock = Clock.fixed(Instant.parse("2026-12-26T12:00:00Z"), ZoneOffset.UTC);
        WebPushProperties disabled = new WebPushProperties(true, "", "", "mailto:test@nexachat.io.vn", 3600, 10, List.of());
        WebPushService disabledService = new WebPushService(disabled, repository, gateway, new ObjectMapper(), clock, Runnable::run);
        assertThat(disabledService.isConfigured()).isFalse();
        assertThat(disabledService.publicVapidKey()).isNull();
        disabledService.sendToUsers(List.of(userId), Map.of("title", "Hi"));
        verify(repository, never()).findByUserIdIn(any());

        WebPushProperties enabled = new WebPushProperties(true, vapidPub, vapidPriv, "mailto:test@nexachat.io.vn", 3600, 10, List.of());
        WebPushService service = new WebPushService(enabled, repository, gateway, new ObjectMapper(), clock, Runnable::run);
        WebPushSubscription sub = WebPushSubscription.create(userId, ENDPOINT, uaPub, authB64, "Chrome", clock.instant());
        when(repository.findByUserIdIn(List.of(userId))).thenReturn(List.of(sub));
        when(gateway.send(any(), any(), anyInt(), any())).thenReturn(WebPushGateway.Outcome.EXPIRED);

        service.sendToUsers(List.of(userId), Map.of("type", "NEW_MESSAGE", "title", "Alice", "body", "New message"));

        verify(gateway).send(any(), any(), eq(3600), any());
        verify(repository).deleteByEndpoint(ENDPOINT);
    }
}
