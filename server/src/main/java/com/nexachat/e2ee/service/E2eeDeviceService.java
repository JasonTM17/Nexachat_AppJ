package com.nexachat.e2ee.service;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.e2ee.dto.E2eeDeviceResponse;
import com.nexachat.e2ee.dto.E2eeDeviceView;
import com.nexachat.user.entity.User;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.e2ee.entity.E2eeDevice;
import com.nexachat.e2ee.repository.E2eeDeviceRepository;
/**
 * Device identity keys for E2EE direct chats. The server stores public keys
 * only; correctness rules enforced here:
 *
 * <ul>
 *   <li>{@code PUT} is idempotent for the same id+owner+key while active; any
 *       other reuse of the id is a {@code E2EE_DEVICE_CONFLICT}.</li>
 *   <li>A user keeps at most {@value #MAX_ACTIVE_DEVICES} active devices.</li>
 *   <li>Revocation is soft ({@code revoked_at}); logout-all and account
 *       deletion revoke everything the user owns.</li>
 * </ul>
 */
@Service
@Profile("!test")
public class E2eeDeviceService {

    public static final int MAX_ACTIVE_DEVICES = 10;
    private static final long REGISTER_RATE_LIMIT = 20;
    private static final Duration REGISTER_RATE_PERIOD = Duration.ofHours(1);

    private final E2eeDeviceRepository deviceRepository;
    private final UserRepository userRepository;
    private final RateLimitService rateLimitService;
    private final Clock clock;
    private final E2eeSettingsService settingsService;

    @Autowired
    public E2eeDeviceService(E2eeDeviceRepository deviceRepository,
                             UserRepository userRepository,
                             RateLimitService rateLimitService,
                             ObjectProvider<E2eeSettingsService> settingsServiceProvider) {
        this(deviceRepository, userRepository, rateLimitService, Clock.systemUTC(),
                settingsServiceProvider != null ? settingsServiceProvider.getIfAvailable() : null);
    }

    public E2eeDeviceService(E2eeDeviceRepository deviceRepository,
                             UserRepository userRepository,
                             RateLimitService rateLimitService) {
        this(deviceRepository, userRepository, rateLimitService, Clock.systemUTC(), null);
    }

    public E2eeDeviceService(E2eeDeviceRepository deviceRepository,
                      UserRepository userRepository,
                      RateLimitService rateLimitService,
                      Clock clock) {
        this(deviceRepository, userRepository, rateLimitService, clock, null);
    }

    E2eeDeviceService(E2eeDeviceRepository deviceRepository,
                      UserRepository userRepository,
                      RateLimitService rateLimitService,
                      Clock clock,
                      E2eeSettingsService settingsService) {
        this.deviceRepository = deviceRepository;
        this.userRepository = userRepository;
        this.rateLimitService = rateLimitService;
        this.clock = clock;
        this.settingsService = settingsService;
    }

    /** Compatibility overload for v1-only callers/tests without a signing key. */
    @Transactional
    public E2eeDeviceResponse register(JwtPrincipal principal, UUID deviceId, String publicKey) {
        return register(principal, deviceId, publicKey, null);
    }

