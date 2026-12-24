package com.nexachat.e2ee.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.message.service.MessageService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.e2ee.config.E2eeProperties;
import com.nexachat.e2ee.entity.E2eeDevice;
import com.nexachat.e2ee.repository.E2eeDeviceRepository;
/**
 * Runtime E2EE policy, metadata visibility and audited admin controls.
 *
 * <p>True end-to-end encryption holds: this service never stores, reads, or
 * exposes private keys, wrapped content keys, ciphertext, or decrypted text.
 * Admin controls cover rollout policy, public device-key metadata/revocation,
 * and emergency conversation disablement (leaving historical ciphertext
 * permanently encrypted).</p>
 */
@Service
@Profile("!test")
public class E2eeSettingsService {

    public static final int DEFAULT_MAX_ACTIVE_DEVICES = E2eeDeviceService.MAX_ACTIVE_DEVICES;
    public static final int MIN_MAX_ACTIVE_DEVICES = 1;
    public static final int MAX_CONFIGURABLE_DEVICES = 20;
    public static final int MAX_SEARCH_LENGTH = 100;
    private static final int MAX_PAGE_SIZE = 100;

    public record EffectivePolicy(
            long revision,
            boolean activationEnabled,
            Boolean activationOverride,
            boolean envActivationDefault,
            boolean requireV2,
            boolean settingsUiEnabled,
            Boolean settingsUiOverride,
            int maxActiveDevices,
            UUID updatedBy,
            Instant updatedAt,
            String updatedReason) {

        /** True when an admin explicitly turned activation ON in DB policy. */
        public boolean serverManagedActivation() {
            return Boolean.TRUE.equals(activationOverride);
        }
    }

    public record ClientPolicy(
            boolean activationEnabled,
            boolean requireV2,
            /**
             * Tri-state, matching the admin override: {@code null} inherits the
             * client's compiled default, {@code true} shows the UI and
             * {@code false} hides it. Never collapse {@code null} to {@code false}
             * here; clients need to distinguish inherit from an explicit off.
             */
            Boolean settingsUiEnabled,
            int maxActiveDevices,
            boolean serverManagedActivation) {
    }

    public record OverviewStats(
            long activeDevices,
            long v2CapableDevices,
            long revokedDevices,
            long usersWithActiveDevice,
            long enabledConversations,
            long v2Conversations,
            long v1Conversations,
            long overCapUsers) {
    }

    public record AdminSnapshot(EffectivePolicy settings, OverviewStats overview) {
    }

    public record DeviceMetadata(
            UUID id,
            UUID userId,
            String fingerprint,
            String signingKeyFingerprint,
            boolean supportsV2,
            Instant createdAt,
            Instant revokedAt,
            UUID revokedBy,
            String revokeReason) {
    }

    /** Global device roster row: public key fingerprints and owner display name only. */
    public record DeviceRosterEntry(
            UUID id,
            UUID userId,
            String userName,
            String fingerprint,
            String signingKeyFingerprint,
            boolean supportsV2,
            Instant createdAt,
            Instant revokedAt,
            UUID revokedBy,
            String revokeReason) {
    }

    /** One immutable E2EE policy revision record with provenance and before/after state. */
    public record PolicyHistoryEntry(
            long id,
            long revision,
            UUID actorId,
            String actorName,
            String actorRole,
            Map<String, Object> before,
            Map<String, Object> after,
            String reason,
            Instant createdAt) {
    }

    /** Safe public device metadata shown for an over-cap user (never key material). */
    public record OverCapDevice(
            UUID id,
            String fingerprint,
            String signingKeyFingerprint,
            boolean supportsV2,
            Instant createdAt) {
    }

    public record OverCapUser(
            UUID userId,
            String userName,
            int activeDeviceCount,
            int overBy,
            List<OverCapDevice> devices) {
    }

    public record OverCapPage(
            int maxActiveDevices,
            List<OverCapUser> items,
            int page,
            int size,
            long total,
            boolean hasMore) {
    }

    /** Result of an audited admin revoke-all for one account. */
    public record RevokeAllResult(
            UUID userId,
            int revokedCount,
            List<UUID> revokedDeviceIds,
            Instant revokedAt) {
    }

    /** Safe per-device metadata in the conversation detail drawer (fingerprints only). */
    public record AdminDeviceView(
            UUID id,
            String fingerprint,
            String signingKeyFingerprint,
            boolean supportsV2,
            Instant createdAt,
            Instant revokedAt,
            UUID revokedBy,
            String revokeReason) {
    }

    public record ConversationMemberDevices(
            UUID userId,
            String displayName,
            int activeDeviceCount,
            int revokedDeviceCount,
            boolean hasActiveDevice,
            boolean allActiveSupportV2,
            List<AdminDeviceView> devices) {
    }

    public record ConversationDeviceSummary(
            int activeDevices,
            int revokedDevices,
            int v2CapableActiveDevices,
            boolean allMembersHaveActiveDevice,
            boolean allActiveDevicesSupportV2) {
    }

    public record ConversationRevocationSummary(
            int revokedDevices,
            int activeDevices,
            int membersWithRevokedDevices,
            Instant lastRevokedAt) {
    }

    public record ConversationDetail(
            UUID conversationId,
            String type,
            String title,
            boolean e2eeEnabled,
            int e2eeVersion,
            int memberCount,
            List<ConversationMemberDevices> members,
            ConversationDeviceSummary deviceSummary,
            ConversationRevocationSummary revocationSummary,
            long encryptedMessageCount,
            Instant createdAt,
            Instant lastMessageAt) {
    }

    public record MemberSummary(UUID id, String displayName) {
    }

