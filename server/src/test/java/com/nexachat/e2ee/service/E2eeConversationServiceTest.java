package com.nexachat.e2ee.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.message.service.MessageService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyBoolean;
import com.nexachat.e2ee.config.E2eeProperties;
import com.nexachat.e2ee.event.ConversationE2eeEnabledEvent;
/**
 * Ordering of the experimental v1 activation gate inside
 * {@link E2eeConversationService#setEnabled}: lock -&gt; membership -&gt; DIRECT
 * -&gt; idempotent no-op -&gt; activation policy (false-&gt;true only) -&gt;
 * device readiness -&gt; write/system/event.
 */
public class E2eeConversationServiceTest {

    private final ConversationRepository conversationRepository =
            mock(ConversationRepository.class);
    private final ConversationMemberRepository memberRepository =
            mock(ConversationMemberRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final E2eeDeviceService deviceService = mock(E2eeDeviceService.class);
    private final MessageService messageService = mock(MessageService.class);
    private final ApplicationEventPublisher eventPublisher =
            mock(ApplicationEventPublisher.class);
    private final E2eeProperties properties = new E2eeProperties();

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private E2eeConversationService service;

    @BeforeEach
    public void setUp() {
        service = new E2eeConversationService(conversationRepository, memberRepository,
                userRepository, deviceService, messageService, eventPublisher, properties);
    }

    private Conversation directConversation(boolean e2eeEnabled) {
        Conversation conversation = mock(Conversation.class);
        when(conversation.getId()).thenReturn(conversationId);
        when(conversation.getType()).thenReturn(Conversation.Type.DIRECT);
        when(conversation.isE2eeEnabled()).thenReturn(e2eeEnabled);
        return conversation;
    }

    private void memberDirect(Conversation conversation) {
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
    }

    @Test
    public void activationDeniedWhenGateIsOffWithNoSideEffects() {
        Conversation conversation = directConversation(false);
        memberDirect(conversation);

        assertThatThrownBy(() -> service.setEnabled(userId, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_V1_ACTIVATION_DISABLED);

        // Denial precedes the device-readiness query, the write, the SYSTEM
        // message and the update event.
        verify(deviceService, never()).allMembersHaveDevices(anyList());
        verify(conversationRepository, never()).save(any());
        verify(messageService, never()).postSystemMessage(any(), any(), any());
        // publishEvent(Object) is the only overload a record event can hit.
        verify(eventPublisher, never()).publishEvent(any(Object.class));
        verify(conversation, never()).setE2eeEnabled(anyBoolean());
    }

    @Test
    public void nonMemberDeniedBeforePolicy() {
        Conversation conversation = directConversation(false);
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(false);

        assertThatThrownBy(() -> service.setEnabled(userId, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    public void nonDirectDeniedBeforePolicy() {
        Conversation conversation = mock(Conversation.class);
        when(conversation.getId()).thenReturn(conversationId);
        when(conversation.getType()).thenReturn(Conversation.Type.GROUP);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        memberDirect(conversation);

        assertThatThrownBy(() -> service.setEnabled(userId, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_UNSUPPORTED_CONVERSATION);
    }

    @Test
    public void idempotentEnableIsNoOpEvenWhenGateIsOff() {
        Conversation conversation = directConversation(true);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of());
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());

        service.setEnabled(userId, conversationId, true);

        verify(conversationRepository, never()).save(any());
        verify(messageService, never()).postSystemMessage(any(), any(), any());
        verify(conversation, never()).setE2eeEnabled(anyBoolean());
        verify(eventPublisher, never()).publishEvent(any(ConversationE2eeEnabledEvent.class));
    }

    @Test
    public void idempotentDisableIsNoOpWhenGateIsOff() {
        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of());
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());

        service.setEnabled(userId, conversationId, false);

        verify(conversationRepository, never()).save(any());
        verify(conversation, never()).setE2eeEnabled(anyBoolean());
        verify(eventPublisher, never()).publishEvent(any(ConversationE2eeEnabledEvent.class));
    }

    @Test
    public void explicitDisableAllowedWhenGateIsOff() {
        Conversation conversation = directConversation(true);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of());
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());
        User actor = mock(User.class);
        when(actor.getDisplayName()).thenReturn("An");
        when(userRepository.findById(userId)).thenReturn(Optional.of(actor));
        when(memberRepository.findMembers(conversationId)).thenReturn(List.of());

        service.setEnabled(userId, conversationId, false);

        verify(conversation).setE2eeEnabled(false);
        verify(conversationRepository).save(conversation);
        verify(messageService).postSystemMessage(any(), any(), any());
        verify(eventPublisher).publishEvent(any(ConversationUpdatedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(ConversationE2eeEnabledEvent.class));
    }

    @Test
    public void gateOnStillRequiresDeviceReadiness() {
        properties.setV1ActivationEnabled(true);
        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(userId, UUID.randomUUID()));
        when(deviceService.allMembersHaveDevices(anyList())).thenReturn(false);

        assertThatThrownBy(() -> service.setEnabled(userId, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_PEER_NOT_READY);
        verify(eventPublisher, never()).publishEvent(any(ConversationE2eeEnabledEvent.class));
    }

    @Test
    public void gateOnEnablesAndReportsCapability() {
        properties.setV1ActivationEnabled(true);
        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of(userId));
        when(deviceService.allMembersHaveDevices(anyList())).thenReturn(true);
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());
        User actor = mock(User.class);
        when(actor.getDisplayName()).thenReturn("An");
        when(userRepository.findById(userId)).thenReturn(Optional.of(actor));
        when(memberRepository.findMembers(conversationId)).thenReturn(List.of());

