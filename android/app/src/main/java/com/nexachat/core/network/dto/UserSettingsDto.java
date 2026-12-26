package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
/**
 * {@code GET}/{@code PATCH /api/v1/users/me/settings}.
 *
 * <p>Moshi binds this Java bean with its reflective adapter. Keep a no-arg
 * constructor and a full constructor.
 */
public final class UserSettingsDto {
    @Nullable private final Boolean showPresence;
    @Nullable private final Boolean showSeen;
    @Nullable private final String translateTargetLang;
    /** Additive field; absent on servers that predate streaks. */
    @Nullable private final Boolean streakReminders;
    /** Additive field; opt-in for social activity push notifications. */
    @Nullable private final Boolean socialNotifications;
    /** Additive field; opt-in for non-essential email notifications. */
    @Nullable private final Boolean emailNotifications;
    /** Additive field; scheduled quiet hours toggle (V107). */
    @Nullable private final Boolean quietHoursEnabled;
    @Nullable private final Integer quietHoursStartMinute;
    @Nullable private final Integer quietHoursEndMinute;
    @Nullable private final String quietHoursTimezone;
    @Nullable private final String pushMutedUntil;
    @Nullable private final String preferredLanguage;

    public UserSettingsDto() {
        this(null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence) {
        this(showPresence, null, null, null, null, null, null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen) {
        this(showPresence, showSeen, null, null, null, null, null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang) {
        this(showPresence, showSeen, translateTargetLang, null, null, null,
                null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, null, null,
                null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, socialNotifications, null,
                null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications, @Nullable Boolean emailNotifications) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, socialNotifications,
                emailNotifications, null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications, @Nullable Boolean emailNotifications,
            @Nullable Boolean quietHoursEnabled, @Nullable Integer quietHoursStartMinute,
            @Nullable Integer quietHoursEndMinute, @Nullable String quietHoursTimezone,
            @Nullable String pushMutedUntil, @Nullable String preferredLanguage) {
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
        this.preferredLanguage = preferredLanguage;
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
    public String getPreferredLanguage() {
        return preferredLanguage;
    }

    @Nullable
    public Boolean getShowPresence() {
        return showPresence;
    }

    @Nullable
    public Boolean getShowSeen() {
        return showSeen;
    }

    @Nullable
    public String getTranslateTargetLang() {
        return translateTargetLang;
    }
}
