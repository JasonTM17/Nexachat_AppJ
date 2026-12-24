package com.nexachat.conversation.service;

import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.StorageTransactionCleanup;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.conversation.dto.WallpaperRequest;
import com.nexachat.conversation.dto.WallpaperResponse;
import com.nexachat.user.repository.UserBlockRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
/**
 * Shared two-sided conversation wallpaper service (V66).
 *
 * <p>Every mutation updates {@code conversations.wallpaper_*} under the
 * conversation row lock and publishes a {@code WALLPAPER_UPDATED}
 * {@link ConversationUpdatedEvent} so both participants see preset or custom
 * uploaded photo changes immediately in real time and across inbox syncs.</p>
 */
@Service
public class ConversationWallpaperService {

    public static final int MAX_DIM = 100;
    public static final int DEFAULT_PHOTO_DIM = 25;
    public static final String PHOTO_PREFIX = "photo:";
    public static final Set<String> PRESET_KEYS = Set.of(
            "aurora", "sunset", "lavender", "mint", "peach", "ocean", "midnight", "dune");

    private static final String ENQUEUE_STORAGE_DELETE = """
            INSERT INTO pending_storage_deletions (storage_key)
            VALUES (?)
            ON CONFLICT (storage_key) DO NOTHING
            """;

    public record StoredWallpaperPhoto(String storageKey, String wallpaperKey, String mimeType) {
    }

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserBlockRepository blockRepository;
    private final StorageService storageService;
    private final UploadAdmission uploadAdmission;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public ConversationWallpaperService(ConversationRepository conversationRepository,
                                 ConversationMemberRepository memberRepository) {
        this(conversationRepository, memberRepository, null, null, null, null, null, null);
    }

