package com.nexachat.conversation;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.WallpaperRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Per-member chat wallpaper (V57, R3). Like mute/archive/pin, every operation
 * touches only the caller's own {@code conversation_members} row: a wallpaper
 * is a personal theme, never a shared conversation property. AuthZ follows the
 * codebase order: conversation existence (404) before membership (403) before
 * body validation (400). Both operations are idempotent.
 */
@Service
public class ConversationWallpaperService {

    static final int MAX_DIM = 100;

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;

    public ConversationWallpaperService(ConversationRepository conversationRepository,
                                         ConversationMemberRepository memberRepository) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
    }

    /**
     * Sets or resets the caller's own wallpaper for the conversation.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER},
     *                      {@code VALIDATION_FAILED}
     */
    @Transactional
    public void setWallpaper(UUID userId, UUID conversationId, WallpaperRequest request) {
        ConversationMember member = requireMember(conversationId, userId);
        String key = request == null ? null : request.key();
        int dim = request == null ? 0 : request.dim();
        boolean hasKey = key != null && !key.isBlank();
        if (!hasKey && dim != 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "dim requires a wallpaper key");
        }
        if (dim < 0 || dim > MAX_DIM) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "dim must be between 0 and " + MAX_DIM);
        }
        member.setWallpaper(hasKey ? key : null, dim);
        memberRepository.save(member);
    }

    /** Resets the caller's wallpaper to the default theme; idempotent. */
    @Transactional
    public void clearWallpaper(UUID userId, UUID conversationId) {
        ConversationMember member = requireMember(conversationId, userId);
        member.setWallpaper(null, 0);
        memberRepository.save(member);
    }

    private ConversationMember requireMember(UUID conversationId, UUID userId) {
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        return memberRepository
                .findByConversation_IdAndUser_Id(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER,
                        "Not a member of this conversation"));
    }
}