    public record ConversationSummary(
            UUID conversationId,
            List<MemberSummary> members,
            boolean e2eeEnabled,
            int e2eeVersion,
            long encryptedMessageCount,
            Instant createdAt,
            Instant lastMessageAt) {
    }

    private record SettingsRow(
            long revision,
            Boolean activationOverride,
            boolean requireV2,
            Boolean settingsUiOverride,
            int maxActiveDevices,
            UUID updatedBy,
            Instant updatedAt,
            String updatedReason) {
    }

    private record OverCapRow(UUID userId, String displayName, long activeDeviceCount) {
    }

    private record ConversationRow(
            UUID id,
            String type,
            String title,
            boolean e2eeEnabled,
            int e2eeVersion,
            long encryptedMessageCount,
            Instant createdAt,
            Instant lastMessageAt) {
    }

    private record MemberRow(UUID userId, String displayName) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final E2eeProperties e2eeProperties;
    private final AdminAuditService auditService;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final E2eeDeviceRepository deviceRepository;
    private final MessageService messageService;
    private final ApplicationEventPublisher eventPublisher;
    private final AdminAuthorityService authority;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    @Autowired
    public E2eeSettingsService(
            JdbcTemplate jdbcTemplate,
            E2eeProperties e2eeProperties,
            AdminAuditService auditService,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            UserRepository userRepository,
            E2eeDeviceRepository deviceRepository,
            MessageService messageService,
            ApplicationEventPublisher eventPublisher,
            AdminAuthorityService authority) {
        this(jdbcTemplate, e2eeProperties, auditService, conversationRepository, memberRepository,
                userRepository, deviceRepository, messageService, eventPublisher, authority,
                Clock.systemUTC(), new ObjectMapper());
    }

    E2eeSettingsService(
            JdbcTemplate jdbcTemplate,
            E2eeProperties e2eeProperties,
            AdminAuditService auditService,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            UserRepository userRepository,
            E2eeDeviceRepository deviceRepository,
            MessageService messageService,
            ApplicationEventPublisher eventPublisher,
            AdminAuthorityService authority,
            Clock clock) {
        this(jdbcTemplate, e2eeProperties, auditService, conversationRepository, memberRepository,
                userRepository, deviceRepository, messageService, eventPublisher, authority,
                clock, new ObjectMapper());
    }

