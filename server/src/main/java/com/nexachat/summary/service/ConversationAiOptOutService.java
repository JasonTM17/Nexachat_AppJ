package com.nexachat.summary.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;
import java.util.UUID;
import com.nexachat.summary.dto.ConversationAiOptOutResponse;
import com.nexachat.summary.event.ConversationAiOptOutEvent;
import com.nexachat.summary.repository.JdbcConversationAiOptOutRepository;
/**
 * Member-scoped, idempotent AI opt-out use cases. The state applies only to
 * the caller's own messages in the conversation.
 */
@Service
@Profile("!test")
public class ConversationAiOptOutService {

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final JdbcConversationAiOptOutRepository repository;
    private final ApplicationEventPublisher eventPublisher;

    public ConversationAiOptOutService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            JdbcConversationAiOptOutRepository repository,
            ApplicationEventPublisher eventPublisher) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.repository = repository;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public ConversationAiOptOutResponse read(UUID conversationId, UUID userId) {
        requireMember(conversationId, userId);
        return new ConversationAiOptOutResponse(
                conversationId, repository.isOptedOut(conversationId, userId));
    }

    @Transactional
    public ConversationAiOptOutResponse optOut(UUID conversationId, UUID userId) {
        requireMember(conversationId, userId);
        Set<UUID> messageIds = repository.optOut(conversationId, userId);
        eventPublisher.publishEvent(new ConversationAiOptOutEvent(conversationId, userId, messageIds));
        return new ConversationAiOptOutResponse(conversationId, true);
    }

    @Transactional
    public ConversationAiOptOutResponse clear(UUID conversationId, UUID userId) {
        requireMember(conversationId, userId);
        repository.clearOptOut(conversationId, userId);
        return new ConversationAiOptOutResponse(conversationId, false);
    }

    private void requireMember(UUID conversationId, UUID userId) {
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation membership required");
        }
    }
}
