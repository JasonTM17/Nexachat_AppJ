package com.nexachat.e2ee;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.conversation.ConversationUpdatedEvent;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.e2ee.dto.ConversationE2eeStateResponse;
import com.nexachat.message.MessageService;
import com.nexachat.rag.VectorCache;
import com.nexachat.user.User;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

/**
 * The {@code e2ee_enabled} flag on DIRECT conversations. Enabling requires
 * every member to own at least one active device, otherwise peers could never
 * wrap a key for them. A change posts a SYSTEM line and publishes the regular
 * {@code CONVERSATION_UPDATED} snapshot so both clients refresh in place.
 */
@Service
@Profile("!test")
public class E2eeConversationService {

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final E2eeDeviceService deviceService;
    private final MessageService messageService;
    private final ApplicationEventPublisher eventPublisher;
    private final E2eeProperties e2eeProperties;
    private final JdbcTemplate jdbcTemplate;
    private final VectorCache vectorCache;

    public E2eeConversationService(ConversationRepository conversationRepository,
                                   ConversationMemberRepository memberRepository,
                                   UserRepository userRepository,
                                   E2eeDeviceService deviceService,
                                   MessageService messageService,
                                   ApplicationEventPublisher eventPublisher,
                                   E2eeProperties e2eeProperties) {
        this(conversationRepository, memberRepository, userRepository, null,
                deviceService, messageService, eventPublisher, e2eeProperties, (JdbcTemplate) null, (VectorCache) null);
    }

    public E2eeConversationService(ConversationRepository conversationRepository,
                                   ConversationMemberRepository memberRepository,
                                   UserRepository userRepository,
                                   UserBlockRepository blockRepository,
                                   E2eeDeviceService deviceService,
                                   MessageService messageService,
                                   ApplicationEventPublisher eventPublisher,
                                   E2eeProperties e2eeProperties) {
        this(conversationRepository, memberRepository, userRepository, blockRepository,
                deviceService, messageService, eventPublisher, e2eeProperties, (JdbcTemplate) null, (VectorCache) null);
    }

    @Autowired
    public E2eeConversationService(ConversationRepository conversationRepository,
                                   ConversationMemberRepository memberRepository,
                                   UserRepository userRepository,
                                   UserBlockRepository blockRepository,
                                   E2eeDeviceService deviceService,
                                   MessageService messageService,
                                   ApplicationEventPublisher eventPublisher,
                                   E2eeProperties e2eeProperties,
                                   ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
                                   ObjectProvider<VectorCache> vectorCacheProvider) {
        this(conversationRepository, memberRepository, userRepository, blockRepository,
                deviceService, messageService, eventPublisher, e2eeProperties,
                jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null,
                vectorCacheProvider != null ? vectorCacheProvider.getIfAvailable() : null);
    }

