package com.nexachat.message.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.MessageMentionRequest;
import com.nexachat.message.dto.MessageMentionResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.nexachat.message.entity.Message;
/** Validates group membership, role and UTF-16 ranges in the caller's transaction. */
public final class GroupMentionValidator {
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;

    public GroupMentionValidator(ConversationRepository conversationRepository,
                          ConversationMemberRepository memberRepository) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
    }

    private record MentionRange(int start, int end, MessageMentionResponse mention) {
    }

    public record MentionState(List<MessageMentionResponse> mentions, boolean mentionAll) {
    }

    public MentionState validate(UUID conversationId, UUID actorId, Message.Type type,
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
}
