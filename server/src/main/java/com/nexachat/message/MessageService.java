package com.nexachat.message;

import com.nexachat.attachment.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMember;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.conversation.ConversationUpdatedEvent;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.conversation.dto.MemberFlagsRow;
import com.nexachat.e2ee.E2eeDeviceService;
import com.nexachat.e2ee.E2eeEnvelopes;
import com.nexachat.e2ee.dto.E2eeDeviceView;
import com.nexachat.e2ee.dto.E2eeEnvelopeRequest;
import com.nexachat.message.dto.AttachmentResponse;
import com.nexachat.message.dto.EditMessageRequest;
import com.nexachat.message.dto.MessageDeletionChange;
import com.nexachat.message.dto.MessagePageResponse;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.MessageDeletedPayload;
import com.nexachat.message.dto.MessageMentionRequest;
import com.nexachat.message.dto.MessageMentionResponse;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.MessageSearchProjection;
import com.nexachat.message.dto.PinUpdatedPayload;
import com.nexachat.message.dto.ReactionEventId;
import com.nexachat.message.dto.ReactionRow;
import com.nexachat.message.dto.ReactionSlice;
import com.nexachat.message.dto.ReactionUpdatedPayload;
import com.nexachat.message.dto.ReactionView;
import com.nexachat.message.dto.ReadRequest;
import com.nexachat.message.dto.ReplyRefResponse;
import com.nexachat.message.dto.MessageE2eeRow;
import com.nexachat.message.dto.ReplyRefRow;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.message.dto.SyncRequest;
import com.nexachat.message.dto.SyncResponse;
import com.nexachat.message.dto.SyncFence;
import com.nexachat.streak.StreakService;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Message use cases — the single enforcement point for send authZ,
 * idempotency, cursor history, and the read watermark (plan §10.2 note: WS and
 * the REST fallback both come through here, logic is never duplicated).
 *
 * <p><b>Legacy ordering</b>: {@code messages.seq} remains a GLOBAL
 * {@code BIGSERIAL}, assigned by the DB at INSERT. V2 completion uses the
 * separate per-conversation change revision allocated under C's row lock;
 * legacy history and inbox pointers continue to use {@code seq}.
 * {@code conversations.last_message_*} is a denormalized pointer updated in
 * the same tx, never the seq source.
 *
 * <p><b>Idempotency</b>: a transaction-scoped key lock and the unique
 * constraint serialize retries before revision allocation. A dedup hit
 * re-reads and re-broadcasts the existing row so the sender still gets SENT.
 *
 * <p><b>Broadcast</b>: nothing is pushed inside the transaction — a Spring
 * event is published and {@link MessageBroadcastListener} fans out
 * AFTER_COMMIT (persist-before-broadcast, plan §11.3.1).
 */
