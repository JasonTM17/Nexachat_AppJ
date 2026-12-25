package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.notification.service.FcmGateway;
import com.nexachat.notification.model.PushResult;
import com.nexachat.user.entity.User;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import com.nexachat.admin.dto.AdminAuditRequests;
import com.nexachat.admin.model.AdminLiveRole;
/**
 * ADMIN-only notification operations: a rate-limited test push to one user's
 * registered devices (recorded in {@code admin_broadcast_history} and audited)
 * and filtered history reads.
 *
 * <p>Payloads carry only explicit admin-entered title/body plus a history id;
 * registration tokens never leave the server or appear in history detail.
 * Actor and target rate limits prevent accidental spam.
 */
@Service
public class AdminNotificationService {

    static final int MAX_TITLE = 80;
    static final int MAX_BODY = 200;
    private static final int MAX_DEVICES = 10;
    private static final long ACTOR_PER_MINUTE = 5;
    private static final long TARGET_PER_MINUTE = 3;
    private static final long HISTORY_PER_MINUTE = 60;
    private static final long PUSH_TIMEOUT_SECONDS = 5;
    private static final Set<String> STATUSES =
            Set.of("SENT", "PARTIAL", "NO_DEVICES", "FAILED");

    private final JdbcTemplate jdbc;
    private final FcmGateway fcmGateway;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public AdminNotificationService(JdbcTemplate jdbc, FcmGateway fcmGateway,
                                    AdminAuditService audit, QuotaStore limits,
                                    ObjectMapper objectMapper) {
        this(jdbc, fcmGateway, audit, limits, objectMapper, null);
    }

    @Autowired
    public AdminNotificationService(JdbcTemplate jdbc, FcmGateway fcmGateway,
                                    AdminAuditService audit, QuotaStore limits,
                                    ObjectMapper objectMapper,
                                    ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.jdbc = jdbc;
        this.fcmGateway = fcmGateway;
        this.audit = audit;
        this.limits = limits;
        this.objectMapper = objectMapper;
        this.transactionManagerProvider = transactionManagerProvider;
    }

    public record TestPushRequest(UUID userId, String title, String body, String reason) {
    }

    public record TestPushResult(UUID historyId, String status, int deviceCount,
                                 int acceptedCount, Instant createdAt) {
    }

    public record BroadcastHistoryRow(UUID id, String kind, UUID requestedBy, UUID targetUserId,
                                      String title, String body, String reason, String status,
                                      int deviceCount, int acceptedCount,
                                      Map<String, Object> detail, Instant createdAt) {
    }

