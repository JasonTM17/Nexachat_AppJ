package com.nexachat.attachment;

import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.service.ConversationService;
import com.nexachat.message.service.MessageService;
import com.nexachat.notes.controller.NotesController;
import com.nexachat.notes.service.NotesImageVariantService;
import com.nexachat.notes.dto.NotesModels;
import com.nexachat.notes.repository.NotesRepository;
import com.nexachat.notes.service.NotesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.UploadAdmission;
/**
 * B2 bug 1 regression: {@code POST /api/v1/notes/me/image} must hold exactly
 * one {@link UploadAdmission} permit from controller through service, not two.
 * The old controller wrapper plus the service-level acquire held both permits
 * of a two-permit gate for one upload.
 */
@ExtendWith(MockitoExtension.class)
public class NotesUploadAdmissionTest {

    private static final byte[] PNG_BYTES = hex("89504E470D0A1A0A"
            + "0000000D4948445200000010000000100806000000");

    @Mock
    private NotesRepository repository;
    @Mock
    private ConversationService conversations;
    @Mock
    private MessageService messages;
    @Mock
    private StorageService storage;

    private final UUID viewerId = UUID.randomUUID();
    private UploadAdmission admission;
    private NotesController controller;

    @BeforeEach
    public void setUp() {
        admission = new UploadAdmission(2, 250);
        @SuppressWarnings("unchecked")
        ObjectProvider<UploadAdmission> admissionProvider = mock(ObjectProvider.class);
        lenient().when(admissionProvider.getIfAvailable()).thenReturn(admission);
        @SuppressWarnings("unchecked")
        ObjectProvider<StorageService> storageProvider = mock(ObjectProvider.class);
        lenient().when(storageProvider.getIfAvailable()).thenReturn(storage);
        @SuppressWarnings("unchecked")
        ObjectProvider<ActivityService> activityProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> txProvider = mock(ObjectProvider.class);
        NotesService service = new NotesService(repository, conversations, messages, true,
                activityProvider, storageProvider, txProvider, admissionProvider);
        controller = new NotesController(service, new NotesImageVariantService());
    }

    @Test
    public void attachImageConsumesExactlyOnePermitThroughControllerAndService() {
        NotesModels.Note active = new NotesModels.Note(
                UUID.randomUUID(), viewerId, "Minh", null, "Hello",
                Instant.now().plusSeconds(3600), NotesModels.Audience.FRIENDS,
                1, false, false, null, null);
        when(repository.own(eq(viewerId), any())).thenReturn(Optional.of(active));
        when(repository.lockActiveUsers(viewerId, viewerId)).thenReturn(1);
        when(repository.ownImageKey(eq(viewerId), any())).thenReturn(Optional.empty());
        when(repository.updateImageKey(eq(viewerId), any(), any())).thenReturn(1);
        AtomicInteger availableDuringStore = new AtomicInteger(-1);
        when(storage.store(eq("notes"), any(), eq("image/png"), any(byte[].class))).thenAnswer(inv -> {
            availableDuringStore.set(admission.availablePermits());
            return new StorageService.StoredFile("notes/img.png", PNG_BYTES.length, "image/png");
        });

        var response = controller.attachImage(new JwtPrincipal(viewerId),
                List.of(new MockMultipartFile("file", "note.png", "image/png", PNG_BYTES)));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isNotNull();
        // The gate has two permits; the one upload holds exactly one of them.
        assertThat(availableDuringStore.get()).isEqualTo(1);
        // The permit is released once the request completes.
        assertThat(admission.availablePermits()).isEqualTo(2);
    }

    @Test
    public void failedAttachImageReleasesTheSinglePermit() {
        when(storage.store(eq("notes"), any(), eq("image/png"), any(byte[].class)))
                .thenThrow(ApiException.of(ApiErrorCode.INTERNAL_ERROR, "storage down"));

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> controller.attachImage(new JwtPrincipal(viewerId),
                        List.of(new MockMultipartFile("file", "note.png", "image/png", PNG_BYTES))));

        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
        assertThat(admission.availablePermits()).isEqualTo(2);
    }

    private static byte[] hex(String hex) {
        int length = hex.length();
        byte[] out = new byte[length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
