package com.nexachat.poll.entity;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.poll.dto.CreatePollRequest;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.poll.repository.PollOptionRepository;
import com.nexachat.poll.repository.PollRepository;
import com.nexachat.poll.repository.PollVoteRepository;
import com.nexachat.poll.service.PollService;
import com.nexachat.poll.support.PollRateLimiter;
/**
 * Expiry is exclusive at the boundary: a poll with {@code closes_at == now}
 * is already closed, so a vote can never land at the configured instant.
 */
public class PollTest {

    @Test
    public void expiryBoundaryClosesAtTheConfiguredInstant() {
        Instant closesAt = Instant.parse("2026-11-09T10:00:00Z");

        assertThat(Poll.isExpired(closesAt, closesAt.minusNanos(1))).isFalse();
        assertThat(Poll.isExpired(closesAt, closesAt)).isTrue();
        assertThat(Poll.isExpired(closesAt, closesAt.plusNanos(1))).isTrue();
    }

    @Test
    public void noExpiryNeverCloses() {
        assertThat(Poll.isExpired(null, Instant.now())).isFalse();
    }

    @Test
    public void createRejectsNulBytesInQuestionAndOptionsWithValidationFailed() {
        UUID userId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        PollRepository pollRepository = mock(PollRepository.class);
        ConversationRepository conversationRepository = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
        User owner = User.create("+84901119999", "hash", "Owner");
        ReflectionTestUtils.setField(owner, "id", userId);
        Conversation group = Conversation.group(owner, "Poll Group");
        ReflectionTestUtils.setField(group, "id", conversationId);

        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(group));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);

        PollService service = new PollService(
                pollRepository,
                mock(PollOptionRepository.class),
                mock(PollVoteRepository.class),
                conversationRepository,
                memberRepository,
                mock(UserRepository.class),
                mock(PollRateLimiter.class),
                Clock.fixed(Instant.parse("2026-11-09T10:00:00Z"), ZoneOffset.UTC));

        ApiException qEx = catchThrowableOfType(ApiException.class,
                () -> service.create(userId, conversationId,
                        new CreatePollRequest("Lunch\0today?", List.of("Pho", "Bun"), false, false, null)));
        assertThat(qEx.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException oEx = catchThrowableOfType(ApiException.class,
                () -> service.create(userId, conversationId,
                        new CreatePollRequest("Lunch today?", List.of("Pho\0", "Bun"), false, false, null)));
        assertThat(oEx.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        verify(pollRepository, never()).save(any());
    }
}
