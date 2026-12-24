package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
/**
 * ADMIN-only inspection and revocation of an account's push-notification device
 * registrations ({@code user_device_tokens}).
 *
 * <p>Only public registration metadata is returned: the FCM registration token
 * itself never leaves the server, is never written to audit details, and is
 * not accepted from callers (revocation addresses the row id scoped to the
 * target user). Reads and revocations are purpose-bound, rate-limited, audited
 * and re-check the live ADMIN role under lock before touching rows.
 */
@Service
public class AdminUserDeviceService {

    public static final String PURPOSE = "FRAUD|IMPERSONATION|HARASSMENT|SECURITY";
    private static final int MAX_DEVICES = 100;
    private static final long LIST_PER_MINUTE = 30;
    private static final long REVOKE_PER_MINUTE = 10;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final UserRepository userRepository;
    private final AdminAuthorityService authority;

    public AdminUserDeviceService(JdbcTemplate jdbc,
                                  AdminAuditService audit,
                                  QuotaStore limits,
                                  UserRepository userRepository,
                                  AdminAuthorityService authority) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
        this.userRepository = userRepository;
        this.authority = authority;
    }

    public record DeviceItem(UUID id, String platform, String deviceLabel,
                             Instant createdAt, Instant updatedAt, Instant lastUsedAt) {
    }

    private record DeviceRow(UUID id, String platform) {
    }

    @Transactional
    public List<DeviceItem> list(UUID actorId, UUID userId, String purpose, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        String cleanPurpose = requirePurpose(purpose);
        consume("user-devices:" + actorId, LIST_PER_MINUTE, "Too many device requests");
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)", Boolean.class, userId))) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        audit.record(actorId, liveRole, "USER_DEVICES_VIEW", "USER",
                userId.toString(), cleanPurpose, Map.of(), ip);
        return jdbc.query("""
                SELECT id, platform, device_label, created_at, updated_at, last_used_at
                FROM user_device_tokens
                WHERE user_id = ?
                ORDER BY COALESCE(last_used_at, updated_at) DESC, id
                LIMIT ?
                """, (rs, row) -> new DeviceItem(
                rs.getObject("id", UUID.class),
                rs.getString("platform"),
                rs.getString("device_label"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"),
                instant(rs, "last_used_at")), userId, MAX_DEVICES);
    }

    @Transactional
    public void revoke(UUID actorId, UUID userId, UUID deviceId, String purpose,
                       String reason, String ip) {
        requireLiveAdmin(actorId);
        String cleanPurpose = requirePurpose(purpose);
        String cleanReason = requireReason(reason);
        consume("user-device-revoke:" + actorId, REVOKE_PER_MINUTE,
                "Too many device revocations");
        // Canonical actor/target lock order matches session revocation.
        User.Role liveRole = authority.lockActiveStaffWithUser(
                actorId, userId, true, User.Role.ADMIN);
        userRepository.findByIdForUpdate(userId)
                .filter(user -> user.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND,
                        "User not found"));
        List<DeviceRow> rows = jdbc.query("""
                SELECT id, platform FROM user_device_tokens
                WHERE id = ? AND user_id = ? FOR UPDATE
                """, (rs, row) -> new DeviceRow(
                rs.getObject("id", UUID.class),
                rs.getString("platform")), deviceId, userId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Device not found");
        }
        String platform = rows.getFirst().platform();
        int deleted = jdbc.update(
                "DELETE FROM user_device_tokens WHERE id = ? AND user_id = ?",
                deviceId, userId);
        if (deleted == 0) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Device not found");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("deviceId", deviceId.toString());
        detail.put("platform", platform == null ? "" : platform);
        detail.put("purpose", cleanPurpose);
        audit.record(actorId, liveRole, "USER_DEVICE_REVOKE", "USER",
                userId.toString(), cleanReason, detail, ip);
    }

    private void requireLiveAdmin(UUID actorId) {
        if (actorId == null || !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM users
                               WHERE id = ? AND role = 'ADMIN'
                                 AND suspended_at IS NULL AND deleted_at IS NULL)
                """, Boolean.class, actorId))) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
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

    private static String requirePurpose(String raw) {
        if (raw == null || !raw.matches(PURPOSE)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "purpose must be FRAUD, IMPERSONATION, HARASSMENT or SECURITY");
        }
        return raw;
    }

    private static String requireReason(String raw) {
        if (raw == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        String clean = raw.strip();
        if (clean.isEmpty() || clean.length() > 500 || clean.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        return clean;
    }

    private static Instant instant(java.sql.ResultSet rs, String column)
            throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
