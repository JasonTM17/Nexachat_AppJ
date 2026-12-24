package com.nexachat.notification.service;


import com.nexachat.notification.support.DeviceTokenOwners;
import com.nexachat.notification.model.PushResult;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Service
public class DefaultFcmPushService implements FcmPushService {
    // Leaves enough headroom for the fixed CALL_INVITE pointer fields so the
    // serialized data payload stays below the client's 512-byte drop ceiling.
    private static final int MAX_CALLER_NAME_UTF8_BYTES = 96;
    private static final int MAX_SENDER_NAME_UTF8_BYTES = 96;
    private static final int MAX_GROUP_CALL_TEXT_UTF8_BYTES = 64;
    private static final long GROUP_CALL_ALERT_TTL_MS = 90_000L;
    private static final long CALL_TERMINAL_TTL_MS = 120_000L;

    private static final Logger log = LoggerFactory.getLogger(DefaultFcmPushService.class);
    private static final long DEFAULT_RING_TIMEOUT_MS = 45_000L;

    private final UserDeviceTokenRepository tokenRepository;
    private final FcmGateway fcmGateway;
    private final DeviceTokenService deviceTokenService;
    private final long ringTimeoutMs;

    public DefaultFcmPushService(UserDeviceTokenRepository tokenRepository, FcmGateway fcmGateway) {
        this(tokenRepository, fcmGateway, null, DEFAULT_RING_TIMEOUT_MS);
    }

    public DefaultFcmPushService(
            UserDeviceTokenRepository tokenRepository,
            FcmGateway fcmGateway,
            DeviceTokenService deviceTokenService) {
        this(tokenRepository, fcmGateway, deviceTokenService, DEFAULT_RING_TIMEOUT_MS);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DefaultFcmPushService(UserDeviceTokenRepository tokenRepository,
                                 FcmGateway fcmGateway,
                                 @org.springframework.context.annotation.Lazy
                                 DeviceTokenService deviceTokenService,
                                 @org.springframework.beans.factory.annotation.Value(
                                         "${nexachat.calls.ring-timeout-ms:45000}")
                                 long ringTimeoutMs) {
        if (ringTimeoutMs < 1L) {
            throw new IllegalArgumentException("ringTimeoutMs must be positive");
        }
        this.tokenRepository = tokenRepository;
        this.fcmGateway = fcmGateway;
        this.deviceTokenService = deviceTokenService;
        this.ringTimeoutMs = ringTimeoutMs;
    }

    @Override
    public void sendNewMessageNotification(UUID recipientId, UUID conversationId, UUID messageId,
                                          long seq, String senderName, boolean mentioned) {
        if (recipientId == null) {
            return;
        }
        List<UserDeviceToken> tokens = tokenRepository.findByUserId(recipientId);
        if (tokens.isEmpty()) {
            return;
        }
        sendNewMessageNotification(
                recipientId, tokens, conversationId, messageId, seq, senderName, mentioned);
    }

    @Override
    public void sendNewMessageNotification(List<UserDeviceToken> tokens, UUID conversationId,
                                          UUID messageId, long seq, String senderName,
                                          boolean mentioned) {
        if (tokens == null || tokens.isEmpty()) {
            return;
        }

        // A shared token may be registered to multiple accounts. Keep each
        // account's audience explicit so the client can reject the other one.
        Map<UUID, List<UserDeviceToken>> byRecipient = new LinkedHashMap<>();
        for (UserDeviceToken token : tokens) {
            if (token.getUser() == null || token.getUser().getId() == null) {
                continue;
            }
            byRecipient.computeIfAbsent(token.getUser().getId(), ignored -> new ArrayList<>())
                    .add(token);
        }
        byRecipient.forEach((recipientId, recipientTokens) -> sendNewMessageNotification(
                recipientId, recipientTokens, conversationId, messageId, seq, senderName, mentioned));
    }

    @Override
    public void sendNewMessageNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID conversationId,
            UUID messageId,
            long seq,
            String senderName,
            boolean mentioned) {
        if (recipientId == null || tokens == null || tokens.isEmpty()) {
            return;
        }

        // Pointer only: the payload carries ids the app can use to sync, never
        // message content, which would sit in the push provider's store.
        Map<String, String> data = new HashMap<>();
        data.put("type", "NEW_MESSAGE");
        data.put("recipientId", recipientId.toString());
        data.put("conversationId", conversationId.toString());
        data.put("messageId", messageId.toString());
        data.put("seq", String.valueOf(seq));
        data.put("senderName", truncateUtf8(senderName, MAX_SENDER_NAME_UTF8_BYTES));
        if (mentioned) {
            data.put("mentioned", "true");
        }

        dispatchToTokens(tokens, data, "HIGH", 86400L);
    }

