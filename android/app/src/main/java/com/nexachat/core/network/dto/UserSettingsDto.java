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

    public UserSettingsDto() {
        this(null, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence) {
        this(showPresence, null, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen) {
        this(showPresence, showSeen, null, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang) {
        this(showPresence, showSeen, translateTargetLang, null, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, null, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications) {
        this(showPresence, showSeen, translateTargetLang, streakReminders, socialNotifications, null);
    }

    public UserSettingsDto(@Nullable Boolean showPresence, @Nullable Boolean showSeen,
            @Nullable String translateTargetLang, @Nullable Boolean streakReminders,
            @Nullable Boolean socialNotifications, @Nullable Boolean emailNotifications) {
        this.showPresence = showPresence;
        this.showSeen = showSeen;
        this.translateTargetLang = translateTargetLang;
        this.streakReminders = streakReminders;
        this.socialNotifications = socialNotifications;
        this.emailNotifications = emailNotifications;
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
