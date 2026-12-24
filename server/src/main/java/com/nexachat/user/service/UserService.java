package com.nexachat.user.service;


import com.nexachat.user.support.ActiveUserSupport;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.user.dto.UserResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Profile read/update for the authenticated user (/users/me scope) plus the
 * rate-limited user-discovery search (/users/search).
 */
@Service
public class UserService {

    /** Hard cap on prefix-search results (plan §10.2 / FR-B). */
    public static final int SEARCH_LIMIT = 20;

    private final UserRepository userRepository;
    private final PhoneService phoneService;
    private final ContactRepository contactRepository;
    private final UserBlockRepository blockRepository;
    private final java.util.Set<String> operatorPhones;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public UserService(UserRepository userRepository,
                       PhoneService phoneService,
                       ContactRepository contactRepository,
                       UserBlockRepository blockRepository,
                       com.nexachat.config.properties.SecurityProperties securityProperties,
                       org.springframework.security.crypto.password.PasswordEncoder passwordEncoder) {
        this(userRepository, phoneService, contactRepository, blockRepository,
                securityProperties, passwordEncoder, null);
    }

    @Autowired
    public UserService(UserRepository userRepository,
                       PhoneService phoneService,
                       ContactRepository contactRepository,
                       UserBlockRepository blockRepository,
                       com.nexachat.config.properties.SecurityProperties securityProperties,
                       org.springframework.security.crypto.password.PasswordEncoder passwordEncoder,
                       ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.userRepository = userRepository;
        this.phoneService = phoneService;
        this.contactRepository = contactRepository;
        this.blockRepository = blockRepository;
        this.passwordEncoder = passwordEncoder;
        this.transactionManagerProvider = transactionManagerProvider;
        this.operatorPhones = securityProperties.adminPhones().stream()
                .map(configured -> {
                    try {
                        return phoneService.toE164(configured);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalStateException(
                                "nexachat.security.admin-phones must contain valid E.164 numbers", e);
                    }
                })
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Transactional(readOnly = true)
    public User getById(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        ActiveUserSupport.assertActiveHuman(user);
        return user;
    }

    /**
     * Adds or replaces the account's optional phone number. The number is not
     * verified by SMS: it only lets people find the account by phone. Replacing
     * a phone that is already linked needs the current password, like the other
     * changes to how a person signs in.
     */
    public User linkPhone(UUID userId, String rawPhone, String currentPassword) {
        String phone;
        try {
            phone = phoneService.toE164(rawPhone);
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Phone number is not valid");
        }
        String verifiedHash = preVerifyPasswordForPhoneChange(userId, currentPassword, phone);
        return executeInTx(() -> {
            User user = ActiveUserSupport.requireActiveForUpdate(userRepository, userId);
            if (phone.equals(user.getPhone())) {
                return user;
            }
            verifyHashUnderLock(user, verifiedHash);
            // A linked number is not verified, so a number that grants operator access must never be claimable.
            if (operatorPhones.contains(phone)) {
                throw ApiException.of(ApiErrorCode.PHONE_EXISTS, "Phone number is already registered");
            }
            if (userRepository.existsByPhoneAndDeletedAtIsNull(phone)) {
                throw ApiException.of(ApiErrorCode.PHONE_EXISTS, "Phone number is already registered");
            }
            user.changePhone(phone);
            try {
                userRepository.saveAndFlush(user);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw ApiException.of(ApiErrorCode.PHONE_EXISTS, "Phone number is already registered");
            }
            return user;
        });
    }

    private String preVerifyPasswordForPhoneChange(UUID userId, String currentPassword, String targetPhone) {
        User snapshot = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        ActiveUserSupport.assertActive(snapshot);
        // A retry of the same number is a no-op. The locked read below still
        // requires proof if a concurrent edit turns that retry into a replacement.
        if (snapshot.getPhone() == null || snapshot.getPhone().equals(targetPhone)) {
            return null;
        }
        if (targetPhone == null && !snapshot.hasVerifiedEmail()) {
            throw ApiException.of(ApiErrorCode.LAST_SIGN_IN_METHOD,
                    "The last sign-in method cannot be removed");
        }
        String hash = snapshot.getPasswordHash();
        if (hash == null || hash.isBlank()) {
            return null;
        }
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, hash)) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        return hash;
    }

    private static void verifyHashUnderLock(User user, String verifiedHash) {
        String hash = user.getPasswordHash();
        if (user.getPhone() == null || hash == null || hash.isBlank()) {
            return;
        }
        if (verifiedHash == null || !verifiedHash.equals(hash)) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
    }

    /** Removes the phone number; a verified email must remain and passworded accounts must confirm. */
    public User removePhone(UUID userId, String currentPassword) {
        String verifiedHash = preVerifyPasswordForPhoneChange(userId, currentPassword, null);
        return executeInTx(() -> {
            User user = ActiveUserSupport.requireActiveForUpdate(userRepository, userId);
            if (user.getPhone() == null) {
                return user;
            }
            if (!user.hasVerifiedEmail()) {
                throw ApiException.of(ApiErrorCode.LAST_SIGN_IN_METHOD,
                        "The last sign-in method cannot be removed");
            }
            verifyHashUnderLock(user, verifiedHash);
            user.removePhone();
            userRepository.save(user);
            return user;
        });
    }

    private <T> T executeInTx(java.util.function.Supplier<T> work) {
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (txManager == null) {
            return work.get();
        }
        return new TransactionTemplate(txManager).execute(status -> work.get());
    }

    /**
     * PATCH /users/me semantics: {@code null} displayName = no change;
     * a provided value is trimmed and must be non-blank (and ≤60 via DTO validation).
     * {@code bio} follows the same no-change-on-null rule, but a present blank
     * clears it: an empty bio is simply unset (V57).
     */
    @Transactional
    public User updateDisplayName(UUID userId, String displayName) {
        return updateProfile(userId, displayName, null);
    }

    /** Profile PATCH handling both displayName and bio; null fields mean "no change". */
    @Transactional
    public User updateProfile(UUID userId, String displayName, String bio) {
        User user = ActiveUserSupport.requireActiveForUpdate(userRepository, userId);
        if (displayName != null) {
            String trimmed = displayName.trim();
            if (trimmed.isEmpty()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "displayName must not be blank");
            }
            user.changeDisplayName(trimmed);
        }
        if (bio != null) {
            user.changeBio(bio);
        }
        if (displayName != null || bio != null) {
            userRepository.save(user);
        }
        return user;
    }

    /**
     * GET /users/search: exactly one of {@code phone}, {@code email}, or {@code q}
     * must be supplied (any other combination → 400 VALIDATION_FAILED).
     *
     * <ul>
     *   <li>{@code phone}: normalized to E.164 then exact match — returns a
     *       list of 0..1 users; an unknown number is an EMPTY list, not a 404
     *       (search semantics), while an unparseable number is a 400. A block
     *       edge in either direction omits the phone and avatar.</li>
     *   <li>{@code email}: normalized like recovery email, exact match on verified
     *       active users — 0..1 rows, caller excluded; unknown, unverified, or
     *       deleted addresses yield an empty list. The phone number is disclosed
     *       only to mutual contacts with no block in either direction.</li>
     *   <li>{@code q}: case-insensitive displayName prefix, capped at
     *       {@value #SEARCH_LIMIT} rows, caller excluded. A blank {@code q}
     *       counts as "not supplied". A block edge hides phone and avatar.</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public List<UserResponse> search(UUID callerId, String phone, String email, String q) {
        ActiveUserSupport.requireHumanAccount(userRepository, callerId);
        boolean hasPhone = phone != null && !phone.isBlank();
        boolean hasEmail = email != null && !email.isBlank();
        boolean hasQ = q != null && !q.isBlank();
        int supplied = (hasPhone ? 1 : 0) + (hasEmail ? 1 : 0) + (hasQ ? 1 : 0);
        if (supplied != 1) {
            throw ApiException.of(
                    ApiErrorCode.VALIDATION_FAILED,
                    "Provide exactly one of 'phone', 'email', or 'q'");
        }

        if (hasPhone) {
            final String e164;
            try {
                e164 = phoneService.toE164(phone);
            } catch (IllegalArgumentException e) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Phone number is not valid");
            }
            return userRepository.findByPhoneAndDeletedAtIsNull(e164)
                    .filter(user -> !user.getId().equals(callerId))
                    .filter(user -> !user.isBot())
                    .map(user -> List.of(scrubBlocked(UserResponse.from(user), callerId, user.getId())))
                    .orElseGet(List::of);
        }

        if (hasEmail) {
            String normalized = EmailOtpService.normalizeEmail(email);
            return userRepository.findActiveByVerifiedEmail(normalized)
                    .filter(user -> !user.getId().equals(callerId))
                    .filter(user -> !user.isBot())
                    .map(user -> {
                        // Email and name search follow the mutual contact rule.
                        boolean contact = contactRepository
                                .findMutualContactUserIdsAmong(callerId, List.of(user.getId()))
                                .contains(user.getId());
                        return List.of(scrubBlocked(
                                UserResponse.forSearchResult(user, contact), callerId, user.getId()));
                    })
                    .orElseGet(List::of);
        }

        String escaped = escapeLike(q.trim());
        List<User> matches = userRepository.searchByDisplayNamePrefix(
                        escaped, callerId, PageRequest.of(0, SEARCH_LIMIT)).stream()
                .filter(user -> user != null && !user.isBot() && user.getDeletedAt() == null)
                .toList();
        if (matches.isEmpty()) {
            return List.of();
        }
        List<UUID> matchIds = matches.stream().map(User::getId).toList();
        Set<UUID> disclosePhoneFor = new HashSet<>(
                contactRepository.findMutualContactUserIdsAmong(callerId, matchIds));
        Set<UUID> hiddenByBlock = blockRepository == null ? Set.of() : new HashSet<>(
                blockRepository.findRelatedIdsEitherDirection(callerId, matchIds));
        return matches.stream()
                .map(user -> {
                    boolean hidden = hiddenByBlock.contains(user.getId());
                    UserResponse response = UserResponse.forSearchResult(
                            user, !hidden && disclosePhoneFor.contains(user.getId()));
                    return hidden
                            ? withoutAvatar(response)
                            : response;
                })
                .toList();
    }

    /**
     * GET /users/{userId}: public peer profile used by direct-chat headers,
     * author sheets, and QR-add confirmation. The phone number follows the
     * search disclosure rule: only mutual contacts may see it, and a
     * block edge in either direction hides both phone and avatar even when a
     * contact row remains.
     */
    @Transactional(readOnly = true)
    public UserResponse publicProfile(UUID callerId, UUID targetId) {
        User target = getById(targetId);
        boolean contact = contactRepository
                .findMutualContactUserIdsAmong(callerId, List.of(targetId))
                .contains(targetId);
        return scrubBlocked(UserResponse.forSearchResult(target, contact), callerId, targetId);
    }

    /**
     * V38/M-01: a block edge hides the phone number and avatar in both
     * directions; everything else stays visible.
     */
    private UserResponse scrubBlocked(UserResponse response, UUID viewerId, UUID targetId) {
        if (blockRepository != null
                && blockRepository.existsBetweenEitherDirection(viewerId, targetId)) {
            return new UserResponse(response.id(), null, response.displayName(),
                    response.bio(), null, response.deleted(), response.passwordSet());
        }
        return response;
    }

    private static UserResponse withoutAvatar(UserResponse response) {
        return new UserResponse(response.id(), response.phone(), response.displayName(),
                response.bio(), null, response.deleted(), response.passwordSet());
    }

    /** Escape LIKE metacharacters so user input stays a literal prefix. */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