        assertThat(service.setEnabled(userId, conversationId, true)
                .experimentalV1ActivationAllowed()).isTrue();
        verify(conversation).setE2eeEnabled(true);
        verify(conversationRepository).save(conversation);
    }

    @Test
    public void activationPublishesTheE2eeEnabledEventForTheConversation() {
        properties.setV1ActivationEnabled(true);
        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of(userId));
        when(deviceService.allMembersHaveDevices(anyList())).thenReturn(true);
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());
        User actor = mock(User.class);
        when(actor.getDisplayName()).thenReturn("An");
        when(userRepository.findById(userId)).thenReturn(Optional.of(actor));
        when(memberRepository.findMembers(conversationId)).thenReturn(List.of());

        service.setEnabled(userId, conversationId, true);

        ArgumentCaptor<ConversationE2eeEnabledEvent> published =
                ArgumentCaptor.forClass(ConversationE2eeEnabledEvent.class);
        verify(eventPublisher).publishEvent(published.capture());
        assertThat(published.getValue().conversationId()).isEqualTo(conversationId);
    }

    @Test
    public void blockedPeerDeniesActivationWithoutPublishingTheEnabledEvent() {
        properties.setV1ActivationEnabled(true);
        UserBlockRepository blockRepository = mock(UserBlockRepository.class);
        E2eeConversationService blockedService = new E2eeConversationService(
                conversationRepository, memberRepository, userRepository, blockRepository,
                deviceService, messageService, eventPublisher, properties);
        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findOtherMemberIds(conversationId, userId))
                .thenReturn(List.of(UUID.randomUUID()));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(eq(userId), any())).thenReturn(true);

        assertThatThrownBy(() -> blockedService.setEnabled(userId, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.BLOCKED);
        verify(conversation, never()).setE2eeEnabled(anyBoolean());
        verify(eventPublisher, never()).publishEvent(any(ConversationE2eeEnabledEvent.class));
    }

    @Test
    public void stateReportsGateOffCapability() {
        Conversation conversation = directConversation(true);
        when(conversationRepository.findById(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of());
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());

        assertThat(service.getState(userId, conversationId)
                .experimentalV1ActivationAllowed()).isFalse();
    }

    @Test
    void runtimePolicyOverridesEnvAndEnforcesRequireV2() {
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        when(settingsService.effectivePolicy()).thenReturn(new E2eeSettingsService.EffectivePolicy(
                2L, true, Boolean.TRUE, false, true, true, Boolean.TRUE, 10, null, null, null));
        E2eeConversationService managedService = new E2eeConversationService(
                conversationRepository, memberRepository, userRepository, null,
                deviceService, messageService, eventPublisher, properties, null, null, settingsService);

        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of(userId));
        when(deviceService.allMembersHaveDevices(anyList())).thenReturn(true);
        when(messageService.hasLegacyEncryptedMessages(conversationId)).thenReturn(false);
        when(deviceService.allMembersHaveSigningKeys(anyList())).thenReturn(false);

        assertThatThrownBy(() -> managedService.setEnabled(userId, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_V2_REQUIRED);
        verify(conversation, never()).setE2eeEnabled(anyBoolean());
        verify(conversationRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void serverManagedActivationEnablesAndExposesPolicyFields() {
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        when(settingsService.effectivePolicy()).thenReturn(new E2eeSettingsService.EffectivePolicy(
                3L, true, Boolean.TRUE, false, true, true, Boolean.TRUE, 10, null, null, null));
        E2eeConversationService managedService = new E2eeConversationService(
                conversationRepository, memberRepository, userRepository, null,
                deviceService, messageService, eventPublisher, properties, null, null, settingsService);

        Conversation conversation = directConversation(false);
        memberDirect(conversation);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of(userId));
        when(deviceService.allMembersHaveDevices(anyList())).thenReturn(true);
        when(messageService.hasLegacyEncryptedMessages(conversationId)).thenReturn(false);
        when(deviceService.allMembersHaveSigningKeys(anyList())).thenReturn(true);
        when(deviceService.activeDevicesForMembers(anyList())).thenReturn(List.of());
        User actor = mock(User.class);
        when(actor.getDisplayName()).thenReturn("An");
        when(userRepository.findById(userId)).thenReturn(Optional.of(actor));
        when(memberRepository.findMembers(conversationId)).thenReturn(List.of());

        var res = managedService.setEnabled(userId, conversationId, true);
        assertThat(res.experimentalV1ActivationAllowed()).isTrue();
        assertThat(res.requireV2()).isTrue();
        assertThat(res.settingsUiEnabled()).isTrue();
        assertThat(res.serverManagedActivation()).isTrue();
        verify(conversation).setE2eeVersion(2);
    }

    @Test
    void setEnabledLocksAllParticipantsSortedBeforeConversationRow() {
        properties.setV1ActivationEnabled(true);
        UUID low = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID high = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        Conversation conversation = directConversation(false);
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, high))
                .thenReturn(true);
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(high, low));
        when(deviceService.allMembersHaveDevices(anyList())).thenReturn(false);

        assertThatThrownBy(() -> service.setEnabled(high, conversationId, true))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.E2EE_PEER_NOT_READY);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(memberRepository, userRepository, conversationRepository);
        order.verify(memberRepository).findMemberUserIds(conversationId);
        order.verify(userRepository).lockForKeyShareSorted(List.of(low, high));
        order.verify(conversationRepository).findByIdForUpdate(conversationId);
    }
}
