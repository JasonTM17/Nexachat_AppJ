package com.nexachat.attachment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.dto.AttachmentResponse;
import com.nexachat.message.dto.AttachmentServingRow;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.support.UploadAdmission;
@ExtendWith(MockitoExtension.class)
public class AttachmentServiceTest {

    private static final byte[] PNG_BYTES = hex("89504E470D0A1A0A0000000D49484452");

    @Mock
    private MessageAttachmentRepository attachmentRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private StorageService storageService;
    @Mock
    private UserRepository userRepository;

    private AttachmentService attachmentService;

    private final UUID ownerId = UUID.randomUUID();
    private final UUID requesterId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        attachmentService = new AttachmentService(
                attachmentRepository, memberRepository, storageService, userRepository,
                new UploadAdmission(UploadAdmission.DEFAULT_MAX_CONCURRENT,
                        UploadAdmission.DEFAULT_ACQUIRE_TIMEOUT_MILLIS),
                transactionManagerProvider());
        lenient().when(storageService.resolveUrl(anyString()))
                .thenAnswer(i -> "/api/v1/files/" + i.getArgument(0));
        lenient().when(userRepository.findByIdForUpdate(ownerId)).thenReturn(Optional.of(user(ownerId)));
        lenient().when(userRepository.findById(ownerId)).thenReturn(Optional.of(user(ownerId)));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<PlatformTransactionManager> transactionManagerProvider() {
        PlatformTransactionManager transactionManager =
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                        mock(javax.sql.DataSource.class, org.mockito.Mockito.RETURNS_DEEP_STUBS));
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        lenient().when(provider.getObject()).thenReturn(transactionManager);
        return provider;
    }

    private static StorageService.StreamHandle handle(byte[] content) {
        return new StorageService.StreamHandle(new ByteArrayInputStream(content), content.length);
    }

    private static User user(UUID id) {
        User user = User.create("+84901112233", "hash", "User");
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private MessageAttachment attachment(UUID ownerId, String storageKey, boolean bound) {
        MessageAttachment attachment = MessageAttachment.upload(
                user(ownerId), storageKey, "photo.png", "image/png", 16L, null, null, null, null);
        ReflectionTestUtils.setField(attachment, "id", UUID.randomUUID());
        if (bound) {
            attachment.bindTo(messageIn(UUID.randomUUID()));
        }
        return attachment;
    }

    private static AttachmentServingRow servingRow(UUID ownerId, String storageKey, UUID messageId,
                                                   Instant messageCreatedAt, Instant deletedAt,
                                                   Instant expiresAt, boolean peerSuppressed,
                                                   UUID conversationId) {
        return new AttachmentServingRow(UUID.randomUUID(), ownerId, storageKey, Instant.parse("2026-12-01T00:00:00Z"),
                "image/png", 16L, messageId, messageCreatedAt, deletedAt, expiresAt,
                peerSuppressed, conversationId);
    }

    private static AttachmentServingRow boundRow(UUID ownerId, String storageKey, UUID conversationId) {
        return servingRow(ownerId, storageKey, UUID.randomUUID(), Instant.now().minusSeconds(5),
                null, null, false, conversationId);
    }

    private static AttachmentServingRow unboundRow(UUID ownerId, String storageKey) {
        return servingRow(ownerId, storageKey, null, null, null, null, false, null);
    }

    private Message messageIn(UUID conversationId) {
        Message message;
        try {
            var ctor = Message.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            message = ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        ReflectionTestUtils.setField(message, "id", UUID.randomUUID());
        Conversation conversation = Conversation.direct(user(ownerId), "a:b");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        ReflectionTestUtils.setField(message, "conversation", conversation);
        return message;
    }

    private static byte[] hex(String hex) {
        int length = hex.length();
        byte[] out = new byte[length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ------------------------------------------------------------------ upload

    @Test
    public void upload_happy_persistsUnboundOwnedRow() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.png", "image/png", PNG_BYTES);
        when(storageService.store(eq("attachments"), eq("photo.png"), eq("image/png"), eq(PNG_BYTES)))
                .thenReturn(new StorageService.StoredFile("attachments/x.png", PNG_BYTES.length, "image/png"));

        AttachmentResponse response = attachmentService.upload(ownerId, file, 320, 200, null, null);

        ArgumentCaptor<MessageAttachment> saved = ArgumentCaptor.forClass(MessageAttachment.class);
        verify(attachmentRepository).save(saved.capture());
        MessageAttachment row = saved.getValue();
        assertThat(row.getMessage()).isNull(); // unbound until a send claims it
        assertThat(row.getOwner().getId()).isEqualTo(ownerId);
        assertThat(row.getStorageKey()).isEqualTo("attachments/x.png");
        assertThat(row.getMimeType()).isEqualTo("image/png");
        assertThat(row.getWidth()).isEqualTo(320);
        assertThat(row.getHeight()).isEqualTo(200);

        assertThat(response.url()).isEqualTo("/api/v1/files/attachments/x.png");
        assertThat(response.originalName()).isEqualTo("photo.png");
        assertThat(response.mimeType()).isEqualTo("image/png");
        assertThat(response.sizeBytes()).isEqualTo(PNG_BYTES.length);
    }

    @Test
    public void upload_wrongMagic_propagatesMimeNotAllowed() {
        byte[] exeDisguisedAsPng = hex("4D5A90000300000004000000");
        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.png", "image/png", exeDisguisedAsPng);
        when(storageService.store(anyString(), anyString(), anyString(), any()))
                .thenThrow(ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.upload(ownerId, file, null, null, null, null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MIME_NOT_ALLOWED);
        assertThat(ex.getHttpStatus()).isEqualTo(415);
        verify(attachmentRepository, never()).save(any());
    }

    @Test
    public void upload_oversize_throwsFileTooLargeBeforeStore() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(AttachmentService.MAX_FILE_SIZE_BYTES + 1);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.upload(ownerId, file, null, null, null, null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_TOO_LARGE);
        assertThat(ex.getHttpStatus()).isEqualTo(413);
        verify(file, never()).getBytes();
        verify(storageService, never()).store(any(), any(), any(), any());
    }

    @Test
    public void upload_missingFile_throwsValidation() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.upload(ownerId, null, null, null, null, null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void upload_traversalFilename_sanitizedToBaseName() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "../../etc/evil.png", "image/png", PNG_BYTES);
        when(storageService.store(anyString(), anyString(), anyString(), any()))
                .thenReturn(new StorageService.StoredFile("attachments/x.png", PNG_BYTES.length, "image/png"));

        AttachmentResponse response = attachmentService.upload(ownerId, file, null, null, null, null);

        // The client name survives only as display metadata — never as a path.
        assertThat(response.originalName()).isEqualTo("evil.png");
    }

    @Test
    public void upload_blurHash_persistedAndReturned() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.png", "image/png", PNG_BYTES);
        when(storageService.store(eq("attachments"), eq("photo.png"), eq("image/png"), eq(PNG_BYTES)))
                .thenReturn(new StorageService.StoredFile("attachments/x.png", PNG_BYTES.length, "image/png"));
        String blurHash = "LEHV6nWB2yk8pyo0adR*.7kCMdnj";

        AttachmentResponse response = attachmentService.upload(
                ownerId, file, null, null, null, blurHash);

        ArgumentCaptor<MessageAttachment> saved = ArgumentCaptor.forClass(MessageAttachment.class);
        verify(attachmentRepository).save(saved.capture());
        assertThat(saved.getValue().getBlurHash()).isEqualTo(blurHash);
        assertThat(response.blurHash()).isEqualTo(blurHash);
    }

    @Test
    public void upload_blurHashAbsent_isNull() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.png", "image/png", PNG_BYTES);
        when(storageService.store(eq("attachments"), eq("photo.png"), eq("image/png"), eq(PNG_BYTES)))
                .thenReturn(new StorageService.StoredFile("attachments/x.png", PNG_BYTES.length, "image/png"));

        AttachmentResponse response = attachmentService.upload(
                ownerId, file, null, null, null, null);

        assertThat(response.blurHash()).isNull();
    }

    @Test
    public void upload_invalidBlurHash_isRejectedBeforeStore() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.png", "image/png", PNG_BYTES);

        for (String bad : new String[] {
                "ABCDE", "A".repeat(65), "bad!hash", "has space", "has/slash"}) {
            ApiException ex = catchThrowableOfType(ApiException.class,
                    () -> attachmentService.upload(ownerId, file, null, null, null, bad));
            assertThat(ex.getCode()).as("blurHash %s", bad).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(ex.getHttpStatus()).isEqualTo(400);
        }
        verify(storageService, never()).store(any(), any(), any(), any());
        verify(attachmentRepository, never()).save(any());
    }

    @Test
    public void upload_blurHashOnNonImage_isRejectedBeforeStore() {
        byte[] pdfBytes = hex("255044462D312E340A25");
        MockMultipartFile file = new MockMultipartFile(
                "file", "doc.pdf", "application/pdf", pdfBytes);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.upload(
                        ownerId, file, null, null, null, "LEHV6nWB2yk8pyo0adR*.7kCMdnj"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(storageService, never()).store(any(), any(), any(), any());
        verify(attachmentRepository, never()).save(any());
    }

    @Test
    public void upload_negativeDimension_throwsValidation() {
        MockMultipartFile file = new MockMultipartFile("file", "p.png", "image/png", PNG_BYTES);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.upload(ownerId, file, -1, null, null, null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(storageService, never()).store(any(), any(), any(), any());
    }

    // ------------------------------------------------------------- sanitizeName

    @Test
    public void sanitizeOriginalName_stripsPathAndControlChars() {
        assertThat(AttachmentService.sanitizeOriginalName("../../etc/evil.png")).isEqualTo("evil.png");
        assertThat(AttachmentService.sanitizeOriginalName("..\\..\\evil.png")).isEqualTo("evil.png");
        assertThat(AttachmentService.sanitizeOriginalName("a\rb\nc.png")).isEqualTo("abc.png");
        assertThat(AttachmentService.sanitizeOriginalName("quote\"semi;.png")).isEqualTo("quotesemi.png");
        assertThat(AttachmentService.sanitizeOriginalName("   ")).isEqualTo("file");
        assertThat(AttachmentService.sanitizeOriginalName(null)).isEqualTo("file");
    }

    // ---------------------------------------------------------------- download

    @Test
    public void loadContent_ownerOfUnboundUpload_allowed() throws Exception {
        MessageAttachment attachment = attachment(ownerId, "attachments/x.png", false);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(storageService.open("attachments/x.png")).thenReturn(handle(PNG_BYTES));

        try (AttachmentService.AttachmentContent content =
                     attachmentService.loadContent(attachment.getId(), ownerId)) {
            assertThat(content.content().content().readAllBytes()).containsExactly(PNG_BYTES);
            assertThat(content.attachment().getMimeType()).isEqualTo("image/png");
        }
    }

    @Test
    public void loadContent_unboundUpload_nonOwner_forbidden() {
        MessageAttachment attachment = attachment(ownerId, "attachments/x.png", false);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(attachment.getId(), requesterId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(ex.getHttpStatus()).isEqualTo(403);
    }

    @Test
    public void loadContent_memberOfBoundConversation_allowed() throws Exception {
        MessageAttachment attachment = attachment(ownerId, "attachments/x.png", true);
        UUID conversationId = attachment.getMessage().getConversation().getId();
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(memberRepository.existsAdmittedAt(
                org.mockito.ArgumentMatchers.eq(conversationId), org.mockito.ArgumentMatchers.eq(requesterId), any()))
                .thenReturn(true);
        when(storageService.open("attachments/x.png")).thenReturn(handle(PNG_BYTES));

        try (AttachmentService.AttachmentContent content =
                     attachmentService.loadContent(attachment.getId(), requesterId)) {
            assertThat(content.content().content().readAllBytes()).containsExactly(PNG_BYTES);
        }
    }

    @Test
    public void loadContent_memberOfConversationUsingAttachmentAsGroupAvatar_allowed() throws Exception {
        MessageAttachment attachment = attachment(ownerId, "attachments/group-avatar.png", true);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(memberRepository.isGroupAvatarReferenceForMember(
                "attachments/group-avatar.png", requesterId)).thenReturn(true);
        when(storageService.open("attachments/group-avatar.png")).thenReturn(handle(PNG_BYTES));

        try (AttachmentService.AttachmentContent content =
                     attachmentService.loadContent(attachment.getId(), requesterId)) {
            assertThat(content.content().content().readAllBytes()).containsExactly(PNG_BYTES);
        }
    }

    @Test
    public void loadContent_groupAvatarReference_doesNotBypassDeletedMessage() {
        MessageAttachment attachment = attachment(ownerId, "attachments/group-avatar-deleted.png", true);
        Instant deletedAt = Instant.now();
        attachment.getMessage().softDelete(deletedAt);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(attachmentRepository.findServingRowByStorageKey("attachments/group-avatar-deleted.png"))
                .thenReturn(Optional.of(servingRow(ownerId, "attachments/group-avatar-deleted.png",
                        UUID.randomUUID(), deletedAt.minusSeconds(5), deletedAt, null, false,
                        UUID.randomUUID())));
        lenient().when(memberRepository.isGroupAvatarReferenceForMember(
                "attachments/group-avatar-deleted.png", requesterId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(attachment.getId(), requesterId));
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        ApiException rawEx = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable(
                        "attachments/group-avatar-deleted.png", requesterId));
        assertThat(rawEx.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void loadContent_groupAvatarReference_doesNotBypassExpiredMessage() {
        MessageAttachment attachment = attachment(ownerId, "attachments/group-avatar-expired.png", true);
        Instant expiredAt = Instant.now().minusSeconds(1);
        attachment.getMessage().setExpiresAt(expiredAt);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(attachmentRepository.findServingRowByStorageKey("attachments/group-avatar-expired.png"))
                .thenReturn(Optional.of(servingRow(ownerId, "attachments/group-avatar-expired.png",
                        UUID.randomUUID(), expiredAt.minusSeconds(5), null, expiredAt, false,
                        UUID.randomUUID())));
        lenient().when(memberRepository.isGroupAvatarReferenceForMember(
                "attachments/group-avatar-expired.png", requesterId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(attachment.getId(), requesterId));
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        ApiException rawEx = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable(
                        "attachments/group-avatar-expired.png", requesterId));
        assertThat(rawEx.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void loadContent_groupAvatarReference_doesNotBypassSuppressedMessage() {
        MessageAttachment attachment = attachment(ownerId, "attachments/group-avatar-suppressed.png", true);
        ReflectionTestUtils.setField(attachment.getMessage(), "peerSuppressed", true);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(attachmentRepository.findServingRowByStorageKey("attachments/group-avatar-suppressed.png"))
                .thenReturn(Optional.of(servingRow(ownerId, "attachments/group-avatar-suppressed.png",
                        UUID.randomUUID(), Instant.now().minusSeconds(10), null, null, true,
                        UUID.randomUUID())));
        lenient().when(memberRepository.isGroupAvatarReferenceForMember(
                "attachments/group-avatar-suppressed.png", requesterId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(attachment.getId(), requesterId));
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        ApiException rawEx = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable(
                        "attachments/group-avatar-suppressed.png", requesterId));
        assertThat(rawEx.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void loadContent_nonMemberOfBoundConversation_forbidden() {
        MessageAttachment attachment = attachment(ownerId, "attachments/x.png", true);
        UUID conversationId = attachment.getMessage().getConversation().getId();
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(memberRepository.existsAdmittedAt(
                org.mockito.ArgumentMatchers.eq(conversationId), org.mockito.ArgumentMatchers.eq(requesterId), any()))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(attachment.getId(), requesterId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void loadContent_unknownId_throwsAttachmentNotFound() {
        UUID missing = UUID.randomUUID();
        when(attachmentRepository.findById(missing)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(missing, requesterId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(404);
    }

    // ----------------------------------------------- storage-key authZ (files path)

    @Test
    public void assertStorageKeyReadable_nonAttachmentKey_passesUnchecked() {
        when(attachmentRepository.findServingRowByStorageKey("avatars/me.jpg")).thenReturn(Optional.empty());

        // Avatars have no membership concept — any authenticated user passes.
        attachmentService.assertStorageKeyReadable("avatars/me.jpg", requesterId);
    }

    @Test
    public void assertStorageKeyReadable_rejectsCaseVariantOfCanonicalAttachmentKey() {
        when(attachmentRepository.findServingRowByStorageKey("ATTACHMENTS/X.PNG"))
                .thenReturn(Optional.of(servingRow(ownerId, "attachments/x.png", UUID.randomUUID(),
                        Instant.now().minusSeconds(5), null, null, false, UUID.randomUUID())));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable("ATTACHMENTS/X.PNG", requesterId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(404);
        verify(memberRepository, never()).existsAdmittedAt(any(), any(), any());
        verify(attachmentRepository, never()).findByStorageKey(anyString());
    }

    @Test
    public void assertStorageKeyReadable_attachmentKey_appliesOwnerMemberRule() {
        UUID conversationId = UUID.randomUUID();
        Instant sentAt = Instant.now().minusSeconds(5);
        AttachmentServingRow row = servingRow(ownerId, "attachments/x.png", UUID.randomUUID(),
                sentAt, null, null, false, conversationId);
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(row));
        when(memberRepository.existsAdmittedAt(
                org.mockito.ArgumentMatchers.eq(conversationId), org.mockito.ArgumentMatchers.eq(requesterId), any()))
                .thenReturn(false);
        when(memberRepository.isGroupAvatarReferenceForMember("attachments/x.png", requesterId))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable("attachments/x.png", requesterId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(memberRepository).existsAdmittedAt(conversationId, requesterId, sentAt);
    }

    @Test
    public void assertStorageKeyReadable_memberOfBoundConversation_passesAndReturnsServingRow() {
        UUID conversationId = UUID.randomUUID();
        Instant sentAt = Instant.now().minusSeconds(5);
        AttachmentServingRow row = servingRow(ownerId, "attachments/x.png", UUID.randomUUID(),
                sentAt, null, null, false, conversationId);
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(row));
        when(memberRepository.existsAdmittedAt(conversationId, requesterId, sentAt)).thenReturn(true);

        Optional<AttachmentServingRow> result =
                attachmentService.assertStorageKeyReadable("attachments/x.png", requesterId);

        assertThat(result).contains(row);
        verify(memberRepository, never()).isGroupAvatarReferenceForMember(anyString(), any());
        verify(attachmentRepository, never()).findByStorageKey(anyString());
    }

    @Test
    public void assertStorageKeyReadable_groupAvatarReferenceForLaterMember_passes() {
        UUID conversationId = UUID.randomUUID();
        AttachmentServingRow row = servingRow(ownerId, "attachments/group.png", UUID.randomUUID(),
                Instant.now().minusSeconds(5), null, null, false, conversationId);
        when(attachmentRepository.findServingRowByStorageKey("attachments/group.png"))
                .thenReturn(Optional.of(row));
        when(memberRepository.existsAdmittedAt(any(), any(), any())).thenReturn(false);
        when(memberRepository.isGroupAvatarReferenceForMember("attachments/group.png", requesterId))
                .thenReturn(true);

        assertThat(attachmentService.assertStorageKeyReadable("attachments/group.png", requesterId))
                .contains(row);
    }

    @Test
    public void assertStorageKeyReadable_deletedOrExpiredBoundMessage_throwsAttachmentNotFound() {
        UUID conversationId = UUID.randomUUID();
        Instant sentAt = Instant.now().minusSeconds(60);
        AttachmentServingRow deleted = servingRow(ownerId, "attachments/deleted.png", UUID.randomUUID(),
                sentAt, Instant.now().minusSeconds(1), null, false, conversationId);
        AttachmentServingRow expired = servingRow(ownerId, "attachments/expired.png", UUID.randomUUID(),
                sentAt, null, Instant.now().minusSeconds(1), false, conversationId);
        when(attachmentRepository.findServingRowByStorageKey("attachments/deleted.png"))
                .thenReturn(Optional.of(deleted));
        when(attachmentRepository.findServingRowByStorageKey("attachments/expired.png"))
                .thenReturn(Optional.of(expired));

        for (String key : new String[] {"attachments/deleted.png", "attachments/expired.png"}) {
            ApiException ex = catchThrowableOfType(ApiException.class,
                    () -> attachmentService.assertStorageKeyReadable(key, ownerId));
            assertThat(ex.getCode()).as("key %s", key).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
            assertThat(ex.getHttpStatus()).isEqualTo(404);
        }
        verify(memberRepository, never()).existsAdmittedAt(any(), any(), any());
    }

    @Test
    public void assertStorageKeyReadable_unboundAttachment_nonOwner_forbidden() {
        // An unbound upload is owner-only on the raw files path too — the
        // /attachments/{id}/content rule and the /files/** rule must agree.
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(unboundRow(ownerId, "attachments/x.png")));
        when(memberRepository.isGroupAvatarReferenceForMember("attachments/x.png", requesterId))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable("attachments/x.png", requesterId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(ex.getHttpStatus()).isEqualTo(403);
        // No bound conversation → the member check is never even consulted.
        verify(memberRepository, never()).existsAdmittedAt(any(), any(), any());
    }

    @Test
    public void assertStorageKeyReadable_unboundAttachment_owner_passes() {
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(unboundRow(ownerId, "attachments/x.png")));

        attachmentService.assertStorageKeyReadable("attachments/x.png", ownerId);

        verify(memberRepository, never()).existsAdmittedAt(any(), any(), any());
        verify(memberRepository, never()).isGroupAvatarReferenceForMember(anyString(), any());
    }

    @Test
    public void loadContent_peerSuppressedMessage_nonOwnerMemberGetsNotFoundWhileOwnerPasses() throws Exception {
        MessageAttachment attachment = attachment(ownerId, "attachments/suppressed.png", true);
        ReflectionTestUtils.setField(attachment.getMessage(), "peerSuppressed", true);
        when(attachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(attachmentRepository.findServingRowByStorageKey("attachments/suppressed.png"))
                .thenReturn(Optional.of(servingRow(ownerId, "attachments/suppressed.png",
                        UUID.randomUUID(), Instant.now().minusSeconds(10), null, null, true,
                        UUID.randomUUID())));
        when(storageService.open("attachments/suppressed.png")).thenReturn(handle(PNG_BYTES));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> attachmentService.loadContent(attachment.getId(), requesterId));
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(404);
        verify(storageService, never()).open(anyString());
        verify(memberRepository, never()).existsAdmittedAt(any(), any(), any());

        ApiException rawEx = catchThrowableOfType(ApiException.class,
                () -> attachmentService.assertStorageKeyReadable("attachments/suppressed.png", requesterId));
        assertThat(rawEx.getCode()).isEqualTo(ApiErrorCode.ATTACHMENT_NOT_FOUND);

        try (AttachmentService.AttachmentContent ownerContent =
                     attachmentService.loadContent(attachment.getId(), ownerId)) {
            assertThat(ownerContent.content().content().readAllBytes()).containsExactly(PNG_BYTES);
        }
        attachmentService.assertStorageKeyReadable("attachments/suppressed.png", ownerId);
    }

    @Test
    public void upload_unboundCapReached_throwsRateLimitedBeforeStoringBytes() {
        AttachmentService cappedService = new AttachmentService(
                attachmentRepository, memberRepository, storageService, userRepository,
                new UploadAdmission(UploadAdmission.DEFAULT_MAX_CONCURRENT,
                        UploadAdmission.DEFAULT_ACQUIRE_TIMEOUT_MILLIS),
                transactionManagerProvider(),
                2);
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(2L);
        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.png", "image/png", PNG_BYTES);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> cappedService.upload(ownerId, file, 100, 100, null, null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(ex.getHttpStatus()).isEqualTo(429);
        verify(storageService, never()).store(any(), any(), any(), any());
    }

    @Test
    public void upload_longEmojiFilename_truncatesWithoutSplittingSurrogatePair() {
        String rawName = "a".repeat(254) + "\uD83D\uDE00.png";
        MockMultipartFile file = new MockMultipartFile("file", rawName, "image/png", PNG_BYTES);
        when(storageService.store(eq("attachments"), eq(rawName), eq("image/png"), eq(PNG_BYTES)))
                .thenReturn(new StorageService.StoredFile("attachments/emoji.png", PNG_BYTES.length, "image/png"));

        AttachmentResponse response = attachmentService.upload(ownerId, file, 100, 100, null, null);

        assertThat(response.originalName().length()).isEqualTo(254);
        assertThat(Character.isHighSurrogate(
                response.originalName().charAt(response.originalName().length() - 1))).isFalse();
    }

    @Test
    public void presignAndFinalize_validPng_bindsRowWithoutHeapBuffer() {
        PresignTokenService tokens = new PresignTokenService(
                new JwtProperties("01234567890123456789012345678901", 900, 14),
                new ObjectMapper().findAndRegisterModules());
        AttachmentService svc = new AttachmentService(
                attachmentRepository, memberRepository, storageService, userRepository,
                new UploadAdmission(4, 100), transactionManagerProvider(), 20, tokens);
        when(storageService.supportsDirectPresignedPut()).thenReturn(true);
        when(storageService.createPresignedPutUrl(eq("attachments"), eq("image/png"), eq((long) PNG_BYTES.length), any()))
                .thenReturn(new StorageService.PresignedPutUrl(
                        "attachments/presigned.png",
                        "https://s3.example/upload",
                        "PUT",
                        java.util.Map.of("Content-Type", "image/png"),
                        java.time.Instant.now().plusSeconds(300)));

        var presign = svc.presignUpload(ownerId, new PresignUploadDto.PresignAttachmentRequest(
                "clip.png", "image/png", PNG_BYTES.length, 16, 16, null, null));
        assertThat(presign.directUploadSupported()).isTrue();
        assertThat(presign.uploadToken()).isNotBlank();

        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq("attachments/presigned.png"), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), PNG_BYTES.length, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(PNG_BYTES.length, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead(PNG_BYTES, PNG_BYTES.length));

        AttachmentResponse finalized = svc.finalizeUpload(ownerId, presign.uploadId(),
                new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken()));
        assertThat(finalized.mimeType()).isEqualTo("image/png");
        assertThat(finalized.sizeBytes()).isEqualTo(PNG_BYTES.length);
        org.mockito.ArgumentCaptor<MessageAttachment> saved =
                org.mockito.ArgumentCaptor.forClass(MessageAttachment.class);
        verify(attachmentRepository).save(saved.capture());
        String finalKey = destination.getValue();
        assertThat(finalKey).startsWith("attachments/").isNotEqualTo("attachments/presigned.png");
        verify(storageService).headObject(finalKey);
        verify(storageService).readPrefix(finalKey, 64 * 1024);
        assertThat(saved.getValue().getPresignUploadId()).isEqualTo(presign.uploadId());
        assertThat(saved.getValue().getStorageKey()).isEqualTo(finalKey);
    }

    @Test
    public void finalize_bogusObject_deletesObjectAndRejectsMime() {
        PresignTokenService tokens = new PresignTokenService(
                new JwtProperties("01234567890123456789012345678901", 900, 14),
                new ObjectMapper().findAndRegisterModules());
        AttachmentService svc = new AttachmentService(
                attachmentRepository, memberRepository, storageService, userRepository,
                new UploadAdmission(4, 100), transactionManagerProvider(), 20, tokens);
        when(storageService.supportsDirectPresignedPut()).thenReturn(true);
        when(storageService.createPresignedPutUrl(anyString(), anyString(), eq(10L), any()))
                .thenReturn(new StorageService.PresignedPutUrl(
                        "attachments/bad.png", "https://s3.example/bad", "PUT",
                        java.util.Map.of("Content-Type", "image/png"),
                        java.time.Instant.now().plusSeconds(300)));

        var presign = svc.presignUpload(ownerId, new PresignUploadDto.PresignAttachmentRequest(
                "bad.png", "image/png", 10L, null, null, null, null));
        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq("attachments/bad.png"), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), 10L, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(10L, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead("MZexecutable".getBytes(), 10L));

        ApiException ex = catchThrowableOfType(ApiException.class, () -> svc.finalizeUpload(
                ownerId, presign.uploadId(), new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken())));
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MIME_NOT_ALLOWED);
        verify(storageService, org.mockito.Mockito.atLeastOnce()).deleteIfExists(destination.getValue());
    }

    @Test
    public void copyForForward_clonesMemberAttachmentAndBlocksOutsiderAndEncrypted() {
        MessageAttachment memberReadable = attachment(ownerId, "attachments/src.png", true);
        when(attachmentRepository.findById(memberReadable.getId())).thenReturn(Optional.of(memberReadable));
        when(memberRepository.existsAdmittedAt(any(), eq(requesterId), any())).thenReturn(true);
        when(userRepository.findById(requesterId)).thenReturn(Optional.of(user(requesterId)));
        when(userRepository.findByIdForUpdate(requesterId)).thenReturn(Optional.of(user(requesterId)));
        when(storageService.copyStoredObject("attachments/src.png", "attachments", "image/png"))
                .thenReturn(new StorageService.StoredFile("attachments/cloned.png", 16L, "image/png"));

        AttachmentResponse copied = attachmentService.copyForForward(memberReadable.getId(), requesterId);
        assertThat(copied.url()).isEqualTo("/api/v1/files/attachments/cloned.png");

        ReflectionTestUtils.setField(memberReadable.getMessage(), "encryption", "E2EE_V1");
        ApiException e2eeBlocked = catchThrowableOfType(ApiException.class,
                () -> attachmentService.copyForForward(memberReadable.getId(), requesterId));
        assertThat(e2eeBlocked.getCode()).isEqualTo(ApiErrorCode.E2EE_MEDIA_UNSUPPORTED);
    }

    @Test
    public void loadAttachmentMetadata_skipsGroupAvatarScanForOwnerAndAdmittedMember() {
        MessageAttachment owned = attachment(ownerId, "attachments/owned.png", true);
        when(attachmentRepository.findById(owned.getId())).thenReturn(Optional.of(owned));
        AttachmentService.LoadedAttachment ownerLoaded = attachmentService.loadAttachmentMetadata(owned.getId(), ownerId);
        assertThat(ownerLoaded.storageKey()).isEqualTo("attachments/owned.png");
        verify(memberRepository, never()).isGroupAvatarReferenceForMember(anyString(), eq(ownerId));
        verify(memberRepository, never()).existsAdmittedAt(any(), eq(ownerId), any());

        when(memberRepository.existsAdmittedAt(any(), eq(requesterId), any())).thenReturn(true);
        AttachmentService.LoadedAttachment memberLoaded = attachmentService.loadAttachmentMetadata(owned.getId(), requesterId);
        assertThat(memberLoaded.storageKey()).isEqualTo("attachments/owned.png");
        verify(memberRepository, never()).isGroupAvatarReferenceForMember(anyString(), eq(requesterId));
    }

    @Test
    public void openContent_reusesAuthorizedMetadataWithoutSecondLookup() throws Exception {
        MessageAttachment owned = attachment(ownerId, "attachments/reused.png", true);
        when(attachmentRepository.findById(owned.getId())).thenReturn(Optional.of(owned));
        StorageService.StreamHandle handle = new StorageService.StreamHandle(
                new java.io.ByteArrayInputStream(new byte[]{1, 2, 3}), 3L);
        when(storageService.open("attachments/reused.png")).thenReturn(handle);

        AttachmentService.LoadedAttachment meta = attachmentService.loadAttachmentMetadata(owned.getId(), ownerId);
        try (AttachmentService.AttachmentContent content = attachmentService.openContent(meta)) {
            assertThat(content.attachment()).isSameAs(owned);
        }
        verify(attachmentRepository, org.mockito.Mockito.times(1)).findById(owned.getId());
    }
}
