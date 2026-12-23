package com.nexachat.e2ee;

import com.nexachat.admin.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.conversation.ConversationUpdatedEvent;
import com.nexachat.message.MessageService;
import com.nexachat.user.User;
import com.nexachat.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class E2eeSettingsServiceTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-22T08:00:00Z"), ZoneOffset.UTC);

    private E2eeSettingsService newService(
            JdbcTemplate jdbc,
            E2eeProperties props,
            AdminAuditService audit,
            ConversationRepository convRepo,
            ConversationMemberRepository memberRepo,
            UserRepository userRepo,
            E2eeDeviceRepository deviceRepo,
            MessageService messageService,
            ApplicationEventPublisher publisher) {
        com.nexachat.admin.AdminAuthorityService authority =
                mock(com.nexachat.admin.AdminAuthorityService.class);
        org.mockito.Mockito.lenient().when(
                        authority.lockActiveStaff(any(), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        org.mockito.Mockito.lenient().when(
                        authority.lockActiveStaffWithUser(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
                                any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        return new E2eeSettingsService(
                jdbc, props, audit, convRepo, memberRepo, userRepo, deviceRepo,
                messageService, publisher, authority, FIXED_CLOCK);
    }

    @Test
    @SuppressWarnings("unchecked")
    void clientPolicyPreservesTriStateSettingsUiOverride() {
        for (Boolean override : new Boolean[] {null, Boolean.TRUE, Boolean.FALSE}) {
            JdbcTemplate jdbc = mock(JdbcTemplate.class);
            when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
                RowMapper<Object> mapper = inv.getArgument(1);
                ResultSet rs = mock(ResultSet.class);
                when(rs.getLong("revision")).thenReturn(1L);
                when(rs.getObject("activation_enabled")).thenReturn(null);
                when(rs.getBoolean("require_v2")).thenReturn(false);
                when(rs.getObject("settings_ui_enabled")).thenReturn(override);
                when(rs.getInt("max_active_devices")).thenReturn(10);
                when(rs.getObject("updated_by", UUID.class)).thenReturn(null);
                when(rs.getTimestamp("updated_at")).thenReturn(null);
                return List.of(mapper.mapRow(rs, 0));
            });
            E2eeSettingsService service = newService(
                    jdbc, new E2eeProperties(), mock(AdminAuditService.class),
                    mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                    mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                    mock(MessageService.class), mock(ApplicationEventPublisher.class));

            E2eeSettingsService.EffectivePolicy effective = service.effectivePolicy();
            assertThat(effective.settingsUiOverride()).isEqualTo(override);
            assertThat(effective.settingsUiEnabled()).isEqualTo(Boolean.TRUE.equals(override));

            E2eeSettingsService.ClientPolicy client = service.clientPolicy();
            // null means inherit the client default; it must not collapse to false.
            assertThat(client.settingsUiEnabled()).isEqualTo(override);
        }
    }

    @Test
    void updatePolicyPersistsNullSettingsUiOverrideAsInherit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        AdminAuditService audit = mock(AdminAuditService.class);
        UUID actor = UUID.randomUUID();
        when(jdbc.update(anyString(), isNull(), eq(false), isNull(), eq(10), eq(actor), eq(1L)))
                .thenReturn(1);

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class));

        service.updatePolicy(1L, null, false, null, 10, "inherit settings UI",
                actor, User.Role.ADMIN, "203.0.113.9");

        verify(jdbc).update(anyString(), isNull(), eq(false), isNull(), eq(10), eq(actor), eq(1L));
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("E2EE_SETTINGS_UPDATE"),
                eq("e2ee_settings"), eq("1"), eq("inherit settings UI"), any(), eq("203.0.113.9"));
    }

    @Test
    void fingerprintFormatsStablePublicSha256Groups() {
        byte[] key = new byte[32];
        key[0] = 1;
        String fp1 = E2eeSettingsService.fingerprint(key);
        String fp2 = E2eeSettingsService.fingerprint(key);
        assertThat(fp1).isEqualTo(fp2);
        assertThat(fp1).matches("([0-9A-F]{4}:){5}[0-9A-F]{4}");
        assertThat(E2eeSettingsService.fingerprint(null)).isEmpty();
    }

    @Test
    void updatePolicyRejectsOutOfRangeDeviceLimitAndStaleRevision() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        E2eeProperties props = new E2eeProperties();
        AdminAuditService audit = mock(AdminAuditService.class);
        E2eeSettingsService service = newService(
                jdbc, props, audit, mock(ConversationRepository.class),
                mock(ConversationMemberRepository.class), mock(UserRepository.class),
                mock(E2eeDeviceRepository.class), mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        UUID actor = UUID.randomUUID();
        assertThatThrownBy(() -> service.updatePolicy(
                1L, true, true, true, 0, "bad", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.update(anyString(), any(), eq(true), any(), eq(10), eq(actor), eq(1L))).thenReturn(0);
        assertThatThrownBy(() -> service.updatePolicy(
                1L, true, true, true, 10, "stale edit", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_SETTINGS_CONFLICT);
        verify(audit).recordAttempt(eq(actor), eq(User.Role.ADMIN), eq("E2EE_SETTINGS_UPDATE"),
                eq("e2ee_settings"), eq("1"), eq("stale edit"), any(), eq("1.2.3.4"));
    }

    @Test
    void adminRevokeDeviceSoftRevokesAndWritesAuditLog() {
        UUID ownerId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(ownerId);
        byte[] key = new byte[32];
        key[0] = 7;
        E2eeDevice device = E2eeDevice.register(deviceId, owner, key, key);

        E2eeDeviceRepository deviceRepo = mock(E2eeDeviceRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(contains("SELECT user_id FROM e2ee_devices"), any(RowMapper.class), eq(deviceId)))
                .thenReturn(List.of(ownerId));
        when(deviceRepo.findById(deviceId)).thenReturn(Optional.of(device));
        when(userRepo.findByIdForUpdate(ownerId)).thenReturn(Optional.of(owner));

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, deviceRepo, mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        service.adminRevokeDevice(deviceId, "lost device report", actorId, User.Role.ADMIN, "10.0.0.1");

        assertThat(device.getRevokedAt()).isEqualTo(FIXED_CLOCK.instant());
        verify(jdbc).query(contains("SELECT user_id FROM e2ee_devices"), any(RowMapper.class), eq(deviceId));
        verify(userRepo).findByIdForUpdate(ownerId);
        verify(deviceRepo).save(device);
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("E2EE_DEVICE_REVOKE"),
                eq("e2ee_device"), eq(deviceId.toString()), eq("lost device report"), any(), eq("10.0.0.1"));
    }

    @Test
    void adminDisableConversationE2eePostsSystemMessageAndAudits() {
        UUID convId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        Conversation conv = mock(Conversation.class);
        when(conv.getType()).thenReturn(Conversation.Type.DIRECT);
        when(conv.isE2eeEnabled()).thenReturn(true);
        when(conv.getE2eeVersion()).thenReturn(2);
        when(conv.getDisappearingSeconds()).thenReturn(0);

        ConversationRepository convRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        MessageService msgService = mock(MessageService.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        when(convRepo.findByIdForUpdate(convId)).thenReturn(Optional.of(conv));
        when(memberRepo.findMembers(convId)).thenReturn(List.of());

        E2eeSettingsService service = newService(
                mock(JdbcTemplate.class), new E2eeProperties(), audit,
                convRepo, memberRepo, mock(UserRepository.class),
                mock(E2eeDeviceRepository.class), msgService, publisher);

        service.adminDisableConversationE2ee(convId, "policy enforcement", actorId, User.Role.ADMIN, "10.0.0.2");

        verify(conv).setE2eeEnabled(false);
        verify(convRepo).save(conv);
        verify(msgService).postAdminSystemMessage(eq(actorId), eq(convId), anyString());
        verify(publisher).publishEvent(any(ConversationUpdatedEvent.class));
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("E2EE_CONVERSATION_DISABLE"),
                eq("conversation"), eq(convId.toString()), eq("policy enforcement"), any(), eq("10.0.0.2"));
    }

    @Test
    void adminDisableConversationRejectsGroupWithoutAudit() {
        UUID convId = UUID.randomUUID();
        Conversation conv = mock(Conversation.class);
        when(conv.getType()).thenReturn(Conversation.Type.GROUP);
        ConversationRepository convRepo = mock(ConversationRepository.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        when(convRepo.findByIdForUpdate(convId)).thenReturn(Optional.of(conv));

        E2eeSettingsService service = newService(
                mock(JdbcTemplate.class), new E2eeProperties(), audit,
                convRepo, mock(ConversationMemberRepository.class), mock(UserRepository.class),
                mock(E2eeDeviceRepository.class), mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        assertThatThrownBy(() -> service.adminDisableConversationE2ee(
                convId, "bad", UUID.randomUUID(), User.Role.ADMIN, "10.0.0.3"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_UNSUPPORTED_CONVERSATION);
        verify(audit, never()).record(any(), any(), anyString(), anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listEncryptedConversationsBatchesMemberLookupInSingleQuery() throws Exception {
        UUID c1 = UUID.randomUUID();
        UUID c2 = UUID.randomUUID();
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        Timestamp now = Timestamp.from(FIXED_CLOCK.instant());

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L);
        when(jdbc.query(anyString(), any(RowMapper.class), anyInt(), anyLong())).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            ResultSet rs1 = mock(ResultSet.class);
            when(rs1.getObject("id", UUID.class)).thenReturn(c1);
            when(rs1.getBoolean("e2ee_enabled")).thenReturn(true);
            when(rs1.getInt("e2ee_version")).thenReturn(2);
            when(rs1.getLong("encrypted_message_count")).thenReturn(5L);
            when(rs1.getTimestamp("created_at")).thenReturn(now);
            when(rs1.getTimestamp("last_message_at")).thenReturn(now);

            ResultSet rs2 = mock(ResultSet.class);
            when(rs2.getObject("id", UUID.class)).thenReturn(c2);
            when(rs2.getBoolean("e2ee_enabled")).thenReturn(true);
            when(rs2.getInt("e2ee_version")).thenReturn(1);
            when(rs2.getLong("encrypted_message_count")).thenReturn(3L);
            when(rs2.getTimestamp("created_at")).thenReturn(now);
            when(rs2.getTimestamp("last_message_at")).thenReturn(now);
            return List.of(mapper.mapRow(rs1, 0), mapper.mapRow(rs2, 1));
        });
        doAnswer(inv -> {
            String sql = inv.getArgument(0);
            assertThat(sql).contains("IN (?,?)");
            RowCallbackHandler handler = inv.getArgument(1);
            ResultSet mr1 = mock(ResultSet.class);
            when(mr1.getObject("conversation_id", UUID.class)).thenReturn(c1);
            when(mr1.getObject("id", UUID.class)).thenReturn(u1);
            when(mr1.getString("display_name")).thenReturn("An");
            ResultSet mr2 = mock(ResultSet.class);
            when(mr2.getObject("conversation_id", UUID.class)).thenReturn(c2);
            when(mr2.getObject("id", UUID.class)).thenReturn(u2);
            when(mr2.getString("display_name")).thenReturn("Binh");
            handler.processRow(mr1);
            handler.processRow(mr2);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), eq(c1), eq(c2));

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), mock(AdminAuditService.class),
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class));

        var page = service.listEncryptedConversations(0, 25);
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).members()).extracting(E2eeSettingsService.MemberSummary::displayName)
                .containsExactly("An");
        assertThat(page.items().get(1).members()).extracting(E2eeSettingsService.MemberSummary::displayName)
                .containsExactly("Binh");
        verify(jdbc, times(1)).query(anyString(), any(RowCallbackHandler.class), eq(c1), eq(c2));
    }

    @Test
    @SuppressWarnings("unchecked")
    void listUserDevicesReturnsNullSigningFingerprintForV1Device() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        byte[] key = new byte[32];
        key[0] = 9;
        UserRepository userRepo = mock(UserRepository.class);
        when(userRepo.existsById(userId)).thenReturn(true);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), eq(userId))).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject("id", UUID.class)).thenReturn(deviceId);
            when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
            when(rs.getBytes("public_key")).thenReturn(key);
            when(rs.getBytes("signing_public_key")).thenReturn(null);
            when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(FIXED_CLOCK.instant()));
            when(rs.getTimestamp("revoked_at")).thenReturn(null);
            return List.of(mapper.mapRow(rs, 0));
        });

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), mock(AdminAuditService.class),
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class));

        List<E2eeSettingsService.DeviceMetadata> devices = service.listUserDevices(userId);
        assertThat(devices).hasSize(1);
        assertThat(devices.get(0).supportsV2()).isFalse();
        assertThat(devices.get(0).signingKeyFingerprint()).isNull();
    }

    private record SqlCall(String sql, Object[] args) {
    }

    @FunctionalInterface
    private interface RowProducer {
        List<?> apply(String sql, RowMapper<?> mapper, Object[] args);
    }

    /** Minimal JdbcTemplate stub that records SQL/args and returns canned scalar/row results. */
    private static final class RecordingJdbc extends JdbcTemplate {
        final List<SqlCall> counts = new ArrayList<>();
        final List<SqlCall> queries = new ArrayList<>();
        long countResult;
        RowProducer rowProducer = (sql, mapper, args) -> List.of();

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType) {
            counts.add(new SqlCall(sql, new Object[0]));
            return requiredType.cast(countResult);
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            counts.add(new SqlCall(sql, args));
            return requiredType.cast(countResult);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, RowMapper<T> rowMapper) {
            Object[] args = new Object[0];
            queries.add(new SqlCall(sql, args));
            return (List<T>) rowProducer.apply(sql, rowMapper, args);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            queries.add(new SqlCall(sql, args));
            return (List<T>) rowProducer.apply(sql, rowMapper, args);
        }
    }

    private E2eeSettingsService serviceWith(JdbcTemplate jdbc) {
        return newService(
                jdbc, new E2eeProperties(), mock(AdminAuditService.class),
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class));
    }

    @Test
    void listConversationsDisabledFiltersBindVersionAndEscapedSearch() {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.countResult = 1L;
        E2eeSettingsService service = serviceWith(jdbc);

        var page = service.listConversations(0, 25, "disabled", 2, "An_50%");

        assertThat(page.total()).isEqualTo(1);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(25);
        assertThat(jdbc.counts).hasSize(1);
        SqlCall count = jdbc.counts.get(0);
        assertThat(count.sql())
                .contains("c.e2ee_enabled = FALSE")
                .contains("EXISTS (SELECT 1 FROM messages m")
                .contains("m.encryption IS NOT NULL")
                .contains("c.e2ee_version = ?")
                .contains("CAST(c.id AS text) ILIKE ? ESCAPE")
                .contains("uq.display_name ILIKE ? ESCAPE");
        assertThat(count.args()).containsExactly(2, "%An\\_50\\%%", "%An\\_50\\%%");
        assertThat(jdbc.queries).hasSize(1);
        SqlCall list = jdbc.queries.get(0);
        assertThat(list.sql())
                .contains("ORDER BY last_message_at DESC NULLS LAST")
                .contains("LIMIT ? OFFSET ?")
                .doesNotContain("content");
        assertThat(list.args()).containsExactly(2, "%An\\_50\\%%", "%An\\_50\\%%", 25, 0L);
    }

    @Test
    void listConversationsDefaultEnabledKeepsLegacyQueryShape() {
        RecordingJdbc jdbc = new RecordingJdbc();
        E2eeSettingsService service = serviceWith(jdbc);

        service.listEncryptedConversations(0, 25);

        assertThat(jdbc.counts).hasSize(1);
        assertThat(jdbc.counts.get(0).sql())
                .contains("WHERE c.e2ee_enabled = TRUE")
                .doesNotContain("e2ee_version = ?");
        assertThat(jdbc.counts.get(0).args()).isEmpty();
        assertThat(jdbc.queries.get(0).args()).containsExactly(25, 0L);
        assertThat(jdbc.queries.get(0).sql())
                .contains("FROM conversations c\nWHERE c.e2ee_enabled = TRUE\nORDER BY last_message_at");
    }

    @Test
    void listFiltersRejectInvalidEnumsVersionAndOversizedSearch() {
        RecordingJdbc jdbc = new RecordingJdbc();
        E2eeSettingsService service = serviceWith(jdbc);

        assertValidation(() -> service.listConversations(0, 25, "bogus", null, null));
        assertValidation(() -> service.listConversations(0, 25, "ENABLED", 3, null));
        assertValidation(() -> service.listConversations(0, 25, "ENABLED", null, "x".repeat(101)));
        assertValidation(() -> service.listDevices(0, 25, "bogus", null, null));
        assertValidation(() -> service.listConversations(0, 25, "ENABLED", null, "a\0b"));
        assertThat(jdbc.counts).isEmpty();
        assertThat(jdbc.queries).isEmpty();
    }

    @Test
    void adminMutationsRejectNulBytesInReasonBeforeQuerying() {
        RecordingJdbc jdbc = new RecordingJdbc();
        E2eeSettingsService service = serviceWith(jdbc);

        assertValidation(() -> service.adminRevokeDevice(UUID.randomUUID(), "bad\0reason",
                UUID.randomUUID(), User.Role.ADMIN, "10.0.0.1"));
        assertValidation(() -> service.adminDisableConversationE2ee(UUID.randomUUID(), "bad\0reason",
                UUID.randomUUID(), User.Role.ADMIN, "10.0.0.1"));
        assertThat(jdbc.counts).isEmpty();
        assertThat(jdbc.queries).isEmpty();
    }

    private static void assertValidation(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void listDevicesFiltersClampsPageSizeAndMapsPublicFingerprints() throws Exception {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.countResult = 250L;
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        byte[] pub = new byte[32];
        pub[0] = 5;
        byte[] sig = new byte[32];
        sig[0] = 6;
        Timestamp created = Timestamp.from(FIXED_CLOCK.instant());
        jdbc.rowProducer = (sql, mapper, args) -> {
            try {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("id", UUID.class)).thenReturn(deviceId);
                when(rs.getObject("user_id", UUID.class)).thenReturn(ownerId);
                when(rs.getString("display_name")).thenReturn("Alice");
                when(rs.getBytes("public_key")).thenReturn(pub);
                when(rs.getBytes("signing_public_key")).thenReturn(sig);
                when(rs.getTimestamp("created_at")).thenReturn(created);
                when(rs.getTimestamp("revoked_at")).thenReturn(null);
                return List.of(mapper.mapRow(rs, 0));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        E2eeSettingsService service = serviceWith(jdbc);

        var page = service.listDevices(1, 500, "ALL", true, userId);

        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(100);
        assertThat(page.total()).isEqualTo(250);
        assertThat(page.hasMore()).isTrue();
        assertThat(jdbc.counts).hasSize(1);
        assertThat(jdbc.counts.get(0).sql())
                .contains("FROM e2ee_devices d JOIN users u")
                .contains("d.signing_public_key IS NOT NULL")
                .contains("d.user_id = ?");
        assertThat(jdbc.counts.get(0).args()).containsExactly(userId);
        SqlCall list = jdbc.queries.get(0);
        assertThat(list.sql())
                .contains("ORDER BY (d.revoked_at IS NOT NULL) ASC, d.created_at DESC")
                .contains("LIMIT ? OFFSET ?");
        assertThat(list.args()).containsExactly(userId, 100, 100L);
        assertThat(page.items()).hasSize(1);
        var item = page.items().get(0);
        assertThat(item.id()).isEqualTo(deviceId);
        assertThat(item.userId()).isEqualTo(ownerId);
        assertThat(item.userName()).isEqualTo("Alice");
        assertThat(item.fingerprint()).isEqualTo(E2eeSettingsService.fingerprint(pub));
        assertThat(item.signingKeyFingerprint()).isEqualTo(E2eeSettingsService.fingerprint(sig));
        assertThat(item.supportsV2()).isTrue();
        assertThat(item.createdAt()).isEqualTo(FIXED_CLOCK.instant());
        assertThat(item.revokedAt()).isNull();
    }

    @Test
    void listDevicesActiveDefaultAndSupportsV1Filter() {
        RecordingJdbc jdbc = new RecordingJdbc();
        E2eeSettingsService service = serviceWith(jdbc);

        service.listDevices(0, 0, null, false, null);

        assertThat(jdbc.counts.get(0).sql())
                .contains("d.revoked_at IS NULL")
                .contains("d.signing_public_key IS NULL");
        assertThat(jdbc.counts.get(0).args()).isEmpty();
        assertThat(jdbc.queries.get(0).args()).containsExactly(25, 0L);
    }

    @Test
    void overviewStatsCountsUsersOverEffectiveDeviceCap() throws Exception {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.countResult = 3L;
        jdbc.rowProducer = (sql, mapper, args) -> {
            if (!sql.contains("FROM e2ee_settings")) {
                return List.of();
            }
            try {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getLong("revision")).thenReturn(2L);
                when(rs.getObject("activation_enabled")).thenReturn(null);
                when(rs.getBoolean("require_v2")).thenReturn(false);
                when(rs.getObject("settings_ui_enabled")).thenReturn(null);
                when(rs.getInt("max_active_devices")).thenReturn(4);
                when(rs.getObject("updated_by", UUID.class)).thenReturn(null);
                when(rs.getTimestamp("updated_at")).thenReturn(null);
                return List.of(mapper.mapRow(rs, 0));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        E2eeSettingsService service = serviceWith(jdbc);

        E2eeSettingsService.OverviewStats stats = service.overviewStats();

        assertThat(stats.overCapUsers()).isEqualTo(3L);
        assertThat(stats.activeDevices()).isEqualTo(3L);
        SqlCall overCap = jdbc.counts.get(jdbc.counts.size() - 1);
        assertThat(overCap.sql())
                .contains("FROM e2ee_devices")
                .contains("HAVING count(*) > ?")
                .contains("over_cap");
        assertThat(overCap.args()).containsExactly(4);
    }
}
