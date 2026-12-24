package com.nexachat.e2ee.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.message.service.MessageService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import java.util.Map;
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
import com.nexachat.e2ee.config.E2eeProperties;
import com.nexachat.e2ee.entity.E2eeDevice;
import com.nexachat.e2ee.repository.E2eeDeviceRepository;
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
        com.nexachat.admin.service.AdminAuthorityService authority =
                mock(com.nexachat.admin.service.AdminAuthorityService.class);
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
        stubLiveAdmin(jdbc, actor);
        when(jdbc.update(anyString(), isNull(), eq(false), isNull(), eq(10), eq(actor),
                eq("inherit settings UI"), eq(1L))).thenReturn(1);
        when(jdbc.update(contains("INSERT INTO e2ee_policy_history"), any(), any(), any(),
                any(), any(), any())).thenReturn(1);

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class));

        service.updatePolicy(1L, null, false, null, 10, "inherit settings UI",
                actor, User.Role.ADMIN, "203.0.113.9");

        verify(jdbc).update(anyString(), isNull(), eq(false), isNull(), eq(10), eq(actor),
                eq("inherit settings UI"), eq(1L));
        verify(jdbc).update(contains("INSERT INTO e2ee_policy_history"), eq(2L), eq(actor),
                eq("ADMIN"), contains("\"maxActiveDevices\":10"),
                contains("\"maxActiveDevices\":10"), eq("inherit settings UI"));
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("E2EE_SETTINGS_UPDATE"),
                eq("e2ee_settings"), eq("1"), eq("inherit settings UI"), any(), eq("203.0.113.9"));
    }

    private static void stubLiveAdmin(JdbcTemplate jdbc, UUID actor) {
        when(jdbc.query(contains("FOR SHARE"), any(RowMapper.class), eq(actor)))
                .thenReturn(List.of(actor));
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
        stubLiveAdmin(jdbc, actor);
        when(jdbc.update(anyString(), any(), eq(true), any(), eq(10), eq(actor),
                eq("stale edit"), eq(1L))).thenReturn(0);
        assertThatThrownBy(() -> service.updatePolicy(
                1L, true, true, true, 10, "stale edit", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_SETTINGS_CONFLICT);
        verify(audit).recordAttempt(eq(actor), eq(User.Role.ADMIN), eq("E2EE_SETTINGS_UPDATE"),
                eq("e2ee_settings"), eq("1"), eq("stale edit"), any(), eq("1.2.3.4"));
        verify(jdbc, never()).update(contains("INSERT INTO e2ee_policy_history"),
                any(), any(), any(), any(), any(), any());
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
        stubLiveAdmin(jdbc, actorId);
        when(deviceRepo.findById(deviceId)).thenReturn(Optional.of(device));
        when(userRepo.findByIdForUpdate(ownerId)).thenReturn(Optional.of(owner));

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, deviceRepo, mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        service.adminRevokeDevice(deviceId, "lost device report", actorId, User.Role.ADMIN, "10.0.0.1");

        assertThat(device.getRevokedAt()).isEqualTo(FIXED_CLOCK.instant());
        assertThat(device.getRevokedBy()).isEqualTo(actorId);
        assertThat(device.getRevokeReason()).isEqualTo("lost device report");
        verify(jdbc).query(contains("SELECT user_id FROM e2ee_devices"), any(RowMapper.class), eq(deviceId));
        verify(userRepo).findByIdForUpdate(ownerId);
        verify(deviceRepo).save(device);
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("E2EE_DEVICE_REVOKE"),
                eq("e2ee_device"), eq(deviceId.toString()), eq("lost device report"), any(), eq("10.0.0.1"));
    }

    @Test
    void adminRevokeDeviceReplayPreservesOriginalProvenance() {
        UUID ownerId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID firstActor = UUID.randomUUID();
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(ownerId);
        byte[] key = new byte[32];
        key[0] = 8;
        E2eeDevice device = E2eeDevice.register(deviceId, owner, key, key);
        Instant original = Instant.parse("2026-12-20T10:00:00Z");
        device.revoke(original, firstActor, "first reason");

        E2eeDeviceRepository deviceRepo = mock(E2eeDeviceRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(contains("SELECT user_id FROM e2ee_devices"), any(RowMapper.class), eq(deviceId)))
                .thenReturn(List.of(ownerId));
        stubLiveAdmin(jdbc, actorId);
        when(deviceRepo.findById(deviceId)).thenReturn(Optional.of(device));
        when(userRepo.findByIdForUpdate(ownerId)).thenReturn(Optional.of(owner));
        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, deviceRepo, mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        service.adminRevokeDevice(deviceId, "second reason", actorId, User.Role.ADMIN, "10.0.0.1");

        assertThat(device.getRevokedAt()).isEqualTo(original);
        assertThat(device.getRevokedBy()).isEqualTo(firstActor);
        assertThat(device.getRevokeReason()).isEqualTo("first reason");
        verify(deviceRepo, never()).save(device);
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("E2EE_DEVICE_REVOKE"),
                eq("e2ee_device"), eq(deviceId.toString()), eq("second reason"), any(), eq("10.0.0.1"));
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
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubLiveAdmin(jdbc, actorId);
        when(convRepo.findByIdForUpdate(convId)).thenReturn(Optional.of(conv));
        when(memberRepo.findMembers(convId)).thenReturn(List.of());

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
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
        UUID actorId = UUID.randomUUID();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubLiveAdmin(jdbc, actorId);
        when(convRepo.findByIdForUpdate(convId)).thenReturn(Optional.of(conv));

        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                convRepo, mock(ConversationMemberRepository.class), mock(UserRepository.class),
                mock(E2eeDeviceRepository.class), mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        assertThatThrownBy(() -> service.adminDisableConversationE2ee(
                convId, "bad", actorId, User.Role.ADMIN, "10.0.0.3"))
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

    @FunctionalInterface
    private interface CallbackProducer {
        void accept(String sql, RowCallbackHandler handler, Object[] args);
    }

    /** Minimal JdbcTemplate stub that records SQL/args and returns canned scalar/row results. */
    private static final class RecordingJdbc extends JdbcTemplate {
        final List<SqlCall> counts = new ArrayList<>();
        final List<SqlCall> queries = new ArrayList<>();
        long countResult;
        UUID liveAdmin;
        RowProducer rowProducer = (sql, mapper, args) -> List.of();
        CallbackProducer callbackProducer = (sql, handler, args) -> { };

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
            if (sql.contains("FOR SHARE") && sql.contains("FROM users")) {
                return liveAdmin == null ? List.of() : (List<T>) List.of(liveAdmin);
            }
            queries.add(new SqlCall(sql, args));
            return (List<T>) rowProducer.apply(sql, rowMapper, args);
        }

        @Override
        public void query(String sql, RowCallbackHandler rch, Object... args) {
            queries.add(new SqlCall(sql, args));
            callbackProducer.accept(sql, rch, args);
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
        assertValidation(() -> service.listDevices(0, 25, "ACTIVE", null, null, null, "x".repeat(101)));
        assertValidation(() -> service.listDevices(0, 25, "ACTIVE", null, null, null, "a\0b"));
        assertValidation(() -> service.listOverCap(0, 25, "x".repeat(101)));
        assertValidation(() -> service.listOverCap(0, 25, "a\0b"));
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
        assertValidation(() -> service.adminRevokeAllDevices(UUID.randomUUID(), "bad\0reason",
                UUID.randomUUID(), User.Role.ADMIN, "10.0.0.1"));
        assertValidation(() -> service.adminRevokeAllDevices(UUID.randomUUID(), "   ",
                UUID.randomUUID(), User.Role.ADMIN, "10.0.0.1"));
        assertValidation(() -> service.adminRevokeAllDevices(UUID.randomUUID(), "x".repeat(501),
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

    @Test
    void effectivePolicyIncludesUpdatedReasonProvenance() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(contains("FROM e2ee_settings"), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("revision")).thenReturn(4L);
            when(rs.getObject("activation_enabled")).thenReturn(Boolean.TRUE);
            when(rs.getBoolean("require_v2")).thenReturn(true);
            when(rs.getObject("settings_ui_enabled")).thenReturn(Boolean.TRUE);
            when(rs.getInt("max_active_devices")).thenReturn(7);
            when(rs.getObject("updated_by", UUID.class)).thenReturn(UUID.randomUUID());
            when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(FIXED_CLOCK.instant()));
            when(rs.getString("updated_reason")).thenReturn("pilot rollout");
            return List.of(mapper.mapRow(rs, 0));
        });
        E2eeSettingsService service = serviceWith(jdbc);

        var policy = service.effectivePolicy();

        assertThat(policy.updatedReason()).isEqualTo("pilot rollout");
        assertThat(policy.updatedBy()).isNotNull();
        assertThat(policy.updatedAt()).isEqualTo(FIXED_CLOCK.instant());
    }

    @Test
    void updatePolicyRecordsBeforeAfterHistorySnapshotAndReason() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        UUID actor = UUID.randomUUID();
        stubLiveAdmin(jdbc, actor);
        when(jdbc.query(contains("FROM e2ee_settings"), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("revision")).thenReturn(1L);
            when(rs.getObject("activation_enabled")).thenReturn(null);
            when(rs.getBoolean("require_v2")).thenReturn(false);
            when(rs.getObject("settings_ui_enabled")).thenReturn(null);
            when(rs.getInt("max_active_devices")).thenReturn(10);
            when(rs.getObject("updated_by", UUID.class)).thenReturn(null);
            when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(FIXED_CLOCK.instant()));
            when(rs.getString("updated_reason")).thenReturn(null);
            return List.of(mapper.mapRow(rs, 0));
        });
        when(jdbc.update(contains("UPDATE e2ee_settings"), any(), eq(true), any(), eq(5),
                eq(actor), eq("tighten cap"), eq(1L))).thenReturn(1);
        when(jdbc.update(contains("INSERT INTO e2ee_policy_history"), any(), any(), any(),
                any(), any(), any())).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class));

        service.updatePolicy(1L, Boolean.TRUE, true, Boolean.TRUE, 5, "tighten cap",
                actor, User.Role.ADMIN, "203.0.113.7");

        ArgumentCaptor<String> beforeCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> afterCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(contains("INSERT INTO e2ee_policy_history"), eq(2L), eq(actor),
                eq("ADMIN"), beforeCaptor.capture(), afterCaptor.capture(), eq("tighten cap"));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        Map<String, Object> before = mapper.readValue(beforeCaptor.getValue(), Map.class);
        Map<String, Object> after = mapper.readValue(afterCaptor.getValue(), Map.class);
        assertThat(before).containsEntry("revision", 1)
                .containsEntry("activationEnabled", false)
                .containsEntry("activationOverride", null)
                .containsEntry("requireV2", false)
                .containsEntry("maxActiveDevices", 10);
        assertThat(after).containsEntry("revision", 2)
                .containsEntry("activationEnabled", true)
                .containsEntry("activationOverride", true)
                .containsEntry("requireV2", true)
                .containsEntry("settingsUiEnabled", true)
                .containsEntry("maxActiveDevices", 5);
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("E2EE_SETTINGS_UPDATE"),
                eq("e2ee_settings"), eq("1"), eq("tighten cap"), any(), eq("203.0.113.7"));
    }

    @Test
    void mutationsRequireLiveAdminBeforeTouchingDomainRows() {
        RecordingJdbc jdbc = new RecordingJdbc();
        com.nexachat.admin.service.AdminAuthorityService denying =
                mock(com.nexachat.admin.service.AdminAuthorityService.class);
        ApiException denied = ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        when(denying.lockActiveStaff(any(), any(User.Role[].class))).thenThrow(denied);
        when(denying.lockActiveStaffWithUser(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(User.Role[].class))).thenThrow(denied);
        E2eeSettingsService service = new E2eeSettingsService(
                jdbc, new E2eeProperties(), mock(AdminAuditService.class),
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                mock(UserRepository.class), mock(E2eeDeviceRepository.class),
                mock(MessageService.class), mock(ApplicationEventPublisher.class),
                denying, FIXED_CLOCK);
        UUID actor = UUID.randomUUID();

        assertAdminRequired(() -> service.adminRevokeDevice(UUID.randomUUID(), "reason",
                actor, User.Role.ADMIN, "10.0.0.1"));
        assertAdminRequired(() -> service.adminDisableConversationE2ee(UUID.randomUUID(), "reason",
                actor, User.Role.ADMIN, "10.0.0.1"));
        assertAdminRequired(() -> service.adminRevokeAllDevices(UUID.randomUUID(), "reason",
                actor, User.Role.ADMIN, "10.0.0.1"));
        assertAdminRequired(() -> service.updatePolicy(1L, null, false, null, 10, "reason",
                actor, User.Role.ADMIN, "10.0.0.1"));
        assertThat(jdbc.counts).isEmpty();
        assertThat(jdbc.queries).isEmpty();
    }

    private static void assertAdminRequired(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
    }

    @Test
    void requireLiveAdminChecksRoleAndActiveFlagsWithForShare() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UUID actor = UUID.randomUUID();
        E2eeSettingsService service = serviceWith(jdbc);

        assertThatThrownBy(() -> service.requireLiveAdmin(null))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
        when(jdbc.query(contains("FOR SHARE"), any(RowMapper.class), eq(actor)))
                .thenReturn(List.of());
        assertAdminRequired(() -> service.requireLiveAdmin(actor));
        when(jdbc.query(contains("FOR SHARE"), any(RowMapper.class), eq(actor)))
                .thenReturn(List.of(actor));
        service.requireLiveAdmin(actor);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.atLeastOnce())
                .query(sqlCaptor.capture(), any(RowMapper.class), eq(actor));
        assertThat(sqlCaptor.getValue())
                .contains("role = 'ADMIN'")
                .contains("suspended_at IS NULL")
                .contains("deleted_at IS NULL")
                .contains("FOR SHARE");
    }

    @Test
    void listDevicesFiltersByDeviceIdAndQueryAndMapsRevocationProvenance() throws Exception {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.countResult = 1L;
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UUID revoker = UUID.randomUUID();
        byte[] pub = new byte[32];
        pub[0] = 5;
        byte[] sig = new byte[32];
        sig[0] = 6;
        Timestamp created = Timestamp.from(FIXED_CLOCK.instant());
        Timestamp revoked = Timestamp.from(FIXED_CLOCK.instant().plusSeconds(60));
        jdbc.rowProducer = (sql, mapper, args) -> {
            try {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("id", UUID.class)).thenReturn(deviceId);
                when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                when(rs.getString("display_name")).thenReturn("Alice");
                when(rs.getBytes("public_key")).thenReturn(pub);
                when(rs.getBytes("signing_public_key")).thenReturn(sig);
                when(rs.getTimestamp("created_at")).thenReturn(created);
                when(rs.getTimestamp("revoked_at")).thenReturn(revoked);
                when(rs.getObject("revoked_by", UUID.class)).thenReturn(revoker);
                when(rs.getString("revoke_reason")).thenReturn("lost device");
                return List.of(mapper.mapRow(rs, 0));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        E2eeSettingsService service = serviceWith(jdbc);

        var page = service.listDevices(2, 50, "REVOKED", true, userId, deviceId, "Ali_ce%");

        SqlCall count = jdbc.counts.get(0);
        assertThat(count.sql())
                .contains("d.revoked_at IS NOT NULL")
                .contains("d.signing_public_key IS NOT NULL")
                .contains("d.user_id = ?")
                .contains("d.id = ?")
                .contains("CAST(d.id AS text) ILIKE ? ESCAPE")
                .contains("CAST(d.user_id AS text) ILIKE ? ESCAPE")
                .contains("u.display_name ILIKE ? ESCAPE");
        assertThat(count.args()).containsExactly(userId, deviceId,
                "%Ali\\_ce\\%%", "%Ali\\_ce\\%%", "%Ali\\_ce\\%%");
        SqlCall list = jdbc.queries.get(0);
        assertThat(list.sql())
                .contains("d.revoked_by, d.revoke_reason")
                .contains("LIMIT ? OFFSET ?");
        assertThat(list.args()).containsExactly(userId, deviceId,
                "%Ali\\_ce\\%%", "%Ali\\_ce\\%%", "%Ali\\_ce\\%%", 50, 100L);
        var item = page.items().get(0);
        assertThat(item.revokedBy()).isEqualTo(revoker);
        assertThat(item.revokeReason()).isEqualTo("lost device");
        assertThat(item.revokedAt()).isEqualTo(FIXED_CLOCK.instant().plusSeconds(60));
    }

    @Test
    void overCapListUsesEffectiveCapAndReturnsOnlySafeDeviceMetadata() throws Exception {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.countResult = 1L;
        UUID userId = UUID.randomUUID();
        UUID dev1 = UUID.randomUUID();
        UUID dev2 = UUID.randomUUID();
        byte[] pub = new byte[32];
        pub[0] = 11;
        byte[] sig = new byte[32];
        sig[0] = 12;
        Timestamp created = Timestamp.from(FIXED_CLOCK.instant());
        jdbc.rowProducer = (sql, mapper, args) -> {
            try {
                if (sql.contains("FROM e2ee_settings")) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("revision")).thenReturn(2L);
                    when(rs.getObject("activation_enabled")).thenReturn(null);
                    when(rs.getBoolean("require_v2")).thenReturn(false);
                    when(rs.getObject("settings_ui_enabled")).thenReturn(null);
                    when(rs.getInt("max_active_devices")).thenReturn(1);
                    when(rs.getObject("updated_by", UUID.class)).thenReturn(null);
                    when(rs.getTimestamp("updated_at")).thenReturn(null);
                    when(rs.getString("updated_reason")).thenReturn(null);
                    return List.of(mapper.mapRow(rs, 0));
                }
                if (sql.contains("SELECT d.user_id, u.display_name, count(*)")) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                    when(rs.getString("display_name")).thenReturn("Carol");
                    when(rs.getLong("active_device_count")).thenReturn(2L);
                    return List.of(mapper.mapRow(rs, 0));
                }
                return List.of();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        jdbc.callbackProducer = (sql, handler, args) -> {
            try {
                ResultSet r1 = mock(ResultSet.class);
                when(r1.getObject("id", UUID.class)).thenReturn(dev1);
                when(r1.getObject("user_id", UUID.class)).thenReturn(userId);
                when(r1.getBytes("public_key")).thenReturn(pub);
                when(r1.getBytes("signing_public_key")).thenReturn(null);
                when(r1.getTimestamp("created_at")).thenReturn(created);
                handler.processRow(r1);
                ResultSet r2 = mock(ResultSet.class);
                when(r2.getObject("id", UUID.class)).thenReturn(dev2);
                when(r2.getObject("user_id", UUID.class)).thenReturn(userId);
                when(r2.getBytes("public_key")).thenReturn(pub);
                when(r2.getBytes("signing_public_key")).thenReturn(sig);
                when(r2.getTimestamp("created_at")).thenReturn(created);
                handler.processRow(r2);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        E2eeSettingsService service = serviceWith(jdbc);

        var page = service.listOverCap(1, 500, "Carol");

        assertThat(page.maxActiveDevices()).isEqualTo(1);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(100);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.hasMore()).isFalse();
        assertThat(page.items()).hasSize(1);
        var item = page.items().get(0);
        assertThat(item.userId()).isEqualTo(userId);
        assertThat(item.userName()).isEqualTo("Carol");
        assertThat(item.activeDeviceCount()).isEqualTo(2);
        assertThat(item.overBy()).isEqualTo(1);
        assertThat(item.devices()).hasSize(2);
        assertThat(item.devices().get(0).id()).isEqualTo(dev1);
        assertThat(item.devices().get(0).supportsV2()).isFalse();
        assertThat(item.devices().get(0).signingKeyFingerprint()).isNull();
        assertThat(item.devices().get(1).supportsV2()).isTrue();
        assertThat(item.devices().get(1).signingKeyFingerprint())
                .isEqualTo(E2eeSettingsService.fingerprint(sig));
        assertThat(item.devices().get(0).fingerprint())
                .isEqualTo(E2eeSettingsService.fingerprint(pub));
        SqlCall count = jdbc.counts.get(0);
        assertThat(count.sql())
                .contains("HAVING count(*) > ?")
                .contains("over_cap")
                .contains("u.display_name ILIKE ? ESCAPE");
        assertThat(count.args()).containsExactly("%Carol%", "%Carol%", 1);
        SqlCall list = jdbc.queries.get(1);
        assertThat(list.sql())
                .contains("ORDER BY count(*) DESC, d.user_id")
                .contains("LIMIT ? OFFSET ?");
        assertThat(list.args()).containsExactly("%Carol%", "%Carol%", 1, 100, 100L);
        SqlCall devices = jdbc.queries.get(2);
        assertThat(devices.sql())
                .contains("WHERE revoked_at IS NULL AND user_id IN (?)")
                .doesNotContain("revoked_by");
        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .findAndRegisterModules().writeValueAsString(page);
        assertThat(json).doesNotContain("\"publicKey\"")
                .doesNotContain("content")
                .doesNotContain(java.util.Base64.getEncoder().encodeToString(pub));
    }

    @Test
    void conversationDetailMapsSafeMetadataAndRejectsUnknownConversation() throws Exception {
        RecordingJdbc unknownJdbc = new RecordingJdbc();
        E2eeSettingsService unknownService = serviceWith(unknownJdbc);
        assertThatThrownBy(() -> unknownService.conversationDetail(UUID.randomUUID()))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);

        RecordingJdbc jdbc = new RecordingJdbc();
        UUID convId = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID aliceDev1 = UUID.randomUUID();
        UUID aliceDev2 = UUID.randomUUID();
        UUID bobDev = UUID.randomUUID();
        UUID revoker = UUID.randomUUID();
        byte[] pub = new byte[32];
        pub[0] = 21;
        byte[] sig = new byte[32];
        sig[0] = 22;
        Timestamp created = Timestamp.from(FIXED_CLOCK.instant());
        Timestamp revoked = Timestamp.from(FIXED_CLOCK.instant().plusSeconds(30));
        jdbc.rowProducer = (sql, mapper, args) -> {
            try {
                if (sql.contains("FROM conversations c")) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(convId);
                    when(rs.getString("type")).thenReturn("DIRECT");
                    when(rs.getString("title")).thenReturn(null);
                    when(rs.getBoolean("e2ee_enabled")).thenReturn(true);
                    when(rs.getInt("e2ee_version")).thenReturn(2);
                    when(rs.getLong("encrypted_message_count")).thenReturn(3L);
                    when(rs.getTimestamp("created_at")).thenReturn(created);
                    when(rs.getTimestamp("last_message_at")).thenReturn(created);
                    return List.of(mapper.mapRow(rs, 0));
                }
                if (sql.contains("FROM conversation_members cm")) {
                    ResultSet r1 = mock(ResultSet.class);
                    when(r1.getObject("user_id", UUID.class)).thenReturn(alice);
                    when(r1.getString("display_name")).thenReturn("Alice");
                    ResultSet r2 = mock(ResultSet.class);
                    when(r2.getObject("user_id", UUID.class)).thenReturn(bob);
                    when(r2.getString("display_name")).thenReturn("Bob");
                    return List.of(mapper.mapRow(r1, 0), mapper.mapRow(r2, 1));
                }
                return List.of();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        jdbc.callbackProducer = (sql, handler, args) -> {
            try {
                ResultSet a1 = mock(ResultSet.class);
                when(a1.getObject("id", UUID.class)).thenReturn(aliceDev1);
                when(a1.getObject("user_id", UUID.class)).thenReturn(alice);
                when(a1.getBytes("public_key")).thenReturn(pub);
                when(a1.getBytes("signing_public_key")).thenReturn(sig);
                when(a1.getTimestamp("created_at")).thenReturn(created);
                when(a1.getTimestamp("revoked_at")).thenReturn(null);
                when(a1.getObject("revoked_by", UUID.class)).thenReturn(null);
                when(a1.getString("revoke_reason")).thenReturn(null);
                handler.processRow(a1);
                ResultSet a2 = mock(ResultSet.class);
                when(a2.getObject("id", UUID.class)).thenReturn(aliceDev2);
                when(a2.getObject("user_id", UUID.class)).thenReturn(alice);
                when(a2.getBytes("public_key")).thenReturn(pub);
                when(a2.getBytes("signing_public_key")).thenReturn(sig);
                when(a2.getTimestamp("created_at")).thenReturn(created);
                when(a2.getTimestamp("revoked_at")).thenReturn(revoked);
                when(a2.getObject("revoked_by", UUID.class)).thenReturn(revoker);
                when(a2.getString("revoke_reason")).thenReturn("lost device");
                handler.processRow(a2);
                ResultSet b1 = mock(ResultSet.class);
                when(b1.getObject("id", UUID.class)).thenReturn(bobDev);
                when(b1.getObject("user_id", UUID.class)).thenReturn(bob);
                when(b1.getBytes("public_key")).thenReturn(pub);
                when(b1.getBytes("signing_public_key")).thenReturn(null);
                when(b1.getTimestamp("created_at")).thenReturn(created);
                when(b1.getTimestamp("revoked_at")).thenReturn(null);
                when(b1.getObject("revoked_by", UUID.class)).thenReturn(null);
                when(b1.getString("revoke_reason")).thenReturn(null);
                handler.processRow(b1);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        E2eeSettingsService service = serviceWith(jdbc);

        var detail = service.conversationDetail(convId);

        assertThat(detail.conversationId()).isEqualTo(convId);
        assertThat(detail.type()).isEqualTo("DIRECT");
        assertThat(detail.title()).isNull();
        assertThat(detail.e2eeEnabled()).isTrue();
        assertThat(detail.e2eeVersion()).isEqualTo(2);
        assertThat(detail.memberCount()).isEqualTo(2);
        assertThat(detail.encryptedMessageCount()).isEqualTo(3L);
        assertThat(detail.members()).hasSize(2);
        var aliceMember = detail.members().get(0);
        assertThat(aliceMember.userId()).isEqualTo(alice);
        assertThat(aliceMember.displayName()).isEqualTo("Alice");
        assertThat(aliceMember.activeDeviceCount()).isEqualTo(1);
        assertThat(aliceMember.revokedDeviceCount()).isEqualTo(1);
        assertThat(aliceMember.hasActiveDevice()).isTrue();
        assertThat(aliceMember.allActiveSupportV2()).isTrue();
        assertThat(aliceMember.devices()).hasSize(2);
        assertThat(aliceMember.devices().get(1).revokedBy()).isEqualTo(revoker);
        assertThat(aliceMember.devices().get(1).revokeReason()).isEqualTo("lost device");
        var bobMember = detail.members().get(1);
        assertThat(bobMember.activeDeviceCount()).isEqualTo(1);
        assertThat(bobMember.revokedDeviceCount()).isZero();
        assertThat(bobMember.allActiveSupportV2()).isFalse();
        assertThat(detail.deviceSummary().activeDevices()).isEqualTo(2);
        assertThat(detail.deviceSummary().revokedDevices()).isEqualTo(1);
        assertThat(detail.deviceSummary().v2CapableActiveDevices()).isEqualTo(1);
        assertThat(detail.deviceSummary().allMembersHaveActiveDevice()).isTrue();
        assertThat(detail.deviceSummary().allActiveDevicesSupportV2()).isFalse();
        assertThat(detail.revocationSummary().revokedDevices()).isEqualTo(1);
        assertThat(detail.revocationSummary().activeDevices()).isEqualTo(2);
        assertThat(detail.revocationSummary().membersWithRevokedDevices()).isEqualTo(1);
        assertThat(detail.revocationSummary().lastRevokedAt()).isEqualTo(revoked.toInstant());
        for (SqlCall call : jdbc.queries) {
            assertThat(call.sql())
                    .doesNotContain("m.content")
                    .doesNotContain("e2ee_envelopes")
                    .doesNotContain("private");
        }
        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .findAndRegisterModules().writeValueAsString(detail);
        assertThat(json)
                .doesNotContain("\"publicKey\"")
                .doesNotContain("content")
                .doesNotContain("e2eeEnvelopes")
                .doesNotContain(java.util.Base64.getEncoder().encodeToString(pub));
    }

    @Test
    void policyHistoryListsNewestFirstAndParsesSnapshots() throws Exception {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.countResult = 2L;
        UUID actor = UUID.randomUUID();
        Timestamp created = Timestamp.from(FIXED_CLOCK.instant());
        jdbc.rowProducer = (sql, mapper, args) -> {
            try {
                ResultSet r1 = mock(ResultSet.class);
                when(r1.getLong("id")).thenReturn(9L);
                when(r1.getLong("revision")).thenReturn(3L);
                when(r1.getObject("actor_id", UUID.class)).thenReturn(actor);
                when(r1.getString("actor_name")).thenReturn("Admin");
                when(r1.getString("actor_role")).thenReturn("ADMIN");
                when(r1.getString("before_json"))
                        .thenReturn("{\"maxActiveDevices\":10,\"requireV2\":false}");
                when(r1.getString("after_json"))
                        .thenReturn("{\"maxActiveDevices\":5,\"requireV2\":true}");
                when(r1.getString("reason")).thenReturn("tighten cap");
                when(r1.getTimestamp("created_at")).thenReturn(created);
                ResultSet r2 = mock(ResultSet.class);
                when(r2.getLong("id")).thenReturn(8L);
                when(r2.getLong("revision")).thenReturn(2L);
                when(r2.getObject("actor_id", UUID.class)).thenReturn(actor);
                when(r2.getString("actor_name")).thenReturn("Admin");
                when(r2.getString("actor_role")).thenReturn("ADMIN");
                when(r2.getString("before_json"))
                        .thenReturn("{\"maxActiveDevices\":10}");
                when(r2.getString("after_json"))
                        .thenReturn("{\"maxActiveDevices\":10}");
                when(r2.getString("reason")).thenReturn("initial touch");
                when(r2.getTimestamp("created_at")).thenReturn(created);
                return List.of(mapper.mapRow(r1, 0), mapper.mapRow(r2, 1));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        E2eeSettingsService service = serviceWith(jdbc);

        var page = service.listPolicyHistory(1, 50);

        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(50);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.hasMore()).isFalse();
        assertThat(page.items()).hasSize(2);
        var latest = page.items().get(0);
        assertThat(latest.id()).isEqualTo(9L);
        assertThat(latest.revision()).isEqualTo(3L);
        assertThat(latest.actorId()).isEqualTo(actor);
        assertThat(latest.actorName()).isEqualTo("Admin");
        assertThat(latest.actorRole()).isEqualTo("ADMIN");
        assertThat(latest.before()).containsEntry("maxActiveDevices", 10)
                .containsEntry("requireV2", false);
        assertThat(latest.after()).containsEntry("maxActiveDevices", 5)
                .containsEntry("requireV2", true);
        assertThat(latest.reason()).isEqualTo("tighten cap");
        assertThat(latest.createdAt()).isEqualTo(FIXED_CLOCK.instant());
        assertThat(page.items().get(1).revision()).isEqualTo(2L);
        SqlCall count = jdbc.counts.get(0);
        assertThat(count.sql()).contains("FROM e2ee_policy_history");
        SqlCall list = jdbc.queries.get(0);
        assertThat(list.sql())
                .contains("LEFT JOIN users u")
                .contains("ORDER BY h.id DESC")
                .contains("LIMIT ? OFFSET ?");
        assertThat(list.args()).containsExactly(50, 50L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminRevokeAllDevicesRevokesActiveDevicesWithProvenanceAndAudit() {
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID id1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID id2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(userId);
        byte[] key = new byte[32];
        key[0] = 31;
        E2eeDevice d1 = E2eeDevice.register(id1, owner, key, key);
        E2eeDevice d2 = E2eeDevice.register(id2, owner, key, key);
        E2eeDeviceRepository deviceRepo = mock(E2eeDeviceRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubLiveAdmin(jdbc, actorId);
        when(userRepo.findByIdForUpdate(userId)).thenReturn(Optional.of(owner));
        when(deviceRepo.findActiveByUserId(userId)).thenReturn(List.of(d2, d1));
        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, deviceRepo, mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        var result = service.adminRevokeAllDevices(
                userId, "lost laptop", actorId, User.Role.ADMIN, "10.0.0.4");

        assertThat(result.userId()).isEqualTo(userId);
        assertThat(result.revokedCount()).isEqualTo(2);
        assertThat(result.revokedDeviceIds()).containsExactly(id1, id2);
        assertThat(result.revokedAt()).isEqualTo(FIXED_CLOCK.instant());
        assertThat(d1.getRevokedAt()).isEqualTo(FIXED_CLOCK.instant());
        assertThat(d1.getRevokedBy()).isEqualTo(actorId);
        assertThat(d1.getRevokeReason()).isEqualTo("lost laptop");
        assertThat(d2.getRevokedAt()).isEqualTo(FIXED_CLOCK.instant());
        assertThat(d2.getRevokedBy()).isEqualTo(actorId);
        assertThat(d2.getRevokeReason()).isEqualTo("lost laptop");
        verify(userRepo).findByIdForUpdate(userId);
        verify(deviceRepo).findActiveByUserId(userId);
        verify(deviceRepo).saveAll(List.of(d1, d2));
        ArgumentCaptor<Map<String, Object>> detailCaptor = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("E2EE_USER_DEVICES_REVOKE"),
                eq("e2ee_user"), eq(userId.toString()), eq("lost laptop"),
                detailCaptor.capture(), eq("10.0.0.4"));
        assertThat(detailCaptor.getValue())
                .containsEntry("revokedCount", 2)
                .containsEntry("userId", userId.toString());
        assertThat((List<String>) detailCaptor.getValue().get("revokedDeviceIds"))
                .containsExactly(id1.toString(), id2.toString());
    }

    @Test
    void adminRevokeAllDevicesIsIdempotentWithNoActiveDevicesAnd404ForUnknownUser() {
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        User owner = mock(User.class);
        E2eeDeviceRepository deviceRepo = mock(E2eeDeviceRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubLiveAdmin(jdbc, actorId);
        when(userRepo.findByIdForUpdate(userId)).thenReturn(Optional.of(owner));
        when(deviceRepo.findActiveByUserId(userId)).thenReturn(List.of());
        E2eeSettingsService service = newService(
                jdbc, new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, deviceRepo, mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        var result = service.adminRevokeAllDevices(
                userId, "already clean", actorId, User.Role.ADMIN, "10.0.0.5");

        assertThat(result.revokedCount()).isZero();
        assertThat(result.revokedDeviceIds()).isEmpty();
        verify(deviceRepo, never()).saveAll(any());
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("E2EE_USER_DEVICES_REVOKE"),
                eq("e2ee_user"), eq(userId.toString()), eq("already clean"), any(), eq("10.0.0.5"));

        UUID missing = UUID.randomUUID();
        when(userRepo.findByIdForUpdate(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.adminRevokeAllDevices(
                missing, "missing user", actorId, User.Role.ADMIN, "10.0.0.5"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(deviceRepo, never()).findActiveByUserId(missing);
    }
}
