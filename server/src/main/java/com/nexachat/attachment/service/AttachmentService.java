package com.nexachat.attachment.service;

import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.util.TextTruncation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.dto.AttachmentResponse;
import com.nexachat.message.dto.AttachmentServingRow;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import com.nexachat.attachment.support.PendingPresignStore;
import com.nexachat.attachment.support.StorageContentPolicy;
import com.nexachat.attachment.support.StorageTransactionCleanup;
import com.nexachat.attachment.support.UploadAdmission;
/**
 * Attachment use cases (phase-09 multimedia, plan §10.2 + UC-09):
 * upload-first, bind-at-send.
 *
 * <p><b>Upload</b> ({@code POST /api/v1/attachments}): stores the bytes via
 * {@link StorageService} — which re-sniffs the real content, enforces the
 * magic-byte whitelist and the 25MB ceiling — then inserts an UNBOUND
 * {@code message_attachments} row owned by the caller
 * ({@code message_id = NULL} per V2). The id is what the client later passes
 * as {@code attachmentIds} on send.
 *
 * <p><b>Download authZ</b> — the fix for the documented FileController gap
 * (plan §13 "Unauthorized file access"): a stored attachment is readable iff
 * the requester is its owner OR is a member of the bound message's
 * conversation; an unbound upload is owner-only. The same rule backs both the
 * id-addressed {@code GET /api/v1/attachments/{id}/content} endpoint and the
 * raw {@code /api/v1/files/**} serving path ({@link #assertStorageKeyReadable}),
 * so neither door bypasses the other.
 */
