package com.nexachat.user.service;


import com.nexachat.user.repository.AccountDeletionJdbcSupport;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.auth.event.AccessTokensRevokedEvent;
import com.nexachat.attachment.service.AvatarReferenceCoordinator;
import com.nexachat.call.repository.CallRecordRepository;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.auth.service.TokenService;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.recovery.model.OtpPurpose;
import com.nexachat.ws.support.StompRevocationFence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Permanently deletes (tombstones) the authenticated account in one
 * transaction: revoke sessions, scrub PII, leave every group, and keep direct
 * conversations plus sent messages for the other members.
 */
@Service
public class AccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);
    private static final String FILES_PREFIX = "/api/v1/files/";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final UserDeviceTokenRepository deviceTokenRepository;
    private final ConversationMemberRepository memberRepository;
    private final CallRecordRepository callRecordRepository;
    private final GroupService groupService;
    private final StorageService storageService;
    private final AvatarReferenceCoordinator avatarReferenceCoordinator;
    private final ContactRepository contactRepository;
    private final Clock clock;
    private final AccountDeletionJdbcSupport jdbcSupport;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountDeletionCoordination coordination;
    private final StompRevocationFence revocationFence;
    private final EmailOtpService emailOtpService;
    private final org.springframework.beans.factory.ObjectProvider<com.nexachat.e2ee.service.E2eeDeviceService> e2eeDeviceService;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public AccountDeletionService(UserRepository userRepository,
                                  PasswordEncoder passwordEncoder,
                                  TokenService tokenService,
                                  UserDeviceTokenRepository deviceTokenRepository,
                                  ConversationMemberRepository memberRepository,
                                  @Lazy CallRecordRepository callRecordRepository,
                                  GroupService groupService,
                                  StorageService storageService,
                                  AvatarReferenceCoordinator avatarReferenceCoordinator,
                                  ContactRepository contactRepository,
                                  Clock clock,
                                  AccountDeletionJdbcSupport jdbcSupport,
                                  ApplicationEventPublisher eventPublisher,
                                  AccountDeletionCoordination coordination,
                                  StompRevocationFence revocationFence,
                                  EmailOtpService emailOtpService,
                                  org.springframework.beans.factory.ObjectProvider<com.nexachat.e2ee.service.E2eeDeviceService> e2eeDeviceService) {
        this(userRepository, passwordEncoder, tokenService, deviceTokenRepository, memberRepository,
                callRecordRepository, groupService, storageService, avatarReferenceCoordinator,
                contactRepository, clock, jdbcSupport, eventPublisher, coordination,
                revocationFence, emailOtpService, e2eeDeviceService, null);
    }

    @Autowired
    public AccountDeletionService(UserRepository userRepository,
                                  PasswordEncoder passwordEncoder,
                                  TokenService tokenService,
                                  UserDeviceTokenRepository deviceTokenRepository,
                                  ConversationMemberRepository memberRepository,
                                  @Lazy CallRecordRepository callRecordRepository,
                                  GroupService groupService,
                                  StorageService storageService,
                                  AvatarReferenceCoordinator avatarReferenceCoordinator,
                                  ContactRepository contactRepository,
                                  Clock clock,
                                  AccountDeletionJdbcSupport jdbcSupport,
                                  ApplicationEventPublisher eventPublisher,
                                  AccountDeletionCoordination coordination,
                                  StompRevocationFence revocationFence,
                                  EmailOtpService emailOtpService,
                                  org.springframework.beans.factory.ObjectProvider<com.nexachat.e2ee.service.E2eeDeviceService> e2eeDeviceService,
                                  ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.deviceTokenRepository = deviceTokenRepository;
        this.memberRepository = memberRepository;
        this.callRecordRepository = callRecordRepository;
        this.groupService = groupService;
        this.storageService = storageService;
        this.avatarReferenceCoordinator = avatarReferenceCoordinator;
        this.contactRepository = contactRepository;
        this.clock = clock;
        this.jdbcSupport = jdbcSupport;
        this.eventPublisher = eventPublisher;
        this.coordination = coordination;
        this.revocationFence = revocationFence;
        this.emailOtpService = emailOtpService;
        this.e2eeDeviceService = e2eeDeviceService;
        this.transactionManagerProvider = transactionManagerProvider;
    }

    public void deleteAccount(UUID userId, String password) {
        deleteAccount(userId, password, null);
    }

    /**
     * Deletes the account. A password hash still requires {@code password};
     * {@code code} is ignored in that case. An account with no hash requires a
     * live DELETE_ACCOUNT code for its own verified email.
     */
    public void deleteAccount(UUID userId, String password, String code) {
        // Phase 1: check password OUTSIDE transaction, admin locks, user lock, and revocationFence.
        final String verifiedHash = executeInTx(() -> {
            User snapshot = userRepository.findById(userId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
            if (snapshot.getDeletedAt() != null || snapshot.isBot()) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
            return snapshot.hasPassword() ? snapshot.getPasswordHash() : null;
        }, true);

        if (verifiedHash != null) {
            if (password == null || password.isBlank()
                    || !passwordEncoder.matches(password, verifiedHash)) {
                throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
            }
        }

        // Phase 2: lock fence, admins (if needed), and user row; confirm hash unchanged, then delete.
        executeInTx(() -> {
            revocationFence.holdWriteUntilTransactionCompletion(userId);
            Integer activeAdmins = lockAdminSetIfTargetIsAdmin(userId);
            User user = userRepository.findByIdForUpdate(userId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
            if (user.getDeletedAt() != null || user.isBot()) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
            if (user.hasPassword()) {
                if (verifiedHash == null || !verifiedHash.equals(user.getPasswordHash())) {
                    throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
                }
            } else if (!emailOtpService.consume(user, OtpPurpose.DELETE_ACCOUNT, code)) {
                throw ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "Code is invalid or expired");
            }
            requireNotLastActiveAdmin(user, activeAdmins);

            deleteLockedAccount(user);
            return null;
        }, false);
    }

    private <T> T executeInTx(java.util.function.Supplier<T> work, boolean readOnly) {
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (txManager == null) {
            return work.get();
        }
        TransactionTemplate template = new TransactionTemplate(txManager);
        template.setReadOnly(readOnly);
        return template.execute(status -> work.get());
    }

    /**
     * Pre-locks active-admin rows in canonical {@code id} order when the target
     * is currently an admin, preventing AB-BA deadlocks when callers subsequently
     * acquire {@code findByIdForUpdate(userId)}. Returns {@code -1} otherwise so
     * concurrent admin promotion still fails closed.
     */
    public Integer lockAdminSetIfTargetIsAdmin(UUID userId) {
        return isAdminTarget(userId) ? jdbcSupport.lockedActiveAdminCount() : Integer.valueOf(-1);
    }

    /** Uses the same tombstoning path after the recovery-email OTP is consumed. */
    @Transactional
    public void deleteAccountByVerifiedRecovery(UUID userId) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        deleteAccountByVerifiedRecovery(userId, lockAdminSetIfTargetIsAdmin(userId));
    }

    /**
     * Variant used when the caller has already acquired the admin lock set in
     * canonical order before locking {@code userId}.
     */
    @Transactional
    public void deleteAccountByVerifiedRecovery(UUID userId, Integer activeAdmins) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE,
                        "Code is invalid or expired"));
        if (user.getDeletedAt() != null || user.isBot() || !user.hasVerifiedEmail()) {
            throw ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "Code is invalid or expired");
        }
        requireNotLastActiveAdmin(user, activeAdmins);
        deleteLockedAccount(user);
    }

    private boolean isAdminTarget(UUID userId) {
        return userRepository.findRoleById(userId)
                .map(role -> role == User.Role.ADMIN)
                .orElse(false);
    }

    private static void requireNotLastActiveAdmin(User user, Integer activeAdmins) {
        if (user.getRole() == User.Role.ADMIN
                && activeAdmins != null
                && activeAdmins <= 1
                && !user.isSuspended()) {
            throw ApiException.of(ApiErrorCode.LAST_ADMIN, "Cannot delete the last admin");
        }
    }

    private void deleteLockedAccount(User user) {
        UUID userId = user.getId();
        List<UUID> firebaseConversationIds = memberRepository.findConversationIdsByUserId(userId).stream()
                .distinct().sorted().toList();
        List<UUID> firebaseDirectPeerIds = memberRepository.findDirectPeerUserIdsByUserId(userId);
        List<UUID> firebaseCallIds = callRecordRepository.findCallIdsByParticipantId(userId).stream()
                .distinct().sorted().toList();

        String avatarStorageKey = avatarStorageKey(user.getAvatarUrl());
        String coverKey = avatarStorageKey(user.getCoverUrl());
        // Delete the account's unbound upload rows before any group
        // conversation row is locked. A send locks its attachment rows first
        // and only then references the sender row and advances the
        // conversation; deleting these rows later would invert that order and
        // deadlock. SKIP LOCKED makes an in-flight send the winner of its own
        // row instead of making deletion wait for it, and RETURNING keeps the
        // post-commit file cleanup limited to files whose rows were removed.
        List<String> unboundKeys = new ArrayList<>(jdbcSupport.deleteUnboundAttachments(userId));
        unboundKeys.addAll(jdbcSupport.deleteUnboundFeedImages(userId));

        // Scrub caches while group memberships still identify every affected
        // conversation. leaveAllGroups removes those lookup rows.
        jdbcSupport.scrubAiData(userId);
        leaveAllGroups(userId);
        contactRepository.deleteAllInvolvingUser(userId);
        deviceTokenRepository.deleteAllByUserId(userId);
        jdbcSupport.deleteGroupJoinRequests(userId);
        jdbcSupport.deleteLabels(userId);
        jdbcSupport.deleteGoogleIdentityData(userId);
        jdbcSupport.deleteEmailOtps(userId);
        jdbcSupport.softDeleteFeedContent(userId);
        // Tombstoned users never fire the sender FK cascade, so their queued
        // scheduled messages are canceled explicitly (amendment 1).
        jdbcSupport.cancelPendingScheduledMessages(userId);
        // Capture the blocked peers BEFORE deleteRemainingUserRecords removes the
        // user_blocks rows, so the deletion event can carry them for RTDB cleanup.
        List<UUID> blockedPeerIds = jdbcSupport.findBlockedPeerIds(userId);
        unboundKeys.addAll(jdbcSupport.deleteRemainingUserRecords(userId));

        tokenService.revokeAllForUser(userId);
        var e2eeDevices = e2eeDeviceService.getIfAvailable();
        if (e2eeDevices != null) {
            e2eeDevices.revokeAllForUser(userId);
        }

        user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        coordination.beforeTombstone(userId);

        Instant deletedAt = Instant.now(clock);
        Instant accessCutoff = deletedAt.truncatedTo(ChronoUnit.SECONDS);
        user.markDeleted(deletedAt);
        user.invalidateAccessTokens(accessCutoff);
        userRepository.saveAndFlush(user);

        deleteStorageAfterCommit(avatarStorageKey, unboundKeys);
        if (com.nexachat.attachment.support.AvatarUrlPolicy.isServerGeneratedAvatarStorageKey(coverKey)) {
            avatarReferenceCoordinator.deleteIfUnreferencedAfterCommit(coverKey);
        }
        eventPublisher.publishEvent(new AccessTokensRevokedEvent(userId));
        eventPublisher.publishEvent(new UserAccountDeletedEvent(
                userId, firebaseConversationIds, firebaseDirectPeerIds, blockedPeerIds, firebaseCallIds));
        log.info("Account deleted for user {}", userId);
    }

    private void leaveAllGroups(UUID userId) {
        List<UUID> groupIds = new ArrayList<>(memberRepository.findGroupConversationIdsForUser(userId));
        Collections.sort(groupIds);
        for (UUID conversationId : groupIds) {
            groupService.leaveForAccountDeletion(userId, conversationId);
        }
    }

    private static String avatarStorageKey(String avatarUrl) {
        if (avatarUrl == null || !avatarUrl.startsWith(FILES_PREFIX)) {
            return null;
        }
        return avatarUrl.substring(FILES_PREFIX.length());
    }

    private void deleteStorageAfterCommit(String avatarKey, List<String> unboundKeys) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteStorageKeys(avatarKey, unboundKeys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteStorageKeys(avatarKey, unboundKeys);
            }
        });
    }

    private void deleteStorageKeys(String avatarKey, List<String> unboundKeys) {
        if (avatarKey != null) {
            deleteKeySafely(avatarKey, () -> avatarReferenceCoordinator.deleteIfUnreferenced(avatarKey));
        }
        for (String key : unboundKeys) {
            deleteKeySafely(key, () -> storageService.deleteIfExists(key));
        }
    }

    /**
     * The account transaction has already committed here, so a storage failure
     * must not surface as a failed deletion or stop the remaining keys; each
     * object is attempted independently and logged for operator cleanup.
     */
    public static boolean deleteKeySafely(String storageKey, Runnable delete) {
        try {
            delete.run();
            return true;
        } catch (RuntimeException | Error ex) {
            log.warn("Could not delete stored object {} after account deletion commit", storageKey, ex);
            return false;
        }
    }
}
