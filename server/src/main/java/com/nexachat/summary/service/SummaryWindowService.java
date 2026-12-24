package com.nexachat.summary.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.model.SummaryPeriod;
import com.nexachat.summary.model.SummaryReadContext;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.model.SummaryWindow;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.repository.SummaryWindowRepository;
import com.nexachat.summary.support.SummaryPeriods;
@Service
@Profile("!test")
public class SummaryWindowService {

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final SummaryConsentRepository consentRepository;
    private final SummaryWindowRepository windowRepository;
    private final Clock clock;
    private final HardeningP6Properties p6Properties;

    public SummaryWindowService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            SummaryWindowRepository windowRepository,
            Clock clock) {
        this(conversationRepository, memberRepository, consentRepository, windowRepository, clock,
                new HardeningP6Properties());
    }

    @Autowired
    public SummaryWindowService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            SummaryWindowRepository windowRepository,
            Clock clock,
            ObjectProvider<HardeningP6Properties> p6PropertiesProvider) {
        this(conversationRepository, memberRepository, consentRepository, windowRepository, clock,
                p6PropertiesProvider != null
                        ? p6PropertiesProvider.getIfAvailable(HardeningP6Properties::new)
                        : new HardeningP6Properties());
    }

    public SummaryWindowService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            SummaryWindowRepository windowRepository,
            Clock clock,
            HardeningP6Properties p6Properties) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.consentRepository = consentRepository;
        this.windowRepository = windowRepository;
        this.clock = clock;
        this.p6Properties = p6Properties == null ? new HardeningP6Properties() : p6Properties;
    }

    @Transactional(readOnly = true)
    public SummaryReadContext load(UUID conversationId, UUID userId, SummaryRequest request) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND,
                        "Conversation not found"));
        ConversationMember member = memberRepository.findByConversation_IdAndUser_Id(conversationId, userId)
                .orElseThrow(() -> p6Properties.isNormalizeNotMemberOracle()
                        ? ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found")
                        : ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation membership required"));
        // Membership gates the e2ee flag so a non-member cannot probe it.
        if (conversation.isE2eeEnabled()) {
            throw ApiException.of(ApiErrorCode.E2EE_AI_UNAVAILABLE,
                    "AI features are unavailable in encrypted conversations");
        }

        Long afterSeq = request.scope() == SummaryScope.UNREAD ? member.getLastReadSeq() : null;
        Instant fromInclusive = null;
        Instant toExclusive = null;
        SummaryPeriod period = null;
        if (request.scope() == SummaryScope.TODAY) {
            // The device's local day (Vietnam when the client sends no zone). UNREAD and LAST_N
            // never read the zone: the read marker and the count define them.
            period = SummaryPeriods.today(clock.instant(), request.timeZone());
            fromInclusive = period.start();
            toExclusive = period.end();
        }

        List<SummaryMessage> messages = windowRepository.findWindow(
                conversationId, request, afterSeq, fromInclusive, toExclusive, member.getJoinedAt());
        SummaryConsentRepository.ConsentSnapshot consent = consentRepository.snapshot(userId);
        return new SummaryReadContext(
                new SummaryWindow(conversationId, 0, 0, messages),
                consent.consented(),
                consent.epoch(),
                period,
                member.getJoinedAt());
    }

    @Transactional(readOnly = true)
    public void requireCurrentSources(UUID userId, SummaryReadContext context) {
        requireCurrentSources(userId, context, false);
    }

    /** Holds no locks across provider I/O. Use only for cache writes and JSON serialization. */
    @Transactional
    public <T> T withCurrentSources(UUID userId, SummaryReadContext context,
            Function<SummaryConsentRepository.ConsentSnapshot, T> action) {
        SummaryConsentRepository.ConsentSnapshot consent = consentRepository.lockForResponse(userId);
        if (consent.epoch() < 0) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        UUID conversationId = context.window().conversationId();
        if (!windowRepository.lockConversation(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        requireCurrentSources(userId, context, true);
        return action.apply(consent);
    }

    private void requireCurrentSources(UUID userId, SummaryReadContext context, boolean lockMembership) {
        UUID conversationId = context.window().conversationId();
        SummaryWindowRepository.WindowAccess access = windowRepository.currentAccess(conversationId, userId, lockMembership)
                .filter(current -> current.admittedFrom().equals(context.admittedFrom()))
                .orElseThrow(() -> windowRepository.requesterIsActive(userId)
                        ? ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation membership changed")
                        : ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (access.e2eeEnabled()) {
            throw ApiException.of(ApiErrorCode.E2EE_AI_UNAVAILABLE,
                    "AI features are unavailable in encrypted conversations");
        }
        if (!windowRepository.sourcesUnchanged(userId, context)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Summary sources changed; refresh the summary");
        }
    }
}
