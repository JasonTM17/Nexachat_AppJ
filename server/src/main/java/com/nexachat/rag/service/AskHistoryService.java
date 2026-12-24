package com.nexachat.rag.service;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.repository.SummaryConsentRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.model.VerifiedAskPriorTurn;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
/** Checks whether a previously published answer can still be shown or used as context. */
@Service
@Profile("!test")
public class AskHistoryService {
    private static final Duration RECEIPT_LIFETIME = Duration.ofMinutes(15);
    private static final Duration VALIDATION_WINDOW = Duration.ofMinutes(1);
    private static final int VALIDATIONS_PER_MINUTE = 60;

    private final AskHistoryReceiptCodec codec;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository members;
    private final SummaryConsentRepository consent;
    private final RagQuestionCache questionCache;
    private final RagRetrievalService retrieval;
    private final RateLimitService validationLimit;
    private final Clock clock;
    private final HardeningP5Properties p5Properties;

    public AskHistoryService(AskHistoryReceiptCodec codec, ConversationRepository conversations,
                             ConversationMemberRepository members, SummaryConsentRepository consent,
                             RagQuestionCache questionCache, RagRetrievalService retrieval,
                             RateLimitService validationLimit, Clock clock) {
        this(codec, conversations, members, consent, questionCache, retrieval, validationLimit, clock, null);
    }

    @Autowired
    public AskHistoryService(AskHistoryReceiptCodec codec, ConversationRepository conversations,
                             ConversationMemberRepository members, SummaryConsentRepository consent,
                             RagQuestionCache questionCache, RagRetrievalService retrieval,
                             RateLimitService validationLimit, Clock clock,
                             ObjectProvider<HardeningP5Properties> p5Properties) {
        this.codec = codec;
        this.conversations = conversations;
        this.members = members;
        this.consent = consent;
        this.questionCache = questionCache;
        this.retrieval = retrieval;
        this.validationLimit = validationLimit;
        this.clock = clock;
        this.p5Properties = p5Properties != null
                ? p5Properties.getIfAvailable(HardeningP5Properties::new)
                : new HardeningP5Properties();
    }

    @Transactional
    public List<ValidationResult> validate(UUID userId, UUID conversationId, List<String> tokens) {
        var budget = validationLimit.tryConsume("ask-history-validate|user:" + userId,
                VALIDATIONS_PER_MINUTE, VALIDATION_WINDOW);
        if (!budget.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "History validation limit exceeded",
                    Map.of("retryAfterSeconds", budget.retryAfterSeconds()));
        }
        if (members.findJoinedAt(conversationId, userId).isEmpty()) {
            if (!conversations.existsById(conversationId)) {
                throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
            }
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation membership required");
        }
        var consentSnapshot = consent.lockForResponse(userId);
        var context = questionCache.contextSnapshot(conversationId);
        // This matches the lock order used when publishing an answer.
        boolean contextCurrent = questionCache.lockContextForResponse(conversationId, context);
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        Instant admittedFrom = members.findJoinedAt(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation membership required"));
        if (!contextCurrent || consentSnapshot.epoch() < 0 || conversation.isE2eeEnabled()) {
            return Collections.nCopies(tokens.size(), ValidationResult.revoked());
        }
        var scope = new AskHistoryReceiptCodec.Scope(userId, conversationId, admittedFrom, context, consentSnapshot);
        List<ValidationResult> results = new ArrayList<>(tokens.size());
        for (String token : tokens) {
            results.add(validateToken(scope, token));
        }
        // A source can expire under the share lock. Discard determinations made before that boundary.
        if (!questionCache.contextUnchanged(conversationId, context)) {
            return Collections.nCopies(tokens.size(), ValidationResult.revoked());
        }
        return List.copyOf(results);
    }

    private ValidationResult validateToken(AskHistoryReceiptCodec.Scope scope, String token) {
        return codec.decode(token)
                .map(receipt -> {
                    ValidationReason reason = reason(scope, receipt);
                    return new ValidationResult(reason == ValidationReason.VALID, reason);
                })
                .orElseGet(ValidationResult::revoked);
    }

    public VerifiedHistory verifyTurns(AskHistoryReceiptCodec.Scope scope, List<VerifiedAskPriorTurn> priorTurns) {
        List<AskHistoryReceiptCodec.Receipt> receipts = new ArrayList<>(priorTurns.size());
        List<AskPriorTurn> turns = new ArrayList<>(priorTurns.size());
        for (VerifiedAskPriorTurn turn : priorTurns) {
            var receipt = codec.decode(turn.receipt()).orElse(null);
            if (receipt == null || !eligible(scope, receipt)
                    || !codec.matches(receipt, turn.question(), turn.answer())) {
                return VerifiedHistory.INVALID;
            }
            receipts.add(receipt);
            turns.add(new AskPriorTurn(turn.question(), turn.answer()));
        }
        return new VerifiedHistory(List.copyOf(turns), List.copyOf(receipts), true);
    }