    public TestPushResult testPush(UUID actorId, TestPushRequest request, String ip) {
        // Fail fast before any FCM dispatch; the persist transaction below
        // repeats the check with FOR SHARE so a concurrent demotion/suspension
        // cannot commit between the authority check and the history/audit write.
        AdminLiveRole.requireActiveAdmin(jdbc, actorId);
        if (request == null || request.userId() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "userId is required");
        }
        String title = AdminAuditRequests.requireText(request.title(), MAX_TITLE, "title");
        String body = AdminAuditRequests.requireText(request.body(), MAX_BODY, "body");
        String reason = AdminAuditRequests.requireReason(request.reason());
        UUID targetUserId = request.userId();
        consume("admin-test-push:" + actorId, ACTOR_PER_MINUTE, "Too many test push requests");
        consume("admin-test-push-target:" + targetUserId, TARGET_PER_MINUTE,
                "Too many test pushes to this user");
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM users WHERE id = ? AND deleted_at IS NULL)
                """, Boolean.class, targetUserId);
        if (!Boolean.TRUE.equals(exists)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }

        // A token can be shared by several accounts on one physical device.
        // Only send to tokens whose CURRENT owner is the target account; an
        // older target-owned row on a phone now signed into another account
        // must not receive this admin test payload.
        List<DeviceRow> rows = jdbc.query("""
                SELECT token, platform FROM (
                    SELECT DISTINCT ON (token) token, platform, user_id
                    FROM user_device_tokens
                    WHERE token IN (SELECT token FROM user_device_tokens WHERE user_id = ?)
                    ORDER BY token,
                             updated_at DESC NULLS LAST,
                             last_used_at DESC NULLS LAST
                ) current_owner
                WHERE user_id = ?
                LIMIT ?
                """, (rs, rowNum) -> new DeviceRow(rs.getString("token"), rs.getString("platform")),
                targetUserId, targetUserId, MAX_DEVICES);
        Map<String, String> uniqueTokens = new LinkedHashMap<>();
        for (DeviceRow row : rows) {
            if (row.token() != null && !row.token().isBlank()) {
                uniqueTokens.putIfAbsent(row.token(), row.platform() == null ? "" : row.platform());
            }
        }
        int deviceCount = uniqueTokens.size();
        int accepted = 0;
        int rejected = 0;
        int unregistered = 0;
        UUID historyId = UUID.randomUUID();
        Instant createdAt = Instant.now();
        Map<String, Object> detail = new LinkedHashMap<>();
        String status;
        if (deviceCount == 0) {
            status = "NO_DEVICES";
            detail.put("accepted", 0);
            detail.put("rejected", 0);
            detail.put("unregistered", 0);
            detail.put("note", "Target account has no registered push devices");
        } else {
            Map<String, String> data = new LinkedHashMap<>();
            data.put("type", "ADMIN_TEST_PUSH");
            data.put("recipientId", targetUserId.toString());
            data.put("historyId", historyId.toString());
            data.put("title", title);
            data.put("body", body);
            data.put("sentAt", createdAt.toString());
            // Dispatch every device push first, then await them under one shared
            // deadline so N devices never multiply the request latency.
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(PUSH_TIMEOUT_SECONDS);
            List<CompletableFuture<PushResult>> pushes = new ArrayList<>(uniqueTokens.size());
            List<String> pushTokens = new ArrayList<>(uniqueTokens.size());
            for (Map.Entry<String, String> entry : uniqueTokens.entrySet()) {
                pushTokens.add(entry.getKey());
                try {
                    pushes.add(fcmGateway.sendDataPush(entry.getKey(), data, "HIGH", 600L));
                } catch (RuntimeException failure) {
                    pushes.add(null);
                }
            }
            for (int i = 0; i < pushes.size(); i++) {
                CompletableFuture<PushResult> future = pushes.get(i);
                String pushToken = pushTokens.get(i);
                try {
                    long remaining = deadlineNanos - System.nanoTime();
                    PushResult result = future == null || remaining <= 0L ? null
                            : future.get(remaining, TimeUnit.NANOSECONDS);
                    if (result != null && result.success()) {
                        accepted++;
                    } else {
                        rejected++;
                        if (result != null && result.unregistered()) {
                            unregistered++;
                            jdbc.update("""
                                    DELETE FROM user_device_tokens
                                    WHERE user_id = ? AND token = ?
                                    """, targetUserId, pushToken);
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    rejected++;
                } catch (Exception failure) {
                    rejected++;
                }
            }
            detail.put("accepted", accepted);
            detail.put("rejected", rejected);
            detail.put("unregistered", unregistered);
            if (accepted == 0) {
                status = "FAILED";
            } else if (accepted == deviceCount) {
                status = "SENT";
            } else {
                status = "PARTIAL";
            }
        }
        String detailJson = toJson(detail);
        String finalStatus = status;
        String finalTitle = title;
        String finalBody = body;
        String finalReason = reason;
        int finalDeviceCount = deviceCount;
        int finalAccepted = accepted;
        Runnable persist = () -> {
            AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
            jdbc.update("""
                    INSERT INTO admin_broadcast_history
                        (id, kind, requested_by, target_user_id, title, body, reason, status,
                         device_count, accepted_count, detail, created_at)
                    VALUES (?, 'TEST_PUSH', ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                    """, historyId, actorId, targetUserId, finalTitle, finalBody, finalReason,
                    finalStatus, finalDeviceCount, finalAccepted, detailJson, Timestamp.from(createdAt));
            Map<String, Object> auditDetail = new LinkedHashMap<>();
            auditDetail.put("historyId", historyId.toString());
            auditDetail.put("kind", "TEST_PUSH");
            auditDetail.put("status", finalStatus);
            auditDetail.put("deviceCount", finalDeviceCount);
            auditDetail.put("acceptedCount", finalAccepted);
            audit.record(actorId, User.Role.ADMIN, "NOTIFICATION_TEST_PUSH", "USER",
                    targetUserId.toString(), finalReason, auditDetail, ip);
        };
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (txManager != null) {
            new TransactionTemplate(txManager).executeWithoutResult(txStatus -> persist.run());
        } else {
            persist.run();
        }
        return new TestPushResult(historyId, status, deviceCount, accepted, createdAt);
    }

    public List<BroadcastHistoryRow> history(UUID actorId, UUID targetUserId, String rawStatus,
                                             int limit) {
        AdminLiveRole.requireActiveAdmin(jdbc, actorId);
        consume("admin-broadcast-history:" + actorId, HISTORY_PER_MINUTE,
                "Too many broadcast history requests");
        String status = null;
        if (rawStatus != null && !rawStatus.isBlank()) {
            status = rawStatus.trim().toUpperCase(Locale.ROOT);
            if (!STATUSES.contains(status)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "status must be SENT, PARTIAL, NO_DEVICES or FAILED");
            }
        }
        int safeLimit = limit <= 0 ? 50 : Math.min(limit, 100);
        StringBuilder sql = new StringBuilder("""
                SELECT id, kind, requested_by, target_user_id, title, body, reason, status,
                       device_count, accepted_count, detail::text AS detail, created_at
                FROM admin_broadcast_history
                WHERE TRUE
                """);
        List<Object> params = new ArrayList<>();
        if (targetUserId != null) {
            sql.append(" AND target_user_id = ?");
            params.add(targetUserId);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        params.add(safeLimit);
        return jdbc.query(sql.toString(), this::mapHistory, params.toArray());
    }

    private BroadcastHistoryRow mapHistory(ResultSet rs, int rowNum) throws SQLException {
        return new BroadcastHistoryRow(
                rs.getObject("id", UUID.class),
                rs.getString("kind"),
                rs.getObject("requested_by", UUID.class),
                rs.getObject("target_user_id", UUID.class),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("reason"),
                rs.getString("status"),
                rs.getInt("device_count"),
                rs.getInt("accepted_count"),
                parseDetail(rs.getString("detail")),
                instant(rs, "created_at"));
    }

    private Map<String, Object> parseDetail(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() { });
        } catch (JsonProcessingException failure) {
            return Map.of("unparsed", true);
        }
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Failed to serialize broadcast detail", failure);
        }
    }

    private void consume(String bucket, long capacity, String message) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                bucket, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private record DeviceRow(String token, String platform) {
    }
}