    @Transactional
    public E2eeDeviceResponse register(JwtPrincipal principal, UUID deviceId, String publicKey,
                                       String signingPublicKey) {
        if (principal == null || principal.userId() == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        UUID userId = principal.userId();
        byte[] key = decodePublicKey(publicKey);
        byte[] signingKey = decodeSigningKey(signingPublicKey);
        consumeRegisterBudget(userId);
        // Lock the owner row before counting/inserting so two concurrent
        // registrations for the same user serialize on the device cap.
        User owner = userRepository.findByIdForUpdate(userId)
                .filter(user -> user.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND,
                        "User not found"));
        // A password change may have committed while this request waited on the owner.
        // Revalidate under the same lock before accepting even an idempotent registration.
        if (owner.isSuspended() || principal.expiresAt() == null || !principal.expiresAt().isAfter(clock.instant())
                || !UserAuthValidity.matchesAccessToken(principal.issuedAt(), principal.accessTokenVersion(),
                        owner.getTokensValidAfter(), owner.getAccessTokenVersion())) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Invalid access token");
        }
        Optional<E2eeDevice> existing = deviceRepository.findById(deviceId);
        if (existing.isPresent()) {
            E2eeDevice device = existing.get();
            boolean same = device.getRevokedAt() == null
                    && device.getUser().getId().equals(userId)
                    && Arrays.equals(device.getPublicKey(), key);
            if (!same) {
                throw ApiException.of(ApiErrorCode.E2EE_DEVICE_CONFLICT,
                        "Device id is already registered");
            }
            // An active v1 device may add its Ed25519 signing key once without
            // rotating its X25519 identity. A different signing key conflicts
            // (rotation requires a fresh device id); a v1-only retry leaves the
            // already-added signing key intact.
            if (signingKey != null) {
                if (device.getSigningPublicKey() == null) {
                    device.setSigningPublicKey(signingKey);
                    deviceRepository.save(device);
                } else if (!Arrays.equals(device.getSigningPublicKey(), signingKey)) {
                    throw ApiException.of(ApiErrorCode.E2EE_DEVICE_CONFLICT,
                            "Device id is already registered with a different signing key");
                }
            }
            return toResponse(device);
        }
        int maxActiveDevices = settingsService != null
                ? settingsService.effectivePolicy().maxActiveDevices()
                : MAX_ACTIVE_DEVICES;
        if (deviceRepository.countByUser_IdAndRevokedAtIsNull(userId) >= maxActiveDevices) {
            throw ApiException.of(ApiErrorCode.E2EE_DEVICE_LIMIT,
                    "At most " + maxActiveDevices + " active devices per user");
        }
        try {
            E2eeDevice saved = deviceRepository.saveAndFlush(
                    E2eeDevice.register(deviceId, owner, key, signingKey));
            return toResponse(saved);
        } catch (DataIntegrityViolationException e) {
            // The owner row lock above serializes same-user registrations, so a
            // violation here means another owner committed this client-minted
            // id first: the primary key is the final arbiter. Answer with the
            // same conflict the pre-check gives instead of a generic 500.
            throw ApiException.of(ApiErrorCode.E2EE_DEVICE_CONFLICT,
                    "Device id is already registered");
        }
    }

    @Transactional
    public void revoke(UUID userId, UUID deviceId) {
        // Serialize with register before loading the device. Otherwise a pending
        // signing-key upgrade can flush an old null revokedAt over this revoke.
        if (userRepository.findByIdForUpdate(userId).isEmpty()) {
            return;
        }
        deviceRepository.findById(deviceId)
                .filter(device -> device.getUser().getId().equals(userId))
                .filter(device -> device.getRevokedAt() == null)
                .ifPresent(device -> deviceRepository.save(
                        revokeNow(device)));
    }

    /** Revokes every active device the user owns (logout-all, account deletion). */
    @Transactional
    public void revokeAllForUser(UUID userId) {
        deviceRepository.revokeAllForUser(userId, Instant.now(clock));
    }

    /**
     * Password change keeps the caller's installation alive and revokes every
     * other active device key of the account. A missing/invalid caller id is
     * handled by the caller as "revoke everything" (fail closed): the old
     * session is gone and cannot prove which installation is current.
     */
    @Transactional
    public void revokeAllForUserExcept(UUID userId, UUID keepDeviceId) {
        deviceRepository.revokeAllForUserExcept(userId, keepDeviceId, Instant.now(clock));
    }

    /** Active devices of every listed member, in user/registration order. */
    @Transactional(readOnly = true)
    public List<E2eeDeviceView> activeDevicesForMembers(Collection<UUID> memberUserIds) {
        if (memberUserIds == null || memberUserIds.isEmpty()) {
            return List.of();
        }
        return deviceRepository
                .findByUser_IdInAndRevokedAtIsNullOrderByUser_IdAscCreatedAtAsc(memberUserIds)
                .stream()
                .map(device -> new E2eeDeviceView(
                        device.getUser().getId(), device.getId(), encodePublicKey(device),
                        encodeSigningKey(device)))
                .toList();
    }

    /**
     * Ids of every active device owned by one of {@code memberUserIds} — the
     * exact envelope set an encrypted send must cover. Same readiness
     * predicate the member directory serves ({@code revoked_at IS NULL}).
     * Callers needing race freedom against enrollment hold the member
     * {@code users} rows {@code FOR NO KEY UPDATE} first — the same lock
     * {@link #register} takes for its whole transaction.
     */
    @Transactional(readOnly = true)
    public List<UUID> activeDeviceIdsForMembers(Collection<UUID> memberUserIds) {
        if (memberUserIds == null || memberUserIds.isEmpty()) {
            return List.of();
        }
        return deviceRepository.findActiveIdsForMembers(memberUserIds);
    }

    /** Whether every listed member owns at least one active device. */
    @Transactional(readOnly = true)
    public boolean allMembersHaveDevices(Collection<UUID> memberUserIds) {
        List<UUID> ids = memberUserIds == null ? List.of() : List.copyOf(memberUserIds);
        if (ids.isEmpty()) {
            return false;
        }
        var withDevices = deviceRepository
                .findByUser_IdInAndRevokedAtIsNullOrderByUser_IdAscCreatedAtAsc(ids)
                .stream()
                .map(device -> device.getUser().getId())
                .distinct()
                .count();
        return withDevices == ids.size();
    }

    /**
     * Whether every active device of every listed member has a published
     * Ed25519 signing key. Only then may a new E2EE activation pick v2; a
     * missing signing key (old app) keeps the conversation on v1.
     */
    @Transactional(readOnly = true)
    public boolean allMembersHaveSigningKeys(Collection<UUID> memberUserIds) {
        List<UUID> ids = memberUserIds == null ? List.of() : List.copyOf(memberUserIds);
        if (ids.isEmpty()) {
            return false;
        }
        var devices = deviceRepository
                .findByUser_IdInAndRevokedAtIsNullOrderByUser_IdAscCreatedAtAsc(ids);
        java.util.Set<UUID> withSigningKey = new java.util.HashSet<>();
        for (E2eeDevice device : devices) {
            if (device.getSigningPublicKey() == null) {
                return false;
            }
            withSigningKey.add(device.getUser().getId());
        }
        return withSigningKey.size() == ids.size();
    }

    private E2eeDevice revokeNow(E2eeDevice device) {
        device.revoke(Instant.now(clock));
        return device;
    }

    private void consumeRegisterBudget(UUID userId) {
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                "e2ee-device-register:" + userId, REGISTER_RATE_LIMIT, REGISTER_RATE_PERIOD);
        if (!consumption.allowed()) {
            throw new ApiException(ApiErrorCode.RATE_LIMITED, "Too many device registrations",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static byte[] decodePublicKey(String publicKey) {
        if (publicKey == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "publicKey is required");
        }
        final byte[] key;
        try {
            key = Base64.getUrlDecoder().decode(publicKey);
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "publicKey must be base64url encoded");
        }
        if (key.length != 32) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "publicKey must decode to exactly 32 bytes");
        }
        return key;
    }

    private static String encodePublicKey(E2eeDevice device) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(device.getPublicKey());
    }

    private static String encodeSigningKey(E2eeDevice device) {
        return device.getSigningPublicKey() == null ? null
                : Base64.getUrlEncoder().withoutPadding().encodeToString(
                        device.getSigningPublicKey());
    }

    private static byte[] decodeSigningKey(String signingPublicKey) {
        if (signingPublicKey == null || signingPublicKey.isBlank()) {
            return null;
        }
        final byte[] key;
        try {
            key = Base64.getUrlDecoder().decode(signingPublicKey);
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "signingPublicKey must be base64url encoded");
        }
        if (key.length != 32) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "signingPublicKey must decode to exactly 32 bytes");
        }
        return key;
    }

    private static E2eeDeviceResponse toResponse(E2eeDevice device) {
        return new E2eeDeviceResponse(device.getId(), encodePublicKey(device),
                device.getCreatedAt(), encodeSigningKey(device));
    }
}
