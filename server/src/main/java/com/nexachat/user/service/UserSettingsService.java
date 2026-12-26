package com.nexachat.user.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.presence.support.PresenceSessionState;
import com.nexachat.presence.event.UserPresenceChangedEvent;
import com.nexachat.streak.service.StreakService;
import com.nexachat.user.dto.UpdateUserSettingsRequest;
import com.nexachat.user.dto.UserSettingsResponse;
import com.nexachat.ws.support.StompFrameAuthContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserPresenceVisibilityChangedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.user.support.ActiveUserSupport;

@Service
public class UserSettingsService {

    private static final Duration MAX_PUSH_MUTE_DURATION = Duration.ofDays(30);
    private static final Set<String> SUPPORTED_PREFERRED_LANGUAGES =
            Set.of("vi", "en", "ja", "ko", "zh", "es");

    private final UserRepository userRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserBlockRepository blockRepository;
    private final PresenceSessionState sessionState;
    private final ApplicationEventPublisher eventPublisher;
    /** Optional: absent in database-less test profiles and legacy unit-test wiring. */
    private StreakService streakService;
    private StompFrameAuthContext stompFrameAuthContext;

    public UserSettingsService(UserRepository userRepository,
                               ConversationMemberRepository memberRepository,
                               UserBlockRepository blockRepository,
                               PresenceSessionState sessionState,
                               ApplicationEventPublisher eventPublisher) {
        this.userRepository = userRepository;
        this.memberRepository = memberRepository;
        this.blockRepository = blockRepository;
        this.sessionState = sessionState;
        this.eventPublisher = eventPublisher;
    }

    @Autowired(required = false)
    public void setStreakService(StreakService streakService) {
        this.streakService = streakService;
    }

    @Autowired(required = false)
    public void setStompFrameAuthContext(StompFrameAuthContext stompFrameAuthContext) {
        this.stompFrameAuthContext = stompFrameAuthContext;
    }

    @Transactional(readOnly = true)
    public UserSettingsResponse get(UUID userId) {
        return toResponse(findUser(userId));
    }

    @Transactional
    public UserSettingsResponse setShowPresence(UUID userId, boolean showPresence) {
        return updateSettings(userId, showPresence, null, null, null);
    }

    @Transactional
    public UserSettingsResponse updateSettings(
            UUID userId,
            Boolean showPresence,
            Boolean showSeen,
            Boolean aiSummaryConsent) {
        return updateSettings(userId, showPresence, showSeen, aiSummaryConsent, null);
    }

    @Transactional
    public UserSettingsResponse updateSettings(
            UUID userId,
            Boolean showPresence,
            Boolean showSeen,
            Boolean aiSummaryConsent,
            String translateTargetLang) {
        return updateSettings(userId, showPresence, showSeen, aiSummaryConsent,
                translateTargetLang, null);
    }

    @Transactional
    public UserSettingsResponse updateSettings(
            UUID userId,
            Boolean showPresence,
            Boolean showSeen,
            Boolean aiSummaryConsent,
            String translateTargetLang,
            Boolean streakReminders) {
        return updateSettings(userId, showPresence, showSeen, aiSummaryConsent,
                translateTargetLang, streakReminders, null);
    }

    @Transactional
    public UserSettingsResponse updateSettings(
            UUID userId,
            Boolean showPresence,
            Boolean showSeen,
            Boolean aiSummaryConsent,
            String translateTargetLang,
            Boolean streakReminders,
            Boolean socialNotifications) {
        return updateSettings(userId, showPresence, showSeen, aiSummaryConsent,
                translateTargetLang, streakReminders, socialNotifications, null);
    }

    @Transactional
    public UserSettingsResponse updateSettings(
            UUID userId,
            Boolean showPresence,
            Boolean showSeen,
            Boolean aiSummaryConsent,
            String translateTargetLang,
            Boolean streakReminders,
            Boolean socialNotifications,
            Boolean emailNotifications) {
        return updateSettings(userId, new UpdateUserSettingsRequest(
                showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, socialNotifications, emailNotifications));
    }