@Service
public class MessageService {

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);

    /** Client-facing page-size ceiling for history reads. */
    static final int MAX_PAGE_LIMIT = 100;
    static final int DEFAULT_PAGE_LIMIT = 30;

    /** Legacy {@code POST /sync} per-conversation row ceiling (new/edited/deleted paths). */
    public static final int SYNC_LIMIT_PER_CONV_MAX = 100;
    public static final int SYNC_LIMIT_PER_CONV_DEFAULT = 50;
    /** V2 negotiated change feed page ceiling (matches the shipped Android decoder). */
    public static final int SYNC_V2_CHANGE_PAGE_MAX = 200;

    /** Cap on {@code attachmentIds} per send (phase-09) — bounds the bind work per message. */
    static final int MAX_ATTACHMENTS_PER_MESSAGE = 10;
    static final int MAX_CONTENT_LENGTH = 10_000;
    /**
     * E2EE wire ceiling for a maximal plaintext: {@code e2ee1:} +
     * base64url(ephemeralPublic32 || nonce12 || AES-GCM(plaintext + tag16)).
     * A 10,000-char Java string can be at most 30,000 UTF-8 bytes (3 bytes per
     * UTF-16 code unit). The longest unpadded wire is 40,086 characters
     * for v1 or 40,236 for v2 with its additional 112-byte signature block.
     */
    static final int MAX_E2EE_CONTENT_LENGTH = 41_000;

    private final MessageRepository messageRepository;
    private final MessageMentionRepository mentionRepository;
    private final MessageAttachmentRepository attachmentRepository;
    private final MessageReactionRepository reactionRepository;
    private final ReactionEventRepository reactionEventRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final PinnedMessageRepository pinnedMessageRepository;
    private final StorageService storageService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final SyncProperties syncProperties;
    private final MessageRecallProperties recallProperties;
    private final org.springframework.beans.factory.ObjectProvider<E2eeDeviceService> e2eeDeviceService;
    /** Optional: absent in database-less test profiles and legacy unit-test wiring. */
    private StreakService streakService;

    @Autowired
    public MessageService(MessageRepository messageRepository,
                          MessageMentionRepository mentionRepository,
                          MessageAttachmentRepository attachmentRepository,
                          MessageReactionRepository reactionRepository,
                          ReactionEventRepository reactionEventRepository,
                          ConversationRepository conversationRepository,
                          ConversationMemberRepository memberRepository,
                          UserRepository userRepository,
                          PinnedMessageRepository pinnedMessageRepository,
                          StorageService storageService,
                          ApplicationEventPublisher eventPublisher,
                          SyncProperties syncProperties,
                          MessageRecallProperties recallProperties,
                          org.springframework.beans.factory.ObjectProvider<E2eeDeviceService> e2eeDeviceService,
                          UserBlockRepository blockRepository) {
        this(messageRepository, mentionRepository, attachmentRepository, reactionRepository, reactionEventRepository,
                conversationRepository, memberRepository, pinnedMessageRepository, storageService,
                eventPublisher, syncProperties, Clock.systemUTC(), recallProperties, userRepository,
                e2eeDeviceService, blockRepository);
    }

    /** Compatibility constructor for isolated service tests that do not exercise mentions. */
    public MessageService(MessageRepository messageRepository,
                          MessageAttachmentRepository attachmentRepository,
                          MessageReactionRepository reactionRepository,
                          ReactionEventRepository reactionEventRepository,
                          ConversationRepository conversationRepository,
                          ConversationMemberRepository memberRepository,
                          PinnedMessageRepository pinnedMessageRepository,
                          StorageService storageService,
                          ApplicationEventPublisher eventPublisher,
                          SyncProperties syncProperties) {
        this(messageRepository, null, attachmentRepository, reactionRepository, reactionEventRepository,
                conversationRepository, memberRepository, pinnedMessageRepository, storageService,
                eventPublisher, syncProperties, Clock.systemUTC(), new MessageRecallProperties());
    }

    MessageService(MessageRepository messageRepository,
                   MessageAttachmentRepository attachmentRepository,
                   MessageReactionRepository reactionRepository,
                   ReactionEventRepository reactionEventRepository,
                   ConversationRepository conversationRepository,
                   ConversationMemberRepository memberRepository,
                   PinnedMessageRepository pinnedMessageRepository,
                   StorageService storageService,
                   ApplicationEventPublisher eventPublisher,
                   SyncProperties syncProperties,
                   Clock clock) {
        this(messageRepository, null, attachmentRepository, reactionRepository, reactionEventRepository,
                conversationRepository, memberRepository, pinnedMessageRepository, storageService,
                eventPublisher, syncProperties, clock, new MessageRecallProperties());
    }

    MessageService(MessageRepository messageRepository,
                   MessageMentionRepository mentionRepository,
                   MessageAttachmentRepository attachmentRepository,
                   MessageReactionRepository reactionRepository,
                   ReactionEventRepository reactionEventRepository,
                   ConversationRepository conversationRepository,
                   ConversationMemberRepository memberRepository,
                   PinnedMessageRepository pinnedMessageRepository,
                   StorageService storageService,
                   ApplicationEventPublisher eventPublisher,
                   SyncProperties syncProperties,
                   Clock clock) {
        this(messageRepository, mentionRepository, attachmentRepository, reactionRepository, reactionEventRepository,
                conversationRepository, memberRepository, pinnedMessageRepository, storageService,
                eventPublisher, syncProperties, clock, new MessageRecallProperties());
    }

    MessageService(MessageRepository messageRepository,
                   MessageMentionRepository mentionRepository,
                   MessageAttachmentRepository attachmentRepository,
                   MessageReactionRepository reactionRepository,
                   ReactionEventRepository reactionEventRepository,
                   ConversationRepository conversationRepository,
                   ConversationMemberRepository memberRepository,
                   PinnedMessageRepository pinnedMessageRepository,
                   StorageService storageService,
                   ApplicationEventPublisher eventPublisher,
                   SyncProperties syncProperties,
                   Clock clock,
                   MessageRecallProperties recallProperties) {
        this(messageRepository, mentionRepository, attachmentRepository, reactionRepository,
                reactionEventRepository, conversationRepository, memberRepository, pinnedMessageRepository,
                storageService, eventPublisher, syncProperties, clock, recallProperties, null, null);
    }

    MessageService(MessageRepository messageRepository,
                   MessageMentionRepository mentionRepository,
                   MessageAttachmentRepository attachmentRepository,
                   MessageReactionRepository reactionRepository,
                   ReactionEventRepository reactionEventRepository,
                   ConversationRepository conversationRepository,
                   ConversationMemberRepository memberRepository,
                   PinnedMessageRepository pinnedMessageRepository,
                   StorageService storageService,
                   ApplicationEventPublisher eventPublisher,
                   SyncProperties syncProperties,
                   Clock clock,
                   MessageRecallProperties recallProperties,
                   UserRepository userRepository,
                   org.springframework.beans.factory.ObjectProvider<E2eeDeviceService> e2eeDeviceService) {
        this(messageRepository, mentionRepository, attachmentRepository, reactionRepository,
                reactionEventRepository, conversationRepository, memberRepository,
                pinnedMessageRepository, storageService, eventPublisher, syncProperties, clock,
                recallProperties, userRepository, e2eeDeviceService, null);
    }

    MessageService(MessageRepository messageRepository,
                   MessageMentionRepository mentionRepository,
                   MessageAttachmentRepository attachmentRepository,
                   MessageReactionRepository reactionRepository,
                   ReactionEventRepository reactionEventRepository,
                   ConversationRepository conversationRepository,
                   ConversationMemberRepository memberRepository,
                   PinnedMessageRepository pinnedMessageRepository,
                   StorageService storageService,
                   ApplicationEventPublisher eventPublisher,
                   SyncProperties syncProperties,
                   Clock clock,
                   MessageRecallProperties recallProperties,
                   UserRepository userRepository,
                   org.springframework.beans.factory.ObjectProvider<E2eeDeviceService> e2eeDeviceService,
                   UserBlockRepository blockRepository) {
        this.e2eeDeviceService = e2eeDeviceService;
        this.messageRepository = messageRepository;
        this.mentionRepository = mentionRepository;
        this.attachmentRepository = attachmentRepository;
        this.reactionRepository = reactionRepository;
        this.reactionEventRepository = reactionEventRepository;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.pinnedMessageRepository = pinnedMessageRepository;
        this.storageService = storageService;
        this.eventPublisher = eventPublisher;
        this.syncProperties = syncProperties;
        this.clock = clock;
        this.recallProperties = recallProperties;
        this.blockRepository = blockRepository;
    }

    @Autowired(required = false)
    void setStreakService(StreakService streakService) {
        this.streakService = streakService;
    }

    /** Result of {@link #send}: the stored message plus whether this call created it. */
    public record SendResult(MessageResponse message, boolean created) {
    }

    /**
     * Sends a message into {@code conversationId} on behalf of {@code senderId}.
     *
     * <p>Retry semantics: the same {@code clientMessageId} re-sent to the same
     * conversation returns (and re-broadcasts) the already-stored row; receivers
     * deduplicate by message id client-side. Reusing the key for a DIFFERENT
     * conversation is a client-contract violation →
     * {@code VALIDATION_FAILED}.
     *
     * @throws ApiException {@code NOT_MEMBER}, {@code VALIDATION_FAILED},
     *                      {@code MESSAGE_NOT_FOUND} (reply target),
     *                      {@code FILE_NOT_FOUND} (attachment id)
     */
    @Transactional
    public SendResult send(UUID senderId, UUID conversationId, SendMessageRequest request) {
        return sendInTransaction(senderId, conversationId, request, null);
    }

    /** Rechecks a caller's time-sensitive admission at the message write boundary. */
    @Transactional(propagation = Propagation.MANDATORY)
    public SendResult sendWithAdmission(UUID senderId, UUID conversationId, SendMessageRequest request,
                                        Runnable checkAdmission) {
        return sendInTransaction(senderId, conversationId, request, checkAdmission);
    }

    private SendResult sendInTransaction(UUID senderId, UUID conversationId, SendMessageRequest request,
                                         Runnable checkAdmission) {
        requireMember(conversationId, senderId);
        // Belt-and-braces: the JWT filter and the STOMP fence already reject a
        // suspended account, but send is a state-changing path and must not
        // depend on every caller honoring the same check.
        if (userRepository != null) {
            userRepository.findAuthValidityById(senderId)
                    .filter(com.nexachat.user.UserAuthValidity::suspended)
                    .ifPresent(suspended -> {
                        throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
                    });
        }
        validatePayload(request);

        Message.Type type = parseType(request.type());
        List<UUID> attachmentIds = distinctIds(request.attachmentIds());
        validateAttachmentContract(type, attachmentIds);
        List<MessageAttachment> lockedAttachments = lockAttachments(attachmentIds);
        String content = normalizedContent(type, request.content(),
                isEncryptedScheme(request.encryption()) ? MAX_E2EE_CONTENT_LENGTH : MAX_CONTENT_LENGTH);

        // Parent lock order is user -> conversation -> message. Attachment
        // claim locks above are part of the existing single-use upload path.
        // An encrypted send widens the "user" parent to EVERY member row: the
        // device roster is serialized on the owner rows — registration takes
        // FOR NO KEY UPDATE there for its whole transaction — so the member
        // set is locked in UUID order before the conversation, never after
        // (a reverse-direction sender's KEY SHARE would otherwise complete a
        // lock cycle). The sender is a member, so this subsumes
        // lockUserParent. E2EE v1 only exists on DIRECT conversations, whose
        // membership is immutable, so the member list read here is the same
        // roster validateE2eeSend checks later; an encrypted request into a
        // GROUP keeps the single-sender lock because validation rejects it
        // anyway — widening to hundreds of member rows would only block
        // unrelated writers for the transaction's duration.
        if ((request.encryption() != null || request.e2eeEnvelopes() != null)
                && isDirectConversation(conversationId)) {
            lockMemberDeviceOwners(conversationId);
        } else {
            lockUserParent(senderId);
        }
        messageRepository.lockIdempotencyKey(senderId, request.clientMessageId());
        Conversation conversation = lockConversationForWrite(conversationId);
        // TOCTOU recheck: the requireMember above ran before any lock, so a
        // concurrent kick/leave (GroupService.removeMember/leave both take this
        // same conversation FOR UPDATE before deleting the member row) can
        // commit membership revocation between that pre-check and this point.
        // Only this call, made while the conversation write lock is held, is
        // the authoritative membership boundary for the insert below — every
        // group membership mutation serializes on this row, so nothing can
        // revoke membership again until this transaction releases the lock.
        // The pre-lock check stays as a pure fast-fail: it keeps non-members
        // off the user/idempotency/conversation locks and preserves the
        // NOT_MEMBER-before-CONVERSATION_NOT_FOUND error contract.
        requireMember(conversationId, senderId);
        if (checkAdmission != null) {
            checkAdmission.run();
        }
        var retryAfterConversationLock = messageRepository.findRowBySenderAndClientMessageId(
                senderId, request.clientMessageId());
        if (retryAfterConversationLock.isPresent()) {
            return replayExisting(conversationId, retryAfterConversationLock.get());
        }

        // V38 block policy (resolved once, after the dedup replay so retries of
        // a pre-block send still honour the idempotency contract):
        //  - caller blocked the peer ⇒ typed BLOCKED refusal: the caller
        //    created the block, so telling them leaks nothing and the client
        //    can offer "unblock to reply".
        //  - peer blocked the caller ⇒ the row is stored peer_suppressed:
        //    accepted (the blocked sender's request looks exactly like any
        //    successful send — no block signal) yet never delivered. The flag
        //    is durable: every read model hides the row from anyone but the
        //    sender, and unblocking later does NOT retro-deliver it.
        DirectBlockState blockState = resolveDirectBlockState(conversation, senderId);
        if (blockState.callerBlockedPeer()) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        boolean peerSuppressed = blockState.peerBlockedCaller();

        E2eePayload e2ee = validateE2eeSend(conversation, type, request);
        validateAttachmentsReady(senderId, type, attachmentIds, lockedAttachments);
        MentionState mentionState = validateMentions(conversationId, senderId, type, content,
                request.mentions(), Boolean.TRUE.equals(request.mentionAll()), List.of());
        UUID replyToId = resolveReplyTo(conversationId, senderId, request.replyToId());
        allocateChangeVersion(conversationId);

        int inserted = e2ee != null
                ? messageRepository.insertEncryptedIgnoringDuplicateKey(
                        conversationId, senderId, request.clientMessageId(), type.name(), content,
                        replyToId, e2ee.encryption(), e2ee.envelopesJson(), peerSuppressed)
                : mentionState.mentionAll()
                ? messageRepository.insertIgnoringDuplicateKeyWithMentionAll(
                        conversationId, senderId, request.clientMessageId(), type.name(), content,
                        replyToId, true, peerSuppressed)
                : messageRepository.insertIgnoringDuplicateKey(
                        conversationId, senderId, request.clientMessageId(), type.name(), content,
                        replyToId, peerSuppressed);
        boolean created = inserted == 1;

        // The row is guaranteed to exist now: ours if inserted, the winner's if deduped.
        MessageRow row = messageRepository
                .findRowBySenderAndClientMessageId(senderId, request.clientMessageId())
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.INTERNAL_ERROR, "Message insert/read-back inconsistency"));

        if (!created && !conversationId.equals(row.conversationId())) {
            // The idempotency key already stored a message in ANOTHER
            // conversation — a client bug, not a retry.
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "clientMessageId already used in a different conversation");
        }

        if (created) {
            if (!mentionState.mentions().isEmpty()) {
                requireMentionRepository().replace(row.id(), conversationId, mentionState.mentions());
            }
            // last_message_* is ONE shared pointer for every member — pointing
            // it at a suppressed row would leak the blocked sender's content
            // into the blocker's inbox preview. Never advance it for
            // suppressed sends (the sender's own preview simply lags one
            // message, which a blocked sender cannot distinguish from an
            // ordinary out-of-order update).
            if (!peerSuppressed) {
                conversationRepository.advanceLastMessage(conversationId, row.id(), row.seq());
            }
            // You have trivially "read" what you sent — keep your own unread at 0.
            memberRepository.advanceReadWatermark(conversationId, senderId, row.seq());
            bindAttachments(row.id(), lockedAttachments);
            // A suppressed (blocked) send never counts toward a streak: the peer
            // never receives it, so it cannot be half of "both of us wrote today".
            if (!peerSuppressed && streakService != null && type != Message.Type.SYSTEM) {
                streakService.recordMessageSent(conversationId,
                        conversation.getType() == Conversation.Type.DIRECT
                                ? conversation.getDirectKey() : null,
                        senderId, row.createdAt());
            }
            log.info("Message {} (seq={}) stored in {} by {}", row.id(), row.seq(), conversationId, senderId);
        }

        MessageResponse broadcast = toBroadcastResponse(row);
        // Broadcast on dedup too: the re-sent frame is how a retrying sender
        // gets its SENT signal; receivers deduplicate by message id. The replay
        // flag keeps push fan-out to the one dispatch the stored row already had.
        //
        // Fan-out snapshot (attached only to rows this transaction created):
        // the listeners used to re-read the admitted-member list and the
        // peer-suppression flag after commit. The conversation lock is held
        // from lockConversationForWrite to commit and every group membership
        // mutation serializes on the same row, so the in-transaction member
        // snapshot equals the post-commit re-read (a member added later has
        // joinedAt > createdAt and the same predicate would exclude them);
        // peerSuppressed below is the write-once flag this transaction just
        // stored on the row. On a lost insert race (`!created`) the surviving
        // row was written by the winner — its flag and its admitted list are
        // not this transaction's to claim, so no snapshot travels and the
        // listeners keep their post-commit queries.
        List<UUID> admittedUserIds = created
                ? memberRepository.findAdmittedUserIds(conversationId, row.createdAt()) : null;
        eventPublisher.publishEvent(new MessageCreatedEvent(
                conversationId, broadcast, null, !created, admittedUserIds,
                created && peerSuppressed ? senderId : null));
        return new SendResult(scopeReplyPreviewToViewer(broadcast, row.senderId()), created);
    }

    /** Whether the conversation still holds legacy E2EE_V1 rows (unsignable). */
    @Transactional(readOnly = true)
    public boolean hasLegacyEncryptedMessages(UUID conversationId) {
        return messageRepository.existsByConversation_IdAndEncryption(
                conversationId, "E2EE_V1");
    }

    private static boolean isEncryptedScheme(String scheme) {
        return "E2EE_V1".equals(scheme) || "E2EE_V2".equals(scheme);
    }

    /**
     * E2EE send contract (v1/v2). Returns the scheme and serialized envelope
     * array for the insert when the request is encrypted, {@code null} for a
     * plaintext send. A v2 conversation only accepts E2EE_V2 (`e2ee2:` wire);
     * v1 keeps E2EE_V1 (`e2ee1:`).
     * Validation order follows the API contract: bad scheme → encryption on a
     * non-E2EE chat → E2EE-chat constraints (TEXT only, scheme required,
     * ciphertext prefix, no mentions, envelope device set must equal the
     * active devices of every member — including the sender's own, which the
     * client wraps a content key for).
     */
    private E2eePayload validateE2eeSend(Conversation conversation, Message.Type type,
                                    SendMessageRequest request) {
        if (request.encryption() != null && !isEncryptedScheme(request.encryption())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "encryption must be E2EE_V1 or E2EE_V2 when present");
        }
        if (!conversation.isE2eeEnabled()) {
            if (request.encryption() != null) {
                throw ApiException.of(ApiErrorCode.E2EE_NOT_ENABLED,
                        "End-to-end encryption is not enabled for this conversation");
            }
            if (request.e2eeEnvelopes() != null && !request.e2eeEnvelopes().isEmpty()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "e2eeEnvelopes require encryption");
            }
            return null;
        }
        if (type != Message.Type.TEXT) {
            throw ApiException.of(ApiErrorCode.E2EE_MEDIA_UNSUPPORTED,
                    "Encrypted conversations only accept TEXT messages");
        }
        if (request.encryption() == null) {
            throw ApiException.of(ApiErrorCode.E2EE_REQUIRED,
                    "This conversation requires end-to-end encrypted messages");
        }
        final String expectedScheme =
                conversation.getE2eeVersion() == 2 ? "E2EE_V2" : "E2EE_V1";
        final String expectedPrefix = "E2EE_V2".equals(expectedScheme) ? "e2ee2:" : "e2ee1:";
        if (!expectedScheme.equals(request.encryption())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "encryption must be " + expectedScheme + " for this conversation");
        }
        if (request.content() == null || !request.content().startsWith(expectedPrefix)
                || request.content().length() > MAX_E2EE_CONTENT_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Encrypted content must carry the " + expectedPrefix + " envelope prefix");
        }
        if ((request.mentions() != null && !request.mentions().isEmpty())
                || Boolean.TRUE.equals(request.mentionAll())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Encrypted messages do not support mentions");
        }
        List<E2eeEnvelopeRequest> envelopes = request.e2eeEnvelopes() == null
                ? List.of() : request.e2eeEnvelopes();
        if (envelopes.isEmpty() || envelopes.size() > 20) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "e2eeEnvelopes must contain 1 to 20 entries");
        }
        Set<UUID> deviceIds = new HashSet<>();
        for (E2eeEnvelopeRequest envelope : envelopes) {
            if (envelope == null || envelope.deviceId() == null
                    || !deviceIds.add(envelope.deviceId())
                    || envelope.wrappedKey() == null
                    || envelope.wrappedKey().isBlank()
                    || envelope.wrappedKey().length() > 128
                    || !envelope.wrappedKey().matches("^[A-Za-z0-9_-]+$")) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Each envelope needs a unique deviceId and a base64url wrappedKey <= 128 chars");
            }
        }
        List<UUID> memberIds = memberRepository.findMemberUserIds(conversation.getId());
        var devices = e2eeDeviceService.getObject();
        // A member with zero active devices cannot be covered by any envelope;
        // accepting the send would store a message that member can never
        // decrypt. Read readiness and the required device set from the SAME
        // active-device snapshot so the two can never disagree.
        List<E2eeDeviceView> activeDevices =
                devices.activeDevicesForMembers(memberIds);
        Set<UUID> membersWithDevices = new HashSet<>();
        Set<UUID> required = new HashSet<>();
        for (E2eeDeviceView device : activeDevices) {
            membersWithDevices.add(device.userId());
            required.add(device.deviceId());
        }
        if (!membersWithDevices.containsAll(memberIds)) {
            throw ApiException.of(ApiErrorCode.E2EE_PEER_NOT_READY,
                    "Every member needs at least one active E2EE device before sending");
        }
        // The wire set must equal the whole active device set of the members —
        // a missing device (e.g. enrolled after the sender's directory
        // snapshot) could never unwrap, and an extra one is rejected the same
        // way so the client cannot distinguish them. The member owner rows
        // were locked FOR NO KEY UPDATE before the conversation row, so this
        // snapshot cannot interleave with an in-flight enrollment. A v2 chat
        // additionally requires every active device to carry a signing key.
        if (!required.equals(deviceIds)
                || (conversation.getE2eeVersion() == 2 && !devices.allMembersHaveSigningKeys(memberIds))) {
            throw ApiException.of(ApiErrorCode.E2EE_STALE_DEVICES,
                    "e2eeEnvelopes must cover exactly the active devices of all members");
        }
        return new E2eePayload(expectedScheme, E2eeEnvelopes.toJson(envelopes));
    }

    /** Validated encrypted send: scheme to persist and the envelope JSON. */
    private record E2eePayload(String encryption, String envelopesJson) {
    }

    private SendResult replayExisting(UUID conversationId, MessageRow row) {
        if (!conversationId.equals(row.conversationId())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "clientMessageId already used in a different conversation");
        }
        MessageResponse broadcast = toBroadcastResponse(row);
        // No fan-out snapshot on replays: the stored row's suppression flag
        // and admission snapshot belong to the transaction that created it,
        // so the listeners keep their post-commit queries for this path.
        eventPublisher.publishEvent(new MessageCreatedEvent(conversationId, broadcast, null, true));
        return new SendResult(scopeReplyPreviewToViewer(broadcast, row.senderId()), false);
    }

    /**
     * Cursor history (plan §10.3): newest-first page strictly older than
     * {@code beforeSeq}. The client reverses for display.
     */
    @Transactional(readOnly = true)
    public MessagePageResponse getHistory(UUID userId, UUID conversationId,
                                          Long beforeSeq, Long afterSeq, Integer limit) {
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        requireMember(conversationId, userId);
        if (beforeSeq != null && afterSeq != null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "beforeSeq and afterSeq are mutually exclusive");
        }

        int pageSize = normalizeLimit(limit);
        List<MessageRow> rows = afterSeq != null
                ? messageRepository.findSyncRowsAfter(
                        userId, conversationId, afterSeq, PageRequest.of(0, pageSize + 1))
                : messageRepository.findPageRows(
                        userId, conversationId, beforeSeq, PageRequest.of(0, pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        List<MessageRow> page = hasMore ? rows.subList(0, pageSize) : rows;

        List<MessageResponse> items = hydrateResponses(page, userId, true);
        Long nextBeforeSeq = (afterSeq != null || items.isEmpty())
                ? null : items.get(items.size() - 1).seq();
        return new MessagePageResponse(items, nextBeforeSeq, hasMore);
    }

    @Transactional
    public MessageResponse edit(UUID userId, UUID conversationId, UUID messageId, String content) {
        return edit(userId, conversationId, messageId, new EditMessageRequest(content));
    }

    @Transactional
    public MessageResponse edit(UUID userId, UUID conversationId, UUID messageId,
                                EditMessageRequest request) {
        Conversation conversation = lockConversationForMemberWrite(conversationId, userId);
        Message message = messageRepository.findByIdForUpdate(messageId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        requireMessageConversation(message, conversationId);
        requireAdmittedAtMessage(conversationId, userId, message);
        requireMessageAuthor(message, userId);
        DirectBlockState blockState = resolveDirectBlockState(conversation, userId);
        if (blockState.callerBlockedPeer()) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        if (blockState.peerBlockedCaller() && !message.isPeerSuppressed()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Cannot edit message in this conversation");
        }
        if (message.getDeletedAt() != null || isExpired(message)) {
            throw ApiException.of(ApiErrorCode.MESSAGE_DELETED, "Message was deleted");
        }
        if (message.getType() != Message.Type.TEXT) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Only TEXT messages can be edited");
        }
        if (message.getEncryption() != null) {
            throw ApiException.of(ApiErrorCode.E2EE_EDIT_UNSUPPORTED,
                    "Encrypted messages cannot be edited");
        }
        if (request == null || request.content() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "content is required");
        }
        String normalized = request.content().strip();
        if (normalized.isEmpty() || normalized.length() > MAX_CONTENT_LENGTH
                || normalized.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "content must contain 1 to " + MAX_CONTENT_LENGTH + " characters");
        }

        boolean contentChanged = !normalized.equals(message.getContent());
        List<MessageMentionResponse> existingMentions = mentionRepository == null
                ? List.of() : mentionRepository.findByMessageId(messageId);
        boolean mentionsProvided = request.mentions() != null;
        if (contentChanged && !mentionsProvided && !existingMentions.isEmpty()) {
            // Stored mention offsets point into the OLD text. When content
            // moves, keep them only if every stored mention targets a member
            // who has since left (those are stripped by validateMentions, not
            // carried forward); otherwise the client must resend the ranges.
            Set<UUID> currentMemberIds =
                    new HashSet<>(memberRepository.findMemberUserIds(conversationId));
            boolean hasCurrentMemberMention = existingMentions.stream()
                    .anyMatch(mention -> currentMemberIds.contains(mention.userId()));
            if (hasCurrentMemberMention) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "mentions must be resent when editing content with member mentions");
            }
        }
        List<MessageMentionRequest> requestedMentions = mentionsProvided
                ? request.mentions()
                : existingMentions.stream()
                        .map(mention -> new MessageMentionRequest(
                                mention.userId(), mention.offset(), mention.length()))
                        .toList();
        boolean mentionAll = request.mentionAll() == null
                ? message.isMentionAll() : request.mentionAll();
        MentionState mentionState = validateMentions(conversationId, userId, message.getType(),
                normalized, requestedMentions, mentionAll, existingMentions);
        boolean mentionsChanged = !mentionState.mentions().equals(existingMentions)
                || mentionState.mentionAll() != message.isMentionAll();

        MessageRow row;
        if (!contentChanged && !mentionsChanged) {
            row = messageRepository.findRowById(messageId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
            return toResponse(row, userId);
        }

        java.time.Instant editedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (message.getEditedAt() != null && !editedAt.isAfter(message.getEditedAt())) {
            editedAt = message.getEditedAt().plus(1, ChronoUnit.MICROS);
        }
        message.setChangeVersion(allocateChangeVersion(conversationId));
        if (contentChanged) {
            message.editContent(normalized, editedAt);
        } else {
            message.editContent(message.getContent(), editedAt);
        }
        message.setMentionAll(mentionState.mentionAll());
        if (mentionsChanged) {
            requireMentionRepository().replace(messageId, conversationId, mentionState.mentions());
        }
        row = messageRepository.findRowById(messageId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        MessageResponse broadcast = toBroadcastResponse(row);
        eventPublisher.publishEvent(new MessageUpdatedEvent(conversationId, broadcast));
        if (isLastMessage(conversationId, messageId)) {
            publishLastMessageChanged(conversationId, "MESSAGE_EDITED");
        }
        return scopeReplyPreviewToViewer(broadcast, userId);
    }

    @Transactional
    public void delete(UUID userId, UUID conversationId, UUID messageId) {
        Conversation conversation = lockConversationForMemberWrite(conversationId, userId);
        Message message = messageRepository.findByIdForUpdate(messageId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        requireMessageConversation(message, conversationId);
        requireAdmittedAtMessage(conversationId, userId, message);

        boolean groupAdmin = conversation.getType() == Conversation.Type.GROUP
                && memberRepository.findByConversation_IdAndUser_Id(conversationId, userId)
                        .map(actor -> actor.getRole() == ConversationMember.Role.ADMIN)
                        .orElse(false);
        if (!groupAdmin) {
            requireMessageAuthor(message, userId);
        }
        if (message.getDeletedAt() != null) {
            return;
        }

        Instant recalledAt = clock.instant();
        if (!groupAdmin && !recallProperties.isWithinRecallWindow(message.getCreatedAt(), recalledAt)) {
            throw ApiException.of(ApiErrorCode.RECALL_WINDOW_EXPIRED, "Message recall window has expired");
        }

        softDeleteCascade(conversationId, message);
    }

    /**
     * Shared soft-delete tail for {@link #delete} and {@link #expireMessage}:
     * allocates the tombstone's change version under the already-held
     * conversation lock, clears derived data (mentions, reactions, pins),
     * emits {@code MESSAGE_DELETED} so online members and offline delta sync
     * apply the removal identically, and refreshes the inbox preview when the
     * deleted row was the conversation's last message.
     */
    private void softDeleteCascade(UUID conversationId, Message message) {
        UUID messageId = message.getId();
        boolean wasLastMessage = isLastMessage(conversationId, messageId);
        Instant deletedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        message.setChangeVersion(allocateChangeVersion(conversationId));
        message.softDelete(deletedAt);
        if (mentionRepository != null) {
            mentionRepository.deleteByMessageId(messageId);
        }
        reactionRepository.deleteByMessageId(messageId);
        if (pinnedMessageRepository.deleteOne(conversationId, messageId) > 0) {
            eventPublisher.publishEvent(new PinUpdatedEvent(
                    conversationId, new PinUpdatedPayload(messageId, false, message.getCreatedAt())));
        }
        MessageRow row = messageRepository.findRowById(messageId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        eventPublisher.publishEvent(new MessageDeletedEvent(conversationId,
                new MessageDeletedPayload(messageId, row.deletedAt(),
                        row.changeVersion(), row.generation(), row.createdAt())));
        if (wasLastMessage) {
            publishLastMessageChanged(conversationId, "MESSAGE_DELETED");
        }
    }

    /**
     * Disappearing-message expiry — the scheduled purger's per-message unit
     * of work. Runs in its own transaction so one failure cannot roll back
     * the rest of the batch, and re-verifies the deadline under the
     * conversation + message locks so a message is never deleted before its
     * instant (e.g. if the timer was cleared between the scan and the lock).
     * Deletion rides the same cascade as a user recall, so WebSocket
     * propagation, delta sync, and derived-data cleanup are identical.
     *
     * @return true when the row was tombstoned by this call
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean expireMessage(UUID messageId) {
        UUID conversationId = messageRepository.findConversationIdById(messageId).orElse(null);
        if (conversationId == null) {
            return false;
        }
        lockConversationForWrite(conversationId);
        Message message = messageRepository.findByIdForUpdate(messageId).orElse(null);
        if (message == null || message.getDeletedAt() != null) {
            return false;
        }
        if (!isExpired(message)) {
            return false;
        }
        softDeleteCascade(conversationId, message);
        log.info("Expired message {} (seq={}) purged in {}", message.getId(), message.getSeq(), conversationId);
        return true;
    }

    /** True when the message's disappearing deadline has passed. */
    private boolean isExpired(Message message) {
        Instant expiresAt = message.getExpiresAt();
        return expiresAt != null && !expiresAt.isAfter(clock.instant());
    }

    @Transactional(readOnly = true)
    public MessagePageResponse search(UUID userId, UUID conversationId, String query,
                                      Integer limit, Long beforeSeq) {
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        requireMember(conversationId, userId);
        if (query == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "q is required");
        }
        String normalized = query.strip();
        if (normalized.length() < 2 || normalized.length() > 100) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "q must contain 2 to 100 characters");
        }
        int pageSize = normalizeSearchLimit(limit);
        String pattern = "%" + escapeLike(normalized) + "%";
        List<MessageRow> rows = messageRepository.searchTextRows(
                        userId, conversationId, pattern, beforeSeq, PageRequest.of(0, pageSize + 1)).stream()
                .map(MessageService::toMessageRow)
                .toList();
        boolean hasMore = rows.size() > pageSize;
        List<MessageRow> page = hasMore ? rows.subList(0, pageSize) : rows;
        List<MessageResponse> items = hydrateResponses(page, userId, true);
        Long nextBeforeSeq = items.isEmpty() ? null : items.get(items.size() - 1).seq();
        return new MessagePageResponse(items, nextBeforeSeq, hasMore);
    }

    /** Three-argument convenience form: a SYSTEM line with no member subject. */
    @Transactional
    public MessageResponse postSystemMessage(UUID actingUserId, UUID conversationId, String content) {
        return postSystemMessage(actingUserId, conversationId, content, null);
    }

    /**
     * Server-generated {@code SYSTEM} line for group membership events
     * (add/remove/leave/rename — phase-08). This is the ONLY way a SYSTEM row
     * is written; {@link #send} rejects the type so clients cannot forge one.
     *
     * <p>Sender choice: {@code messages.sender_id} is {@code NOT NULL} and no
     * dedicated system account exists, so the ACTING user authors the line
     * (the admin for add/remove/rename, the leaver for "left", the creator for
     * "created"). Callers post BEFORE mutating that user's membership row so
     * the member guard below always holds inside the same transaction.
     *
     * <p>Shares the persist-before-broadcast mechanics of {@link #send}: the
     * server mints a fresh {@code clientMessageId} (the UNIQUE key is a NOT
     * NULL column, not a client contract here), the same idempotent insert
     * writes the row, {@code last_message_*} advances in-tx, and the
     * {@link MessageCreatedEvent} fans out AFTER COMMIT as
     * {@code MESSAGE_CREATED} with {@code type=SYSTEM}.
     *
     * @param subjectUserId the member the event is about — the removed member
     *                      or the member whose role changed — or {@code null}
     *                      when the event has no single member subject
     * @throws ApiException {@code NOT_MEMBER} (acting user is not a member —
     *                      system lines are always authored by a member),
     *                      {@code VALIDATION_FAILED} (blank content)
     */
    @Transactional
    public MessageResponse postSystemMessage(UUID actingUserId, UUID conversationId, String content,
                                             UUID subjectUserId) {
        if (content == null || content.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "System message content must not be blank");
        }
        // Outer group/call writers establish every user parent lock before
        // their conversation lock; this method takes/retains C before any
        // membership query or auto-flushing write.
        lockConversationForWrite(conversationId);
        requireMember(conversationId, actingUserId);

        UUID clientMessageId = UUID.randomUUID();
        allocateChangeVersion(conversationId);
        messageRepository.insertIgnoringDuplicateKey(
                conversationId, actingUserId, clientMessageId, Message.Type.SYSTEM.name(), content,
                null, false);
        MessageRow row = messageRepository
                .findRowBySenderAndClientMessageId(actingUserId, clientMessageId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.INTERNAL_ERROR, "System message insert/read-back inconsistency"));

        conversationRepository.advanceLastMessage(conversationId, row.id(), row.seq());
        memberRepository.advanceReadWatermark(conversationId, actingUserId, row.seq());
        log.info("System message {} (seq={}) stored in {} by {}", row.id(), row.seq(), conversationId, actingUserId);

        MessageResponse broadcast = toBroadcastResponse(row);
        // Fan-out snapshot: group membership mutations (including the caller
        // that will remove the subject of this very line) serialize on this
        // conversation row, so the in-transaction admitted list is the
        // "admitted at createdAt" view every listener would re-read after
        // commit — the removed member is deliberately in it, matching the
        // topic frame they can still receive. A SYSTEM row is never
        // peer-suppressed: the insert above stores the flag as false.
        eventPublisher.publishEvent(new MessageCreatedEvent(conversationId, broadcast, subjectUserId,
                false, memberRepository.findAdmittedUserIds(conversationId, row.createdAt()), null));
        return scopeReplyPreviewToViewer(broadcast, actingUserId);
    }

    /**
     * Advances the caller's read watermark to {@code upToSeq} (monotonic —
     * never regresses) and broadcasts {@code MESSAGE_READ} to the topic after
     * commit so partners render the "seen" receipt. The broadcast is emitted
     * even when the watermark did not move: a replayed frame is truthful and
     * idempotent for receivers.
     */
    @Transactional
    public void markRead(UUID userId, UUID conversationId, ReadRequest request) {
        if (request == null || request.upToSeq() == null || request.upToSeq() < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "upToSeq must be a non-negative seq");
        }
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        requireMember(conversationId, userId);
        long upToSeq = request.upToSeq();
        long latestAllowedSeq = Math.max(
                messageRepository.findMaxSeqByConversationId(conversationId, userId),
                memberRepository.findReadWatermark(conversationId, userId));
        if (upToSeq > latestAllowedSeq) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "upToSeq cannot exceed the latest visible message sequence or stored watermark");
        }
        memberRepository.advanceReadWatermark(conversationId, userId, upToSeq);
        // Reading implies delivery: a read receipt without a delivered receipt
        // would render an inconsistent two-tick state to the sender.
        memberRepository.advanceDeliveredWatermark(conversationId, userId, upToSeq);
        long persistedWatermark = memberRepository.findReadWatermark(conversationId, userId);
        eventPublisher.publishEvent(new MessageReadEvent(conversationId, userId, persistedWatermark));
    }

    /**
     * Delivery-watermark advance: advances {@code last_delivered_seq} monotonically
     * and broadcasts {@code MESSAGE_DELIVERED} to the topic after commit so senders
     * render 2 gray ticks ("Đã nhận" / DELIVERED).
     */
    @Transactional
    public void markDelivered(UUID conversationId, UUID userId, Long upToSeq) {
        if (upToSeq == null || upToSeq < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "upToSeq must be a non-negative seq");
        }
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        requireMember(conversationId, userId);
        long latestAllowedSeq = Math.max(
                messageRepository.findMaxSeqByConversationId(conversationId, userId),
                memberRepository.findDeliveredWatermark(conversationId, userId));
        if (upToSeq > latestAllowedSeq) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "upToSeq cannot exceed the latest visible message sequence or stored watermark");
        }
        memberRepository.advanceDeliveredWatermark(conversationId, userId, upToSeq);
        long persistedWatermark = memberRepository.findDeliveredWatermark(conversationId, userId);
        eventPublisher.publishEvent(new MessageDeliveredEvent(conversationId, userId, persistedWatermark));
    }

    /**
     * Batch delta sync: queries new messages, edited messages, deleted message IDs,
     * and reaction updates across multiple conversation watermarks in a single request.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public SyncResponse syncDelta(UUID userId, SyncRequest request) {
        if (request == null || request.watermarks() == null || request.watermarks().isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "watermarks list must not be empty");
        }
        validateSyncVersionFields(request);
        int limit = resolveSyncLimitPerConv(request.limitPerConv(), SYNC_LIMIT_PER_CONV_MAX);
        java.time.Instant since = request.since();
        // Captured BEFORE the queries: a row committed after its query ran but
        // before a later timestamp would be skipped by the next delta request.
        java.time.Instant requestTime = clock.instant();
        Instant reactionRetentionCutoff = requestTime
                .minus(syncProperties.getReactionRetentionDays(), ChronoUnit.DAYS);

        List<SyncRequest.ConversationWatermark> watermarks = prepareWatermarks(
                request.watermarks(),
                syncProperties.isDeduplicateWatermarks(),
                syncProperties.getMaxWatermarks(),
                userId);

        // The caller's own mute/archive flags, batched once for the whole request
        // (no N+1) so a preference changed on another device is reflected here.
        Map<UUID, MemberFlagsRow> flagsByConversation = new LinkedHashMap<>();
        for (MemberFlagsRow flags : memberRepository.findMemberFlags(
                userId, watermarks.stream()
                        .map(SyncRequest.ConversationWatermark::conversationId)
                        .toList())) {
            flagsByConversation.put(flags.conversationId(), flags);
        }

        boolean reactionLocksHeld = since != null && !since.isBefore(reactionRetentionCutoff);
        if (reactionLocksHeld) {
            lockReactionConversations(watermarks, flagsByConversation);
        }

        if (isVersion2Request(request, watermarks)) {
            int v2Limit = resolveSyncLimitPerConv(request.limitPerConv(), SYNC_V2_CHANGE_PAGE_MAX);
            return syncDeltaV2(userId, watermarks, v2Limit, since, requestTime,
                    reactionRetentionCutoff, flagsByConversation);
        }

        List<UUID> memberIds = watermarks.stream()
                .map(SyncRequest.ConversationWatermark::conversationId)
                .filter(flagsByConversation::containsKey)
                .distinct()
                .toList();
        if (memberIds.isEmpty()) {
            return new SyncResponse(List.of(), requestTime);
        }

        Map<UUID, Long> maxSeqByConversation = new HashMap<>();
        if (memberIds.size() == 1) {
            UUID onlyId = memberIds.get(0);
            maxSeqByConversation.put(onlyId, messageRepository.findMaxSeqByConversationId(onlyId, userId));
        } else {
            for (var row : messageRepository.findMaxSeqByConversationIds(memberIds, userId)) {
                maxSeqByConversation.put(row.conversationId(), row.maxSeq());
            }
        }

        record PendingV1Delta(
                UUID conversationId,
                int newStart, int newEnd,
                int editedStart, int editedEnd,
                List<UUID> deletedMessageIds,
                List<ReactionUpdatedPayload> reactionUpdates,
                long maxSeq,
                boolean hasMore,
                Long reactionCursor,
                boolean reactionsFullRefresh,
                MemberFlagsRow flags
        ) {}

        List<MessageRow> allRowsToHydrate = new ArrayList<>();
        List<PendingV1Delta> pendingDeltas = new ArrayList<>();
        // Legacy exposes one timestamp cursor for every conversation and change
        // stream, so an overflow in any one stream caps the whole response.
        Instant legacyServerTime = requestTime;
        for (SyncRequest.ConversationWatermark wm : watermarks) {
            UUID conversationId = wm.conversationId();
            long lastSeq = wm.lastSeq();

            // Membership was batched once in findMemberFlags; missing rows are
            // unknown conversations or conversations the caller does not belong to.
            MemberFlagsRow flags = flagsByConversation.get(conversationId);
            if (flags == null) {
                continue;
            }

            // 1. New messages after lastSeq
            List<MessageRow> newRows = messageRepository.findSyncRowsAfter(
                    userId, conversationId, lastSeq, PageRequest.of(0, limit + 1));
            boolean hasMore = newRows.size() > limit;
            List<MessageRow> pageRows = hasMore ? newRows.subList(0, limit) : newRows;
            int newStart = allRowsToHydrate.size();
            allRowsToHydrate.addAll(pageRows);
            int newEnd = allRowsToHydrate.size();

            // 2. Edited messages since timestamp (with seq <= lastSeq)
            int editedStart = allRowsToHydrate.size();
            if (since != null) {
                List<MessageSearchProjection> editedRows = messageRepository.findSyncEditedRowsPage(
                        userId, conversationId, lastSeq, since, limit);
                TimestampedPage<MessageSearchProjection> editedPage = pageTimestampedChanges(
                        editedRows, limit, MessageSearchProjection::getEditedAt);
                if (editedPage.hasMore()) {
                    hasMore = true;
                    legacyServerTime = earlier(legacyServerTime, editedPage.boundaryTimestamp());
                }
                for (MessageSearchProjection editedRow : editedPage.items()) {
                    allRowsToHydrate.add(toMessageRow(editedRow));
                }
            }
            int editedEnd = allRowsToHydrate.size();

            // 3. Deleted message IDs since timestamp (with seq <= lastSeq)
            List<UUID> deletedMessageIds = List.of();
            if (since != null) {
                List<MessageDeletionChange> deletedChanges = messageRepository.findSyncDeletedChangesPage(
                        userId, conversationId, lastSeq, since, limit);
                TimestampedPage<MessageDeletionChange> deletedPage = pageTimestampedChanges(
                        deletedChanges, limit, MessageDeletionChange::getDeletedAt);
                deletedMessageIds = deletedPage.items().stream().map(MessageDeletionChange::getMessageId).toList();
                if (deletedPage.hasMore()) {
                    hasMore = true;
                    legacyServerTime = earlier(legacyServerTime, deletedPage.boundaryTimestamp());
                }
            }

            // 4. Reactions updated since timestamp — derived from the append-only
            //    event log so removals are visible, bounded per conversation and
            //    resumed by an event-id cursor when the page is truncated.
            List<ReactionUpdatedPayload> reactionUpdates = List.of();
            Long reactionCursor = null;
            boolean reactionsFullRefresh = false;
            if (since != null) {
                if (since.isBefore(clock.instant()
                        .minus(syncProperties.getReactionRetentionDays(), ChronoUnit.DAYS))) {
                    // Events older than the retention window may already be purged,
                    // so a partial delta could silently miss changes.
                    reactionsFullRefresh = true;
                } else {
                    // If the clock moves back, this can be the first eligible read.
                    // Take the same ordered set of locks before reading any reactions.
                    if (!reactionLocksHeld) {
                        lockReactionConversations(watermarks, flagsByConversation);
                        reactionLocksHeld = true;
                    }
                    ReactionDelta reactionDelta = readReactionUpdates(userId, conversationId, since, wm.reactionCursor());
                    reactionUpdates = reactionDelta.updates();
                    reactionCursor = reactionDelta.cursor();
                    if (reactionDelta.truncated()) {
                        hasMore = true;
                    }
                }
            }

            // 5. Max seq (batched above when syncing multiple conversations)
            long maxSeq = maxSeqByConversation.getOrDefault(conversationId, 0L);

            pendingDeltas.add(new PendingV1Delta(
                    conversationId,
                    newStart, newEnd,
                    editedStart, editedEnd,
                    deletedMessageIds,
                    reactionUpdates,
                    maxSeq,
                    hasMore,
                    reactionCursor,
                    reactionsFullRefresh,
                    flags));
        }

        List<MessageResponse> hydratedAll = hydrateResponses(allRowsToHydrate, userId, true);
        List<SyncResponse.ConversationDelta> deltas = new ArrayList<>(pendingDeltas.size());
        for (PendingV1Delta pending : pendingDeltas) {
            List<MessageResponse> newMessages = pending.newStart() == pending.newEnd()
                    ? List.of()
                    : List.copyOf(hydratedAll.subList(pending.newStart(), pending.newEnd()));
            List<MessageResponse> editedMessages = pending.editedStart() == pending.editedEnd()
                    ? List.of()
                    : List.copyOf(hydratedAll.subList(pending.editedStart(), pending.editedEnd()));

            // 6. The caller's own mute/archive/pin flags; a mute whose instant
            //    has passed is reported as not muted (lazy expiry, no sweep job).
            MemberFlagsRow flags = pending.flags();
            boolean muted = flags.isMutedAt(requestTime);
            java.time.Instant mutedUntil = flags.effectiveMutedUntil(requestTime);
            boolean archived = flags.archived();
            boolean pinned = flags.pinned();
            java.time.Instant pinnedAt = pinned ? flags.pinnedAt() : null;

            deltas.add(new SyncResponse.ConversationDelta(
                    pending.conversationId(),
                    newMessages,
                    editedMessages,
                    pending.deletedMessageIds(),
                    pending.reactionUpdates(),
                    pending.maxSeq(),
                    pending.hasMore(),
                    pending.reactionCursor(),
                    pending.reactionsFullRefresh(),
                    muted,
                    mutedUntil,
                    archived,
                    pinned,
                    pinnedAt,
                    null, null, null, null, null, null,
                    flags.disappearingSeconds() == null ? 0 : flags.disappearingSeconds()
            ));
        }

        return new SyncResponse(deltas, legacyServerTime);
    }

    private void lockReactionConversations(List<SyncRequest.ConversationWatermark> watermarks,
                                           Map<UUID, MemberFlagsRow> flagsByConversation) {
        watermarks.stream()
                .map(SyncRequest.ConversationWatermark::conversationId)
                .filter(flagsByConversation::containsKey)
                .distinct()
                .sorted()
                .forEach(reactionEventRepository::lockConversationEvents);
    }

    private record TimestampedPage<T>(List<T> items, boolean hasMore, Instant boundaryTimestamp) {
    }

    private static <T> TimestampedPage<T> pageTimestampedChanges(
            List<T> rows, int limit, java.util.function.Function<T, Instant> timestamp) {
        if (rows.size() <= limit) {
            return new TimestampedPage<>(rows, false, null);
        }
        Instant boundary = timestamp.apply(rows.get(limit - 1));
        int end = limit;
        while (end < rows.size() && boundary.equals(timestamp.apply(rows.get(end)))) {
            end++;
        }
        return new TimestampedPage<>(rows.subList(0, end), end < rows.size(), boundary);
    }

    private static Instant earlier(Instant current, Instant candidate) {
        return candidate.isBefore(current) ? candidate : current;
    }

    private static int resolveSyncLimitPerConv(Integer requested, int max) {
        return requested != null
                ? Math.max(1, Math.min(requested, max))
                : SYNC_LIMIT_PER_CONV_DEFAULT;
    }

    private static List<SyncRequest.ConversationWatermark> prepareWatermarks(
            List<SyncRequest.ConversationWatermark> input, boolean deduplicate, int maxItems, UUID userId) {
        List<SyncRequest.ConversationWatermark> prepared;
        if (deduplicate) {
            Map<UUID, SyncRequest.ConversationWatermark> byConversation = new LinkedHashMap<>(input.size());
            for (SyncRequest.ConversationWatermark wm : input) {
                byConversation.merge(wm.conversationId(), wm,
                        MessageService::higherWatermark);
            }
            prepared = List.copyOf(byConversation.values());
        } else {
            prepared = input;
        }
        int cap = Math.max(1, maxItems);
        if (prepared.size() > cap) {
            if (deduplicate) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "watermarks must not exceed " + cap + " distinct conversations");
            }
            log.warn("Clamping watermarks list from {} to {} items for user {}",
                    prepared.size(), cap, userId);
            return prepared.subList(0, cap);
        }
        return prepared;
    }

    private static SyncRequest.ConversationWatermark higherWatermark(
            SyncRequest.ConversationWatermark a, SyncRequest.ConversationWatermark b) {
        int cmp = Long.compare(a.lastSeq(), b.lastSeq());
        if (cmp == 0) cmp = compareNullable(a.generation(), b.generation());
        if (cmp == 0) cmp = compareNullable(a.reactionCursor(), b.reactionCursor());
        if (cmp == 0) cmp = compareNullable(a.changeCursor(), b.changeCursor());
        return cmp >= 0 ? a : b;
    }

    private static int compareNullable(Long a, Long b) {
        if (a == null && b == null) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        return Long.compare(a, b);
    }

    private static void validateSyncVersionFields(SyncRequest request) {
        if (request.syncVersion() != null && request.syncVersion() != 1 && request.syncVersion() != 2) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "syncVersion must be 1 or 2");
        }
        for (SyncRequest.ConversationWatermark watermark : request.watermarks()) {
            if (watermark == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "watermark must not be null");
            }
            if (watermark.changeCursor() != null && watermark.changeCursor() < 0) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "changeCursor must be a non-negative signed 64-bit integer");
            }
            if (watermark.generation() != null && watermark.generation() < 1) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "generation must be a positive signed 64-bit integer");
            }
        }
    }

    private boolean isVersion2Request(SyncRequest request,
                                      List<SyncRequest.ConversationWatermark> watermarks) {
        return syncProperties.isChangeCursorsEnabled()
                && Integer.valueOf(2).equals(request.syncVersion())
                && watermarks.stream().allMatch(watermark -> watermark.changeCursor() != null);
    }

    private SyncResponse syncDeltaV2(UUID userId,
                                     List<SyncRequest.ConversationWatermark> watermarks,
                                     int limit,
                                     Instant since,
                                     Instant requestTime,
                                     Instant reactionRetentionCutoff,
                                     Map<UUID, MemberFlagsRow> flagsByConversation) {
        List<UUID> memberIds = watermarks.stream()
                .map(SyncRequest.ConversationWatermark::conversationId)
                .filter(flagsByConversation::containsKey)
                .distinct()
                .toList();
        if (memberIds.isEmpty()) {
            return new SyncResponse(List.of(), requestTime, 2);
        }

        Map<UUID, SyncFence> fencesByConversation = new HashMap<>();
        if (memberIds.size() == 1) {
            UUID onlyId = memberIds.get(0);
            messageRepository.findSyncFence(userId, onlyId)
                    .ifPresent(fence -> fencesByConversation.put(onlyId, fence));
        } else {
            for (var fence : messageRepository.findSyncFences(userId, memberIds)) {
                fencesByConversation.put(fence.conversationId(), fence.toSyncFence());
            }
        }

        record PendingV2Delta(
                UUID conversationId,
                MemberFlagsRow flags,
                SyncFence fence,
                int changeStart, int changeEnd,
                long nextCursor,
                boolean changeHasMore,
                boolean reset,
                List<ReactionUpdatedPayload> reactionUpdates,
                Long reactionCursor,
                boolean reactionsFullRefresh
        ) {}

        List<MessageRow> allChangeRows = new ArrayList<>();
        List<PendingV2Delta> pendingDeltas = new ArrayList<>();
        for (SyncRequest.ConversationWatermark watermark : watermarks) {
            UUID conversationId = watermark.conversationId();
            MemberFlagsRow flags = flagsByConversation.get(conversationId);
            if (flags == null) {
                continue;
            }

            // The projection rechecks membership and captures H/G and maxSeq
            // without taking conversation or message row locks.
            SyncFence fence = fencesByConversation.get(conversationId);
            if (fence == null) {
                continue;
            }

            long requestedCursor = watermark.changeCursor();
            Long requestedGeneration = watermark.generation();
            boolean reset = requestedCursor > fence.changeUpperBound()
                    || (requestedGeneration != null && requestedGeneration != fence.generation())
                    || (requestedCursor > 0 && requestedGeneration == null);

            int changeStart = allChangeRows.size();
            long nextCursor = reset ? 0 : fence.changeUpperBound();
            boolean changeHasMore = false;
            List<ReactionUpdatedPayload> reactionUpdates = List.of();
            Long reactionCursor = null;
            boolean reactionsFullRefresh = false;

            if (!reset && requestedCursor < nextCursor) {
                List<MessageRow> rows = messageRepository.findSyncChangesBetween(
                        userId, conversationId, requestedCursor, fence.changeUpperBound(),
                        PageRequest.of(0, limit + 1));
                changeHasMore = rows.size() > limit;
                List<MessageRow> page = changeHasMore ? rows.subList(0, limit) : rows;
                allChangeRows.addAll(page);
                if (changeHasMore) {
                    nextCursor = page.get(page.size() - 1).changeVersion();
                }
            }
            int changeEnd = allChangeRows.size();

            if (!reset && since != null) {
                if (since.isBefore(reactionRetentionCutoff)) {
                    reactionsFullRefresh = true;
                } else {
                    ReactionDelta reactionDelta = readReactionUpdates(
                            userId, conversationId, since, watermark.reactionCursor());
                    reactionUpdates = reactionDelta.updates();
                    reactionCursor = reactionDelta.cursor();
                }
            }

            pendingDeltas.add(new PendingV2Delta(
                    conversationId,
                    flags,
                    fence,
                    changeStart, changeEnd,
                    nextCursor,
                    changeHasMore,
                    reset,
                    reactionUpdates,
                    reactionCursor,
                    reactionsFullRefresh));
        }

        List<MessageResponse> hydratedAll = hydrateResponses(allChangeRows, userId, true);
        List<SyncResponse.ConversationDelta> deltas = new ArrayList<>(pendingDeltas.size());
        for (PendingV2Delta pending : pendingDeltas) {
            List<MessageResponse> changes = pending.changeStart() == pending.changeEnd()
                    ? List.of()
                    : List.copyOf(hydratedAll.subList(pending.changeStart(), pending.changeEnd()));
            boolean hasMore = !pending.reset() && (pending.changeHasMore() || pending.reactionCursor() != null);
            MemberFlagsRow flags = pending.flags();
            SyncFence fence = pending.fence();
            boolean muted = flags.isMutedAt(requestTime);
            boolean pinned = flags.pinned();
            deltas.add(new SyncResponse.ConversationDelta(
                    pending.conversationId(),
                    List.of(),
                    List.of(),
                    List.of(),
                    pending.reactionUpdates(),
                    fence.maxSeq(),
                    hasMore,
                    pending.reactionCursor(),
                    pending.reactionsFullRefresh(),
                    muted,
                    flags.effectiveMutedUntil(requestTime),
                    flags.archived(),
                    pinned,
                    pinned ? flags.pinnedAt() : null,
                    changes,
                    pending.nextCursor(),
                    pending.changeHasMore(),
                    fence.changeUpperBound(),
                    pending.reset(),
                    fence.generation(),
                    flags.disappearingSeconds() == null ? 0 : flags.disappearingSeconds()));
        }
        return new SyncResponse(deltas, requestTime, 2);
    }

    /**
     * One bounded page of reaction updates for a conversation. The page is cut
     * at {@code maxReactionUpdates} events (so at most that many distinct
     * message ids are returned); when the page is full the cursor is the last
     * event id consumed and the caller must resume from it.
     */
    private ReactionDelta readReactionUpdates(UUID userId, UUID conversationId, Instant since, Long cursor) {
        int cap = Math.max(1, syncProperties.getMaxReactionUpdates());
        // The transaction already holds the conversation lock. This separate statement
        // gets a fresh READ COMMITTED snapshot after any wait on an earlier writer.
        List<ReactionEventId> events = reactionEventRepository.findSyncEventIdsSince(
                userId, conversationId, since, cursor, cap + 1);
        boolean truncated = events.size() > cap;
        List<ReactionEventId> page = truncated ? events.subList(0, cap) : events;
        Long nextCursor = truncated && !page.isEmpty() ? page.get(page.size() - 1).getId() : null;
        List<UUID> messageIds = page.stream()
                .map(ReactionEventId::getMessageId)
                .distinct()
                .toList();
        if (messageIds.isEmpty()) {
            return new ReactionDelta(List.of(), nextCursor, truncated);
        }
        Map<UUID, Map<String, List<UUID>>> grouped = new LinkedHashMap<>();
        for (ReactionRow row : reactionRepository.findRowsByMessageIdIn(messageIds)) {
            grouped.computeIfAbsent(row.messageId(), k -> new java.util.TreeMap<>())
                    .computeIfAbsent(row.emoji(), k -> new ArrayList<>())
                    .add(row.userId());
        }
        List<ReactionUpdatedPayload> payloads = new ArrayList<>();
        for (UUID messageId : messageIds) {
            Map<String, List<UUID>> byEmoji = grouped.getOrDefault(messageId, Map.of());
            List<ReactionSlice> slices = byEmoji.entrySet().stream()
                    .map(e -> new ReactionSlice(e.getKey(), e.getValue().size(), List.copyOf(e.getValue())))
                    .toList();
            payloads.add(new ReactionUpdatedPayload(messageId, slices));
        }
        return new ReactionDelta(payloads, nextCursor, truncated);
    }

    /** Reaction-delta page result: payloads, resume cursor, truncation flag. */
    private record ReactionDelta(List<ReactionUpdatedPayload> updates, Long cursor, boolean truncated) {
    }

    // ------------------------------------------------------------- internals

    private void lockUserParent(UUID userId) {
        if (userRepository != null) {
            userRepository.lockForKeyShareSorted(List.of(userId));
        }
    }

    /** Non-locking read of the immutable conversation discriminator. */
    private boolean isDirectConversation(UUID conversationId) {
        return conversationRepository.findTypeById(conversationId)
                .map(Conversation.Type.DIRECT::equals)
                .orElse(false);
    }

    /**
     * Per-send block snapshot for DIRECT conversations (V38): the two
     * directional edges answer different questions —
     * {@code callerBlockedPeer} ⇒ the caller chose the block and may be told
     * ({@code BLOCKED}); {@code peerBlockedCaller} ⇒ the send is stored
     * {@code peer_suppressed} so it looks accepted to the blocked caller yet
     * never reaches the peer.
     */
    private record DirectBlockState(boolean callerBlockedPeer, boolean peerBlockedCaller) {
        private static final DirectBlockState NONE = new DirectBlockState(false, false);
    }

    /**
     * Reads both block edges for the (immutable) DIRECT peer pair. GROUP
     * conversations never suppress sends — group visibility is unchanged by
     * blocking (shared space), only notifications/filtering apply. The
     * repository may be {@code null} under the legacy unit-test constructors;
     * production wiring always injects it.
     */
    private DirectBlockState resolveDirectBlockState(Conversation conversation, UUID senderId) {
        if (blockRepository == null || conversation.getType() != Conversation.Type.DIRECT) {
            return DirectBlockState.NONE;
        }
        List<UUID> peers = memberRepository.findOtherMemberIds(conversation.getId(), senderId);
        if (peers.isEmpty()) {
            return DirectBlockState.NONE;   // peer account deleted — tombstone chat
        }
        UUID peerId = peers.get(0);
        return new DirectBlockState(
                blockRepository.existsByBlocker_IdAndBlocked_Id(senderId, peerId),
                blockRepository.existsByBlocker_IdAndBlocked_Id(peerId, senderId));
    }

    /**
     * {@code FOR NO KEY UPDATE} on every member's {@code users} row, in UUID
     * order — the same lock mode and rows device registration serializes on
     * ({@code E2eeDeviceService.register} holds it for its whole transaction,
     * including the insert flush at commit), so an encrypted send either
     * snapshots the roster before a registration starts or waits for it to
     * commit; a device enrolled mid-send can never be committed yet invisible
     * to the check. {@code FOR KEY SHARE} cannot substitute: PostgreSQL does
     * not let it conflict with {@code FOR NO KEY UPDATE}. Only enrollment can
     * grow the set — revocation and membership loss only shrink it — so the
     * equality checked afterwards can never accept a send that misses a
     * committed active device.
     */
    private void lockMemberDeviceOwners(UUID conversationId) {
        // userRepository is only null in the legacy no-repository unit test
        // constructors; the Spring wiring always injects it. A silent skip
        // would void the enrollment race guarantee, so refuse loudly instead.
        if (userRepository == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                    "Encrypted sends require member row locking");
        }
        List<UUID> memberIds = memberRepository.findMemberUserIds(conversationId)
                .stream().sorted().toList();
        if (!memberIds.isEmpty()) {
            userRepository.findActiveUsersByIdsForUpdate(memberIds);
        }
    }

    private Conversation lockConversationForWrite(UUID conversationId) {
        return conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
    }

    /**
     * Locks the conversation row before the membership read. A missing row is
     * {@code NOT_MEMBER}, the same family as a conversation the caller is not in.
     */
    private Conversation lockConversationForMemberWrite(UUID conversationId, UUID userId) {
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElse(null);
        if (conversation == null) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
        requireMember(conversationId, userId);
        return conversation;
    }

    /** Caller must already hold the conversation row lock through transaction completion. */
    private long allocateChangeVersion(UUID conversationId) {
        Long next = conversationRepository.incrementAndGetChangeVersion(conversationId);
        if (next == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                    "Message change version allocation failed");
        }
        return next;
    }

    private void requireMember(UUID conversationId, UUID userId) {
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private static void requireMessageConversation(Message message, UUID conversationId) {
        if (!conversationId.equals(message.getConversation().getId())) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }
    }

    /**
     * Pre-join history fence for mutations: the actor must have been a member
     * when the message was created. A re-admitted member — and a group admin
     * who only became admin after the message was sent — therefore cannot
     * edit, recall, or probe pre-join content, and the refusal is the same
     * {@code MESSAGE_NOT_FOUND} a foreign id yields (no existence leak). The
     * caller already holds the conversation row lock, so the membership row
     * cannot change between this check and the write.
     */
    private void requireAdmittedAtMessage(UUID conversationId, UUID userId, Message message) {
        if (!memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt())) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }
    }

    private static void requireMessageAuthor(Message message, UUID userId) {
        if (!userId.equals(message.getSender().getId())) {
            throw ApiException.of(ApiErrorCode.NOT_MESSAGE_AUTHOR, "Only the message author can change it");
        }
    }

    private boolean isLastMessage(UUID conversationId, UUID messageId) {
        return conversationRepository.findById(conversationId)
                .map(conversation -> messageId.equals(conversation.getLastMessageId()))
                .orElse(false);
    }

    private void publishLastMessageChanged(UUID conversationId, String change) {
        var conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        eventPublisher.publishEvent(new ConversationUpdatedEvent(conversationId,
                new ConversationUpdatePayload(conversationId, conversation.getTitle(),
                        conversation.getAvatarUrl(), change, memberRepository.findMembers(conversationId),
                        conversation.isE2eeEnabled(),
                        conversation.getDisappearingSeconds() == null ? 0 : conversation.getDisappearingSeconds(),
                        conversation.getWallpaperKey(),
                        conversation.getWallpaperDim()),
                List.of()));
    }

    private static int normalizeSearchLimit(Integer limit) {
        if (limit == null) {
            return 20;
        }
        if (limit < 1 || limit > 50) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "limit must be between 1 and 50");
        }
        return limit;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static MessageRow toMessageRow(MessageSearchProjection row) {
        return new MessageRow(row.getId(), row.getConversationId(), row.getSeq(), row.getSenderId(),
                row.getSenderDisplayName(), Message.Type.valueOf(row.getType()), row.getContent(),
                row.getClientMessageId(), row.getReplyToId(), row.getCreatedAt(),
                row.getEditedAt(), row.getDeletedAt(), Boolean.TRUE.equals(row.getMentionAll()),
                row.getChangeVersion(), row.getGeneration(), row.getExpiresAt());
    }

    private record MentionRange(int start, int end, MessageMentionResponse mention) {
    }

    private record MentionState(List<MessageMentionResponse> mentions, boolean mentionAll) {
    }

    private MentionState validateMentions(UUID conversationId, UUID actorId, Message.Type type,
                                          String content, List<MessageMentionRequest> rawMentions,
                                          boolean mentionAll,
                                          List<MessageMentionResponse> existingMentions) {
        List<MessageMentionRequest> requested = rawMentions == null ? List.of() : rawMentions;
        if (requested.size() > 20) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "At most 20 members can be mentioned");
        }
        if (requested.isEmpty() && !mentionAll) {
            return new MentionState(List.of(), false);
        }
        if (type != Message.Type.TEXT) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mentions are supported on TEXT messages only");
        }

        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND,
                        "Conversation not found"));
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mentions are supported in groups only");
        }
        if (mentionAll) {
            ConversationMember actor = memberRepository.findByConversation_IdAndUser_Id(conversationId, actorId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a conversation member"));
            if (actor.getRole() != ConversationMember.Role.ADMIN) {
                throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Only group admins can mention all members");
            }
        }

        Set<UUID> currentMemberIds = requested.isEmpty()
                ? Set.of() : new HashSet<>(memberRepository.findMemberUserIds(conversationId));
        Set<UUID> targetIds = new HashSet<>();
        List<MentionRange> ranges = new ArrayList<>();
        for (MessageMentionRequest request : requested) {
            if (request == null || request.userId() == null || request.offset() == null
                    || request.length() == null || request.offset() < 0 || request.length() <= 0) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mention range is invalid");
            }
            // A stored mention whose target has since left the group is
            // stripped rather than treated as a new mention of a non-member:
            // text-only edits must keep working for the remaining members.
            // Any other non-member target (including a new range for someone
            // who left) is still refused below.
            if (!currentMemberIds.contains(request.userId())
                    && isExistingMention(existingMentions, request)) {
                continue;
            }
            long endLong = (long) request.offset() + request.length();
            if (content == null || endLong > content.length()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mention range is outside message content");
            }
            int end = (int) endLong;
            if (!isCodePointBoundary(content, request.offset()) || !isCodePointBoundary(content, end)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Mention range cannot split a Unicode surrogate pair");
            }
            if (!currentMemberIds.contains(request.userId())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Mention target must be a current group member");
            }
            if (!targetIds.add(request.userId())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "A member can be mentioned only once");
            }
            ranges.add(new MentionRange(request.offset(), end,
                    new MessageMentionResponse(request.userId(), request.offset(), request.length())));
        }

        ranges.sort(Comparator.comparingInt(MentionRange::start));
        for (int index = 1; index < ranges.size(); index++) {
            if (ranges.get(index).start() < ranges.get(index - 1).end()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mention ranges cannot overlap");
            }
        }
        List<MessageMentionResponse> mentions = ranges.stream().map(MentionRange::mention).toList();
        return new MentionState(mentions, mentionAll);
    }

    private static boolean isExistingMention(List<MessageMentionResponse> existingMentions,
                                             MessageMentionRequest request) {
        if (existingMentions == null || existingMentions.isEmpty()) {
            return false;
        }
        for (MessageMentionResponse existing : existingMentions) {
            if (existing != null && existing.userId() != null
                    && existing.userId().equals(request.userId())
                    && existing.offset() == request.offset()
                    && existing.length() == request.length()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCodePointBoundary(String content, int index) {
        return index == 0 || index == content.length()
                || !(Character.isHighSurrogate(content.charAt(index - 1))
                && Character.isLowSurrogate(content.charAt(index)));
    }

    private MessageMentionRepository requireMentionRepository() {
        if (mentionRepository == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Mention storage is unavailable");
        }
        return mentionRepository;
    }

    private static void validatePayload(SendMessageRequest request) {
        if (request == null || request.clientMessageId() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "clientMessageId is required");
        }
        if (request.type() == null || request.type().isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "type is required");
        }
    }

    private static Message.Type parseType(String raw) {
        final Message.Type type;
        try {
            type = Message.Type.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unsupported message type");
        }
        // SYSTEM is server-generated — clients may not forge it.
        if (type == Message.Type.SYSTEM) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "SYSTEM messages are server-generated");
        }
        return type;
    }

    private static String normalizedContent(Message.Type type, String content, int maxLength) {
        if (type == Message.Type.TEXT && (content == null || content.isBlank())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "TEXT messages require content");
        }
        if (content != null && (content.length() > maxLength || content.indexOf('\0') >= 0)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Message content must be at most " + maxLength + " characters");
        }
        return content;
    }

    /**
     * A reply target must exist and live in the SAME conversation — quoting a
     * message across conversations is a client bug (and would leak its id). The sender must also
     * have been a member when the target was sent; otherwise it does not exist for them.
     */
    private UUID resolveReplyTo(UUID conversationId, UUID senderId, UUID replyToId) {
        if (replyToId == null) {
            return null;
        }
        Message target = messageRepository.findById(replyToId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Reply target not found"));
        if (!conversationId.equals(target.getConversation().getId())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "replyToId belongs to a different conversation");
        }
        if (!memberRepository.existsAdmittedAt(conversationId, senderId, target.getCreatedAt())) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Reply target not found");
        }
        // A suppressed row is invisible to everyone but its sender: quoting it
        // by a guessed id must fail exactly like quoting a nonexistent row,
        // or the reply preview would smuggle the hidden content back.
        if (target.isPeerSuppressed() && !target.getSender().getId().equals(senderId)) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Reply target not found");
        }
        return replyToId;
    }

    private static List<UUID> distinctIds(List<UUID> attachmentIds) {
        if (attachmentIds == null) {
            return List.of();
        }
        return attachmentIds.stream().filter(Objects::nonNull).distinct().toList();
    }

    /**
     * Static type contract (phase-09): TEXT carries no attachments; every
     * media type (IMAGE/VIDEO/AUDIO/FILE) carries at least one — a media
     * message with nothing to render is a client bug, not a state the API
     * stores. The list is capped so one send cannot fan out into unbounded
     * bind work. Runs BEFORE the insert so bad payloads fail fast.
     */
    private static void validateAttachmentContract(Message.Type type, List<UUID> attachmentIds) {
        if (type == Message.Type.TEXT) {
            if (!attachmentIds.isEmpty()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "TEXT messages do not carry attachments");
            }
            return;
        }
        // SYSTEM never reaches here — parseType already rejected it.
        if (attachmentIds.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    type.name() + " messages require attachmentIds");
        }
        if (attachmentIds.size() > MAX_ATTACHMENTS_PER_MESSAGE) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Too many attachments (max " + MAX_ATTACHMENTS_PER_MESSAGE + ")");
        }
    }

    /**
     * Locks attachment rows in stable ID order before the message INSERT, so
     * validation and single-use binding form one claim across concurrent sends.
     */
    private List<MessageAttachment> lockAttachments(List<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) {
            return List.of();
        }
        return attachmentRepository.findAllByIdForUpdateOrderById(attachmentIds);
    }

    /**
     * A claimable row must exist, belong to the sender, and remain unbound;
     * the sniffed MIME must also match the declared message type. Runs after
     * the row lock and before INSERT, so invalid claims cannot consume seq.
     */
    private void validateAttachmentsReady(UUID senderId, Message.Type type, List<UUID> attachmentIds,
                                          List<MessageAttachment> found) {
        if (attachmentIds.isEmpty()) {
            return;
        }
        if (found.size() != attachmentIds.size()) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND, "Attachment not found");
        }
        for (MessageAttachment attachment : found) {
            if (!senderId.equals(attachment.getOwner().getId())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Attachment is owned by another user");
            }
            if (attachment.getMessage() != null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Attachment is already bound to a message");
            }
            if (!mimeMatchesType(type, attachment.getMimeType())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Attachment content does not match message type " + type.name());
            }
        }
    }

    /** The same managed rows locked and validated before INSERT are bound here. */
    private void bindAttachments(UUID messageId, List<MessageAttachment> lockedAttachments) {
        if (lockedAttachments.isEmpty()) {
            return;
        }
        Message target = messageRepository.getReferenceById(messageId);
        for (MessageAttachment attachment : lockedAttachments) {
            attachment.bindTo(target);
        }
    }

    /** IMAGE/VIDEO/AUDIO accept only their own sniffed family; FILE is the catch-all. */
    private static boolean mimeMatchesType(Message.Type type, String mimeType) {
        if (mimeType == null) {
            return false;
        }
        return switch (type) {
            case IMAGE -> mimeType.startsWith("image/");
            case VIDEO -> mimeType.startsWith("video/");
            case AUDIO -> mimeType.startsWith("audio/");
            default -> true; // FILE accepts any whitelisted sniff
        };
    }

    private static int normalizeLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_PAGE_LIMIT;
        }
        if (limit < 1) {
            return 1;
        }
        return Math.min(limit, MAX_PAGE_LIMIT);
    }

    /**
     * Single-row assembly for the realtime fan-out ({@code MESSAGE_CREATED}
     * and {@code MESSAGE_UPDATED} event payloads). The frame is shared by
     * every member, so the quote preview is hydrated WITHOUT a viewer
     * boundary: {@code StompConversationMembershipOutboundInterceptor} strips
     * it per recipient against the quoted message's {@code createdAt}, and
     * {@link MessageBroadcastListener} does the same for inbox pushes.
     * Scoping it to the author here would drop the quote for admitted readers
     * whenever the author re-entered the conversation. {@code byMe} still
     * reflects the sender — reaction state is cosmetic on a fresh frame.
     */
    MessageResponse toBroadcastResponse(MessageRow row) {
        return hydrateResponses(List.of(row), row.senderId(), false, false).get(0);
    }

    /**
     * The REST-viewer form of a broadcast payload: {@code replyTo} is dropped
     * when the quoted message predates the viewer's admission — the same
     * boundary read models apply at hydration and the realtime fan-out applies
     * per recipient. A ref whose creation time cannot be checked is stripped
     * rather than leaked.
     */
    private MessageResponse scopeReplyPreviewToViewer(MessageResponse broadcast, UUID viewerId) {
        ReplyRefResponse replyTo = broadcast.replyTo();
        if (replyTo == null) {
            return broadcast;
        }
        return replyTo.createdAt() != null
                && memberRepository.existsAdmittedAt(
                        broadcast.conversationId(), viewerId, replyTo.createdAt())
                ? broadcast : broadcast.withoutReplyPreview();
    }

    /**
     * Single-row assembly for an arbitrary viewer (e.g. {@link PinService}
     * re-uses it for the pinned list — {@code byMe} must reflect the caller,
     * not the message author).
     */
    MessageResponse toResponse(MessageRow row, UUID viewerId) {
        return hydrateResponses(List.of(row), viewerId).get(0);
    }

    /** Batch hydration shared by history and pinned-message read models. */
    List<MessageResponse> toResponses(List<MessageRow> rows, UUID viewerId) {
        return hydrateResponses(rows, viewerId, true);
    }

    private List<MessageResponse> hydrateResponses(List<MessageRow> rows, UUID viewerId) {
        return hydrateResponses(rows, viewerId, false);
    }

    private List<MessageResponse> hydrateResponses(List<MessageRow> rows, UUID viewerId, boolean sync) {
        return hydrateResponses(rows, viewerId, sync, true);
    }

    private List<MessageResponse> hydrateResponses(List<MessageRow> rows, UUID viewerId,
                                                   boolean sync, boolean scopeReplyRefsToViewer) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> messageIds = rows.stream().map(MessageRow::id).toList();
        Map<UUID, List<AttachmentResponse>> attachmentsByMessage =
                attachmentRepository.findByMessage_IdIn(messageIds).stream()
                        .collect(Collectors.groupingBy(
                                attachment -> attachment.getMessage().getId(),
                                Collectors.mapping(this::toAttachmentResponse, Collectors.toList())));
        Map<UUID, List<ReactionView>> reactionsByMessage = reactionsByMessage(messageIds, viewerId);
        Map<UUID, List<MessageMentionResponse>> mentionsByMessage = mentionRepository == null
                ? Map.of() : mentionRepository.findByMessageIds(messageIds);
        Map<UUID, ReplyRefResponse> replyRefsById = replyRefsById(rows.stream()
                .map(MessageRow::replyToId)
                .filter(Objects::nonNull)
                .toList(), viewerId, scopeReplyRefsToViewer);
        Map<UUID, MessageE2eeRow> e2eeById = new HashMap<>();
        for (MessageE2eeRow e2eeRow : messageRepository.findE2eeByIdIn(messageIds)) {
            e2eeById.put(e2eeRow.id(), e2eeRow);
        }

        return rows.stream()
                .map(row -> toResponse(row,
                        attachmentsByMessage.getOrDefault(row.id(), List.of()),
                        reactionsByMessage.getOrDefault(row.id(), List.of()),
                        row.replyToId() == null ? null : replyRefsById.get(row.replyToId()),
                        mentionsByMessage.getOrDefault(row.id(), List.of()),
                        e2eeById.get(row.id()), sync))
                .toList();
    }

    private static MessageResponse toResponse(MessageRow row,
                                              List<AttachmentResponse> attachments,
                                              List<ReactionView> reactions,
                                              ReplyRefResponse replyTo,
                                              List<MessageMentionResponse> mentions,
                                              MessageE2eeRow e2ee,
                                              boolean sync) {
        boolean deleted = row.deletedAt() != null;
        return new MessageResponse(
                row.id(), row.conversationId(), row.seq(), row.senderId(), row.senderDisplayName(),
                row.type().name(), deleted ? null : row.content(), row.clientMessageId(),
                sync && replyTo == null ? null : row.replyToId(),
                replyTo, deleted ? List.of() : attachments, deleted ? List.of() : reactions,
                row.createdAt(), row.editedAt(), row.deletedAt(), deleted ? List.of() : mentions,
                !deleted && row.mentionAll(), row.changeVersion(), row.generation(),
                e2ee == null ? null : e2ee.encryption(),
                e2ee == null || deleted ? null : E2eeEnvelopes.parse(e2ee.e2eeEnvelopes()),
                row.expiresAt());
    }

    /**
     * One IN query → per-message emoji summaries, ordered by emoji for a
     * stable wire array. {@code byMe} is computed against {@code viewerId}.
     */
    private Map<UUID, List<ReactionView>> reactionsByMessage(Collection<UUID> messageIds,
                                                           UUID viewerId) {
        if (messageIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Map<String, List<UUID>>> grouped = new LinkedHashMap<>();
        for (ReactionRow row : reactionRepository.findRowsByMessageIdIn(messageIds)) {
            grouped.computeIfAbsent(row.messageId(), k -> new TreeMap<>())
                    .computeIfAbsent(row.emoji(), k -> new ArrayList<>())
                    .add(row.userId());
        }
        Map<UUID, List<ReactionView>> result = new LinkedHashMap<>();
        grouped.forEach((messageId, byEmoji) -> result.put(messageId,
                byEmoji.entrySet().stream()
                        .map(e -> new ReactionView(
                                e.getKey(), e.getValue().size(), e.getValue().contains(viewerId)))
                        .toList()));
        return result;
    }

    /**
     * One IN query → reply-target previews. A soft-deleted target keeps its
     * id and sender but loses its content ({@code deleted=true} renders the
     * "Tin nhắn đã bị xóa" placeholder — plan §9.3.6).
     *
     * <p>Every read model is admission-scoped: a target the viewer was not a
     * member for is dropped, the same strip the realtime fan-out applies per
     * recipient. Shared broadcast frames cannot encode one admission answer
     * per recipient, so {@link #toBroadcastResponse} passes
     * {@code scopeToViewer=false} and lets delivery filter instead.
     */
    private Map<UUID, ReplyRefResponse> replyRefsById(Collection<UUID> replyToIds, UUID viewerId,
                                                    boolean scopeToViewer) {
        if (replyToIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ReplyRefResponse> result = new LinkedHashMap<>();
        List<ReplyRefRow> refs = scopeToViewer
                ? messageRepository.findAdmittedReplyRefsByIdIn(viewerId, replyToIds)
                : messageRepository.findReplyRefsByIdIn(replyToIds);
        for (ReplyRefRow row : refs) {
            // An expired target previews as deleted even before the purge lands.
            boolean deleted = row.deletedAt() != null
                    || (row.expiresAt() != null && !row.expiresAt().isAfter(clock.instant()));
            boolean encrypted = row.encryption() != null;
            result.put(row.id(), new ReplyRefResponse(
                    row.id(), row.senderId(), row.senderDisplayName(), row.type().name(),
                    deleted || encrypted ? null : row.content(), deleted, row.createdAt(), encrypted));
        }
        return result;
    }

    private AttachmentResponse toAttachmentResponse(MessageAttachment attachment) {
        return new AttachmentResponse(
                attachment.getId(),
                storageService.resolveUrl(attachment.getStorageKey()),
                attachment.getOriginalName(),
                attachment.getMimeType(),
                attachment.getSizeBytes(),
                attachment.getWidth(),
                attachment.getHeight(),
                attachment.getDurationMs(),
                attachment.getBlurHash());
    }
}
