package com.nexachat.attachment;

import com.nexachat.common.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.User;
import com.nexachat.user.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.UUID;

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
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Avatar file is required");
        }
        if (file.getSize() > StorageService.MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        try (UploadAdmission.Permit permit = uploadAdmission.acquire()) {
            byte[] bytes = file.getBytes();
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
                // Part A order: avatar advisory before user, also when bind waits.
                referenceCoordinator.lockForTransaction();
                User user = userRepository.findByIdForUpdate(userId)
                        .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
                if (user.getDeletedAt() != null) {
                    throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
                }
                if (!storageService.exists(stored.storageKey())) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
                String oldAvatarKey = ownedAvatarStorageKey(user.getAvatarUrl());
                user.changeAvatarUrl(storageService.resolveUrl(stored.storageKey()));
                userRepository.save(user);
                if (!stored.storageKey().equals(oldAvatarKey)) {
                    referenceCoordinator.deleteIfUnreferencedAfterCommit(oldAvatarKey);
                }
                return user.getAvatarUrl();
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