    @Transactional
    public UserSettingsResponse updateSettings(UUID userId, UpdateUserSettingsRequest request) {
        User user = findUserForUpdate(userId);
        Instant now = Instant.now();
        if (request.showPresence() != null) {
            boolean showPresence = request.showPresence();
            boolean changed = user.isShowPresence() != showPresence;
            user.changeShowPresence(showPresence);
            if (changed || !showPresence) {
                eventPublisher.publishEvent(new UserPresenceVisibilityChangedEvent(userId, showPresence));
            }
            if (changed && sessionState.isOnline(userId)) {
                java.util.List<UUID> peers = memberRepository.findDirectPeerUserIds(userId);
                java.util.Set<UUID> hidden = new java.util.HashSet<>(
                        blockRepository.findRelatedIdsEitherDirection(userId, peers));
                if (!hidden.isEmpty()) {
                    peers = peers.stream().filter(id -> !hidden.contains(id)).toList();
                }
                eventPublisher.publishEvent(new UserPresenceChangedEvent(
                        userId, showPresence, null, peers));
            }
        }
        if (request.showSeen() != null) {
            user.changeShowSeen(request.showSeen());
            if (stompFrameAuthContext != null) {
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            stompFrameAuthContext.evictAll();
                        }
                    });
                } else {
                    stompFrameAuthContext.evictAll();
                }
            }
        }
        if (request.aiSummaryConsent() != null) {
            user.changeAiSummaryConsent(request.aiSummaryConsent());
        }
        if (request.translateTargetLang() != null) {
            String lang = request.translateTargetLang().isBlank() ? null : request.translateTargetLang();
            if (lang != null && !com.nexachat.translate.model.TranslationLanguage.isSupported(lang)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Unsupported target language");
            }
            user.changeTranslateTargetLang(lang == null ? null
                    : com.nexachat.translate.model.TranslationLanguage.of(lang).orElseThrow().code());
        }
        if (request.streakReminders() != null && streakService != null) {
            streakService.setReminderEnabled(userId, request.streakReminders());
        }
        if (request.socialNotifications() != null) {
            user.changeSocialNotificationsEnabled(request.socialNotifications());
        }
        if (request.emailNotifications() != null) {
            user.changeEmailNotificationsEnabled(request.emailNotifications());
        }
        if (request.quietHoursEnabled() != null) {
            user.changeQuietHoursEnabled(request.quietHoursEnabled());
        }
        if (request.quietHoursStartMinute() != null) {
            int start = request.quietHoursStartMinute();
            if (start < 0 || start > 1439) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "quietHoursStartMinute must be between 0 and 1439");
            }
            user.changeQuietHoursStartMinute(start);
        }
        if (request.quietHoursEndMinute() != null) {
            int end = request.quietHoursEndMinute();
            if (end < 0 || end > 1439) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "quietHoursEndMinute must be between 0 and 1439");
            }
            user.changeQuietHoursEndMinute(end);
        }
        if (request.quietHoursTimezone() != null) {
            String tz = request.quietHoursTimezone().trim();
            if (tz.isEmpty()) {
                user.changeQuietHoursTimezone("UTC");
            } else {
                try {
                    user.changeQuietHoursTimezone(ZoneId.of(tz).getId());
                } catch (DateTimeException ex) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                            "Invalid quiet hours timezone");
                }
            }
        }
        if (Boolean.TRUE.equals(request.clearPushMute())) {
            user.changePushMutedUntil(null);
        } else if (request.pushMutedUntil() != null) {
            Instant until = request.pushMutedUntil();
            if (until.isAfter(now.plus(MAX_PUSH_MUTE_DURATION))) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "pushMutedUntil cannot exceed 30 days from now");
            }
            user.changePushMutedUntil(until.isAfter(now) ? until : null);
        }
        if (request.preferredLanguage() != null) {
            String normalized = normalizePreferredLanguage(request.preferredLanguage());
            if (normalized != null && !SUPPORTED_PREFERRED_LANGUAGES.contains(normalized)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Unsupported preferred language");
            }
            user.changePreferredLanguage(normalized);
        }
        return toResponse(user, now);
    }

    public static String normalizePreferredLanguage(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("zh")) {
            return "zh";
        }
        int dash = trimmed.indexOf('-');
        return dash > 0 ? trimmed.substring(0, dash) : trimmed;
    }

    @Transactional(readOnly = true)
    public User findUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
    }

    private User findUserForUpdate(UUID userId) {
        return ActiveUserSupport.requireActiveForUpdate(userRepository, userId);
    }

    private UserSettingsResponse toResponse(User user) {
        return toResponse(user, Instant.now());
    }

    private UserSettingsResponse toResponse(User user, Instant now) {
        boolean streakReminders = streakService != null
                && streakService.reminderEnabled(user.getId());
        Instant mutedUntil = user.getPushMutedUntil();
        Instant activeMutedUntil = (mutedUntil != null && mutedUntil.isAfter(now)) ? mutedUntil : null;
        String tz = user.getQuietHoursTimezone();
        return new UserSettingsResponse(
                user.isShowPresence(),
                user.isShowSeen(),
                user.isAiSummaryConsent(),
                user.getTranslateTargetLang(),
                streakReminders,
                user.isSocialNotificationsEnabled(),
                user.isEmailNotificationsEnabled(),
                user.isQuietHoursEnabled(),
                user.getQuietHoursStartMinute(),
                user.getQuietHoursEndMinute(),
                (tz == null || tz.isBlank()) ? "UTC" : tz,
                activeMutedUntil,
                user.getPreferredLanguage());
    }
}
