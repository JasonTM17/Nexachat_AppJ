package com.nexachat.user.dto;

public record UserSettingsResponse(boolean showPresence, boolean showSeen,
                                   boolean aiSummaryConsent, String translateTargetLang,
                                   boolean streakReminders, boolean socialNotifications) {

    /** Pre-streak shape for callers that predate the reminder opt-in. */
    public UserSettingsResponse(boolean showPresence, boolean showSeen,
                                boolean aiSummaryConsent, String translateTargetLang) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang, false, false);
    }

    /** Pre-activity shape for callers that predate the social push opt-in. */
    public UserSettingsResponse(boolean showPresence, boolean showSeen,
                                boolean aiSummaryConsent, String translateTargetLang,
                                boolean streakReminders) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang, streakReminders, false);
    }
}
