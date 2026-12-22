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
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
        return new E2eeSettingsService(
                jdbc, props, audit, convRepo, memberRepo, userRepo, deviceRepo,
                messageService, publisher, FIXED_CLOCK);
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
        when(deviceRepo.findById(deviceId)).thenReturn(Optional.of(device));
        when(userRepo.findByIdForUpdate(ownerId)).thenReturn(Optional.of(owner));

        E2eeSettingsService service = newService(
                mock(JdbcTemplate.class), new E2eeProperties(), audit,
                mock(ConversationRepository.class), mock(ConversationMemberRepository.class),
                userRepo, deviceRepo, mock(MessageService.class),
                mock(ApplicationEventPublisher.class));

        service.adminRevokeDevice(deviceId, "lost device report", actorId, User.Role.ADMIN, "10.0.0.1");

        assertThat(device.getRevokedAt()).isEqualTo(FIXED_CLOCK.instant());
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
        verify(msgService).postSystemMessage(eq(actorId), eq(convId), anyString());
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
}
