package com.nexachat.reminder.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.repository.RequestIdempotencyRepository;
import com.nexachat.reminder.dto.CreateReminderRequest;
import com.nexachat.reminder.dto.ReminderResponse;
import com.nexachat.reminder.dto.UpdateReminderRequest;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.reminder.entity.ConversationReminder;
import com.nexachat.reminder.event.ReminderScheduleChangedEvent;
import com.nexachat.reminder.model.ReminderCreateResult;
import com.nexachat.reminder.model.ReminderRepeat;
import com.nexachat.reminder.repository.ConversationReminderRepository;
/**
 * M-15: reminders must not be created or edited in E2EE conversations (their
 * title is stored as server-side plaintext). Listing and deleting existing
 * rows stays backward compatible.
 */
@ExtendWith(MockitoExtension.class)
public class ReminderServiceTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private ConversationReminderRepository reminderRepository;
    @Mock
    private RequestIdempotencyRepository idempotencyRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private UserRepository userRepository;

    private ReminderService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID reminderId = UUID.randomUUID();

    private User user;
    private Conversation conversation;
    private ConversationMember member;

    @BeforeEach
    public void setUp() {
        service = new ReminderService(conversationRepository, memberRepository,
                reminderRepository, idempotencyRepository, eventPublisher, userRepository, null);
        user = User.create("+84901112233", "hash", "Alice");
        ReflectionTestUtils.setField(user, "id", userId);
        conversation = Conversation.direct(user, "a:b");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        member = ConversationMember.join(conversation, user, ConversationMember.Role.MEMBER);
        lenient().when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(conversationRepository.findById(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member));
    }

    private CreateReminderRequest createRequest() {
        return new CreateReminderRequest("Standup", Instant.now().plus(1, ChronoUnit.HOURS), "NONE");
    }

    @Test
    public void createInE2eeConversationIsRejectedBeforePersisting() {
        conversation.setE2eeEnabled(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.create(userId, conversationId, createRequest(), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.E2EE_REQUIRED);
        assertThat(ex.getHttpStatus()).isEqualTo(409);
        verify(reminderRepository, never()).save(any());
        verify(reminderRepository, never()).countActive(any());
        verify(idempotencyRepository, never()).insert(any(), any(), any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void createStoresNonCanonicalUuidSpellingsUnderTheCanonicalKey() {
        conversation.setE2eeEnabled(false);
        Instant remindAt = Instant.now().plus(2, ChronoUnit.HOURS);
        String canonical = "00000001-0001-0001-0001-000000000001";
        when(reminderRepository.countActive(conversationId)).thenReturn(0L);
        when(reminderRepository.save(any(ConversationReminder.class))).thenAnswer(invocation -> {
            ConversationReminder saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", reminderId);
            return saved;
        });
        when(idempotencyRepository.findByUserIdAndKey(userId, canonical)).thenReturn(Optional.empty());
        when(idempotencyRepository.insert(eq(userId), eq(canonical), any(), any(), any())).thenReturn(1);

        ReminderCreateResult created = service.create(userId, conversationId,
                new CreateReminderRequest("Standup", remindAt, "NONE"), "1-1-1-1-1");

        assertThat(created.created()).isTrue();
        verify(idempotencyRepository).insert(eq(userId), eq(canonical), any(), any(), any());
        verify(idempotencyRepository, never()).insert(eq(userId), eq("1-1-1-1-1"), any(), any(), any());
    }

    @Test
    public void updateInE2eeConversationIsRejectedBeforeMutating() {
        conversation.setE2eeEnabled(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.update(userId, conversationId, reminderId,
                        new UpdateReminderRequest("Changed", null, null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.E2EE_REQUIRED);
        assertThat(ex.getHttpStatus()).isEqualTo(409);
        verify(reminderRepository, never()).findByIdForUpdate(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void createAndUpdateStillWorkInPlaintextConversation() {
        conversation.setE2eeEnabled(false);
        Instant remindAt = Instant.now().plus(2, ChronoUnit.HOURS);
        when(reminderRepository.countActive(conversationId)).thenReturn(0L);
        when(reminderRepository.save(any(ConversationReminder.class))).thenAnswer(invocation -> {
            ConversationReminder saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", reminderId);
            return saved;
        });

        ReminderCreateResult created = service.create(userId, conversationId,
                new CreateReminderRequest("  Standup  ", remindAt, "DAILY"), null);

        assertThat(created.created()).isTrue();
        assertThat(created.reminder().title()).isEqualTo("Standup");
        assertThat(created.reminder().repeat()).isEqualTo(ReminderRepeat.DAILY);
        assertThat(created.reminder().id()).isEqualTo(reminderId);
        verify(eventPublisher).publishEvent(any(ReminderScheduleChangedEvent.class));

        ConversationReminder stored = ConversationReminder.create(
                conversation, user, "Standup", remindAt, ReminderRepeat.DAILY);
        ReflectionTestUtils.setField(stored, "id", reminderId);
        when(reminderRepository.findByIdForUpdate(reminderId)).thenReturn(Optional.of(stored));

        ReminderResponse updated = service.update(userId, conversationId, reminderId,
                new UpdateReminderRequest("Renamed", null, null));

        assertThat(updated.title()).isEqualTo("Renamed");
        assertThat(stored.getTitle()).isEqualTo("Renamed");
        ArgumentCaptor<ReminderScheduleChangedEvent> events =
                ArgumentCaptor.forClass(ReminderScheduleChangedEvent.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(events.capture());
        assertThat(events.getAllValues()).allMatch(event -> reminderId.equals(event.reminderId()));
    }

    @Test
    public void listAndDeleteRemainAvailableForExistingRowsInE2eeConversation() {
        conversation.setE2eeEnabled(true);
        ConversationReminder stored = ConversationReminder.create(
                conversation, user, "Before encryption",
                Instant.now().plus(2, ChronoUnit.HOURS), ReminderRepeat.NONE);
        ReflectionTestUtils.setField(stored, "id", reminderId);
        when(reminderRepository.findUpcoming(eq(conversationId), any(), any(PageRequest.class)))
                .thenReturn(List.of(stored));
        when(reminderRepository.findByIdForUpdate(reminderId)).thenReturn(Optional.of(stored));

        List<ReminderResponse> listed = service.list(userId, conversationId);

        assertThat(listed).extracting(ReminderResponse::title)
                .containsExactly("Before encryption");
        assertThat(listed.get(0).canEdit()).isTrue();

        service.delete(userId, conversationId, reminderId);

        verify(reminderRepository).delete(stored);
        verify(eventPublisher).publishEvent(any(ReminderScheduleChangedEvent.class));
    }
}
