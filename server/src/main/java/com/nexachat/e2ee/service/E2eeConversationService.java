package com.nexachat.e2ee.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.e2ee.dto.ConversationE2eeStateResponse;
import com.nexachat.message.service.MessageService;
import com.nexachat.rag.support.VectorCache;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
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
import com.nexachat.e2ee.config.E2eeProperties;
import com.nexachat.e2ee.event.ConversationE2eeEnabledEvent;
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
    private final E2eeSettingsService settingsService;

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
                                   ObjectProvider<VectorCache> vectorCacheProvider,
                                   ObjectProvider<E2eeSettingsService> settingsServiceProvider) {
        this(conversationRepository, memberRepository, userRepository, blockRepository,
                deviceService, messageService, eventPublisher, e2eeProperties,
                jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null,
                vectorCacheProvider != null ? vectorCacheProvider.getIfAvailable() : null,
                settingsServiceProvider != null ? settingsServiceProvider.getIfAvailable() : null);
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
        this(conversationRepository, memberRepository, userRepository, blockRepository,
                deviceService, messageService, eventPublisher, e2eeProperties,
                jdbcTemplate, vectorCache, null);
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
                                   VectorCache vectorCache,
                                   E2eeSettingsService settingsService) {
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
        this.settingsService = settingsService;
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
        // Pre-read participant ids and lock ALL participant user rows in canonical
        // UUID order before locking the conversation (users -> conversations).
        java.util.Set<UUID> participantIds = new java.util.TreeSet<>(
                java.util.Comparator.comparing(UUID::toString));
        participantIds.add(userId);
        List<UUID> preReadMembers = memberRepository.findMemberUserIds(conversationId);
        if (preReadMembers != null) {
            participantIds.addAll(preReadMembers);
        }
        userRepository.lockForKeyShareSorted(List.copyOf(participantIds));
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        requireDirect(conversation);
        enforceDirectBlockPolicyOnSet(conversationId, userId, enabled);

        if (conversation.isE2eeEnabled() == enabled) {
            return state(conversation, userId);
        }
        // Activation gate: a false->true activation is denied before any
        // device-readiness work or state write. Idempotent calls and explicit
        // disable never consult the gate. Runtime admin policy overrides the env default.
        E2eeSettingsService.EffectivePolicy policy = effectivePolicy();
        if (enabled && !policy.activationEnabled()) {
            throw ApiException.of(ApiErrorCode.E2EE_V1_ACTIVATION_DISABLED,
                    "End-to-end encryption activation is currently disabled by server policy");
        }
        List<UUID> memberIds = List.of();
        if (enabled) {
            memberIds = memberRepository.findMemberUserIds(conversationId);
            if (!deviceService.allMembersHaveDevices(memberIds)) {
                throw ApiException.of(ApiErrorCode.E2EE_PEER_NOT_READY,
                        "Every member needs at least one registered device");
            }
        }
        int nextVersion = conversation.getE2eeVersion();
        if (enabled) {
            // A fresh activation picks the strongest available wire version:
            // v2 (sender-signed) only when every active member device has
            // published an Ed25519 signing key AND the conversation has no
            // legacy E2EE_V1 rows (those must stay decryptable in v1 chats).
            // When admin sets requireV2=true, refuse v1 fallback explicitly.
            boolean canUseV2 = !messageService.hasLegacyEncryptedMessages(conversationId)
                    && deviceService.allMembersHaveSigningKeys(memberIds);
            if (policy.requireV2() && !canUseV2) {
                throw ApiException.of(ApiErrorCode.E2EE_V2_REQUIRED,
                        "Server policy requires signed E2EE v2 for new activations");
            }
            nextVersion = canUseV2 ? 2 : 1;
        }
        conversation.setE2eeEnabled(enabled);
        if (enabled) {
            conversation.setE2eeVersion(nextVersion);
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
        E2eeSettingsService.EffectivePolicy policy = effectivePolicy();
        return new ConversationE2eeStateResponse(
                conversation.isE2eeEnabled(), deviceService.activeDevicesForMembers(memberIds),
                policy.activationEnabled(), conversation.getE2eeVersion(),
                policy.requireV2(), policy.settingsUiEnabled(), policy.serverManagedActivation());
    }

    private E2eeSettingsService.EffectivePolicy effectivePolicy() {
        if (settingsService != null) {
            return settingsService.effectivePolicy();
        }
        boolean envDefault = e2eeProperties != null && e2eeProperties.isV1ActivationEnabled();
        return new E2eeSettingsService.EffectivePolicy(
                0L, envDefault, null, envDefault, false, false, null,
                E2eeDeviceService.MAX_ACTIVE_DEVICES, null, null, null);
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
