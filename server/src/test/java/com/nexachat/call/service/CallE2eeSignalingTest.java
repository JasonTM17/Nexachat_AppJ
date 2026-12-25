package com.nexachat.call.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.call.entity.CallRecord;
import com.nexachat.call.event.CallAcceptedEvent;
import com.nexachat.call.event.CallEvent;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.exception.CallException;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallSignal;
import com.nexachat.call.model.CallState;
import com.nexachat.call.repository.CallRecordRepository;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.service.CallSystemMessageWriter;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public class CallE2eeSignalingTest {

    private final UUID conversationId = UUID.randomUUID();
    private final UUID callerId = UUID.randomUUID();
    private final UUID calleeId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-05T08:00:00Z");
    private CallRecordRepository recordRepository;
    private UserRepository userRepository;
    private ConversationRepository conversationRepository;
    private ConversationMemberRepository memberRepository;
    private RateLimitService rateLimitService;
    private CallSystemMessageWriter systemMessageWriter;
    private ApplicationEventPublisher eventPublisher;
    private CallRegistry registry;
    private CallService service;
    private Conversation conversation;
    private UserBlockRepository blockRepository;

    @BeforeEach
    public void setUp() {
        registry = new CallRegistry(Clock.fixed(now, ZoneOffset.UTC), 45_000);
        recordRepository = mock(CallRecordRepository.class);
        userRepository = mock(UserRepository.class);
        conversationRepository = mock(ConversationRepository.class);
        memberRepository = mock(ConversationMemberRepository.class);
        rateLimitService = mock(RateLimitService.class);
        systemMessageWriter = mock(CallSystemMessageWriter.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        blockRepository = mock(UserBlockRepository.class);
        conversation = mock(Conversation.class);
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(conversation.getType()).thenReturn(Conversation.Type.DIRECT);
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of(callerId, calleeId));
        when(rateLimitService.tryConsume(any(), anyLong(), any())).thenReturn(
                new RateLimitService.Consumption(true, 0));
        stubActiveParticipants(callerId, calleeId);
        service = new CallService(registry, recordRepository, conversationRepository,
                memberRepository, rateLimitService, systemMessageWriter,
                userRepository, eventPublisher,
                "stun:stun.l.google.com:19302",
                "", "", "", "",
                blockRepository);
    }

    private void stubActiveParticipants(UUID firstUserId, UUID secondUserId) {
        when(userRepository.findActiveUsersByIdsForUpdate(org.mockito.ArgumentMatchers.anyList()))
                .thenAnswer(invocation -> {
                    List<UUID> orderedIds = invocation.getArgument(0);
                    return orderedIds.stream()
                            .map(userId -> userId.equals(firstUserId) || userId.equals(secondUserId)
                                    ? activeUser(userId) : null)
                            .filter(java.util.Objects::nonNull)
                            .toList();
                });
    }

    private static User activeUser(UUID userId) {
        User user = User.create("+84000000001",
                "$2a$12$abcdefghijklmnopqrstuvwxYz012345678901234567", "active");
        try {
            java.lang.reflect.Field idField = User.class.getDeclaredField("id");
            idField.setAccessible(true);
            idField.set(user, userId);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
        return user;
    }

    private static String pubKey(int seed) {
        byte[] key = new byte[65];
        key[0] = 0x04;
        for (int index = 1; index < key.length; index++) {
            key[index] = (byte) (index + seed);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
    }

    private static String pubKey(int length, int prefix, int fill) {
        byte[] key = new byte[length];
        key[0] = (byte) prefix;
        java.util.Arrays.fill(key, 1, length, (byte) fill);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
    }

    private static CallSignal invite(UUID callId, CallSignal.E2ee e2ee) {
        return new CallSignal(CallSignal.Type.INVITE, callId, null, null, null, e2ee);
    }

    private static CallSignal accept(UUID callId, CallSignal.E2ee e2ee) {
        return new CallSignal(CallSignal.Type.ACCEPT, callId, null, null, null, e2ee);
    }

    private static CallSignal.E2ee inviteOffer(String pub, Boolean required, String... modes) {
        return new CallSignal.E2ee(1, List.of(modes), null, pub, required);
    }

    private static CallSignal.E2ee acceptChoice(String pub, String mode) {
        return new CallSignal.E2ee(1, null, mode, pub, null);
    }

    private List<CallDelivery> deliveries() {
        ArgumentCaptor<CallDelivery> captured = ArgumentCaptor.forClass(CallDelivery.class);
        verify(eventPublisher, atLeast(0)).publishEvent(captured.capture());
        return captured.getAllValues();
    }

    private CallEvent delivery(UUID callId, UUID recipientId, String eventType) {
        return deliveries().stream()
                .filter(delivery -> delivery.event().callId().equals(callId)
                        && delivery.recipientId().equals(recipientId)
                        && delivery.event().eventType().equals(eventType))
                .map(CallDelivery::event)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing " + eventType + " delivery for " + recipientId));
    }

    private void assertCode(Throwable thrown, CallException.Code code) {
        assertThat(thrown).isInstanceOf(CallException.class);
        assertThat(((CallException) thrown).getCode()).isEqualTo(code);
    }

    private void assertValidationFails(CallSignal signal) {
        assertThatThrownBy(() -> service.signal(conversationId, callerId, signal))
                .as("signal %s", signal)
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
    }

    @Test
    public void inviteRelaysNormalizedE2eeOfferAndStoresIt() {
        String callerPub = pubKey(1);
        UUID callId = UUID.randomUUID();

        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, null, "web-v1", "android-v1")));

        CallSignal.E2ee expected = new CallSignal.E2ee(1,
                List.of("web-v1", "android-v1"), null, callerPub, false);
        assertThat(delivery(callId, calleeId, "CALL_INVITE").payload().e2ee()).isEqualTo(expected);
        assertThat(registry.findE2eeOffer(callId)).contains(expected);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
    }

    @Test
    public void inviteWithRequiredTrueIsRelayedAsRequired() {
        String callerPub = pubKey(2);
        UUID callId = UUID.randomUUID();

        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, true, "web-v1")));

        assertThat(delivery(callId, calleeId, "CALL_INVITE").payload().e2ee())
                .isEqualTo(new CallSignal.E2ee(1, List.of("web-v1"), null, callerPub, true));
        assertThat(registry.findE2eeOffer(callId).orElseThrow().required()).isTrue();
    }

    @Test
    public void e2eeConversationRejectsInviteWithoutE2eeAndLeavesCallUncreated() {
        when(conversation.isE2eeEnabled()).thenReturn(true);
        UUID callId = UUID.randomUUID();

        assertThatThrownBy(() -> service.signal(conversationId, callerId,
                new CallSignal(CallSignal.Type.INVITE, callId, null, null)))
                .isInstanceOf(CallException.class)
                .hasMessageContaining("End-to-end encryption is required")
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);

        assertThat(registry.find(callId)).isEmpty();
        assertThat(registry.findE2eeOffer(callId)).isEmpty();
        assertThat(registry.activeCallForUser(callerId)).isEmpty();
        assertThat(registry.activeCallForUser(calleeId)).isEmpty();
        verify(recordRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(CallRingingEvent.class));
        verify(eventPublisher, never()).publishEvent(any(CallDelivery.class));
        verify(rateLimitService, never()).tryConsume(any(), anyLong(), any());
    }

    @Test
    public void e2eeConversationForcesRequiredTrueEvenWhenCallerSendsFalse() {
        when(conversation.isE2eeEnabled()).thenReturn(true);
        String callerPub = pubKey(3);
        UUID callId = UUID.randomUUID();

        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, false, "web-v1")));

        CallEvent relayed = delivery(callId, calleeId, "CALL_INVITE");
        assertThat(relayed.e2eeEnabled()).isTrue();
        assertThat(relayed.payload().e2ee())
                .isEqualTo(new CallSignal.E2ee(1, List.of("web-v1"), null, callerPub, true));
        assertThat(registry.findE2eeOffer(callId).orElseThrow().required()).isTrue();

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, null)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
    }

    @Test
    public void acceptRelaysChosenE2eeToBothParticipants() {
        String callerPub = pubKey(4);
        String calleePub = pubKey(5);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, true, "web-v1", "android-v1")));
        Mockito.clearInvocations(eventPublisher);

        service.signal(conversationId, calleeId, accept(callId,
                acceptChoice(calleePub, "web-v1")));

        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        CallSignal.E2ee expected = new CallSignal.E2ee(1, null, "web-v1", calleePub, null);
        CallEvent toCaller = delivery(callId, callerId, "CALL_ACCEPTED");
        CallEvent toCallee = delivery(callId, calleeId, "CALL_ACCEPTED");
        assertThat(toCaller.payload().e2ee()).isEqualTo(expected);
        assertThat(toCallee.payload().e2ee()).isEqualTo(expected);
        assertThat(toCaller.payload().e2ee()).isSameAs(toCallee.payload().e2ee());
    }

    @Test
    public void acceptSupportsAndroidModeWhenOffered() {
        String callerPub = pubKey(6);
        String calleePub = pubKey(7);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, true, "android-v1")));
        Mockito.clearInvocations(eventPublisher);

        service.signal(conversationId, calleeId, accept(callId,
                acceptChoice(calleePub, "android-v1")));

        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        assertThat(delivery(callId, callerId, "CALL_ACCEPTED").payload().e2ee())
                .isEqualTo(new CallSignal.E2ee(1, null, "android-v1", calleePub, null));
    }

    @Test
    public void unrequiredOfferAllowsAcceptWithoutE2ee() {
        String callerPub = pubKey(8);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, false, "web-v1")));
        Mockito.clearInvocations(eventPublisher);

        service.signal(conversationId, calleeId, accept(callId, null));

        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        assertThat(delivery(callId, callerId, "CALL_ACCEPTED").payload().e2ee()).isNull();
        assertThat(delivery(callId, calleeId, "CALL_ACCEPTED").payload().e2ee()).isNull();
    }

    @Test
    public void requiredOfferRejectsAcceptWithoutE2eeAndKeepsCallRinging() {
        String callerPub = pubKey(9);
        String calleePub = pubKey(10);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, true, "web-v1")));
        Mockito.clearInvocations(eventPublisher, recordRepository, systemMessageWriter);

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, null)))
                .isInstanceOf(CallException.class)
                .hasMessageContaining("End-to-end encryption is required")
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);

        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        assertThat(registry.activeCallForUser(callerId).orElseThrow().callId()).isEqualTo(callId);
        assertThat(registry.activeCallForUser(calleeId).orElseThrow().callId()).isEqualTo(callId);
        assertThat(registry.findE2eeOffer(callId)).isPresent();
        verify(eventPublisher, never()).publishEvent(any(CallAcceptedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(CallDelivery.class));
        verify(recordRepository, never()).save(any());
        verify(systemMessageWriter, never()).write(any());

        // The callee can still answer correctly with the selected E2EE mode.
        service.signal(conversationId, calleeId, accept(callId,
                acceptChoice(calleePub, "web-v1")));
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        assertThat(delivery(callId, callerId, "CALL_ACCEPTED").payload().e2ee())
                .isEqualTo(new CallSignal.E2ee(1, null, "web-v1", calleePub, null));
    }

    @Test
    public void acceptRejectsModeThatWasNotOffered() {
        String callerPub = pubKey(11);
        String calleePub = pubKey(12);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, false, "web-v1")));
        Mockito.clearInvocations(eventPublisher);

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, acceptChoice(calleePub, "android-v1"))))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);

        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        verify(eventPublisher, never()).publishEvent(any(CallDelivery.class));
        verify(eventPublisher, never()).publishEvent(any(CallAcceptedEvent.class));
    }

    @Test
    public void acceptRejectsE2eeWhenInviteHadNoOffer() {
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId,
                new CallSignal(CallSignal.Type.INVITE, callId, null, null));
        assertThat(registry.findE2eeOffer(callId)).isEmpty();

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, acceptChoice(pubKey(13), "web-v1"))))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);

        // Legacy accept without e2ee still works for a call without an offer.
        service.signal(conversationId, calleeId, accept(callId, null));
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
    }

    @Test
    public void enablingConversationE2eeWhileRingingRejectsPlaintextAccept() {
        String callerPub = pubKey(14);
        String calleePub = pubKey(15);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(callerPub, false, "web-v1")));
        // E2EE is switched on (e.g. from another device) while the call rings.
        when(conversation.isE2eeEnabled()).thenReturn(true);
        Mockito.clearInvocations(eventPublisher, recordRepository, systemMessageWriter);

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, null)))
                .isInstanceOf(CallException.class)
                .hasMessageContaining("End-to-end encryption is required")
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        verify(eventPublisher, never()).publishEvent(any(CallAcceptedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(CallDelivery.class));
        verify(recordRepository, never()).save(any());

        // Answering with the offered E2EE mode still completes once the switch is on.
        service.signal(conversationId, calleeId, accept(callId,
                acceptChoice(calleePub, "web-v1")));
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        assertThat(delivery(callId, callerId, "CALL_ACCEPTED").payload().e2ee())
                .isEqualTo(new CallSignal.E2ee(1, null, "web-v1", calleePub, null));
    }

    @Test
    public void enablingConversationE2eeWhileRingingRejectsOfferlessPlaintextAccept() {
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId,
                new CallSignal(CallSignal.Type.INVITE, callId, null, null));
        assertThat(registry.findE2eeOffer(callId)).isEmpty();
        when(conversation.isE2eeEnabled()).thenReturn(true);
        Mockito.clearInvocations(eventPublisher, recordRepository, systemMessageWriter);

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, null)))
                .isInstanceOf(CallException.class)
                .hasMessageContaining("End-to-end encryption is required")
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        verify(eventPublisher, never()).publishEvent(any(CallAcceptedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(CallDelivery.class));
        verify(recordRepository, never()).save(any());
    }

    @Test
    public void busyInviteDoesNotStoreOrRelayE2eeOffer() {
        UUID thirdId = UUID.randomUUID();
        UUID thirdConversation = directConversationWith(calleeId, thirdId);
        stubActiveParticipants(callerId, calleeId, thirdId);
        UUID otherCallId = UUID.randomUUID();
        service.signal(thirdConversation, thirdId,
                new CallSignal(CallSignal.Type.INVITE, otherCallId, null, null));
        service.signal(thirdConversation, calleeId,
                new CallSignal(CallSignal.Type.ACCEPT, otherCallId, null, null));
        Mockito.clearInvocations(eventPublisher);

        UUID busyCallId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(busyCallId,
                inviteOffer(pubKey(14), true, "web-v1")));

        assertThat(registry.find(busyCallId).orElseThrow().state()).isEqualTo(CallState.ENDED);
        assertThat(registry.find(busyCallId).orElseThrow().endReason())
                .isEqualTo(com.nexachat.call.model.CallEndReason.BUSY);
        assertThat(registry.findE2eeOffer(busyCallId)).isEmpty();
        assertThat(delivery(busyCallId, callerId, "CALL_BUSY").payload().e2ee()).isNull();
    }

    @Test
    public void rejectsMalformedInviteE2eeFrames() {
        String pub = pubKey(15);
        String standardAlphabetPub = standardBase64Pub();
        String nonCanonicalLastChar = nonCanonicalVariant(pub);
        List<CallSignal.E2ee> invalid = List.of(
                new CallSignal.E2ee(null, List.of("web-v1"), null, pub, false),
                new CallSignal.E2ee(0, List.of("web-v1"), null, pub, false),
                new CallSignal.E2ee(2, List.of("web-v1"), null, pub, false),
                new CallSignal.E2ee(1, null, null, pub, false),
                new CallSignal.E2ee(1, List.of(), null, pub, false),
                new CallSignal.E2ee(1, List.of("web-v1", "android-v1", "web-v1",
                        "android-v1", "web-v1"), null, pub, false),
                new CallSignal.E2ee(1, List.of("web-v1", "web-v1"), null, pub, false),
                new CallSignal.E2ee(1, List.of("web-v99"), null, pub, false),
                new CallSignal.E2ee(1, java.util.Arrays.asList("web-v1", null), null, pub, false),
                new CallSignal.E2ee(1, List.of("web-v1"), "web-v1", pub, false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, null, false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, "", false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, pub + "=", false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, standardAlphabetPub, false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, nonCanonicalLastChar, false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, pubKey(64, 0x04, 1), false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, pubKey(66, 0x04, 1), false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, pubKey(65, 0x02, 1), false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, pubKey(65, 0x05, 1), false),
                new CallSignal.E2ee(1, List.of("web-v1"), null, "A".repeat(129), false));
        for (CallSignal.E2ee e2ee : invalid) {
            UUID callId = UUID.randomUUID();
            assertValidationFails(invite(callId, e2ee));
            assertThat(registry.find(callId)).as("call %s", e2ee).isEmpty();
            assertThat(registry.findE2eeOffer(callId)).isEmpty();
            verify(recordRepository, never()).save(any());
        }
        // Standard base64 actually contains '+' or '/' for this key.
        assertThat(standardAlphabetPub).containsAnyOf("+", "/");
    }

    @Test
    public void rejectsMalformedAcceptE2eeFrames() {
        String offerPub = pubKey(16);
        String calleePub = pubKey(17);
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(offerPub, false, "web-v1")));
        List<CallSignal.E2ee> invalid = List.of(
                new CallSignal.E2ee(null, null, "web-v1", calleePub, null),
                new CallSignal.E2ee(2, null, "web-v1", calleePub, null),
                new CallSignal.E2ee(1, null, null, calleePub, null),
                new CallSignal.E2ee(1, null, "web-v99", calleePub, null),
                new CallSignal.E2ee(1, List.of("web-v1"), "web-v1", calleePub, null),
                new CallSignal.E2ee(1, null, "web-v1", calleePub, false),
                new CallSignal.E2ee(1, null, "web-v1", calleePub, true),
                new CallSignal.E2ee(1, null, "web-v1", null, null),
                new CallSignal.E2ee(1, null, "web-v1", "AAAA", null),
                new CallSignal.E2ee(1, null, "web-v1", pubKey(65, 0x02, 1), null));
        for (CallSignal.E2ee e2ee : invalid) {
            assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                    accept(callId, e2ee)))
                    .as("ACCEPT e2ee %s", e2ee)
                    .isInstanceOf(CallException.class)
                    .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
            assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        }
        service.signal(conversationId, calleeId, accept(callId,
                acceptChoice(calleePub, "web-v1")));
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
    }

    @Test
    public void rejectsE2eeOnControlAndMediaFrames() {
        CallSignal.E2ee valid = inviteOffer(pubKey(18), false, "web-v1");
        UUID ringingId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(ringingId, null));
        Mockito.clearInvocations(eventPublisher);

        for (CallSignal.Type type : List.of(CallSignal.Type.REJECT, CallSignal.Type.CANCEL)) {
            assertThatThrownBy(() -> service.signal(conversationId,
                    type == CallSignal.Type.REJECT ? calleeId : callerId,
                    new CallSignal(type, ringingId, null, null, null, valid)))
                    .isInstanceOf(CallException.class)
                    .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
        }
        assertThat(registry.find(ringingId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        assertThat(deliveries()).isEmpty();
        service.signal(conversationId, callerId,
                new CallSignal(CallSignal.Type.CANCEL, ringingId, null, null));
        assertThat(registry.find(ringingId).orElseThrow().state()).isEqualTo(CallState.ENDED);

        UUID activeId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(activeId, null));
        service.signal(conversationId, calleeId, accept(activeId, null));
        Mockito.clearInvocations(eventPublisher);

        assertThatThrownBy(() -> service.signal(conversationId, callerId,
                new CallSignal(CallSignal.Type.SDP, activeId,
                        new CallSignal.Sdp("offer", "v=0"), null, null, valid)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                new CallSignal(CallSignal.Type.ICE, activeId, null,
                        new CallSignal.Candidate("audio", 0, "candidate:1 1 UDP 1 127.0.0.1 9 typ host"),
                        null, valid)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.signal(conversationId, callerId,
                new CallSignal(CallSignal.Type.END, activeId, null, null, null, valid)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.VALIDATION_FAILED);
        assertThat(registry.find(activeId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        assertThat(deliveries()).isEmpty();
    }

    @Test
    public void transactionRollbackReleasesSavedE2eeOffer() {
        UUID callId = UUID.randomUUID();
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        boolean completed = false;
        try {
            service.signal(conversationId, callerId, invite(callId,
                    inviteOffer(pubKey(19), true, "web-v1")));
            assertThat(registry.findE2eeOffer(callId)).isPresent();
            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            completed = true;
            assertThat(registry.findE2eeOffer(callId)).isEmpty();
            assertThat(registry.find(callId)).isEmpty();
        } finally {
            if (!completed && TransactionSynchronizationManager.isSynchronizationActive()) {
                for (TransactionSynchronization synchronization
                        : TransactionSynchronizationManager.getSynchronizations()) {
                    synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
                }
            }
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.clearSynchronization();
            }
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    public void blockedAcceptReleasesSavedE2eeOffer() {
        UUID callId = UUID.randomUUID();
        service.signal(conversationId, callerId, invite(callId,
                inviteOffer(pubKey(20), false, "web-v1")));
        when(blockRepository.existsBetweenEitherDirection(callerId, calleeId)).thenReturn(true);

        assertThatThrownBy(() -> service.signal(conversationId, calleeId,
                accept(callId, null)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.NOT_MEMBER);

        assertThat(registry.findE2eeOffer(callId)).isEmpty();
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ENDED);
    }

    @Test
    public void oldClientFramesAndEventsKeepWireCompatibility() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        UUID callId = UUID.randomUUID();
        String legacyInviteJson = "{\"type\":\"INVITE\",\"callId\":\"" + callId
                + "\",\"sdp\":{\"type\":\"offer\",\"description\":\"v=0\"},\"mediaType\":\"VIDEO\"}";

        CallSignal decodedLegacy = mapper.readValue(legacyInviteJson, CallSignal.class);
        assertThat(decodedLegacy.type()).isEqualTo(CallSignal.Type.INVITE);
        assertThat(decodedLegacy.callId()).isEqualTo(callId);
        assertThat(decodedLegacy.sdp()).isEqualTo(new CallSignal.Sdp("offer", "v=0"));
        assertThat(decodedLegacy.candidate()).isNull();
        assertThat(decodedLegacy.mediaType()).isEqualTo(CallMediaType.VIDEO);
        assertThat(decodedLegacy.e2ee()).isNull();

        String encodedLegacy = mapper.writeValueAsString(
                new CallSignal(CallSignal.Type.INVITE, callId, null, null));
        JsonNode legacyNode = mapper.readTree(encodedLegacy);
        assertThat(legacyNode.has("e2ee")).isFalse();
        assertThat(legacyNode.get("type").asText()).isEqualTo("INVITE");

        String callerPub = pubKey(21);
        CallSignal decodedOffer = mapper.readValue("{\"type\":\"INVITE\",\"callId\":\"" + callId
                + "\",\"e2ee\":{\"v\":1,\"modes\":[\"web-v1\"],\"pub\":\"" + callerPub
                + "\",\"required\":true}}", CallSignal.class);
        assertThat(decodedOffer.e2ee()).isEqualTo(
                new CallSignal.E2ee(1, List.of("web-v1"), null, callerPub, true));

        CallEvent.Payload legacyPayload = new CallEvent.Payload(
                "INVITE", callId, null, null, null, null, "AUDIO");
        JsonNode legacyPayloadNode = mapper.readTree(mapper.writeValueAsString(legacyPayload));
        assertThat(legacyPayloadNode.has("e2ee")).isFalse();
        assertThat(legacyPayloadNode.get("mediaType").asText()).isEqualTo("AUDIO");

        String calleePub = pubKey(22);
        CallEvent.Payload invitePayload = new CallEvent.Payload("INVITE", callId, null, null,
                null, null, "AUDIO",
                new CallSignal.E2ee(1, List.of("web-v1"), null, callerPub, true));
        JsonNode inviteE2ee = mapper.readTree(mapper.writeValueAsString(invitePayload)).get("e2ee");
        assertThat(inviteE2ee.size()).isEqualTo(4);
        assertThat(inviteE2ee.get("v").asInt()).isEqualTo(1);
        assertThat(inviteE2ee.get("modes").get(0).asText()).isEqualTo("web-v1");
        assertThat(inviteE2ee.get("pub").asText()).isEqualTo(callerPub);
        assertThat(inviteE2ee.get("required").asBoolean()).isTrue();
        assertThat(inviteE2ee.has("mode")).isFalse();

        CallEvent.Payload acceptPayload = new CallEvent.Payload("ACCEPT", callId, null, null,
                null, null, "AUDIO",
                new CallSignal.E2ee(1, null, "web-v1", calleePub, null));
        JsonNode acceptE2ee = mapper.readTree(mapper.writeValueAsString(acceptPayload)).get("e2ee");
        assertThat(acceptE2ee.size()).isEqualTo(3);
        assertThat(acceptE2ee.get("v").asInt()).isEqualTo(1);
        assertThat(acceptE2ee.get("mode").asText()).isEqualTo("web-v1");
        assertThat(acceptE2ee.get("pub").asText()).isEqualTo(calleePub);
        assertThat(acceptE2ee.has("modes")).isFalse();
        assertThat(acceptE2ee.has("required")).isFalse();

        String legacyEventJson = "{\"eventType\":\"CALL_INVITE\",\"callId\":\"" + callId
                + "\",\"conversationId\":\"" + conversationId + "\",\"fromUserId\":\"" + callerId
                + "\",\"serverTs\":\"2026-11-05T08:00:00Z\",\"payload\":{\"type\":\"INVITE\","
                + "\"callId\":\"" + callId + "\",\"sdp\":null,\"candidate\":null,\"reason\":null,"
                + "\"durationSeconds\":null,\"mediaType\":\"AUDIO\"},"
                + "\"e2eeEnabled\":false,\"callerDisplayName\":\"A\",\"callerAvatarUrl\":null}";
        CallEvent decodedEvent = mapper.readValue(legacyEventJson, CallEvent.class);
        assertThat(decodedEvent.payload().e2ee()).isNull();
        assertThat(decodedEvent.payload().mediaType()).isEqualTo("AUDIO");
    }

    private static String standardBase64Pub() {
        byte[] key = new byte[65];
        key[0] = 0x04;
        key[1] = (byte) 0xFF;
        key[2] = (byte) 0x80;
        return Base64.getEncoder().withoutPadding().encodeToString(key);
    }

    private static String nonCanonicalVariant(String pub) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        char last = pub.charAt(pub.length() - 1);
        char variant = alphabet.charAt(alphabet.indexOf(last) | 1);
        assertThat(variant).isNotEqualTo(last);
        return pub.substring(0, pub.length() - 1) + variant;
    }

    private void stubActiveParticipants(UUID... activeIds) {
        List<UUID> active = List.of(activeIds);
        when(userRepository.findActiveUsersByIdsForUpdate(org.mockito.ArgumentMatchers.anyList()))
                .thenAnswer(invocation -> {
                    List<UUID> requested = invocation.getArgument(0);
                    return requested.stream().filter(active::contains)
                            .map(CallE2eeSignalingTest::activeUser).toList();
                });
    }

    private UUID directConversationWith(UUID first, UUID second) {
        UUID otherConversationId = UUID.randomUUID();
        Conversation other = mock(Conversation.class);
        when(conversationRepository.findById(otherConversationId)).thenReturn(Optional.of(other));
        when(other.getType()).thenReturn(Conversation.Type.DIRECT);
        when(memberRepository.findMemberUserIds(otherConversationId)).thenReturn(List.of(first, second));
        return otherConversationId;
    }
}
