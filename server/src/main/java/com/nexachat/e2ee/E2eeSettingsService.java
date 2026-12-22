package com.nexachat.e2ee;

import com.nexachat.admin.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.conversation.ConversationUpdatedEvent;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.message.MessageService;
import com.nexachat.user.User;
import com.nexachat.user.UserRepository;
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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
            Instant updatedAt) {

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
            long v1Conversations) {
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
            Instant revokedAt) {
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
            Instant updatedAt) {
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
    private final Clock clock;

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
            ApplicationEventPublisher eventPublisher) {
        this(jdbcTemplate, e2eeProperties, auditService, conversationRepository, memberRepository,
                userRepository, deviceRepository, messageService, eventPublisher, Clock.systemUTC());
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
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.e2eeProperties = e2eeProperties;
        this.auditService = auditService;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.deviceRepository = deviceRepository;
        this.messageService = messageService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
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
                row.updatedAt());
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
        return new AdminSnapshot(effectivePolicy(), overviewStats());
    }

    @Transactional(readOnly = true)
    public OverviewStats overviewStats() {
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
        return new OverviewStats(
                activeDevices, v2CapableDevices, revokedDevices, usersWithActive,
                enabledConvs, v2Convs, v1Convs);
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
        String cleanReason = requireReason(reason);
        if (maxActiveDevices < MIN_MAX_ACTIVE_DEVICES || maxActiveDevices > MAX_CONFIGURABLE_DEVICES) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "maxActiveDevices must be between " + MIN_MAX_ACTIVE_DEVICES
                            + " and " + MAX_CONFIGURABLE_DEVICES);
        }
        EffectivePolicy before = effectivePolicy();
        int updated = jdbcTemplate.update("""
                UPDATE e2ee_settings
                SET activation_enabled = ?,
                    require_v2 = ?,
                    settings_ui_enabled = ?,
                    max_active_devices = ?,
                    revision = revision + 1,
                    updated_by = ?,
                    updated_at = now()
                WHERE id = 1 AND revision = ?
                """,
                activationEnabled,
                requireV2,
                settingsUiEnabled,
                maxActiveDevices,
                actorId,
                expectedRevision);
        if (updated == 0) {
            auditService.recordAttempt(actorId, actorRole, "E2EE_SETTINGS_UPDATE",
                    "e2ee_settings", "1", cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision), ip);
            throw ApiException.of(ApiErrorCode.E2EE_SETTINGS_CONFLICT,
                    "E2EE settings changed; reload and retry");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("beforeActivationOverride", before.activationOverride());
        detail.put("afterActivationOverride", activationEnabled);
        detail.put("beforeRequireV2", before.requireV2());
        detail.put("afterRequireV2", requireV2);
        detail.put("beforeSettingsUiOverride", before.settingsUiOverride());
        detail.put("afterSettingsUiOverride", settingsUiEnabled);
        detail.put("beforeMaxActiveDevices", before.maxActiveDevices());
        detail.put("afterMaxActiveDevices", maxActiveDevices);
        detail.put("newRevision", expectedRevision + 1);
        auditService.record(actorId, actorRole, "E2EE_SETTINGS_UPDATE",
                "e2ee_settings", "1", cleanReason, detail, ip);
        return adminSnapshot();
    }

    @Transactional(readOnly = true)
    public List<DeviceMetadata> listUserDevices(UUID userId) {
        if (!userRepository.existsById(userId)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        return jdbcTemplate.query("""
                SELECT id, user_id, public_key, signing_public_key, created_at, revoked_at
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
                    toInstant(rs, "revoked_at"));
        }, userId);
    }

    @Transactional(readOnly = true)
    public AdminAuditService.Page<ConversationSummary> listEncryptedConversations(int page, int size) {
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        long total = scalar("SELECT count(*) FROM conversations WHERE e2ee_enabled = TRUE");
        record ConvRow(UUID id, boolean enabled, int version, long encryptedCount,
                       Instant createdAt, Instant lastMessageAt) {
        }
        List<ConvRow> rows = jdbcTemplate.query("""
                SELECT c.id,
                       c.e2ee_enabled,
                       c.e2ee_version,
                       c.created_at,
                       (SELECT max(m.created_at) FROM messages m WHERE m.conversation_id = c.id) AS last_message_at,
                       (SELECT count(*) FROM messages m
                        WHERE m.conversation_id = c.id AND m.encryption IS NOT NULL) AS encrypted_message_count
                FROM conversations c
                WHERE c.e2ee_enabled = TRUE
                ORDER BY last_message_at DESC NULLS LAST, c.created_at DESC, c.id
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> new ConvRow(
                rs.getObject("id", UUID.class),
                rs.getBoolean("e2ee_enabled"),
                rs.getInt("e2ee_version"),
                rs.getLong("encrypted_message_count"),
                toInstant(rs, "created_at"),
                toInstant(rs, "last_message_at")), safeSize, (long) safePage * safeSize);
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

    @Transactional
    public void adminRevokeDevice(UUID deviceId, String reason, UUID actorId, User.Role actorRole, String ip) {
        String cleanReason = requireReason(reason);
        E2eeDevice device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "E2EE device not found"));
        UUID ownerId = device.getUser().getId();
        // Match user-side lock order so concurrent signing-key upgrades cannot overwrite revoked_at.
        userRepository.findByIdForUpdate(ownerId);
        E2eeDevice locked = deviceRepository.findById(deviceId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "E2EE device not found"));
        boolean wasActive = locked.getRevokedAt() == null;
        if (wasActive) {
            locked.revoke(Instant.now(clock));
            deviceRepository.save(locked);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ownerId", ownerId.toString());
        detail.put("fingerprint", fingerprint(locked.getPublicKey()));
        detail.put("supportsV2", locked.getSigningPublicKey() != null);
        detail.put("wasActive", wasActive);
        auditService.record(actorId, actorRole, "E2EE_DEVICE_REVOKE",
                "e2ee_device", deviceId.toString(), cleanReason, detail, ip);
    }

    @Transactional
    public void adminDisableConversationE2ee(
            UUID conversationId, String reason, UUID actorId, User.Role actorRole, String ip) {
        String cleanReason = requireReason(reason);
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
        auditService.record(actorId, actorRole, "E2EE_CONVERSATION_DISABLE",
                "conversation", conversationId.toString(), cleanReason, detail, ip);
    }

    private SettingsRow loadRow() {
        List<SettingsRow> rows = jdbcTemplate.query("""
                SELECT revision, activation_enabled, require_v2, settings_ui_enabled,
                       max_active_devices, updated_by, updated_at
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
                    toInstant(rs, "updated_at"));
        });
        if (rows.isEmpty()) {
            return new SettingsRow(0L, null, false, null, DEFAULT_MAX_ACTIVE_DEVICES, null, null);
        }
        return rows.get(0);
    }

    private long scalar(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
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
