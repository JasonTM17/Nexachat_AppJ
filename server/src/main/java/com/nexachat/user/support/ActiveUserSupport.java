package com.nexachat.user.support;


import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;

import java.util.UUID;

/**
 * Row-locking reads and shared HUMAN guards for authenticated user mutations
 * and relationship writers.
 *
 * <p>BOT identities are credential-free senders that never participate in a
 * human profile, contact, block, roster or settings relationship. Suspended
 * HUMAN accounts keep the existing relationship policy: only deletion and
 * account kind are rejected here.
 */
public final class ActiveUserSupport {

    private ActiveUserSupport() {
    }

    public static User requireActiveForUpdate(UserRepository userRepository, UUID userId) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(ActiveUserSupport::notFound);
        assertActiveHuman(user);
        return user;
    }

    /** Rejects missing, deleted and BOT users while preserving suspended-HUMAN policy. */
    public static void assertActiveHuman(User user) {
        if (user == null || user.getDeletedAt() != null || user.isBot()) {
            throw notFound();
        }
    }

    /**
     * Rejects a current BOT account before a relationship writer performs any
     * mutation. Unknown ids keep each caller's existing not-found behavior.
     */
    public static void requireHumanAccount(UserRepository userRepository, UUID userId) {
        if (userRepository.findAccountKindById(userId)
                .filter(User.AccountKind.BOT::equals)
                .isPresent()) {
            throw notFound();
        }
    }

    public static void assertActive(User user) {
        assertActiveHuman(user);
    }

    private static ApiException notFound() {
        return ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
    }
}