    @Override
    public void sendCallInviteNotification(UUID recipientId, UUID callId, UUID conversationId,
                                          UUID callerId, String callerName, String callType, long timestamp) {
        if (recipientId == null) {
            return;
        }
        List<UserDeviceToken> owned = ownedTokensFor(recipientId);
        if (owned.isEmpty()) {
            return;
        }

        Map<String, String> data = new HashMap<>();
        data.put("type", "CALL_INVITE");
        data.put("callId", callId.toString());
        data.put("conversationId", conversationId.toString());
        data.put("callerId", callerId.toString());
        data.put("recipientId", recipientId.toString());
        data.put("callerName", truncateUtf8(callerName, MAX_CALLER_NAME_UTF8_BYTES));
        data.put("callType", callType != null ? callType : "AUDIO");
        data.put("timestamp", String.valueOf(timestamp));
        data.put("ringExpiresAt", String.valueOf(Math.addExact(timestamp, ringTimeoutMs)));

        dispatchToTokens(owned, data, "HIGH", 60L);
    }

    @Override
    public void sendCallEndedNotification(UUID recipientId, UUID callId, UUID conversationId,
                                          UUID callerId, String callerName, String reason,
                                          String callType, long timestampMs) {
        if (recipientId == null || callId == null || conversationId == null) {
            return;
        }
        List<UserDeviceToken> owned = ownedTokensFor(recipientId);
        if (owned.isEmpty()) {
            return;
        }
        Map<String, String> data = new HashMap<>();
        data.put("type", "CALL_ENDED");
        data.put("callId", callId.toString());
        data.put("conversationId", conversationId.toString());
        data.put("recipientId", recipientId.toString());
        if (callerId != null) {
            data.put("callerId", callerId.toString());
        }
        data.put("callerName", truncateUtf8(callerName, MAX_CALLER_NAME_UTF8_BYTES));
        data.put("reason", reason != null ? reason : "COMPLETED");
        data.put("callType", callType != null ? callType : "AUDIO");
        data.put("timestamp", String.valueOf(timestampMs));
        data.put("expiresAt", String.valueOf(Math.addExact(timestampMs, CALL_TERMINAL_TTL_MS)));
        dispatchToTokens(owned, data, "HIGH", 120L);
    }

    /** Tokens currently owned by {@code recipientId}; shared devices resolve to the newest account. */
    private List<UserDeviceToken> ownedTokensFor(UUID recipientId) {
        if (recipientId == null) {
            return List.of();
        }
        List<UserDeviceToken> tokens = tokenRepository.findByUserId(recipientId);
        if (tokens == null || tokens.isEmpty()) {
            return List.of();
        }
        List<String> tokenValues = tokens.stream()
                .map(UserDeviceToken::getToken)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .toList();
        if (tokenValues.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<UserDeviceToken>> rowsByAccount = new LinkedHashMap<>();
        for (UserDeviceToken row : tokenRepository.findByTokenIn(tokenValues)) {
            if (row == null || row.getUser() == null || row.getUser().getId() == null) {
                continue;
            }
            rowsByAccount.computeIfAbsent(row.getUser().getId(), ignored -> new ArrayList<>()).add(row);
        }
        List<UserDeviceToken> owned = DeviceTokenOwners.byCurrentOwner(rowsByAccount).get(recipientId);
        return owned == null ? List.of() : owned;
    }

    @Override
    public void sendSocialActivityNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID notificationId,
            String kind,
            UUID targetId,
            String actorName) {
        sendSocialActivityNotification(recipientId, tokens, notificationId, kind, targetId, null, actorName);
    }

