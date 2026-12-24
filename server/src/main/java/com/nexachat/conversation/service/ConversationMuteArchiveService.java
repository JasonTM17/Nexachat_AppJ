package com.nexachat.conversation.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.MuteRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
/**
 * Per-member conversation mute and archive preferences.
 *
 * <p>Every operation mutates only the caller's own {@code conversation_members}
 * row, so one member's preference can never be observed or
 * changed by another member. AuthZ follows the codebase order: conversation
 * existence ({@code 404}) before membership ({@code 403}) before body validation
 * ({@code 400}), so a non-member cannot probe which bodies would be valid.
 *
 * <p>All four operations are idempotent: repeating an identical call converges
 * on the same stored state and returns success.
 */
@Service
public class ConversationMuteArchiveService {

    /** Upper bound for a timed mute; {@code forever} is the explicit escape hatch. */
    public static final Duration MAX_MUTE_DURATION = Duration.ofDays(365);

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final Clock clock;

    @Autowired
    public ConversationMuteArchiveService(ConversationRepository conversationRepository,
                                          ConversationMemberRepository memberRepository) {
        this(conversationRepository, memberRepository, Clock.systemUTC());
    }

    public ConversationMuteArchiveService(ConversationRepository conversationRepository,
                                   ConversationMemberRepository memberRepository,
                                   Clock clock) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.clock = clock;
    }

    /**
     * Mutes the caller's view of the conversation forever or until
     * {@code request.mutedUntil}.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER},
     *                      {@code VALIDATION_FAILED}
     */
    @Transactional
    public void mute(UUID userId, UUID conversationId, MuteRequest request) {
        requireMember(conversationId, userId);
        Instant now = clock.instant();
        boolean forever = request != null && Boolean.TRUE.equals(request.forever());
        Instant until = request == null ? null : request.mutedUntil();

        if (forever) {
            if (until != null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Specify only one of mutedUntil or forever");
            }
        } else {
            if (until == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Specify mutedUntil or forever");
            }
            if (!until.isAfter(now)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "mutedUntil must be in the future");
            }
            if (until.isAfter(now.plus(MAX_MUTE_DURATION))) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "mutedUntil must be at most 365 days from now");
            }
        }
        changeMuteFlag(conversationId, userId, true, until);
    }

    /**
     * Clears the caller's mute. Idempotent: clearing an unmuted row is a no-op.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER}
     */
    @Transactional
    public void unmute(UUID userId, UUID conversationId) {
        requireConversation(conversationId);
        changeMuteFlag(conversationId, userId, false, null);
    }

    /**
     * Archives the caller's view of the conversation (hidden from the default
     * inbox). Idempotent.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER}
     */
    @Transactional
    public void archive(UUID userId, UUID conversationId) {
        changeArchiveFlag(conversationId, userId, true);
    }

    /**
     * Restores an archived conversation to the caller's default inbox. Idempotent.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER}
     */
    @Transactional
    public void unarchive(UUID userId, UUID conversationId) {
        changeArchiveFlag(conversationId, userId, false);
    }

    /**
     * Marks a fully-read conversation unread for the caller only. Sets
     * {@code lastReadSeq} to {@code lastMessageSeq - 1} so {@code unreadCount}
     * becomes at least 1. Does not broadcast {@code MESSAGE_READ} — peers keep
     * their existing ticks. Idempotent when the row is already unread or empty.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER}
     */
    @Transactional
    public void markUnread(UUID userId, UUID conversationId) {
        requireMember(conversationId, userId);
        if (memberRepository.markLatestUnread(conversationId, userId) == 0
                && !memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private void changeMuteFlag(UUID conversationId, UUID userId, boolean muted, Instant until) {
        if (memberRepository.updateMute(conversationId, userId, muted, until) != 1) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private void changeArchiveFlag(UUID conversationId, UUID userId, boolean archived) {
        requireConversation(conversationId);
        if (memberRepository.updateArchived(conversationId, userId, archived) != 1) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    /**
     * Verifies membership without loading a stale row, enforcing 404 before 403.
     */
    private void requireMember(UUID conversationId, UUID userId) {
        requireConversation(conversationId);
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private void requireConversation(UUID conversationId) {
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
    }
}
