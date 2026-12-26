package com.nexachat.notification.webpush;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class WebPushService {

    private static final Logger log = LoggerFactory.getLogger(WebPushService.class);
    private static final int MAX_PAYLOAD_BYTES = 3800;

    private final WebPushProperties properties;
    private final WebPushSubscriptionRepository repository;
    private final WebPushGateway gateway;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Executor executor;
    private final ExecutorService ownedExecutor;

    @Autowired
    public WebPushService(
            WebPushProperties properties,
            WebPushSubscriptionRepository repository,
            WebPushGateway gateway,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.properties = properties;
        this.repository = repository;
        this.gateway = gateway;
        this.objectMapper = objectMapper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        AtomicInteger threadSeq = new AtomicInteger(1);
        this.ownedExecutor = new ThreadPoolExecutor(
                1,
                2,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256),
                r -> {
                    Thread t = new Thread(r, "web-push-" + threadSeq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy());
        this.executor = this.ownedExecutor;
    }

    WebPushService(
            WebPushProperties properties,
            WebPushSubscriptionRepository repository,
            WebPushGateway gateway,
            ObjectMapper objectMapper,
            Clock clock,
            Executor directExecutor
    ) {
        this.properties = properties;
        this.repository = repository;
        this.gateway = gateway;
        this.objectMapper = objectMapper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.ownedExecutor = null;
        this.executor = directExecutor;
    }

    @PreDestroy
    public void shutdown() {
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    public boolean isConfigured() {
        return properties != null && properties.isConfigured();
    }

    public String publicVapidKey() {
        return properties == null ? null : properties.effectivePublicKey();
    }

    @Transactional
    public void upsertSubscription(UUID userId, String endpoint, String p256dh, String auth, String userAgent) {
        if (userId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        String normalizedEndpoint;
        byte[] p256dhBytes;
        byte[] authBytes;
        try {
            URI parsed = WebPushEndpointValidator.validateAndParse(endpoint, properties.allowedEndpointHosts());
            normalizedEndpoint = parsed.toString();
            p256dhBytes = WebPushCrypto.decodeBase64Url(p256dh);
            WebPushCrypto.decodeUncompressedP256PublicKey(p256dhBytes);
            authBytes = WebPushCrypto.decodeBase64Url(auth);
            if (authBytes.length != WebPushCrypto.AUTH_SECRET_LENGTH) {
                throw new IllegalArgumentException("Invalid Web Push auth secret length");
            }
        } catch (IllegalArgumentException ex) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, ex.getMessage());
        }

        String normalizedP256dh = WebPushCrypto.encodeBase64Url(p256dhBytes);
        String normalizedAuth = WebPushCrypto.encodeBase64Url(authBytes);
        Instant now = clock.instant();

        var existing = repository.findByUserIdAndEndpoint(userId, normalizedEndpoint);
        if (existing.isPresent()) {
            WebPushSubscription sub = existing.get();
            sub.updateKeys(normalizedP256dh, normalizedAuth, userAgent, now);
            repository.save(sub);
            return;
        }

        repository.save(WebPushSubscription.create(
                userId, normalizedEndpoint, normalizedP256dh, normalizedAuth, userAgent, now));

        List<WebPushSubscription> all = repository.findByUserIdOrderByUpdatedAtDesc(userId);
        int limit = properties.maxSubscriptionsPerUser();
        if (all.size() > limit) {
            repository.deleteAll(all.subList(limit, all.size()));
        }
    }

    @Transactional
    public void deleteSubscription(UUID userId, String endpoint) {
        if (userId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (endpoint == null || endpoint.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "endpoint is required");
        }
        repository.deleteByUserIdAndEndpoint(userId, endpoint.trim());
    }

    public void sendToUsers(Collection<UUID> userIds, Map<String, Object> payload) {
        if (!isConfigured() || userIds == null || userIds.isEmpty() || payload == null || payload.isEmpty()) {
            return;
        }
        byte[] plaintext;
        try {
            plaintext = objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException ex) {
            log.warn("Could not serialize Web Push payload");
            return;
        }
        if (plaintext.length > MAX_PAYLOAD_BYTES) {
            log.warn("Dropping oversized Web Push payload ({} bytes)", plaintext.length);
            return;
        }
        List<WebPushSubscription> subscriptions = repository.findByUserIdIn(userIds);
        if (subscriptions == null || subscriptions.isEmpty()) {
            return;
        }
        for (WebPushSubscription sub : subscriptions) {
            final String endpoint = sub.getEndpoint();
            final String p256dh = sub.getP256dh();
            final String auth = sub.getAuthSecret();
            executor.execute(() -> deliverOne(endpoint, p256dh, auth, plaintext));
        }
    }

    private void deliverOne(String endpoint, String p256dh, String auth, byte[] plaintext) {
        try {
            URI uri = WebPushEndpointValidator.validateAndParse(endpoint, properties.allowedEndpointHosts());
            byte[] uaKey = WebPushCrypto.decodeBase64Url(p256dh);
            byte[] authSecret = WebPushCrypto.decodeBase64Url(auth);
            byte[] encrypted = WebPushCrypto.encrypt(plaintext, uaKey, authSecret);
            String origin = WebPushEndpointValidator.extractOrigin(uri);
            String vapidHeader = WebPushCrypto.buildVapidAuthorizationHeader(
                    origin,
                    properties.subject(),
                    properties.vapidPublicKey(),
                    properties.vapidPrivateKey(),
                    clock.instant());
            WebPushGateway.Outcome outcome = gateway.send(uri, encrypted, properties.ttlSeconds(), vapidHeader);
            if (outcome == WebPushGateway.Outcome.EXPIRED) {
                repository.deleteByEndpoint(endpoint);
            }
        } catch (IllegalArgumentException ex) {
            log.warn("Pruning invalid Web Push subscription: {}", ex.getMessage());
            repository.deleteByEndpoint(endpoint);
        } catch (RuntimeException ex) {
            log.warn("Web Push dispatch error: {}", ex.getClass().getSimpleName());
        }
    }
}