@Service
public class AttachmentService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);

    /**
     * Upload ceiling — mirrors {@code spring.servlet.multipart.max-file-size}
     * (25MB) and {@link StorageService#MAX_FILE_SIZE_BYTES}. Enforced here
     * too so the rejection is a clean 413 even when the multipart layer did
     * not trip first (e.g. tests, alternate storage backends).
     */
    public static final long MAX_FILE_SIZE_BYTES = StorageService.MAX_FILE_SIZE_BYTES;

    /** Logical storage subdirectory for message attachments. */
    public static final String STORAGE_SUBDIR = "attachments";

    private static final int MAX_ORIGINAL_NAME_LENGTH = 255;

    /** BlurHash placeholders are 6..64 characters from the BlurHash base83 alphabet. */
    public static final int BLUR_HASH_MIN_LENGTH = 6;
    public static final int BLUR_HASH_MAX_LENGTH = 64;
    public static final int DEFAULT_MAX_UNBOUND_PER_USER = 20;
    /** Keep expired reservations briefly for an in-flight finalize, then reclaim inline. */
    private static final Duration PRESIGN_RECLAIM_GRACE = Duration.ofMinutes(1);
    private static final int PRESIGN_RECLAIM_BATCH = 50;
    private static final Pattern BLUR_HASH_ALPHABET =
            Pattern.compile("^[0-9A-Za-z#$%*+,\\-.:;=?@\\[\\]^_{|}~]+$");

    private final MessageAttachmentRepository attachmentRepository;
    private final ConversationMemberRepository memberRepository;
    private final StorageService storageService;
    private final UserRepository userRepository;
    private final UploadAdmission uploadAdmission;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final int maxUnboundPerUser;
    private final PresignTokenService presignTokenService;
    private final PendingPresignStore pendingPresignStore;

    public AttachmentService(MessageAttachmentRepository attachmentRepository,
                             ConversationMemberRepository memberRepository,
                             StorageService storageService,
                             UserRepository userRepository,
                             UploadAdmission uploadAdmission,
                             ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this(attachmentRepository, memberRepository, storageService, userRepository,
                uploadAdmission, transactionManagerProvider, DEFAULT_MAX_UNBOUND_PER_USER,
                (PresignTokenService) null, (PendingPresignStore) null);
    }

    public AttachmentService(MessageAttachmentRepository attachmentRepository,
                             ConversationMemberRepository memberRepository,
                             StorageService storageService,
                             UserRepository userRepository,
                             UploadAdmission uploadAdmission,
                             ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                             @Value("${nexachat.attachments.max-unbound-per-user:20}") int maxUnboundPerUser) {
        this(attachmentRepository, memberRepository, storageService, userRepository,
                uploadAdmission, transactionManagerProvider, maxUnboundPerUser,
                (PresignTokenService) null, (PendingPresignStore) null);
    }

    @Autowired
    public AttachmentService(MessageAttachmentRepository attachmentRepository,
                             ConversationMemberRepository memberRepository,
                             StorageService storageService,
                             UserRepository userRepository,
                             UploadAdmission uploadAdmission,
                             ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                             @Value("${nexachat.attachments.max-unbound-per-user:20}") int maxUnboundPerUser,
                             ObjectProvider<PresignTokenService> presignTokenServiceProvider,
                             ObjectProvider<PendingPresignStore> pendingPresignStoreProvider) {
        this(attachmentRepository, memberRepository, storageService, userRepository,
                uploadAdmission, transactionManagerProvider, maxUnboundPerUser,
                presignTokenServiceProvider == null ? null : presignTokenServiceProvider.getIfAvailable(),
                pendingPresignStoreProvider == null ? null : pendingPresignStoreProvider.getIfAvailable());
    }

    public AttachmentService(MessageAttachmentRepository attachmentRepository,
                      ConversationMemberRepository memberRepository,
                      StorageService storageService,
                      UserRepository userRepository,
                      UploadAdmission uploadAdmission,
                      ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                      int maxUnboundPerUser,
                      PresignTokenService presignTokenService) {
        this(attachmentRepository, memberRepository, storageService, userRepository,
                uploadAdmission, transactionManagerProvider, maxUnboundPerUser, presignTokenService, null);
    }

    public AttachmentService(MessageAttachmentRepository attachmentRepository,
                      ConversationMemberRepository memberRepository,
                      StorageService storageService,
                      UserRepository userRepository,
                      UploadAdmission uploadAdmission,
                      ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                      int maxUnboundPerUser,
                      PresignTokenService presignTokenService,
                      PendingPresignStore pendingPresignStore) {
        this.attachmentRepository = attachmentRepository;
        this.memberRepository = memberRepository;
        this.storageService = storageService;
        this.userRepository = userRepository;
        this.uploadAdmission = uploadAdmission;
        this.transactionManagerProvider = transactionManagerProvider;
        this.maxUnboundPerUser = Math.max(1, maxUnboundPerUser);
        this.presignTokenService = presignTokenService;
        this.pendingPresignStore = pendingPresignStore;
    }

    private TransactionTemplate bindTransaction() {
        return new TransactionTemplate(transactionManagerProvider.getObject());
    }

    /**
     * A stored attachment's metadata plus an open stream over its bytes. The
     * caller owns the handle; closing it releases the underlying file.
     */
    public record AttachmentContent(
            MessageAttachment attachment,
            StorageService.StreamHandle content,
            boolean disappearing)
            implements AutoCloseable {

        public AttachmentContent(MessageAttachment attachment, StorageService.StreamHandle content) {
            this(attachment, content, false);
        }

        @Override
        public void close() throws java.io.IOException {
            content.close();
        }
    }

    /**
     * Stores {@code file} as an unbound attachment owned by {@code ownerId}.
     *
     * <p>The client filename is never trusted: {@code storage_key} is a
     * server-minted {@code <subdir>/<uuid>.<sniffed-ext>} and only a sanitized
     * copy of the name is kept as display metadata. The MIME persisted is the
     * sniffed one, not the client-declared Content-Type.
     *
     * @return the canonical attachment DTO (id + url + metadata) — 201 body
     * @throws ApiException {@code VALIDATION_FAILED} (missing/empty file or bad
     *                      dimensions), {@code FILE_TOO_LARGE} (413),
     *                      {@code MIME_NOT_ALLOWED} (415 — e.g. an .exe
     *                      renamed .png), {@code RATE_LIMITED} (429 — the
     *                      upload admission gate is saturated),
     *                      {@code USER_NOT_FOUND}
     */
    public AttachmentResponse upload(UUID ownerId, MultipartFile file,
                                     Integer width, Integer height, Integer duration,
                                     String blurHash) {
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Attachment file is required");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        validateDimension("width", width);
        validateDimension("height", height);
        validateDimension("duration", duration);
        String validatedBlurHash = validateBlurHash(blurHash);

        // Everything from the first whole-file copy to the last use of the
        // byte array runs under one admission slot; the slot is returned on
        // success, validation failure, storage failure and client abort.
        try (UploadAdmission.Permit permit = uploadAdmission.acquire()) {
            final byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (IOException ex) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read uploaded file");
            }
            if (bytes.length > MAX_FILE_SIZE_BYTES) {
                throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
            }
            // A blur hash describes an image placeholder; reject it before the bytes
            // are written so a bad claim never leaves a stored file behind.
            if (validatedBlurHash != null) {
                String sniffed = MagicBytes.sniff(bytes);
                if (sniffed == null || !sniffed.startsWith("image/")) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                            "Only image attachments may carry a blurHash");
                }
            }

            // Preserve owner-before-storage error precedence without holding a
            // transaction/row lock across external I/O. The caller transaction,
            // if any, resumes before bind so its rollback deletes this object.
            StorageService.StoredFile stored = StorageTransactionCleanup.outsideCallerTransaction(
                    transactionManagerProvider.getObject(), () -> {
                        // Commit/close the short read-only pre-check EntityManager before blocking
                        // on external storage I/O so no Hikari connection or session stays checked out.
                        TransactionTemplate precheckTx = bindTransaction();
                        precheckTx.setReadOnly(true);
                        precheckTx.executeWithoutResult(status -> {
                            User candidate = userRepository.findById(ownerId)
                                    .orElseThrow(() -> ApiException.of(
                                            ApiErrorCode.USER_NOT_FOUND, "User not found"));
                            if (candidate.getDeletedAt() != null) {
                                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
                            }
                            if (unboundUsage(ownerId, null) >= maxUnboundPerUser) {
                                throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                                        "Too many pending uploads; send or delete existing attachments first");
                            }
                        });
                        // store() re-sniffs the bytes and applies the magic-byte whitelist —
                        // a disguised executable dies there with MIME_NOT_ALLOWED.
                        return storageService.store(
                                STORAGE_SUBDIR, file.getOriginalFilename(), file.getContentType(), bytes);
                    });
            return StorageTransactionCleanup.bind(storageService, stored.storageKey(), bindTransaction(), () -> {
                User owner = userRepository.findByIdForUpdate(ownerId)
                        .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
                if (owner.getDeletedAt() != null) {
                    throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
                }
                if (unboundUsage(ownerId, null) >= maxUnboundPerUser) {
                    throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                            "Too many pending uploads; send or delete existing attachments first");
                }
                MessageAttachment attachment = MessageAttachment.upload(
                        owner, stored.storageKey(), sanitizeOriginalName(file.getOriginalFilename()),
                        stored.mimeType(), stored.sizeBytes(), width, height, duration, validatedBlurHash);
                attachmentRepository.save(attachment);
                return toResponse(attachment);
            });
        }
    }

    /**
     * Issues a short-lived S3 presigned PUT URL for a chat attachment after
     * enforcing caller eligibility, quota, MIME whitelist, and size bounds.
     */
    public PresignUploadDto.PresignUploadResponse presignUpload(
            UUID ownerId, PresignUploadDto.PresignAttachmentRequest request) {
        if (request == null || request.mimeType() == null || request.mimeType().isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "mimeType is required");
        }
        String normalizedMime = request.mimeType().trim().toLowerCase(Locale.ROOT);
        if (!StorageContentPolicy.isPresignMimeAllowed(normalizedMime)) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        if (request.sizeBytes() <= 0L || request.sizeBytes() > MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        validateDimension("width", request.width());
        validateDimension("height", request.height());
        validateDimension("duration", request.duration());
        String validatedBlurHash = validateBlurHash(request.blurHash());
        if (validatedBlurHash != null && !normalizedMime.startsWith("image/")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Only image attachments may carry a blurHash");
        }
        reclaimExpiredReservations(ownerId, PresignTokenService.SCOPE_ATTACHMENT);
        ensureActiveOwnerUnderUnboundCap(ownerId);
        if (!storageService.supportsDirectPresignedPut() || presignTokenService == null) {
            return PresignUploadDto.PresignUploadResponse.unsupported();
        }
        Duration ttl = Duration.ofMinutes(5);
        StorageService.PresignedPutUrl putUrl = storageService.createPresignedPutUrl(
                STORAGE_SUBDIR, normalizedMime, request.sizeBytes(), ttl);
        UUID uploadId = UUID.randomUUID();
        // Reserve a pending row under the owner lock BEFORE the URL is handed
        // out: an unfinalized presigned upload must count against the unbound
        // quota immediately, and its S3 object is tracked for orphan cleanup.
        reservePendingPresign(ownerId, PresignTokenService.SCOPE_ATTACHMENT,
                uploadId, putUrl.storageKey(), putUrl.expiresAt());
        String safeName = sanitizeOriginalName(request.originalName());
        PresignTokenService.UploadClaims claims = new PresignTokenService.UploadClaims(
                uploadId,
                ownerId,
                PresignTokenService.SCOPE_ATTACHMENT,
                putUrl.storageKey(),
                normalizedMime,
                request.sizeBytes(),
                safeName,
                request.width(),
                request.height(),
                request.duration(),
                validatedBlurHash,
                putUrl.expiresAt().getEpochSecond());
        String uploadToken = presignTokenService.issue(claims);
        return PresignUploadDto.PresignUploadResponse.direct(
                uploadId, putUrl.uploadUrl(), putUrl.requiredHeaders(), uploadToken, putUrl.expiresAt());
    }

    /**
     * Validates the uploaded S3 object via bounded range/head checks and persists
     * the unbound {@code message_attachments} row cleanly without buffering whole files.
     */
    public AttachmentResponse finalizeUpload(
            UUID ownerId, UUID uploadId, PresignUploadDto.FinalizeUploadRequest request) {
        if (presignTokenService == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Direct upload is unavailable");
        }
        reclaimExpiredReservations(ownerId, PresignTokenService.SCOPE_ATTACHMENT);
        PresignTokenService.UploadClaims claims = presignTokenService.verify(
                request == null ? null : request.uploadToken(),
                ownerId,
                uploadId,
                PresignTokenService.SCOPE_ATTACHMENT);
        // A timed-out object-store operation may finish after the DB lock is
        // released. Never reuse its destination, even for the same upload.
        String finalKey = StorageContentPolicy.newStorageKey(STORAGE_SUBDIR, claims.mimeType());
        return StorageTransactionCleanup.bindIfUnreferenced(
                storageService,
                finalKey,
                bindTransaction(),
                () -> {
                    requireActiveOwnerForUpdate(ownerId);
                    return attachmentRepository.findByStorageKey(finalKey).isPresent();
                },
                () -> {
                    User owner = requireActiveOwnerForUpdate(ownerId);
                    // Older servers persisted the writable key itself. Never
                    // delete that object, including when uploads are disabled.
                    var replay = attachmentRepository.findByStorageKey(claims.storageKey())
                            .or(() -> attachmentRepository.findByPresignUploadId(uploadId));
                    if (replay.isPresent()) {
                        var row = replay.get();
                        if (!ownerId.equals(row.getOwner().getId())) {
                            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Upload is owned by another user");
                        }
                        deletePendingPresign(uploadId);
                        if (!claims.storageKey().equals(row.getStorageKey())) {
                            StorageTransactionCleanup.deleteAfterCommit(storageService, claims.storageKey());
                        }
                        return toResponse(row);
                    }
                    enforceUnboundQuotaForUpdate(ownerId, uploadId);
                    // Copy first, then verify the copy: an overwrite of the
                    // staging key during verification cannot affect the bytes
                    // this transaction binds. The owner lock above serializes
                    // concurrent finalizes so no late copy can overwrite a
                    // committed destination.
                    StorageService.StoredFile copied = storageService.copyStoredObjectTo(
                            claims.storageKey(), finalKey, claims.mimeType());
                    StorageContentPolicy.VerifiedStoredUpload verified = StorageContentPolicy.verifyPresignedUpload(
                            storageService,
                            copied.storageKey(),
                            claims.mimeType(),
                            MAX_FILE_SIZE_BYTES,
                            false,
                            MagicBytes.ALLOWED_MIMES);
                    if (claims.blurHash() != null && !verified.sniffedMimeType().startsWith("image/")) {
                        storageService.deleteIfExists(copied.storageKey());
                        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                                "Only image attachments may carry a blurHash");
                    }
                    Integer duration = claims.durationMs() != null
                            ? claims.durationMs() : verified.videoDurationMs();
                    MessageAttachment attachment = MessageAttachment.upload(
                            owner,
                            copied.storageKey(),
                            sanitizeOriginalName(claims.originalName()),
                            verified.sniffedMimeType(),
                            verified.sizeBytes(),
                            claims.width(),
                            claims.height(),
                            duration,
                            claims.blurHash());
                    attachment.recordPresignedUpload(uploadId);
                    attachmentRepository.save(attachment);
                    // Drop the staging object only after the copy is durable so
                    // a rollback leaves the upload retryable.
                    StorageTransactionCleanup.deleteAfterCommit(storageService, claims.storageKey());
                    return toResponse(attachment);
                });
    }

    /**
     * Creates a server-side clone of an attachment the caller may read so
     * media/audio/file messages can be forwarded without client byte re-upload
     * or shared-key retention hazards.
     */
    public AttachmentResponse copyForForward(UUID attachmentId, UUID requesterId) {
        LoadedAttachment sourceMeta = loadAttachmentMetadata(attachmentId, requesterId);
        MessageAttachment source = sourceMeta.attachment();
        Message bound = source.getMessage();
        if (bound != null && bound.getEncryption() != null && !bound.getEncryption().isBlank()) {
            throw ApiException.of(ApiErrorCode.E2EE_MEDIA_UNSUPPORTED,
                    "Encrypted attachments cannot be forwarded");
        }
        ensureActiveOwnerUnderUnboundCap(requesterId);
        StorageService.StoredFile copied = storageService.copyStoredObject(
                sourceMeta.storageKey(), STORAGE_SUBDIR, source.getMimeType());
        return StorageTransactionCleanup.bind(storageService, copied.storageKey(), bindTransaction(), () -> {
            User owner = requireActiveOwnerWithinQuotaForUpdate(requesterId);
            MessageAttachment clone = MessageAttachment.upload(
                    owner,
                    copied.storageKey(),
                    sanitizeOriginalName(source.getOriginalName()),
                    source.getMimeType(),
                    copied.sizeBytes(),
                    source.getWidth(),
                    source.getHeight(),
                    source.getDurationMs(),
                    source.getBlurHash());
            attachmentRepository.save(clone);
            return toResponse(clone);
        });
    }

    private void ensureActiveOwnerUnderUnboundCap(UUID ownerId) {
        TransactionTemplate precheckTx = bindTransaction();
        precheckTx.setReadOnly(true);
        precheckTx.executeWithoutResult(status -> {
            User candidate = userRepository.findById(ownerId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
            if (candidate.getDeletedAt() != null) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
            if (unboundUsage(ownerId, null) >= maxUnboundPerUser) {
                throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                        "Too many pending uploads; send or delete existing attachments first");
            }
        });
    }

    /**
     * Reserves one pending presigned upload under the owner row lock: the
     * unbound quota is unbound attachment rows PLUS active pending presigns,
     * and the reservation row is inserted before the presigned URL is used.
     */
    private void reservePendingPresign(UUID ownerId, String scope, UUID uploadId,
                                        String storageKey, java.time.Instant expiresAt) {
        if (pendingPresignStore == null) {
            return;
        }
        bindTransaction().executeWithoutResult(status -> {
            User owner = userRepository.findByIdForUpdate(ownerId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
            if (owner.getDeletedAt() != null) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
            if (unboundUsage(ownerId, null) >= maxUnboundPerUser) {
                throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                        "Too many pending uploads; send or delete existing attachments first");
            }
            pendingPresignStore.insert(uploadId, ownerId, scope, storageKey, expiresAt);
        });
    }

    /** Drops the reservation of a finalized or replayed upload. */
    private void deletePendingPresign(UUID uploadId) {
        if (pendingPresignStore == null || uploadId == null) {
            return;
        }
        pendingPresignStore.deleteByUploadId(uploadId);
    }

    /** Unbound attachment rows plus active pending presigns (excluding one upload when finalizing). */
    private long unboundUsage(UUID ownerId, UUID excludedUploadId) {
        long attachments = attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId);
        long pending = pendingPresignStore == null ? 0L
                : excludedUploadId == null
                        ? pendingPresignStore.countOutstanding(ownerId, PresignTokenService.SCOPE_ATTACHMENT)
                        : pendingPresignStore.countOutstandingExcluding(ownerId,
                                PresignTokenService.SCOPE_ATTACHMENT, excludedUploadId);
        return attachments + pending;
    }

    /**
     * M-04: reclaim expired reservations inline (oldest first) so an
     * unfinalized upload cannot free quota merely by waiting out the presign
     * TTL. Objects are deleted before their rows; if either step fails the row
     * remains and keeps counting against the quota (fail closed).
     */
    private void reclaimExpiredReservations(UUID ownerId, String scope) {
        if (pendingPresignStore == null) {
            return;
        }
        OffsetDateTime cutoff = OffsetDateTime.ofInstant(
                java.time.Instant.now().minus(PRESIGN_RECLAIM_GRACE), ZoneOffset.UTC);
        List<PendingPresignStore.ExpiredReservation> expired =
                pendingPresignStore.findExpiredByOwner(ownerId, scope, cutoff, PRESIGN_RECLAIM_BATCH);
        if (expired == null || expired.isEmpty()) {
            return;
        }
        for (PendingPresignStore.ExpiredReservation row : expired) {
            try {
                if (!pendingPresignStore.isStorageKeyReferenced(row.storageKey())) {
                    storageService.deleteIfExists(row.storageKey());
                }
                pendingPresignStore.deleteByUploadId(row.uploadId());
            } catch (RuntimeException failure) {
                log.warn("Could not reclaim expired presign reservation {} ({})",
                        row.uploadId(), failure.getClass().getSimpleName());
            }
        }
    }

    private User requireActiveOwnerForUpdate(UUID ownerId) {
        User owner = userRepository.findByIdForUpdate(ownerId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (owner.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        return owner;
    }

    private void enforceUnboundQuotaForUpdate(UUID ownerId, UUID finalizingUploadId) {
        // The finalizing upload's own reservation is excluded from the count
        // (it is about to become an attachment row) and deleted in this same
        // transaction, inside StorageTransactionCleanup.bindIfUnreferenced.
        if (unboundUsage(ownerId, finalizingUploadId) >= maxUnboundPerUser) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many pending uploads; send or delete existing attachments first");
        }
        if (pendingPresignStore != null && finalizingUploadId != null) {
            pendingPresignStore.deleteByUploadId(finalizingUploadId);
        }
    }

    private User requireActiveOwnerWithinQuotaForUpdate(UUID ownerId) {
        User owner = requireActiveOwnerForUpdate(ownerId);
        enforceUnboundQuotaForUpdate(ownerId, null);
        return owner;
    }

    /**
     * AuthZ-guarded content load for {@code GET /api/v1/attachments/{id}/content}.
     *
     * @throws ApiException {@code ATTACHMENT_NOT_FOUND} (404 — unknown id),
     *                      {@code NOT_MEMBER} (403 — requester is neither the
     *                      owner nor a member of the bound conversation)
     */
    public AttachmentContent loadContent(UUID attachmentId, UUID requesterId) {
        return openContent(loadAttachmentMetadata(attachmentId, requesterId));
    }

    /** Opens the storage stream for metadata already authorized by {@link #loadAttachmentMetadata}. */
    public AttachmentContent openContent(LoadedAttachment loaded) {
        return new AttachmentContent(
                loaded.attachment(), storageService.open(loaded.storageKey()), loaded.disappearing());
    }

    public LoadedAttachment loadAttachmentMetadata(UUID attachmentId, UUID requesterId) {
        TransactionTemplate readTx = new TransactionTemplate(transactionManagerProvider.getObject());
        readTx.setReadOnly(true);
        return readTx.execute(status -> {
            MessageAttachment attachment = attachmentRepository.findById(attachmentId)
                    .orElseThrow(() -> ApiException.of(
                            ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found"));
            assertReadable(attachment, requesterId);
            return new LoadedAttachment(attachment, attachment.getStorageKey(), isDisappearing(attachment));
        });
    }

    public static boolean isDisappearing(MessageAttachment attachment) {
        Message bound = attachment == null ? null : attachment.getMessage();
        return bound != null && bound.getExpiresAt() != null;
    }

    public record LoadedAttachment(
            MessageAttachment attachment,
            String storageKey,
            boolean disappearing) {

        public LoadedAttachment(MessageAttachment attachment, String storageKey) {
            this(attachment, storageKey, false);
        }
    }

    /**
     * Applies the attachment authZ rule to the raw {@code /api/v1/files/**}
     * path (FileController): an exact storage key that maps to a
     * {@code message_attachments} row must satisfy the same owner/member rule
     * as {@link #loadContent}. If the exact lookup misses, the storage layer
     * still rejects case-variant paths before opening bytes. Keys with no
     * attachment row — avatars and other profile-public files — pass unchecked:
     * they have no membership concept.
     *
     * <p>Implemented with one projection query that already joins the bound
     * message, owner id and conversation id ({@link AttachmentServingRow}), so
     * the authZ rule and the serving metadata cost one statement instead of an
     * entity load plus a lazy {@code Message} initialization.</p>
     *
     * @throws ApiException {@code NOT_MEMBER} when the key is an attachment the
     *                      requester may not read
     */
    @Transactional(readOnly = true)
    public Optional<AttachmentServingRow> assertStorageKeyReadable(String storageKey, UUID requesterId) {
        return attachmentRepository.findServingRowByStorageKey(storageKey).map(row -> {
            if (!row.storageKey().equals(storageKey)) {
                throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
            }
            assertReadable(row, requesterId);
            return row;
        });
    }

    /**
     * Same owner/member/group-avatar rule as {@link #assertReadable(MessageAttachment, UUID)},
     * applied to the single-query serving projection.
     */
    private void assertReadable(AttachmentServingRow row, UUID requesterId) {
        if (row.bound()) {
            if (row.messageDeletedAt() != null) {
                throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
            }
            // A disappearing message stops serving its bytes the moment it expires, not when the
            // purge sweep gets to it.
            if (row.messageExpiresAt() != null
                    && !row.messageExpiresAt().isAfter(Instant.now())) {
                throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
            }
            if (row.peerSuppressedFlag() && !row.ownerId().equals(requesterId)) {
                throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
            }
        }
        if (row.ownerId().equals(requesterId)) {
            return;
        }
        if (row.bound()
                && memberRepository.existsAdmittedAt(
                        row.conversationId(), requesterId, row.messageCreatedAt())) {
            return;
        }
        // Fallback for members who joined after a message attachment became the group avatar.
        if (memberRepository.isGroupAvatarReferenceForMember(row.storageKey(), requesterId)) {
            return;
        }
        throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not allowed to read this attachment");
    }

    /**
     * The single authZ rule (plan §13): owner always may; otherwise the
     * requester must have been a member of the bound message's conversation when it was sent. Unbound
     * uploads are owner-only.
     */
    private void assertReadable(MessageAttachment attachment, UUID requesterId) {
        Message bound = attachment.getMessage();
        if (bound != null && bound.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
        }
        // A disappearing message stops serving its bytes the moment it expires, not when the
        // purge sweep gets to it.
        if (bound != null && bound.getExpiresAt() != null
                && !bound.getExpiresAt().isAfter(java.time.Instant.now())) {
            throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
        }
        if (bound != null && bound.isPeerSuppressed()
                && !attachment.getOwner().getId().equals(requesterId)) {
            throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
        }
        if (attachment.getOwner().getId().equals(requesterId)) {
            return;
        }
        if (bound != null
                && memberRepository.existsAdmittedAt(
                        bound.getConversation().getId(), requesterId, bound.getCreatedAt())) {
            return;
        }
        // Fallback for members who joined after a message attachment became the group avatar.
        if (memberRepository.isGroupAvatarReferenceForMember(attachment.getStorageKey(), requesterId)) {
            return;
        }
        throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not allowed to read this attachment");
    }

    private AttachmentResponse toResponse(MessageAttachment attachment) {
        return new AttachmentResponse(
                attachment.getId(),
                storageService.resolveUrl(attachment.getStorageKey()),
                attachment.getOriginalName(),
                attachment.getMimeType(),
                attachment.getSizeBytes(),
                attachment.getWidth(),
                attachment.getHeight(),
                attachment.getDurationMs(),
                attachment.getBlurHash());
    }

    /**
     * Validates an optional client-supplied BlurHash: 6..64 characters from the
     * BlurHash base83 alphabet. A null/blank value is accepted as "absent".
     *
     * @return the validated hash, or {@code null} when absent
     * @throws ApiException {@code VALIDATION_FAILED} (400) on any invalid value
     */
    public static String validateBlurHash(String blurHash) {
        if (blurHash == null || blurHash.isBlank()) {
            return null;
        }
        if (blurHash.length() < BLUR_HASH_MIN_LENGTH
                || blurHash.length() > BLUR_HASH_MAX_LENGTH
                || !BLUR_HASH_ALPHABET.matcher(blurHash).matches()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "blurHash must be 6 to 64 BlurHash base83 characters");
        }
        return blurHash;
    }

    private static void validateDimension(String field, Integer value) {
        if (value != null && value < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, field + " must not be negative");
        }
    }

    /**
     * Turns a client filename into safe display metadata: drops any directory
     * portion (both separators), removes control and quoting characters, caps
     * at the column length, and falls back to {@code "file"} when nothing
     * usable remains. The result is safe to persist and to echo inside a
     * Content-Disposition header.
     */
    public static String sanitizeOriginalName(String originalFilename) {
        if (originalFilename == null) {
            return "file";
        }
        String name = originalFilename;
        int lastSlash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            name = name.substring(lastSlash + 1);
        }
        StringBuilder cleaned = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7F && c != '"' && c != ';') {
                cleaned.append(c);
            }
        }
        name = cleaned.toString().trim();
        if (name.isEmpty()) {
            return "file";
        }
        return TextTruncation.truncateUtf16Safe(name, MAX_ORIGINAL_NAME_LENGTH);
    }
}
