package com.nexachat.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public record UpdateUserSettingsRequest(Boolean showPresence, Boolean showSeen,
                                        Boolean aiSummaryConsent,
                                        @Size(max = 16) String translateTargetLang,
                                        Boolean streakReminders,
                                        Boolean socialNotifications,
                                        Boolean emailNotifications,
                                        Boolean quietHoursEnabled,
                                        Integer quietHoursStartMinute,
                                        Integer quietHoursEndMinute,
                                        @Size(max = 64) String quietHoursTimezone,
                                        Instant pushMutedUntil,
                                        Boolean clearPushMute,
                                        @Size(max = 16) String preferredLanguage) {

    @AssertTrue(message = "At least one setting must be provided")
    public boolean isNonEmptyPatch() {
        return showPresence != null || showSeen != null || aiSummaryConsent != null
                || translateTargetLang != null || streakReminders != null
                || socialNotifications != null || emailNotifications != null
                || quietHoursEnabled != null || quietHoursStartMinute != null
                || quietHoursEndMinute != null || quietHoursTimezone != null
                || pushMutedUntil != null || clearPushMute != null
                || preferredLanguage != null;
    }

    public UpdateUserSettingsRequest(Boolean showPresence, Boolean showSeen,
                                     Boolean aiSummaryConsent, String translateTargetLang,
                                     Boolean streakReminders, Boolean socialNotifications,
                                     Boolean emailNotifications) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, socialNotifications, emailNotifications,
                null, null, null, null, null, null, null);
    }

    public UpdateUserSettingsRequest(Boolean showPresence, Boolean showSeen,
                                     Boolean aiSummaryConsent, String translateTargetLang,
                                     Boolean streakReminders, Boolean socialNotifications) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, socialNotifications, null,
                null, null, null, null, null, null, null);
    }

    public UpdateUserSettingsRequest(Boolean showPresence, Boolean showSeen,
                                     Boolean aiSummaryConsent, String translateTargetLang,
                                     Boolean streakReminders) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                streakReminders, null, null,
                null, null, null, null, null, null, null);
    }

    public UpdateUserSettingsRequest(Boolean showPresence, Boolean showSeen,
                                     Boolean aiSummaryConsent, String translateTargetLang) {
        this(showPresence, showSeen, aiSummaryConsent, translateTargetLang,
                null, null, null,
                null, null, null, null, null, null, null);
    }

    public UpdateUserSettingsRequest(Boolean showPresence, Boolean showSeen,
                                     Boolean aiSummaryConsent) {
        this(showPresence, showSeen, aiSummaryConsent, null,
                null, null, null,
                null, null, null, null, null, null, null);
    }
}
