package com.nexachat.notification.webpush;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import java.util.List;

/**
 * Configuration for browser Web Push (RFC 8291 aes128gcm + RFC 8292 VAPID).
 * Disabled gracefully (no-op, {@code webPushPublicKey=null}) when VAPID keys
 * are not supplied by the deployment environment.
 */
@ConfigurationProperties(prefix = "nexachat.web-push")
public record WebPushProperties(
        boolean enabled,
        String vapidPublicKey,
        String vapidPrivateKey,
        String subject,
        int ttlSeconds,
        int maxSubscriptionsPerUser,
        List<String> allowedEndpointHosts
) {
    private static final String DEFAULT_SUBJECT = "mailto:security@nexachat.io.vn";
    private static final int DEFAULT_TTL_SECONDS = 86_400;
    private static final int DEFAULT_MAX_SUBSCRIPTIONS = 10;

    @ConstructorBinding
    public WebPushProperties(
            boolean enabled,
            String vapidPublicKey,
            String vapidPrivateKey,
            String subject,
            int ttlSeconds,
            int maxSubscriptionsPerUser,
            List<String> allowedEndpointHosts
    ) {
        this.enabled = enabled;
        this.vapidPublicKey = vapidPublicKey == null ? "" : vapidPublicKey.trim();
        this.vapidPrivateKey = vapidPrivateKey == null ? "" : vapidPrivateKey.trim();
        this.subject = (subject == null || subject.isBlank()) ? DEFAULT_SUBJECT : subject.trim();
        this.ttlSeconds = ttlSeconds > 0 ? Math.min(ttlSeconds, 2_419_200) : DEFAULT_TTL_SECONDS;
        this.maxSubscriptionsPerUser = maxSubscriptionsPerUser > 0
                ? Math.min(maxSubscriptionsPerUser, 50)
                : DEFAULT_MAX_SUBSCRIPTIONS;
        this.allowedEndpointHosts = allowedEndpointHosts == null ? List.of() : List.copyOf(allowedEndpointHosts);
    }

    public boolean isConfigured() {
        return enabled && !vapidPublicKey.isBlank() && !vapidPrivateKey.isBlank();
    }

    public String effectivePublicKey() {
        return isConfigured() ? vapidPublicKey : null;
    }
}
