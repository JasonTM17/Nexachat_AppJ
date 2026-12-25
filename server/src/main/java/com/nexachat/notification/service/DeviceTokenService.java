package com.nexachat.notification.service;


import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.notification.support.DeviceTokenOwners;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.notification.dto.DeviceTokenRequest;
import com.nexachat.notification.dto.DeviceTokenResponse;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class DeviceTokenService {

    public static final int MAX_TOKENS_PER_USER = 10;
    private static final Logger log = LoggerFactory.getLogger(DeviceTokenService.class);

    private final UserDeviceTokenRepository tokenRepository;
    private final UserRepository userRepository;

    public DeviceTokenService(UserDeviceTokenRepository tokenRepository, UserRepository userRepository) {
        this.tokenRepository = tokenRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public DeviceTokenResponse registerToken(UUID userId, DeviceTokenRequest request) {
        if (request == null || request.token() == null || request.token().isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "token is required");
        }
        String cleanToken = request.token().strip();
        UserDeviceToken.Platform platform = parsePlatform(request.platform());
        String deviceLabel = request.deviceLabel() != null ? request.deviceLabel().strip() : null;

        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }

        Optional<UserDeviceToken> existing = tokenRepository.findByUserIdAndToken(userId, cleanToken);
        UserDeviceToken tokenEntity;
        if (existing.isPresent()) {
            tokenEntity = existing.get();
            tokenEntity.updateUsage(deviceLabel, platform);
        } else {
            // A token may be shared by several accounts on one physical
            // device; the row is scoped to (user_id, token), so registering it
            // for this account never evicts another account's row. Cap one
            // user's registered tokens at MAX_TOKENS_PER_USER by evicting oldest.
            List<UserDeviceToken> existingTokens = tokenRepository.findByUserId(userId);
            if (existingTokens.size() >= MAX_TOKENS_PER_USER) {
                int evictCount = existingTokens.size() - MAX_TOKENS_PER_USER + 1;
                existingTokens.stream()
                        .sorted(Comparator.comparing(
                                (UserDeviceToken t) -> t.getUpdatedAt() != null ? t.getUpdatedAt() : Instant.MIN)
                                .thenComparing(t -> t.getCreatedAt() != null ? t.getCreatedAt() : Instant.MIN))
                        .limit(evictCount)
                        .forEach(tokenRepository::delete);
                tokenRepository.flush();
            }
            tokenEntity = UserDeviceToken.create(user, cleanToken, platform, deviceLabel);
            tokenEntity = tokenRepository.save(tokenEntity);
        }

        log.info("Registered device token for user {} ({})", userId, platform);
        return new DeviceTokenResponse(
                tokenEntity.getId(),
                tokenEntity.getToken(),
                tokenEntity.getPlatform().name(),
                tokenEntity.getDeviceLabel(),
                tokenEntity.getUpdatedAt()
        );
    }

    @Transactional
    public void unregisterToken(UUID userId, String token) {
        if (token == null || token.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "token is required");
        }
        if (userRepository.findById(userId).map(User::isBot).orElse(false)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        String cleanToken = token.strip();
        List<UserDeviceToken> rows = tokenRepository.findAllByTokenOrderByUpdatedAtDesc(cleanToken);
        if (rows == null || rows.isEmpty()) {
            tokenRepository.deleteByUserIdAndToken(userId, cleanToken);
            log.info("Unregistered device token for user {}", userId);
            return;
        }
        Map<UUID, List<UserDeviceToken>> rowsByAccount = new LinkedHashMap<>();
        for (UserDeviceToken row : rows) {
            if (row != null && row.getUser() != null && row.getUser().getId() != null) {
                rowsByAccount.computeIfAbsent(row.getUser().getId(), ignored -> new ArrayList<>())
                        .add(row);
            }
        }
        boolean callerIsCurrentOwner = DeviceTokenOwners.byCurrentOwner(rowsByAccount)
                .getOrDefault(userId, List.of()).stream()
                .anyMatch(row -> cleanToken.equals(row.getToken()));
        if (callerIsCurrentOwner) {
            // The account currently signed in on this physical device logged
            // out; remove every legacy row for this install so an older,
            // logged-out account cannot become the owner again.
            tokenRepository.deleteByToken(cleanToken);
        } else {
            // Superseded account: remove only its own row, preserving the
            // current owner on the shared device.
            tokenRepository.deleteByUserIdAndToken(userId, cleanToken);
        }
        log.info("Unregistered device token for user {}", userId);
    }

    @Transactional
    public void unregisterToken(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        tokenRepository.deleteByToken(token.strip());
        log.info("Unregistered device token");
    }

    private static UserDeviceToken.Platform parsePlatform(String raw) {
        if (raw == null || raw.isBlank()) {
            return UserDeviceToken.Platform.ANDROID;
        }
        try {
            return UserDeviceToken.Platform.valueOf(raw.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return UserDeviceToken.Platform.ANDROID;
        }
    }
}
