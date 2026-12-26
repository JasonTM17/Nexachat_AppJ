package com.nexachat.notification.webpush;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "web_push_subscriptions")
public class WebPushSubscription {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "endpoint", nullable = false, columnDefinition = "TEXT")
    private String endpoint;

    @Column(name = "p256dh", nullable = false, length = 255)
    private String p256dh;

    @Column(name = "auth_secret", nullable = false, length = 255)
    private String authSecret;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    protected WebPushSubscription() {
    }

    public static WebPushSubscription create(
            UUID userId,
            String endpoint,
            String p256dh,
            String authSecret,
            String userAgent,
            Instant now
    ) {
        WebPushSubscription row = new WebPushSubscription();
        row.id = UUID.randomUUID();
        row.userId = userId;
        row.endpoint = endpoint;
        row.p256dh = p256dh;
        row.authSecret = authSecret;
        row.userAgent = truncate(userAgent, 255);
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public void updateKeys(String p256dh, String authSecret, String userAgent, Instant now) {
        this.p256dh = p256dh;
        this.authSecret = authSecret;
        if (userAgent != null && !userAgent.isBlank()) {
            this.userAgent = truncate(userAgent, 255);
        }
        this.updatedAt = now;
    }

    public void markUsed(Instant now) {
        this.lastUsedAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public String getP256dh() {
        return p256dh;
    }

    public String getAuthSecret() {
        return authSecret;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    private static String truncate(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