    public E2eeConversationService(ConversationRepository conversationRepository,
                                   ConversationMemberRepository memberRepository,
                                   UserRepository userRepository,
                                   UserBlockRepository blockRepository,
                                   E2eeDeviceService deviceService,
                                   MessageService messageService,
                                   ApplicationEventPublisher eventPublisher,
                                   E2eeProperties e2eeProperties,
                                   JdbcTemplate jdbcTemplate,
                                   VectorCache vectorCache) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
        this.deviceService = deviceService;
        this.messageService = messageService;
        this.eventPublisher = eventPublisher;
        this.e2eeProperties = e2eeProperties;
        this.jdbcTemplate = jdbcTemplate;
        this.vectorCache = vectorCache;
    }

    @Transactional(readOnly = true)
    public ConversationE2eeStateResponse getState(UUID userId, UUID conversationId) {
        Conversation conversation = requireDirectForMember(conversationId, userId);
        return state(conversation, userId);
    }

    private void purgeDerivedAiData(UUID conversationId) {
        List<UUID> messageIds = List.of();
        if (jdbcTemplate != null) {
            messageIds = jdbcTemplate.queryForList(
                    "SELECT id FROM messages WHERE conversation_id = ? ORDER BY id",
                    UUID.class, conversationId);
            jdbcTemplate.update("""
                    DELETE FROM message_embeddings
                    WHERE message_id IN (SELECT id FROM messages WHERE conversation_id = ?)
                    """, conversationId);
            jdbcTemplate.update("""
                    DELETE FROM message_translations
                    WHERE message_id IN (SELECT id FROM messages WHERE conversation_id = ?)
                    """, conversationId);
            jdbcTemplate.update("DELETE FROM message_summaries WHERE conversation_id = ?", conversationId);
            jdbcTemplate.update("DELETE FROM rag_ask_cache WHERE conversation_id = ?", conversationId);
        }
        evictVectors(messageIds);
    }

    private void evictVectors(List<UUID> messageIds) {
        if (vectorCache == null || messageIds == null || messageIds.isEmpty()) {
            return;
        }
        List<UUID> copy = List.copyOf(messageIds);
        vectorCache.removeMessageIds(copy);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    vectorCache.removeMessageIds(copy);
                }
            });
        }
    }

    @Transactional
    public ConversationE2eeStateResponse setEnabled(UUID userId, UUID conversationId, boolean enabled) {
        userRepository.lockForKeyShareSorted(List.of(userId));
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        requireDirect(conversation);
        enforceDirectBlockPolicyOnSet(conversationId, userId, enabled);

        if (conversation.isE2eeEnabled() == enabled) {
            return state(conversation, userId);
        }
        // Experimental v1 is off by default: a false->true activation is denied
        // before any device-readiness work or state write. Idempotent calls and
        // explicit disable never consult the gate.
        if (enabled && !e2eeProperties.isV1ActivationEnabled()) {
            throw ApiException.of(ApiErrorCode.E2EE_V1_ACTIVATION_DISABLED,
                    "Experimental E2EE v1 activation is disabled on this server");
        }
        List<UUID> memberIds = List.of();
        if (enabled) {
            memberIds = memberRepository.findMemberUserIds(conversationId);
            if (!deviceService.allMembersHaveDevices(memberIds)) {
                throw ApiException.of(ApiErrorCode.E2EE_PEER_NOT_READY,
                        "Every member needs at least one registered device");
            }
        }
        conversation.setE2eeEnabled(enabled);
        if (enabled) {
            // A fresh activation picks the strongest available wire version:
            // v2 (sender-signed) only when every active member device has
            // published an Ed25519 signing key AND the conversation has no
            // legacy E2EE_V1 rows (those must stay decryptable in v1 chats).
            // An already-enabled conversation is a no-op above, so upgrades
            // happen by turning E2EE off and on again; a conversation with v1
            // history stays on v1 (start a fresh chat for v2).
            conversation.setE2eeVersion(
                    !messageService.hasLegacyEncryptedMessages(conversationId)
                            && deviceService.allMembersHaveSigningKeys(memberIds) ? 2 : 1);
        }
        conversationRepository.save(conversation);
        if (enabled) {
            purgeDerivedAiData(conversationId);
            eventPublisher.publishEvent(new ConversationE2eeEnabledEvent(conversationId));
        }

        User actor = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        messageService.postSystemMessage(userId, conversationId,
                actor.getDisplayName()
                        + (enabled ? " turned on end-to-end encryption"
                                   : " turned off end-to-end encryption"));
        ConversationUpdatePayload payload = new ConversationUpdatePayload(
                conversationId, conversation.getTitle(), conversation.getAvatarUrl(),
                "UPDATED", memberRepository.findMembers(conversationId),
                conversation.isE2eeEnabled(),
                conversation.getDisappearingSeconds() == null
                        ? 0 : conversation.getDisappearingSeconds(),
                conversation.getWallpaperKey(),
                conversation.getWallpaperDim());
        eventPublisher.publishEvent(new ConversationUpdatedEvent(conversationId, payload, List.of()));
        return state(conversation, userId);
    }

    private ConversationE2eeStateResponse state(Conversation conversation, UUID viewerId) {
        List<UUID> memberIds = memberRepository.findMemberUserIds(conversation.getId());
        if (isDirectBlockedEitherDirection(conversation.getId(), viewerId)) {
            memberIds = List.of(viewerId);
        }
        return new ConversationE2eeStateResponse(
                conversation.isE2eeEnabled(), deviceService.activeDevicesForMembers(memberIds),
                e2eeProperties.isV1ActivationEnabled(), conversation.getE2eeVersion());
    }

    private void enforceDirectBlockPolicyOnSet(UUID conversationId, UUID userId, boolean enabled) {
        if (blockRepository == null) {
            return;
        }
        List<UUID> peers = memberRepository.findOtherMemberIds(conversationId, userId);
        if (peers.isEmpty()) {
            return;
        }
        UUID peerId = peers.get(0);
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(userId, peerId)) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(peerId, userId)) {
            if (enabled) {
                throw ApiException.of(ApiErrorCode.E2EE_PEER_NOT_READY,
                        "Every member needs at least one registered device");
            }
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "Cannot change end-to-end encryption in this conversation");
        }
    }

    private boolean isDirectBlockedEitherDirection(UUID conversationId, UUID viewerId) {
        if (blockRepository == null) {
            return false;
        }
        List<UUID> peers = memberRepository.findOtherMemberIds(conversationId, viewerId);
        return !peers.isEmpty() && blockRepository.existsBetweenEitherDirection(viewerId, peers.get(0));
    }

    private Conversation requireDirectForMember(UUID conversationId, UUID userId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        requireDirect(conversation);
        return conversation;
    }

    private void requireMember(UUID conversationId, UUID userId) {
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private static void requireDirect(Conversation conversation) {
        if (conversation.getType() != Conversation.Type.DIRECT) {
            throw ApiException.of(ApiErrorCode.E2EE_UNSUPPORTED_CONVERSATION,
                    "End-to-end encryption is only available for direct chats");
        }
    }
}
