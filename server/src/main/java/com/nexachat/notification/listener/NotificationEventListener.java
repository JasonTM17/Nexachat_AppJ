package com.nexachat.notification.listener;


import com.nexachat.notification.model.PushSilenceConfig;
import com.nexachat.notification.support.DeviceTokenOwners;
import com.nexachat.notification.support.NotificationQuietPolicy;
import com.nexachat.notification.service.FcmPushService;
import com.nexachat.notification.webpush.WebPushService;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.call.event.CallAcceptedEvent;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.event.CallTerminalEvent;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.event.GroupCallStateEvent;
import com.nexachat.conversation.dto.PushRecipientRow;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.presence.support.PresenceSessionState;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionPhase;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class NotificationEventListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationEventListener.class);

    private final FcmPushService fcmPushService;
    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final UserBlockRepository blockRepository;
    private final PresenceSessionState presenceState;
    private final CallRegistry callRegistry;
    private final UserRepository userRepository;
    private final UserDeviceTokenRepository tokenRepository;
    private final @Nullable WebPushService webPushService;
    private final Clock clock;
    private final long activeFocusTtlMillis;

    public NotificationEventListener(FcmPushService fcmPushService,
                                     ConversationMemberRepository memberRepository,
                                     MessageRepository messageRepository,
                                     UserBlockRepository blockRepository,
                                     PresenceSessionState presenceState,
                                     CallRegistry callRegistry,
                                     UserRepository userRepository,
                                     UserDeviceTokenRepository tokenRepository,
                                     Clock clock,
                                     long activeFocusTtlMillis) {
        this(fcmPushService, memberRepository, messageRepository, blockRepository, presenceState,
                callRegistry, userRepository, tokenRepository, null, clock, activeFocusTtlMillis);
    }

    @Autowired
    public NotificationEventListener(FcmPushService fcmPushService,
                                     ConversationMemberRepository memberRepository,
                                     MessageRepository messageRepository,
                                     UserBlockRepository blockRepository,
                                     PresenceSessionState presenceState,
                                     CallRegistry callRegistry,
                                     UserRepository userRepository,
                                     UserDeviceTokenRepository tokenRepository,
                                     @Nullable WebPushService webPushService,
                                     Clock clock,
                                     @Value("${nexachat.notification.active-focus-ttl-ms:"
                                             + "90000}") long activeFocusTtlMillis) {
        this.fcmPushService = fcmPushService;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.blockRepository = blockRepository;
        this.presenceState = presenceState;
        this.callRegistry = callRegistry;
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.webPushService = webPushService;
        this.clock = clock;
        this.activeFocusTtlMillis = activeFocusTtlMillis;
    }

    /**
     * Dispatches the {@code NEW_MESSAGE} data pointer to eligible devices.
     *
     * <p>A member who muted the conversation is skipped for ordinary messages
     * and for {@code SYSTEM} messages, unless the message mentions them or the
     * {@code SYSTEM} event is about that member (they were removed from the
     * group or their role changed), so nobody is removed or demoted silently.
     * A removed subject is no longer a member at fan-out time, so they are
     * added back to the recipient set for that one event.
     * {@link #onCallRinging} is never gated — a call must ring.
     *
     * <p>Ordinary pushes require current membership and admission at the time
     * of creation. The dispatch-time query also evaluates mute expiry.
     *
     * <p>A replay (an idempotent send retry) still broadcasts so the sender
     * reaches SENT, but it must not push again: the stored row's first send
     * already notified these devices.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMessageCreated(MessageCreatedEvent event) {
        try {
            dispatchMessageCreated(event);
        } catch (RuntimeException failure) {
            log.warn("Notification listener failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dispatchMessageCreated(MessageCreatedEvent event) {
        if (event.replay()) {
            return;
        }
        // Call lifecycle alerts are owned by CALL_INVITE / CALL_ENDED pushes;
        // suppress the ordinary NEW_MESSAGE alert for call summary SYSTEM rows.
        if ("SYSTEM".equals(event.message().type())
                && event.message().content() != null
                && event.message().content().startsWith("CALL|")) {
            return;
        }
        boolean fanOutPrecomputed = event.admittedUserIds() != null;
        // V38: a peer-suppressed send is never delivered — the only member it
        // could notify is its own sender, whom the loop below always skips.
        boolean peerSuppressed = fanOutPrecomputed
                ? event.peerSuppressedSenderId() != null
                : messageRepository.findPeerSuppressedSenderId(event.message().id()).isPresent();
        if (peerSuppressed) {
            return;
        }
        UUID conversationId = event.conversationId();
        UUID senderId = event.message().senderId();
        UUID subjectUserId = event.subjectUserId();
        Set<UUID> admittedAtCreation = fanOutPrecomputed
                ? Set.copyOf(event.admittedUserIds()) : null;
        Map<UUID, Boolean> recipients = new LinkedHashMap<>();
        for (PushRecipientRow member : memberRepository.findPushRecipients(
                conversationId, event.message().createdAt(), clock.instant())) {
            if (admittedAtCreation == null || admittedAtCreation.contains(member.userId())) {
                recipients.put(member.userId(), member.muted());
            }
        }
        // The subject still receives their own group system notice.
        if (subjectUserId != null) {
            recipients.put(subjectUserId, false);
        }
        // V38: a member who blocked the sender never gets a push for their
        // messages — in shared groups the message stays visible in history
        // but the blocker's devices stay silent.
        recipients.keySet().removeAll(new HashSet<>(
                blockRepository.findBlockerIdsBlocking(senderId, recipients.keySet())));
        Set<UUID> mentionedMemberIds = new HashSet<>();
        event.message().mentions().forEach(mention -> mentionedMemberIds.add(mention.userId()));
        boolean mentionAll = event.message().mentionAll();

        // One physical device can hold a token row per account; it must receive
        // the message once, addressed to the account signed in there.
        Set<UUID> candidates = new java.util.LinkedHashSet<>();
        Set<UUID> mentionedRecipients = new HashSet<>();
        Set<UUID> focusedRecipients = new HashSet<>();
        for (var recipient : recipients.entrySet()) {
            UUID memberId = recipient.getKey();
            if (memberId.equals(senderId)) {
                continue;
            }
            boolean mentioned = mentionAll || mentionedMemberIds.contains(memberId);
            if (recipient.getValue() && !mentioned) {
                continue;
            }
            candidates.add(memberId);
            if (mentioned) {
                mentionedRecipients.add(memberId);
            }
            if (presenceState.isActiveIn(memberId, conversationId,
                    activeFocusTtlMillis, clock.millis())) {
                focusedRecipients.add(memberId);
            }
        }
        if (candidates.isEmpty()) return;
        // Respect quiet hours and quick push mute for ordinary messages; keep
        // safety-critical group subject notices (removal / role change) deliverable.
        List<PushSilenceConfig> silenceConfigs = userRepository.findPushSilenceConfigsByIdIn(candidates);
        if (silenceConfigs != null && !silenceConfigs.isEmpty()) {
            Instant now = clock.instant();
            for (PushSilenceConfig config : silenceConfigs) {
                if (config == null || config.userId() == null) {
                    continue;
                }
                if (config.userId().equals(subjectUserId)) {
                    continue;
                }
                if (NotificationQuietPolicy.isSilenced(config, now)) {
                    candidates.remove(config.userId());
                }
            }
        }
        if (candidates.isEmpty()) return;
        ownedDevices(tokenRepository.findByUserIdIn(candidates), candidates).forEach((recipientId, tokens) -> {
            // Focus is per account. A different device or a recently killed process can
            // own that report. Android receives data only and checks visibility locally.
            List<UserDeviceToken> targets = focusedRecipients.contains(recipientId)
                    ? tokens.stream().filter(t -> t.getPlatform() == UserDeviceToken.Platform.ANDROID).toList()
                    : tokens;
            if (targets.isEmpty()) return;
            fcmPushService.sendNewMessageNotification(recipientId, targets, conversationId,
                    event.message().id(), event.message().seq(),
                    event.message().senderDisplayName(), mentionedRecipients.contains(recipientId));
        });
        if (webPushService != null && webPushService.isConfigured()) {
            Set<UUID> webTargets = new java.util.LinkedHashSet<>(candidates);
            webTargets.removeAll(focusedRecipients);
            if (!webTargets.isEmpty()) {
                String senderLabel = event.message().senderDisplayName() != null
                        && !event.message().senderDisplayName().isBlank()
                        ? event.message().senderDisplayName()
                        : "NexaChat";
                webPushService.sendToUsers(webTargets, Map.of(
                        "type", "NEW_MESSAGE",
                        "convId", conversationId.toString(),
                        "title", senderLabel,
                        "body", "New message on NexaChat",
                        "tag", "nexachat-msg-" + conversationId,
                        "url", "/social/#chat/" + conversationId));
            }
        }
    }

    // A device can have registrations for accounts outside the audience.
    // Resolve the newest owner across all accounts before filtering recipients.
    // If a registration disappeared between reads, never use the old row.
    private Map<UUID, List<UserDeviceToken>> ownedDevices(
            List<UserDeviceToken> candidates, Set<UUID> recipients) {
        Set<String> tokens = new HashSet<>();
        for (UserDeviceToken row : candidates) {
            if (row != null && row.getToken() != null && !row.getToken().isBlank()) {
                tokens.add(row.getToken());
            }
        }
        if (tokens.isEmpty()) return Map.of();
        Map<UUID, List<UserDeviceToken>> registrations = new LinkedHashMap<>();
        for (UserDeviceToken row : tokenRepository.findByTokenIn(tokens)) {
            if (row == null || row.getUser() == null || row.getUser().getId() == null
                    || !tokens.contains(row.getToken())) continue;
            registrations.computeIfAbsent(row.getUser().getId(), ignored -> new ArrayList<>()).add(row);
        }
        Map<UUID, List<UserDeviceToken>> owned = DeviceTokenOwners.byCurrentOwner(registrations);
        owned.keySet().retainAll(recipients);
        return owned;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCallRinging(CallRingingEvent event) {
        try {
            dispatchCallRinging(event);
        } catch (RuntimeException failure) {
            log.warn("Notification listener failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dispatchCallRinging(CallRingingEvent event) {
        // W2A-01: a call always rings on every device - presence never gates
        // it (a socket can look online while half-open), so the invite is
        // sent unconditionally; the client self-drops a duplicate.
        callRegistry.find(event.callId()).ifPresent(session -> {
            if (session.state() != CallState.RINGING) {
                return;
            }
            UUID calleeId = session.calleeId();
            String callerName = userRepository.findById(session.callerId())
                    .map(User::getDisplayName)
                    .orElse("Unknown Caller");

            long timestamp = session.startedAt() != null
                    ? session.startedAt().toEpochMilli()
                    : System.currentTimeMillis();

            fcmPushService.sendCallInviteNotification(
                    calleeId,
                    session.callId(),
                    session.conversationId(),
                    session.callerId(),
                    callerName,
                    session.mediaType().name(),
                    timestamp
            );
        });
    }

    /**
     * Dismisses the ringing notification on the callee's other devices when one
     * device answers (STOMP remains the authoritative signalling path).
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCallAccepted(CallAcceptedEvent event) {
        try {
            dispatchCallAccepted(event);
        } catch (RuntimeException failure) {
            log.warn("Notification listener failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dispatchCallAccepted(CallAcceptedEvent event) {
        if (event == null || event.callId() == null) {
            return;
        }
        callRegistry.find(event.callId()).ifPresent(session -> {
            long timestamp = session.answeredAt() != null
                    ? session.answeredAt().toEpochMilli() : clock.millis();
            dispatchCallEnded(session, "ACCEPTED", timestamp);
        });
    }

    /**
     * Sends the terminal push after a call ends: cancelled, rejected, timed out
     * ({@code MISSED}), failed or completed. Closed apps can therefore dismiss a
     * stale ring promptly and surface a missed-call alert without STOMP.
     * A BUSY invitation never rang on the callee, so it is not pushed again.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCallTerminal(CallTerminalEvent event) {
        try {
            dispatchCallTerminal(event);
        } catch (RuntimeException failure) {
            log.warn("Notification listener failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dispatchCallTerminal(CallTerminalEvent event) {
        if (event == null || event.callId() == null) {
            return;
        }
        callRegistry.find(event.callId()).ifPresent(session -> {
            if (session.state() != CallState.ENDED || session.endReason() == null
                    || session.endReason() == CallEndReason.BUSY) {
                return;
            }
            long timestamp = session.endedAt() != null
                    ? session.endedAt().toEpochMilli() : clock.millis();
            dispatchCallEnded(session, session.endReason().name(), timestamp);
        });
    }

    private void dispatchCallEnded(CallSession session, String reason, long timestampMs) {
        UUID calleeId = session.calleeId();
        if (calleeId == null) {
            return;
        }
        String callerName = userRepository.findById(session.callerId())
                .map(User::getDisplayName)
                .orElse("Unknown Caller");
        fcmPushService.sendCallEndedNotification(
                calleeId,
                session.callId(),
                session.conversationId(),
                session.callerId(),
                callerName,
                reason,
                session.mediaType() != null ? session.mediaType().name() : "AUDIO",
                timestampMs);
    }

    /**
     * Pointer-only social activity push. Friend-request lifecycle kinds
     * ({@code FRIEND_REQUEST}, {@code FRIEND_ACCEPTED}) are relationship-critical
     * and always dispatch to the recipient's active device tokens, even when
     * {@code socialNotifications} is off. Every other kind keeps the opt-in
     * gate. Deleted or suspended recipients and stale token registrations are
     * always skipped.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onActivityCreated(ActivityCreatedEvent event) {
        try {
            dispatchActivityCreated(event);
        } catch (RuntimeException failure) {
            log.warn("Notification listener failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dispatchActivityCreated(ActivityCreatedEvent event) {
        if (event == null || event.recipientId() == null || event.kind() == null) {
            return;
        }
        User recipient = userRepository.findById(event.recipientId()).orElse(null);
        if (recipient == null || recipient.getDeletedAt() != null || recipient.getSuspendedAt() != null) {
            return;
        }
        if (!isRelationshipCritical(event.kind()) && !recipient.isSocialNotificationsEnabled()) {
            return;
        }
        if (NotificationQuietPolicy.isSilenced(recipient, clock.instant())) {
            return;
        }
        List<UserDeviceToken> activeTokens = ownedDevices(
                tokenRepository.findByUserId(event.recipientId()), Set.of(event.recipientId()))
                .get(event.recipientId());
        String actorName = event.actorId() == null ? ""
                : userRepository.findById(event.actorId())
                        .map(User::getDisplayName)
                        .orElse("");
        if (activeTokens != null && !activeTokens.isEmpty()) {
            fcmPushService.sendSocialActivityNotification(
                    event.recipientId(),
                    activeTokens,
                    event.notificationId(),
                    event.kind().name(),
                    event.targetId(),
                    event.actorId(),
                    actorName);
        }
        if (webPushService != null && webPushService.isConfigured()) {
            String title = actorName.isBlank() ? "NexaChat" : actorName;
            webPushService.sendToUsers(Set.of(event.recipientId()), Map.of(
                    "type", "SOCIAL_ACTIVITY",
                    "kind", event.kind().name(),
                    "title", title,
                    "body", "New activity on NexaChat",
                    "tag", "nexachat-activity-" + event.notificationId(),
                    "url", "/social/"));
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onGroupCallState(GroupCallStateEvent event) {
        try {
            dispatchGroupCallState(event);
        } catch (RuntimeException failure) {
            log.warn("Notification listener failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dispatchGroupCallState(GroupCallStateEvent event) {
        if (event == null || event.conversationId() == null || (!event.started() && !event.ended())) {
            return;
        }
        Instant now = clock.instant();
        Instant occurred = event.occurredAt() != null ? event.occurredAt() : now;
        List<PushRecipientRow> members = memberRepository.findPushRecipients(
                event.conversationId(), occurred, now);
        if (members == null || members.isEmpty()) {
            return;
        }
        Set<UUID> candidates = new java.util.LinkedHashSet<>();
        for (PushRecipientRow member : members) {
            if (member == null || member.userId() == null) {
                continue;
            }
            if (event.started()) {
                if (member.userId().equals(event.actorUserId())) {
                    continue;
                }
                if (member.muted()) {
                    continue;
                }
            }
            candidates.add(member.userId());
        }
        if (event.actorUserId() != null && !candidates.isEmpty()) {
            List<UUID> blocked = blockRepository.findRelatedIdsEitherDirection(event.actorUserId(), candidates);
            if (blocked != null && !blocked.isEmpty()) {
                candidates.removeAll(new HashSet<>(blocked));
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        long timestampMs = occurred.toEpochMilli();
        ownedDevices(tokenRepository.findByUserIdIn(candidates), candidates).forEach((recipientId, tokens) -> {
            if (event.started()) {
                fcmPushService.sendGroupCallStartedNotification(
                        recipientId,
                        tokens,
                        event.conversationId(),
                        event.groupTitle(),
                        event.actorUserId(),
                        event.actorDisplayName(),
                        event.video(),
                        1,
                        timestampMs);
            } else {
                fcmPushService.sendGroupCallEndedNotification(
                        recipientId,
                        tokens,
                        event.conversationId(),
                        timestampMs);
            }
        });
    }

    private static boolean isRelationshipCritical(ActivityKind kind) {
        return kind == ActivityKind.FRIEND_REQUEST || kind == ActivityKind.FRIEND_ACCEPTED;
    }
}