    @Autowired
    public ConversationWallpaperService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            UserBlockRepository blockRepository,
            StorageService storageService,
            UploadAdmission uploadAdmission,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
            JdbcTemplate jdbcTemplate,
            ApplicationEventPublisher eventPublisher) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.blockRepository = blockRepository;
        this.storageService = storageService;
        this.uploadAdmission = uploadAdmission;
        this.transactionManagerProvider = transactionManagerProvider;
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Sets a shared preset wallpaper, adjusts dim on the active wallpaper
     * (preset or active {@code photo:<token>}), or resets to default when key is blank.
     */
    @Transactional
    public void setWallpaper(UUID userId, UUID conversationId, WallpaperRequest request) {
        Conversation conversation = lockConversation(conversationId);
        requireMember(conversationId, userId);
        enforceDirectBlockPolicy(conversation, userId);

        String rawKey = request == null ? null : request.key();
        String key = rawKey == null ? null : rawKey.trim();
        int dim = request == null ? 0 : request.dim();
        boolean hasKey = key != null && !key.isBlank();
        if (!hasKey && dim != 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "dim requires a wallpaper key");
        }
        if (dim < 0 || dim > MAX_DIM) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "dim must be between 0 and " + MAX_DIM);
        }
        if (!hasKey) {
            applyReset(conversation);
            return;
        }
        if (key.startsWith(PHOTO_PREFIX)) {
            if (!key.equals(conversation.getWallpaperKey())
                    || conversation.getWallpaperImageKey() == null
                    || conversation.getWallpaperImageKey().isBlank()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Unknown wallpaper photo key");
            }
            conversation.setWallpaper(key, dim, conversation.getWallpaperImageKey());
            conversationRepository.save(conversation);
            publishWallpaperUpdate(conversation);
            return;
        }
        if (!PRESET_KEYS.contains(key)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Unsupported wallpaper preset");
        }
        String oldImageKey = conversation.getWallpaperImageKey();
        conversation.setWallpaper(key, dim, null);
        conversationRepository.save(conversation);
        enqueueOldImage(oldImageKey, null);
        publishWallpaperUpdate(conversation);
    }

    /**
     * Uploads and binds a shared still image wallpaper for all conversation
     * members. Object storage I/O runs outside the database lock/transaction.
     */
    public WallpaperResponse uploadWallpaperPhoto(
            UUID userId, UUID conversationId, MultipartFile file, Integer dim) throws IOException {
        if (storageService == null || uploadAdmission == null || transactionManagerProvider == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Storage unavailable");
        }
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Wallpaper image is required");
        }
        if (file.getSize() > StorageService.MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        if (dim != null && (dim < 0 || dim > MAX_DIM)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "dim must be between 0 and " + MAX_DIM);
        }
        int resolvedDim = dim == null ? DEFAULT_PHOTO_DIM : dim;

        PlatformTransactionManager txManager = transactionManagerProvider.getObject();
        try (UploadAdmission.Permit permit = uploadAdmission.acquire()) {
            byte[] bytes = file.getBytes();
            String sniffed = MagicBytes.sniff(bytes);
            if (sniffed == null || !StorageService.STILL_IMAGE_MIME_TYPES.contains(sniffed)) {
                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            StorageService.StoredFile stored = StorageTransactionCleanup.outsideCallerTransaction(
                    txManager, () -> {
                        Conversation candidate = conversationRepository.findById(conversationId)
                                .orElseThrow(() -> ApiException.of(
                                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
                        requireMember(conversationId, userId);
                        enforceDirectBlockPolicy(candidate, userId);
                        return storageService.store(
                                "wallpapers", file.getOriginalFilename(), file.getContentType(), bytes);
                    });
            TransactionTemplate txTemplate = new TransactionTemplate(txManager);
            return StorageTransactionCleanup.bind(storageService, stored.storageKey(), txTemplate, () -> {
                Conversation conversation = lockConversation(conversationId);
                requireMember(conversationId, userId);
                enforceDirectBlockPolicy(conversation, userId);
                if (!storageService.exists(stored.storageKey())) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
                String oldImageKey = conversation.getWallpaperImageKey();
                String newKey = PHOTO_PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                conversation.setWallpaper(newKey, resolvedDim, stored.storageKey());
                conversationRepository.save(conversation);
                enqueueOldImage(oldImageKey, stored.storageKey());
                publishWallpaperUpdate(conversation);
                return new WallpaperResponse(newKey, resolvedDim);
            });
        }
    }

    /** Resolves the active shared wallpaper photo for streaming to a conversation member. */
    @Transactional(readOnly = true)
    public StoredWallpaperPhoto loadWallpaperPhoto(UUID userId, UUID conversationId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        String imageKey = conversation.getWallpaperImageKey();
        if (imageKey == null || imageKey.isBlank()) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND, "Wallpaper photo not found");
        }
        String mimeType = MediaResponseHelper.resolveMimeType(null, imageKey);
        return new StoredWallpaperPhoto(imageKey, conversation.getWallpaperKey(), mimeType);
    }

    /** Resets the shared wallpaper back to the default theme; idempotent. */
    @Transactional
    public void clearWallpaper(UUID userId, UUID conversationId) {
        Conversation conversation = lockConversation(conversationId);
        requireMember(conversationId, userId);
        enforceDirectBlockPolicy(conversation, userId);
        applyReset(conversation);
    }

    private void applyReset(Conversation conversation) {
        String oldImageKey = conversation.getWallpaperImageKey();
        conversation.clearWallpaper();
        conversationRepository.save(conversation);
        enqueueOldImage(oldImageKey, null);
        publishWallpaperUpdate(conversation);
    }

    private Conversation lockConversation(UUID conversationId) {
        return conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
    }

    private void requireMember(UUID conversationId, UUID userId) {
        if (memberRepository.findByConversation_IdAndUser_Id(conversationId, userId).isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private void enforceDirectBlockPolicy(Conversation conversation, UUID userId) {
        if (blockRepository == null || conversation.getType() != Conversation.Type.DIRECT) {
            return;
        }
        List<UUID> peers = memberRepository.findOtherMemberIds(conversation.getId(), userId);
        if (peers.isEmpty()) {
            return;
        }
        UUID peerId = peers.get(0);
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(userId, peerId)) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(peerId, userId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "Cannot change wallpaper in this conversation");
        }
    }

    private void enqueueOldImage(String oldImageKey, String replacementKey) {
        if (oldImageKey == null || oldImageKey.isBlank()
                || oldImageKey.equals(replacementKey)) {
            return;
        }
        if (jdbcTemplate != null) {
            jdbcTemplate.update(ENQUEUE_STORAGE_DELETE, oldImageKey);
        }
        if (storageService != null) {
            // Delete the superseded object right after commit like avatar/cover
            // replacement; the durable queue row above remains the retry path
            // for an operator-enabled retention sweep if this delete fails.
            StorageTransactionCleanup.deleteAfterCommit(storageService, oldImageKey);
        }
    }

    private void publishWallpaperUpdate(Conversation conversation) {
        if (eventPublisher == null) {
            return;
        }
        ConversationUpdatePayload payload = new ConversationUpdatePayload(
                conversation.getId(),
                conversation.getTitle(),
                conversation.getAvatarUrl(),
                "WALLPAPER_UPDATED",
                memberRepository.findMembers(conversation.getId()),
                conversation.isE2eeEnabled(),
                conversation.getDisappearingSeconds() == null
                        ? 0 : conversation.getDisappearingSeconds(),
                conversation.getWallpaperKey(),
                conversation.getWallpaperDim());
        eventPublisher.publishEvent(new ConversationUpdatedEvent(
                conversation.getId(), payload, List.of()));
    }
}