    E2eeSettingsService(
            JdbcTemplate jdbcTemplate,
            E2eeProperties e2eeProperties,
            AdminAuditService auditService,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            UserRepository userRepository,
            E2eeDeviceRepository deviceRepository,
            MessageService messageService,
            ApplicationEventPublisher eventPublisher,
            AdminAuthorityService authority,
            Clock clock,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.e2eeProperties = e2eeProperties;
        this.auditService = auditService;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.deviceRepository = deviceRepository;
        this.messageService = messageService;
        this.eventPublisher = eventPublisher;
        this.authority = authority;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public EffectivePolicy effectivePolicy() {
        SettingsRow row = loadRow();
        boolean envDefault = e2eeProperties != null && e2eeProperties.isV1ActivationEnabled();
        boolean activationEnabled = row.activationOverride() != null ? row.activationOverride() : envDefault;
        boolean settingsUiEnabled = Boolean.TRUE.equals(row.settingsUiOverride());
        return new EffectivePolicy(
                row.revision(),
                activationEnabled,
                row.activationOverride(),
                envDefault,
                row.requireV2(),
                settingsUiEnabled,
                row.settingsUiOverride(),
                clampDevices(row.maxActiveDevices()),
                row.updatedBy(),
                row.updatedAt(),
                row.updatedReason());
    }

    @Transactional(readOnly = true)
    public ClientPolicy clientPolicy() {
        EffectivePolicy policy = effectivePolicy();
        return new ClientPolicy(
                policy.activationEnabled(),
                policy.requireV2(),
                policy.settingsUiOverride(),
                policy.maxActiveDevices(),
                policy.serverManagedActivation());
    }

    @Transactional(readOnly = true)
    public AdminSnapshot adminSnapshot() {
        EffectivePolicy policy = effectivePolicy();
        return new AdminSnapshot(policy, overviewStats(policy.maxActiveDevices()));
    }

    @Transactional(readOnly = true)
    public OverviewStats overviewStats() {
        return overviewStats(effectivePolicy().maxActiveDevices());
    }

    private OverviewStats overviewStats(int maxActiveDevices) {
        long activeDevices = scalar("SELECT count(*) FROM e2ee_devices WHERE revoked_at IS NULL");
        long v2CapableDevices = scalar(
                "SELECT count(*) FROM e2ee_devices WHERE revoked_at IS NULL AND signing_public_key IS NOT NULL");
        long revokedDevices = scalar("SELECT count(*) FROM e2ee_devices WHERE revoked_at IS NOT NULL");
        long usersWithActive = scalar(
                "SELECT count(DISTINCT user_id) FROM e2ee_devices WHERE revoked_at IS NULL");
        long enabledConvs = scalar("SELECT count(*) FROM conversations WHERE e2ee_enabled = TRUE");
        long v2Convs = scalar(
                "SELECT count(*) FROM conversations WHERE e2ee_enabled = TRUE AND e2ee_version = 2");
        long v1Convs = scalar(
                "SELECT count(*) FROM conversations WHERE e2ee_enabled = TRUE AND e2ee_version = 1");
        Long overCap = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM (
                    SELECT user_id FROM e2ee_devices
                    WHERE revoked_at IS NULL
                    GROUP BY user_id
                    HAVING count(*) > ?
                ) over_cap
                """, Long.class, maxActiveDevices);
        return new OverviewStats(
                activeDevices, v2CapableDevices, revokedDevices, usersWithActive,
                enabledConvs, v2Convs, v1Convs, overCap == null ? 0L : overCap);
    }

    @Transactional
    public AdminSnapshot updatePolicy(
            long expectedRevision,
            Boolean activationEnabled,
            boolean requireV2,
            Boolean settingsUiEnabled,
            int maxActiveDevices,
            String reason,
            UUID actorId,
            User.Role actorRole,
            String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        String cleanReason = requireReason(reason);
        if (maxActiveDevices < MIN_MAX_ACTIVE_DEVICES || maxActiveDevices > MAX_CONFIGURABLE_DEVICES) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "maxActiveDevices must be between " + MIN_MAX_ACTIVE_DEVICES
                            + " and " + MAX_CONFIGURABLE_DEVICES);
        }
        requireLiveAdmin(actorId);
        EffectivePolicy before = effectivePolicy();
        int updated = jdbcTemplate.update("""
                UPDATE e2ee_settings
                SET activation_enabled = ?,
                    require_v2 = ?,
                    settings_ui_enabled = ?,
                    max_active_devices = ?,
                    revision = revision + 1,
                    updated_by = ?,
                    updated_at = now(),
                    updated_reason = ?
                WHERE id = 1 AND revision = ?
                """,
                activationEnabled,
                requireV2,
                settingsUiEnabled,
                maxActiveDevices,
                actorId,
                cleanReason,
                expectedRevision);
        if (updated == 0) {
            auditService.recordAttempt(actorId, liveRole, "E2EE_SETTINGS_UPDATE",
                    "e2ee_settings", "1", cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision), ip);
            throw ApiException.of(ApiErrorCode.E2EE_SETTINGS_CONFLICT,
                    "E2EE settings changed; reload and retry");
        }
        long newRevision = expectedRevision + 1;
        Map<String, Object> beforeState = policyState(
                before.revision(), before.activationEnabled(), before.activationOverride(),
                before.envActivationDefault(), before.requireV2(), before.settingsUiEnabled(),
                before.settingsUiOverride(), before.maxActiveDevices());
        boolean afterActivation = activationEnabled != null
                ? activationEnabled : before.envActivationDefault();
        Map<String, Object> afterState = policyState(
                newRevision, afterActivation, activationEnabled, before.envActivationDefault(),
                requireV2, Boolean.TRUE.equals(settingsUiEnabled), settingsUiEnabled,
                maxActiveDevices);
        jdbcTemplate.update("""
                INSERT INTO e2ee_policy_history
                    (revision, actor_id, actor_role, before, after, reason)
                VALUES (?, ?, ?, ?::jsonb, ?::jsonb, ?)
                """,
                newRevision,
                actorId,
                actorRole == null ? "UNKNOWN" : actorRole.name(),
                toJson(beforeState),
                toJson(afterState),
                cleanReason);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("beforeActivationOverride", before.activationOverride());
        detail.put("afterActivationOverride", activationEnabled);
        detail.put("beforeRequireV2", before.requireV2());
        detail.put("afterRequireV2", requireV2);
        detail.put("beforeSettingsUiOverride", before.settingsUiOverride());
        detail.put("afterSettingsUiOverride", settingsUiEnabled);
        detail.put("beforeMaxActiveDevices", before.maxActiveDevices());
        detail.put("afterMaxActiveDevices", maxActiveDevices);
        detail.put("newRevision", newRevision);
        auditService.record(actorId, liveRole, "E2EE_SETTINGS_UPDATE",
                "e2ee_settings", "1", cleanReason, detail, ip);
        return adminSnapshot();
    }

    @Transactional(readOnly = true)
    public List<DeviceMetadata> listUserDevices(UUID userId) {
        if (!userRepository.existsById(userId)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        return jdbcTemplate.query("""
                SELECT id, user_id, public_key, signing_public_key, created_at, revoked_at,
                       revoked_by, revoke_reason
                FROM e2ee_devices
                WHERE user_id = ?
                ORDER BY (revoked_at IS NOT NULL) ASC, created_at DESC, id
                """, (rs, rowNum) -> {
            byte[] pub = rs.getBytes("public_key");
            byte[] sig = rs.getBytes("signing_public_key");
            return new DeviceMetadata(
                    rs.getObject("id", UUID.class),
                    rs.getObject("user_id", UUID.class),
                    fingerprint(pub),
                    sig == null ? null : fingerprint(sig),
                    sig != null,
                    toInstant(rs, "created_at"),
                    toInstant(rs, "revoked_at"),
                    rs.getObject("revoked_by", UUID.class),
                    rs.getString("revoke_reason"));
        }, userId);
    }

    @Transactional(readOnly = true)
    public AdminAuditService.Page<ConversationSummary> listEncryptedConversations(int page, int size) {
        return listConversations(page, size, "ENABLED", null, null);
    }

    /**
     * Metadata view of conversations that are E2EE-enabled or carry encrypted
     * history. {@code state} is ENABLED (default), DISABLED (disabled chats that
     * still hold encrypted messages) or ALL. {@code q} matches the conversation
     * UUID text or a member display name, case-insensitively.
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<ConversationSummary> listConversations(
            int page, int size, String state, Integer version, String q) {
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        String stateFilter = state == null || state.isBlank()
                ? "ENABLED" : state.trim().toUpperCase(java.util.Locale.ROOT);
        if (!stateFilter.equals("ENABLED") && !stateFilter.equals("DISABLED")
                && !stateFilter.equals("ALL")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "state must be one of ENABLED, DISABLED, ALL");
        }
        if (version != null && version != 1 && version != 2) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "version must be 1 or 2");
        }
        String query = q == null ? "" : q.trim();
        if (query.length() > MAX_SEARCH_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must be at most " + MAX_SEARCH_LENGTH + " characters");
        }
        if (query.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must not contain NUL bytes");
        }
        StringBuilder where = new StringBuilder();
        List<Object> filterArgs = new ArrayList<>();
        switch (stateFilter) {
            case "ENABLED" -> where.append("c.e2ee_enabled = TRUE");
            case "DISABLED" -> where.append("""
                    c.e2ee_enabled = FALSE
                    AND EXISTS (SELECT 1 FROM messages m
                                WHERE m.conversation_id = c.id AND m.encryption IS NOT NULL)
                    """);
            default -> where.append("""
                    (c.e2ee_enabled = TRUE OR EXISTS (SELECT 1 FROM messages m
                                WHERE m.conversation_id = c.id AND m.encryption IS NOT NULL))
                    """);
        }
        if (version != null) {
            where.append(" AND c.e2ee_version = ?");
            filterArgs.add(version);
        }
        if (!query.isEmpty()) {
            String pattern = "%" + escapeLike(query) + "%";
            where.append("""
                     AND (
                        CAST(c.id AS text) ILIKE ? ESCAPE '\\'
                        OR EXISTS (
                            SELECT 1 FROM conversation_members cmq
                            JOIN users uq ON uq.id = cmq.user_id
                            WHERE cmq.conversation_id = c.id
                              AND uq.display_name ILIKE ? ESCAPE '\\'
                        )
                     )
                    """);
            filterArgs.add(pattern);
            filterArgs.add(pattern);
        }
        long total = count("SELECT count(*) FROM conversations c WHERE " + where, filterArgs);
        record ConvRow(UUID id, boolean enabled, int version, long encryptedCount,
                       Instant createdAt, Instant lastMessageAt) {
        }
        List<Object> listArgs = new ArrayList<>(filterArgs);
        listArgs.add(safeSize);
        listArgs.add((long) safePage * safeSize);
        List<ConvRow> rows = jdbcTemplate.query("""
                SELECT c.id,
                       c.e2ee_enabled,
                       c.e2ee_version,
                       c.created_at,
                       (SELECT max(m.created_at) FROM messages m WHERE m.conversation_id = c.id) AS last_message_at,
                       (SELECT count(*) FROM messages m
                        WHERE m.conversation_id = c.id AND m.encryption IS NOT NULL) AS encrypted_message_count
                FROM conversations c
                """ + "WHERE " + where + "\n" + """
                ORDER BY last_message_at DESC NULLS LAST, c.created_at DESC, c.id
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> new ConvRow(
                rs.getObject("id", UUID.class),
                rs.getBoolean("e2ee_enabled"),
                rs.getInt("e2ee_version"),
                rs.getLong("encrypted_message_count"),
                toInstant(rs, "created_at"),
                toInstant(rs, "last_message_at")), listArgs.toArray());
        if (rows.isEmpty()) {
            return new AdminAuditService.Page<>(List.of(), safePage, safeSize, total,
                    (long) (safePage + 1) * safeSize < total);
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(rows.size(), "?"));
        Object[] convIds = rows.stream().map(ConvRow::id).toArray();
        Map<UUID, List<MemberSummary>> membersByConv = new LinkedHashMap<>();
        jdbcTemplate.query("""
                SELECT cm.conversation_id, u.id, u.display_name
                FROM conversation_members cm
                JOIN users u ON u.id = cm.user_id
                WHERE cm.conversation_id IN (""" + placeholders + """
                )
                ORDER BY cm.conversation_id, u.id
                """, rs -> {
            UUID convId = rs.getObject("conversation_id", UUID.class);
            membersByConv.computeIfAbsent(convId, ignored -> new ArrayList<>())
                    .add(new MemberSummary(rs.getObject("id", UUID.class), rs.getString("display_name")));
        }, convIds);
        List<ConversationSummary> items = new ArrayList<>(rows.size());
        for (ConvRow row : rows) {
            items.add(new ConversationSummary(
                    row.id(),
                    List.copyOf(membersByConv.getOrDefault(row.id(), List.of())),
                    row.enabled(),
                    row.version(),
                    row.encryptedCount(),
                    row.createdAt(),
                    row.lastMessageAt()));
        }
        return new AdminAuditService.Page<>(items, safePage, safeSize, total,
                (long) (safePage + 1) * safeSize < total);
    }

