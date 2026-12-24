package com.nexachat.conversation.service;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.WallpaperRequest;
import com.nexachat.conversation.dto.WallpaperResponse;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
/**
 * Shared two-sided wallpaper rules (V66): both members mutate the conversation's
 * active theme under lock, custom uploaded photos generate {@code photo:<token>}
 * keys with post-commit old-key cleanup, and {@code WALLPAPER_UPDATED} events fan out.
 */
@ExtendWith(MockitoExtension.class)
public class ConversationWallpaperServiceTest {

    private static final byte[] PNG_BYTES = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 0x0D, 0x49, 0x48, 0x44, 0x52
    };

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private UserBlockRepository blockRepository;
    @Mock
    private StorageService storageService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private ConversationWallpaperService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID peerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private Conversation conversation;
    private ConversationMember member;

    @SuppressWarnings("unchecked")
    @BeforeEach
    public void setUp() {
        PlatformTransactionManager txManager = new DataSourceTransactionManager(
                mock(DataSource.class, RETURNS_DEEP_STUBS));
        ObjectProvider<PlatformTransactionManager> txProvider = mock(ObjectProvider.class);
        lenient().when(txProvider.getObject()).thenReturn(txManager);

        service = new ConversationWallpaperService(
                conversationRepository,
                memberRepository,
                blockRepository,
                storageService,
                new UploadAdmission(4, 200),
                txProvider,
                jdbcTemplate,
                eventPublisher);

        User caller = User.create("+84900000009", "hash", "Caller");
        ReflectionTestUtils.setField(caller, "id", userId);
        conversation = Conversation.direct(caller, "dm-key");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        member = ConversationMember.join(conversation, caller, ConversationMember.Role.MEMBER);

        lenient().when(memberRepository.findOtherMemberIds(conversationId, userId))
                .thenReturn(List.of(peerId));
        lenient().when(memberRepository.findMembers(conversationId)).thenReturn(List.of());
    }

    private void givenLockedMember() {
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member));
    }

    @Test
    public void setWallpaper_persistsPresetOnConversationAndBroadcasts() {
        givenLockedMember();

        service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 30));

        assertThat(conversation.getWallpaperKey()).isEqualTo("aurora");
        assertThat(conversation.getWallpaperDim()).isEqualTo(30);
        assertThat(conversation.getWallpaperImageKey()).isNull();
        verify(conversationRepository).save(conversation);
        ArgumentCaptor<ConversationUpdatedEvent> event =
                ArgumentCaptor.forClass(ConversationUpdatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().payload().change()).isEqualTo("WALLPAPER_UPDATED");
        assertThat(event.getValue().payload().wallpaperKey()).isEqualTo("aurora");
        assertThat(event.getValue().payload().wallpaperDim()).isEqualTo(30);
    }

    @Test
    public void setWallpaper_presetReplacesPhoto_enqueuesOldImageForCleanup() {
        givenLockedMember();
        conversation.setWallpaper("photo:abc123", 40, "wallpapers/old.png");

        service.setWallpaper(userId, conversationId, new WallpaperRequest("sunset", 20));

        assertThat(conversation.getWallpaperKey()).isEqualTo("sunset");
        assertThat(conversation.getWallpaperImageKey()).isNull();
        verify(jdbcTemplate).update(contains("pending_storage_deletions"), eq("wallpapers/old.png"));
        verify(storageService).deleteIfExists("wallpapers/old.png");
    }

    @Test
    public void setWallpaper_blankKey_resetsToDefaultTheme() {
        givenLockedMember();
        conversation.setWallpaper("aurora", 40, null);

        service.setWallpaper(userId, conversationId, new WallpaperRequest("  ", 0));

        assertThat(conversation.getWallpaperKey()).isNull();
        assertThat(conversation.getWallpaperDim()).isZero();
        verify(conversationRepository).save(conversation);
    }

    @Test
    public void setWallpaper_nullBody_resets() {
        givenLockedMember();
        conversation.setWallpaper("ocean", 30, null);

        service.setWallpaper(userId, conversationId, null);

        assertThat(conversation.getWallpaperKey()).isNull();
        assertThat(conversation.getWallpaperDim()).isZero();
    }

    @Test
    public void setWallpaper_activePhotoKeyUpdatesDim() {
        givenLockedMember();
        conversation.setWallpaper("photo:deadbeef", 25, "wallpapers/pic.png");

        service.setWallpaper(userId, conversationId, new WallpaperRequest("photo:deadbeef", 60));

        assertThat(conversation.getWallpaperKey()).isEqualTo("photo:deadbeef");
        assertThat(conversation.getWallpaperDim()).isEqualTo(60);
        assertThat(conversation.getWallpaperImageKey()).isEqualTo("wallpapers/pic.png");
    }

    @Test
    public void setWallpaper_forgedPhotoKeyOrUnknownPresetRejected() {
        givenLockedMember();

        ApiException forged = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("photo:forged", 10)));
        assertThat(forged.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException unknown = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("neon_unknown", 10)));
        assertThat(unknown.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void setWallpaper_dimWithoutKey_orAbove100_throwsValidationFailed() {
        givenLockedMember();

        ApiException noKey = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest(null, 20)));
        assertThat(noKey.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException highDim = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 101)));
        assertThat(highDim.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(conversationRepository, never()).save(any());
    }

    @Test
    public void uploadWallpaperPhoto_storesSharedKeyAndBroadcasts() throws Exception {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));
        givenLockedMember();
        when(storageService.store(eq("wallpapers"), any(), any(), any(byte[].class)))
                .thenReturn(new StorageService.StoredFile("wallpapers/new.png", PNG_BYTES.length, "image/png"));
        when(storageService.exists("wallpapers/new.png")).thenReturn(true);
        conversation.setWallpaper("photo:oldkey", 20, "wallpapers/old.png");

        MockMultipartFile file = new MockMultipartFile("file", "bg.png", "image/png", PNG_BYTES);
        WallpaperResponse response = service.uploadWallpaperPhoto(userId, conversationId, file, 45);

        assertThat(response.wallpaperKey()).startsWith("photo:");
        assertThat(response.wallpaperDim()).isEqualTo(45);
        assertThat(conversation.getWallpaperKey()).isEqualTo(response.wallpaperKey());
        assertThat(conversation.getWallpaperImageKey()).isEqualTo("wallpapers/new.png");
        verify(jdbcTemplate).update(contains("pending_storage_deletions"), eq("wallpapers/old.png"));
        verify(storageService).deleteIfExists("wallpapers/old.png");
        verify(eventPublisher).publishEvent(any(ConversationUpdatedEvent.class));
    }

    @Test
    public void uploadWallpaperPhoto_rollbackKeepsReplacedImage() throws Exception {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));
        givenLockedMember();
        when(storageService.store(eq("wallpapers"), any(), any(), any(byte[].class)))
                .thenReturn(new StorageService.StoredFile("wallpapers/new.png", PNG_BYTES.length, "image/png"));
        when(storageService.exists("wallpapers/new.png")).thenReturn(true);
        conversation.setWallpaper("photo:oldkey", 20, "wallpapers/old.png");
        doThrow(new IllegalStateException("publish failed"))
                .when(eventPublisher).publishEvent(any(ConversationUpdatedEvent.class));

        MockMultipartFile file = new MockMultipartFile("file", "bg.png", "image/png", PNG_BYTES);

        assertThatThrownBy(() -> service.uploadWallpaperPhoto(userId, conversationId, file, 45))
                .isInstanceOf(IllegalStateException.class);
        verify(storageService, never()).deleteIfExists("wallpapers/old.png");
    }

    @Test
    public void uploadWallpaperPhoto_nonImageRejectedBeforeStorage() {
        MockMultipartFile file = new MockMultipartFile("file", "bad.txt", "text/plain", "hello".getBytes());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.uploadWallpaperPhoto(userId, conversationId, file, 25));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MIME_NOT_ALLOWED);
        verify(storageService, never()).store(anyString(), any(), any(), any());
    }

    @Test
    public void loadWallpaperPhoto_returnsStoredMetadataOrNotFound() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member));

        ApiException missing = catchThrowableOfType(ApiException.class,
                () -> service.loadWallpaperPhoto(userId, conversationId));
        assertThat(missing.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);

        conversation.setWallpaper("photo:abc", 30, "wallpapers/abc.webp");
        ConversationWallpaperService.StoredWallpaperPhoto photo =
                service.loadWallpaperPhoto(userId, conversationId);
        assertThat(photo.storageKey()).isEqualTo("wallpapers/abc.webp");
        assertThat(photo.mimeType()).isEqualTo("image/webp");
    }

    @Test
    public void unknownConversation_throwsConversationNotFound() {
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 0)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        verify(conversationRepository, never()).save(any());
    }

    @Test
    public void nonMember_throwsNotMember() {
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 0)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(conversationRepository, never()).save(any());
    }

    @Test
    public void blockedPeer_rejectedBeforeMutation() {
        givenLockedMember();
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(userId, peerId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.setWallpaper(userId, conversationId, new WallpaperRequest("aurora", 20)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.BLOCKED);
        verify(conversationRepository, never()).save(any());
    }

    @Test
    public void clearWallpaper_resetsStoredPhotoAndEnqueuesCleanup() {
        givenLockedMember();
        conversation.setWallpaper("photo:abc", 40, "wallpapers/abc.png");

        service.clearWallpaper(userId, conversationId);

        assertThat(conversation.getWallpaperKey()).isNull();
        assertThat(conversation.getWallpaperDim()).isZero();
        assertThat(conversation.getWallpaperImageKey()).isNull();
        verify(jdbcTemplate).update(contains("pending_storage_deletions"), eq("wallpapers/abc.png"));
        verify(storageService).deleteIfExists("wallpapers/abc.png");
        verify(conversationRepository).save(conversation);
    }
}
