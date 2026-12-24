package com.nexachat.message.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.MessageMentionRequest;
import com.nexachat.message.dto.MessageMentionResponse;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.message.entity.Message;
public class GroupMentionValidatorTest {
    private final UUID chat = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final ConversationMemberRepository members = mock(ConversationMemberRepository.class);
    private final GroupMentionValidator validator;

    public GroupMentionValidatorTest() {
        var chats = mock(ConversationRepository.class);
        var group = mock(Conversation.class);
        when(group.getType()).thenReturn(Conversation.Type.GROUP);
        when(chats.findById(chat)).thenReturn(Optional.of(group));
        validator = new GroupMentionValidator(chats, members);
    }

    @Test
    public void onlyAdminsCanMentionEveryone() {
        var member = mock(ConversationMember.class);
        when(members.findByConversation_IdAndUser_Id(chat, actor)).thenReturn(Optional.of(member));
        when(member.getRole()).thenReturn(ConversationMember.Role.MEMBER);
        var denied = assertThrows(ApiException.class, () -> validator.validate(
                chat, actor, Message.Type.TEXT, "@all", List.of(), true, List.of()));
        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        when(member.getRole()).thenReturn(ConversationMember.Role.ADMIN);
        assertThat(validator.validate(chat, actor, Message.Type.TEXT, "@all", List.of(), true, List.of())
                .mentionAll()).isTrue();
    }

    @Test
    public void editingCanStripAnOldMentionButCannotAddANewOneForADepartedMember() {
        var previous = new MessageMentionResponse(target, 0, 2);
        var old = new MessageMentionRequest(target, 0, 2);
        assertThat(validator.validate(chat, actor, Message.Type.TEXT, "@A", List.of(old), false,
                List.of(previous)).mentions()).isEmpty();
        var moved = new MessageMentionRequest(target, 1, 2);
        var denied = assertThrows(ApiException.class, () -> validator.validate(chat, actor,
                Message.Type.TEXT, " @A", List.of(moved), false, List.of(previous)));
        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void rejectsOffsetInsideSurrogatePair() {
        when(members.findMemberUserIds(chat)).thenReturn(List.of(target));
        var invalid = new MessageMentionRequest(target, 1, 2);
        var error = assertThrows(ApiException.class, () -> validator.validate(chat, actor,
                Message.Type.TEXT, "🙂@A", List.of(invalid), false, List.of()));
        assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }
}
