package com.nexachat.conversation.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationPinWriteRepository;
import com.nexachat.conversation.repository.ConversationRepository;
/**
 * Per-member conversation pin rules: member-only authZ in the codebase order
 * (404 before 403 before 409), idempotent verbs, the five-pin ceiling and the
 * caller's own row as the only mutation target.
 */
@ExtendWith(MockitoExtension.class)
public class ConversationPinServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-09T10:00:00Z");

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private ConversationPinWriteRepository pinRepository;
    @Mock
    private UserRepository userRepository;

    private ConversationPinService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        service = new ConversationPinService(conversationRepository, memberRepository,
                pinRepository, userRepository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private User user() {
        User user = User.create("+84901112233", "hash", "Me");
        ReflectionTestUtils.setField(user, "id", userId);
        return user;
    }

    private void givenConversationExists() {
        when(conversationRepository.existsById(conversationId)).thenReturn(true);
    }

    private void givenLockedUser() {
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user()));
    }

    private void givenMember(boolean pinned) {
        givenConversationExists();
        givenLockedUser();
        when(pinRepository.findPinned(conversationId, userId)).thenReturn(Optional.of(pinned));
    }

    private void givenSuccessfulPinWrite(boolean pinned, Instant pinnedAt) {
        when(pinRepository.updatePin(conversationId, userId, pinned, pinnedAt)).thenReturn(1);
    }

    // ------------------------------------------------------------------- pin

    @Test
    public void pin_setsPinnedAtFromTheClockAndWritesOnlyTheCallersPin() {
        givenMember(false);
        givenSuccessfulPinWrite(true, NOW);
        when(memberRepository.countPinnedByUserId(userId)).thenReturn(0L);

        service.pin(userId, conversationId);

        verify(pinRepository).updatePin(conversationId, userId, true, NOW);
        verify(memberRepository, never()).save(any());
    }

    @Test
    public void pin_fourExistingPinsAllowsTheFifth() {
        givenMember(false);
        givenSuccessfulPinWrite(true, NOW);
        when(memberRepository.countPinnedByUserId(userId)).thenReturn(4L);

        service.pin(userId, conversationId);

        verify(pinRepository).updatePin(conversationId, userId, true, NOW);
    }

    @Test
    public void pin_atFiveExistingPins_isRejectedWithConversationPinLimit() {
        givenMember(false);
        when(memberRepository.countPinnedByUserId(userId)).thenReturn(5L);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.pin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_PIN_LIMIT);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        verify(memberRepository, never()).save(any());
        verify(pinRepository, never()).updatePin(conversationId, userId, true, NOW);
    }

    @Test
    public void pin_alreadyPinned_isAnIdempotentNoOpEvenAtTheCeiling() {
        givenMember(true);

        service.pin(userId, conversationId);

        verify(memberRepository, never()).countPinnedByUserId(userId);
        verify(memberRepository, never()).save(any());
        verify(pinRepository, never()).updatePin(conversationId, userId, true, NOW);
    }

    @Test
    public void pin_unknownConversation_is404WithoutTakingAUserLock() {
        when(conversationRepository.existsById(conversationId)).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.pin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        verify(userRepository, never()).findByIdForUpdate(any());
        verify(memberRepository, never()).save(any());
        verifyNoInteractions(pinRepository);
    }

    @Test
    public void pin_nonMember_is403WithoutCountingOrSaving() {
        givenConversationExists();
        givenLockedUser();
        when(pinRepository.findPinned(conversationId, userId)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.pin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(memberRepository, never()).countPinnedByUserId(userId);
        verify(memberRepository, never()).save(any());
        verify(pinRepository, never()).updatePin(conversationId, userId, true, NOW);
    }

    @Test
    public void pin_missingAccount_is404() {
        givenConversationExists();
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.pin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(memberRepository, never()).save(any());
        verifyNoInteractions(pinRepository);
    }

    @Test
    public void pin_membershipDisappearedBeforeWrite_is403() {
        givenMember(false);
        when(memberRepository.countPinnedByUserId(userId)).thenReturn(0L);
        when(pinRepository.updatePin(conversationId, userId, true, NOW)).thenReturn(0);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.pin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(memberRepository, never()).save(any());
    }

    // ----------------------------------------------------------------- unpin

    @Test
    public void unpin_clearsPairedPinColumns() {
        givenConversationExists();
        givenSuccessfulPinWrite(false, null);

        service.unpin(userId, conversationId);

        verify(pinRepository).updatePin(conversationId, userId, false, null);
        verify(memberRepository, never()).save(any());
    }

    @Test
    public void unpin_neverPinned_isIdempotent() {
        givenConversationExists();
        givenSuccessfulPinWrite(false, null);

        service.unpin(userId, conversationId);

        verify(pinRepository).updatePin(conversationId, userId, false, null);
        verify(memberRepository, never()).save(any());
    }

    @Test
    public void unpin_unknownConversation_is404() {
        when(conversationRepository.existsById(conversationId)).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.unpin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        verify(memberRepository, never()).save(any());
        verifyNoInteractions(pinRepository);
    }

    @Test
    public void unpin_nonMember_is403() {
        givenConversationExists();
        when(pinRepository.updatePin(conversationId, userId, false, null)).thenReturn(0);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.unpin(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(memberRepository, never()).save(any());
    }
}