    /**
     * Paginated global roster of public E2EE device key metadata. {@code status}
     * is ACTIVE (default), REVOKED or ALL; active devices sort first, then newest.
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<DeviceRosterEntry> listDevices(
            int page, int size, String status, Boolean supportsV2, UUID userId) {
        return listDevices(page, size, status, supportsV2, userId, null, null);
    }

    /**
     * Global roster with additional exact {@code deviceId} and free-text
     * {@code q} filters (device UUID, owner UUID or owner display name).
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<DeviceRosterEntry> listDevices(
            int page, int size, String status, Boolean supportsV2, UUID userId,
            UUID deviceId, String q) {
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        String statusFilter = status == null || status.isBlank()
                ? "ACTIVE" : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!statusFilter.equals("ACTIVE") && !statusFilter.equals("REVOKED")
                && !statusFilter.equals("ALL")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "status must be one of ACTIVE, REVOKED, ALL");
        }
        String query = q == null ? "" : q.trim();
        if (query.length() > MAX_SEARCH_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must be at most " + MAX_SEARCH_LENGTH + " characters");
        }
        if (query.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must not contain NUL bytes");
        }
        StringBuilder where = new StringBuilder("1 = 1");
        List<Object> filterArgs = new ArrayList<>();
        switch (statusFilter) {
            case "ACTIVE" -> where.append(" AND d.revoked_at IS NULL");
            case "REVOKED" -> where.append(" AND d.revoked_at IS NOT NULL");
            default -> {
            }
        }
        if (supportsV2 != null) {
            where.append(supportsV2
                    ? " AND d.signing_public_key IS NOT NULL"
                    : " AND d.signing_public_key IS NULL");
        }
        if (userId != null) {
            where.append(" AND d.user_id = ?");
            filterArgs.add(userId);
        }
        if (deviceId != null) {
            where.append(" AND d.id = ?");
            filterArgs.add(deviceId);
        }
        if (!query.isEmpty()) {
            String pattern = "%" + escapeLike(query) + "%";
            where.append("""
                     AND (
                        CAST(d.id AS text) ILIKE ? ESCAPE '\\'
                        OR CAST(d.user_id AS text) ILIKE ? ESCAPE '\\'
                        OR u.display_name ILIKE ? ESCAPE '\\'
                     )
                    """);
            filterArgs.add(pattern);
            filterArgs.add(pattern);
            filterArgs.add(pattern);
        }
        String from = " FROM e2ee_devices d JOIN users u ON u.id = d.user_id WHERE ";
        long total = count("SELECT count(*)" + from + where, filterArgs);
        List<Object> listArgs = new ArrayList<>(filterArgs);
        listArgs.add(safeSize);
        listArgs.add((long) safePage * safeSize);
        List<DeviceRosterEntry> items = jdbcTemplate.query("""
                SELECT d.id, d.user_id, u.display_name, d.public_key, d.signing_public_key,
                       d.created_at, d.revoked_at, d.revoked_by, d.revoke_reason
                """ + from + where + "\n" + """
                ORDER BY (d.revoked_at IS NOT NULL) ASC, d.created_at DESC, d.id
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> {
            byte[] pub = rs.getBytes("public_key");
            byte[] sig = rs.getBytes("signing_public_key");
            return new DeviceRosterEntry(
                    rs.getObject("id", UUID.class),
                    rs.getObject("user_id", UUID.class),
                    rs.getString("display_name"),
                    fingerprint(pub),
                    sig == null ? null : fingerprint(sig),
                    sig != null,
                    toInstant(rs, "created_at"),
                    toInstant(rs, "revoked_at"),
                    rs.getObject("revoked_by", UUID.class),
                    rs.getString("revoke_reason"));
        }, listArgs.toArray());
        return new AdminAuditService.Page<>(items, safePage, safeSize, total,
                (long) (safePage + 1) * safeSize < total);
    }

    /** Users whose active device count exceeds the effective policy cap. */
    @Transactional(readOnly = true)
    public OverCapPage listOverCap(int page, int size, String q) {
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        String query = q == null ? "" : q.trim();
        if (query.length() > MAX_SEARCH_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must be at most " + MAX_SEARCH_LENGTH + " characters");
        }
        if (query.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must not contain NUL bytes");
        }
        int maxActiveDevices = effectivePolicy().maxActiveDevices();
        StringBuilder where = new StringBuilder("d.revoked_at IS NULL");
        List<Object> filterArgs = new ArrayList<>();
        if (!query.isEmpty()) {
            String pattern = "%" + escapeLike(query) + "%";
            where.append("""
                     AND (
                        CAST(d.user_id AS text) ILIKE ? ESCAPE '\\'
                        OR u.display_name ILIKE ? ESCAPE '\\'
                     )
                    """);
            filterArgs.add(pattern);
            filterArgs.add(pattern);
        }
        List<Object> groupedArgs = new ArrayList<>(filterArgs);
        groupedArgs.add(maxActiveDevices);
        String fromAndWhere = " FROM e2ee_devices d JOIN users u ON u.id = d.user_id WHERE "
                + where + " ";
        long total = count("SELECT count(*) FROM (SELECT d.user_id" + fromAndWhere
                + "GROUP BY d.user_id, u.display_name HAVING count(*) > ?) over_cap",
                groupedArgs);
        List<Object> listArgs = new ArrayList<>(groupedArgs);
        listArgs.add(safeSize);
        listArgs.add((long) safePage * safeSize);
        List<OverCapRow> rows = jdbcTemplate.query(
                "SELECT d.user_id, u.display_name, count(*) AS active_device_count"
                        + fromAndWhere
                        + "GROUP BY d.user_id, u.display_name HAVING count(*) > ? "
                        + "ORDER BY count(*) DESC, d.user_id LIMIT ? OFFSET ?",
                (rs, rowNum) -> new OverCapRow(
                        rs.getObject("user_id", UUID.class),
                        rs.getString("display_name"),
                        rs.getLong("active_device_count")), listArgs.toArray());
        Map<UUID, List<OverCapDevice>> devicesByUser = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            List<UUID> userIds = rows.stream().map(OverCapRow::userId).toList();
            String placeholders = String.join(",", Collections.nCopies(userIds.size(), "?"));
            jdbcTemplate.query("""
                    SELECT id, user_id, public_key, signing_public_key, created_at
                    FROM e2ee_devices
                    WHERE revoked_at IS NULL AND user_id IN (""" + placeholders + """
                    )
                    ORDER BY user_id, created_at DESC, id
                    """, rs -> {
                UUID ownerId = rs.getObject("user_id", UUID.class);
                byte[] pub = rs.getBytes("public_key");
                byte[] sig = rs.getBytes("signing_public_key");
                devicesByUser.computeIfAbsent(ownerId, ignored -> new ArrayList<>())
                        .add(new OverCapDevice(
                                rs.getObject("id", UUID.class),
                                fingerprint(pub),
                                sig == null ? null : fingerprint(sig),
                                sig != null,
                                toInstant(rs, "created_at")));
            }, userIds.toArray());
        }
        List<OverCapUser> items = new ArrayList<>(rows.size());
        for (OverCapRow row : rows) {
            int activeCount = (int) row.activeDeviceCount();
            items.add(new OverCapUser(
                    row.userId(),
                    row.displayName(),
                    activeCount,
                    Math.max(0, activeCount - maxActiveDevices),
                    List.copyOf(devicesByUser.getOrDefault(row.userId(), List.of()))));
        }
        return new OverCapPage(maxActiveDevices, items, safePage, safeSize, total,
                (long) (safePage + 1) * safeSize < total);
    }

    /** Paginated newest-first history of successful E2EE policy updates. */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<PolicyHistoryEntry> listPolicyHistory(int page, int size) {
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        long total = count("SELECT count(*) FROM e2ee_policy_history", List.of());
        List<Object> listArgs = new ArrayList<>();
        listArgs.add(safeSize);
        listArgs.add((long) safePage * safeSize);
        List<PolicyHistoryEntry> items = jdbcTemplate.query("""
                SELECT h.id, h.revision, h.actor_id, u.display_name AS actor_name, h.actor_role,
                       h.before::text AS before_json, h.after::text AS after_json,
                       h.reason, h.created_at
                FROM e2ee_policy_history h
                LEFT JOIN users u ON u.id = h.actor_id
                ORDER BY h.id DESC
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> new PolicyHistoryEntry(
                rs.getLong("id"),
                rs.getLong("revision"),
                rs.getObject("actor_id", UUID.class),
                rs.getString("actor_name"),
                rs.getString("actor_role"),
                parseJsonMap(rs.getString("before_json")),
                parseJsonMap(rs.getString("after_json")),
                rs.getString("reason"),
                toInstant(rs, "created_at")), listArgs.toArray());
        return new AdminAuditService.Page<>(items, safePage, safeSize, total,
                (long) (safePage + 1) * safeSize < total);
    }

    /**
     * Safe metadata detail for one conversation: member/device status and
     * revocation summary, public-key fingerprints only, never key bytes,
     * envelopes, ciphertext or plaintext.
     */
    @Transactional(readOnly = true)
    public ConversationDetail conversationDetail(UUID conversationId) {
        List<ConversationRow> conversations = jdbcTemplate.query("""
                SELECT c.id, c.type, c.title, c.e2ee_enabled, c.e2ee_version, c.created_at,
                       (SELECT count(*) FROM messages m
                        WHERE m.conversation_id = c.id AND m.encryption IS NOT NULL)
                           AS encrypted_message_count,
                       (SELECT max(m.created_at) FROM messages m
                        WHERE m.conversation_id = c.id) AS last_message_at
                FROM conversations c
                WHERE c.id = ?
                """, (rs, rowNum) -> new ConversationRow(
                rs.getObject("id", UUID.class),
                rs.getString("type"),
                rs.getString("title"),
                rs.getBoolean("e2ee_enabled"),
                rs.getInt("e2ee_version"),
                rs.getLong("encrypted_message_count"),
                toInstant(rs, "created_at"),
                toInstant(rs, "last_message_at")), conversationId);
        if (conversations.isEmpty()) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND,
                    "Conversation not found");
        }
        ConversationRow conversation = conversations.get(0);
        List<MemberRow> memberRows = jdbcTemplate.query("""
                SELECT cm.user_id, u.display_name
                FROM conversation_members cm
                JOIN users u ON u.id = cm.user_id
                WHERE cm.conversation_id = ?
                ORDER BY cm.user_id
                """, (rs, rowNum) -> new MemberRow(
                rs.getObject("user_id", UUID.class),
                rs.getString("display_name")), conversationId);
        Map<UUID, List<AdminDeviceView>> devicesByUser = new LinkedHashMap<>();
        if (!memberRows.isEmpty()) {
            List<UUID> memberIds = memberRows.stream().map(MemberRow::userId).toList();
            String placeholders = String.join(",", Collections.nCopies(memberIds.size(), "?"));
            jdbcTemplate.query("""
                    SELECT id, user_id, public_key, signing_public_key, created_at, revoked_at,
                           revoked_by, revoke_reason
                    FROM e2ee_devices
                    WHERE user_id IN (""" + placeholders + """
                    )
                    ORDER BY user_id, (revoked_at IS NOT NULL) ASC, created_at DESC, id
                    """, rs -> {
                UUID ownerId = rs.getObject("user_id", UUID.class);
                byte[] pub = rs.getBytes("public_key");
                byte[] sig = rs.getBytes("signing_public_key");
                devicesByUser.computeIfAbsent(ownerId, ignored -> new ArrayList<>())
                        .add(new AdminDeviceView(
                                rs.getObject("id", UUID.class),
                                fingerprint(pub),
                                sig == null ? null : fingerprint(sig),
                                sig != null,
                                toInstant(rs, "created_at"),
                                toInstant(rs, "revoked_at"),
                                rs.getObject("revoked_by", UUID.class),
                                rs.getString("revoke_reason")));
            }, memberIds.toArray());
        }
        List<ConversationMemberDevices> members = new ArrayList<>(memberRows.size());
        int totalActive = 0;
        int totalRevoked = 0;
        int v2CapableActive = 0;
        int membersWithRevoked = 0;
        int membersWithActive = 0;
        int membersAllActiveV2 = 0;
        Instant lastRevokedAt = null;
        for (MemberRow member : memberRows) {
            List<AdminDeviceView> devices = List.copyOf(
                    devicesByUser.getOrDefault(member.userId(), List.of()));
            int active = 0;
            int revoked = 0;
            boolean allActiveV2 = true;
            for (AdminDeviceView device : devices) {
                if (device.revokedAt() == null) {
                    active++;
                    if (!device.supportsV2()) {
                        allActiveV2 = false;
                    } else {
                        v2CapableActive++;
                    }
                } else {
                    revoked++;
                    if (lastRevokedAt == null || device.revokedAt().isAfter(lastRevokedAt)) {
                        lastRevokedAt = device.revokedAt();
                    }
                }
            }
            boolean hasActive = active > 0;
            boolean memberAllActiveV2 = hasActive && allActiveV2;
            if (hasActive) {
                membersWithActive++;
            }
            if (memberAllActiveV2) {
                membersAllActiveV2++;
            }
            if (revoked > 0) {
                membersWithRevoked++;
            }
            totalActive += active;
            totalRevoked += revoked;
            members.add(new ConversationMemberDevices(
                    member.userId(),
                    member.displayName(),
                    active,
                    revoked,
                    hasActive,
                    memberAllActiveV2,
                    devices));
        }
        boolean allMembersHaveActiveDevice = !memberRows.isEmpty()
                && membersWithActive == memberRows.size();
        boolean allActiveDevicesSupportV2 = totalActive > 0
                && membersAllActiveV2 == memberRows.size();
        ConversationDeviceSummary deviceSummary = new ConversationDeviceSummary(
                totalActive,
                totalRevoked,
                v2CapableActive,
                allMembersHaveActiveDevice,
                allActiveDevicesSupportV2);
        ConversationRevocationSummary revocationSummary = new ConversationRevocationSummary(
                totalRevoked,
                totalActive,
                membersWithRevoked,
                lastRevokedAt);
        return new ConversationDetail(
                conversation.id(),
                conversation.type(),
                conversation.title(),
                conversation.e2eeEnabled(),
                conversation.e2eeVersion(),
                memberRows.size(),
                List.copyOf(members),
                deviceSummary,
                revocationSummary,
                conversation.encryptedMessageCount(),
                conversation.createdAt(),
                conversation.lastMessageAt());
    }

    @Transactional
    public void adminRevokeDevice(UUID deviceId, String reason, UUID actorId, User.Role actorRole, String ip) {
        String cleanReason = requireReason(reason);
        requireLiveAdmin(actorId);
        // Resolve the owner with a scalar query; loading the device entity before
        // the owner lock would populate the JPA L1 cache and make the later
        // findById return stale signing-key/revoked state after a concurrent
        // user-side key upgrade commits.
        UUID ownerId = jdbcTemplate.query("""
                SELECT user_id FROM e2ee_devices WHERE id = ?
                """, (rs, row) -> rs.getObject(1, UUID.class), deviceId).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "E2EE device not found"));
        // Live-check the actor and lock actor + owner in canonical UUID order
        // before taking the owner row FOR UPDATE (matches canonical admin lock order).
        User.Role liveRole = authority.lockActiveStaffWithUser(actorId, ownerId, true, User.Role.ADMIN);
        // Match user-side lock order so concurrent signing-key upgrades cannot overwrite revoked_at.
        userRepository.findByIdForUpdate(ownerId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "E2EE device not found"));
        E2eeDevice locked = deviceRepository.findById(deviceId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "E2EE device not found"));
        boolean wasActive = locked.getRevokedAt() == null;
        if (wasActive) {
            locked.revoke(Instant.now(clock), actorId, cleanReason);
            deviceRepository.save(locked);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ownerId", ownerId.toString());
        detail.put("fingerprint", fingerprint(locked.getPublicKey()));
        detail.put("supportsV2", locked.getSigningPublicKey() != null);
        detail.put("wasActive", wasActive);
        auditService.record(actorId, liveRole, "E2EE_DEVICE_REVOKE",
                "e2ee_device", deviceId.toString(), cleanReason, detail, ip);
    }

    /**
     * Revokes every active E2EE device of one account in canonical lock order
     * (users row FOR UPDATE, then devices sorted by id) and records per-device
     * provenance plus one audit row. Idempotent: zero active devices returns
     * {@code revokedCount=0} with no writes.
     */
    @Transactional
    public RevokeAllResult adminRevokeAllDevices(
            UUID userId, String reason, UUID actorId, User.Role actorRole, String ip) {
        String cleanReason = requireReason(reason);
        User.Role liveRole = authority.lockActiveStaffWithUser(actorId, userId, true,
                User.Role.ADMIN);
        userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        List<E2eeDevice> active = new ArrayList<>(deviceRepository.findActiveByUserId(userId));
        active.sort(Comparator.comparing(E2eeDevice::getId));
        Instant now = Instant.now(clock);
        List<UUID> revokedIds = new ArrayList<>(active.size());
        for (E2eeDevice device : active) {
            device.revoke(now, actorId, cleanReason);
            revokedIds.add(device.getId());
        }
        if (!active.isEmpty()) {
            deviceRepository.saveAll(active);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("userId", userId.toString());
        detail.put("revokedCount", revokedIds.size());
        detail.put("revokedDeviceIds",
                revokedIds.stream().map(UUID::toString).toList());
        auditService.record(actorId, liveRole, "E2EE_USER_DEVICES_REVOKE",
                "e2ee_user", userId.toString(), cleanReason, detail, ip);
        return new RevokeAllResult(userId, revokedIds.size(),
                List.copyOf(revokedIds), now);
    }

    @Transactional
    public void adminDisableConversationE2ee(
            UUID conversationId, String reason, UUID actorId, User.Role actorRole, String ip) {
        String cleanReason = requireReason(reason);
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        if (conversation.getType() != Conversation.Type.DIRECT) {
            throw ApiException.of(ApiErrorCode.E2EE_UNSUPPORTED_CONVERSATION,
                    "End-to-end encryption is only supported for direct conversations");
        }
        boolean wasEnabled = conversation.isE2eeEnabled();
        int previousVersion = conversation.getE2eeVersion();
        if (wasEnabled) {
            conversation.setE2eeEnabled(false);
            conversationRepository.save(conversation);
            messageService.postAdminSystemMessage(actorId, conversationId,
                    "An administrator turned off end-to-end encryption");
            ConversationUpdatePayload payload = new ConversationUpdatePayload(
                    conversationId, conversation.getTitle(), conversation.getAvatarUrl(),
                    "UPDATED", memberRepository.findMembers(conversationId),
                    false,
                    conversation.getDisappearingSeconds() == null ? 0 : conversation.getDisappearingSeconds(),
                    conversation.getWallpaperKey(),
                    conversation.getWallpaperDim());
            eventPublisher.publishEvent(new ConversationUpdatedEvent(conversationId, payload, List.of()));
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("wasEnabled", wasEnabled);
        detail.put("previousVersion", previousVersion);
        auditService.record(actorId, liveRole, "E2EE_CONVERSATION_DISABLE",
                "conversation", conversationId.toString(), cleanReason, detail, ip);
    }

    /**
     * Live-admin recheck using the same FOR SHARE row lock pattern as the other
     * admin mutation/reveal surfaces. Callers inside a transaction hold the
     * share lock until commit, closing role-demotion / suspension TOCTOU.
     */
    public void requireLiveAdmin(UUID actorId) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        List<UUID> active = jdbcTemplate.query("""
                SELECT id FROM users
                WHERE id = ? AND role = 'ADMIN'
                  AND suspended_at IS NULL AND deleted_at IS NULL
                FOR SHARE
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), actorId);
        if (active == null || active.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
    }

    private SettingsRow loadRow() {
        List<SettingsRow> rows = jdbcTemplate.query("""
                SELECT revision, activation_enabled, require_v2, settings_ui_enabled,
                       max_active_devices, updated_by, updated_at, updated_reason
                FROM e2ee_settings
                WHERE id = 1
                """, (rs, rowNum) -> {
            Object rawActivation = rs.getObject("activation_enabled");
            Object rawUi = rs.getObject("settings_ui_enabled");
            return new SettingsRow(
                    rs.getLong("revision"),
                    rawActivation instanceof Boolean b ? b : null,
                    rs.getBoolean("require_v2"),
                    rawUi instanceof Boolean b ? b : null,
                    rs.getInt("max_active_devices"),
                    rs.getObject("updated_by", UUID.class),
                    toInstant(rs, "updated_at"),
                    rs.getString("updated_reason"));
        });
        if (rows.isEmpty()) {
            return new SettingsRow(0L, null, false, null, DEFAULT_MAX_ACTIVE_DEVICES, null, null, null);
        }
        return rows.get(0);
    }

    private static Map<String, Object> policyState(
            long revision,
            boolean activationEnabled,
            Boolean activationOverride,
            boolean envActivationDefault,
            boolean requireV2,
            boolean settingsUiEnabled,
            Boolean settingsUiOverride,
            int maxActiveDevices) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("revision", revision);
        state.put("activationEnabled", activationEnabled);
        state.put("activationOverride", activationOverride);
        state.put("envActivationDefault", envActivationDefault);
        state.put("requireV2", requireV2);
        state.put("settingsUiEnabled", settingsUiEnabled);
        state.put("settingsUiOverride", settingsUiOverride);
        state.put("maxActiveDevices", maxActiveDevices);
        return state;
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize E2EE policy history", e);
        }
    }

    private Map<String, Object> parseJsonMap(String raw) {
        try {
            return objectMapper.readValue(raw,
                    new TypeReference<LinkedHashMap<String, Object>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to parse E2EE policy history", e);
        }
    }

    private long scalar(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private long count(String sql, List<Object> args) {
        Long value = args.isEmpty()
                ? jdbcTemplate.queryForObject(sql, Long.class)
                : jdbcTemplate.queryForObject(sql, Long.class, args.toArray());
        return value == null ? 0L : value;
    }

    /** Escapes LIKE metacharacters so user search text matches literally. */
    static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static int clampDevices(int value) {
        if (value < MIN_MAX_ACTIVE_DEVICES) return DEFAULT_MAX_ACTIVE_DEVICES;
        return Math.min(value, MAX_CONFIGURABLE_DEVICES);
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Reason is required");
        }
        String trimmed = reason.trim();
        if (trimmed.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Reason must be at most 500 characters");
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Reason must not contain NUL bytes");
        }
        return trimmed;
    }

    private static Instant toInstant(ResultSet rs, String col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    /** Short public SHA-256 fingerprint for operator verification — never private key material. */
    public static String fingerprint(byte[] publicKey) {
        if (publicKey == null || publicKey.length == 0) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKey);
            String hex = HexFormat.of().formatHex(digest).toUpperCase(java.util.Locale.ROOT);
            StringBuilder out = new StringBuilder();
            int limit = Math.min(24, hex.length());
            for (int i = 0; i < limit; i += 4) {
                if (!out.isEmpty()) out.append(':');
                out.append(hex, i, Math.min(i + 4, limit));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