    /** Reads one permission snapshot and closes it before the client performs HTTP I/O. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public boolean currentBeforeSend(AskHistoryReceiptCodec.Scope scope, VerifiedHistory history) {
        return scope.consent().equals(consent.snapshot(scope.userId()))
                && admittedFromUnchanged(scope)
                && questionCache.contextUnchanged(scope.conversationId(), scope.context())
                && dependenciesCurrent(scope, history);
    }

    public boolean admittedFromUnchanged(AskHistoryReceiptCodec.Scope scope) {
        return members.findJoinedAt(scope.conversationId(), scope.userId())
                .filter(scope.admittedFrom()::equals).isPresent();
    }

    public boolean dependenciesCurrent(AskHistoryReceiptCodec.Scope scope, VerifiedHistory history) {
        return history.valid() && history.receipts().stream().allMatch(receipt -> eligible(scope, receipt));
    }

    public String issue(AskHistoryReceiptCodec.Scope scope, VerifiedHistory history, AskSpeakerLookup.Binding speaker,
                 String question, String answer) {
        Instant now = clock.instant();
        // A clock that lags the database cannot mint a current history receipt.
        // The already-authorized answer can still be delivered normally.
        if (now.isBefore(scope.admittedFrom())) {
            return null;
        }
        Instant expiresAt = now.plus(RECEIPT_LIFETIME);
        Instant contextExpiry = scope.context().expiresAt();
        if (contextExpiry != null && contextExpiry.isBefore(expiresAt)) {
            expiresAt = contextExpiry;
        }
        var speakers = new LinkedHashSet<AskSpeakerLookup.Binding>();
        if (speaker != null) {
            speakers.add(speaker);
        }
        for (var receipt : history.receipts()) {
            speakers.addAll(receipt.speakers());
            if (receipt.expiresAt().isBefore(expiresAt)) {
                expiresAt = receipt.expiresAt();
            }
        }
        if (!now.isBefore(expiresAt) || speakers.size() > AskHistoryReceiptCodec.MAX_SPEAKERS) {
            return null;
        }
        return codec.encode(scope, List.copyOf(speakers), expiresAt, question, answer);
    }

    private boolean eligible(AskHistoryReceiptCodec.Scope scope, AskHistoryReceiptCodec.Receipt receipt) {
        return reason(scope, receipt) == ValidationReason.VALID;
    }

    /**
     * Granular verdict for one receipt. {@link ValidationReason#REVOKED} means the
     * grounding can no longer be trusted (identity/consent mismatch, undecodable
     * token, or a cited speaker's messages changed) and the answer must stay
     * hidden. {@link ValidationReason#STALE} means the receipt is authentic and
     * its speakers are intact but the context epoch moved on or the receipt
     * expired, so the answer may remain visible with a "source updated" notice.
     */
    private ValidationReason reason(AskHistoryReceiptCodec.Scope scope, AskHistoryReceiptCodec.Receipt receipt) {
        AskHistoryReceiptCodec.Scope receiptScope = receipt.scope();
        if (p5Properties.isReceiptWatermark()) {
            boolean identityMatch = scope.userId().equals(receiptScope.userId())
                    && scope.conversationId().equals(receiptScope.conversationId())
                    && scope.admittedFrom().equals(receiptScope.admittedFrom())
                    && scope.consent().equals(receiptScope.consent());
            if (!identityMatch || !speakersUnchanged(scope.conversationId(), receipt)) {
                return ValidationReason.REVOKED;
            }
            if (!clock.instant().isBefore(receipt.expiresAt())
                    || !scope.context().sameEpoch(receiptScope.context())) {
                return ValidationReason.STALE;
            }
            return ValidationReason.VALID;
        }
        if (!scope.equals(receiptScope) || !speakersUnchanged(scope.conversationId(), receipt)) {
            return ValidationReason.REVOKED;
        }
        if (!clock.instant().isBefore(receipt.expiresAt())) {
            return ValidationReason.STALE;
        }
        return ValidationReason.VALID;
    }

    private boolean speakersUnchanged(UUID conversationId, AskHistoryReceiptCodec.Receipt receipt) {
        return receipt.speakers().stream()
                .allMatch(speaker -> retrieval.speakerUnchanged(conversationId, speaker));
    }

    /** Why a history receipt failed validation; {@code VALID} means it passed. */
    public enum ValidationReason {
        VALID,
        STALE,
        REVOKED
    }

    /** Per-receipt validation outcome: {@code valid} plus the machine-readable reason. */
    public record ValidationResult(boolean valid, ValidationReason reason) {
        public static ValidationResult revoked() {
            return new ValidationResult(false, ValidationReason.REVOKED);
        }
    }

    public record VerifiedHistory(List<AskPriorTurn> turns, List<AskHistoryReceiptCodec.Receipt> receipts, boolean valid) {
        public static final VerifiedHistory NONE = new VerifiedHistory(List.of(), List.of(), true);
        public static final VerifiedHistory INVALID = new VerifiedHistory(List.of(), List.of(), false);

        public boolean isEmpty() {
            return receipts.isEmpty();
        }
    }
}
