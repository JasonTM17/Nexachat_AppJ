package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import java.util.Objects;
/**
 * {@code PATCH /users/me/settings} body — partial update for privacy and notification flags.
 * Bound by Moshi's reflective Java adapter.
 */
public final class UpdateUserSettingsRequest {
    @Nullable private final Boolean showPresence;
    @Nullable private final Boolean showSeen;
    @Nullable private final String translateTargetLang;
    @Nullable private final Boolean streakReminders;
    @Nullable private final Boolean socialNotifications;
    @Nullable private final Boolean emailNotifications;
    @Nullable private final Boolean quietHoursEnabled;
    @Nullable private final Integer quietHoursStartMinute;
    @Nullable private final Integer quietHoursEndMinute;
    @Nullable private final String quietHoursTimezone;
    @Nullable private final String pushMutedUntil;
    @Nullable private final Boolean clearPushMute;
    @Nullable private final String preferredLanguage;

    public UpdateUserSettingsRequest(boolean showPresence) {
        this(showPresence, null, null, null, null, null);
    }

    public UpdateUserSettingsRequest(@Nullable Boolean showPresence, @Nullable Boolean showSeen) {
        this(showPresence, showSeen, null, null, null, null);
    }

    public UpdateUserSettingsRequest(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang) {
        this(showPresence, showSeen, translateTargetLang, null, null, null);
    }

    public UpdateUserSettingsRequest(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, null, null);
    }

    public UpdateUserSettingsRequest(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, socialNotifications, null);
    }

    public UpdateUserSettingsRequest(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications, @Nullable Boolean emailNotifications) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, socialNotifications,
                emailNotifications, null, null, null, null, null, null, null);
    }

    public UpdateUserSettingsRequest(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications, @Nullable Boolean emailNotifications,
            @Nullable Boolean quietHoursEnabled, @Nullable Integer quietHoursStartMinute,
            @Nullable Integer quietHoursEndMinute, @Nullable String quietHoursTimezone,
            @Nullable String pushMutedUntil, @Nullable Boolean clearPushMute,
            @Nullable String preferredLanguage) {
        this.showPresence = showPresence;
        this.showSeen = showSeen;
        this.translateTargetLang = translateTargetLang;
        this.streakReminders = streakReminders;
        this.socialNotifications = socialNotifications;
        this.emailNotifications = emailNotifications;
        this.quietHoursEnabled = quietHoursEnabled;
        this.quietHoursStartMinute = quietHoursStartMinute;
        this.quietHoursEndMinute = quietHoursEndMinute;
        this.quietHoursTimezone = quietHoursTimezone;
        this.pushMutedUntil = pushMutedUntil;
        this.clearPushMute = clearPushMute;
        this.preferredLanguage = preferredLanguage;
    }

    /** A partial update that changes only the streak-reminder preference. */
    public static UpdateUserSettingsRequest streakReminders(boolean enabled) {
        return new UpdateUserSettingsRequest(null, null, null, enabled, null, null);
    }

    /** A partial update that changes only the social activity push preference. */
    public static UpdateUserSettingsRequest socialNotifications(boolean enabled) {
        return new UpdateUserSettingsRequest(null, null, null, null, enabled, null);
    }

    /** A partial update that changes only the non-essential email notification opt-in. */
    public static UpdateUserSettingsRequest emailNotifications(boolean enabled) {
        return new UpdateUserSettingsRequest(null, null, null, null, null, enabled);
    }

    /** A partial update for scheduled quiet hours. */
    public static UpdateUserSettingsRequest quietHours(
            boolean enabled, int startMinute, int endMinute, @Nullable String timezone) {
        return new UpdateUserSettingsRequest(null, null, null, null, null, null,
                enabled, startMinute, endMinute, timezone, null, null, null);
    }

    /** A partial update to mute non-call push notifications until an ISO-8601 UTC instant. */
    public static UpdateUserSettingsRequest mutePushUntil(String isoInstant) {
        return new UpdateUserSettingsRequest(null, null, null, null, null, null,
                null, null, null, null, isoInstant, null, null);
    }

    /** A partial update to clear an active quick push mute. */
    public static UpdateUserSettingsRequest clearPushMute() {
        return new UpdateUserSettingsRequest(null, null, null, null, null, null,
                null, null, null, null, null, Boolean.TRUE, null);
    }

    /** A partial update syncing the preferred UI/email language code. */
    public static UpdateUserSettingsRequest preferredLanguage(String lang) {
        return new UpdateUserSettingsRequest(null, null, null, null, null, null,
                null, null, null, null, null, null, lang);
    }

    @Nullable
    public Boolean getStreakReminders() {
        return streakReminders;
    }

    @Nullable
    public Boolean getSocialNotifications() {
        return socialNotifications;
    }

    @Nullable
    public Boolean getEmailNotifications() {
        return emailNotifications;
    }

    @Nullable
    public Boolean getQuietHoursEnabled() {
        return quietHoursEnabled;
    }

    @Nullable
    public Integer getQuietHoursStartMinute() {
        return quietHoursStartMinute;
    }

    @Nullable
    public Integer getQuietHoursEndMinute() {
        return quietHoursEndMinute;
    }

    @Nullable
    public String getQuietHoursTimezone() {
        return quietHoursTimezone;
    }

    @Nullable
    public String getPushMutedUntil() {
        return pushMutedUntil;
    }

    @Nullable
    public Boolean getClearPushMute() {
        return clearPushMute;
    }

    @Nullable
    public String getPreferredLanguage() {
        return preferredLanguage;
    }

    @Nullable
    public String getTranslateTargetLang() {
        return translateTargetLang;
    }

    @Nullable
    public Boolean getShowPresence() {
        return showPresence;
    }

    public boolean isShowPresence() {
        return Boolean.TRUE.equals(showPresence);
    }

    @Nullable
    public Boolean getShowSeen() {
        return showSeen;
    }

    public boolean isShowSeen() {
        return Boolean.TRUE.equals(showSeen);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof UpdateUserSettingsRequest request)) {
            return false;
        }
        return Objects.equals(showPresence, request.showPresence)
                && Objects.equals(showSeen, request.showSeen)
                && Objects.equals(translateTargetLang, request.translateTargetLang)
                && Objects.equals(streakReminders, request.streakReminders)
                && Objects.equals(socialNotifications, request.socialNotifications)
                && Objects.equals(emailNotifications, request.emailNotifications)
                && Objects.equals(quietHoursEnabled, request.quietHoursEnabled)
                && Objects.equals(quietHoursStartMinute, request.quietHoursStartMinute)
                && Objects.equals(quietHoursEndMinute, request.quietHoursEndMinute)
                && Objects.equals(quietHoursTimezone, request.quietHoursTimezone)
                && Objects.equals(pushMutedUntil, request.pushMutedUntil)
                && Objects.equals(clearPushMute, request.clearPushMute)
                && Objects.equals(preferredLanguage, request.preferredLanguage);
    }

    @Override
    public int hashCode() {
        return Objects.hash(showPresence, showSeen, translateTargetLang,
                streakReminders, socialNotifications, emailNotifications,
                quietHoursEnabled, quietHoursStartMinute, quietHoursEndMinute,
                quietHoursTimezone, pushMutedUntil, clearPushMute, preferredLanguage);
    }
}
