package com.nexachat.user.dto;

import java.time.Instant;

public record UserSettingsResponse(boolean showPresence, boolean showSeen,
                                   boolean aiSummaryConsent, String translateTargetLang,
                                   boolean streakReminders, boolean socialNotifications,
                                   boolean emailNotifications,
                                   boolean quietHoursEnabled,
                                   int quietHoursStartMinute,
                                   int quietHoursEndMinute,
                                   String quietHoursTimezone,
                                   Instant pushMutedUntil,
                                   String preferredLanguage) {

    /** Pre-streak shape for callers that predate the reminder opt-in. */
    public UserSettingsResponse(boolean showPresence, boolean showSeen,
                                boolean aiSummaryConsent, String translateTargetLang) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                false, false, false, false, 1380, 420, "UTC", null, null);
    }

    /** Pre-activity shape for callers that predate the social push opt-in. */
    public UserSettingsResponse(boolean showPresence, boolean showSeen,
                                boolean aiSummaryConsent, String translateTargetLang,
                                boolean streakReminders) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, false, false, false, 1380, 420, "UTC", null, null);
    }

    /** Pre-email-opt-in shape for callers that predate the email notification switch. */
    public UserSettingsResponse(boolean showPresence, boolean showSeen,
                                boolean aiSummaryConsent, String translateTargetLang,
                                boolean streakReminders, boolean socialNotifications) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, socialNotifications, false, false, 1380, 420, "UTC", null, null);
    }

    /** Pre-V107 shape for callers that predate quiet hours, push mute, and preferred language. */
    public UserSettingsResponse(boolean showPresence, boolean showSeen,
                                boolean aiSummaryConsent, String translateTargetLang,
                                boolean streakReminders, boolean socialNotifications,
                                boolean emailNotifications) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, socialNotifications, emailNotifications,
                false, 1380, 420, "UTC", null, null);
    }
}
