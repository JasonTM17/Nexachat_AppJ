package com.nexachat.attachment.service;

import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.UUID;
import com.nexachat.attachment.support.AvatarUrlPolicy;
import com.nexachat.attachment.support.CoverImage;
import com.nexachat.attachment.support.StorageTransactionCleanup;
import com.nexachat.attachment.support.UploadAdmission;
/**
 * Service owning self-service avatar validation, admission control, external
 * storage persistence outside the transaction, and post-commit orphan cleanup.
 */
@Service
public class AvatarUploadService {

    private final StorageService storageService;
    private final UserRepository userRepository;
    private final AvatarReferenceCoordinator referenceCoordinator;
    private final UploadAdmission uploadAdmission;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public AvatarUploadService(
            StorageService storageService,
            UserRepository userRepository,
            AvatarReferenceCoordinator referenceCoordinator,
            UploadAdmission uploadAdmission,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.storageService = storageService;
        this.userRepository = userRepository;
        this.referenceCoordinator = referenceCoordinator;
        this.uploadAdmission = uploadAdmission;
        this.transactionManagerProvider = transactionManagerProvider;
    }

    public String uploadUserAvatar(UUID userId, MultipartFile file) throws IOException {
        return upload(userId, file, false);
    }

    public String uploadCover(UUID userId, MultipartFile file) throws IOException {
        return upload(userId, file, true);
    }

    public void removeCover(UUID userId) {
        new TransactionTemplate(transactionManagerProvider.getObject()).executeWithoutResult(tx -> {
            User user = lockProfile(userId);
            String oldKey = ownedAvatarStorageKey(user.getCoverUrl());
            user.changeCoverUrl(null);
            userRepository.save(user);
            referenceCoordinator.deleteIfUnreferencedAfterCommit(oldKey);
        });
    }

    private User lockProfile(UUID userId) {
        // Same order as the orphan sweep and avatar replacement.
        referenceCoordinator.lockForTransaction();
        return userRepository.findByIdForUpdate(userId).filter(user -> user.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
    }

    private String upload(UUID userId, MultipartFile file, boolean cover) throws IOException {
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Avatar file is required");
        }
        if (file.getSize() > (cover ? CoverImage.MAX_BYTES : StorageService.MAX_FILE_SIZE_BYTES)) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        try (UploadAdmission.Permit permit = uploadAdmission.acquire()) {
            byte[] bytes = cover ? CoverImage.normalize(file.getBytes()) : file.getBytes();
            String sniffed = MagicBytes.sniff(bytes);
            if (sniffed == null || !sniffed.startsWith("image/")) {
                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            PlatformTransactionManager txManager = transactionManagerProvider.getObject();
            StorageService.StoredFile stored = StorageTransactionCleanup.outsideCallerTransaction(
                    txManager, () -> {
                        User candidate = userRepository.findById(userId)
                                .orElseThrow(() -> ApiException.of(
                                        ApiErrorCode.USER_NOT_FOUND, "User not found"));
                        if (candidate.getDeletedAt() != null) {
                            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
                        }
                        return storageService.store(
                                "avatars", file.getOriginalFilename(), file.getContentType(), bytes);
                    });
            TransactionTemplate txTemplate = new TransactionTemplate(txManager);
            return StorageTransactionCleanup.bind(storageService, stored.storageKey(), txTemplate, () -> {
                User user = lockProfile(userId);
                if (!storageService.exists(stored.storageKey())) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
                String oldAvatarKey = ownedAvatarStorageKey(cover ? user.getCoverUrl() : user.getAvatarUrl());
                String url = storageService.resolveUrl(stored.storageKey());
                if (cover) user.changeCoverUrl(url);
                else user.changeAvatarUrl(url);
                userRepository.save(user);
                if (!stored.storageKey().equals(oldAvatarKey)) {
                    referenceCoordinator.deleteIfUnreferencedAfterCommit(oldAvatarKey);
                }
                return url;
            });
        }
    }

    private static String ownedAvatarStorageKey(String avatarUrl) {
        if (avatarUrl == null || !avatarUrl.startsWith(AvatarUrlPolicy.FILES_PATH)) {
            return null;
        }
        String storageKey = avatarUrl.substring(AvatarUrlPolicy.FILES_PATH.length());
        return AvatarUrlPolicy.AVATAR_STORAGE_KEY.matcher(storageKey).matches() ? storageKey : null;
    }
}