    @Override
    public void sendSocialActivityNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID notificationId,
            String kind,
            UUID targetId,
            UUID actorId,
            String actorName) {
        if (recipientId == null || tokens == null || tokens.isEmpty()) {
            return;
        }
        Map<String, String> data = new HashMap<>();
        data.put("type", "SOCIAL_ACTIVITY");
        data.put("recipientId", recipientId.toString());
        data.put("notificationId", notificationId.toString());
        data.put("kind", kind != null ? kind : "");
        data.put("targetId", targetId != null ? targetId.toString() : "");
        if (actorId != null) {
            data.put("actorId", actorId.toString());
        }
        data.put("actorName", truncateUtf8(actorName, MAX_CALLER_NAME_UTF8_BYTES));
        // Friend-request lifecycle pushes must surface promptly even when the
        // recipient never opted into other social notifications; ordinary
        // social activity keeps normal priority.
        String priority = isRelationshipCritical(kind) ? "HIGH" : "NORMAL";
        dispatchToTokens(tokens, data, priority, 86400L);
    }

    @Override
    public void sendGroupCallStartedNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID conversationId,
            String groupName,
            UUID starterId,
            String starterName,
            boolean video,
            int participants,
            long timestampMs) {
        if (recipientId == null || conversationId == null || tokens == null || tokens.isEmpty()) {
            return;
        }
        Map<String, String> data = new HashMap<>();
        data.put("type", "GROUP_CALL_STARTED");
        data.put("recipientId", recipientId.toString());
        data.put("conversationId", conversationId.toString());
        if (starterId != null) {
            data.put("starterId", starterId.toString());
        }
        data.put("groupName", truncateUtf8(groupName, MAX_GROUP_CALL_TEXT_UTF8_BYTES));
        data.put("starterName", truncateUtf8(starterName, MAX_GROUP_CALL_TEXT_UTF8_BYTES));
        data.put("video", video ? "true" : "false");
        data.put("participants", String.valueOf(Math.max(1, participants)));
        data.put("timestamp", String.valueOf(timestampMs));
        data.put("expiresAt", String.valueOf(Math.addExact(timestampMs, GROUP_CALL_ALERT_TTL_MS)));
        dispatchToTokens(tokens, data, "HIGH", 60L);
    }

    @Override
    public void sendGroupCallEndedNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID conversationId,
            long timestampMs) {
        if (recipientId == null || conversationId == null || tokens == null || tokens.isEmpty()) {
            return;
        }
        Map<String, String> data = new HashMap<>();
        data.put("type", "GROUP_CALL_ENDED");
        data.put("recipientId", recipientId.toString());
        data.put("conversationId", conversationId.toString());
        data.put("timestamp", String.valueOf(timestampMs));
        dispatchToTokens(tokens, data, "HIGH", 60L);
    }

    private static boolean isRelationshipCritical(String kind) {
        return com.nexachat.activity.dto.ActivityModels.ActivityKind.FRIEND_REQUEST.name().equals(kind)
                || com.nexachat.activity.dto.ActivityModels.ActivityKind.FRIEND_ACCEPTED.name().equals(kind);
    }

    public static String truncateUtf8(String value, int maxBytes) {
        if (value == null) {
            return "";
        }
        if (value.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return value;
        }
        StringBuilder truncated = new StringBuilder();
        int used = 0;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            int width = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
            if (used + width > maxBytes) {
                break;
            }
            truncated.appendCodePoint(codePoint);
            used += width;
            offset += Character.charCount(codePoint);
        }
        return truncated.toString();
    }

    private void dispatchToTokens(List<UserDeviceToken> tokens, Map<String, String> data,
                                  String priority, long ttlSeconds) {
        // A shared physical device can hold one row per account; the same
        // token must still receive a given push exactly once.
        Set<String> dispatched = new HashSet<>();
        for (UserDeviceToken token : tokens) {
            String tokenValue = token.getToken();
            if (!dispatched.add(tokenValue)) {
                continue;
            }
            CompletableFuture<PushResult> future;
            try {
                future = fcmGateway.sendDataPush(tokenValue, data, priority, ttlSeconds);
            } catch (RuntimeException ex) {
                // Keep the dispatch loop alive for the recipient's other devices.
                log.warn("FCM push could not be dispatched (platform {}, error {})",
                        token.getPlatform(), ex.getClass().getSimpleName());
                continue;
            }
            if (future == null) {
                log.warn("FCM push returned no result (platform {})", token.getPlatform());
                continue;
            }
            future.whenComplete((result, error) -> {
                if (error != null) {
                    log.warn("FCM push transport failed (platform {}, error {})",
                            token.getPlatform(), error.getClass().getSimpleName());
                    return;
                }
                if (result == null) {
                    log.warn("FCM push returned no result (platform {})", token.getPlatform());
                    return;
                }
                if (result.success()) {
                    // Never log the registration token, message body, or
                    // user-supplied device label (may contain PII).
                    log.info("FCM push accepted (platform {})", token.getPlatform());
                } else if (result.unregistered()) {
                    // The registration token is a credential: identify the
                    // row by platform only, never by token or device label.
                    log.warn("FCM token expired/unregistered, removing device token (platform {})",
                            token.getPlatform());
                    try {
                        if (deviceTokenService != null) {
                            deviceTokenService.unregisterToken(tokenValue);
                        } else {
                            tokenRepository.deleteByToken(tokenValue);
                        }
                    } catch (Exception ex) {
                        // The exception message can echo SQL that carries the
                        // registration token, so log the type only.
                        log.error("Failed to unregister an expired device token: {}",
                                ex.getClass().getSimpleName());
                    }
                } else {
                    log.warn("FCM push rejected (platform {}, code {})",
                            token.getPlatform(), result.errorCode());
                }
            });
        }
    }
}
