package com.nexachat.conversation;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.WallpaperRequest;
import com.nexachat.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Per-member wallpaper rules (V57, R3): member-only authZ with the codebase's
 * 404 -> 403 -> 400 order, key/dim validation, and idempotent resets. Only the
 * caller's own membership row is ever saved.
 */
@ExtendWith(MockitoExtension.class)
class ConversationWallpaperServiceTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;

    private ConversationWallpaperService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private ConversationMember member;

    @BeforeEach
    void setUp() {
        service = new ConversationWallpaperService(conversationRepository, memberRepository);
        User caller = User.create("+84900000009", "hash", "Caller");
        org.springframework.test.util.ReflectionTestUtils.setField(caller, "id", userId);
        Conversation conversation = Conversation.direct(caller, "dm-key");
        org.springframework.test.util.ReflectionTestUtils.setField(conversation, "id", conversationId);
        member = ConversationMember.join(conversation, caller, ConversationMember.Role.MEMBER);
    }

    private void givenMember() {
        when(conversationRepository.existsById(conversationId)).thenReturn(true);
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member));
    }

    @Test
    void setWallpaper_persistsKeyAndDim() {
        givenMember();

        service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 30));

        ArgumentCaptor<ConversationMember> saved = ArgumentCaptor.forClass(ConversationMember.class);
        verify(memberRepository).save(saved.capture());
        assertThat(saved.getValue().getWallpaperKey()).isEqualTo("aurora");
        assertThat(saved.getValue().getWallpaperDim()).isEqualTo(30);
    }

    @Test
    void setWallpaper_blankKey_resetsToDefaultTheme() {
        givenMember();
        member.setWallpaper("aurora", 40);

        service.setWallpaper(userId, conversationId, new WallpaperRequest("  ", 0));

        ArgumentCaptor<ConversationMember> saved = ArgumentCaptor.forClass(ConversationMember.class);
        verify(memberRepository).save(saved.capture());
        assertThat(saved.getValue().getWallpaperKey()).isNull();
        assertThat(saved.getValue().getWallpaperDim()).isZero();
    }

    @Test
    void setWallpaper_nullBody_resets() {
        givenMember();

        service.setWallpaper(userId, conversationId, null);

        ArgumentCaptor<ConversationMember> saved = ArgumentCaptor.forClass(ConversationMember.class);
        verify(memberRepository).save(saved.capture());
        assertThat(saved.getValue().getWallpaperKey()).isNull();
        assertThat(saved.getValue().getWallpaperDim()).isZero();
    }

    @Test
    void setWallpaper_dimWithoutKey_throwsValidationFailed() {
        givenMember();

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest(null, 20)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(memberRepository, never()).save(anyMember());
    }

    @Test
    void setWallpaper_dimAbove100_throwsValidationFailed() {
        givenMember();

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 101)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(memberRepository, never()).save(anyMember());
    }

    @Test
    void unknownConversation_throwsConversationNotFound() {
        when(conversationRepository.existsById(conversationId)).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 0)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        verify(memberRepository, never()).save(anyMember());
    }

    @Test
    void nonMember_throwsNotMember() {
        when(conversationRepository.existsById(conversationId)).thenReturn(true);
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 0)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(memberRepository, never()).save(anyMember());
    }

    @Test
    void clearWallpaper_resetsStoredPreset() {
        givenMember();
        member.setWallpaper("aurora", 40);

        service.clearWallpaper(userId, conversationId);

        ArgumentCaptor<ConversationMember> saved = ArgumentCaptor.forClass(ConversationMember.class);
        verify(memberRepository).save(saved.capture());
        assertThat(saved.getValue().getWallpaperKey()).isNull();
        assertThat(saved.getValue().getWallpaperDim()).isZero();
    }

    private static ConversationMember anyMember() {
        return org.mockito.ArgumentMatchers.any(ConversationMember.class);
    }
}
